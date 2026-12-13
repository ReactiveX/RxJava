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
            try {
                try {
                    var str = me.stream(canceller);
                    try {
                        while (!canceller.isDisposed()) {
                            if (str.awaitNext()) {
                                var v = Objects.requireNonNull(str.current(),
                                        "The upstream Streamable " + me.getClass() + " produced a null element!");
                                if (!onNext.test(v)) {
                                    break;
                                }
                            } else {
                                break;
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
                }
                if (canceller.isDisposed()) {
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
