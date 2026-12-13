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

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

public record StreamableDoAfterNext<T>(Streamable<T> source, @NonNull Consumer<? super T> onAfterNext)
implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        return new DoAfterNextStreamer<>(source.stream(cancellation), onAfterNext);
    }

    /**
     * Relays the item handed out by {@code current()} unmodified and remembers it; the consumer
     * is invoked with it when the downstream moves past it, at its next {@code next()} call
     * before the pull is relayed to the upstream, or at its {@code finish()} call.
     */
    static final class DoAfterNextStreamer<T> implements Streamer<T> {

        final Streamer<T> upstream;

        final Consumer<? super T> onAfterNext;

        /** The item handed out last that the downstream has not moved past yet. */
        final AtomicReference<T> pending;

        DoAfterNextStreamer(Streamer<T> upstream, Consumer<? super T> onAfterNext) {
            this.upstream = upstream;
            this.onAfterNext = onAfterNext;
            this.pending = new AtomicReference<>();
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var item = pending.getAndSet(null);
            if (item != null) {
                try {
                    onAfterNext.accept(item);
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    return CompletableFuture.failedStage(ex);
                }
            }
            return upstream.next();
        }

        @Override
        public @NonNull T current() {
            var item = upstream.current();
            pending.lazySet(item);
            return item;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            var item = pending.getAndSet(null);
            if (item == null) {
                return upstream.finish();
            }
            try {
                onAfterNext.accept(item);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                var cf = new CompletableFuture<Void>();
                upstream.finish().whenComplete((_, e) -> cf.completeExceptionally(ExceptionHelper.unwrapAndCombine(e, ex)));
                return cf;
            }
            return upstream.finish();
        }
    }
}
