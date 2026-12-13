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

import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Action;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

public record StreamableDoOnCancel<T>(Streamable<T> source, @NonNull Action onCancel)
implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var streamer = new DoOnCancelStreamer<>(source.stream(cancellation), onCancel, cancellation);
        // if the cancellation is already disposed, add() disposes the streamer and the action runs
        cancellation.add(streamer);
        return streamer;
    }

    /**
     * Registers itself with the {@code StreamerCancellation} so that its disposal runs the action,
     * and removes itself when a terminal signal was relayed or the stream was finished because
     * disposing the cancellation afterwards is not a cancellation of this stream anymore.
     */
    static final class DoOnCancelStreamer<T> implements Streamer<T>, Disposable {

        final Streamer<T> upstream;

        final Action onCancel;

        final StreamerCancellation cancellation;

        final AtomicBoolean once;

        DoOnCancelStreamer(Streamer<T> upstream, Action onCancel, StreamerCancellation cancellation) {
            this.upstream = upstream;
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
