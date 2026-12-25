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
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.BiFunction;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.functions.Function3;
import io.reactivex.rxjava4.functions.Function4;
import io.reactivex.rxjava4.functions.Function5;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.AtomicThrowable;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Combines each item of the main source with the latest item of each other source via the
 * {@code combiner}: a row is formed only when the main source produces an item, never when an
 * other source does (unlike {@code StreamableCombineLatest}).
 * <p>
 * This is the {@code StreamableCombineLatest} engine with its pump rule applied to the two
 * roles: a source is bounded only by the un-pulled rows it owns. The main source owns the
 * rows and is pulled ahead up to {@code bufferSize} un-pulled rows; the other sources own no
 * rows and are consumed without a bound until they complete, the pull-model counterpart of the
 * unbounded other consumption of {@code FlowableWithLatestFrom}. The other sources are started
 * before the main one, so a synchronous other source is consumed completely before the first
 * main item is looked at and only its latest item takes part. A main item that arrives before
 * every other source produced an item forms no row. An other source completing after its
 * first item keeps its item taking part; one completing without an item completes the
 * sequence. A failure of any source or of the combiner fails the sequence right away, and the
 * completion of the main source completes it after the queued rows.
 * @param <T> the element type of the main source
 * @param <R> the result value type
 * @param source the main source, the only one whose items form rows
 * @param others the other sources whose latest items take part
 * @param combiner the function combining a main item with the latest item of each other source
 * @param bufferSize the number of un-pulled rows the main source may run ahead
 */
