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

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.internal.disposables.DisposableOnly;
import io.reactivex.rxjava4.internal.util.AtomicThrowable;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Subscribes to the mapped {@code CompletableSource}s one after the other completes,
 * pulling the upstream ahead up to the given bufferSize budget (the item whose source is
 * currently subscribed counts towards it) and handling errors according to the given
 * {@code ErrorMode}.
 * <p>
 * A mapper crash or a {@code null} source terminates immediately regardless of the error
 * mode, the same way the Flowable counterpart handles it.
 * @param <T> the upstream value type
 */
public final class StreamableConcatMapCompletable<T> extends Completable {

    final Streamable<T> source;

    final Function<? super T, ? extends CompletableSource> mapper;

    final ErrorMode errorMode;

    final int bufferSize;

    public StreamableConcatMapCompletable(Streamable<T> source,
            Function<? super T, ? extends CompletableSource> mapper,
            ErrorMode errorMode, int bufferSize) {
        this.source = source;
        this.mapper = mapper;
        this.errorMode = errorMode;
        this.bufferSize = bufferSize;
    }

    @Override
    protected void subscribeActual(@NonNull CompletableObserver observer) {
        var cancellation = new CompositeDisposable();
        var drainer = new ConcatMapCompletableStreamer<>(source.stream(cancellation), mapper, errorMode, bufferSize, cancellation, observer);
        observer.onSubscribe(drainer);
        drainer.loop();
    }

    static final class ConcatMapCompletableStreamer<T> implements DisposableOnly {

        final Streamer<T> upstream;

        final Function<? super T, ? extends CompletableSource> mapper;

        final ErrorMode errorMode;

        final int bufferSize;

        final CompositeDisposable cancellation;

        final CompletableObserver downstream;

        final ArrayDeque<T> buffered;

        final AtomicThrowable errors;

        final AtomicInteger wip;

        final CompletableObserver innerObserver = new InnerObserver();

        /// One upstream pull is outstanding.
        boolean upstreamPending;

        /// The outcome of an upstream pull that has not been absorbed yet.
        Boolean upstreamResult;

        /// An upstream failure that has not been absorbed yet.
        Throwable upstreamFailure;

        /// The active inner source failed with this throwable; {@code null} otherwise.
        Throwable innerFailure;

        /// The active inner source completed.
        boolean innerCompleted;

        /// Whether an inner source is currently subscribed.
        boolean innerActive;

        /// The upstream terminated (successfully or with an error).
        boolean upstreamDone;

        /// No further upstream items will be pulled; the buffered items are only
        /// kept and subscribed in the {@code END} error mode.
        boolean stopped;

        /// The terminal state has been decided and the delivery is pending.
        volatile boolean done;

        /// The subscription of the active inner source.
        Disposable innerDisposable;

        ConcatMapCompletableStreamer(Streamer<T> upstream,
                Function<? super T, ? extends CompletableSource> mapper,
                ErrorMode errorMode,
                int bufferSize,
                CompositeDisposable cancellation,
                CompletableObserver downstream) {
            this.upstream = upstream;
            this.mapper = mapper;
            this.errorMode = errorMode;
            this.bufferSize = bufferSize;
            this.cancellation = cancellation;
            this.downstream = downstream;
            this.buffered = new ArrayDeque<>();
            this.errors = new AtomicThrowable();
            this.wip = new AtomicInteger();
        }

        @Override
        public void dispose() {
            cancellation.dispose();
        }

        @Override
        public boolean isDisposed() {
            return cancellation.isDisposed();
        }

