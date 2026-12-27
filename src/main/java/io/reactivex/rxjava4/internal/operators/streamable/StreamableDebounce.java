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
import java.util.concurrent.atomic.*;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.queue.MpscLinkedQueue;
import io.reactivex.rxjava4.internal.util.*;

/**
 * Debounces the upstream {@link Streamable} via per-item indicator {@code Streamable}s: an item
 * is held back and emitted when the indicator returned for it emitted its first item; an item
 * superseded by a subsequent item is dropped and an indicator turning out to be empty means
 * its item is only emitted when the upstream completes.
 * @param <T> the upstream value type
 * @param <U> the element type of the indicator sequences (ignored)
 * @param source the upstream sequence
 * @param debounceIndicator the function that returns a {@code Streamable} for each upstream
 *                          item to indicate when that item should be emitted
 */
public record StreamableDebounce<T, U>(
        Streamable<T> source,
        Function<? super T, ? extends Streamable<U>> debounceIndicator)
implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var mainCancellation = cancellation.derive();
        var streamer = new DebounceStreamer<>(
                source.stream(mainCancellation), mainCancellation, cancellation, debounceIndicator);
        cancellation.add(streamer);
        streamer.pullMain();
        return streamer;
    }

    static final class DebounceStreamer<T, U> implements Streamer<T>, Disposable {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        final Streamer<T> mainStreamer;

        final DisposableStreamerCancellation mainCancellation;

        final StreamerCancellation cancellation;

        final Function<? super T, ? extends Streamable<U>> debounceIndicator;

        final AtomicReference<T> latest = new AtomicReference<>();

        final MpscLinkedQueue<T> queue = new MpscLinkedQueue<>();

        final AtomicInteger downstreamWip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

        final AtomicThrowable errors = new AtomicThrowable();

        final AtomicBoolean cancelled = new AtomicBoolean();

        final AtomicInteger mainState = new AtomicInteger(STATE_IDLE);

        final CompletableFuture<Void> mainFinish = new CompletableFuture<>();

        final CompletableFuture<Void> sideFinish = new CompletableFuture<>();

        final Object gate = new Object();

        volatile boolean mainStopped;

        volatile boolean sideStopped;

        volatile boolean done;

        volatile T current;

        volatile SideIndicator<U> side;

        DebounceStreamer(
                Streamer<T> mainStreamer,
                DisposableStreamerCancellation mainCancellation,
                StreamerCancellation cancellation,
                Function<? super T, ? extends Streamable<U>> debounceIndicator
        ) {
            this.mainStreamer = mainStreamer;
            this.mainCancellation = mainCancellation;
            this.cancellation = cancellation;
            this.debounceIndicator = debounceIndicator;
        }

        void pullMain() {
            for (;;) {
                if (!mainState.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                    return;
                }
                if (mainStopped || cancelled.get()) {
                    if (!mainState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runMainFinish();
                    }
                    return;
                }

                var stage = mainStreamer.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == Future.State.SUCCESS) {
                        handleMainResult(cf.getNow(false), null);
                        if (!mainState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runMainFinish();
                            return;
                        }
                        if (mainStopped || cancelled.get()) {
                            return;
                        }
                        continue;
                    } else
                    if (state == Future.State.FAILED) {
                        handleMainResult(null, cf.exceptionNow());
                        if (!mainState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runMainFinish();
                        }
                        return;
                    } else
                    if (state == Future.State.CANCELLED) {
                        handleMainResult(null, new CancellationException());
                        if (!mainState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runMainFinish();
                        }
                        return;
                    }
                }

                stage.whenComplete((hasNext, ex) -> {
                    handleMainResult(hasNext, ex);
                    if (mainState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        if (!mainStopped && !cancelled.get()) {
                            pullMain();
                        }
                    } else {
                        runMainFinish();
                    }
                });
                return;
            }
        }

        void handleMainResult(Boolean hasNext, Throwable ex) {
            if (ex != null) {
                mainStopped = true;
                sideStopped = true;
                var s = side;
                if (s != null) {
                    s.cancellation.dispose();
                }
                if (mainCancellation.isDisposed() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                terminateError(ex);
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                T value = mainStreamer.current();
                synchronized (gate) {
                    if (done) {
                        return;
                    }
                    latest.getAndSet(value);
                }
                restartSide(value);
                return;
            }

            mainStopped = true;
            sideStopped = true;
            var s = side;
            if (s != null) {
                s.cancellation.dispose();
            }
            complete();
        }

        void restartSide(T value) {
            var old = side;
            if (old != null) {
                old.cancellation.dispose();
            }
            DisposableStreamerCancellation sc = cancellation.derive();
            if (cancelled.get()) {
                sc.dispose();
                return;
            }
            Streamer<U> streamer;
            try {
                streamer = Objects.requireNonNull(
                        debounceIndicator.apply(value),
                        "The debounceIndicator returned a null Streamable.")
                        .stream(sc);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                sc.dispose();
                terminateError(ExceptionHelper.unwrap(ex));
                return;
            }
            var indicator = new SideIndicator<>(streamer, sc);
            side = indicator;
            sideStopped = false;
            pullSide(indicator);
        }

        void pullSide(SideIndicator<U> indicator) {
            if (!indicator.state.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                return;
            }
            var localStreamer = indicator.streamer;
            if (sideStopped || cancelled.get() || localStreamer == null) {
                if (!indicator.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                    runSideFinish(indicator);
                } else
                if (cancelled.get()) {
                    // the stream was ended while the indicator pull was being armed:
                    // the indicator is never pulled, finish it right away
                    runSideFinish(indicator);
                }
                return;
            }

            var stage = localStreamer.next();
            if (stage instanceof CompletableFuture<Boolean> cf) {
                var state = cf.state();
                if (state == Future.State.SUCCESS) {
                    handleSideResult(indicator, cf.getNow(false), null);
                    if (!indicator.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runSideFinish(indicator);
                    }
                    return;
                } else
                if (state == Future.State.FAILED) {
                    handleSideResult(indicator, null, cf.exceptionNow());
                    if (!indicator.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runSideFinish(indicator);
                    }
                    return;
                } else
                if (state == Future.State.CANCELLED) {
                    handleSideResult(indicator, null, new CancellationException());
                    if (!indicator.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runSideFinish(indicator);
                    }
                    return;
                }
            }

            stage.whenComplete((hasNext, ex) -> {
                handleSideResult(indicator, hasNext, ex);
                if (!indicator.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                    runSideFinish(indicator);
                }
            });
        }

        void handleSideResult(SideIndicator<U> indicator, Boolean hasNext, Throwable ex) {
            if (ex != null) {
                sideStopped = true;
                if (indicator.cancellation.isDisposed() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                if (side != indicator) {
                    return;
                }
                terminateError(ex);
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                boolean offer = false;
                synchronized (gate) {
                    if (done || side != indicator) {
                        return;
                    }
                    T value = latest.getAndSet(null);
                    if (value != null) {
                        queue.offer(value);
                        offer = true;
                    }
                    sideStopped = true;
                }
                if (offer) {
                    drainDownstream();
                }
                return;
            }

            synchronized (gate) {
                if (side == indicator) {
                    sideStopped = true;
                }
            }
        }

        void complete() {
            synchronized (gate) {
                if (!done) {
                    T value = latest.getAndSet(null);
                    if (value != null) {
                        queue.offer(value);
                    }
                    done = true;
                }
            }
            drainDownstream();
        }

        void terminateError(Throwable ex) {
            mainStopped = true;
            sideStopped = true;
            mainCancellation.dispose();
            var s = side;
            if (s != null) {
                s.cancellation.dispose();
            }
            var unwrapped = ExceptionHelper.unwrap(ex);
            synchronized (gate) {
                if (!done) {
                    latest.lazySet(null);
                    errors.tryAddThrowableOrReport(unwrapped);
                    done = true;
                }
            }
            drainDownstream();
        }

        void drainDownstream() {
            if (downstreamWip.getAndIncrement() != 0) {
                return;
            }
            do {
                var cf = waiter.get();
                if (cf != null) {
                    if (cancelled.get()) {
                        waiter.lazySet(null);
                        current = null;
                        cf.completeExceptionally(new CancellationException());
                    } else {
                        var err = errors.get();
                        if (err != null) {
                            waiter.lazySet(null);
                            current = null;
                            queue.clear();
                            cf.completeExceptionally(err);
                        } else {
                            var v = queue.poll();
                            if (v != null) {
                                waiter.lazySet(null);
                                current = v;
                                cf.complete(true);
                            } else
                            if (done) {
                                waiter.lazySet(null);
                                current = null;
                                cf.complete(false);
                            }
                        }
                    }
                }
            } while (downstreamWip.decrementAndGet() != 0);
        }

        void runMainFinish() {
            StreamableHelper.whenComplete(mainStreamer.finish(), (v, e) -> {
                if (e != null) {
                    mainFinish.completeExceptionally(e);
                } else {
                    mainFinish.complete(v);
                }
            });
        }

        void runSideFinish(SideIndicator<U> indicator) {
            if (indicator == null) {
                sideFinish.complete(null);
                return;
            }
            if (!indicator.finishIssued.compareAndSet(false, true)) {
                // another path already finished this indicator and forwards its completion
                return;
            }
            StreamableHelper.whenComplete(indicator.streamer.finish(), (v, e) -> {
                if (e != null) {
                    sideFinish.completeExceptionally(e);
                } else {
                    sideFinish.complete(v);
                }
            });
        }

        static void claimFinish(AtomicInteger state, Runnable finishAction) {
            for (;;) {
                int s = state.get();
                if (s == STATE_IDLE) {
                    if (state.compareAndSet(STATE_IDLE, STATE_FINISHING)) {
                        finishAction.run();
                        return;
                    }
                } else
                if (s == STATE_PULLING) {
                    if (state.compareAndSet(STATE_PULLING, STATE_CANCELLED_WHILE_PULLING)) {
                        return;
                    }
                } else {
                    return;
                }
            }
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            waiter.lazySet(cf);
            drainDownstream();
            return cf;
        }

        @Override
        public @NonNull T current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            cancelled.set(true);
            cancellation.delete(this);
            mainCancellation.dispose();
            var s = side;
            if (s != null) {
                s.cancellation.dispose();
            }
            current = null;
            queue.clear();
            latest.lazySet(null);
            claimFinish(mainState, this::runMainFinish);
            if (s != null) {
                claimFinish(s.state, () -> runSideFinish(s));
            } else {
                sideFinish.complete(null);
            }
            return StreamableHelper.whenBoth(mainFinish, sideFinish);
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
                mainCancellation.dispose();
                var s = side;
                if (s != null) {
                    s.cancellation.dispose();
                }
                drainDownstream();
            }
        }

        @Override
        public boolean isDisposed() {
            return cancelled.get();
        }

        /// One debounce indicator subscription: its pull state, streamer and cancellation move
        /// together so a superseded indicator's late settlement can never affect the indicator
        /// that replaced it.
        static final class SideIndicator<U> {

            final AtomicInteger state = new AtomicInteger();

            final Streamer<U> streamer;

            final DisposableStreamerCancellation cancellation;

            /// The finish of this indicator was issued at most once, by whichever path got
            /// there first.
            final AtomicBoolean finishIssued = new AtomicBoolean();

            SideIndicator(Streamer<U> streamer, DisposableStreamerCancellation cancellation) {
                this.streamer = streamer;
                this.cancellation = cancellation;
            }
        }
    }
}
