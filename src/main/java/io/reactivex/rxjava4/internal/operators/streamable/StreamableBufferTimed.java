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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.Future.State;
import java.util.concurrent.atomic.*;

import io.reactivex.rxjava4.annotations.*;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.Scheduler.Worker;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Supplier;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.queue.MpscLinkedQueue;
import io.reactivex.rxjava4.internal.util.*;

/**
 * Collects the upstream items into buffers provided by a {@link Supplier}, each emitted when the
 * {@code timespan} elapses on the specified {@link Scheduler}; the upstream completion flushes
 * the latest buffer before completing. If {@code timeskip} differs from {@code timespan}, a new
 * buffer is started every {@code timeskip}, overlapping buffers are supported, and each buffer is
 * emitted once it has been collecting for {@code timespan}.
 * @param <T> the upstream value type
 * @param <U> the buffer collection type
 * @param source the upstream sequence
 * @param timespan the period of time each collection collects upstream items before it is relayed
 * @param timeskip the interval at which a new collection is started
 * @param unit the unit of time that applies to the {@code timespan} and {@code timeskip} arguments
 * @param scheduler the {@code Scheduler} to use when starting and relaying the collections
 * @param bufferSupplier the callback providing an individual collection for each buffer
 * @param maxSize the maximum size of each collection before it is relayed and a new one is started
 * @param restartTimerOnMaxSize if {@code true}, the time window is restarted when the maximum size
 *                              of the current collection is reached
 */
