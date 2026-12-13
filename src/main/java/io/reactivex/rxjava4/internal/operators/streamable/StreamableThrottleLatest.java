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
import java.util.concurrent.atomic.*;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.Scheduler.Worker;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.queue.MpscLinkedQueue;
import io.reactivex.rxjava4.internal.util.*;

/**
 * Emits the next or the latest item of the upstream {@link Streamable} when the given time elapses.
 * <p>
 * The first item of a time window is relayed at once and opens the window: further items
 * arriving before the window closes replace each other and the latest of them is relayed
 * when the window closes, which opens the next window. A window closing without any further
 * item lets the next upstream item relay at once again.
 * <p>
 * The upstream is pulled continuously as soon as the sequence is realized, like the
 * timed {@code sample} and {@code debounce} operators: deciding which item is the latest
 * of a window requires observing the upstream while the consumer is not pulling.
 * @param <T> the value type
 * @param source the upstream sequence
 * @param timeout the time to wait after an item is relayed before the latest held item is relayed
 * @param unit the time unit of {@code timeout}
 * @param scheduler the {@code Scheduler} where the windows are timed
 * @param emitLast if {@code true}, an item still held when the upstream completes is relayed before completion
 * @param onDropped the optional callback invoked with each item replaced by a newer one
 * or dropped on completion, {@code null} for none
 */
