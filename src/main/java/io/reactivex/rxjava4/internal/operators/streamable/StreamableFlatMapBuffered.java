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

import io.reactivex.rxjava4.annotations.*;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.*;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.queue.MpscLinkedQueue;
import io.reactivex.rxjava4.internal.util.*;

/**
 * Maps each upstream item onto a {@code Streamable} and runs up to {@code maxConcurrency} inner
 * {@code Streamable}s concurrently, relaying their items as they arrive (first-come-first-served
 * across the inner sources). Optionally, an upstream error is mapped onto a continuation inner
 * source via {@code onErrorMapper} and an upstream completion onto a continuation inner source
 * via {@code onCompleteSupplier}, whose items are merged like any other inner source.
 * <p>
 * The memory contract: up to {@code maxConcurrency} inner sources may buffer up to
 * {@code bufferSize} items each ahead of the merge point, i.e., up to
 * {@code maxConcurrency * bufferSize} items may accumulate in memory while the downstream
 * consumes slowly.
 * <p>
 * The {@code errorMode} governs error handling: {@link ErrorMode#IMMEDIATE} stops at the
 * failure and disposes the running sources, {@link ErrorMode#BOUNDARY} relays the buffered
 * items of the failing inner source before disposing the others and signaling the error and
 * {@link ErrorMode#END} drains all the running and buffered inner sources before relaying the
 * error(s) at the very end.
 * @param <T> the upstream value type
 * @param <R> the inner and output value type
 */
