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
            try {
                try {
                    while (!canceller.isDisposed()) {
                        if (!streamer.awaitNext()) {
                            completed = true;
                            break;
                        }
                        iterator.onNext(Objects.requireNonNull(streamer.current(),
                                "The upstream Streamable " + source.getClass() + " produced a null element!"));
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
            if (completed) {
                // the sequence completed: remember the end; a finish crash has nowhere to go
                iterator.onComplete();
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

        volatile Object value;

        /** Buffer to make sure the state doesn't change between {@link #hasNext()} and {@link #next()}. */
        Object buf;

        MostRecentIterator(CompositeDisposable canceller, Object initialValue) {
            this.canceller = canceller;
            this.value = initialValue;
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
            }
        }

        @Override
        public boolean isDisposed() {
            return canceller.isDisposed();
        }
    }
}
