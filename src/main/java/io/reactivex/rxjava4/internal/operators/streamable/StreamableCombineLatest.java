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
import java.util.concurrent.Future.State;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.BiFunction;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.functions.Function3;
import io.reactivex.rxjava4.functions.Function4;
import io.reactivex.rxjava4.functions.Function5;
import io.reactivex.rxjava4.functions.Function6;
import io.reactivex.rxjava4.functions.Function7;
import io.reactivex.rxjava4.functions.Function8;
import io.reactivex.rxjava4.functions.Function9;
import io.reactivex.rxjava4.internal.util.AtomicThrowable;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Combines the most recent items of the given {@code Streamable} sequences together: after each
 * source has emitted at least once, every emission of any source applies the {@code combiner} to
 * the array of the latest item of each source and signals the resulting item downstream.
 * <p>
 * This is the pull-model counterpart of {@code FlowableCombineLatest}: every source is pumped
 * eagerly and may run up to the configured {@code bufferSize} un-combined rows ahead of the
 * downstream pulls, while items emitted before the gate opens are only remembered as the latest
 * item of their source. If a source completed, its latest item keeps participating in the
 * combination until the remaining sources complete; a source completing without ever emitting an
 * item completes the whole sequence. The {@link StandardBufferedConfig#errorMode() errorMode}
 * governs error handling: {@code IMMEDIATE} terminates at the failure, {@code END} and
 * {@code BOUNDARY} keep combining with the latest item of the failing source and relay the error
 * when the sequence would otherwise complete.
 * @param <R> the result value type
 * @param sources the sources to combine the latest items of
 * @param combiner the function combining the latest item of each source into a result item
 * @param config the configuration record for this operator
 */
public record StreamableCombineLatest<R>(
        Iterable<? extends Streamable<?>> sources,
        Function<? super Object[], ? extends R> combiner,
        StandardBufferedConfig config
) implements Streamable<R> {

    @Override
    public @NonNull Streamer<@NonNull R> stream(@NonNull StreamerCancellation cancellation) {
        var sourcesList = new ArrayList<Streamable<?>>();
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
        var streamer = new CombineLatestStreamer<R>(sourcesList, combiner, config.bufferSize(), config.delayErrors(), cancellation);
        cancellation.add(streamer);
        for (var pump : streamer.pumps) {
            pullPump(streamer, pump);
        }
        return streamer;
    }

    static void pullPump(CombineLatestStreamer<?> parent, CombineLatestStreamer.SourcePump pump) {
        for (;;) {
            if (!pump.state.compareAndSet(CombineLatestStreamer.STATE_IDLE, CombineLatestStreamer.STATE_PULLING)) {
                return;
            }
            if (pump.done.get() || parent.done || parent.cancelled.get()
                    || pump.outstanding.get() >= parent.bufferSize) {
                if (!pump.state.compareAndSet(CombineLatestStreamer.STATE_PULLING, CombineLatestStreamer.STATE_IDLE)) {
                    parent.runPumpFinish(pump);
                }
                return;
            }

            var stage = pump.streamer.next();
            if (stage instanceof CompletableFuture<Boolean> cf) {
                var state = cf.state();
                if (state == State.SUCCESS) {
                    parent.handlePumpResult(pump, cf.getNow(false), null);
                    if (pump.state.compareAndSet(CombineLatestStreamer.STATE_PULLING, CombineLatestStreamer.STATE_IDLE)) {
                        // unlike zip, rows form on emissions: a synchronously completing
                        // source must keep running ahead (requestOne parity), otherwise
                        // it would stall before the gate opens
                        continue;
                    }
                    parent.runPumpFinish(pump);
                    return;
                } else
                if (state == State.FAILED) {
                    parent.handlePumpResult(pump, null, cf.exceptionNow());
                    if (!pump.state.compareAndSet(CombineLatestStreamer.STATE_PULLING, CombineLatestStreamer.STATE_IDLE)) {
                        parent.runPumpFinish(pump);
                    }
                    return;
                } else
                if (state == State.CANCELLED) {
                    parent.handlePumpResult(pump, null, new CancellationException());
                    if (!pump.state.compareAndSet(CombineLatestStreamer.STATE_PULLING, CombineLatestStreamer.STATE_IDLE)) {
                        parent.runPumpFinish(pump);
                    }
                    return;
                }
            }

            stage.whenComplete((hasNext, ex) -> {
                parent.handlePumpResult(pump, hasNext, ex);
                if (pump.state.compareAndSet(CombineLatestStreamer.STATE_PULLING, CombineLatestStreamer.STATE_IDLE)) {
                    if (!pump.done.get() && !parent.done && !parent.cancelled.get()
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

    /**
     * One queued output row: the latest-item snapshot at the time of the emission plus the
     * source whose emission formed the row (its pull credit is released when the row is pulled).
     */
    static final class PendingRow {

        final Object[] values;

        final int owner;

        PendingRow(Object[] values, int owner) {
            this.values = values;
            this.owner = owner;
        }
    }

    static final class CombineLatestStreamer<R>
    implements Streamer<R>, Disposable {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        final List<SourcePump> pumps;

        final Function<? super Object[], ? extends R> combiner;

        final int bufferSize;

        final boolean delayErrors;

        final StreamerCancellation cancellation;

        final AtomicInteger downstreamWip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

        final AtomicThrowable errors = new AtomicThrowable();

        final AtomicBoolean cancelled = new AtomicBoolean();

        final CompletableFuture<Void> onFinish = new CompletableFuture<>();

        final AtomicInteger pumpFinishRemaining = new AtomicInteger();

        final AtomicReference<Throwable> finishError = new AtomicReference<>();

        final Object gate = new Object();

        final ArrayDeque<PendingRow> rowQueue = new ArrayDeque<>();

        final Object[] latest;

        int nonEmptySources;

        int completedSources;

        volatile boolean done;

        volatile R current;

        CombineLatestStreamer(
                List<Streamable<?>> sources,
                Function<? super Object[], ? extends R> combiner,
                int bufferSize,
                boolean delayErrors,
                StreamerCancellation cancellation
        ) {
            this.combiner = combiner;
            this.bufferSize = bufferSize;
            this.delayErrors = delayErrors;
            this.cancellation = cancellation;

            var pumps = new ArrayList<SourcePump>(sources.size());
            for (int i = 0; i < sources.size(); i++) {
                var pumpCancellation = cancellation.derive();
                pumps.add(new SourcePump(i, sources.get(i).stream(pumpCancellation), pumpCancellation));
            }
            this.pumps = pumps;
            this.pumpFinishRemaining.set(pumps.size());
            this.latest = new Object[pumps.size()];
        }

        void handlePumpResult(SourcePump pump, Boolean hasNext, Throwable ex) {
            if (ex != null) {
                pump.done.set(true);
                if (cancelled.get() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                var unwrapped = ExceptionHelper.unwrap(ex);
                if (delayErrors) {
                    // the failing source behaves like a completed one: its latest item
                    // keeps participating, the error is relayed when the sequence would
                    // otherwise complete
                    synchronized (gate) {
                        errors.tryAddThrowableOrReport(unwrapped);
                        if (!done) {
                            if (latest[pump.index] != null) {
                                int completed = completedSources + 1;
                                completedSources = completed;
                                if (completed == latest.length) {
                                    done = true;
                                }
                            } else {
                                done = true;
                            }
                        }
                    }
                    drainDownstream();
                } else {
                    fail(unwrapped);
                }
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                synchronized (gate) {
                    if (done || cancelled.get()) {
                        return;
                    }
                    var value = pump.streamer.current();
                    if (latest[pump.index] == null) {
                        nonEmptySources++;
                    }
                    latest[pump.index] = value;
                    if (nonEmptySources == latest.length) {
                        rowQueue.addLast(new PendingRow(latest.clone(), pump.index));
                        pump.outstanding.incrementAndGet();
                    }
                }
                drainDownstream();
                return;
            }

            pump.done.set(true);
            synchronized (gate) {
                if (!done && !cancelled.get()) {
                    if (latest[pump.index] != null) {
                        int completed = completedSources + 1;
                        completedSources = completed;
                        if (completed == latest.length) {
                            done = true;
                        }
                    } else {
                        done = true;
                    }
                }
            }
            drainDownstream();
        }

        // ----------------------------------------------------------------------------------
        // termination

        void tryTerminate() {
            boolean terminate = false;
            synchronized (gate) {
                if (done && !cancelled.get() && rowQueue.isEmpty()) {
                    terminate = true;
                }
            }
            if (terminate) {
                stopAllPumps(false);
            }
        }

        void fail(Throwable ex) {
            synchronized (gate) {
                errors.tryAddThrowableOrReport(ex);
                done = true;
                rowQueue.clear();
            }
            stopAllPumps(false);
            drainDownstream();
        }

        void stopPump(SourcePump pump, boolean finishPullingPumps) {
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
                        if (finishPullingPumps) {
                            // on finish() and dispose() the pump is finished right away,
                            // without waiting for its in-flight pull: a source whose pull
                            // never settles (one parked on a gate only its own finish()
                            // releases) would otherwise never be finished and the returned
                            // stage would never complete. The pull, if it still settles
                            // afterwards, is absorbed as a cancellation.
                            runPumpFinish(pump);
                        }
                        break;
                    }
                } else {
                    break;
                }
            }
        }

        void stopAllPumps(boolean finishPullingPumps) {
            for (var pump : pumps) {
                stopPump(pump, finishPullingPumps);
            }
        }

        void runPumpFinish(SourcePump pump) {
            // the finish is issued exactly once, by whichever of the stop and the
            // pull-settlement path gets there first
            if (!pump.finishIssued.compareAndSet(false, true)) {
                return;
            }
            StreamableHelper.whenComplete(pump.streamer.finish(), (v, e) -> {
                if (e != null) {
                    finishError.compareAndSet(null, e);
                }
                if (pumpFinishRemaining.decrementAndGet() == 0) {
                    var err = finishError.get();
                    if (err != null) {
                        onFinish.completeExceptionally(err);
                    } else {
                        onFinish.complete(v);
                    }
                }
            });
        }

        // ----------------------------------------------------------------------------------
        // downstream side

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
                        var row = pollRow();
                        if (row != null) {
                            var owner = pumps.get(row.owner);
                            R v;
                            try {
                                v = Objects.requireNonNull(combiner.apply(row.values),
                                        "The combiner returned a null value");
                            } catch (Throwable exc) {
                                Exceptions.throwIfFatal(exc);
                                fail(exc);
                                continue;
                            }

                            pullPump(this, owner);
                            waiter.lazySet(null);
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

        PendingRow pollRow() {
            synchronized (gate) {
                var row = rowQueue.pollFirst();
                if (row != null) {
                    pumps.get(row.owner).outstanding.decrementAndGet();
                }
                return row;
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
        public @NonNull R current() {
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
            stopAllPumps(true);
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
                stopAllPumps(true);
                drainDownstream();
            }
        }

        @Override
        public boolean isDisposed() {
            return cancelled.get();
        }

        static final class SourcePump {

            final int index;

            final Streamer<?> streamer;

            final DisposableStreamerCancellation cancellation;

            final AtomicInteger outstanding = new AtomicInteger();

            final AtomicInteger state = new AtomicInteger(STATE_IDLE);

            final AtomicBoolean done = new AtomicBoolean();

            /// The finish of this source was issued at most once, by whichever of the stop
            /// and the pull-settlement path got there first.
            final AtomicBoolean finishIssued = new AtomicBoolean();

            SourcePump(int index, Streamer<?> streamer, DisposableStreamerCancellation cancellation) {
                this.index = index;
                this.streamer = streamer;
                this.cancellation = cancellation;
            }
        }
    }

    // --------------------------------------------------------------------------------------
    // typed combiner adapters for the fixed arity overloads

    /// Adapts a two-input combiner to the Object-array combiner of the common implementation.
    public static <T1, T2, R> Function<Object[], R> combiner2(BiFunction<? super T1, ? super T2, ? extends R> combiner) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = combiner.apply((T1) a[0], (T2) a[1]);
            return result;
        };
    }

    /// Adapts a three-input combiner to the Object-array combiner of the common implementation.
    public static <T1, T2, T3, R> Function<Object[], R> combiner3(Function3<? super T1, ? super T2, ? super T3, ? extends R> combiner) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = combiner.apply((T1) a[0], (T2) a[1], (T3) a[2]);
            return result;
        };
    }

    /// Adapts a four-input combiner to the Object-array combiner of the common implementation.
    public static <T1, T2, T3, T4, R> Function<Object[], R> combiner4(Function4<? super T1, ? super T2, ? super T3, ? super T4, ? extends R> combiner) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = combiner.apply((T1) a[0], (T2) a[1], (T3) a[2], (T4) a[3]);
            return result;
        };
    }

    /// Adapts a five-input combiner to the Object-array combiner of the common implementation.
    public static <T1, T2, T3, T4, T5, R> Function<Object[], R> combiner5(Function5<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? extends R> combiner) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = combiner.apply((T1) a[0], (T2) a[1], (T3) a[2], (T4) a[3], (T5) a[4]);
            return result;
        };
    }

    /// Adapts a six-input combiner to the Object-array combiner of the common implementation.
    public static <T1, T2, T3, T4, T5, T6, R> Function<Object[], R> combiner6(
            Function6<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? extends R> combiner) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = combiner.apply((T1) a[0], (T2) a[1], (T3) a[2], (T4) a[3], (T5) a[4], (T6) a[5]);
            return result;
        };
    }

    /// Adapts a seven-input combiner to the Object-array combiner of the common implementation.
    public static <T1, T2, T3, T4, T5, T6, T7, R> Function<Object[], R> combiner7(
            Function7<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? super T7, ? extends R> combiner) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = combiner.apply((T1) a[0], (T2) a[1], (T3) a[2], (T4) a[3], (T5) a[4], (T6) a[5], (T7) a[6]);
            return result;
        };
    }

    /// Adapts an eight-input combiner to the Object-array combiner of the common implementation.
    public static <T1, T2, T3, T4, T5, T6, T7, T8, R> Function<Object[], R> combiner8(
            Function8<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? super T7, ? super T8, ? extends R> combiner) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = combiner.apply((T1) a[0], (T2) a[1], (T3) a[2], (T4) a[3], (T5) a[4], (T6) a[5], (T7) a[6], (T8) a[7]);
            return result;
        };
    }

    /// Adapts a nine-input combiner to the Object-array combiner of the common implementation.
    public static <T1, T2, T3, T4, T5, T6, T7, T8, T9, R> Function<Object[], R> combiner9(
            Function9<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? super T7, ? super T8, ? super T9, ? extends R> combiner) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = combiner.apply((T1) a[0], (T2) a[1], (T3) a[2], (T4) a[3], (T5) a[4], (T6) a[5], (T7) a[6], (T8) a[7], (T9) a[8]);
            return result;
        };
    }
}
