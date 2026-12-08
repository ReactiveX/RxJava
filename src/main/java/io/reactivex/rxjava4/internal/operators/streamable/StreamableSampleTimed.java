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

import java.util.concurrent.*;
import java.util.concurrent.Future.State;
import java.util.concurrent.atomic.*;

import io.reactivex.rxjava4.annotations.*;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.Scheduler.Worker;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.queue.MpscLinkedQueue;
import io.reactivex.rxjava4.internal.util.*;

/**
 * Periodically samples the most recently produced item from the upstream {@link Streamable}
 * within fixed time intervals on the specified {@link Scheduler}.
 * @param <T> the value type
 * @param source the upstream sequence
 * @param period the sampling interval
 * @param unit the time unit of {@code period}
 * @param scheduler the {@code Scheduler} on which the periodic sampling occurs
 * @param emitLast if {@code true}, any unsampled latest item is emitted upon completion
 * @param onDropped the consumer to call with an unsampled and thus dropped item
 */
public record StreamableSampleTimed<T>(
        Streamable<T> source,
        long period,
        TimeUnit unit,
        Scheduler scheduler,
        boolean emitLast,
        @Nullable Consumer<? super T> onDropped
) implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var worker = scheduler.createWorker();
        cancellation.add(worker);
        var mainCancellation = cancellation.derive();
        var upstream = source.stream(mainCancellation);
        var streamer = new SampleTimedStreamer<>(
                upstream, mainCancellation, worker, cancellation, emitLast, onDropped);
        cancellation.add(streamer);
        worker.schedulePeriodically(streamer, period, period, unit);
        streamer.pullNext();
        return streamer;
    }

    static final class SampleTimedStreamer<T> implements Streamer<T>, Runnable, Disposable {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        final Streamer<T> upstream;

        final DisposableStreamerCancellation mainCancellation;

        final Worker worker;

        final StreamerCancellation cancellation;

        final boolean emitLast;

        final @Nullable Consumer<? super T> onDropped;

        final AtomicReference<T> latest = new AtomicReference<>();

        final MpscLinkedQueue<T> queue = new MpscLinkedQueue<>();

        final AtomicInteger downstreamWip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

        final AtomicThrowable errors = new AtomicThrowable();

        final AtomicBoolean cancelled = new AtomicBoolean();

        final AtomicInteger upstreamState = new AtomicInteger(STATE_IDLE);

        final CompletableFuture<Void> onFinish = new CompletableFuture<>();

        final Object sampleGate = new Object();

        volatile boolean upstreamStopped;

        volatile boolean done;

        volatile T current;

        SampleTimedStreamer(
                Streamer<T> upstream,
                DisposableStreamerCancellation mainCancellation,
                Worker worker,
                StreamerCancellation cancellation,
                boolean emitLast,
                @Nullable Consumer<? super T> onDropped
        ) {
            this.upstream = upstream;
            this.mainCancellation = mainCancellation;
            this.worker = worker;
            this.cancellation = cancellation;
            this.emitLast = emitLast;
            this.onDropped = onDropped;
        }

        @Override
        public void run() {
            boolean offer = false;
            synchronized (sampleGate) {
                if (done) {
                    return;
                }
                T value = latest.getAndSet(null);
                if (value != null) {
                    queue.offer(value);
                    offer = true;
                }
            }
            if (offer) {
                drainDownstream();
            }
        }

        void pullNext() {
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
                            pullNext();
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
                synchronized (sampleGate) {
                    if (!done) {
                        latest.lazySet(null);
                        errors.tryAddThrowableOrReport(unwrapped);
                        done = true;
                    }
                }
                drainDownstream();
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                T item = upstream.current();
                T oldValue = latest.getAndSet(item);
                if (oldValue != null && onDropped != null) {
                    try {
                        onDropped.accept(oldValue);
                    } catch (Throwable crash) {
                        Exceptions.throwIfFatal(crash);
                        upstreamStopped = true;
                        disposeTimer();
                        mainCancellation.dispose();
                        synchronized (sampleGate) {
                            if (!done) {
                                latest.lazySet(null);
                                errors.tryAddThrowableOrReport(crash);
                                done = true;
                            }
                        }
                        drainDownstream();
                    }
                }
                return;
            }

            upstreamStopped = true;
            disposeTimer();
            synchronized (sampleGate) {
                if (!done) {
                    if (emitLast) {
                        T value = latest.getAndSet(null);
                        if (value != null) {
                            queue.offer(value);
                        }
                    } else {
                        latest.lazySet(null);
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

        void runUpstreamFinish() {
            StreamableHelper.whenComplete(upstream.finish(), (v, e) -> {
                current = null;
                queue.clear();
                latest.lazySet(null);
                if (e != null) {
                    onFinish.completeExceptionally(e);
                } else {
                    onFinish.complete(v);
                }
            });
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