public record StreamableFlatMapBuffered<T, R>(
        Streamable<T> source,
        Function<? super T, ? extends Streamable<? extends R>> mapper,
        int maxConcurrency,
        int bufferSize,
        ErrorMode errorMode,
        @Nullable Function<? super Throwable, ? extends Streamable<? extends R>> onErrorMapper,
        @Nullable Supplier<? extends Streamable<? extends R>> onCompleteSupplier
)
implements Streamable<R>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamable<@NonNull T> source() {
        return source;
    }

    /**
     * Returns a mapper that turns each upstream item into the inner sequence the
     * {@code mapper} provides, with every inner item combined with the very upstream item
     * that created the inner sequence via the {@code combiner} function.
     * @param <T> the upstream value type
     * @param <U> the inner value type
     * @param <R> the combined output value type
     * @param mapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @param combiner the function that combines an upstream item with an inner item
     * @return the new combining {@link Function} instance
     */
    public static <T, U, R> Function<T, Streamable<R>> withCombiner(
            Function<? super T, ? extends Streamable<? extends U>> mapper,
            BiFunction<? super T, ? super U, ? extends R> combiner) {
        return t -> {
            var inner = Objects.requireNonNull(mapper.apply(t), "The mapper returned a null value.");
            return inner.map(u -> combiner.apply(t, u));
        };
    }

    @Override
    public @NonNull Streamer<@NonNull R> stream(@NonNull StreamerCancellation cancellation) {
        var streamer = new FlatMapBufferedStreamer<>(source.stream(cancellation), mapper, maxConcurrency,
                bufferSize, errorMode, onErrorMapper, onCompleteSupplier, cancellation);
        cancellation.add(streamer);
        streamer.loopUpstream();
        return streamer;
    }

    static final class FlatMapBufferedStreamer<T, R> implements Streamer<R>, Disposable,
            BiConsumer<Boolean, Throwable> {

        final Streamer<T> upstream;

        final Function<? super T, ? extends Streamable<? extends R>> mapper;

        final int maxConcurrency;

        final int bufferSize;

        final ErrorMode errorMode;

        final Function<? super Throwable, ? extends Streamable<? extends R>> onErrorMapper;

        final Supplier<? extends Streamable<? extends R>> onCompleteSupplier;

        final StreamerCancellation mainCanceller;

        /// The inner sources still being consumed, in creation order.
        final ConcurrentLinkedDeque<InnerSlot<R>> slots;

        /// The inner sources with at least one buffered item ready to be relayed.
        final MpscLinkedQueue<InnerSlot<R>> ready;

        final AtomicThrowable errors;

        final AtomicReference<CompletableFuture<Boolean>> waiter;

        final AtomicBoolean cancelled;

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

        /// [#finish()] has been called by the downstream (as opposed to [dispose()], the
        /// hard cancellation that only disposes the inner resources).
        volatile boolean finished;

        /// The terminal state has been decided.
        boolean done;

        /// The failing inner source whose buffered items [ErrorMode#BOUNDARY] keeps relaying.
        InnerSlot<R> failingSlot;

        volatile R current;

        FlatMapBufferedStreamer(Streamer<T> upstream,
                Function<? super T, ? extends Streamable<? extends R>> mapper,
                int maxConcurrency,
                int bufferSize,
                ErrorMode errorMode,
                Function<? super Throwable, ? extends Streamable<? extends R>> onErrorMapper,
                Supplier<? extends Streamable<? extends R>> onCompleteSupplier,
                StreamerCancellation container) {
            this.upstream = upstream;
            this.mapper = mapper;
            this.maxConcurrency = maxConcurrency;
            this.bufferSize = bufferSize;
            this.errorMode = errorMode;
            this.onErrorMapper = onErrorMapper;
            this.onCompleteSupplier = onCompleteSupplier;
            this.mainCanceller = container;
            this.slots = new ConcurrentLinkedDeque<>();
            this.ready = new MpscLinkedQueue<>();
            this.errors = new AtomicThrowable();
            this.waiter = new AtomicReference<>();
            this.cancelled = new AtomicBoolean();
            this.upstreamWip = new AtomicInteger();
            this.drainWip = new AtomicInteger();
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            waiter.lazySet(cf);
            drain();
            return cf;
        }

        @Override
        public R current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            if (cancelled.compareAndSet(false, true)) {
                finished = true;
                // The active inners must still be finished on cancellation: their pending
                // pulls settling (or finish() itself) re-enters their drain loop, and without
                // this the inner sources are disposed but never finished.
                finishSlots();
                stopEverything();
            }
            return upstream.finish();
        }

        /// Finishes and removes the active inner slots on cancellation, even if their
        /// pending pulls never settle.
        void finishSlots() {
            for (;;) {
                var s = slots.pollFirst();
                if (s == null) {
                    break;
                }
                s.finishAndNotify();
            }
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
                stopEverything();
                upstream.finish().whenComplete((_, _) -> { });
            }
        }

        @Override
        public boolean isDisposed() {
            return cancelled.get();
        }

        void stopEverything() {
            for (var s : slots) {
                s.canceller.dispose();
            }
            slots.clear();
            ready.clear();
            drain();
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
                if (cancelled.get()) {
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
                        if (!(cancelled.get() && StreamableHelper.isCancellation(e))) {
                            // Only mark the upstream done after the error continuation
                            // slot exists: a concurrent drain() seeing upstreamDone with
                            // no slots would otherwise terminate the sequence and drop
                            // the continuation's items.
                            handleOuterError(e);
                            upstreamDone = true;
                            drain();
                        }
                    } else if (v) {
                        if (!done) {
                            createSlot(upstream.current());
                        }
                    } else {
                        if (!done) {
                            // Same ordering as the error path above, for the completion
                            // continuation slot.
                            handleOuterComplete();
                            upstreamDone = true;
                            drain();
                        }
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

        void handleOuterError(Throwable e) {
            if (onErrorMapper != null) {
                // The failure is replaced by the continuation inner source it maps onto.
                try {
                    var ic = mainCanceller.derive();
                    var cont = Objects.requireNonNull(onErrorMapper.apply(e), "The onErrorMapper returned a null value.")
                            .stream(ic);
                    offerSlot(new InnerSlot<>(cont, ic, this));
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(ex));
                    stopped = true;
                }
            } else {
                errors.tryAddThrowableOrReport(e);
                stopped = true;
            }
            drain();
        }

        void handleOuterComplete() {
            if (onCompleteSupplier != null) {
                try {
                    var ic = mainCanceller.derive();
                    var cont = Objects.requireNonNull(onCompleteSupplier.get(), "The onCompleteSupplier returned a null value.")
                            .stream(ic);
                    offerSlot(new InnerSlot<>(cont, ic, this));
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(ex));
                    stopped = true;
                }
            }
            drain();
        }

        void createSlot(T item) {
            Streamer<? extends R> s;
            DisposableStreamerCancellation ic;
            try {
                ic = mainCanceller.derive();
                s = Objects.requireNonNull(mapper.apply(item), "The mapper returned a null value.").stream(ic);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(ex));
                stopped = true;
                upstreamDone = true;
                if (errorMode == ErrorMode.IMMEDIATE) {
                    terminateWithError();
                } else {
                    drain();
                }
                return;
            }
            offerSlot(new InnerSlot<>(s, ic, this));
        }

        void offerSlot(InnerSlot<R> slot) {
            slots.offerLast(slot);
            if (finished) {
                // The stream was finished while the slot was being created.
                slot.finishAndNotify();
                return;
            }
            slot.pull();
            drain();
        }

        // ----------------------------------------------------------------------------------
        // Downstream drain: relays the buffered items of the inner sources as they arrive
        // (first-come-first-served), serialized by [drainWip].
        // ----------------------------------------------------------------------------------

        void drain() {
            if (drainWip.getAndIncrement() != 0) {
                return;
            }

            var missed = 1;
            for (;;) {
                // Cancellation unblocks the parked pull right away
                var cf = waiter.get();
                if (cf != null && cancelled.get()) {
                    waiter.lazySet(null);
                    current = null;
                    cf.completeExceptionally(new CancellationException());
                }

                if (cancelled.get()) {
                    missed = drainWip.addAndGet(-missed);
                    if (missed == 0) {
                        break;
                    }
                    continue;
                }

                // Decide the error termination; the delivery re-runs for every consumer
                // pull that arrives afterwards
                if (!done && errors.get() != null) {
                    if (errorMode == ErrorMode.IMMEDIATE) {
                        terminateWithError();
                    } else
                    if (errorMode == ErrorMode.BOUNDARY) {
                        var fs = failingSlot;
                        if (fs == null || (fs.done && fs.buffer.isEmpty())) {
                            terminateWithError();
                        }
                    }
                }

                // Relay one buffered item per consumer pull
                if (!done) {
                    cf = waiter.get();
                    if (cf != null) {
                        var fs = failingSlot;
                        for (;;) {
                            InnerSlot<R> slot;
                            if (errorMode == ErrorMode.BOUNDARY && errors.get() != null && fs != null
                                    && !fs.buffer.isEmpty()) {
                                // BOUNDARY: only the failing source's buffered items are relayed
                                slot = fs;
                            } else {
                                slot = ready.poll();
                                if (slot == null) {
                                    break;
                                }
                            }
                            var v = slot.buffer.poll();
                            if (v != null) {
                                slot.bufferedCount.decrementAndGet();
                                waiter.lazySet(null);
                                current = v;
                                cf.complete(true);
                                slot.pull();
                                if (!slot.buffer.isEmpty()) {
                                    // The slot still has relayable items: queue it again so the
                                    // next pull round-robins across the ready sources.
                                    ready.offer(slot);
                                }
                                break;
                            }
                            // Stale queue entry of an already drained slot: try the next one
                        }
                    }

                    // Retire fully drained inner sources
                    for (var s : slots) {
                        if (s.done && s.buffer.isEmpty() && !s.finishing) {
                            slots.remove(s);
                            s.finishing = true;
                            s.finishAndNotify();
                            break;
                        }
                    }

                    // Terminate when nothing is running or buffered anymore
                    if (!done && upstreamDone && slots.isEmpty()) {
                        done = true;
                        cf = waiter.get();
                        if (cf != null) {
                            waiter.lazySet(null);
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
                    // Terminal state: serve every subsequent pull with it
                    cf = waiter.get();
                    if (cf != null) {
                        waiter.lazySet(null);
                        current = null;
                        var err = errors.get();
                        if (err != null) {
                            cf.completeExceptionally(err);
                        } else {
                            cf.complete(false);
                        }
                    }
                }

                missed = drainWip.addAndGet(-missed);
                if (missed == 0) {
                    break;
                }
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
            ready.clear();
            var cf = waiter.get();
            if (cf != null) {
                waiter.lazySet(null);
                current = null;
                var err = errors.get();
                cf.completeExceptionally(err);
            }
        }

        // ----------------------------------------------------------------------------------
        // Slot notification entry points (called from the slot pull trampolines)
        // ----------------------------------------------------------------------------------

        void slotProduced(InnerSlot<R> slot) {
            ready.offer(slot);
            drain();
        }

        void slotCompleted(InnerSlot<R> slot) {
            drain();
        }

        void slotFailed(InnerSlot<R> slot, Throwable e) {
            if (!done && !(cancelled.get() && StreamableHelper.isCancellation(e))) {
                errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(e));
                if (failingSlot == null) {
                    failingSlot = slot;
                }
            }
            if (errorMode == ErrorMode.IMMEDIATE) {
                terminateWithError();
            } else {
                drain();
            }
        }

        void slotFinishSettled(InnerSlot<R> slot, Throwable fe) {
            if (fe != null && !done && !cancelled.get() && !StreamableHelper.isCancellation(fe)) {
                errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(fe));
            }
            loopUpstream();
            drain();
        }

        static final class InnerSlot<R> extends AtomicInteger {

            @Serial
            private static final long serialVersionUID = -8205816995894142344L;

            final Streamer<? extends R> source;

            final DisposableStreamerCancellation canceller;

            final FlatMapBufferedStreamer<?, R> parent;

            final MpscLinkedQueue<R> buffer;

            /// The number of items currently held by [buffer].
            final AtomicInteger bufferedCount = new AtomicInteger();

            /// Whether the source signalled its terminal event.
            volatile boolean done;

            /// The source's [Streamer#finish()] has been initiated.
            volatile boolean finishing;

            /// Guards [finishAndNotify()] so the finish is initiated exactly once.
            final AtomicBoolean finishInitiated = new AtomicBoolean();

            InnerSlot(Streamer<? extends R> source,
                    DisposableStreamerCancellation canceller,
                    FlatMapBufferedStreamer<?, R> parent) {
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
                    if (done || parent.done || parent.cancelled.get()) {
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
                        parent.slotProduced(this);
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

            /// Initiates the source's finish exactly once, removing the slot from the
            /// active set, disposing its canceller and notifying the parent on settle.
            void finishAndNotify() {
                if (!finishInitiated.compareAndSet(false, true)) {
                    return;
                }
                finishing = true;
                parent.slots.remove(this);
                canceller.dispose();
                source.finish().whenComplete((_, fe) -> parent.slotFinishSettled(this, fe));
            }
        }
    }
}
