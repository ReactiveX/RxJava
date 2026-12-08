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

import java.util.Collection;
import java.util.NoSuchElementException;
import java.util.Objects;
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
import io.reactivex.rxjava4.functions.Supplier;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.queue.MpscLinkedQueue;
import io.reactivex.rxjava4.internal.util.*;

/**
 * Collects the upstream items into non-overlapping buffers, each emitted when the
 * {@code boundary} {@link Streamable} indicates it; completion of either the upstream
 * or the boundary flushes the latest buffer before completing.
 * @param <T> the upstream value type
 * @param <B> the boundary value type (ignored)
 * @param <C> the buffer collection type
 * @param source the upstream sequence
 * @param boundary the boundary indicator {@code Streamable}
 * @param bufferSupplier the callback providing an individual collection for each buffer
 */
public record StreamableBufferBoundary<T, B, C extends Collection<? super T>>(
        Streamable<T> source,
        Streamable<B> boundary,
        Supplier<C> bufferSupplier
) implements Streamable<C>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull C> stream(@NonNull StreamerCancellation cancellation) {
        var mainCancellation = cancellation.derive();
        var boundaryCancellation = cancellation.derive();

        C initial;
        try {
            initial = Objects.requireNonNull(bufferSupplier.get(), "The bufferSupplier returned a null buffer");
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            return new ErrorStreamer<>(ex);
        }

        var upstream = source.stream(mainCancellation);
        var boundaryStream = boundary.stream(boundaryCancellation);
        var streamer = new BoundaryStreamer<>(
                upstream, boundaryStream, bufferSupplier,
                mainCancellation, boundaryCancellation, cancellation, initial);
        cancellation.add(streamer);
        streamer.pullUpstream();
        streamer.pullBoundary();
        return streamer;
    }

    static final class ErrorStreamer<C> implements Streamer<C> {

        final Throwable error;

        ErrorStreamer(Throwable error) {
            this.error = error;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            return CompletableFuture.failedFuture(error);
        }

        @Override
        public @NonNull C current() {
            throw new NoSuchElementException();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            return FINISHED;
        }
    }

    static final class BoundaryStreamer<T, B, C extends Collection<? super T>> implements Streamer<C>, Disposable {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        final Streamer<T> upstream;

        final Streamer<B> boundaryStream;

        final Supplier<? extends C> bufferSupplier;

        final DisposableStreamerCancellation mainCancellation;

        final DisposableStreamerCancellation boundaryCancellation;

        final StreamerCancellation cancellation;

        final MpscLinkedQueue<C> queue = new MpscLinkedQueue<>();

        final AtomicInteger downstreamWip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

        final AtomicThrowable errors = new AtomicThrowable();

        final AtomicBoolean cancelled = new AtomicBoolean();

        final AtomicInteger upstreamState = new AtomicInteger(STATE_IDLE);

        final AtomicInteger boundaryState = new AtomicInteger(STATE_IDLE);

        final CompletableFuture<Void> onFinish = new CompletableFuture<>();

        final Object bufferGate = new Object();

        volatile boolean upstreamStopped;

        volatile boolean boundaryStopped;

        volatile boolean done;

        volatile C current;

        C buffer;

        BoundaryStreamer(
                Streamer<T> upstream,
                Streamer<B> boundaryStream,
                Supplier<? extends C> bufferSupplier,
                DisposableStreamerCancellation mainCancellation,
                DisposableStreamerCancellation boundaryCancellation,
                StreamerCancellation cancellation,
                C initialBuffer
        ) {
            this.upstream = upstream;
            this.boundaryStream = boundaryStream;
            this.bufferSupplier = bufferSupplier;
            this.mainCancellation = mainCancellation;
            this.boundaryCancellation = boundaryCancellation;
            this.cancellation = cancellation;
            this.buffer = initialBuffer;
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
                stopBoundary();
                if (mainCancellation.isDisposed() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                fail(ExceptionHelper.unwrap(ex));
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                var item = upstream.current();
                synchronized (bufferGate) {
                    if (buffer != null) {
                        buffer.add(item);
                    }
                }
                return;
            }

            upstreamStopped = true;
            stopBoundary();
            completeFlushAndFinish();
        }

        // ----------------------------------------------------------------------------------
        // boundary side

        void pullBoundary() {
            for (;;) {
                if (!boundaryState.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                    return;
                }
                if (boundaryStopped || cancelled.get()) {
                    if (!boundaryState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runBoundaryFinish();
                    }
                    return;
                }

                var stage = boundaryStream.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == State.SUCCESS) {
                        handleBoundaryResult(cf.getNow(false), null);
                        if (!boundaryState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runBoundaryFinish();
                            return;
                        }
                        if (boundaryStopped || cancelled.get()) {
                            return;
                        }
                        continue;
                    } else
                    if (state == State.FAILED) {
                        handleBoundaryResult(null, cf.exceptionNow());
                        if (!boundaryState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runBoundaryFinish();
                        }
                        return;
                    } else
                    if (state == State.CANCELLED) {
                        handleBoundaryResult(null, new CancellationException());
                        if (!boundaryState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runBoundaryFinish();
                        }
                        return;
                    }
                }

                stage.whenComplete((hasNext, ex) -> {
                    handleBoundaryResult(hasNext, ex);
                    if (boundaryState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        if (!boundaryStopped && !cancelled.get()) {
                            pullBoundary();
                        }
                    } else {
                        runBoundaryFinish();
                    }
                });
                return;
            }
        }

        void handleBoundaryResult(Boolean hasNext, Throwable ex) {
            if (ex != null) {
                boundaryStopped = true;
                stopMainUpstream();
                if (cancelled.get() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                fail(ExceptionHelper.unwrap(ex));
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                C next;
                try {
                    next = Objects.requireNonNull(bufferSupplier.get(), "The bufferSupplier returned a null buffer");
                } catch (Throwable crash) {
                    Exceptions.throwIfFatal(crash);
                    boundaryStopped = true;
                    stopMainUpstream();
                    fail(crash);
                    return;
                }

                C b;
                synchronized (bufferGate) {
                    b = buffer;
                    if (b != null) {
                        buffer = next;
                    }
                }
                if (b != null) {
                    queue.offer(b);
                    drainDownstream();
                }
                return;
            }

            boundaryStopped = true;
            stopMainUpstream();
            completeFlushAndFinish();
        }

        // ----------------------------------------------------------------------------------
        // termination

        void completeFlushAndFinish() {
            synchronized (bufferGate) {
                var b = buffer;
                if (b != null) {
                    buffer = null;
                    queue.offer(b);
                }
                done = true;
            }
            drainDownstream();
        }

        void fail(Throwable ex) {
            synchronized (bufferGate) {
                buffer = null;
                if (!done) {
                    errors.tryAddThrowableOrReport(ex);
                    done = true;
                }
            }
            drainDownstream();
        }

        void stopMainUpstream() {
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
        }

        void stopBoundary() {
            for (;;) {
                int s = boundaryState.get();
                if (s == STATE_IDLE) {
                    if (boundaryState.compareAndSet(STATE_IDLE, STATE_FINISHING)) {
                        runBoundaryFinish();
                        break;
                    }
                } else
                if (s == STATE_PULLING) {
                    if (boundaryState.compareAndSet(STATE_PULLING, STATE_CANCELLED_WHILE_PULLING)) {
                        break;
                    }
                } else {
                    break;
                }
            }
        }

        void runUpstreamFinish() {
            StreamableHelper.whenComplete(upstream.finish(), (v, e) -> {
                if (e != null) {
                    onFinish.completeExceptionally(e);
                } else {
                    onFinish.complete(v);
                }
            });
        }

        void runBoundaryFinish() {
            StreamableHelper.whenComplete(boundaryStream.finish(), (v, e) -> {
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
        public @NonNull C current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            cancelled.set(true);
            cancellation.delete(this);
            boundaryCancellation.dispose();
            mainCancellation.dispose();
            synchronized (bufferGate) {
                buffer = null;
                queue.clear();
            }
            stopMainUpstream();
            stopBoundary();
            return onFinish;
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
                boundaryCancellation.dispose();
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
