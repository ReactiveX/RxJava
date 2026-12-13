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
import java.util.concurrent.*;
import java.util.concurrent.Future.State;
import java.util.concurrent.atomic.AtomicInteger;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.*;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

/**
 * Reduces all upstream items into a single accumulated value and emits it as the
 * one and only item of the sequence; an empty upstream emits the seed value.
 * @param <T> the upstream value type
 * @param <R> the accumulator and output type
 * @param source the upstream sequence
 * @param seedSupplier provides the initial accumulator value for each individual streamer
 * @param reducer the callback that combines the previously accumulated value with the current upstream item
 */
public record StreamableReduce<T, R>(
        Streamable<T> source,
        Supplier<? extends R> seedSupplier,
        BiFunction<? super R, ? super T, ? extends R> reducer
) implements Streamable<R>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull R> stream(@NonNull StreamerCancellation cancellation) {
        R storage;
        try {
            storage = Objects.requireNonNull(seedSupplier.get());
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            return StreamableError.createFailed(ex);
        }
        return new ReduceStreamer<>(source.stream(cancellation), storage, reducer);
    }

    static final class ReduceStreamer<T, R>
    extends AtomicInteger
    implements Streamer<R>, java.util.function.BiConsumer<Object, Throwable> {

        @Serial
        private static final long serialVersionUID = -4738291056723498501L;

        final Streamer<T> upstream;

        final BiFunction<? super R, ? super T, ? extends R> reducer;

        final CompletableFuture<Boolean> nextReady;

        final CompletableFuture<Void> finishReady;

        R storage;

        boolean once;

        volatile boolean done;

        ReduceStreamer(Streamer<T> upstream, R storage, BiFunction<? super R, ? super T, ? extends R> reducer) {
            this.upstream = upstream;
            this.storage = storage;
            this.reducer = reducer;
            this.nextReady = new CompletableFuture<>();
            this.finishReady = new CompletableFuture<>();
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (!once) {
                once = true;
                drain();
                return nextReady;
            }
            return NEXT_FALSE;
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
                                storage = Objects.requireNonNull(
                                        reducer.apply(storage, upstream.current()),
                                        "The reducer returned a null value");
                            } catch (Throwable ex) {
                                Exceptions.throwIfFatal(ex);
                                nextReady.completeExceptionally(ex);
                                return;
                            }
                        } else {
                            nextReady.complete(true);
                            return;
                        }
                    } else {
                        nextReady.completeExceptionally(state == State.CANCELLED ? new CancellationException() : upstreamNext.exceptionNow());
                        return;
                    }
                }
            }
        }

        @Override
        public void accept(Object t, Throwable u) {
            if (done) {
                if (u != null) {
                    finishReady.completeExceptionally(u);
                } else {
                    finishReady.complete(null);
                }
            } else {
                if (!compareAndSet(1, 2)) {
                    if (u != null) {
                        nextReady.completeExceptionally(u);
                    } else
                    if ((Boolean)t) {
                        try {
                            storage = Objects.requireNonNull(
                                    reducer.apply(storage, upstream.current()),
                                    "The reducer returned a null value");
                        } catch (Throwable ex) {
                            Exceptions.throwIfFatal(ex);
                            nextReady.completeExceptionally(ex);
                            return;
                        }
                        drain();
                    } else {
                        nextReady.complete(true);
                    }
                }
            }
        }

        @Override
        public @NonNull R current() {
            return storage;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            done = true;
            drain();
            return finishReady;
        }
    }
}
