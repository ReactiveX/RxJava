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
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.queue.MpscLinkedQueue;
import io.reactivex.rxjava4.internal.util.AtomicThrowable;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Joins the items of the upstream (left) with the items of the {@code other} (right) sequence
 * whenever their windows overlap: a left item is matchable until its {@code leftEnd} indicator
 * emits or completes, a right item is matchable until its {@code rightEnd} indicator emits or
 * completes, and each (left, right) pair whose items were matchable at the same time is turned
 * into one result item via the {@code resultSelector} exactly once, at the arrival of the later
 * of the two items.
 * <p>
 * This is the pull-model counterpart of {@code FlowableJoin}: both sequences are pumped
 * eagerly (as with the windowing operators), the result items are decoupled from the outer
 * pulls through a queue, and no window sequence is handed out to the consumer, unlike
 * {@code groupJoin}.
 * @param <T> the left (upstream) value type
 * @param <TRight> the right value type
 * @param <TLeftEnd> the left duration indicator value type
 * @param <TRightEnd> the right item duration indicator value type
 * @param <R> the result value type
 * @param source the left sequence
 * @param other the right sequence
 * @param leftEnd the function mapping a left item to the indicator ending its matchability
 * @param rightEnd the function mapping a right item to the indicator ending its matchability
 * @param resultSelector the function combining a matched left and right item
 */