        void loop() {
            if (wip.getAndIncrement() != 0) {
                return;
            }

            var missed = 1;
            for (;;) {
                // Absorb the inner callback outcome (before the upstream one so an
                // immediate upstream error never orphans the pending inner state)
                if (innerFailure != null || innerCompleted) {
                    var e = innerFailure;
                    innerFailure = null;
                    innerCompleted = false;
                    innerActive = false;
                    var d = innerDisposable;
                    innerDisposable = null;
                    if (d != null) {
                        cancellation.delete(d);
                    }
                    if (e != null) {
                        errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(e));
                        if (errorMode != ErrorMode.END) {
                            buffered.clear();
                            stopped = true;
                            upstreamDone = true;
                            terminate();
                        }
                    }
                }

                // Absorb the upstream callback outcome
                if (upstreamResult != null || upstreamFailure != null) {
                    var v = upstreamResult;
                    var e = upstreamFailure;
                    upstreamResult = null;
                    upstreamFailure = null;
                    // Only now may the loop issue the next upstream pull; clearing this in
                    // the callback would let a concurrently running loop pull again and
                    // overwrite the not-yet-absorbed outcome above.
                    upstreamPending = false;
                    if (e != null) {
                        if (!done) {
                            upstreamDone = true;
                            errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(e));
                            if (errorMode != ErrorMode.END) {
                                buffered.clear();
                            }
                            stopped = true;
                            if (errorMode == ErrorMode.IMMEDIATE) {
                                cancelInner();
                                terminate();
                            }
                        }
                    } else if (v) {
                        if (!done) {
                            buffered.offer(upstream.current());
                        }
                    } else {
                        upstreamDone = true;
                    }
                }

                // Subscribe to the next inner source if the previous one terminated
                if (!innerActive && !done) {
                    var item = !stopped || errorMode == ErrorMode.END ? buffered.poll() : null;
                    if (item != null) {
                        CompletableSource cs;
                        try {
                            cs = Objects.requireNonNull(mapper.apply(item), "The mapper returned a null CompletableSource");
                        } catch (Throwable ex) {
                            Exceptions.throwIfFatal(ex);
                            errors.tryAddThrowableOrReport(ex);
                            buffered.clear();
                            stopped = true;
                            upstreamDone = true;
                            terminate();
                            missed = wip.addAndGet(-missed);
                            if (missed == 0) {
                                break;
                            }
                            continue;
                        }
                        innerActive = true;
                        cs.subscribe(innerObserver);
                    }
                }

                // Decide the terminal state
                if (!done && !innerActive && upstreamDone && (stopped || buffered.isEmpty())) {
                    terminate();
                }

                // Pull ahead from the upstream
                if (!upstreamPending && !upstreamDone && !stopped && !done && !cancellation.isDisposed()) {
                    var budget = buffered.size() + (innerActive ? 1 : 0);
                    if (budget < bufferSize) {
                        upstreamPending = true;
                        StreamableHelper.whenComplete(upstream.next(), this::onUpstreamResult);
                    }
                }

                missed = wip.addAndGet(-missed);
                if (missed == 0) {
                    break;
                }
            }
        }

        void onUpstreamResult(Boolean v, Throwable e) {
            // A pull settling after the downstream was disposed must be absorbed
            // silently: driving the engine further would terminate it and deliver a
            // terminal event to the already disposed observer.
            if (done || cancellation.isDisposed()) {
                return;
            }
            upstreamResult = v;
            upstreamFailure = ExceptionHelper.unwrap(e);
            loop();
        }

        void cancelInner() {
            var d = innerDisposable;
            innerDisposable = null;
            innerActive = false;
            if (d != null) {
                cancellation.delete(d);
                d.dispose();
            }
        }

        /// Cleans up the upstream and only then delivers the accumulated error or
        /// the completion, mirroring the terminal ordering of the other Streamable
        /// consumers.
        void terminate() {
            if (done) {
                return;
            }
            done = true;
            StreamableHelper.whenComplete(upstream.finish(), (_, fe) -> {
                if (fe != null && !StreamableHelper.isCancellation(fe)) {
                    errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(fe));
                }
                var err = errors.get();
                if (err != null) {
                    downstream.onError(err);
                } else {
                    downstream.onComplete();
                }
            });
        }

        final class InnerObserver implements CompletableObserver {

            @Override
            public void onSubscribe(@NonNull Disposable d) {
                cancellation.add(d);
                innerDisposable = d;
            }

            @Override
            public void onComplete() {
                innerCompleted = true;
                loop();
            }

            @Override
            public void onError(@NonNull Throwable e) {
                innerFailure = e;
                loop();
            }
        }
    }
}