public record StreamableWithLatestFrom<T, R>(
        Streamable<T> source,
        Iterable<? extends Streamable<?>> others,
        Function<? super Object[], ? extends R> combiner,
        int bufferSize
) implements Streamable<R>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamable<@NonNull T> source() {
        return source;
    }

    @Override
    public @NonNull Streamer<@NonNull R> stream(@NonNull StreamerCancellation cancellation) {
        var othersList = new ArrayList<Streamable<?>>();
        int i = 0;
        try {
            for (var other : others) {
                if (other == null) {
                    return StreamableError.createFailed(new NullPointerException("The item at index " + i + " is null"));
                }
                othersList.add(other);
                i++;
            }
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            return StreamableError.createFailed(ex);
        }

        var streamer = new WithLatestFromStreamer<R>(source, othersList, combiner, bufferSize, cancellation);
        cancellation.add(streamer);
        // the other sources are pulled first, then the main one
        for (var pump : streamer.others) {
            pullPump(streamer, pump);
        }
        pullPump(streamer, streamer.main);
        return streamer;
    }

    static void pullPump(WithLatestFromStreamer<?> parent, WithLatestFromStreamer.SourcePump pump) {
        for (;;) {
            if (!pump.state.compareAndSet(WithLatestFromStreamer.STATE_IDLE, WithLatestFromStreamer.STATE_PULLING)) {
                return;
            }
            if (pump.done.get() || parent.done || parent.cancelled.get()
                    || (pump.main && pump.outstanding.get() >= parent.bufferSize)) {
                if (!pump.state.compareAndSet(WithLatestFromStreamer.STATE_PULLING, WithLatestFromStreamer.STATE_IDLE)) {
                    parent.runPumpFinish(pump);
                }
                return;
            }

            var stage = pump.streamer.next();
            if (stage instanceof CompletableFuture<Boolean> cf) {
                var state = cf.state();
                if (state == State.SUCCESS) {
                    parent.handlePumpResult(pump, cf.getNow(false), null);
                    if (pump.state.compareAndSet(WithLatestFromStreamer.STATE_PULLING, WithLatestFromStreamer.STATE_IDLE)) {
                        // rows form on emissions: a synchronously completing source must keep
                        // running ahead, otherwise it would stall before every other source
                        // produced an item
                        continue;
                    }
                    parent.runPumpFinish(pump);
                    return;
                } else
                if (state == State.FAILED) {
                    parent.handlePumpResult(pump, null, cf.exceptionNow());
                    if (!pump.state.compareAndSet(WithLatestFromStreamer.STATE_PULLING, WithLatestFromStreamer.STATE_IDLE)) {
                        parent.runPumpFinish(pump);
                    }
                    return;
                } else
                if (state == State.CANCELLED) {
                    parent.handlePumpResult(pump, null, new CancellationException());
                    if (!pump.state.compareAndSet(WithLatestFromStreamer.STATE_PULLING, WithLatestFromStreamer.STATE_IDLE)) {
                        parent.runPumpFinish(pump);
                    }
                    return;
                }
            }

            stage.whenComplete((hasNext, ex) -> {
                parent.handlePumpResult(pump, hasNext, ex);
                if (pump.state.compareAndSet(WithLatestFromStreamer.STATE_PULLING, WithLatestFromStreamer.STATE_IDLE)) {
                    if (!pump.done.get() && !parent.done && !parent.cancelled.get()
                            && (!pump.main || pump.outstanding.get() < parent.bufferSize)) {
                        pullPump(parent, pump);
                    }
                } else {
                    parent.runPumpFinish(pump);
                }
            });
            return;
        }
    }

    static final class WithLatestFromStreamer<R>
    implements Streamer<R>, Disposable {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        final SourcePump main;

        final List<SourcePump> others;

        final Function<? super Object[], ? extends R> combiner;

        final int bufferSize;

        final StreamerCancellation cancellation;

        final AtomicInteger downstreamWip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

        final AtomicThrowable errors = new AtomicThrowable();

        final AtomicBoolean cancelled = new AtomicBoolean();

        final CompletableFuture<Void> onFinish = new CompletableFuture<>();

        final AtomicInteger pumpFinishRemaining = new AtomicInteger();

        final AtomicReference<Throwable> finishError = new AtomicReference<>();

        final Object gate = new Object();

        /// The queued rows: a main item followed by the latest item of each other source.
        final ArrayDeque<Object[]> rowQueue = new ArrayDeque<>();

        /// The latest item of each other source; {@code null} until that source produced one.
        final Object[] latest;

        /// The number of other sources that produced an item so far.
        int nonEmptySources;

        /// Every other source produced at least one item (trivially so when there are none).
        boolean ready;

        volatile boolean done;

        volatile R current;

        WithLatestFromStreamer(
                Streamable<?> source,
                List<Streamable<?>> others,
                Function<? super Object[], ? extends R> combiner,
                int bufferSize,
                StreamerCancellation cancellation
        ) {
            this.combiner = combiner;
            this.bufferSize = bufferSize;
            this.cancellation = cancellation;

            var pumps = new ArrayList<SourcePump>(others.size());
            for (int i = 0; i < others.size(); i++) {
                var pumpCancellation = cancellation.derive();
                pumps.add(new SourcePump(i, false, others.get(i).stream(pumpCancellation), pumpCancellation));
            }
            this.others = pumps;
            this.latest = new Object[pumps.size()];
            this.ready = pumps.isEmpty();

            var mainCancellation = cancellation.derive();
            this.main = new SourcePump(-1, true, source.stream(mainCancellation), mainCancellation);

            this.pumpFinishRemaining.set(pumps.size() + 1);
        }

        void handlePumpResult(SourcePump pump, Boolean hasNext, Throwable ex) {
            if (ex != null) {
                pump.done.set(true);
                if (cancelled.get() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                fail(ExceptionHelper.unwrap(ex));
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                synchronized (gate) {
                    if (done || cancelled.get()) {
                        return;
                    }
                    var value = pump.streamer.current();
                    if (pump.main) {
                        if (ready) {
                            var values = new Object[latest.length + 1];
                            values[0] = value;
                            System.arraycopy(latest, 0, values, 1, latest.length);
                            rowQueue.addLast(values);
                            pump.outstanding.incrementAndGet();
                        }
                        // otherwise the main item is skipped: an other source did not produce an item yet
                    } else {
                        if (latest[pump.index] == null) {
                            latest[pump.index] = value;
                            nonEmptySources++;
                            if (nonEmptySources == latest.length) {
                                ready = true;
                            }
                        } else {
                            latest[pump.index] = value;
                        }
                    }
                }
                drainDownstream();
                return;
            }

            pump.done.set(true);
            synchronized (gate) {
                if (!done && !cancelled.get() && (pump.main || latest[pump.index] == null)) {
                    // the main source completed, or an other source did so without an item:
                    // no further main item can be combined
                    done = true;
                }
            }
            drainDownstream();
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
            for (var pump : others) {
                stopPump(pump, finishPullingPumps);
            }
            stopPump(main, finishPullingPumps);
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
                        var values = pollRow();
                        if (values != null) {
                            R v;
                            try {
                                v = Objects.requireNonNull(combiner.apply(values),
                                        "The combiner returned a null value");
                            } catch (Throwable exc) {
                                Exceptions.throwIfFatal(exc);
                                fail(exc);
                                continue;
                            }

                            pullPump(this, main);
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

        Object[] pollRow() {
            synchronized (gate) {
                var values = rowQueue.pollFirst();
                if (values != null) {
                    main.outstanding.decrementAndGet();
                }
                return values;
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
            for (var pump : others) {
                pump.cancellation.dispose();
            }
            main.cancellation.dispose();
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
                for (var pump : others) {
                    pump.cancellation.dispose();
                }
                main.cancellation.dispose();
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

            final boolean main;

            final Streamer<?> streamer;

            final DisposableStreamerCancellation cancellation;

            /// The number of rows this source formed that were not pulled by the downstream yet.
            final AtomicInteger outstanding = new AtomicInteger();

            final AtomicInteger state = new AtomicInteger(STATE_IDLE);

            final AtomicBoolean done = new AtomicBoolean();

            /// The finish of this source was issued at most once, by whichever of the stop
            /// and the pull-settlement path got there first.
            final AtomicBoolean finishIssued = new AtomicBoolean();

            SourcePump(int index, boolean main, Streamer<?> streamer, DisposableStreamerCancellation cancellation) {
                this.index = index;
                this.main = main;
                this.streamer = streamer;
                this.cancellation = cancellation;
            }
        }
    }

    // --------------------------------------------------------------------------------------
    // typed combiner adapters for the fixed arity overloads
    // --------------------------------------------------------------------------------------

    /// Adapts a two-input combiner (main item, other item) to the Object-array combiner of the
    /// common implementation.
    public static <T, U, R> Function<Object[], R> combiner2(BiFunction<? super T, ? super U, ? extends R> combiner) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = combiner.apply((T) a[0], (U) a[1]);
            return result;
        };
    }

    /// Adapts a three-input combiner (main item, two other items) to the Object-array combiner of
    /// the common implementation.
    public static <T, T1, T2, R> Function<Object[], R> combiner3(Function3<? super T, ? super T1, ? super T2, ? extends R> combiner) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = combiner.apply((T) a[0], (T1) a[1], (T2) a[2]);
            return result;
        };
    }

    /// Adapts a four-input combiner (main item, three other items) to the Object-array combiner
    /// of the common implementation.
    public static <T, T1, T2, T3, R> Function<Object[], R> combiner4(Function4<? super T, ? super T1, ? super T2, ? super T3, ? extends R> combiner) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = combiner.apply((T) a[0], (T1) a[1], (T2) a[2], (T3) a[3]);
            return result;
        };
    }

    /// Adapts a five-input combiner (main item, four other items) to the Object-array combiner
    /// of the common implementation.
    public static <T, T1, T2, T3, T4, R> Function<Object[], R> combiner5(
            Function5<? super T, ? super T1, ? super T2, ? super T3, ? super T4, ? extends R> combiner) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = combiner.apply((T) a[0], (T1) a[1], (T2) a[2], (T3) a[3], (T4) a[4]);
            return result;
        };
    }
}
