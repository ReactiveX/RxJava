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

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.DisposableStreamerCancellation;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.internal.util.AtomicThrowable;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Maps each upstream item onto an inner {@code Streamable} and emits the items of the most
 * recent one, switching to each new inner as its emission is consumed: the pull-model
 * counterpart of {@code FlowableSwitchMap}.
 * <p>
 * The outer source is consumed up to the {@code bufferSize} budget ahead of the drain point
 * (the active inner source counts towards it, the same way the merged concatMap engine
 * counts it), so with the default configuration the next outer emission is already being
 * pulled while an inner is running. The switch applies in emission order: an inner item
 * whose pull already completed counts as emitted and is relayed before the switch takes
 * effect, while a pull still pending is cancelled by the switch - the switched-away inner
 * source is disposed and finished silently, mirroring how the push-based switch cancels the
 * previous inner mid-flight. A switch also supersedes the queued-but-unstarted emissions:
 * only the newest emission's inner replaces the active one. A {@code bufferSize} of 1
 * disables the concurrent outer consumption and the sources run one after the other.
 * <p>
 * The {@link ErrorMode} semantics are the merged concatMap engine's: {@code IMMEDIATE}
 * cancels everything and relays the failure right away, {@code BOUNDARY} stops consuming
 * further inner sources and relays the failure when the current one terminates, and
 * {@code END} keeps draining what is already staged and relays the failure when the
 * sequence would otherwise complete.
 * @param <T> the upstream value type
 * @param <R> the inner and output value type
 */