public record StreamableJoin<T, TRight, TLeftEnd, TRightEnd, R>(
        Streamable<T> source,
        Streamable<? extends TRight> other,
        Function<? super T, ? extends Streamable<TLeftEnd>> leftEnd,
        Function<? super TRight, ? extends Streamable<TRightEnd>> rightEnd,
        BiFunction<? super T, ? super TRight, ? extends R> resultSelector
) implements Streamable<R>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull R> stream(@NonNull StreamerCancellation cancellation) {
        var leftCancellation = cancellation.derive();
        var rightCancellation = cancellation.derive();

        var leftStreamer = source.stream(leftCancellation);
        var rightStreamer = other.stream(rightCancellation);
        var streamer = new JoinStreamer<T, TRight, TLeftEnd, TRightEnd, R>(
                leftStreamer, rightStreamer, leftEnd, rightEnd, resultSelector,
                leftCancellation, rightCancellation, cancellation);
        cancellation.add(streamer);
        streamer.pullLeft();
        streamer.pullRight();
        return streamer;
    }

    static final class JoinStreamer<T, TRight, TLeftEnd, TRightEnd, R>
    implements Streamer<R>, Disposable {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        final Streamer<T> leftStreamer;

        final Streamer<? extends TRight> rightStreamer;

        final Function<? super T, ? extends Streamable<TLeftEnd>> leftEnd;

        final Function<? super TRight, ? extends Streamable<TRightEnd>> rightEnd;

        final BiFunction<? super T, ? super TRight, ? extends R> resultSelector;

        final DisposableStreamerCancellation leftCancellation;

        final DisposableStreamerCancellation rightCancellation;

        final StreamerCancellation cancellation;

        final MpscLinkedQueue<R> queue = new MpscLinkedQueue<>();

        final AtomicInteger downstreamWip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

        final AtomicThrowable errors = new AtomicThrowable();

        final AtomicBoolean cancelled = new AtomicBoolean();

        final AtomicInteger leftState = new AtomicInteger(STATE_IDLE);

        final AtomicInteger rightState = new AtomicInteger(STATE_IDLE);

        final LinkedHashSet<CloserPump> pumps = new LinkedHashSet<>();

        final CompletableFuture<Void> onFinish = new CompletableFuture<>();

        final Object gate = new Object();

        final LinkedHashMap<Integer, T> lefts = new LinkedHashMap<>();

        final LinkedHashMap<Integer, TRight> rights = new LinkedHashMap<>();

        volatile boolean leftStopped;

        volatile boolean rightStopped;

        volatile boolean done;

        volatile R current;

        int leftIndex;

        int rightIndex;

        JoinStreamer(
                Streamer<T> leftStreamer,
                Streamer<? extends TRight> rightStreamer,
                Function<? super T, ? extends Streamable<TLeftEnd>> leftEnd,
                Function<? super TRight, ? extends Streamable<TRightEnd>> rightEnd,
                BiFunction<? super T, ? super TRight, ? extends R> resultSelector,
                DisposableStreamerCancellation leftCancellation,
                DisposableStreamerCancellation rightCancellation,
                StreamerCancellation cancellation
        ) {
            this.leftStreamer = leftStreamer;
            this.rightStreamer = rightStreamer;
            this.leftEnd = leftEnd;
            this.rightEnd = rightEnd;
            this.resultSelector = resultSelector;
            this.leftCancellation = leftCancellation;
            this.rightCancellation = rightCancellation;
            this.cancellation = cancellation;
        }

        // ----------------------------------------------------------------------------------
        // left side

        void pullLeft() {
            for (;;) {
                if (!leftState.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                    return;
                }
                if (leftStopped || cancelled.get()) {
                    if (!leftState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runLeftFinish();
                    }
                    return;
                }

                var stage = leftStreamer.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == State.SUCCESS) {
                        handleLeftResult(cf.getNow(false), null);
                        if (!leftState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runLeftFinish();
                            return;
                        }
                        if (leftStopped || cancelled.get()) {
                            return;
                        }
                        continue;
                    } else
                    if (state == State.FAILED) {
                        handleLeftResult(null, cf.exceptionNow());
                        if (!leftState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runLeftFinish();
                        }
                        return;
                    } else
                    if (state == State.CANCELLED) {
                        handleLeftResult(null, new CancellationException());
                        if (!leftState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runLeftFinish();
                        }
                        return;
                    }
                }

                stage.whenComplete((hasNext, ex) -> {
                    handleLeftResult(hasNext, ex);
                    if (leftState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        if (!leftStopped && !cancelled.get()) {
                            pullLeft();
                        }
                    } else {
                        runLeftFinish();
                    }
                });
                return;
            }
        }

        void handleLeftResult(Boolean hasNext, Throwable ex) {
            if (ex != null) {
                leftStopped = true;
                if (cancelled.get() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                fail(ExceptionHelper.unwrap(ex));
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                handleLeftValue(leftStreamer.current());
                return;
            }

            leftStopped = true;
            tryFinish();
        }

        void handleLeftValue(T left) {
            int index;
            List<TRight> matchedRights;

            synchronized (gate) {
                if (done || cancelled.get()) {
                    return;
                }
                index = leftIndex++;
                lefts.put(index, left);
                matchedRights = new ArrayList<>(rights.values());
            }

            Streamable<TLeftEnd> closer;
            try {
                closer = Objects.requireNonNull(leftEnd.apply(left), "The leftEnd returned a null Streamable");
            } catch (Throwable exc) {
                Exceptions.throwIfFatal(exc);
                fail(exc);
                return;
            }

            startCloser(true, index, closer);

            if (done || cancelled.get()) {
                return;
            }

            for (var right : matchedRights) {
                R w;
                try {
                    w = Objects.requireNonNull(resultSelector.apply(left, right),
                            "The resultSelector returned a null value");
                } catch (Throwable exc) {
                    Exceptions.throwIfFatal(exc);
                    fail(exc);
                    return;
                }

                synchronized (gate) {
                    if (done || cancelled.get()) {
                        return;
                    }
                    queue.offer(w);
                }
                drainDownstream();
            }
        }

        void handleLeftClose(int index) {
            synchronized (gate) {
                lefts.remove(index);
            }
            tryFinish();
        }

        // ----------------------------------------------------------------------------------
        // right side

        void pullRight() {
            for (;;) {
                if (!rightState.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                    return;
                }
                if (rightStopped || cancelled.get()) {
                    if (!rightState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runRightFinish();
                    }
                    return;
                }

                var stage = rightStreamer.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == State.SUCCESS) {
                        handleRightResult(cf.getNow(false), null);
                        if (!rightState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runRightFinish();
                            return;
                        }
                        if (rightStopped || cancelled.get()) {
                            return;
                        }
                        continue;
                    } else
                    if (state == State.FAILED) {
                        handleRightResult(null, cf.exceptionNow());
                        if (!rightState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runRightFinish();
                        }
                        return;
                    } else
                    if (state == State.CANCELLED) {
                        handleRightResult(null, new CancellationException());
                        if (!rightState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runRightFinish();
                        }
                        return;
                    }
                }

                stage.whenComplete((hasNext, ex) -> {
                    handleRightResult(hasNext, ex);
                    if (rightState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        if (!rightStopped && !cancelled.get()) {
                            pullRight();
                        }
                    } else {
                        runRightFinish();
                    }
                });
                return;
            }
        }

        void handleRightResult(Boolean hasNext, Throwable ex) {
            if (ex != null) {
                rightStopped = true;
                if (cancelled.get() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                fail(ExceptionHelper.unwrap(ex));
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                handleRightValue(rightStreamer.current());
                return;
            }

            rightStopped = true;
            tryFinish();
        }

        void handleRightValue(TRight right) {
            int index;
            List<T> matchedLefts;
            synchronized (gate) {
                if (done || cancelled.get()) {
                    return;
                }
                index = rightIndex++;
                rights.put(index, right);
                matchedLefts = new ArrayList<>(lefts.values());
            }

            Streamable<TRightEnd> closer;
            try {
                closer = Objects.requireNonNull(rightEnd.apply(right),
                        "The rightEnd returned a null Streamable");
            } catch (Throwable exc) {
                Exceptions.throwIfFatal(exc);
                fail(exc);
                return;
            }

            startCloser(false, index, closer);

            if (done || cancelled.get()) {
                return;
            }

            for (var left : matchedLefts) {
                R w;
                try {
                    w = Objects.requireNonNull(resultSelector.apply(left, right),
                            "The resultSelector returned a null value");
                } catch (Throwable exc) {
                    Exceptions.throwIfFatal(exc);
                    fail(exc);
                    return;
                }

                synchronized (gate) {
                    if (done || cancelled.get()) {
                        return;
                    }
                    queue.offer(w);
                }
                drainDownstream();
            }
        }

        void handleRightClose(int index) {
            synchronized (gate) {
                rights.remove(index);
            }
            tryFinish();
        }

        // ----------------------------------------------------------------------------------
        // closer (duration indicator) side

        void startCloser(boolean isLeft, int index, Streamable<?> closer) {
            var closerCancellation = cancellation.derive();
            var pump = new CloserPump(isLeft, index, closer.stream(closerCancellation), closerCancellation);
            boolean stopped;
            synchronized (gate) {
                stopped = done || cancelled.get();
                if (!stopped) {
                    pumps.add(pump);
                }
            }
            if (stopped) {
                closerCancellation.dispose();
                return;
            }
            pullCloser(pump);
        }

        void pullCloser(CloserPump pump) {
            for (;;) {
                if (!pump.state.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                    return;
                }
                if (pump.ended.get() || cancelled.get()) {
                    if (!pump.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runCloserFinish(pump);
                    }
                    return;
                }

                var stage = pump.closerStream.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == State.SUCCESS) {
                        handleCloserResult(pump, cf.getNow(false), null);
                        if (!pump.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runCloserFinish(pump);
                        }
                        return;
                    } else
                    if (state == State.FAILED) {
                        handleCloserResult(pump, null, cf.exceptionNow());
                        if (!pump.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runCloserFinish(pump);
                        }
                        return;
                    } else
                    if (state == State.CANCELLED) {
                        handleCloserResult(pump, null, new CancellationException());
                        if (!pump.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runCloserFinish(pump);
                        }
                        return;
                    }
                }

                stage.whenComplete((hasNext, ex) -> {
                    handleCloserResult(pump, hasNext, ex);
                    if (!pump.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runCloserFinish(pump);
                    }
                });
                return;
            }
        }

        void handleCloserResult(CloserPump pump, Boolean hasNext, Throwable ex) {
            pump.ended.set(true);
            if (ex != null) {
                if (cancelled.get() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                fail(ExceptionHelper.unwrap(ex));
                return;
            }
            // the first emission or the completion of a duration indicator ends it, like the
            // cancelled subscription of the flowable counterpart
            synchronized (gate) {
                pumps.remove(pump);
            }
            runCloserFinish(pump);
            if (pump.isLeft) {
                handleLeftClose(pump.index);
            } else {
                handleRightClose(pump.index);
            }
        }

        void runCloserFinish(CloserPump pump) {
            // the normal-close, the pull-retire and the operator-finish paths converge here
            // so the source is finished at most once even if its pending pull never settles
            if (!pump.finishInitiated.compareAndSet(false, true)) {
                return;
            }
            pump.closerCancellation.dispose();
            StreamableHelper.whenComplete(pump.closerStream.finish(), (_, _) -> {
                // resource cleanup failures on a finished closer are not stream relevant
            });
        }

        // ----------------------------------------------------------------------------------
        // termination

        void disposeClosers() {
            List<CloserPump> snapshot;
            synchronized (gate) {
                snapshot = new ArrayList<>(pumps);
                pumps.clear();
            }
            for (var pump : snapshot) {
                pump.closerCancellation.dispose();
            }
        }

        void tryFinish() {
            boolean finish = false;
            synchronized (gate) {
                if (!done && leftStopped && rightStopped && queue.isEmpty() && !cancelled.get()) {
                    done = true;
                    lefts.clear();
                    rights.clear();
                    finish = true;
                }
            }
            if (finish) {
                disposeClosers();
                drainDownstream();
            }
        }

        void fail(Throwable ex) {
            synchronized (gate) {
                if (!done) {
                    errors.tryAddThrowableOrReport(ex);
                    done = true;
                    lefts.clear();
                    rights.clear();
                }
            }
            disposeClosers();
            stopLeft();
            stopRight();
            drainDownstream();
        }

        void stopLeft() {
            for (;;) {
                int s = leftState.get();
                if (s == STATE_IDLE) {
                    if (leftState.compareAndSet(STATE_IDLE, STATE_FINISHING)) {
                        runLeftFinish();
                        break;
                    }
                } else
                if (s == STATE_PULLING) {
                    if (leftState.compareAndSet(STATE_PULLING, STATE_CANCELLED_WHILE_PULLING)) {
                        break;
                    }
                } else {
                    break;
                }
            }
        }

        void stopRight() {
            for (;;) {
                int s = rightState.get();
                if (s == STATE_IDLE) {
                    if (rightState.compareAndSet(STATE_IDLE, STATE_FINISHING)) {
                        runRightFinish();
                        break;
                    }
                } else
                if (s == STATE_PULLING) {
                    if (rightState.compareAndSet(STATE_PULLING, STATE_CANCELLED_WHILE_PULLING)) {
                        break;
                    }
                } else {
                    break;
                }
            }
        }

        void runLeftFinish() {
            StreamableHelper.whenComplete(leftStreamer.finish(), (v, e) -> {
                if (e != null) {
                    onFinish.completeExceptionally(e);
                } else {
                    onFinish.complete(v);
                }
            });
        }

        void runRightFinish() {
            StreamableHelper.whenComplete(rightStreamer.finish(), (v, e) -> {
                if (e != null) {
                    onFinish.completeExceptionally(e);
                } else {
                    onFinish.complete(v);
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
                                tryFinish();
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
            List<CloserPump> snapshot;
            synchronized (gate) {
                snapshot = new ArrayList<>(pumps);
                pumps.clear();
                lefts.clear();
                rights.clear();
                queue.clear();
                done = true;
            }
            leftCancellation.dispose();
            rightCancellation.dispose();
            // The in-flight closers must still be finished on cancellation: their pending
            // pulls may never settle, and without this the closer sources are disposed
            // but never finished.
            for (var pump : snapshot) {
                runCloserFinish(pump);
            }
            stopLeft();
            stopRight();
            drainDownstream();
            return onFinish;
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
                synchronized (gate) {
                    lefts.clear();
                    rights.clear();
                    queue.clear();
                    done = true;
                }
                leftCancellation.dispose();
                rightCancellation.dispose();
                disposeClosers();
                stopLeft();
                stopRight();
                drainDownstream();
            }
        }

        @Override
        public boolean isDisposed() {
            return cancelled.get();
        }

        static final class CloserPump {

            final boolean isLeft;

            final int index;

            final Streamer<?> closerStream;

            final DisposableStreamerCancellation closerCancellation;

            final AtomicInteger state = new AtomicInteger(STATE_IDLE);

            final AtomicBoolean ended = new AtomicBoolean();

            /// Guards [runCloserFinish()] so the finish is initiated exactly once.
            final AtomicBoolean finishInitiated = new AtomicBoolean();

            CloserPump(boolean isLeft, int index, Streamer<?> closerStream,
                    DisposableStreamerCancellation closerCancellation) {
                this.isLeft = isLeft;
                this.index = index;
                this.closerStream = closerStream;
                this.closerCancellation = closerCancellation;
            }
        }
    }
}
