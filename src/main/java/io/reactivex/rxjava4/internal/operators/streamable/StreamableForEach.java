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

import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.*;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

/**
 * ForEach implementation to unclutter the {@link Streamable} type.
 */
public record StreamableForEach() {

    public static <T> CompletionStageDisposable<Void> forEach(
            @NonNull Streamable<T> me,
            @NonNull Consumer<? super T> consumer,
            @NonNull DisposableStreamerCancellation canceller,
            @NonNull ExecutorService executor) {
        var future = CompletableFuture.<Void>supplyAsync(() -> {
            Throwable finallyCrash = null;
            var str = me.stream(canceller);
            // A source failure relayed after dispose() retired the pull stage: the
            // retirement winning the race must not lose the failure the source settled with.
            // The relay records it here before checking pullLoopDone, and this loop sets
            // pullLoopDone before reading it, so exactly one of them reports it.
            var pullFailure = new AtomicReference<Throwable>();
            var pullFailureReported = new AtomicBoolean();
            var pullLoopDone = new AtomicBoolean();
            try {
                try {
                    // Every pull is armed with a canceller-owned retirement: a disposal that
                    // arrives while the loop is parked on the pull settles the await even when
                    // the source never settles its pulls itself (one parked on a gate only its
                    // own finish() releases), letting the loop run its finish sequence.
                    var pullTarget = new AtomicReference<CompletableFuture<Boolean>>();
                    var pullRetire = Disposable.fromRunnable(() -> {
                        var parked = pullTarget.get();
                        if (parked != null) {
                            parked.cancel(true);
                        }
                    });
                    var registered = canceller.add(pullRetire);
                    try {
                        while (!canceller.isDisposed()) {
                            pullFailure.set(null);
                            var ownPull = new CompletableFuture<Boolean>();
                            var pull = str.next();
                            pull.whenComplete((v, e) -> {
                                if (e != null) {
                                    if (!ownPull.completeExceptionally(e)) {
                                        // dispose() retired the pull first; remember the
                                        // failure so it is not lost (see the catch below)
                                        pullFailure.compareAndSet(null, e);
                                        var failure = ExceptionHelper.unwrap(e);
                                        if (pullLoopDone.get()
                                                && !(failure instanceof CancellationException)
                                                && !(failure instanceof InterruptedException)
                                                && pullFailureReported.compareAndSet(false, true)) {
                                            RxJavaPlugins.onError(failure);
                                        }
                                    }
                                } else {
                                    ownPull.complete(v);
                                }
                            });
                            pullTarget.set(ownPull);
                            if (registered && canceller.isDisposed()) {
                                // the disposal happened before the pull could be armed for it
                                ownPull.cancel(true);
                            }
                            if (!ownPull.join()) {
                                break;
                            }
                            // System.out.println("Received " + str.current());
                            consumer.accept(Objects.requireNonNull(str.current(), "The upstream Streamable " + me.getClass() + " produced a null element!"));
                        }
                    } finally {
                        if (registered) {
                            canceller.delete(pullRetire);
                        }
                    }
                } finally {
                    try {
                        str.awaitFinish();
                    } catch (Throwable ex) {
                        Exceptions.throwIfFatal(ex);
                        finallyCrash = ex;
                    }
                }
            } catch (Throwable crash) {
                Exceptions.throwIfFatal(crash);
                finallyCrash = ExceptionHelper.unwrapAndCombine(crash, finallyCrash);
                pullLoopDone.set(true);
                var sourceFailure = pullFailure.get();
                if (sourceFailure != null && finallyCrash instanceof CancellationException
                        && pullFailureReported.compareAndSet(false, true)) {
                    // retireParkedPull() cancelled the pull stage before the relay could
                    // deliver the source failure; report the source failure instead,
                    // unless the relay already reported it after this loop finished
                    finallyCrash = ExceptionHelper.unwrapAndCombine(sourceFailure, finallyCrash);
                }
            }
            if (canceller.isDisposed()) {
                // The loop exited because the canceller was disposed before a
                // pull could be armed (or between iterations): a source failure settled
                // along the way is reported as undeliverable, cancellation
                // interruptions are expected, and the stage itself was cancelled already.
                if (finallyCrash != null && !(finallyCrash instanceof InterruptedException)
                        && !(finallyCrash instanceof CancellationException)) {
                    RxJavaPlugins.onError(finallyCrash);
                }
                throw new CancellationException("forEach() canceled");
            }
            if (finallyCrash != null) {
                throw ExceptionHelper.wrapOrThrow(finallyCrash);
            }
            return null;
        }, executor);
        canceller.add(Disposable.fromFuture(future));
        return new CompletionStageDisposable<>(future, canceller);
    }

