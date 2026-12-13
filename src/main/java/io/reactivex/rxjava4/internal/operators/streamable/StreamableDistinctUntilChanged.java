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
import java.util.function.BiConsumer;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.BiPredicate;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

public record StreamableDistinctUntilChanged<T, K>(
        Streamable<T> source,
        Function<? super T, ? extends K> keySelector,
        BiPredicate<? super K, ? super K> comparer)
implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        return new DistinctUntilChangedStreamer<>(source.stream(cancellation), keySelector, comparer);
    }

    static final class DistinctUntilChangedStreamer<T, K>
    extends AtomicInteger implements Streamer<T>, BiConsumer<Boolean, Throwable> {

        @Serial
        private static final long serialVersionUID = 7713298520154876390L;

        final Streamer<T> upstream;

        final Function<? super T, ? extends K> keySelector;

        final BiPredicate<? super K, ? super K> comparer;

        CompletableFuture<Boolean> waiter;

        K last;

        boolean hasValue;

        DistinctUntilChangedStreamer(Streamer<T> upstream,
                Function<? super T, ? extends K> keySelector,
                BiPredicate<? super K, ? super K> comparer) {
            this.upstream = upstream;
            this.keySelector = keySelector;
            this.comparer = comparer;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var w = new CompletableFuture<Boolean>();
            waiter = w;
            drain();
            return w;
        }

        void drain() {
            for (;;) {
                var nextStage = upstream.next().toCompletableFuture();
                var state = nextStage.state();
                if (state == State.RUNNING) {
                    set(1);
                    nextStage.whenComplete(this);
                    if (compareAndSet(1, 0)) {
                        return;
                    }
                    state = nextStage.state();
                }

                if (state == State.SUCCESS) {
                    if (nextStage.getNow(false)) {
                        var item = upstream.current();
                        K key;
                        try {
                            key = Objects.requireNonNull(keySelector.apply(item));
                            if (!hasValue || !comparer.test(last, key)) {
                                hasValue = true;
                                last = key;
                                waiter.complete(true);
                                return;
                            }
                            last = key;
                            // same key as the previous one, consume the item internally
                        } catch (Throwable ex) {
                            Exceptions.throwIfFatal(ex);
                            waiter.completeExceptionally(ex);
                            return;
                        }
                    } else {
                        waiter.complete(false);
                        return;
                    }
                } else {
                    waiter.completeExceptionally(state == State.CANCELLED ? new CancellationException() : nextStage.exceptionNow());
                    return;
                }
            }
        }

        @Override
        public void accept(Boolean t, Throwable u) {
            if (!compareAndSet(1, 2)) {
                if (u != null) {
                    waiter.completeExceptionally(u);
                } else {
                    if (t) {
                        var item = upstream.current();
                        K key;
                        try {
                            key = Objects.requireNonNull(keySelector.apply(item));
                            if (!hasValue || !comparer.test(last, key)) {
                                hasValue = true;
                                last = key;
                                waiter.complete(true);
                            } else {
                                last = key;
                                drain();
                            }
                        } catch (Throwable ex) {
                            Exceptions.throwIfFatal(ex);
                            waiter.completeExceptionally(ex);
                            return;
                        }
                    } else {
                        waiter.complete(false);
                    }
                }
            }
        }

        @Override
        public @NonNull T current() {
            return upstream.current();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            return upstream.finish();
        }
    }
}
