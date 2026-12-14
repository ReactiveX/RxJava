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
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.reactivex.rxjava4.core.Notification;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

/**
 * A background puller over a {@link Streamable} that keeps only the latest pulled item available to
 * the {@link Iterator}, the pull-model port of {@code BlockingFlowableLatest}: the pull loop runs on
 * a virtual thread of {@link Executors#newVirtualThreadPerTaskExecutor()} and overwrites an
 * unconsumed item with the next one, so values may be skipped when the source produces them faster
 * than the iterator consumes them, while errors and the completion are never skipped.
 * @param <T> the element type of the source
 */
public final class StreamableBlockingLatest<T> implements Iterable<T> {

    final Streamable<T> source;

    public StreamableBlockingLatest(Streamable<T> source) {
        this.source = source;
    }

    @Override
    public Iterator<T> iterator() {
        var canceller = new CompositeDisposable();
        var iterator = new LatestIterator<T>(canceller);
        var future = CompletableFuture.runAsync(() -> {
            var streamer = source.stream(canceller);
            Throwable finallyCrash = null;
            Notification<T> terminal = null;
            try {
                try {
                    while (!canceller.isDisposed()) {
                        if (!streamer.awaitNext()) {
                            terminal = Notification.createOnComplete();
                            break;
                        }
                        iterator.onNotification(Notification.createOnNext(Objects.requireNonNull(streamer.current(),
                                "The upstream Streamable " + source.getClass() + " produced a null element!")));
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
                finallyCrash = ExceptionHelper.unwrapAndCombine(crash, finallyCrash);
            }
            if (terminal != null) {
                // the sequence completed: relay the end; a finish crash has nowhere to go
                iterator.onNotification(terminal);
                if (finallyCrash != null) {
                    RxJavaPlugins.onError(finallyCrash);
                }
                return;
            }
            if (canceller.isDisposed()) {
                // the iteration was cancelled: unblock a waiting hasNext() and report the end;
                // a finish crash has nowhere to go, cancellation interruptions are expected
                if (finallyCrash != null && !(finallyCrash instanceof InterruptedException)
                        && !(finallyCrash instanceof CancellationException)) {
                    RxJavaPlugins.onError(finallyCrash);
                }
                iterator.onNotification(Notification.createOnComplete());
                return;
            }
            iterator.onNotification(Notification.createOnError(finallyCrash));
        }, Executors.newVirtualThreadPerTaskExecutor());
        canceller.add(Disposable.fromFuture(future));
        return iterator;
    }

    /** Iterator of the latest notification, ported from {@code LatestSubscriberIterator}. */
    static final class LatestIterator<T> implements Iterator<T>, Disposable {

        final CompositeDisposable canceller;

        final Semaphore notify = new Semaphore(0);

        final AtomicReference<Notification<T>> value = new AtomicReference<>();

        final AtomicBoolean once = new AtomicBoolean();

        Notification<T> iteratorNotification;

        LatestIterator(CompositeDisposable canceller) {
            this.canceller = canceller;
        }

        void onNotification(Notification<T> n) {
            if (value.getAndSet(n) == null) {
                notify.release();
            }
        }

        @Override
        public boolean hasNext() {
            if (iteratorNotification != null && iteratorNotification.isOnError()) {
                throw ExceptionHelper.wrapOrThrow(iteratorNotification.getError());
            }
            if (iteratorNotification == null || iteratorNotification.isOnNext()) {
                if (iteratorNotification == null) {
                    try {
                        notify.acquire();
                    } catch (InterruptedException ex) {
                        dispose();
                        iteratorNotification = Notification.createOnError(ex);
                        throw ExceptionHelper.wrapOrThrow(ex);
                    }

                    Notification<T> n = value.getAndSet(null);
                    iteratorNotification = n;
                    if (n.isOnError()) {
                        throw ExceptionHelper.wrapOrThrow(n.getError());
                    }
                }
            }
            return iteratorNotification.isOnNext();
        }

        @Override
        public T next() {
            if (hasNext()) {
                if (iteratorNotification.isOnNext()) {
                    T v = iteratorNotification.getValue();
                    iteratorNotification = null;
                    return v;
                }
            }
            throw new NoSuchElementException();
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException("Read-only iterator.");
        }

        @Override
        public void dispose() {
            if (once.compareAndSet(false, true)) {
                canceller.dispose();
            }
        }

        @Override
        public boolean isDisposed() {
            return canceller.isDisposed();
        }
    }
}
