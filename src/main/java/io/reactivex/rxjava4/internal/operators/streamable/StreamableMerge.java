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

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.Future.State;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.annotations.Nullable;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardConcurrentBufferedConfig;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.internal.util.AtomicThrowable;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Merges the given {@code Streamable} sequences together: every item of every source is relayed
 * as it arrives (first-come-first-served across the sources), and the sequence completes when all
 * sources have completed and their relayed items have been delivered.
 * <p>
 * This is the pull-model counterpart of {@code FlowableMerge}: every source is pumped eagerly and
 * may run up to {@code bufferSize} items ahead of the downstream pulls, i.e., up to
 * {@code maxConcurrency * bufferSize} items may accumulate in memory while the downstream consumes
 * slowly. The {@code errorMode} governs error handling: {@link ErrorMode#IMMEDIATE} terminates at
 * the failure and disposes the running sources, {@link ErrorMode#END} and
 * {@link ErrorMode#BOUNDARY} keep relaying the remaining sources and relay the error when the
 * sequence would otherwise complete (a merge has no per-source boundary, so the two delayed modes
 * coincide, mirroring the {@code StreamableCombineLatest} treatment).
 * <p>
 * Exactly one of {@code sources} and {@code outerSources} is non-null: the former is the upfront
 * {@link Iterable} of sources (its {@code null} elements fail the stream immediately), the latter
 * is the sequence of sources whose items are activated like inner sources.
 * @param <T> the output value type
 * @param sources the {@link Iterable} sequence of the source {@code Streamable}s, or {@code null}
 * @param outerSources the {@code Streamable} sequence of the source {@code Streamable}s, or
 *                     {@code null}
 * @param config the configuration record for this operator
 */
public record StreamableMerge<T>(
        @Nullable Iterable<? extends Streamable<?>> sources,
        @Nullable Streamable<? extends Streamable<?>> outerSources,
        StandardConcurrentBufferedConfig config
) implements Streamable<T> {

    public StreamableMerge {
        Objects.requireNonNull(config, "config is null");
        if (sources == null && outerSources == null) {
            throw new IllegalArgumentException("One of sources or outerSources must be given");
        }
        if (sources != null && outerSources != null) {
            throw new IllegalArgumentException("Only one of sources and outerSources must be given");
        }
    }

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        List<Streamable<?>> sourcesList = null;
        Streamer<? extends Streamable<?>> upstream = null;
        DisposableStreamerCancellation outerCancellation = null;

        if (sources != null) {
            sourcesList = new ArrayList<>();
            int i = 0;
            for (var inner : sources) {
                if (inner == null) {
                    return StreamableError.createFailed(new NullPointerException("The item at index " + i + " is null"));
                }
                sourcesList.add(inner);
                i++;
            }

            if (sourcesList.isEmpty()) {
                return StreamableEmpty.createEmpty();
            }
        } else {
            outerCancellation = cancellation.derive();
            upstream = outerSources.stream(outerCancellation);
        }

        var streamer = new MergeStreamer<T>(sourcesList, upstream, outerCancellation,
                config.bufferSize(), config.maxConcurrency(), config.errorMode(), cancellation);
        cancellation.add(streamer);
        streamer.start();
        return streamer;
    }

    static final class MergeStreamer<T>
    implements Streamer<T>, Disposable, BiConsumer<Boolean, Throwable> {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        /// The sources not activated yet (the iterable tail, or an inner source just pulled from
        /// the outer sequence), guarded by [gate].
        final ArrayDeque<Streamable<?>> pendingSources;

        /// The outer sequence of sources; {@code null} for the iterable rows.
        final Streamer<? extends Streamable<?>> upstream;

        final DisposableStreamerCancellation outerCancellation;

        final int bufferSize;

        final int maxConcurrency;

        final ErrorMode errorMode;

        final StreamerCancellation cancellation;

        /// The sources with an activated pump; pumps are never removed so the deferred
        /// [MergeStreamer#runPumpFinish] settle can reach all of them.
        final ConcurrentLinkedDeque<SourcePump> pumps = new ConcurrentLinkedDeque<>();

        final AtomicInteger activePumps = new AtomicInteger();

        final AtomicInteger activatedPumps = new AtomicInteger();

        final AtomicInteger completedPumps = new AtomicInteger();

        final AtomicInteger downstreamWip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

        final AtomicThrowable errors = new AtomicThrowable();

        final AtomicBoolean cancelled = new AtomicBoolean();

        final CompletableFuture<Void> onFinish = new CompletableFuture<>();

        final AtomicInteger pumpFinishRemaining = new AtomicInteger();

        final AtomicReference<Throwable> finishError = new AtomicReference<>();

        final AtomicBoolean outerFinishStarted = new AtomicBoolean();

        final Object gate = new Object();

        final ArrayDeque<PendingItem> rowQueue = new ArrayDeque<>();

        final AtomicInteger feedWip = new AtomicInteger();

        /// One outer pull is outstanding; guarded by [feedWip].
        boolean upstreamPending;

        /// The outcome of an outer pull that has not been absorbed yet; guarded by [feedWip].
        Boolean upstreamResult;

        /// An outer failure that has not been absorbed yet; guarded by [feedWip].
        Throwable upstreamFailure;

        /// The outer sequence terminated (successfully or with an error); always true for the
        /// iterable rows.
        volatile boolean upstreamDone;

        /// No new sources are activated nor pulled.
        volatile boolean stopped;

        /// The terminal state has been decided.
        volatile boolean done;

        volatile T current;

        MergeStreamer(
                @Nullable List<Streamable<?>> sourcesList,
                @Nullable Streamer<? extends Streamable<?>> upstream,
                @Nullable DisposableStreamerCancellation outerCancellation,
                int bufferSize,
                int maxConcurrency,
                ErrorMode errorMode,
                StreamerCancellation cancellation
        ) {
            this.pendingSources = new ArrayDeque<>();
            if (sourcesList != null) {
                this.pendingSources.addAll(sourcesList);
                this.upstreamDone = true;
            }
            this.upstream = upstream;
            this.outerCancellation = outerCancellation;
            this.bufferSize = bufferSize;
            this.maxConcurrency = maxConcurrency;
            this.errorMode = errorMode;
            this.cancellation = cancellation;
            if (upstream != null) {
                this.pumpFinishRemaining.set(1);
            }
        }

        /// Activates the initially available sources and starts consuming the outer sequence.
        void start() {
            feed();
        }

        // ----------------------------------------------------------------------------------
        // source activation and the outer loop, serialized by feedWip
        // ----------------------------------------------------------------------------------

        @Override
        public void accept(Boolean v, Throwable e) {
            upstreamResult = v;
            upstreamFailure = ExceptionHelper.unwrap(e);
            feed();
        }

        void feed() {
            if (feedWip.getAndIncrement() != 0) {
                return;
            }

            var missed = 1;
            for (;;) {
                if (!done && !stopped && !cancelled.get()) {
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
                            if (StreamableHelper.isCancellation(e)) {
                                // dispose-induced shutdown of the outer: the terminal state has
                                // been decided elsewhere
                            } else {
                                upstreamDone = true;
                                handleSourceFailure(e);
                            }
                        } else
                        if (v) {
                            Streamable<?> inner = null;
                            try {
                                inner = Objects.requireNonNull(upstream.current(),
                                        "The outer source signalled a null value");
                            } catch (Throwable ex) {
                                Exceptions.throwIfFatal(ex);
                                upstreamDone = true;
                                handleSourceFailure(ExceptionHelper.unwrap(ex));
                            }
                            if (inner != null) {
                                synchronized (gate) {
                                    pendingSources.addLast(inner);
                                }
                            }
                        } else {
                            upstreamDone = true;
                            synchronized (gate) {
                                checkCompletion();
                            }
                        }
                    }

                    // Activate available sources while below the concurrency cap
                    for (;;) {
                        if (done || stopped || cancelled.get() || activePumps.get() >= maxConcurrency) {
                            break;
                        }
                        Streamable<?> s;
                        synchronized (gate) {
                            s = pendingSources.pollFirst();
                        }
                        if (s == null) {
                            break;
                        }
                        activate(s);
                    }

                    // Pull the outer sequence ahead while below the concurrency cap
                    if (upstream != null && !upstreamPending && !upstreamDone && !stopped
                            && !done && !cancelled.get() && activePumps.get() < maxConcurrency) {
                        upstreamPending = true;
                        upstream.next().whenComplete(this);
                    }
                }

                missed = feedWip.addAndGet(-missed);
                if (missed == 0) {
                    break;
                }
            }
        }

        void activate(Streamable<?> s) {
            DisposableStreamerCancellation pumpCancellation;
            Streamer<?> streamer;
            try {
                pumpCancellation = cancellation.derive();
                streamer = s.stream(pumpCancellation);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                handleSourceFailure(ExceptionHelper.unwrap(ex));
                return;
            }
            pumpFinishRemaining.incrementAndGet();
            var pump = new SourcePump(streamer, pumpCancellation);
            pumps.addLast(pump);
            activePumps.incrementAndGet();
            activatedPumps.incrementAndGet();
            pullPump(this, pump);
        }

        // ----------------------------------------------------------------------------------
        // pumps: one serialized pull loop per source
        // ----------------------------------------------------------------------------------

        static void pullPump(MergeStreamer<?> parent, SourcePump pump) {
            for (;;) {
                if (!pump.state.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                    return;
                }
                if (pump.done.get() || parent.done || parent.stopped || parent.cancelled.get()
                        || pump.outstanding.get() >= parent.bufferSize) {
                    if (!pump.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        parent.runPumpFinish(pump);
                    }
                    return;
                }

                var stage = pump.streamer.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == State.SUCCESS) {
                        parent.handlePumpResult(pump, cf.getNow(false), null);
                        if (pump.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            // items relay on emissions: a synchronously completing source must
                            // keep running ahead (requestOne parity), otherwise a source that
                            // completes synchronously would stall before the others finish
                            continue;
                        }
                        parent.runPumpFinish(pump);
                        return;
                    } else
                    if (state == State.FAILED) {
                        parent.handlePumpResult(pump, null, cf.exceptionNow());
                        if (!pump.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            parent.runPumpFinish(pump);
                        }
                        return;
                    } else
                    if (state == State.CANCELLED) {
                        parent.handlePumpResult(pump, null, new CancellationException());
                        if (!pump.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            parent.runPumpFinish(pump);
                        }
                        return;
                    }
                }

                stage.whenComplete((hasNext, ex) -> {
                    parent.handlePumpResult(pump, hasNext, ex);
                    if (pump.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        if (!pump.done.get() && !parent.done && !parent.stopped && !parent.cancelled.get()
                                && pump.outstanding.get() < parent.bufferSize) {
                            pullPump(parent, pump);
                        }
                    } else {
                        parent.runPumpFinish(pump);
                    }
                });
                return;
            }
        }

        void handlePumpResult(SourcePump pump, Boolean hasNext, Throwable ex) {
            if (ex != null) {
                pump.done.set(true);
                completedPumps.incrementAndGet();
                activePumps.decrementAndGet();
                if ((cancelled.get() || stopped) && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                if (done) {
                    // the terminal state has been decided (for example by the disposal of the
                    // running sources during an immediate failure): absorb silently
                    return;
                }
                handleSourceFailure(ex);
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                Object value;
                try {
                    value = Objects.requireNonNull(pump.streamer.current(),
                            "The upstream signalled a null value");
                } catch (Throwable exc) {
                    Exceptions.throwIfFatal(exc);
                    pump.done.set(true);
                    completedPumps.incrementAndGet();
                    activePumps.decrementAndGet();
                    handleSourceFailure(ExceptionHelper.unwrap(exc));
                    return;
                }

                synchronized (gate) {
                    if (done || stopped || cancelled.get()) {
                        return;
                    }
                    rowQueue.addLast(new PendingItem(value, pump));
                    pump.outstanding.incrementAndGet();
                }
                drainDownstream();
                return;
            }

            pump.done.set(true);
            completedPumps.incrementAndGet();
            activePumps.decrementAndGet();
            synchronized (gate) {
                if (!done && !cancelled.get()) {
                    checkCompletion();
                }
            }
            feed();
            drainDownstream();
        }

        /// Records a source failure according to the [ErrorMode].
        void handleSourceFailure(Throwable ex) {
            var unwrapped = ExceptionHelper.unwrap(ex);
            if (errorMode == ErrorMode.IMMEDIATE) {
                fail(unwrapped);
            } else {
                synchronized (gate) {
                    errors.tryAddThrowableOrReport(unwrapped);
                    if (!done) {
                        checkCompletion();
                    }
                }
                feed();
                drainDownstream();
            }
        }

        /// Must be called while holding [gate]: terminates the sequence when no source is
        /// pending or running anymore.
        void checkCompletion() {
            if (!done && upstreamDone && pendingSources.isEmpty()
                    && completedPumps.get() == activatedPumps.get()) {
                done = true;
            }
        }

        // ----------------------------------------------------------------------------------
        // termination
        // ----------------------------------------------------------------------------------

        void tryTerminate() {
            boolean terminate = false;
            synchronized (gate) {
                if (done && !cancelled.get() && rowQueue.isEmpty()) {
                    terminate = true;
                }
            }
            if (terminate) {
                stopAllPumps();
                finishOuter();
            }
        }

        void fail(Throwable ex) {
            synchronized (gate) {
                errors.tryAddThrowableOrReport(ex);
                done = true;
                stopped = true;
                rowQueue.clear();
            }
            for (var pump : pumps) {
                pump.cancellation.dispose();
            }
            if (outerCancellation != null) {
                outerCancellation.dispose();
            }
            stopAllPumps();
            finishOuter();
            drainDownstream();
        }

        void stopPump(SourcePump pump) {
            for (;;) {
                int s = pump.state.get();
                if (s == STATE_IDLE) {
                    if (pump.state.compareAndSet(STATE_IDLE, STATE_FINISHING)) {
                        runPumpFinish(pump);
                        break;
                    }
                } else
                if (s == STATE_PULLING) {
                    if (pump.state.compareAndSet(STATE_PULLING, STATE_CANCELLED_WHILE_PULLING)) {
                        break;
                    }
                } else {
                    break;
                }
            }
        }

        void stopAllPumps() {
            for (var pump : pumps) {
                stopPump(pump);
            }
        }

        void finishOuter() {
            if (upstream != null && outerFinishStarted.compareAndSet(false, true)) {
                StreamableHelper.whenComplete(upstream.finish(), (_, e) -> {
                    if (e != null && !done && !cancelled.get() && !StreamableHelper.isCancellation(e)) {
                        finishError.compareAndSet(null, ExceptionHelper.unwrap(e));
                    }
                    settleFinish();
                });
            }
        }

        void runPumpFinish(SourcePump pump) {
            StreamableHelper.whenComplete(pump.streamer.finish(), (_, e) -> {
                if (e != null && !done && !cancelled.get() && !StreamableHelper.isCancellation(e)) {
                    finishError.compareAndSet(null, ExceptionHelper.unwrap(e));
                }
                settleFinish();
            });
        }

        void settleFinish() {
            if (pumpFinishRemaining.decrementAndGet() == 0) {
                var err = finishError.get();
                if (err != null) {
                    onFinish.completeExceptionally(err);
                } else {
                    onFinish.complete(null);
                }
            }
        }

        // ----------------------------------------------------------------------------------
        // downstream side
        // ----------------------------------------------------------------------------------

        void drainDownstream() {
            if (downstreamWip.getAndIncrement() != 0) {
                return;
            }
            do {
                tryTerminate();
                var cf = waiter.get();
                if (cf != null) {
                    if (cancelled.get()) {
                        waiter.lazySet(null);
                        current = null;
                        cf.completeExceptionally(new CancellationException());
                    } else {
                        var item = pollItem();
                        if (item != null) {
                            var owner = item.owner;

                            // the relay releases the owner's credit and resumes its pump before
                            // the downstream is unblocked (combineLatest drain ordering)
                            pullPump(this, owner);
                            waiter.lazySet(null);
                            @SuppressWarnings("unchecked")
                            var v = (T) item.value;
                            current = v;
                            cf.complete(true);
                        } else
                        if (done) {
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
                }
            } while (downstreamWip.decrementAndGet() != 0);
        }

        PendingItem pollItem() {
            synchronized (gate) {
                var item = rowQueue.pollFirst();
                if (item != null) {
                    item.owner.outstanding.decrementAndGet();
                }
                return item;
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
            synchronized (gate) {
                done = true;
                rowQueue.clear();
            }
            for (var pump : pumps) {
                pump.cancellation.dispose();
            }
            if (outerCancellation != null) {
                outerCancellation.dispose();
            }
            stopAllPumps();
            finishOuter();
            drainDownstream();
            return onFinish;
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
                synchronized (gate) {
                    done = true;
                    rowQueue.clear();
                }
                for (var pump : pumps) {
                    pump.cancellation.dispose();
                }
                if (outerCancellation != null) {
                    outerCancellation.dispose();
                }
                stopAllPumps();
                finishOuter();
                drainDownstream();
            }
        }

        @Override
        public boolean isDisposed() {
            return cancelled.get();
        }

        /// One queued output item: the relayed value plus the source whose pump produced it
        /// (its pull credit is released when the item is pulled).
        static final class PendingItem {

            final Object value;

            final SourcePump owner;

            PendingItem(Object value, SourcePump owner) {
                this.value = value;
                this.owner = owner;
            }
        }

        static final class SourcePump {

            final Streamer<?> streamer;

            final DisposableStreamerCancellation cancellation;

            final AtomicInteger outstanding = new AtomicInteger();

            final AtomicInteger state = new AtomicInteger(STATE_IDLE);

            final AtomicBoolean done = new AtomicBoolean();

            SourcePump(Streamer<?> streamer, DisposableStreamerCancellation cancellation) {
                this.streamer = streamer;
                this.cancellation = cancellation;
            }
        }
    }
}
