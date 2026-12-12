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
 * Debounces the upstream {@link Streamable} by holding back each item for the given time window
 * on the given {@link Scheduler}: the latest held item is emitted when a window turns out to be
 * quiet, items superseded within their window are dropped (and reported via the optional
 * {@code onDropped} callback).
 * @param <T> the upstream value type
 * @param source the upstream sequence
 * @param timeout the time a produced item has to be quiet for before it is emitted
 * @param unit the time unit of the timeout
 * @param scheduler the {@code Scheduler} where the windows are awaited
 * @param onDropped the optional callback invoked with each item dropped by a subsequent item
 */
public record StreamableDebounceTimed<T>(
        Streamable<T> source,
        long timeout, TimeUnit unit, Scheduler scheduler,
        Consumer<? super T> onDropped)
implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var worker = scheduler.createWorker();
        cancellation.add(worker);
        var mainCancellation = cancellation.derive();
        var streamer = new DebounceTimedStreamer<>(
                source.stream(mainCancellation), mainCancellation, cancellation,
                timeout, unit, worker, onDropped);
        cancellation.add(streamer);
        streamer.pullMain();
        return streamer;
    }

    static final class DebounceTimedStreamer<T> implements Streamer<T>, Disposable {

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

        final Consumer<? super T> onDropped;

        final AtomicReference<T> latest = new AtomicReference<>();

        final MpscLinkedQueue<T> queue = new MpscLinkedQueue<>();

        final AtomicInteger downstreamWip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

        final AtomicThrowable errors = new AtomicThrowable();

        final AtomicBoolean cancelled = new AtomicBoolean();

        final AtomicInteger mainState = new AtomicInteger(STATE_IDLE);

        final AtomicLong windowIndex = new AtomicLong();

        final CompletableFuture<Void> mainFinish = new CompletableFuture<>();

        final Object gate = new Object();

        volatile boolean mainStopped;

        volatile boolean done;

        volatile T current;

        DebounceTimedStreamer(
                Streamer<T> mainStreamer,
                DisposableStreamerCancellation mainCancellation,
                StreamerCancellation cancellation,
                long timeout, TimeUnit unit, Worker worker, Consumer<? super T> onDropped
        ) {
            this.mainStreamer = mainStreamer;
            this.mainCancellation = mainCancellation;
            this.cancellation = cancellation;
            this.timeout = timeout;
            this.unit = unit;
            this.worker = worker;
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
                synchronized (gate) {
                    if (done) {
                        return;
                    }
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
                        }
                        if (done) {
                            return;
                        }
                    }
                    restartTimer();
                }
                return;
            }

            mainStopped = true;
            complete();
        }

        void restartTimer() {
            long idx = windowIndex.incrementAndGet();
            worker.schedule(() -> fire(idx), timeout, unit);
        }

        void fire(long idx) {
            boolean offer = false;
            synchronized (gate) {
                if (done || cancelled.get()) {
                    return;
                }
                if (idx != windowIndex.get()) {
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

        void complete() {
            synchronized (gate) {
                if (!done) {
                    T value = latest.getAndSet(null);
                    if (value != null) {
                        queue.offer(value);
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

        static void claimFinish(AtomicInteger state, Runnable finishAction) {
            for (;;) {
                int s = state.get();
                if (s == STATE_IDLE) {
                    if (state.compareAndSet(STATE_IDLE, STATE_FINISHING)) {
                        finishAction.run();
                        return;
                    }
                } else
                if (s == STATE_PULLING) {
                    if (state.compareAndSet(STATE_PULLING, STATE_CANCELLED_WHILE_PULLING)) {
                        return;
                    }
                } else {
                    return;
                }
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
            mainCancellation.dispose();
            current = null;
            queue.clear();
            latest.lazySet(null);
            claimFinish(mainState, this::runMainFinish);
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
