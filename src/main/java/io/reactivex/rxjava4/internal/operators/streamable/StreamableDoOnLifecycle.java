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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Action;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.functions.LongConsumer;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

public record StreamableDoOnLifecycle<T>(
        Streamable<T> source,
        @NonNull Consumer<? super StreamerCancellation> onSubscribe,
        @NonNull LongConsumer onRequest,
        @NonNull Action onCancel)
implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var upstream = source.stream(cancellation);
        try {
            onSubscribe.accept(cancellation);
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            return StreamableError.createFailed(ex);
        }
        var streamer = new DoOnLifecycleStreamer<>(upstream, onRequest, onCancel, cancellation);
        // if the cancellation is already disposed, add() disposes the streamer and the action runs
        cancellation.add(streamer);
        return streamer;
    }

    /**
     * Reports every pull relayed to the upstream to {@code onRequest} with the amount 1 (the pull
     * model has no request amounts), runs {@code onCancel} when the downstream disposes the
     * {@code StreamerCancellation}, and deregisters itself when a terminal signal was relayed or
     * the stream was finished because disposing the cancellation afterwards is not a cancellation
     * of this stream anymore.
     */
    static final class DoOnLifecycleStreamer<T> implements Streamer<T>, Disposable {

        final Streamer<T> upstream;

        final LongConsumer onRequest;

        final Action onCancel;

        final StreamerCancellation cancellation;

        final AtomicBoolean once;

        DoOnLifecycleStreamer(Streamer<T> upstream, LongConsumer onRequest, Action onCancel,
                StreamerCancellation cancellation) {
            this.upstream = upstream;
            this.onRequest = onRequest;
            this.onCancel = onCancel;
            this.cancellation = cancellation;
            this.once = new AtomicBoolean();
        }

        @Override
        public boolean isDisposed() {
            return once.get();
        }

        @Override
        public void dispose() {
            if (once.compareAndSet(false, true)) {
                try {
                    onCancel.run();
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    RxJavaPlugins.onError(ex);
                }
            }
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            try {
                onRequest.accept(1L);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                return CompletableFuture.failedStage(ex);
            }
            var stage = upstream.next();
            if (stage == NEXT_TRUE) {
                return stage;
            }
            return stage.whenComplete((_, _) -> cancellation.delete(this));
        }

        @Override
        public @NonNull T current() {
            return upstream.current();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            cancellation.delete(this);
            return upstream.finish();
        }
    }
}
