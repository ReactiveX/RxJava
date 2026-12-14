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

import java.io.Serial;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BiConsumer;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.*;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.queue.MpscLinkedQueue;
import io.reactivex.rxjava4.internal.util.*;

/**
 * Runs up to {@code maxConcurrency} inner {@code Streamable}s concurrently and relays their
 * items in source order: each inner's items are buffered (up to {@code bufferSize} items per
 * inner) and drained only after all earlier inner sources completed, handling errors
 * according to the given {@code ErrorMode}.
 * <p>
 * The memory contract: up to {@code maxConcurrency} inner sources may buffer up to
 * {@code bufferSize} items each ahead of the drain point, i.e., items of later inner sources
 * accumulate in memory while the earlier inner sources are being drained.
 * @param <T> the upstream value type
 * @param <R> the inner and output value type
 */
public record StreamableConcatMapEager<T, R>(
        Streamable<T> source,
        Function<? super T, ? extends Streamable<? extends R>> mapper,
        int maxConcurrency,
        int bufferSize,
        ErrorMode errorMode
)
implements Streamable<R>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamable<@NonNull T> source() {
        return source;
    }

    @Override
    public @NonNull Streamer<@NonNull R> stream(@NonNull StreamerCancellation cancellation) {
        var streamer = new ConcatMapEagerStreamer<>(source.stream(cancellation), mapper, maxConcurrency, bufferSize, errorMode, cancellation);
        streamer.loopUpstream();
        return streamer;
    }

    /**
     * Returns a function that maps an upstream item onto the {@link Iterable} returned by the
     * mapper and combines each of its elements with that upstream item via the combiner,
     * resulting in a per-item inner {@code Streamable}.
     * @param <T> the upstream value type
     * @param <U> the element type of the {@code Iterable}
     * @param <R> the combined output value type
     * @param mapper the function that turns an upstream item into an {@code Iterable} of elements
     * @param combiner the function that combines an upstream item with an inner item
     * @return the new combining {@link Function} instance
     */
    public static <T, U, R> Function<T, Streamable<R>> withCombiner(
            Function<? super T, ? extends Iterable<? extends U>> mapper,
            BiFunction<? super T, ? super U, ? extends R> combiner) {
        return t -> {
            var iterable = Objects.requireNonNull(mapper.apply(t), "The mapper returned a null value.");
            return Streamable.fromIterable(iterable).map(u -> combiner.apply(t, u));
        };
    }

    static final class ConcatMapEagerStreamer<T, R> implements Streamer<R>, BiConsumer<Boolean, Throwable> {

        final Streamer<T> upstream;

        final Function<? super T, ? extends Streamable<? extends R>> mapper;

        final int maxConcurrency;

        final int bufferSize;

        final ErrorMode errorMode;

        final StreamerCancellation mainCanceller;

        final ConcurrentLinkedDeque<EagerInnerSlot<R>> slots;

        final AtomicThrowable errors;

        final AtomicReference<CompletableFuture<Boolean>> ready;

        final AtomicInteger upstreamWip;

        final AtomicInteger drainWip;

        /// One upstream pull is outstanding.
        boolean upstreamPending;

        /// The outcome of an upstream pull that has not been absorbed yet.
        Boolean upstreamResult;

        /// An upstream failure that has not been absorbed yet.
        Throwable upstreamFailure;

        /// The upstream terminated (successfully or with an error).
        boolean upstreamDone;

        /// No new inner sources will be created nor upstream items pulled.
        boolean stopped;

        /// The terminal state has been decided.
        boolean done;

        /// [#finish()] has been called by the downstream.
        volatile boolean finished;

        volatile R current;

        ConcatMapEagerStreamer(Streamer<T> upstream,
                Function<? super T, ? extends Streamable<? extends R>> mapper,
                int maxConcurrency,
                int bufferSize,
                ErrorMode errorMode,
                StreamerCancellation container) {
            this.upstream = upstream;
            this.mapper = mapper;
            this.maxConcurrency = maxConcurrency;
            this.bufferSize = bufferSize;
            this.errorMode = errorMode;
            this.mainCanceller = container;
            this.slots = new ConcurrentLinkedDeque<>();
            this.errors = new AtomicThrowable();
            this.ready = new AtomicReference<>();
            this.upstreamWip = new AtomicInteger();
            this.drainWip = new AtomicInteger();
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
            drain();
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
            for (var s : slots) {
                s.canceller.dispose();
            }
            // Finish the active inners even if their pending pulls never settle.
            drain();
            return upstream.finish();
        }

        @Override
        public void accept(Boolean v, Throwable e) {
            upstreamResult = v;
            upstreamFailure = ExceptionHelper.unwrap(e);
            loopUpstream();
        }

        // ----------------------------------------------------------------------------------
        // Upstream loop: pulls the outer items and turns them into eagerly running inner
        // sources, serialized by [upstreamWip].
        // ----------------------------------------------------------------------------------

        void loopUpstream() {
            if (upstreamWip.getAndIncrement() != 0) {
                return;
            }

            var missed = 1;
            for (;;) {
                if (finished) {
                    missed = upstreamWip.addAndGet(-missed);
                    if (missed == 0) {
                        break;
                    }
                    continue;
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
                            errors.tryAddThrowableOrReport(e);
                            stopped = true;
                            if (errorMode == ErrorMode.IMMEDIATE) {
                                terminateWithError();
                            } else {
                                drain();
                            }
                        }
                    } else if (v) {
                        if (!done) {
                            createSlot(upstream.current());
                        }
                    } else {
                        upstreamDone = true;
                        drain();
                    }
                }

                // Pull ahead from the upstream while slots may still be created
                if (!upstreamPending && !upstreamDone && !stopped && !done
                        && slots.size() < maxConcurrency) {
                    upstreamPending = true;
                    upstream.next().whenComplete(this);
                }

                missed = upstreamWip.addAndGet(-missed);
                if (missed == 0) {
                    break;
                }
            }
        }

        void createSlot(T item) {
            Streamer<? extends R> s;
            DisposableStreamerCancellation ic;
            try {
                ic = mainCanceller.derive();
                s = Objects.requireNonNull(mapper.apply(item), "The mapper returned a null value.").stream(ic);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                errors.tryAddThrowableOrReport(ex);
                stopped = true;
                upstreamDone = true;
                if (errorMode == ErrorMode.IMMEDIATE) {
                    terminateWithError();
                } else {
                    drain();
                }
                return;
            }
            var slot = new EagerInnerSlot<R>(s, ic, this);
            slots.offerLast(slot);
            slot.pull();
            drain();
        }

        // ----------------------------------------------------------------------------------
        // Downstream drain: relays the items of the oldest inner source in order,
        // serialized by [drainWip].
        // ----------------------------------------------------------------------------------

        void drain() {
            if (drainWip.getAndIncrement() != 0) {
                return;
            }

            var missed = 1;
            for (;;) {
                if (finished) {
                    ready.lazySet(null);
                    // The active inners must still be finished on cancellation: their
                    // pending pulls settling (or finish() itself) re-enters the drain,
                    // and without this the inner sources are disposed but never finished.
                    finishSlots();
                    missed = drainWip.addAndGet(-missed);
                    if (missed == 0) {
                        break;
                    }
                    continue;
                }

                var head = slots.peekFirst();

                // Decide the terminal state or the non-END error termination; the
                // delivery re-runs for every consumer pull that arrives afterwards
                if (head == null) {
                    if (errors.get() != null && errorMode != ErrorMode.END) {
                        terminateWithError();
                    } else
                    if (upstreamDone) {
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
                } else {
                    if (!done && errors.get() != null) {
                        if (errorMode == ErrorMode.IMMEDIATE) {
                            terminateWithError();
                        } else
                        if (errorMode != ErrorMode.END && head.done && head.bufferedCount.get() == 0) {
                            // BOUNDARY: the head source drained fully after the error
                            terminateWithError();
                        }
                    }
                }

                // Relay items from the head slot in order
                head = slots.peekFirst();
                if (head != null && !done) {
                    var cf = ready.get();
                    if (cf != null) {
                        var v = head.buffer.poll();
                        if (v != null) {
                            head.bufferedCount.decrementAndGet();
                            ready.lazySet(null);
                            current = v;
                            cf.complete(true);
                            head.pull();
                        }
                    }
                    if (head.done && head.bufferedCount.get() == 0 && head.buffer.isEmpty() && !head.finishing) {
                        slots.pollFirst();
                        head.finishing = true;
                        head.finishAndNotify();
                    }
                }

                missed = drainWip.addAndGet(-missed);
                if (missed == 0) {
                    break;
                }
            }
        }

        /// Finishes and removes the active inner slots on cancellation, even if their
        /// pending pulls never settle.
        void finishSlots() {
            for (;;) {
                var s = slots.pollFirst();
                if (s == null) {
                    break;
                }
                s.finishing = true;
                s.finishAndNotify();
            }
        }

        /// Cancels everything still running and relays the accumulated error to the
        /// pending pull right away.
        void terminateWithError() {
            done = true;
            stopped = true;
            for (var s : slots) {
                s.canceller.dispose();
            }
            slots.clear();
            var cf = ready.get();
            if (cf != null) {
                ready.lazySet(null);
                current = null;
                var err = errors.get();
                cf.completeExceptionally(err);
            }
        }

        // ----------------------------------------------------------------------------------
        // Slot notification entry points (called from the slot pull trampolines)
        // ----------------------------------------------------------------------------------

        void slotProduced() {
            drain();
        }

        void slotCompleted(EagerInnerSlot<R> slot) {
            drain();
        }

        void slotFailed(EagerInnerSlot<R> slot, Throwable e) {
            errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(e));
            if (errorMode == ErrorMode.IMMEDIATE) {
                terminateWithError();
            } else {
                drain();
            }
        }

        void slotFinishSettled(EagerInnerSlot<R> slot, Throwable fe) {
            if (fe != null && !done && !StreamableHelper.isCancellation(fe)) {
                errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(fe));
            }
            loopUpstream();
            drain();
        }

        static final class EagerInnerSlot<R> extends AtomicInteger {

            @Serial
            private static final long serialVersionUID = -1839087306466305321L;

            final Streamer<? extends R> source;

            final DisposableStreamerCancellation canceller;

            final ConcatMapEagerStreamer<?, R> parent;

            final MpscLinkedQueue<R> buffer;

            /// The number of items currently held by [buffer].
            final AtomicInteger bufferedCount = new AtomicInteger();

            /// Whether the source signalled its terminal event.
            volatile boolean done;

            /// The source's [Streamer#finish()] has been initiated.
            volatile boolean finishing;

            EagerInnerSlot(Streamer<? extends R> source,
                    DisposableStreamerCancellation canceller,
                    ConcatMapEagerStreamer<?, R> parent) {
                this.source = source;
                this.canceller = canceller;
                this.parent = parent;
                this.buffer = new MpscLinkedQueue<>();
            }

            void pull() {
                if (getAndIncrement() != 0) {
                    return;
                }
                var missed = 1;
                for (;;) {
                    if (done || parent.done || parent.finished) {
                        missed = addAndGet(-missed);
                        if (missed == 0) {
                            return;
                        }
                        continue;
                    }
                    if (bufferedCount.get() < parent.bufferSize) {
                        source.next().whenComplete(this::onResult);
                    }
                    missed = addAndGet(-missed);
                    if (missed == 0) {
                        return;
                    }
                }
            }

            void onResult(Boolean v, Throwable e) {
                if (e != null) {
                    done = true;
                    parent.slotFailed(this, e);
                } else if (v) {
                    try {
                        var item = Objects.requireNonNull(source.current(), "The upstream signalled a null value");
                        bufferedCount.incrementAndGet();
                        buffer.offer(item);
                        parent.slotProduced();
                        pull();
                    } catch (Throwable ex) {
                        Exceptions.throwIfFatal(ex);
                        done = true;
                        parent.slotFailed(this, ex);
                    }
                } else {
                    done = true;
                    parent.slotCompleted(this);
                }
            }

            void finishAndNotify() {
                canceller.dispose();
                source.finish().whenComplete((_, fe) -> parent.slotFinishSettled(this, fe));
            }
        }
    }
}
