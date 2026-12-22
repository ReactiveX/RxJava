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
 * whenever a right item arrives while the left item's window is open; each left item is paired
 * via the {@code resultSelector} with an inner unicast {@code Streamable} that relays every right
 * item matched to it in arrival order, the window closes when its {@code leftEnd} indicator emits
 * or completes, all still-open windows close when both sequences complete, and any failure is
 * propagated to the outer sequence and all open windows immediately.
 * <p>
 * This is the pull-model counterpart of {@code FlowableGroupJoin}: both sequences are pumped
 * eagerly (as with the windowing operators), the result items are decoupled from the outer pulls
 * through a queue, and each window is a single-consumer buffered {@code Streamable} the consumer
 * may pull independently of the outer sequence.
 * @param <T> the left (upstream) value type
 * @param <TRight> the right value type
 * @param <TLeftEnd> the left window duration indicator value type
 * @param <TRightEnd> the right item duration indicator value type
 * @param <R> the result value type
 * @param source the left sequence
 * @param other the right sequence
 * @param leftEnd the function mapping a left item to the indicator closing that item's window
 * @param rightEnd the function mapping a right item to the indicator removing it from the matchable set
 * @param resultSelector the function combining a left item and its window of matched right items
 */
public record StreamableGroupJoin<T, TRight, TLeftEnd, TRightEnd, R>(
        Streamable<T> source,
        Streamable<? extends TRight> other,
        Function<? super T, ? extends Streamable<TLeftEnd>> leftEnd,
        Function<? super TRight, ? extends Streamable<TRightEnd>> rightEnd,
        BiFunction<? super T, ? super Streamable<TRight>, ? extends R> resultSelector
) implements Streamable<R>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull R> stream(@NonNull StreamerCancellation cancellation) {
        var leftCancellation = cancellation.derive();
        var rightCancellation = cancellation.derive();

        var leftStreamer = source.stream(leftCancellation);
        var rightStreamer = other.stream(rightCancellation);
        var streamer = new GroupJoinStreamer<T, TRight, TLeftEnd, TRightEnd, R>(
                leftStreamer, rightStreamer, leftEnd, rightEnd, resultSelector,
                leftCancellation, rightCancellation, cancellation);
        cancellation.add(streamer);
        streamer.pullLeft();
        streamer.pullRight();
        return streamer;
    }

    static final class GroupJoinStreamer<T, TRight, TLeftEnd, TRightEnd, R>
    implements Streamer<R>, Disposable {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        final Streamer<T> leftStreamer;

        final Streamer<? extends TRight> rightStreamer;

        final Function<? super T, ? extends Streamable<TLeftEnd>> leftEnd;

        final Function<? super TRight, ? extends Streamable<TRightEnd>> rightEnd;

        final BiFunction<? super T, ? super Streamable<TRight>, ? extends R> resultSelector;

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

        final LinkedHashMap<Integer, LeftWindow<TRight>> windows = new LinkedHashMap<>();

        final LinkedHashMap<Integer, TRight> rights = new LinkedHashMap<>();

        volatile boolean leftStopped;

        volatile boolean rightStopped;

        volatile boolean done;

        volatile R current;

        int leftIndex;

        int rightIndex;

        GroupJoinStreamer(
                Streamer<T> leftStreamer,
                Streamer<? extends TRight> rightStreamer,
                Function<? super T, ? extends Streamable<TLeftEnd>> leftEnd,
                Function<? super TRight, ? extends Streamable<TRightEnd>> rightEnd,
                BiFunction<? super T, ? super Streamable<TRight>, ? extends R> resultSelector,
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
            LeftWindow<TRight> window;

            synchronized (gate) {
                if (done || cancelled.get()) {
                    return;
                }
                int idx = leftIndex++;
                window = new LeftWindow<>(this, idx);
                windows.put(idx, window);
                for (var right : rights.values()) {
                    window.offer(right);
                }
            }

            Streamable<TLeftEnd> closer;
            try {
                closer = Objects.requireNonNull(leftEnd.apply(left), "The leftEnd returned a null Streamable");
            } catch (Throwable exc) {
                Exceptions.throwIfFatal(exc);
                fail(exc);
                return;
            }

            startCloser(true, window.index, closer);

            if (done || cancelled.get()) {
                return;
            }

            R w;
            try {
                w = Objects.requireNonNull(resultSelector.apply(left, window),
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

        void handleLeftClose(int index) {
            LeftWindow<?> window;
            synchronized (gate) {
                window = windows.remove(index);
            }
            if (window != null) {
                window.complete();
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
            synchronized (gate) {
                if (done || cancelled.get()) {
                    return;
                }
                index = rightIndex++;
                rights.put(index, right);
                for (var window : windows.values()) {
                    window.offer(right);
                }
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
        }

        void handleRightClose(int index) {
            synchronized (gate) {
                rights.remove(index);
            }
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
            List<LeftWindow<TRight>> snapshot = null;
            synchronized (gate) {
                if (!done && leftStopped && rightStopped && queue.isEmpty() && !cancelled.get()) {
                    done = true;
                    snapshot = new ArrayList<>(windows.values());
                    windows.clear();
                    rights.clear();
                }
            }
            if (snapshot != null) {
                for (var window : snapshot) {
                    window.complete();
                }
                disposeClosers();
                drainDownstream();
            }
        }

        void fail(Throwable ex) {
            List<LeftWindow<TRight>> snapshot;
            synchronized (gate) {
                snapshot = new ArrayList<>(windows.values());
                windows.clear();
                rights.clear();
                if (!done) {
                    errors.tryAddThrowableOrReport(ex);
                    done = true;
                }
            }
            for (var window : snapshot) {
                window.error(errors.get());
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
            List<LeftWindow<TRight>> snapshot;
            List<CloserPump> pumpSnapshot;
            synchronized (gate) {
                snapshot = new ArrayList<>(windows.values());
                pumpSnapshot = new ArrayList<>(pumps);
                windows.clear();
                rights.clear();
                queue.clear();
                done = true;
            }
            leftCancellation.dispose();
            rightCancellation.dispose();
            for (var window : snapshot) {
                window.error(new CancellationException());
            }
            // The in-flight closers must still be finished on cancellation: their pending
            // pulls may never settle, and without this the closer sources are disposed
            // but never finished.
            for (var pump : pumpSnapshot) {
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
                List<LeftWindow<TRight>> snapshot;
                synchronized (gate) {
                    snapshot = new ArrayList<>(windows.values());
                    windows.clear();
                    rights.clear();
                    queue.clear();
                    done = true;
                }
                leftCancellation.dispose();
                rightCancellation.dispose();
                for (var window : snapshot) {
                    window.error(new CancellationException());
                }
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

        void removeWindow(int index) {
            synchronized (gate) {
                windows.remove(index);
            }
            tryFinish();
        }

        // ----------------------------------------------------------------------------------
        // per-left-item window

        static final class LeftWindow<TRight> implements Streamable<TRight>, Streamer<TRight>, Disposable {

            final GroupJoinStreamer<?, TRight, ?, ?, ?> parent;

            final Object gate = new Object();

            final ArrayDeque<TRight> buffer = new ArrayDeque<>();

            final AtomicBoolean once = new AtomicBoolean();

            final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

            final int index;

            volatile boolean done;

            volatile boolean disposed;

            Throwable error; // guarded by gate

            volatile TRight current;

            StreamerCancellation consumerCancellation;

            LeftWindow(GroupJoinStreamer<?, TRight, ?, ?, ?> parent, int index) {
                this.parent = parent;
                this.index = index;
            }

            @Override
            public @NonNull Streamer<@NonNull TRight> stream(@NonNull StreamerCancellation cancellation) {
                if (once.compareAndSet(false, true)) {
                    this.consumerCancellation = cancellation;
                    cancellation.add(this);
                    return this;
                }
                return StreamableError.createFailed(new IllegalStateException("Only one streamer is allowed!"));
            }

            void offer(TRight value) {
                synchronized (gate) {
                    if (done || disposed) {
                        return;
                    }
                    buffer.offer(value);
                    var cf = waiter.getAndSet(null);
                    if (cf != null) {
                        current = buffer.poll();
                        cf.complete(true);
                    }
                }
            }

            void complete() {
                synchronized (gate) {
                    if (done) {
                        return;
                    }
                    done = true;
                    var cf = waiter.getAndSet(null);
                    if (cf != null) {
                        cf.complete(false);
                    }
                }
            }

            void error(Throwable ex) {
                synchronized (gate) {
                    if (done) {
                        return;
                    }
                    done = true;
                    error = ex;
                    var cf = waiter.getAndSet(null);
                    if (cf != null) {
                        cf.completeExceptionally(ex);
                    }
                }
            }

            @Override
            public @NonNull CompletionStage<Boolean> next() {
                synchronized (gate) {
                    if (error != null) {
                        return CompletableFuture.failedFuture(error);
                    }
                    if (done) {
                        return NEXT_FALSE;
                    }
                    if (!buffer.isEmpty()) {
                        current = buffer.poll();
                        return NEXT_TRUE;
                    }
                    var cf = new CompletableFuture<Boolean>();
                    waiter.set(cf);
                    return cf;
                }
            }

            @Override
            public @NonNull TRight current() {
                return current;
            }

            @Override
            public @NonNull CompletionStage<Void> finish() {
                if (consumerCancellation != null) {
                    consumerCancellation.remove(this);
                }
                return FINISHED;
            }

            @Override
            public void dispose() {
                disposed = true;
                parent.removeWindow(index);
            }

            @Override
            public boolean isDisposed() {
                return disposed;
            }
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
