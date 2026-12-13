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

import java.util.concurrent.atomic.AtomicInteger;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.internal.disposables.DisposableOnly;
import io.reactivex.rxjava4.internal.util.AtomicThrowable;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Maps each upstream item onto a {@code CompletableSource} and switches to each newer one,
 * disposing the previous one (through the {@link StreamableSwitchMap} engine with no item
 * production), and signals the first error or the completion once the outer source and the
 * current inner source have finished.
 * <p>
 * The {@code errorMode} governs error handling the same way {@link StreamableSwitchMap}
 * does: {@link ErrorMode#IMMEDIATE} stops at the failure and disposes the running source,
 * {@link ErrorMode#BOUNDARY} lets the currently running source finish before signaling the
 * error and {@code END} keeps switching to the staged sources and relays the error(s) when
 * the sequence would otherwise complete.
 * @param <T> the upstream value type
 */
public final class StreamableSwitchMapCompletable<T> extends Completable {

    final Streamable<T> source;

    final Function<? super T, ? extends CompletableSource> mapper;

    final ErrorMode errorMode;

    public StreamableSwitchMapCompletable(Streamable<T> source,
            Function<? super T, ? extends CompletableSource> mapper, ErrorMode errorMode) {
        this.source = source;
        this.mapper = mapper;
        this.errorMode = errorMode;
    }

    @Override
    protected void subscribeActual(@NonNull CompletableObserver observer) {
        var cancellation = new CompositeDisposable();
        var flat = new StreamableSwitchMap<>(source,
                v -> Streamable.fromCompletable(mapper.apply(v)),
                errorMode, Flowable.bufferSize());
        var streamer = flat.stream(cancellation);
        var driver = new CompletableDriver<>(streamer, cancellation, observer);
        observer.onSubscribe(driver);
        driver.pull();
    }

    /// Pulls the switch engine until it reports the end or a failure, ignoring the values
    /// the {@code fromCompletable} inners never emit, and relays the terminal event to the
    /// {@code CompletableObserver} after the engine's resources have been cleaned up.
    static final class CompletableDriver<T> implements DisposableOnly {

        final Streamer<T> streamer;

        final CompositeDisposable cancellation;

        final CompletableObserver downstream;

        final AtomicThrowable errors;

        final AtomicInteger wip;

        /// The terminal state has been decided and the delivery is pending.
        volatile boolean done;

        /// One pull from the switch engine is outstanding.
        boolean upstreamPending;

        CompletableDriver(Streamer<T> streamer, CompositeDisposable cancellation,
                CompletableObserver downstream) {
            this.streamer = streamer;
            this.cancellation = cancellation;
            this.downstream = downstream;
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

        void pull() {
            if (wip.getAndIncrement() != 0) {
                return;
            }

            var missed = 1;
            for (;;) {
                if (!done && !cancellation.isDisposed() && !upstreamPending) {
                    upstreamPending = true;
                    StreamableHelper.whenComplete(streamer.next(), this::onNextResult);
                }

                missed = wip.addAndGet(-missed);
                if (missed == 0) {
                    break;
                }
            }
        }

        void onNextResult(Boolean v, Throwable e) {
            upstreamPending = false;
            if (done || cancellation.isDisposed()) {
                return;
            }
            if (e != null) {
                errors.tryAddThrowableOrReport(ExceptionHelper.unwrap(e));
                terminate();
            } else
            if (v) {
                // fromCompletable inners never emit; defensively keep pulling
                pull();
            } else {
                terminate();
            }
        }

        /// Cleans up the switch engine and only then delivers the accumulated error or the
        /// completion, mirroring the terminal ordering of the other Streamable consumers.
        void terminate() {
            if (done) {
                return;
            }
            done = true;
            StreamableHelper.whenComplete(streamer.finish(), (_, fe) -> {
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
    }
}
