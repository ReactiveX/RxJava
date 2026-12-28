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
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.annotations.Nullable;
import io.reactivex.rxjava4.core.CompletionStageDisposable;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.DisposableStreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Action;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.functions.Predicate;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

/**
 * ForEachWhile implementation to unclutter the {@link Streamable} type.
 */
public record StreamableForEachWhile() {

    /**
     * Consumes the source on a worker thread of the given executor service and tests each item
     * with the given predicate; the first item that fails the predicate ends the consumption.
     * <p>
     * An upstream error and a crash from the {@code onNext} predicate are routed to {@code onError}
     * if it was provided, otherwise they complete the returned stage exceptionally. Exactly one of
     * the terminal callbacks is invoked, unless the sequence was cancelled. A crash from the
     * terminal callbacks themselves completes the returned stage exceptionally.
     * @param <T> the element type of the source
     * @param me the source {@code Streamable} to consume
     * @param onNext the predicate invoked with each non-null item until the sequence terminates
     *               or the predicate returns {@code false}
     * @param onError the callback invoked with the upstream error or an {@code onNext} crash,
     *                may be {@code null} to complete the returned stage exceptionally instead
     * @param onComplete the callback invoked when the sequence ends normally or {@code onNext}
     *                   returned {@code false}
     * @param canceller the container to trigger cancellation of the sequence
     * @param executor the service that hosts the consumption loop
     * @return the new {@code CompletionStageDisposable} that completes when the terminal callback returned
     */
    public static <T> CompletionStageDisposable<Void> forEachWhile(
            @NonNull Streamable<T> me,
            @NonNull Predicate<? super T> onNext,
            @Nullable Consumer<? super Throwable> onError,
            @NonNull Action onComplete,
            @NonNull DisposableStreamerCancellation canceller,
            @NonNull ExecutorService executor) {
        var future = CompletableFuture.runAsync(() -> {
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
                    var str = me.stream(canceller);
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
                                var v = Objects.requireNonNull(str.current(),
                                        "The upstream Streamable " + me.getClass() + " produced a null element!");
                                if (!onNext.test(v)) {
                                    break;
                                }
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
                    // A source failure settled along the cancelled path is reported as
                    // undeliverable; cancellation interruptions are expected and the
                    // stage itself was cancelled already.
                    if (finallyCrash != null && !(finallyCrash instanceof InterruptedException)
                            && !(finallyCrash instanceof CancellationException)) {
                        RxJavaPlugins.onError(finallyCrash);
                    }
                    throw new CancellationException("forEachWhile() canceled");
                }
                if (finallyCrash != null) {
                    if (onError == null) {
                        throw ExceptionHelper.wrapOrThrow(finallyCrash);
                    }
                    onError.accept(finallyCrash);
                } else {
                    onComplete.run();
                }
            // Unchecked crashes propagate as is, checked ones are wrapped; either way
            // the future completes exceptionally when a terminal callback crashed
            // or a fatal error escaped the consumption loop.
            } catch (Throwable crash) {
                throw ExceptionHelper.wrapOrThrow(crash);
            }
        }, executor);
        canceller.add(Disposable.fromFuture(future));
        return new CompletionStageDisposable<>(future, canceller);
    }
}
