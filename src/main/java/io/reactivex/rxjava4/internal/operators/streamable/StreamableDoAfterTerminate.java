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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Action;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

public record StreamableDoAfterTerminate<T>(Streamable<T> source, @NonNull Action onAfterTerminate)
implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        return new DoAfterTerminateStreamer<>(source.stream(cancellation), onAfterTerminate, cancellation);
    }

    /**
     * Relays the outcome of each pull as-is and notes when a terminal signal, the normal completion
     * or a failure other than the cancellation of this stream, was relayed; the action is invoked
     * in {@code finish()} after the upstream's {@code finish()} stage completed if so.
     */
    static final class DoAfterTerminateStreamer<T> implements Streamer<T>, BiConsumer<Boolean, Throwable> {

        final Streamer<T> upstream;

        final Action onAfterTerminate;

        final StreamerCancellation cancellation;

        final AtomicBoolean terminated;

        DoAfterTerminateStreamer(Streamer<T> upstream, Action onAfterTerminate, StreamerCancellation cancellation) {
            this.upstream = upstream;
            this.onAfterTerminate = onAfterTerminate;
            this.cancellation = cancellation;
            this.terminated = new AtomicBoolean();
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var stage = upstream.next();
            if (stage == NEXT_TRUE) {
                return stage;
            }
            return stage.whenComplete(this);
        }

        @Override
        public void accept(Boolean value, Throwable error) {
            if (error != null) {
                if (!(cancellation.isDisposed() && StreamableHelper.isCancellation(error))) {
                    terminated.set(true);
                }
            } else
            if (!value) {
                terminated.set(true);
            }
        }

        @Override
        public @NonNull T current() {
            return upstream.current();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            if (!terminated.get()) {
                return upstream.finish();
            }
            var cf = new CompletableFuture<Void>();
            upstream.finish().whenComplete((_, e) -> {
                try {
                    onAfterTerminate.run();
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    e = ExceptionHelper.unwrapAndCombine(e, ex);
                }
                if (e != null) {
                    cf.completeExceptionally(e);
                } else {
                    cf.complete(null);
                }
            });
            return cf;
        }
    }
}
