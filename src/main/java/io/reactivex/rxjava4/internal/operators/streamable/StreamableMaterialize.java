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

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Notification;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

public record StreamableMaterialize<T>(Streamable<T> source)
implements Streamable<Notification<T>>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull Notification<T>> stream(@NonNull StreamerCancellation cancellation) {
        return new MaterializeStreamer<>(source.stream(cancellation));
    }

    /**
     * Relays each upstream item wrapped into a {@code Notification#createOnNext} and turns the
     * terminal signal into one last item, {@code Notification#createOnError} or
     * {@code Notification#createOnComplete}, after which the sequence completes without
     * pulling the upstream any further.
     */
    static final class MaterializeStreamer<T> implements Streamer<Notification<T>> {

        final Streamer<T> upstream;

        /** The terminal notification while it is the current item, {@code null} for an ordinary item. */
        volatile Notification<T> terminal;

        volatile boolean done;

        MaterializeStreamer(Streamer<T> upstream) {
            this.upstream = upstream;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (done) {
                return NEXT_FALSE;
            }
            var stage = upstream.next();
            if (stage == NEXT_TRUE) {
                return stage;
            }
            var cf = new CompletableFuture<Boolean>();
            stage.whenComplete((v, e) -> {
                if (e != null) {
                    terminal = Notification.createOnError(e);
                } else
                if (v) {
                    cf.complete(true);
                    return;
                } else {
                    terminal = Notification.createOnComplete();
                }
                done = true;
                cf.complete(true);
            });
            return cf;
        }

        @Override
        public @NonNull Notification<T> current() {
            var t = terminal;
            return t != null ? t : Notification.createOnNext(upstream.current());
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            return upstream.finish();
        }
    }
}
