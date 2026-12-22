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
import java.util.concurrent.atomic.AtomicBoolean;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.annotations.Nullable;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Applies a timeout policy to the upstream {@link Streamable} based on per-item (and optionally
 * per-subscription) indicator {@code Streamable}s: the first emission of the indicator armed for
 * the current upstream item indicates the next item didn't arrive in time and the operator
 * switches to the fallback {@code Streamable}; an indicator turning out to be empty disarms
 * the timeout for the next item.
 * @param <T> the upstream value type
 * @param <U> the element type of the first-item indicator (ignored)
 * @param <V> the element type of the per-item indicators (ignored)
 * @param source the upstream sequence
 * @param firstTimeoutIndicator the optional indicator for the time window of the first upstream item,
 *                              {@code null} to not time out the first item
 * @param itemTimeoutIndicator the function that returns the indicator for the time window of the
 *                             item following the one it is invoked with
 * @param fallback the {@code Streamable} to switch to when an indicator fires
 */
public record StreamableTimeoutIndicator<T, U, V>(
        Streamable<T> source,
        Streamable<U> firstTimeoutIndicator,
        Function<? super T, ? extends Streamable<V>> itemTimeoutIndicator,
        Streamable<? extends T> fallback)
implements Streamable<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var dc = cancellation.derive();
        var streamer = new TimeoutIndicatorStreamer<>(
                source.stream(dc), dc, cancellation,
                firstTimeoutIndicator, itemTimeoutIndicator, fallback);
        streamer.startFirstTimeout();
        return streamer;
    }

    static final class TimeoutIndicatorStreamer<T, U, V> implements Streamer<T> {

        final Streamer<T> mainStreamer;

        final Disposable mainDisposable;

        final StreamerCancellation downstreamDisposable;

        final Streamable<U> firstTimeoutIndicator;

        final Function<? super T, ? extends Streamable<V>> itemTimeoutIndicator;

        final Streamable<? extends T> fallback;

        final AtomicBoolean mainFinishClaimed = new AtomicBoolean();

        /// Guards [finishIndicator()] so the finish is initiated exactly once.
        final AtomicBoolean indicatorFinishClaimed = new AtomicBoolean();

        /// The currently armed indicator; null when there is none.
        volatile IndicatorPump indicatorPump;

        volatile CompletableFuture<Boolean> timeoutSignal;

        volatile Streamer<? extends T> fallbackStreamer;

        TimeoutIndicatorStreamer(
                Streamer<T> mainStreamer, Disposable mainDisposable, StreamerCancellation downstreamDisposable,
                Streamable<U> firstTimeoutIndicator,
                Function<? super T, ? extends Streamable<V>> itemTimeoutIndicator,
                Streamable<? extends T> fallback) {
            this.mainStreamer = mainStreamer;
            this.mainDisposable = mainDisposable;
            this.downstreamDisposable = downstreamDisposable;
            this.firstTimeoutIndicator = firstTimeoutIndicator;
            this.itemTimeoutIndicator = itemTimeoutIndicator;
            this.fallback = fallback;
        }

        void startFirstTimeout() {
            if (firstTimeoutIndicator != null) {
                arm(firstTimeoutIndicator);
            }
        }

        void arm(Streamable<?> indicatorSource) {
            var ic = downstreamDisposable.derive();
            var pump = new IndicatorPump(indicatorSource.stream(ic), ic);
            if (indicatorFinishClaimed.get()) {
                // the operator finished or is finishing: the indicator is disposed directly, never pulled
                ic.dispose();
                return;
            }
            var cf = new CompletableFuture<Boolean>();
            StreamableHelper.forward(pump.streamer.next(), cf);
            indicatorPump = pump;
            timeoutSignal = cf;
            if (indicatorFinishClaimed.get()) {
                // the operator finished meanwhile: converge the just-armed indicator into its finish
                finishPump(pump);
            }
        }

        void disarm() {
            var pump = indicatorPump;
            if (pump != null) {
                indicatorPump = null;
                pump.cancellation.dispose();
            }
            timeoutSignal = null;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (fallbackStreamer != null) {
                return fallbackStreamer.next();
            }

            var mainNextResume = new CompletableFuture<Boolean>();

            var timeout = timeoutSignal;
            if (timeout != null && timeout.isDone()) {
                var mainNext = new CompletableFuture<Boolean>();
                mainNext.complete(false);
                resolveTimeoutSignal(mainNextResume, timeout, mainNext, false);
                return mainNextResume;
            }

            wireMainPull(mainNextResume, timeout);
            return mainNextResume;
        }

        void wireMainPull(CompletableFuture<Boolean> mainNextResume, CompletableFuture<Boolean> timeout) {
            var mainNext = new CompletableFuture<Boolean>();
            mainNext.whenComplete((hasNext, ex) -> {
                if (mainFinishClaimed.get()) {
                    // an internal timeout or indicator error terminal completes the resume instead
                    return;
                }
                if (mainDisposable.isDisposed() && StreamableHelper.isCancellation(ex)) {
                    mainNextResume.complete(false);
                } else
                if (ex != null) {
                    mainNextResume.completeExceptionally(ex);
                } else
                if (Boolean.TRUE.equals(hasNext)) {
                    // arm the window for the item that follows before relaying this one,
                    // so a subsequent pull sees the window armed
                    rearmAfterItem(mainNextResume, mainNext);
                    if (!mainNextResume.isDone()) {
                        mainNextResume.complete(true);
                    }
                } else {
                    mainNextResume.complete(false);
                }
            });
            if (timeout != null) {
                StreamableHelper.whenEither(mainNext, timeout, winner -> {
                    if (winner == 2) {
                        resolveTimeoutSignal(mainNextResume, timeout, mainNext, true);
                    }
                });
            }
            StreamableHelper.forward(mainStreamer.next(), mainNext);
        }

        void rearmAfterItem(CompletableFuture<Boolean> mainNextResume, CompletableFuture<Boolean> mainNext) {
            disarm();
            T item = mainStreamer.current();

            Streamable<? extends V> indicatorSource;
            try {
                indicatorSource = Objects.requireNonNull(
                        itemTimeoutIndicator.apply(item),
                        "The itemTimeoutIndicator returned a null Streamable.");
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                terminateMainAndFail(mainNextResume, mainNext, ex);
                return;
            }

            arm(indicatorSource);
        }

        void resolveTimeoutSignal(CompletableFuture<Boolean> mainNextResume,
                CompletableFuture<Boolean> timeout, CompletableFuture<Boolean> mainNext, boolean mainPullStarted) {
            Throwable error = null;
            Boolean hasNext = null;
            try {
                hasNext = timeout.getNow(null);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                error = ex;
            }

            if (error != null) {
                terminateMainAndFail(mainNextResume, mainNext, ExceptionHelper.unwrap(error));
                return;
            }

            if (!hasNext) {
                // the indicator turned out to be empty; no timeout for the next item
                timeoutSignal = null;
                if (!mainPullStarted) {
                    wireMainPull(mainNextResume, null);
                }
                return;
            }

            switchToFallback(mainNextResume, mainNext);
        }

        void switchToFallback(CompletableFuture<Boolean> mainNextResume, CompletableFuture<Boolean> mainNext) {
            boolean finishMain = mainFinishClaimed.compareAndSet(false, true);
            mainDisposable.dispose();
            StreamableHelper.andThenSupply(
                    StreamableHelper.suppressValueAndCancel(mainNext, false),
                    () -> finishMain ? mainStreamer.finish() : FINISHED
            ).whenComplete((_, e) -> {
                if (e != null) {
                    mainNextResume.completeExceptionally(e);
                } else
                if (downstreamDisposable.isDisposed()) {
                    mainNextResume.complete(false);
                } else {
                    var f = fallback.stream(downstreamDisposable);
                    fallbackStreamer = f;
                    StreamableHelper.forward(f.next(), mainNextResume);
                }
            });
        }

        void terminateMainAndFail(CompletableFuture<Boolean> mainNextResume,
                CompletableFuture<Boolean> mainNext, Throwable error) {
            boolean finishMain = mainFinishClaimed.compareAndSet(false, true);
            mainDisposable.dispose();
            StreamableHelper.andThenSupply(
                    StreamableHelper.suppressValueAndCancel(mainNext, false),
                    () -> finishMain ? mainStreamer.finish() : FINISHED
            ).whenComplete((_, _) -> mainNextResume.completeExceptionally(error));
        }

        @Override
        public @NonNull T current() {
            if (fallbackStreamer != null) {
                return fallbackStreamer.current();
            }
            return mainStreamer.current();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            var indicatorStage = finishIndicator();
            CompletionStage<Void> mainStage;
            if (fallbackStreamer != null) {
                mainStage = fallbackStreamer.finish();
            } else {
                mainStage = mainFinishClaimed.compareAndSet(false, true) ? mainStreamer.finish() : FINISHED;
            }
            return indicatorStage != null ? StreamableHelper.whenBoth(indicatorStage, mainStage) : mainStage;
        }

        /// Finishes the currently armed indicator on the graceful-finish path, like the duration
        /// indicators of join; null when there is none to finish.
        @Nullable CompletionStage<Void> finishIndicator() {
            if (!indicatorFinishClaimed.compareAndSet(false, true)) {
                return null;
            }
            var pump = indicatorPump;
            indicatorPump = null;
            timeoutSignal = null;
            return pump != null ? finishPump(pump) : null;
        }

        /// The arm-time stopped-check, the mid-flight disarm and the operator-finish paths
        /// converge here so an indicator is disposed and finished at most once even if its
        /// pending pull never settles.
        CompletionStage<Void> finishPump(IndicatorPump pump) {
            if (!pump.finishInitiated.compareAndSet(false, true)) {
                return FINISHED;
            }
            pump.cancellation.dispose();
            return pump.streamer.finish();
        }
    }

    /// One armed indicator: its streamer, its canceller and the guard so the finish is initiated
    /// exactly once.
    static final class IndicatorPump {

        final Streamer<?> streamer;

        final DisposableStreamerCancellation cancellation;

        /// Guards the finish so it is initiated exactly once.
        final AtomicBoolean finishInitiated = new AtomicBoolean();

        IndicatorPump(Streamer<?> streamer, DisposableStreamerCancellation cancellation) {
            this.streamer = streamer;
            this.cancellation = cancellation;
        }
    }
}
