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
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.AtomicThrowable;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Relays the inner {@code Streamable}s one after the other, pulling the upstream ahead of the
 * downstream up to the given bufferSize budget (the item feeding the currently running inner
 * source counts towards it) and handling errors according to the given {@code ErrorMode}.
 * Optionally, the mapper function is invoked on a scheduler worker.
 * <p>
 * A mapper crash or a {@code null} inner source terminates the sequence regardless of the
 * error mode, the same way the Flowable counterpart handles it.
 * @param <T> the upstream value type
 * @param <R> the inner and output value type
 */
public record StreamableConcatMap<T, R>(
        Streamable<T> source,
        Function<? super T, ? extends Streamable<? extends R>> mapper,
        int bufferSize,
        ErrorMode errorMode,
        Scheduler scheduler
)
implements Streamable<R>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamable<@NonNull T> source() {
        return source;
    }

    @Override
    public @NonNull Streamer<@NonNull R> stream(@NonNull StreamerCancellation cancellation) {
        Scheduler.Worker worker = null;
        if (scheduler != null) {
            worker = scheduler.createWorker();
            cancellation.add(worker);
        }
        var streamer = new ConcatMapStreamer<>(source.stream(cancellation), mapper, bufferSize, errorMode, worker, cancellation);
        streamer.loop();
        return streamer;
    }

    static final class ConcatMapStreamer<T, R> implements Streamer<R>, BiConsumer<Boolean, Throwable> {

        final Streamer<T> upstream;

        final Function<? super T, ? extends Streamable<? extends R>> mapper;

        final int bufferSize;

        final ErrorMode errorMode;

        final Scheduler.Worker worker;

        final StreamerCancellation mainCanceller;

        final ArrayDeque<T> buffered;

        final AtomicThrowable errors;

        final AtomicReference<CompletableFuture<Boolean>> ready;

        final AtomicInteger wip;

        /// The active inner source; {@code null} between inner sources.
        Streamer<? extends R> inner;

        /// The canceller of the active inner source.
        DisposableStreamerCancellation innerCanceller;

        /// The upstream item handed over to the worker for mapping; {@code null} otherwise.
        volatile T scheduledItem;

        /// A worker task is pending to map and start [scheduledItem].
        volatile boolean taskPending;

        /// The outcome of an upstream pull that has not been absorbed yet.
        Boolean upstreamResult;

        /// An upstream failure that has not been absorbed yet.
        Throwable upstreamFailure;

        /// The inner produced an item the downstream has not taken yet.
        boolean innerItemReady;

        /// An immediate upstream error arrived while an inner item was already
        /// ready: relay that item first, then cancel the inner source.
        boolean cancelInnerAfterRelay;

        /// The inner failed with this throwable; {@code null} otherwise.
        Throwable innerFailure;

        /// The inner completed and has not been finished yet.
        boolean innerCompleted;

        /// One upstream pull is outstanding.
        boolean upstreamPending;

        /// The upstream terminated (successfully or with an error).
        boolean upstreamDone;

        /// No further upstream items will be pulled; the buffered items are only
        /// kept and started in the {@code END} error mode.
        boolean stopped;

        /// The terminal state has been decided.
        boolean done;

        /// [#finish()] has been called by the downstream.
        volatile boolean finished;

        volatile R current;

        ConcatMapStreamer(Streamer<T> upstream,
                Function<? super T, ? extends Streamable<? extends R>> mapper,
                int bufferSize,
                ErrorMode errorMode,
                Scheduler.Worker worker,
                StreamerCancellation container) {
            this.upstream = upstream;
            this.mapper = mapper;
            this.bufferSize = bufferSize;
            this.errorMode = errorMode;
            this.worker = worker;
            this.mainCanceller = container;
            this.buffered = new ArrayDeque<>();
            this.errors = new AtomicThrowable();
            this.ready = new AtomicReference<>();
            this.wip = new AtomicInteger();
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
            if (worker != null) {
                worker.dispose();
            }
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

                // Absorb the inner callback outcome (before the upstream one so an
                // immediate upstream error never orphans the pending inner finish)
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

                // Absorb the upstream callback outcome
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
                                if (innerItemReady) {
                                    // The item was produced from an upstream value that
                                    // preceded the error; do not drop it just because
                                    // the pull-ahead discovered the error first.
                                    cancelInnerAfterRelay = true;
                                } else {
                                    cancelInner();
                                }
                            }
                        }
                    } else if (v) {
                        if (!done) {
                            buffered.offer(upstream.current());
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
                        if (cancelInnerAfterRelay) {
                            cancelInnerAfterRelay = false;
                            cancelInner();
                            // No inner pull is outstanding (the ready item was its
                            // result), so finish the inner source explicitly.
                            finishDetached(s);
                        } else {
                            s.next().whenComplete((v, e) -> onInnerResult(s, v, e));
                        }
                    }
                }

                // Start the next inner source if the previous one terminated
                if (inner == null && !taskPending && !done) {
                    var item = !stopped || errorMode == ErrorMode.END ? buffered.poll() : null;
                    if (item != null) {
                        if (worker != null) {
                            scheduledItem = item;
                            taskPending = true;
                            worker.schedule(this::onWorkerTask);
                        } else {
                            startInner(item);
                        }
                    }
                }

                // Decide the terminal state; current is only cleared when the
                // terminal is actually delivered to a pending consumer pull, and
                // the delivery re-runs for every pull that arrives afterwards
                if (inner == null && !taskPending && upstreamDone && (stopped || buffered.isEmpty())) {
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

                // Pull ahead from the upstream
                if (!upstreamPending && !upstreamDone && !stopped && !done) {
                    var budget = buffered.size() + (inner != null || taskPending ? 1 : 0);
                    if (budget < bufferSize) {
                        upstreamPending = true;
                        upstream.next().whenComplete(this);
                    }
                }

                missed = wip.addAndGet(-missed);
                if (missed == 0) {
                    break;
                }
            }
        }

        void onWorkerTask() {
            var item = scheduledItem;
            scheduledItem = null;
            if (item != null && !done && !finished) {
                startInner(item);
            }
            // taskPending is cleared only after the inner is in place (or the start
            // failed terminally) so no concurrent drain can mistake the gap for an
            // idle-and-done state
            taskPending = false;
            loop();
        }

        void startInner(T item) {
            Streamer<? extends R> s;
            DisposableStreamerCancellation ic;
            try {
                ic = mainCanceller.derive();
                s = Objects.requireNonNull(mapper.apply(item), "The mapper returned a null value.").stream(ic);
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

        /// A result of a pull that no longer belongs to the active inner source means
        /// the source was cancelled; it is finished silently without relaying anything.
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
            cancelInnerAfterRelay = false;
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
            cancelInnerAfterRelay = false;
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
    }
}
