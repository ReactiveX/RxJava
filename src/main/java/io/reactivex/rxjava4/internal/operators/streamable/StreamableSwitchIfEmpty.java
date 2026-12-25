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

import static io.reactivex.rxjava4.internal.operators.streamable.StreamableHelper.forward;
import static io.reactivex.rxjava4.internal.operators.streamable.StreamableHelper.whenBoth;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

/**
 * Consume the main {@code Streamable} and, only if it turned out to be empty,
 * consume the alternate {@code Streamable}.
 * @param <T> the element type of the main and alternate sequences
 * @param source the upstream sequence
 * @param other the alternate {@code Streamable} to consume when the current one is empty
 */
public record StreamableSwitchIfEmpty<T>(
        Streamable<T> source,
        Streamable<? extends T> other
) implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        return new SwitchIfEmptyStreamer<>(source.stream(cancellation.derive()), other, cancellation);
    }

    static final class SwitchIfEmptyStreamer<T> implements Streamer<T> {

        final Streamer<T> upstream;

        final Streamable<? extends T> other;

        final StreamerCancellation cancellation;

        Streamer<? extends T> fallback;

        boolean switched;

        boolean hasItems;

        /// The sequence was ended by the downstream or the cancellation was disposed,
        /// so a settlement arriving afterwards is absorbed and the fallback is not
        /// subscribed.
        volatile boolean ended;

        SwitchIfEmptyStreamer(Streamer<T> upstream, Streamable<? extends T> other,
                StreamerCancellation cancellation) {
            this.upstream = upstream;
            this.other = other;
            this.cancellation = cancellation;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (switched) {
                return fallback.next();
            }
            if (hasItems) {
                return upstream.next();
            }
            if (ended || cancellation.isDisposed()) {
                return CompletableFuture.failedFuture(new CancellationException());
            }
            var result = new CompletableFuture<Boolean>();
            upstream.next().whenComplete((hasItem, ex) -> {
                if (ex != null) {
                    result.completeExceptionally(ex);
                } else
                if (ended || cancellation.isDisposed()) {
                    // the end arrived while the pull was in flight: the outcome is
                    // dropped and the fallback is not subscribed
                    result.completeExceptionally(new CancellationException());
                } else
                if (hasItem) {
                    hasItems = true;
                    result.complete(true);
                } else {
                    switched = true;
                    fallback = other.stream(cancellation.derive());
                    forward(fallback.next(), result);
                }
            });
            return result;
        }

        @Override
        public @NonNull T current() {
            return switched ? fallback.current() : upstream.current();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            ended = true;
            if (switched) {
                return whenBoth(upstream.finish(), fallback.finish());
            }
            return upstream.finish();
        }
    }
}
