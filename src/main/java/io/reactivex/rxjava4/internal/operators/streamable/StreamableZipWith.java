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
 * Zips the items of the given {@code Streamable} sequences together: the {@code n}-th result
 * item is produced by applying the {@code zipper} to the array of the {@code n}-th item of
 * each sequence, and the shortest sequence determines the length of the result sequence.
 * <p>
 * This is the pull-model counterpart of {@code FlowableZip}: every source is pumped eagerly
 * and stages up to the configured {@code bufferSize} items in a per-source buffer, and each
 * downstream pull assembles one row by taking the next item of every source. If a source
 * completed and its buffer ran empty, the sequence terminates, discarding the still staged
 * items of the other sources. The {@link StandardBufferedConfig#errorMode() errorMode}
 * governs error handling: {@code IMMEDIATE} terminates at the failure, {@code END} and
 * {@code BOUNDARY} keep zipping the items staged by the failing source and relay the error
 * when the sequence would otherwise complete.
 * @param <R> the result value type
 * @param sources the sources to zip row by row
 * @param zipper the function combining one item of each source into a result item
 * @param config the configuration record for this operator
 */
public record StreamableZipWith<R>(
        Iterable<? extends Streamable<?>> sources,
        Function<? super Object[], ? extends R> zipper,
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
        var streamer = new ZipWithStreamer<R>(sourcesList, zipper, config.bufferSize(), config.delayErrors(), cancellation);
        cancellation.add(streamer);
        for (var pump : streamer.pumps) {
            pullPump(streamer, pump);
        }
        return streamer;
    }

    static void pullPump(ZipWithStreamer<?> parent, ZipWithStreamer.SourcePump pump) {
        for (;;) {
            if (!pump.state.compareAndSet(ZipWithStreamer.STATE_IDLE, ZipWithStreamer.STATE_PULLING)) {
                return;
            }
            if (pump.done.get() || parent.done || parent.cancelled.get() || pump.buffered.get() >= parent.bufferSize) {
                if (!pump.state.compareAndSet(ZipWithStreamer.STATE_PULLING, ZipWithStreamer.STATE_IDLE)) {
                    parent.runPumpFinish(pump);
                }
                return;
            }

            var stage = pump.streamer.next();
            if (stage instanceof CompletableFuture<Boolean> cf) {
                var state = cf.state();
                if (state == State.SUCCESS) {
                    parent.handlePumpResult(pump, cf.getNow(false), null);
                    if (!pump.state.compareAndSet(ZipWithStreamer.STATE_PULLING, ZipWithStreamer.STATE_IDLE)) {
                        parent.runPumpFinish(pump);
                    }
                    return;
                } else
                if (state == State.FAILED) {
                    parent.handlePumpResult(pump, null, cf.exceptionNow());
                    if (!pump.state.compareAndSet(ZipWithStreamer.STATE_PULLING, ZipWithStreamer.STATE_IDLE)) {
                        parent.runPumpFinish(pump);
                    }
                    return;
                } else
                if (state == State.CANCELLED) {
                    parent.handlePumpResult(pump, null, new CancellationException());
                    if (!pump.state.compareAndSet(ZipWithStreamer.STATE_PULLING, ZipWithStreamer.STATE_IDLE)) {
                        parent.runPumpFinish(pump);
                    }
                    return;
                }
            }

            stage.whenComplete((hasNext, ex) -> {
                parent.handlePumpResult(pump, hasNext, ex);
                if (pump.state.compareAndSet(ZipWithStreamer.STATE_PULLING, ZipWithStreamer.STATE_IDLE)) {
                    if (!pump.done.get() && !parent.done && !parent.cancelled.get()
                            && pump.buffered.get() < parent.bufferSize) {
                        pullPump(parent, pump);
                    }
                } else {
                    parent.runPumpFinish(pump);
                }
            });
            return;
        }
    }

    static final class ZipWithStreamer<R>
    implements Streamer<R>, Disposable {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        final List<SourcePump> pumps;

        final Function<? super Object[], ? extends R> zipper;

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

        volatile boolean done;

        volatile R current;

        ZipWithStreamer(
                List<Streamable<?>> sources,
                Function<? super Object[], ? extends R> zipper,
                int bufferSize,
                boolean delayErrors,
                StreamerCancellation cancellation
        ) {
            this.zipper = zipper;
            this.bufferSize = bufferSize;
            this.delayErrors = delayErrors;
            this.cancellation = cancellation;

            var pumps = new ArrayList<SourcePump>(sources.size());
            for (var source : sources) {
                var pumpCancellation = cancellation.derive();
                pumps.add(new SourcePump(source.stream(pumpCancellation), pumpCancellation));
            }
            this.pumps = pumps;
            this.pumpFinishRemaining.set(pumps.size());
        }

        void handlePumpResult(SourcePump pump, Boolean hasNext, Throwable ex) {
            if (ex != null) {
                pump.done.set(true);
                if (cancelled.get() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                var unwrapped = ExceptionHelper.unwrap(ex);
                if (delayErrors) {
                    synchronized (gate) {
                        if (!done) {
                            errors.tryAddThrowableOrReport(unwrapped);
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
                    pump.buffer.offer(pump.streamer.current());
                    pump.buffered.incrementAndGet();
                }
                drainDownstream();
                return;
            }

            pump.done.set(true);
            drainDownstream();
        }

        // ----------------------------------------------------------------------------------
        // termination

        void tryTerminate() {
            boolean terminate = false;
            synchronized (gate) {
                if (!done && !cancelled.get()) {
                    for (var pump : pumps) {
                        if (pump.done.get() && pump.buffered.get() == 0) {
                            done = true;
                            terminate = true;
                            break;
                        }
                    }
                    if (terminate) {
                        for (var pump : pumps) {
                            pump.buffer.clear();
                            pump.buffered.set(0);
                        }
                    }
                }
            }
            if (terminate) {
                stopAllPumps();
            }
        }

        void fail(Throwable ex) {
            synchronized (gate) {
                if (!done) {
                    errors.tryAddThrowableOrReport(ex);
                    done = true;
                    for (var pump : pumps) {
                        pump.buffer.clear();
                        pump.buffered.set(0);
                    }
                }
            }
            stopAllPumps();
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

        void runPumpFinish(SourcePump pump) {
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
                    } else {
                        var row = formRow();
                        if (row != null) {
                            for (var pump : pumps) {
                                pullPump(this, pump);
                            }
                            R v;
                            try {
                                v = Objects.requireNonNull(zipper.apply(row),
                                        "The zipper returned a null value");
                            } catch (Throwable exc) {
                                Exceptions.throwIfFatal(exc);
                                fail(exc);
                                continue;
                            }

                            waiter.lazySet(null);
                            current = v;
                            cf.complete(true);
                        }
                    }
                }
            } while (downstreamWip.decrementAndGet() != 0);
        }

        Object[] formRow() {
            int n = pumps.size();
            var row = new Object[n];
            synchronized (gate) {
                if (done || cancelled.get()) {
                    return null;
                }
                for (int i = 0; i < n; i++) {
                    var pump = pumps.get(i);
                    var v = pump.buffer.peek();
                    if (v == null) {
                        return null;
                    }
                }
                for (int i = 0; i < n; i++) {
                    var pump = pumps.get(i);
                    row[i] = pump.buffer.poll();
                    pump.buffered.decrementAndGet();
                }
            }
            return row;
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
                for (var pump : pumps) {
                    pump.buffer.clear();
                    pump.buffered.set(0);
                }
            }
            for (var pump : pumps) {
                pump.cancellation.dispose();
            }
            stopAllPumps();
            drainDownstream();
            return onFinish;
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
                synchronized (gate) {
                    done = true;
                    for (var pump : pumps) {
                        pump.buffer.clear();
                        pump.buffered.set(0);
                    }
                }
                for (var pump : pumps) {
                    pump.cancellation.dispose();
                }
                stopAllPumps();
                drainDownstream();
            }
        }

        @Override
        public boolean isDisposed() {
            return cancelled.get();
        }

        static final class SourcePump {

            final Streamer<?> streamer;

            final DisposableStreamerCancellation cancellation;

            final ArrayDeque<Object> buffer = new ArrayDeque<>();

            final AtomicInteger buffered = new AtomicInteger();

            final AtomicInteger state = new AtomicInteger(STATE_IDLE);

            final AtomicBoolean done = new AtomicBoolean();

            SourcePump(Streamer<?> streamer, DisposableStreamerCancellation cancellation) {
                this.streamer = streamer;
                this.cancellation = cancellation;
            }
        }
    }

    // --------------------------------------------------------------------------------------
    // typed zipper adapters for the fixed arity overloads

    /// Adapts a two-input zipper to the Object-array zipper of the common implementation.
    public static <T1, T2, R> Function<Object[], R> zipper2(BiFunction<? super T1, ? super T2, ? extends R> zipper) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = zipper.apply((T1) a[0], (T2) a[1]);
            return result;
        };
    }

    /// Adapts a three-input zipper to the Object-array zipper of the common implementation.
    public static <T1, T2, T3, R> Function<Object[], R> zipper3(Function3<? super T1, ? super T2, ? super T3, ? extends R> zipper) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = zipper.apply((T1) a[0], (T2) a[1], (T3) a[2]);
            return result;
        };
    }

    /// Adapts a four-input zipper to the Object-array zipper of the common implementation.
    public static <T1, T2, T3, T4, R> Function<Object[], R> zipper4(Function4<? super T1, ? super T2, ? super T3, ? super T4, ? extends R> zipper) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = zipper.apply((T1) a[0], (T2) a[1], (T3) a[2], (T4) a[3]);
            return result;
        };
    }

    /// Adapts a five-input zipper to the Object-array zipper of the common implementation.
    public static <T1, T2, T3, T4, T5, R> Function<Object[], R> zipper5(Function5<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? extends R> zipper) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = zipper.apply((T1) a[0], (T2) a[1], (T3) a[2], (T4) a[3], (T5) a[4]);
            return result;
        };
    }

    /// Adapts a six-input zipper to the Object-array zipper of the common implementation.
    public static <T1, T2, T3, T4, T5, T6, R> Function<Object[], R> zipper6(
            Function6<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? extends R> zipper) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = zipper.apply((T1) a[0], (T2) a[1], (T3) a[2], (T4) a[3], (T5) a[4], (T6) a[5]);
            return result;
        };
    }

    /// Adapts a seven-input zipper to the Object-array zipper of the common implementation.
    public static <T1, T2, T3, T4, T5, T6, T7, R> Function<Object[], R> zipper7(
            Function7<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? super T7, ? extends R> zipper) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = zipper.apply((T1) a[0], (T2) a[1], (T3) a[2], (T4) a[3], (T5) a[4], (T6) a[5], (T7) a[6]);
            return result;
        };
    }

    /// Adapts an eight-input zipper to the Object-array zipper of the common implementation.
    public static <T1, T2, T3, T4, T5, T6, T7, T8, R> Function<Object[], R> zipper8(
            Function8<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? super T7, ? super T8, ? extends R> zipper) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = zipper.apply((T1) a[0], (T2) a[1], (T3) a[2], (T4) a[3], (T5) a[4], (T6) a[5], (T7) a[6], (T8) a[7]);
            return result;
        };
    }

    /// Adapts a nine-input zipper to the Object-array zipper of the common implementation.
    public static <T1, T2, T3, T4, T5, T6, T7, T8, T9, R> Function<Object[], R> zipper9(
            Function9<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? super T7, ? super T8, ? super T9, ? extends R> zipper) {
        return a -> {
            @SuppressWarnings("unchecked")
            R result = zipper.apply((T1) a[0], (T2) a[1], (T3) a[2], (T4) a[3], (T5) a[4], (T6) a[5], (T7) a[6], (T8) a[7], (T9) a[8]);
            return result;
        };
    }
}
