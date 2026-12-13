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

import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Action;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Subscribe implementation to unclutter the {@link Streamable} type.
 */
public record StreamableSubscribe() {

    /**
     * Consumes the source on a worker thread of the given executor service, relaying each item
     * to {@code onNext} and exactly one terminal signal to either {@code onError} or {@code onComplete}.
     * <p>
     * An upstream error and a crash from the {@code onNext} callback are routed to {@code onError};
     * a crash from the terminal callbacks themselves completes the returned stage exceptionally.
     * Once the sequence terminates or the {@code canceller} is disposed, no more callbacks are invoked.
     * @param <T> the element type of the source
     * @param me the source {@code Streamable} to consume
     * @param onNext the callback invoked with each non-null item until the sequence terminates
     * @param onError the callback invoked with the upstream error or an {@code onNext} crash
     * @param onComplete the callback invoked when the sequence ends normally
     * @param canceller the container to trigger cancellation of the sequence
     * @param executor the service that hosts the consumption loop
     * @return the new {@code CompletableFuture} that completes when the terminal callback returned
     */
    public static <T> CompletableFuture<Void> subscribe(
            @NonNull Streamable<T> me,
            @NonNull Consumer<? super T> onNext,
            @NonNull Consumer<? super Throwable> onError,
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
                                onNext.accept(Objects.requireNonNull(str.current(),
                                        "The upstream Streamable " + me.getClass() + " produced a null element!"));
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
                    throw new CancellationException("subscribe() canceled");
                }
                if (finallyCrash != null) {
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
        return future;
    }

    /**
     * A Disposable which, when disposed, removes itself from its {@code DisposableContainer}
     * and disposes the upstream; it is removed from the container automatically when the
     * upstream sequence terminates. This mirrors the behavior of the {@code Flowable}'s
     * {@code DisposableAutoReleaseSubscriber} for the pull-based {@code Streamable} world.
     */
    public static final class AutoReleaseDisposable implements Disposable, Serializable {

        @Serial
        private static final long serialVersionUID = -4612307863874449089L;

        final DisposableContainer container;
        final Disposable upstream;
        final AtomicBoolean once;

        public AutoReleaseDisposable(DisposableContainer container, Disposable upstream) {
            this.container = container;
            this.upstream = upstream;
            this.once = new AtomicBoolean();
        }

        @Override
        public void dispose() {
            if (once.compareAndSet(false, true)) {
                container.delete(this);
                upstream.dispose();
            }
        }

        @Override
        public boolean isDisposed() {
            return once.get();
        }
    }
}
