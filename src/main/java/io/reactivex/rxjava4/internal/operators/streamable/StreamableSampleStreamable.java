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

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.queue.MpscLinkedQueue;
import io.reactivex.rxjava4.internal.util.*;

/**
 * Samples the most recently produced item from the upstream {@link Streamable} whenever the
 * given sampler {@code Streamable} produces an item.
 * @param <T> the upstream value type
 * @param <U> the sampler value type
 * @param source the upstream sequence
 * @param sampler the {@code Streamable} whose items trigger sampling of this {@code Streamable}
 * @param emitLast if {@code true}, any unsampled latest item is emitted upon completion
 */
public record StreamableSampleStreamable<T, U>(
        Streamable<T> source,
        Streamable<U> sampler,
        boolean emitLast
) implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var samplerCancellation = cancellation.derive();
        var samplerStreamer = sampler.stream(samplerCancellation);
        var mainCancellation = cancellation.derive();
        var mainStreamer = source.stream(mainCancellation);
        var streamer = new SampleStreamableStreamer<>(
                mainStreamer, samplerStreamer,
                mainCancellation, samplerCancellation,
                cancellation, emitLast);
        cancellation.add(streamer);
        streamer.pullSampler();
        streamer.pullMain();
        return streamer;
    }

    static final class SampleStreamableStreamer<T, U> implements Streamer<T>, Disposable {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        final Streamer<T> mainStreamer;

        final Streamer<U> samplerStreamer;

        final DisposableStreamerCancellation mainCancellation;

        final DisposableStreamerCancellation samplerCancellation;

        final StreamerCancellation cancellation;

        final boolean emitLast;

        final AtomicReference<T> latest = new AtomicReference<>();

        final MpscLinkedQueue<T> queue = new MpscLinkedQueue<>();

        final AtomicInteger downstreamWip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

        final AtomicThrowable errors = new AtomicThrowable();

        final AtomicBoolean cancelled = new AtomicBoolean();

        final AtomicInteger mainState = new AtomicInteger(STATE_IDLE);

        final AtomicInteger samplerState = new AtomicInteger(STATE_IDLE);

        final CompletableFuture<Void> mainFinish = new CompletableFuture<>();

        final CompletableFuture<Void> samplerFinish = new CompletableFuture<>();

        final Object sampleGate = new Object();

        volatile boolean mainStopped;

        volatile boolean samplerStopped;

        volatile boolean done;

        volatile T current;

        SampleStreamableStreamer(
                Streamer<T> mainStreamer,
                Streamer<U> samplerStreamer,
                DisposableStreamerCancellation mainCancellation,
                DisposableStreamerCancellation samplerCancellation,
                StreamerCancellation cancellation,
                boolean emitLast
        ) {
            this.mainStreamer = mainStreamer;
            this.samplerStreamer = samplerStreamer;
            this.mainCancellation = mainCancellation;
            this.samplerCancellation = samplerCancellation;
            this.cancellation = cancellation;
            this.emitLast = emitLast;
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
                    if (state == State.SUCCESS) {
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
                    if (state == State.FAILED) {
                        handleMainResult(null, cf.exceptionNow());
                        if (!mainState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runMainFinish();
                        }
                        return;
                    } else
                    if (state == State.CANCELLED) {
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

        void pullSampler() {
            for (;;) {
                if (!samplerState.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                    return;
                }
                if (samplerStopped || cancelled.get()) {
                    if (!samplerState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runSamplerFinish();
                    }
                    return;
                }

                var stage = samplerStreamer.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == State.SUCCESS) {
                        handleSamplerResult(cf.getNow(false), null);
                        if (!samplerState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runSamplerFinish();
                            return;
                        }
                        if (samplerStopped || cancelled.get()) {
                            return;
                        }
                        continue;
                    } else
                    if (state == State.FAILED) {
                        handleSamplerResult(null, cf.exceptionNow());
                        if (!samplerState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runSamplerFinish();
                        }
                        return;
                    } else
                    if (state == State.CANCELLED) {
                        handleSamplerResult(null, new CancellationException());
                        if (!samplerState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runSamplerFinish();
                        }
                        return;
                    }
                }

                stage.whenComplete((hasNext, ex) -> {
                    handleSamplerResult(hasNext, ex);
                    if (samplerState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        if (!samplerStopped && !cancelled.get()) {
                            pullSampler();
                        }
                    } else {
                        runSamplerFinish();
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
                latest.set(mainStreamer.current());
                return;
            }

            mainStopped = true;
            samplerStopped = true;
            samplerCancellation.dispose();
            complete();
        }

        void handleSamplerResult(Boolean hasNext, Throwable ex) {
            if (ex != null) {
                samplerStopped = true;
                if (samplerCancellation.isDisposed() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                terminateError(ex);
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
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
                return;
            }

            samplerStopped = true;
            mainStopped = true;
            mainCancellation.dispose();
            complete();
        }

        void complete() {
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

        void terminateError(Throwable ex) {
            mainStopped = true;
            samplerStopped = true;
            mainCancellation.dispose();
            samplerCancellation.dispose();
            var unwrapped = ExceptionHelper.unwrap(ex);
            synchronized (sampleGate) {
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
            });
        }

        void runSamplerFinish() {
            StreamableHelper.whenComplete(samplerStreamer.finish(), (v, e) -> {
                if (e != null) {
                    samplerFinish.completeExceptionally(e);
                } else {
                    samplerFinish.complete(v);
                }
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
            samplerCancellation.dispose();
            current = null;
            queue.clear();
            latest.lazySet(null);
            claimFinish(mainState, this::runMainFinish);
            claimFinish(samplerState, this::runSamplerFinish);
            return StreamableHelper.whenBoth(mainFinish, samplerFinish);
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
                mainCancellation.dispose();
                samplerCancellation.dispose();
                drainDownstream();
            }
        }

        @Override
        public boolean isDisposed() {
            return cancelled.get();
        }
    }
}