    public static <T> CompletionStageDisposable<Void> forEach(
            @NonNull Streamable<T> me,
            @NonNull BiConsumer<? super T, ? super Disposable> consumer,
            @NonNull DisposableStreamerCancellation canceller,
            @NonNull ExecutorService executor) {
        var future = CompletableFuture.<Void>supplyAsync(() -> {
            var str = me.stream(canceller);
            Throwable finallyCrash = null;
            // A source failure relayed after dispose() retired the pull stage: the
            // retirement winning the race must not lose the failure the source settled with.
            // The relay records it here before checking pullLoopDone, and this loop sets
            // pullLoopDone before reading it, so exactly one of them reports it.
            var pullFailure = new AtomicReference<Throwable>();
            var pullFailureReported = new AtomicBoolean();
            var pullLoopDone = new AtomicBoolean();
            try {
                try {
                    // Every pull is armed with a canceller-owned retirement: a disposal that
                    // arrives while the loop is parked on the pull settles the await even when
                    // the source never settles its pulls itself (one parked on a gate only its
                    // own finish() releases), letting the loop run its finish sequence.
                    var pullTarget = new AtomicReference<CompletableFuture<Boolean>>();
                    var pullRetire = Disposable.fromRunnable(() -> {
                        var parked = pullTarget.get();
                        if (parked != null) {
                            parked.cancel(true);
                        }
                    });
                    var registered = canceller.add(pullRetire);
                    try {
                        var stopper = Disposable.empty();
                        while (!canceller.isDisposed() && !stopper.isDisposed()) {
                            pullFailure.set(null);
                            var ownPull = new CompletableFuture<Boolean>();
                            var pull = str.next();
                            pull.whenComplete((v, e) -> {
                                if (e != null) {
                                    if (!ownPull.completeExceptionally(e)) {
                                        // dispose() retired the pull first; remember the
                                        // failure so it is not lost (see the catch below)
                                        pullFailure.compareAndSet(null, e);
                                        var failure = ExceptionHelper.unwrap(e);
                                        if (pullLoopDone.get()
                                                && !(failure instanceof CancellationException)
                                                && !(failure instanceof InterruptedException)
                                                && pullFailureReported.compareAndSet(false, true)) {
                                            RxJavaPlugins.onError(failure);
                                        }
                                    }
                                } else {
                                    ownPull.complete(v);
                                }
                            });
                            pullTarget.set(ownPull);
                            if (registered && canceller.isDisposed()) {
                                // the disposal happened before the pull could be armed for it
                                ownPull.cancel(true);
                            }
                            if (!ownPull.join()) {
                                break;
                            }
                            // System.out.println("Received " + str.current());
                            var v = Objects.requireNonNull(str.current(), "The upstream Streamable " + me.getClass() + " produced a null element!");
                            consumer.accept(v, stopper);
                        }
                    } finally {
                        if (registered) {
                            canceller.delete(pullRetire);
                        }
                    }
                } finally {
                    try {
                        str.awaitFinish();
                    } catch (Throwable ex) {
                        Exceptions.throwIfFatal(ex);
                        finallyCrash = ex;
                    }
                }
            } catch (final Throwable crash) {
                Exceptions.throwIfFatal(crash);
                finallyCrash = ExceptionHelper.unwrapAndCombine(crash, finallyCrash);
                pullLoopDone.set(true);
                var sourceFailure = pullFailure.get();
                if (sourceFailure != null && finallyCrash instanceof CancellationException
                        && pullFailureReported.compareAndSet(false, true)) {
                    // retireParkedPull() cancelled the pull stage before the relay could
                    // deliver the source failure; report the source failure instead,
                    // unless the relay already reported it after this loop finished
                    finallyCrash = ExceptionHelper.unwrapAndCombine(sourceFailure, finallyCrash);
                }
            }
            if (canceller.isDisposed()) {
                // The loop exited because the canceller was disposed before a
                // pull could be armed (or between iterations): a source failure settled
                // along the way is reported as undeliverable, cancellation
                // interruptions are expected, and the stage itself was cancelled already.
                if (finallyCrash != null && !(finallyCrash instanceof InterruptedException)
                        && !(finallyCrash instanceof CancellationException)) {
                    RxJavaPlugins.onError(finallyCrash);
                }
                throw new CancellationException("forEach() canceled");
            }
            if (finallyCrash != null) {
                throw ExceptionHelper.wrapOrThrow(finallyCrash);
            }
            return null;
        }, executor);
        canceller.add(Disposable.fromFuture(future));
        return new CompletionStageDisposable<>(future, canceller);
    }

    public static <T> CompletionStage<Void> forEach(
            Streamable<T> me, StreamSink<? super T> consumer, ExecutorService executor) {
        var cf = new CompletableFuture<Void>();
        CompletableFuture.runAsync(() -> {
            Throwable error = null;
            var cancellation = consumer.cancellation();
            var streamer = me.stream(cancellation);
            try {
                try {
                    while (!cancellation.isDisposed()) {
                        if (streamer.awaitNext()) {
                            Streamer.awaitBoolean(consumer.next(streamer.current()));
                        } else {
                            break;
                        }
                    }
                } finally {
                    try {
                        streamer.awaitFinish();
                    } catch (Throwable ex) {
                        Exceptions.throwIfFatal(ex);
                        error = ExceptionHelper.unwrap(ex);
                    }
                }
            } catch (Throwable crash) {
                Exceptions.throwIfFatal(crash);
                crash = ExceptionHelper.unwrap(crash);
                if (error != null) {
                    crash.addSuppressed(error);
                }
                error = crash;
            }
            try {
                Streamer.awaitVoid(consumer.finish(error));
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                if (error != null) {
                    ex.addSuppressed(error);
                }
                cf.completeExceptionally(ex);
                return;
            }
            cf.complete(null);
        }, executor);
        return cf;
    }
}
