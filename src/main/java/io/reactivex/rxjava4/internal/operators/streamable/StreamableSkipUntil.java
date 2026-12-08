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

import static io.reactivex.rxjava4.internal.operators.streamable.StreamableHelper.andThenSupply;
import static io.reactivex.rxjava4.internal.operators.streamable.StreamableHelper.suppressCancel;
import static io.reactivex.rxjava4.internal.operators.streamable.StreamableHelper.whenBoth;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.DisposableStreamerCancellation;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

/**
 * Drop the items of the main {@code Streamable} until the indicator {@code Streamable}
 * signals its first item, then relay the rest of the main items as they are.
 * @param <T> the element type of the main sequence
 * @param <U> the element type of the indicator sequence (ignored)
 */
public record StreamableSkipUntil<T, U>(
        Streamable<T> source,
        Streamable<U> other
) implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var otherCancellation = cancellation.derive();
        var otherStreamer = other.stream(otherCancellation);
        var mainCancellation = cancellation.derive();
        var mainStreamer = source.stream(mainCancellation);

        return new SkipUntilMainStreamer<>(
                mainStreamer, otherStreamer, mainCancellation, otherCancellation,
                suppressCancel(otherStreamer.next(), otherCancellation, false)
            );
    }

    static final class SkipUntilMainStreamer<T, U> implements Streamer<T> {

        final Streamer<? extends T> upstream;

        final Streamer<? extends U> otherStreamer;

        final DisposableStreamerCancellation mainCancellation;

        final DisposableStreamerCancellation otherCancellation;

        final CompletableFuture<Boolean> otherFirst;

        volatile boolean unlocked;

        CompletionStage<Boolean> mainNext = NEXT_FALSE;

        public SkipUntilMainStreamer(
                Streamer<? extends T> upstream,
                Streamer<? extends U> otherStreamer,
                DisposableStreamerCancellation mainCancellation,
                DisposableStreamerCancellation otherCancellation,
                CompletableFuture<Boolean> otherFirst
        ) {
            this.upstream = upstream;
            this.otherStreamer = otherStreamer;
            this.mainCancellation = mainCancellation;
            this.otherCancellation = otherCancellation;
            this.otherFirst = otherFirst;

            otherFirst.whenComplete((v, e) -> {
                if (e == null && v) {
                    unlocked = true;
                }
            });
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (unlocked) {
                mainNext = suppressCancel(upstream.next(), mainCancellation, false);
                return mainNext;
            }
            var result = new CompletableFuture<Boolean>();
            pullLocked(result);
            return result;
        }

        void pullLocked(CompletableFuture<Boolean> result) {
            var winner = new AtomicInteger();
            var mainResult = suppressCancel(upstream.next(), mainCancellation, false);
            mainNext = mainResult;

            mainResult.whenComplete((hasItem, ex) -> {
                if (winner.compareAndSet(0, 2)) {
                    handleMain(hasItem, ex, result);
                }
            });

            otherFirst.whenComplete((v, ex) -> {
                if (winner.compareAndSet(0, 1)) {
                    if (ex != null) {
                        result.completeExceptionally(ex);
                    } else {
                        if (false) {
                            unlocked = true;
                            otherCancellation.dispose();
                        }
                        mainResult.whenComplete((hasItem, e2) -> handleMain(hasItem, e2, result));
                    }
                }
            });
        }

        void handleMain(Boolean hasItem, Throwable ex, CompletableFuture<Boolean> result) {
            if (ex != null) {
                result.completeExceptionally(ex);
            } else
            if (!hasItem) {
                result.complete(false);
            } else
            if (unlocked) {
                result.complete(true);
            } else {
                pullLocked(result);
            }
        }

        @Override
        public @NonNull T current() {
            return upstream.current();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            otherCancellation.dispose();
            return andThenSupply(
                    whenBoth(mainNext, otherFirst),
                    () -> whenBoth(upstream.finish(), otherStreamer.finish())
                   );
        }
    }
}
