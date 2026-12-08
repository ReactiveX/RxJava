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

import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.Future.State;

import io.reactivex.rxjava4.annotations.*;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.BiFunction;
import io.reactivex.rxjava4.functions.Supplier;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Applies the accumulator callback to the upstream items sequentially and relays each
 * intermediate accumulated value to the downstream; without a seed, the first upstream
 * item is relayed as is, with a seed, the first emission is the seed applied to the
 * first upstream item. An empty upstream is relayed as an empty sequence either way.
 * @param <T> the upstream value type
 * @param <R> the accumulator and output type
 * @param source the upstream sequence
 * @param seedSupplier the function that produces a seed per streamer
 * @param accumulator the callback that combines the previously accumulated value with the current upstream item
 */
public record StreamableScan<T, R>(
        Streamable<T> source,
        @Nullable Supplier<? extends R> seedSupplier,
        BiFunction<? super R, ? super T, ? extends R> accumulator
) implements Streamable<R>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull R> stream(@NonNull StreamerCancellation cancellation) {
        return new ScanStreamer<>(source.stream(cancellation), seedSupplier, accumulator);
    }

    static final class ScanStreamer<T, R>
    implements Streamer<R>, java.util.function.Function<Boolean, Boolean> {

        final Streamer<T> upstream;

        final Supplier<? extends R> seedSupplier;

        final BiFunction<? super R, ? super T, ? extends R> accumulator;

        R value;

        boolean hasValue;

        ScanStreamer(Streamer<T> upstream, Supplier<? extends R> seedSupplier,
                BiFunction<? super R, ? super T, ? extends R> accumulator) {
            this.upstream = upstream;
            this.seedSupplier = seedSupplier;
            this.accumulator = accumulator;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var stage = upstream.next();
            if (stage instanceof CompletableFuture<Boolean> cf) {
                if (cf.state() == State.SUCCESS) {
                    if (cf.getNow(false)) {
                        try {
                            value = accumulate(upstream.current());
                        } catch (Throwable ex) {
                            Exceptions.throwIfFatal(ex);
                            return CompletableFuture.failedFuture(ex);
                        }
                        return NEXT_TRUE;
                    }
                    return NEXT_FALSE;
                }
            }

            return stage.thenApply(this);
        }

        @Override
        public Boolean apply(Boolean e) {
            if (e) {
                try {
                    value = accumulate(upstream.current());
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    throw ExceptionHelper.wrapOrThrow(ex);
                }
                return true;
            }
            return false;
        }

        @SuppressWarnings("unchecked")
        R accumulate(T item) throws Throwable {
            if (hasValue) {
                value = Objects.requireNonNull(accumulator.apply(value, item), "The accumulator returned a null value");
                return value;
            }
            if (seedSupplier != null) {
                var seed = Objects.requireNonNull(seedSupplier.get(), "The seedSupplier returned a null value");
                value = Objects.requireNonNull(accumulator.apply(seed, item), "The accumulator returned a null value");
            } else {
                // the unseeded variant is only ever instantiated with R == T
                value = (R)Objects.requireNonNull(item, "The upstream signalled a null value");
            }
            hasValue = true;
            return value;
        }

        @Override
        public @NonNull R current() {
            return value;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            value = null;
            return upstream.finish();
        }
    }
}