public record StreamableBufferTimed<T, U extends Collection<? super T>>(
        Streamable<T> source,
        long timespan,
        long timeskip,
        TimeUnit unit,
        Scheduler scheduler,
        Supplier<U> bufferSupplier,
        int maxSize,
        boolean restartTimerOnMaxSize
) implements Streamable<U>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull U> stream(@NonNull StreamerCancellation cancellation) {
        U initial;
        try {
            initial = Objects.requireNonNull(bufferSupplier.get(), "The bufferSupplier returned a null buffer");
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            return new ErrorStreamer<>(ex);
        }

        var worker = scheduler.createWorker();
        cancellation.add(worker);
        var mainCancellation = cancellation.derive();
        var upstream = source.stream(mainCancellation);

        if (timeskip == timespan) {
            var streamer = new BufferTimedStreamer<>(
                    upstream, mainCancellation, worker, cancellation, timespan, unit, initial, bufferSupplier, maxSize, restartTimerOnMaxSize);
            cancellation.add(streamer);
            streamer.periodicTask = worker.schedulePeriodically(streamer, timespan, timespan, unit);
            streamer.pullUpstream();
            return streamer;
        }

        var streamer = new BufferSkipTimedStreamer<>(
                upstream, mainCancellation, worker, cancellation,
                timespan, timeskip, unit, initial, bufferSupplier);
        cancellation.add(streamer);
        worker.schedulePeriodically(streamer, timeskip, timeskip, unit);
        worker.schedule(streamer.new CloseBuffer(initial), timespan, unit);
        streamer.pullUpstream();
        return streamer;
    }

    static final class ErrorStreamer<U> implements Streamer<U> {

        final Throwable error;

        ErrorStreamer(Throwable error) {
            this.error = error;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            return CompletableFuture.failedFuture(error);
        }

        @Override
        public @NonNull U current() {
            throw new NoSuchElementException();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            return FINISHED;
        }
    }

    static final class BufferTimedStreamer<T, U extends Collection<? super T>> implements Streamer<U>, Runnable, Disposable {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        final Streamer<T> upstream;

        final DisposableStreamerCancellation mainCancellation;

        final Worker worker;

        final StreamerCancellation cancellation;

        final Supplier<? extends U> bufferSupplier;

        final long timespan;

        final TimeUnit unit;

        final int maxSize;

        final boolean restartTimerOnMaxSize;

        Disposable periodicTask;

        final MpscLinkedQueue<U> queue = new MpscLinkedQueue<>();

        final AtomicInteger downstreamWip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

        final AtomicThrowable errors = new AtomicThrowable();

        final AtomicBoolean cancelled = new AtomicBoolean();

        final AtomicInteger upstreamState = new AtomicInteger(STATE_IDLE);

        final CompletableFuture<Void> onFinish = new CompletableFuture<>();

        final Object bufferGate = new Object();

        volatile boolean upstreamStopped;

        volatile boolean done;

        volatile U current;

        U buffer;

        BufferTimedStreamer(
                Streamer<T> upstream,
                DisposableStreamerCancellation mainCancellation,
                Worker worker,
                StreamerCancellation cancellation,
                long timespan,
                TimeUnit unit,
                U initial,
                Supplier<? extends U> bufferSupplier,
                int maxSize,
                boolean restartTimerOnMaxSize
        ) {
            this.upstream = upstream;
            this.mainCancellation = mainCancellation;
            this.worker = worker;
            this.cancellation = cancellation;
            this.timespan = timespan;
            this.unit = unit;
            this.buffer = initial;
            this.bufferSupplier = bufferSupplier;
            this.maxSize = maxSize;
            this.restartTimerOnMaxSize = restartTimerOnMaxSize;
        }

        // ----------------------------------------------------------------------------------
        // timer side

        @Override
        public void run() {
            U next;
            try {
                next = Objects.requireNonNull(bufferSupplier.get(), "The bufferSupplier returned a null buffer");
            } catch (Throwable crash) {
                Exceptions.throwIfFatal(crash);
                timerFailed(crash);
                return;
            }

            U b;
            synchronized (bufferGate) {
                b = buffer;
                if (b == null) {
                    return;
                }
                buffer = next;
            }
            queue.offer(b);
            drainDownstream();
        }

        void timerFailed(Throwable crash) {
            upstreamStopped = true;
            disposeTimer();
            mainCancellation.dispose();
            synchronized (bufferGate) {
                if (!done) {
                    buffer = null;
                    errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(crash));
                    done = true;
                }
            }
            drainDownstream();
        }

        // ----------------------------------------------------------------------------------
        // upstream (main) side

        void pullUpstream() {
            for (;;) {
                if (!upstreamState.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                    return;
                }
                if (upstreamStopped || cancelled.get()) {
                    if (!upstreamState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runUpstreamFinish();
                    }
                    return;
                }

                var stage = upstream.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == State.SUCCESS) {
                        handleUpstreamResult(cf.getNow(false), null);
                        if (!upstreamState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runUpstreamFinish();
                            return;
                        }
                        if (upstreamStopped || cancelled.get()) {
                            return;
                        }
                        continue;
                    } else
                    if (state == State.FAILED) {
                        handleUpstreamResult(null, cf.exceptionNow());
                        if (!upstreamState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runUpstreamFinish();
                        }
                        return;
                    } else
                    if (state == State.CANCELLED) {
                        handleUpstreamResult(null, new CancellationException());
                        if (!upstreamState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runUpstreamFinish();
                        }
                        return;
                    }
                }

                stage.whenComplete((hasNext, ex) -> {
                    handleUpstreamResult(hasNext, ex);
                    if (upstreamState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        if (!upstreamStopped && !cancelled.get()) {
                            pullUpstream();
                        }
                    } else {
                        runUpstreamFinish();
                    }
                });
                return;
            }
        }

        void handleUpstreamResult(Boolean hasNext, Throwable ex) {
            if (ex != null) {
                upstreamStopped = true;
                disposeTimer();
                if (mainCancellation.isDisposed() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                var unwrapped = ExceptionHelper.unwrap(ex);
                synchronized (bufferGate) {
                    if (!done) {
                        buffer = null;
                        errors.tryAddThrowableOrReport(unwrapped);
                        done = true;
                    }
                }
                drainDownstream();
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                var item = upstream.current();
                U b;
                synchronized (bufferGate) {
                    if (buffer == null) {
                        return;
                    }
                    buffer.add(item);
                    if (buffer.size() < maxSize) {
                        return;
                    }
                    b = buffer;
                    buffer = null;
                }
                if (restartTimerOnMaxSize) {
                    var periodic = periodicTask;
                    if (periodic != null) {
                        periodic.dispose();
                    }
                }

                U next;
                try {
                    next = Objects.requireNonNull(bufferSupplier.get(), "The bufferSupplier returned a null buffer");
                } catch (Throwable crash) {
                    Exceptions.throwIfFatal(crash);
                    timerFailed(crash);
                    return;
                }

                synchronized (bufferGate) {
                    if (done) {
                        return;
                    }
                    buffer = next;
                }
                if (restartTimerOnMaxSize) {
                    periodicTask = worker.schedulePeriodically(this, timespan, timespan, unit);
                }
                queue.offer(b);
                drainDownstream();
                return;
            }

            upstreamStopped = true;
            disposeTimer();
            synchronized (bufferGate) {
                if (!done) {
                    var b = buffer;
                    if (b != null) {
                        buffer = null;
                        queue.offer(b);
                    }
                    done = true;
                }
            }
            drainDownstream();
        }

        void disposeTimer() {
            cancellation.delete(worker);
            worker.dispose();
        }

        // ----------------------------------------------------------------------------------
        // termination

        void runUpstreamFinish() {
            StreamableHelper.whenComplete(upstream.finish(), (v, e) -> {
                current = null;
                queue.clear();
                buffer = null;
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
        public @NonNull U current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            cancelled.set(true);
            cancellation.delete(this);
            disposeTimer();
            mainCancellation.dispose();
            for (;;) {
                int s = upstreamState.get();
                if (s == STATE_IDLE) {
                    if (upstreamState.compareAndSet(STATE_IDLE, STATE_FINISHING)) {
                        runUpstreamFinish();
                        break;
                    }
                } else
                if (s == STATE_PULLING) {
                    if (upstreamState.compareAndSet(STATE_PULLING, STATE_CANCELLED_WHILE_PULLING)) {
                        break;
                    }
                } else {
                    break;
                }
            }
            return onFinish;
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
                disposeTimer();
                mainCancellation.dispose();
                drainDownstream();
            }
        }

        @Override
        public boolean isDisposed() {
            return cancelled.get();
        }
    }

    static final class BufferSkipTimedStreamer<T, U extends Collection<? super T>> implements Streamer<U>, Runnable, Disposable {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        final Streamer<T> upstream;

        final DisposableStreamerCancellation mainCancellation;

        final Worker worker;

        final StreamerCancellation cancellation;

        final long timespan;

        final long timeskip;

        final TimeUnit unit;

        final Supplier<? extends U> bufferSupplier;

        final MpscLinkedQueue<U> queue = new MpscLinkedQueue<>();

        final AtomicInteger downstreamWip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

        final AtomicThrowable errors = new AtomicThrowable();

        final AtomicBoolean cancelled = new AtomicBoolean();

        final AtomicInteger upstreamState = new AtomicInteger(STATE_IDLE);

        final CompletableFuture<Void> onFinish = new CompletableFuture<>();

        final Object bufferGate = new Object();

        final List<U> buffers = new ArrayList<>();

        volatile boolean upstreamStopped;

        volatile boolean done;

        volatile U current;

        BufferSkipTimedStreamer(
                Streamer<T> upstream,
                DisposableStreamerCancellation mainCancellation,
                Worker worker,
                StreamerCancellation cancellation,
                long timespan,
                long timeskip,
                TimeUnit unit,
                U initial,
                Supplier<? extends U> bufferSupplier
        ) {
            this.upstream = upstream;
            this.mainCancellation = mainCancellation;
            this.worker = worker;
            this.cancellation = cancellation;
            this.timespan = timespan;
            this.timeskip = timeskip;
            this.unit = unit;
            this.bufferSupplier = bufferSupplier;
            buffers.add(initial);
        }

        // ----------------------------------------------------------------------------------
        // timer side

        @Override
        public void run() {
            if (cancelled.get() || done) {
                return;
            }

            U next;
            try {
                next = Objects.requireNonNull(bufferSupplier.get(), "The bufferSupplier returned a null buffer");
            } catch (Throwable crash) {
                Exceptions.throwIfFatal(crash);
                timerFailed(crash);
                return;
            }

            var close = new CloseBuffer(next);

            synchronized (bufferGate) {
                if (cancelled.get() || done) {
                    return;
                }
                buffers.add(next);
            }
            worker.schedule(close, timespan, unit);
        }

        final class CloseBuffer implements Runnable {

            final U buffer;

            CloseBuffer(U buffer) {
                this.buffer = buffer;
            }

            @Override
            public void run() {
                synchronized (bufferGate) {
                    if (done || !buffers.remove(buffer)) {
                        return;
                    }
                }
                queue.offer(buffer);
                drainDownstream();
            }
        }

        void timerFailed(Throwable crash) {
            upstreamStopped = true;
            disposeTimer();
            mainCancellation.dispose();
            synchronized (bufferGate) {
                if (!done) {
                    buffers.clear();
                    errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(crash));
                    done = true;
                }
            }
            drainDownstream();
        }

        // ----------------------------------------------------------------------------------
        // upstream (main) side

        void pullUpstream() {
            for (;;) {
                if (!upstreamState.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                    return;
                }
                if (upstreamStopped || cancelled.get()) {
                    if (!upstreamState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runUpstreamFinish();
                    }
                    return;
                }

                var stage = upstream.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == State.SUCCESS) {
                        handleUpstreamResult(cf.getNow(false), null);
                        if (!upstreamState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runUpstreamFinish();
                            return;
                        }
                        if (upstreamStopped || cancelled.get()) {
                            return;
                        }
                        continue;
                    } else
                    if (state == State.FAILED) {
                        handleUpstreamResult(null, cf.exceptionNow());
                        if (!upstreamState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runUpstreamFinish();
                        }
                        return;
                    } else
                    if (state == State.CANCELLED) {
                        handleUpstreamResult(null, new CancellationException());
                        if (!upstreamState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runUpstreamFinish();
                        }
                        return;
                    }
                }

                stage.whenComplete((hasNext, ex) -> {
                    handleUpstreamResult(hasNext, ex);
                    if (upstreamState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        if (!upstreamStopped && !cancelled.get()) {
                            pullUpstream();
                        }
                    } else {
                        runUpstreamFinish();
                    }
                });
                return;
            }
        }

        void handleUpstreamResult(Boolean hasNext, Throwable ex) {
            if (ex != null) {
                upstreamStopped = true;
                disposeTimer();
                if (mainCancellation.isDisposed() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                var unwrapped = ExceptionHelper.unwrap(ex);
                synchronized (bufferGate) {
                    if (!done) {
                        buffers.clear();
                        errors.tryAddThrowableOrReport(unwrapped);
                        done = true;
                    }
                }
                drainDownstream();
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                var item = upstream.current();
                synchronized (bufferGate) {
                    for (var b : buffers) {
                        b.add(item);
                    }
                }
                return;
            }

            upstreamStopped = true;
            disposeTimer();
            synchronized (bufferGate) {
                if (!done) {
                    for (var b : buffers) {
                        queue.offer(b);
                    }
                    buffers.clear();
                    done = true;
                }
            }
            drainDownstream();
        }

        void disposeTimer() {
            cancellation.delete(worker);
            worker.dispose();
        }

        // ----------------------------------------------------------------------------------
        // termination

        void runUpstreamFinish() {
            StreamableHelper.whenComplete(upstream.finish(), (v, e) -> {
                current = null;
                queue.clear();
                synchronized (bufferGate) {
                    buffers.clear();
                }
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
        public @NonNull U current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            cancelled.set(true);
            cancellation.delete(this);
            disposeTimer();
            mainCancellation.dispose();
            for (;;) {
                int s = upstreamState.get();
                if (s == STATE_IDLE) {
                    if (upstreamState.compareAndSet(STATE_IDLE, STATE_FINISHING)) {
                        runUpstreamFinish();
                        break;
                    }
                } else
                if (s == STATE_PULLING) {
                    if (upstreamState.compareAndSet(STATE_PULLING, STATE_CANCELLED_WHILE_PULLING)) {
                        break;
                    }
                } else {
                    break;
                }
            }
            return onFinish;
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
                disposeTimer();
                mainCancellation.dispose();
                drainDownstream();
            }
        }

        @Override
        public boolean isDisposed() {
            return cancelled.get();
        }
    }
}