public record StreamableSwitchMap<T, R>(
        Streamable<T> source,
        Function<? super T, ? extends Streamable<? extends R>> mapper,
        ErrorMode errorMode,
        int bufferSize
)
implements Streamable<R> {

    @Override
    public @NonNull Streamer<@NonNull R> stream(@NonNull StreamerCancellation cancellation) {
        var streamer = new SwitchMapStreamer<T, R>(source.stream(cancellation), mapper, errorMode, bufferSize, cancellation);
        streamer.loop();
        return streamer;
    }

    static final class SwitchMapStreamer<T, R> implements Streamer<R>, BiConsumer<Boolean, Throwable> {

        final Streamer<? extends T> upstream;

        final Function<? super T, ? extends Streamable<? extends R>> mapper;

        final ErrorMode errorMode;

        final int bufferSize;

        final StreamerCancellation mainCanceller;

        final AtomicThrowable errors;

        final AtomicReference<CompletableFuture<Boolean>> ready;

        final AtomicInteger wip;

        /// The outer emissions of inner sources that have not started yet.
        final ArrayDeque<T> buffered;

        /// The active inner source; `null` between inner sources.
        Streamer<? extends R> inner;

        /// The canceller of the active inner source.
        DisposableStreamerCancellation innerCanceller;

        /// The active inner produced an item the downstream has not taken yet.
        boolean innerItemReady;

        /// The active inner failed with this throwable; `null` otherwise.
        Throwable innerFailure;

        /// The active inner completed and has not been finished yet.
        boolean innerCompleted;

        /// The outcome of an outer pull that has not been absorbed yet.
        Boolean upstreamResult;

        /// An outer failure that has not been absorbed yet.
        Throwable upstreamFailure;

        /// One outer pull is outstanding.
        boolean upstreamPending;

        /// The outer terminated (successfully or with an error).
        boolean upstreamDone;

        /// No new inner sources will be started nor outer items pulled.
        boolean stopped;

        /// The terminal state has been decided.
        boolean done;

        /// [finish()] has been called by the downstream.
        volatile boolean finished;

        volatile R current;

        SwitchMapStreamer(Streamer<? extends T> upstream,
                Function<? super T, ? extends Streamable<? extends R>> mapper,
                ErrorMode errorMode,
                int bufferSize,
                StreamerCancellation container) {
            this.upstream = upstream;
            this.mapper = mapper;
            this.errorMode = errorMode;
            this.bufferSize = bufferSize;
            this.mainCanceller = container;
            this.errors = new AtomicThrowable();
            this.ready = new AtomicReference<>();
            this.wip = new AtomicInteger();
            this.buffered = new ArrayDeque<>();
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            // If the consumer is parked on this pull while the main canceller is
            // disposed, cancel the pull so the consumer can run its finish sequence.
            var d = Disposable.fromFuture(cf, true);
            mainCanceller.add(d);
            cf.whenComplete((_, _) -> mainCanceller.delete(d));
            ready.lazySet(cf);
            loop();
            return cf;
        }

        @Override
        public R current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            finished = true;
            current = null;
            var ic = innerCanceller;
            if (ic != null) {
                ic.dispose();
            }
            // Finish the active inner even if its pending pull never settles.
            loop();
            return upstream.finish();
        }

        @Override
        public void accept(Boolean v, Throwable e) {
            upstreamResult = v;
            upstreamFailure = ExceptionHelper.unwrap(e);
            loop();
        }

        // ----------------------------------------------------------------------------------
        // Serialized by [wip], mirroring the merged StreamableConcatMap engine's loop.
        // ----------------------------------------------------------------------------------

        void loop() {
            if (wip.getAndIncrement() != 0) {
                return;
            }

            var missed = 1;
            for (;;) {
                if (finished) {
                    buffered.clear();
                    ready.lazySet(null);
                    // The active inner must still be finished on cancellation: its
                    // pending pull settling (or finish() itself) re-enters this loop,
                    // and without this the inner source is disposed but never finished.
                    innerFailure = null;
                    innerCompleted = false;
                    if (inner != null) {
                        finishInner();
                    }
                    missed = wip.addAndGet(-missed);
                    if (missed == 0) {
                        break;
                    }
                    continue;
                }

                // Absorb the inner callback outcome (before the outer one so an immediate
                // outer error never orphans the pending inner finish)
                if (innerFailure != null || innerCompleted) {
                    var e = innerFailure;
                    innerFailure = null;
                    innerCompleted = false;
                    if (e != null) {
                        errors.tryAddThrowableOrReport(e);
                        finishInner();
                        if (errorMode != ErrorMode.END) {
                            buffered.clear();
                            stopped = true;
                            upstreamDone = true;
                            if (errorMode == ErrorMode.IMMEDIATE) {
                                relayErrorNow();
                            }
                        }
                    } else {
                        finishInner();
                    }
                }

                // Absorb the outer callback outcome
                if (upstreamResult != null || upstreamFailure != null) {
                    var v = upstreamResult;
                    var e = upstreamFailure;
                    upstreamResult = null;
                    upstreamFailure = null;
                    // Only now may the loop issue the next upstream pull; clearing this in
                    // the callback would let a concurrently running loop pull again and
                    // overwrite the not-yet-absorbed outcome above.
                    upstreamPending = false;
                    if (e != null) {
                        if (!done) {
                            upstreamDone = true;
                            errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(e));
                            if (errorMode != ErrorMode.END) {
                                buffered.clear();
                            }
                            stopped = true;
                            if (errorMode == ErrorMode.IMMEDIATE) {
                                cancelInner();
                            }
                        }
                    } else if (v) {
                        if (!done) {
                            var item = upstream.current();
                            if (inner != null) {
                                if (!stopped && !innerItemReady) {
                                    // the active inner's pull is still pending: the newer
                                    // emission cancels it, mirroring the push-based switch;
                                    // the queued-but-unstarted emissions are superseded by
                                    // the newest one
                                    buffered.clear();
                                    cancelInner();
                                    startInner(item);
                                } else {
                                    // emission order: the active inner's already emitted
                                    // item is relayed before the switch takes effect, or
                                    // the sources are already stopped by a failure
                                    buffered.offer(item);
                                }
                            } else {
                                buffered.offer(item);
                            }
                        }
                    } else {
                        upstreamDone = true;
                    }
                }

                // Relay a pending inner item to the downstream
                if (innerItemReady && inner != null) {
                    var cf = ready.get();
                    if (cf != null) {
                        var s = inner;
                        ready.lazySet(null);
                        current = s.current();
                        innerItemReady = false;
                        cf.complete(true);
                        s.next().whenComplete((v2, e2) -> onInnerResult(s, v2, e2));
                    }
                }

                // Start the next inner source if the previous one terminated
                if (inner == null && !done) {
                    var item = !stopped || errorMode == ErrorMode.END ? buffered.poll() : null;
                    if (item != null) {
                        startInner(item);
                    }
                }

                // Decide the terminal state; the delivery re-runs for every pull that
                // arrives afterwards
                if (inner == null && upstreamDone && (stopped || buffered.isEmpty())) {
                    done = true;
                    var cf = ready.get();
                    if (cf != null) {
                        ready.lazySet(null);
                        current = null;
                        var err = errors.get();
                        if (err != null) {
                            cf.completeExceptionally(err);
                        } else {
                            cf.complete(false);
                        }
                    }
                }

                // Pull ahead from the outer source: the active inner and the buffered
                // emissions count towards the buffer budget
                if (!upstreamPending && !upstreamDone && !stopped && !done) {
                    int budget = buffered.size() + (inner != null ? 1 : 0);
                    if (budget < bufferSize) {
                        upstreamPending = true;
                        upstream.next().whenComplete(this);
                    }
                }

                missed = wip.decrementAndGet();
                if (missed == 0) {
                    break;
                }
                missed = 1;
            }
        }

        void onInnerResult(Streamer<? extends R> s, Boolean v, Throwable e) {
            if (s != inner) {
                finishDetached(s);
                return;
            }
            if (e != null) {
                innerFailure = ExceptionHelper.unwrap(e);
            } else if (v) {
                innerItemReady = true;
            } else {
                innerCompleted = true;
            }
            loop();
        }

        void finishInner() {
            var s = inner;
            inner = null;
            innerCanceller = null;
            innerItemReady = false;
            finishDetached(s);
        }

        void finishDetached(Streamer<? extends R> s) {
            if (s == null) {
                return;
            }
            s.finish().whenComplete((_, fe) -> {
                if (fe != null && !done && !StreamableHelper.isCancellation(fe)) {
                    errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(fe));
                }
                loop();
            });
        }

        /// Immediate error mode: dispose the running inner source and let its pending pull
        /// settle asynchronously; the error itself is relayed right away.
        void cancelInner() {
            var ic = innerCanceller;
            inner = null;
            innerCanceller = null;
            innerItemReady = false;
            if (ic != null) {
                ic.dispose();
            }
        }

        /// Immediate error mode: the error is relayed without waiting for the
        /// cancelled inner source to clean up.
        void relayErrorNow() {
            done = true;
            var cf = ready.get();
            if (cf != null) {
                ready.lazySet(null);
                current = null;
                var err = errors.get();
                cf.completeExceptionally(err);
            }
        }

        void startInner(T item) {
            Streamer<? extends R> s;
            DisposableStreamerCancellation ic;
            try {
                ic = mainCanceller.derive();
                s = Objects.requireNonNull(mapper.apply(item), "The mapper returned a null Streamable.")
                        .stream(ic);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                errors.tryAddThrowableOrReport(ex);
                buffered.clear();
                stopped = true;
                upstreamDone = true;
                return;
            }
            innerCanceller = ic;
            inner = s;
            s.next().whenComplete((v, e) -> onInnerResult(s, v, e));
        }
    }
}
