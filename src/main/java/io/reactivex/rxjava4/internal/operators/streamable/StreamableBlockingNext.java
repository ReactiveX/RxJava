/*
 * Copyright (c) 2016-present, RxJava Contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in
 * compliance with the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is
 * distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See
 * the License for the specific language governing permissions and limitations under the License.
 */

package io.reactivex.rxjava4.internal.operators.streamable;

import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

import io.reactivex.rxjava4.core.Notification;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

/**
 * A background puller over a {@link Streamable} that hands every pulled item to the
 * {@link Iterator}, which blocks until the next item is available, the pull-model port of
 * {@code BlockingFlowableNext}: the pull loop runs on a virtual thread of
 * {@link Executors#newVirtualThreadPerTaskExecutor()}, parks on the one-slot handoff queue while
 * the iterator is not consuming, and delivers every item before the terminal, so no item is ever
 * skipped. A terminal offered while an item sits unconsumed is relayed after that item.
 * @param <T> the element type of the source
 */
public final class StreamableBlockingNext<T> implements Iterable<T> {

    final Streamable<T> source;

    public StreamableBlockingNext(Streamable<T> source) {
        this.source = source;
    }

    @Override
    public Iterator<T> iterator() {
        return new NextIterator<>(source);
    }

    /** Iterator that blocks for each next item, ported from {@code NextIterator}. */
    static final class NextIterator<T> implements Iterator<T>, Disposable {

        static final Notification<?> END = Notification.createOnComplete();

        final Streamable<T> source;

        final CompositeDisposable canceller;

        final AtomicBoolean once = new AtomicBoolean();

        final BlockingQueue<Notification<T>> buf = new ArrayBlockingQueue<>(1);

        final AtomicBoolean started = new AtomicBoolean();

        /** Retires the pull the background pull loop is currently parked on, if any. */
        final Disposable pullRetire = Disposable.fromRunnable(this::retireParkedPull);

        /** The own pull stage the background pull loop is currently parked on. */
        volatile CompletableFuture<Boolean> pullTarget;

        T next;

        boolean hasNext = true;

        boolean isNextConsumed = true;

        Throwable error;

        NextIterator(Streamable<T> source) {
            this.source = source;
            this.canceller = new CompositeDisposable();
        }

        void retireParkedPull() {
            var parked = pullTarget;
            if (parked != null) {
                parked.cancel(true);
            }
        }

        void startIfNecessary() {
            if (!started.get() && !canceller.isDisposed()
                    && started.compareAndSet(false, true)) {
                var future = CompletableFuture.runAsync(this::pullLoop,
                        Executors.newVirtualThreadPerTaskExecutor());
                canceller.add(Disposable.fromFuture(future));
            }
        }

        void pullLoop() {
            var streamer = source.stream(canceller);
            Throwable finallyCrash = null;
            boolean completed = false;
            try {
                try {
                    while (!canceller.isDisposed()) {
                        // The pull is relayed into an own stage that dispose() can retire:
                        // a source that never settles its pulls itself (one parked on a gate
                        // only its own finish() releases) would otherwise keep the loop and
                        // its parked item handoff running forever after the cancellation.
                        var ownPull = new CompletableFuture<Boolean>();
                        var pull = streamer.next();
                        pull.whenComplete((v, e) -> {
                            if (e != null) {
                                ownPull.completeExceptionally(e);
                            } else {
                                ownPull.complete(v);
                            }
                        });
                        pullTarget = ownPull;
                        if (canceller.isDisposed()) {
                            // the disposal happened before the pull could be armed for it
                            ownPull.cancel(true);
                        }
                        if (!ownPull.join()) {
                            if (offerToConsumer(Notification.createOnComplete())) {
                                completed = true;
                            }
                            break;
                        }
                        var item = Objects.requireNonNull(streamer.current(),
                                "The upstream Streamable " + source.getClass() + " produced a null element!");
                        if (!offerToConsumer(Notification.createOnNext(item))) {
                            break;
                        }
                    }
                } finally {
                    try {
                        streamer.awaitFinish();
                    } catch (Throwable ex) {
                        Exceptions.throwIfFatal(ex);
                        finallyCrash = ex;
                    }
                }
            } catch (Throwable crash) {
                Exceptions.throwIfFatal(crash);
                if (canceller.isDisposed()) {
                    // cancelled while pulling or while offering: the iteration is over,
                    // cancellation interruptions are expected
                    return;
                }
                var relayCrash = ExceptionHelper.unwrapAndCombine(crash, finallyCrash);
                offerToConsumer(Notification.createOnError(relayCrash));
                return;
            }
            if (completed) {
                // the sequence completed; a finish crash has nowhere to go
                if (finallyCrash != null) {
                    RxJavaPlugins.onError(finallyCrash);
                }
                return;
            }
            if (finallyCrash != null && !(finallyCrash instanceof InterruptedException)
                    && !(finallyCrash instanceof CancellationException)) {
                // the loop ended by disposal and the finish crashed: nowhere to relay it
                RxJavaPlugins.onError(finallyCrash);
            }
        }

