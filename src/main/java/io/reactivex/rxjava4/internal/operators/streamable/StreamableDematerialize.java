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

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Notification;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

public record StreamableDematerialize<T, R>(Streamable<T> source,
        @NonNull Function<? super T, Notification<R>> selector)
implements Streamable<R>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull R> stream(@NonNull StreamerCancellation cancellation) {
        return new DematerializeStreamer<>(source.stream(cancellation), selector);
    }

    /**
     * Applies the selector to each upstream item: an {@code onNext} notification yields its value
     * as the current item, an {@code onError} or {@code onComplete} notification terminates the
     * sequence and the upstream is not pulled any further.
     */
    static final class DematerializeStreamer<T, R> implements Streamer<R> {

        final Streamer<T> upstream;

        final Function<? super T, Notification<R>> selector;

        /** The value of the current {@code onNext} notification. */
        volatile R current;

        volatile boolean done;

        DematerializeStreamer(Streamer<T> upstream, Function<? super T, Notification<R>> selector) {
            this.upstream = upstream;
            this.selector = selector;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (done) {
                return NEXT_FALSE;
            }
            var stage = upstream.next();
            if (stage == NEXT_TRUE) {
                return select();
            }
            return stage.thenCompose(v -> {
                if (v) {
                    return select();
                }
                done = true;
                return NEXT_FALSE;
            });
        }

        @NonNull
        CompletionStage<Boolean> select() {
            Notification<R> notification;
            try {
                notification = Objects.requireNonNull(selector.apply(upstream.current()), "The selector returned a null Notification");
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                done = true;
                return CompletableFuture.failedStage(ex);
            }
            if (notification.isOnNext()) {
                current = notification.getValue();
                return NEXT_TRUE;
            }
            done = true;
            if (notification.isOnError()) {
                return CompletableFuture.failedStage(notification.getError());
            }
            return NEXT_FALSE;
        }

        @Override
        public @NonNull R current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            return upstream.finish();
        }
    }
}
