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

import java.io.Serial;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future.State;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import io.reactivex.rxjava4.annotations.*;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.internal.disposables.DisposableOnly;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Signals the single upstream item as the success value of a {@code Maybe}; an empty upstream
 * results in an empty {@code Maybe} and an upstream with more than one item fails with an
 * {@link IllegalArgumentException}.
 * @param <T> the upstream value type
 */
public final class StreamableSingleMaybe<T>
extends Maybe<T> implements HasUpstreamStreamableSource<T> {

    final Streamable<T> source;

    public StreamableSingleMaybe(Streamable<T> source) {
        this.source = source;
    }

    @Override
    public @NonNull Streamable<@NonNull T> source() {
        return source;
    }

    @Override
    protected void subscribeActual(@NonNull MaybeObserver<? super @NonNull T> observer) {
        var cancellation = new CompositeDisposable();
        var drainer = new SingleMaybeStreamer<T>(observer, cancellation);
        observer.onSubscribe(drainer);
        drainer.upstream = source.stream(cancellation);
        drainer.drain();
    }

    static final class SingleMaybeStreamer<T>
    extends AtomicInteger
    implements BiConsumer<Object, Throwable>, DisposableOnly {

        @Serial
        private static final long serialVersionUID = 3940528637565393453L;

        final MaybeObserver<? super T> downstream;

        final DisposableStreamerCancellation cancellation;

        Streamer<T> upstream;

        T current;

        boolean hasValue;

        Throwable nextFailure;

        volatile boolean done;

        SingleMaybeStreamer(
                MaybeObserver<? super T> downstream,
                DisposableStreamerCancellation cancellation) {
            this.downstream = downstream;
            this.cancellation = cancellation;
        }

        void drain() {
            for (;;) {
                if (done) {
                    StreamableHelper.whenComplete(upstream.finish(), this);
                    return;
                } else {
                    var upstreamNext = upstream.next().toCompletableFuture();

                    var state = upstreamNext.state();

                    if (state == State.RUNNING) {
                        set(1);
                        upstreamNext.whenComplete(this);
                        if (compareAndSet(1, 0)) {
                            return;
                        }
                        state = upstreamNext.state();
                    }

                    if (state == State.SUCCESS) {
                        if (upstreamNext.getNow(false)) {
                            try {
                                var value = Objects.requireNonNull(upstream.current(), "The upstream signalled a null value");
                                if (hasValue) {
                                    nextFailure = new IllegalArgumentException("Sequence contains more than one element!");
                                    done = true;
                                    StreamableHelper.whenComplete(upstream.finish(), this);
                                    return;
                                }
                                current = value;
                                hasValue = true;
                            } catch (Throwable ex) {
                                Exceptions.throwIfFatal(ex);
                                nextFailure = ex;
                                done = true;
                                StreamableHelper.whenComplete(upstream.finish(), this);
                                return;
                            }
                        } else {
                            done = true;
                            StreamableHelper.whenComplete(upstream.finish(), this);
                            return;
                        }
                    } else {
                        nextFailure = state == State.CANCELLED ? new CancellationException() : upstreamNext.exceptionNow();
                        done = true;
                        StreamableHelper.whenComplete(upstream.finish(), this);
                        return;
                    }
                }
            }
        }

        @Override
        public void accept(Object t, Throwable u) {
            if (done) {
                if (cancellation.isDisposed()) {
                    // The downstream was disposed while the outcome was in flight;
                    // absorb the settle instead of delivering a terminal event to
                    // the disposed observer.
                    return;
                }
                if (u != null || nextFailure != null) {
                    downstream.onError(ExceptionHelper.unwrapAndCombine(nextFailure, u));
                } else {
                    if (hasValue) {
                        downstream.onSuccess(current);
                    } else {
                        downstream.onComplete();
                    }
                }
            } else {
                if (!compareAndSet(1, 2)) {
                    if (u != null) {
                        nextFailure = u;
                        done = true;
                        drain();
                    } else {
                        if ((Boolean)t) {
                            try {
                                var value = Objects.requireNonNull(upstream.current(), "The upstream signalled a null value");
                                if (hasValue) {
                                    nextFailure = new IllegalArgumentException("Sequence contains more than one element!");
                                    done = true;
                                } else {
                                    current = value;
                                    hasValue = true;
                                }
                            } catch (Throwable ex) {
                                Exceptions.throwIfFatal(ex);
                                nextFailure = ex;
                                done = true;
                            }
                        } else {
                            done = true;
                        }
                        drain();
                    }
                }
            }
        }

        @Override
        public void dispose() {
            cancellation.dispose();
        }
    }
}