        /**
         * Hands the notification to the consumer through the one-slot queue, waiting while it is
         * full so no item is ever skipped, and gives up when the cancellation was disposed.
         * @param n the notification to hand over
         * @return {@code true} if it was handed over, {@code false} if the iteration was cancelled
         */
        boolean offerToConsumer(Notification<T> n) {
            while (!buf.offer(n)) {
                if (canceller.isDisposed()) {
                    return false;
                }
                LockSupport.parkNanos(1_000_000);
            }
            return true;
        }

        @Override
        public boolean hasNext() {
            if (error != null) {
                // If any error has already been thrown, throw it again.
                throw ExceptionHelper.wrapOrThrow(error);
            }
            // Since an iterator should not be used in different threads,
            // so we do not need any synchronization.
            if (!hasNext) {
                // the iterator has reached the end.
                return false;
            }
            // next has not been used yet.
            return !isNextConsumed || moveToNext();
        }

        boolean moveToNext() {
            try {
                startIfNecessary();
                if (!started.get()) {
                    // disposed before the background puller could start
                    hasNext = false;
                    return false;
                }

                Notification<T> nextNotification = buf.take();
                if (nextNotification.isOnNext()) {
                    isNextConsumed = false;
                    next = nextNotification.getValue();
                    return true;
                }
                // If an observable is completed or fails,
                // hasNext() always return false.
                hasNext = false;
                if (nextNotification.isOnComplete()) {
                    return false;
                }
                error = nextNotification.getError();
                throw ExceptionHelper.wrapOrThrow(error);
            } catch (InterruptedException e) {
                dispose();
                error = e;
                throw ExceptionHelper.wrapOrThrow(e);
            }
        }

        @Override
        public T next() {
            if (error != null) {
                // If any error has already been thrown, throw it again.
                throw ExceptionHelper.wrapOrThrow(error);
            }
            if (hasNext()) {
                isNextConsumed = true;
                return next;
            }
            throw new NoSuchElementException("No more elements");
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException("Read only iterator");
        }

        @Override
        public void dispose() {
            if (once.compareAndSet(false, true)) {
                canceller.dispose();
                // after the source settled whatever it wanted to, retire the pull the
                // background loop is still parked on so it can reach its finish sequence
                pullRetire.dispose();
                // unblock a consumer parked in take(): replace the pending notification
                // with the end marker; a pending unconsumed item is dropped as the
                // iteration is over
                while (!buf.offer(castEnd())) {
                    buf.poll();
                }
            }
        }

        @SuppressWarnings("unchecked")
        Notification<T> castEnd() {
            return (Notification<T>)END;
        }

        @Override
        public boolean isDisposed() {
            return canceller.isDisposed();
        }
    }
}