public record StreamableThrottleLatest<T>(
        Streamable<T> source,
        long timeout, TimeUnit unit, Scheduler scheduler,
        boolean emitLast, Consumer<? super T> onDropped
) implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var worker = scheduler.createWorker();
        cancellation.add(worker);
        var mainCancellation = cancellation.derive();
        var streamer = new ThrottleLatestStreamer<>(
                source.stream(mainCancellation), mainCancellation, cancellation,
                timeout, unit, worker, emitLast, onDropped);
        cancellation.add(streamer);
        streamer.pullMain();
        return streamer;
    }

    static final class ThrottleLatestStreamer<T> implements Streamer<T>, Runnable, Disposable {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        final Streamer<T> mainStreamer;

        final DisposableStreamerCancellation mainCancellation;

        final StreamerCancellation cancellation;

        final long timeout;

        final TimeUnit unit;

        final Worker worker;

        final boolean emitLast;

        final Consumer<? super T> onDropped;

        final AtomicReference<T> latest = new AtomicReference<>();

        final MpscLinkedQueue<T> queue = new MpscLinkedQueue<>();

        final AtomicInteger downstreamWip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

        final AtomicThrowable errors = new AtomicThrowable();

        final AtomicBoolean cancelled = new AtomicBoolean();

        final AtomicInteger mainState = new AtomicInteger(STATE_IDLE);

        final CompletableFuture<Void> mainFinish = new CompletableFuture<>();

        final Object gate = new Object();

        /// A window timer is scheduled, guarded by [gate].
        boolean timerRunning;

        volatile boolean mainStopped;

        volatile boolean done;

        volatile T current;

        ThrottleLatestStreamer(
                Streamer<T> mainStreamer,
                DisposableStreamerCancellation mainCancellation,
                StreamerCancellation cancellation,
                long timeout, TimeUnit unit, Worker worker, boolean emitLast, Consumer<? super T> onDropped
        ) {
            this.mainStreamer = mainStreamer;
            this.mainCancellation = mainCancellation;
            this.cancellation = cancellation;
            this.timeout = timeout;
            this.unit = unit;
            this.worker = worker;
            this.emitLast = emitLast;
            this.onDropped = onDropped;
        }

        void pullMain() {
            for (;;) {
                if (!mainState.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                    return;
                }
                if (mainStopped || cancelled.get()) {
                    if (!mainState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runMainFinish();
                    }
                    return;
                }

                var stage = mainStreamer.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == Future.State.SUCCESS) {
                        handleMainResult(cf.getNow(false), null);
                        if (!mainState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runMainFinish();
                            return;
                        }
                        if (mainStopped || cancelled.get()) {
                            return;
                        }
                        continue;
                    } else
                    if (state == Future.State.FAILED) {
                        handleMainResult(null, cf.exceptionNow());
                        if (!mainState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runMainFinish();
                        }
                        return;
                    } else
                    if (state == Future.State.CANCELLED) {
                        handleMainResult(null, new CancellationException());
                        if (!mainState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runMainFinish();
                        }
                        return;
                    }
                }

                stage.whenComplete((hasNext, ex) -> {
                    handleMainResult(hasNext, ex);
                    if (mainState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        if (!mainStopped && !cancelled.get()) {
                            pullMain();
                        }
                    } else {
                        runMainFinish();
                    }
                });
                return;
            }
        }

        void handleMainResult(Boolean hasNext, Throwable ex) {
            if (ex != null) {
                mainStopped = true;
                if (mainCancellation.isDisposed() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                terminateError(ex);
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                T value = mainStreamer.current();
                boolean drain = false;
                synchronized (gate) {
                    if (done || cancelled.get()) {
                        return;
                    }
                    if (timerRunning) {
                        // window open, hold the value back and report the one it replaces
                        T old = latest.getAndSet(value);
                        if (old != null && onDropped != null) {
                            try {
                                onDropped.accept(old);
                            } catch (Throwable exc) {
                                Exceptions.throwIfFatal(exc);
                                latest.lazySet(null);
                                errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(exc));
                                done = true;
                                mainStopped = true;
                                drain = true;
                            }
                        }
                    } else {
                        // no window open, relay at once and open the window
                        queue.offer(value);
                        timerRunning = true;
                        drain = true;
                        worker.schedule(this, timeout, unit);
                    }
                }
                if (drain) {
                    drainDownstream();
                }
                return;
            }

            mainStopped = true;
            complete();
        }

        @Override
        public void run() {
            boolean drain = false;
            synchronized (gate) {
                if (done || cancelled.get()) {
                    return;
                }
                T value = latest.getAndSet(null);
                if (value != null) {
                    // the window closes with a held item: relay it and open the next window
                    queue.offer(value);
                    drain = true;
                    worker.schedule(this, timeout, unit);
                } else {
                    timerRunning = false;
                }
            }
            if (drain) {
                drainDownstream();
            }
        }

        void complete() {
            synchronized (gate) {
                if (!done) {
                    T value = latest.getAndSet(null);
                    if (value != null && !cancelled.get()) {
                        if (emitLast) {
                            queue.offer(value);
                        } else if (onDropped != null) {
                            try {
                                onDropped.accept(value);
                            } catch (Throwable exc) {
                                Exceptions.throwIfFatal(exc);
                                errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(exc));
                            }
                        }
                    }
                    done = true;
                }
            }
            drainDownstream();
        }

        void terminateError(Throwable ex) {
            mainStopped = true;
            mainCancellation.dispose();
            var unwrapped = ExceptionHelper.unwrap(ex);
            synchronized (gate) {
                if (!done) {
                    latest.lazySet(null);
                    errors.tryAddThrowableOrReport(unwrapped);
                    done = true;
                }
            }
            drainDownstream();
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

        void runMainFinish() {
            StreamableHelper.whenComplete(mainStreamer.finish(), (v, e) -> {
                if (e != null) {
                    mainFinish.completeExceptionally(e);
                } else {
                    mainFinish.complete(v);
                }
                worker.dispose();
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
            mainCancellation.dispose();
            current = null;
            queue.clear();
            latest.lazySet(null);
            for (;;) {
                int s = mainState.get();
                if (s == STATE_IDLE) {
                    if (mainState.compareAndSet(STATE_IDLE, STATE_FINISHING)) {
                        runMainFinish();
                        break;
                    }
                } else
                if (s == STATE_PULLING) {
                    if (mainState.compareAndSet(STATE_PULLING, STATE_CANCELLED_WHILE_PULLING)) {
                        break;
                    }
                } else {
                    break;
                }
            }
            return mainFinish;
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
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
