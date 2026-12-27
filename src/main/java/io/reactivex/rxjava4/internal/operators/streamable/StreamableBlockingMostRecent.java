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
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.internal.util.NotificationLite;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

/**
 * A background puller over a {@link Streamable} that always remembers the most recently pulled item,
 * the pull-model port of {@code BlockingFlowableMostRecent}: the pull loop runs on a virtual thread
 * of {@link Executors#newVirtualThreadPerTaskExecutor()} and overwrites the remembered item with
 * every new one, so values may be skipped when the source produces them faster than the iterator
 * reads them; the iterator never blocks and offers the initial value until the first item arrives.
 * @param <T> the element type of the source
 */
public final class StreamableBlockingMostRecent<T> implements Iterable<T> {

    final Streamable<T> source;

    final T initialValue;

    public StreamableBlockingMostRecent(Streamable<T> source, T initialValue) {
        this.source = source;
        this.initialValue = initialValue;
    }

    @Override
    public Iterator<T> iterator() {
        var canceller = new CompositeDisposable();
        var iterator = new MostRecentIterator<T>(canceller, NotificationLite.next(initialValue));
        var future = CompletableFuture.runAsync(() -> {
            var streamer = source.stream(canceller);
            Throwable finallyCrash = null;
            boolean completed = false;
            // A source failure relayed after dispose() retired the pull stage: the
            // retirement winning the race must not lose the failure the source settled with.
            // The relay records it here before checking pullLoopDone, and this loop sets
            // pullLoopDone before reading it, so exactly one of them reports it.
            var pullFailure = new AtomicReference<Throwable>();
            var pullFailureReported = new AtomicBoolean();
            var pullLoopDone = new AtomicBoolean();
            try {
                try {
                    while (!canceller.isDisposed()) {
                        // The pull is relayed into an own stage that dispose() can retire:
                        // a source that never settles its pulls itself (one parked on a gate
                        // only its own finish() releases) would otherwise keep the loop and
                        // the iteration running forever after the cancellation.
                        pullFailure.set(null);
                        var ownPull = new CompletableFuture<Boolean>();
                        var pull = streamer.next();
                        pull.whenComplete((v, e) -> {
                            if (e != null) {
                                if (!ownPull.completeExceptionally(e)) {
                                    // dispose() retired the pull first; remember the
                                    // failure so it is not lost (see the catch below)
                                    pullFailure.compareAndSet(null, e);
                                    var failure = ExceptionHelper.unwrap(e);
                                    if (pullLoopDone.get()
                                            && !(failure instanceof CancellationException)
                                            && !(failure instanceof InterruptedException)
                                            && pullFailureReported.compareAndSet(false, true)) {
                                        RxJavaPlugins.onError(failure);
                                    }
                                }
                            } else {
                                ownPull.complete(v);
                            }
                        });
                        iterator.pullTarget = ownPull;
                        if (canceller.isDisposed()) {
                            // the disposal happened before the pull could be armed for it
                            ownPull.cancel(true);
                        }
                        if (!ownPull.join()) {
                            iterator.onComplete();
                            completed = true;
                            break;
                        }
                        iterator.onNext(Objects.requireNonNull(streamer.current(),
                                "The upstream Streamable " + source.getClass() + " produced a null element!"));
                    }
                } finally {
                    if (canceller.isDisposed()) {
                        // End the iteration before finish() releases waiters:
                        // hasNext() is a non-blocking snapshot, so a dispose followed
                        // by a hasNext() must already observe the completion here
                        // rather than only in the post-processing below.
                        iterator.onComplete();
                    }
                    try {
                        streamer.awaitFinish();
                    } catch (Throwable ex) {
                        Exceptions.throwIfFatal(ex);
                        finallyCrash = ex;
                    }
                }
            } catch (Throwable crash) {
                Exceptions.throwIfFatal(crash);
                finallyCrash = ExceptionHelper.unwrapAndCombine(crash, finallyCrash);
                pullLoopDone.set(true);
                var sourceFailure = pullFailure.get();
                if (sourceFailure != null && finallyCrash instanceof CancellationException
                        && pullFailureReported.compareAndSet(false, true)) {
                    // retireParkedPull() cancelled the pull stage before the relay could
                    // deliver the source failure; report the source failure instead,
                    // unless the relay already reported it after this loop finished
                    finallyCrash = ExceptionHelper.unwrapAndCombine(sourceFailure, finallyCrash);
                }
            }
            if (completed) {
                // the sequence completed; a finish crash has nowhere to go
                if (finallyCrash != null) {
                    RxJavaPlugins.onError(finallyCrash);
                }
                return;
            }
            if (canceller.isDisposed()) {
                // the iteration was cancelled: report the end so hasNext() returns false;
                // a finish crash has nowhere to go, cancellation interruptions are expected
                if (finallyCrash != null && !(finallyCrash instanceof InterruptedException)
                        && !(finallyCrash instanceof CancellationException)) {
                    RxJavaPlugins.onError(finallyCrash);
                }
                iterator.onComplete();
                return;
            }
            iterator.onError(finallyCrash);
        }, Executors.newVirtualThreadPerTaskExecutor());
        canceller.add(Disposable.fromFuture(future));
        return iterator;
    }

    /** Iterator of the most recent value, ported from {@code MostRecentSubscriber}. */
    static final class MostRecentIterator<T> implements Iterator<T>, Disposable {

        final CompositeDisposable canceller;

        final AtomicBoolean once = new AtomicBoolean();

        /** Retires the pull the background pull loop is currently parked on, if any. */
        final Disposable pullRetire = Disposable.fromRunnable(this::retireParkedPull);

        /** The own pull stage the background pull loop is currently parked on. */
        volatile CompletableFuture<Boolean> pullTarget;

        volatile Object value;

        /** Buffer to make sure the state doesn't change between {@link #hasNext()} and {@link #next()}. */
        Object buf;

        MostRecentIterator(CompositeDisposable canceller, Object initialValue) {
            this.canceller = canceller;
            this.value = initialValue;
        }

        void retireParkedPull() {
            var parked = pullTarget;
            if (parked != null) {
                parked.cancel(true);
            }
        }

        void onNext(T item) {
            value = NotificationLite.next(item);
        }

        void onComplete() {
            value = NotificationLite.complete();
        }

        void onError(Throwable e) {
            value = NotificationLite.error(e);
        }

        @Override
        public boolean hasNext() {
            buf = value;
            return !NotificationLite.isComplete(buf);
        }

        @Override
        public T next() {
            try {
                // if hasNext wasn't called before calling next.
                if (buf == null) {
                    buf = value;
                }
                if (NotificationLite.isComplete(buf)) {
                    throw new NoSuchElementException();
                }
                if (NotificationLite.isError(buf)) {
                    throw ExceptionHelper.wrapOrThrow(NotificationLite.getError(buf));
                }
                return NotificationLite.getValue(buf);
            } finally {
                buf = null;
            }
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
            }
        }

        @Override
        public boolean isDisposed() {
            return canceller.isDisposed();
        }
    }
}
