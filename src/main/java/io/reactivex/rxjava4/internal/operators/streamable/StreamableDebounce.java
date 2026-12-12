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

        final AtomicInteger sideState = new AtomicInteger(STATE_IDLE);

        final CompletableFuture<Void> mainFinish = new CompletableFuture<>();

        final CompletableFuture<Void> sideFinish = new CompletableFuture<>();

        final Object gate = new Object();

        volatile boolean mainStopped;

        volatile boolean sideStopped;

        volatile boolean done;

        volatile T current;

        volatile DisposableStreamerCancellation sideCancellation;

        volatile Streamer<U> sideStreamer;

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
            this.sideCancellation = cancellation.derive();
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
                sideCancellation.dispose();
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
            sideCancellation.dispose();
            complete();
        }

        void restartSide(T value) {
            var oldSc = sideCancellation;
            if (oldSc != null) {
                oldSc.dispose();
            }
            DisposableStreamerCancellation sc = cancellation.derive();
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
            sideCancellation = sc;
            sideStopped = false;
            sideStreamer = streamer;
            pullSide();
        }

        void pullSide() {
            if (!sideState.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                return;
            }
            var localSc = sideCancellation;
            var localStreamer = sideStreamer;
            if (sideStopped || cancelled.get() || localStreamer == null) {
                if (!sideState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                    runSideFinish();
                }
                return;
            }

            var stage = localStreamer.next();
            if (stage instanceof CompletableFuture<Boolean> cf) {
                var state = cf.state();
                if (state == Future.State.SUCCESS) {
                    handleSideResult(localSc, cf.getNow(false), null);
                    if (!sideState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runSideFinish();
                        return;
                    }
                    return;
                } else
                if (state == Future.State.FAILED) {
                    handleSideResult(localSc, null, cf.exceptionNow());
                    if (!sideState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runSideFinish();
                    }
                    return;
                } else
                if (state == Future.State.CANCELLED) {
                    handleSideResult(localSc, null, new CancellationException());
                    if (!sideState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runSideFinish();
                    }
                    return;
                }
            }

            stage.whenComplete((hasNext, ex) -> {
                handleSideResult(localSc, hasNext, ex);
                if (!sideState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                    runSideFinish();
                }
            });
        }

        void handleSideResult(DisposableStreamerCancellation localSc, Boolean hasNext, Throwable ex) {
            if (ex != null) {
                sideStopped = true;
                if (localSc.isDisposed() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                if (sideCancellation != localSc) {
                    return;
                }
                terminateError(ex);
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                boolean offer = false;
                synchronized (gate) {
                    if (done || sideCancellation != localSc) {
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
                if (sideCancellation == localSc) {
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
            sideCancellation.dispose();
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

        void runSideFinish() {
            var localStreamer = sideStreamer;
            if (localStreamer == null) {
                sideFinish.complete(null);
                return;
            }
            StreamableHelper.whenComplete(localStreamer.finish(), (v, e) -> {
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
            sideCancellation.dispose();
            current = null;
            queue.clear();
            latest.lazySet(null);
            claimFinish(mainState, this::runMainFinish);
            claimFinish(sideState, this::runSideFinish);
            return StreamableHelper.whenBoth(mainFinish, sideFinish);
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
                mainCancellation.dispose();
                sideCancellation.dispose();
                drainDownstream();
            }
        }

        @Override
        public boolean isDisposed() {
            return cancelled.get();
        }
    }
}
