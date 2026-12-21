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
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.functions.Supplier;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.queue.MpscLinkedQueue;
import io.reactivex.rxjava4.internal.util.*;

/**
 * Collects the upstream items into buffers whose lifetimes are driven by an opening
 * indicator and per-opening closing indicators; each opening emission starts a new buffer
 * that is emitted when its closing indicator emits or completes, the upstream completion
 * flushes all open buffers, and any failure is propagated immediately.
 * @param <T> the upstream value type
 * @param <TOpening> the opening indicator value type
 * @param <TClosing> the closing indicator value type (ignored)
 * @param <C> the buffer collection type
 * @param source the upstream sequence
 * @param openingIndicator the {@code Streamable} whose emissions open new buffers
 * @param closingIndicator the function mapping an opening token to the closing indicator {@code Streamable}
 * @param bufferSupplier the callback providing an individual collection for each buffer
 */
public record StreamableBufferOpenClose<T, TOpening, TClosing, C extends Collection<? super T>>(
        Streamable<T> source,
        Streamable<? extends TOpening> openingIndicator,
        Function<? super TOpening, ? extends Streamable<? extends TClosing>> closingIndicator,
        Supplier<C> bufferSupplier
) implements Streamable<C>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull C> stream(@NonNull StreamerCancellation cancellation) {
        var mainCancellation = cancellation.derive();
        var openingCancellation = cancellation.derive();

        var upstream = source.stream(mainCancellation);
        var openingStream = openingIndicator.stream(openingCancellation);
        var streamer = new OpenCloseStreamer<>(
                upstream, openingStream, closingIndicator, bufferSupplier,
                mainCancellation, openingCancellation, cancellation);
        cancellation.add(streamer);
        streamer.pullUpstream();
        streamer.pullOpening();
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

    static final class OpenCloseStreamer<T, TOpening, TClosing, C extends Collection<? super T>>
    implements Streamer<C>, Disposable {

        static final int STATE_IDLE = 0;
        static final int STATE_PULLING = 1;
        static final int STATE_FINISHING = 2;
        static final int STATE_CANCELLED_WHILE_PULLING = 3;

        final Streamer<T> upstream;

        final Streamer<TOpening> openingStream;

        final Function<? super TOpening, ? extends Streamable<? extends TClosing>> closingIndicator;

        final Supplier<? extends C> bufferSupplier;

        final DisposableStreamerCancellation mainCancellation;

        final DisposableStreamerCancellation openingCancellation;

        final StreamerCancellation cancellation;

        final MpscLinkedQueue<C> queue = new MpscLinkedQueue<>();

        final AtomicInteger downstreamWip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> waiter = new AtomicReference<>();

        final AtomicThrowable errors = new AtomicThrowable();

        final AtomicBoolean cancelled = new AtomicBoolean();

        final AtomicInteger upstreamState = new AtomicInteger(STATE_IDLE);

        final AtomicInteger openingState = new AtomicInteger(STATE_IDLE);

        final CompletableFuture<Void> onFinish = new CompletableFuture<>();

        final Object bufferGate = new Object();

        final List<OpenBuffer> entries = new ArrayList<>();

        volatile boolean upstreamStopped;

        volatile boolean openingStopped;

        volatile boolean done;

        volatile C current;

        OpenCloseStreamer(
                Streamer<T> upstream,
                Streamer<TOpening> openingStream,
                Function<? super TOpening, ? extends Streamable<? extends TClosing>> closingIndicator,
                Supplier<? extends C> bufferSupplier,
                DisposableStreamerCancellation mainCancellation,
                DisposableStreamerCancellation openingCancellation,
                StreamerCancellation cancellation
        ) {
            this.upstream = upstream;
            this.openingStream = openingStream;
            this.closingIndicator = closingIndicator;
            this.bufferSupplier = bufferSupplier;
            this.mainCancellation = mainCancellation;
            this.openingCancellation = openingCancellation;
            this.cancellation = cancellation;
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
                stopOpening();
                if (mainCancellation.isDisposed() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                fail(ExceptionHelper.unwrap(ex));
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                var item = upstream.current();
                synchronized (bufferGate) {
                    for (var entry : entries) {
                        entry.buffer.add(item);
                    }
                }
                return;
            }

            upstreamStopped = true;
            stopOpening();
            mainComplete();
        }

        void mainComplete() {
            var snapshot = new ArrayList<OpenBuffer>();
            synchronized (bufferGate) {
                snapshot.addAll(entries);
                entries.clear();
                for (var entry : snapshot) {
                    queue.offer(entry.buffer);
                }
                done = true;
            }
            for (var entry : snapshot) {
                entry.endCloser();
            }
            drainDownstream();
        }

        // ----------------------------------------------------------------------------------
        // opening side

        void pullOpening() {
            for (;;) {
                if (!openingState.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                    return;
                }
                if (openingStopped || cancelled.get()) {
                    if (!openingState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        runOpeningFinish();
                    }
                    return;
                }

                var stage = openingStream.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == State.SUCCESS) {
                        handleOpeningResult(cf.getNow(false), null);
                        if (!openingState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runOpeningFinish();
                            return;
                        }
                        if (openingStopped || cancelled.get()) {
                            return;
                        }
                        continue;
                    } else
                    if (state == State.FAILED) {
                        handleOpeningResult(null, cf.exceptionNow());
                        if (!openingState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runOpeningFinish();
                        }
                        return;
                    } else
                    if (state == State.CANCELLED) {
                        handleOpeningResult(null, new CancellationException());
                        if (!openingState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            runOpeningFinish();
                        }
                        return;
                    }
                }

                stage.whenComplete((hasNext, ex) -> {
                    handleOpeningResult(hasNext, ex);
                    if (openingState.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        if (!openingStopped && !cancelled.get()) {
                            pullOpening();
                        }
                    } else {
                        runOpeningFinish();
                    }
                });
                return;
            }
        }

        void handleOpeningResult(Boolean hasNext, Throwable ex) {
            if (ex != null) {
                openingStopped = true;
                stopMainUpstream();
                if (cancelled.get() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                fail(ExceptionHelper.unwrap(ex));
                return;
            }

            if (Boolean.TRUE.equals(hasNext)) {
                openBuffer(openingStream.current());
                return;
            }

            openingStopped = true;
            boolean makeDone = false;
            synchronized (bufferGate) {
                if (entries.isEmpty() && !done) {
                    makeDone = true;
                }
            }
            if (makeDone) {
                openCloseFinish();
            }
        }

        void openBuffer(TOpening token) {
            var closerCancellation = cancellation.derive();

            C buffer;
            Streamable<? extends TClosing> closer;
            try {
                buffer = Objects.requireNonNull(bufferSupplier.get(), "The bufferSupplier returned a null buffer");
                closer = Objects.requireNonNull(closingIndicator.apply(token),
                        "The closingIndicator returned a null Streamable");
            } catch (Throwable crash) {
                Exceptions.throwIfFatal(crash);
                closerCancellation.dispose();
                fail(crash);
                return;
            }

            var entry = new OpenBuffer(buffer, closer.stream(closerCancellation), closerCancellation);
            boolean stopped;
            synchronized (bufferGate) {
                stopped = done || cancelled.get();
                if (!stopped) {
                    entries.add(entry);
                }
            }
            if (stopped) {
                entry.disposeCloser();
                return;
            }
            pullCloser(entry);
        }

        // ----------------------------------------------------------------------------------
        // closer side

        void pullCloser(OpenBuffer entry) {
            for (;;) {
                if (!entry.state.compareAndSet(STATE_IDLE, STATE_PULLING)) {
                    return;
                }
                if (entry.ended.get() || cancelled.get()) {
                    if (!entry.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        entry.runCloserFinish();
                    }
                    return;
                }

                var stage = entry.closerStream.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == State.SUCCESS) {
                        handleCloserResult(entry, cf.getNow(false), null);
                        if (!entry.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            entry.runCloserFinish();
                            return;
                        }
                        if (entry.ended.get() || cancelled.get()) {
                            return;
                        }
                        continue;
                    } else
                    if (state == State.FAILED) {
                        handleCloserResult(entry, null, cf.exceptionNow());
                        if (!entry.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            entry.runCloserFinish();
                        }
                        return;
                    } else
                    if (state == State.CANCELLED) {
                        handleCloserResult(entry, null, new CancellationException());
                        if (!entry.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                            entry.runCloserFinish();
                        }
                        return;
                    }
                }

                stage.whenComplete((hasNext, ex) -> {
                    handleCloserResult(entry, hasNext, ex);
                    if (entry.state.compareAndSet(STATE_PULLING, STATE_IDLE)) {
                        if (!entry.ended.get() && !cancelled.get()) {
                            pullCloser(entry);
                        }
                    } else {
                        entry.runCloserFinish();
                    }
                });
                return;
            }
        }

        void handleCloserResult(OpenBuffer entry, Boolean hasNext, Throwable ex) {
            if (ex != null) {
                entry.ended.set(true);
                entry.disposeCloser();
                if (cancelled.get() && StreamableHelper.isCancellation(ex)) {
                    return;
                }
                fail(ExceptionHelper.unwrap(ex));
                return;
            }

            closeBuffer(entry);
        }

        void closeBuffer(OpenBuffer entry) {
            if (!entry.endCloser()) {
                return;
            }
            boolean removed;
            boolean makeDone = false;
            synchronized (bufferGate) {
                removed = entries.remove(entry);
                if (removed && openingStopped && entries.isEmpty() && !done) {
                    makeDone = true;
                }
            }
            if (!removed) {
                return;
            }
            queue.offer(entry.buffer);
            if (makeDone) {
                openCloseFinish();
            }
            drainDownstream();
        }

        // ----------------------------------------------------------------------------------
        // termination

        void openCloseFinish() {
            stopMainUpstream();
            synchronized (bufferGate) {
                done = true;
            }
            drainDownstream();
        }

        void fail(Throwable ex) {
            var snapshot = new ArrayList<OpenBuffer>();
            synchronized (bufferGate) {
                snapshot.addAll(entries);
                entries.clear();
                if (!done) {
                    errors.tryAddThrowableOrReport(ex);
                    done = true;
                }
            }
            for (var entry : snapshot) {
                entry.disposeCloser();
            }
            stopMainUpstream();
            stopOpening();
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

        void stopOpening() {
            for (;;) {
                int s = openingState.get();
                if (s == STATE_IDLE) {
                    if (openingState.compareAndSet(STATE_IDLE, STATE_FINISHING)) {
                        runOpeningFinish();
                        break;
                    }
                } else
                if (s == STATE_PULLING) {
                    if (openingState.compareAndSet(STATE_PULLING, STATE_CANCELLED_WHILE_PULLING)) {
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

        void runOpeningFinish() {
            StreamableHelper.whenComplete(openingStream.finish(), (v, e) -> {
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
            openingCancellation.dispose();
            mainCancellation.dispose();
            List<OpenBuffer> snapshot;
            synchronized (bufferGate) {
                snapshot = new ArrayList<>(entries);
                entries.clear();
                queue.clear();
            }
            // The open closers must still be finished on cancellation: their pending
            // pulls may never settle, and without this the closer sources are disposed
            // but never finished.
            for (var entry : snapshot) {
                entry.finishCloserOnce();
            }
            stopMainUpstream();
            stopOpening();
            return onFinish;
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
                openingCancellation.dispose();
                mainCancellation.dispose();
                List<OpenBuffer> snapshot;
                synchronized (bufferGate) {
                    snapshot = new ArrayList<>(entries);
                    entries.clear();
                }
                for (var entry : snapshot) {
                    entry.disposeCloser();
                }
                drainDownstream();
            }
        }

        @Override
        public boolean isDisposed() {
            return cancelled.get();
        }

        final class OpenBuffer {

            final C buffer;

            final Streamer<? extends TClosing> closerStream;

            final DisposableStreamerCancellation closerCancellation;

            final AtomicInteger state = new AtomicInteger(STATE_IDLE);

            final AtomicBoolean ended = new AtomicBoolean();

            /// Guards [finishCloserOnce()] so the finish is initiated exactly once.
            final AtomicBoolean finishInitiated = new AtomicBoolean();

            OpenBuffer(C buffer, Streamer<? extends TClosing> closerStream,
                    DisposableStreamerCancellation closerCancellation) {
                this.buffer = buffer;
                this.closerStream = closerStream;
                this.closerCancellation = closerCancellation;
            }

            boolean endCloser() {
                ended.set(true);
                return finishCloserOnce();
            }

            void disposeCloser() {
                ended.set(true);
                closerCancellation.dispose();
            }

            void runCloserFinish() {
                finishCloserOnce();
            }

            /// Initiates the closer's finish exactly once, disposing its canceller: the
            /// normal-close, the pull-retire and the operator-finish paths converge here
            /// so the source is finished at most once even if its pending pull never settles.
            boolean finishCloserOnce() {
                if (!finishInitiated.compareAndSet(false, true)) {
                    return false;
                }
                closerCancellation.dispose();
                StreamableHelper.whenComplete(closerStream.finish(), (_, _) -> {
                    // resource cleanup failures on a finished closer are not stream relevant
                });
                return true;
            }
        }
    }
}
