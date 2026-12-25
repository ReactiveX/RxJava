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

import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import io.reactivex.rxjava4.annotations.*;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Action;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.internal.functions.Functions;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

public record StreamableBlocking() {

    /**
     * Consumes the first item and finishes the {@link Streamable},
     * throwing {@link NoSuchElementException} if the source is empty and {@code defaultItem} is {@code null}.
     * @param <T> the element type
     * @param source the source {@code Streamable}
     * @param defaultItem if not null and the source is empty, this value will be returned
     * @param cancellation the external cancellation manager
     * @return the first item
     * @throws RuntimeException if the source signals an unchecked exception
     * @throws CompletionException if the source signals a checked exception
     */
    @CheckReturnValue
    @NonNull
    public static <T> T blockingFirst(@NonNull Streamable<T> source,
            @Nullable T defaultItem, @NonNull StreamerCancellation cancellation) {
        var streamer = source.stream(cancellation);
        Throwable nextException = null;
        Throwable finishException = null;
        T result = null;
        try {
            // The pull is armed with a canceller-owned retirement: a disposal that arrives
            // while this method is parked on the pull settles the await even when the source
            // never settles its pulls itself (one parked on a gate only its own finish()
            // releases), letting this method run its finish sequence.
            var ownPull = new CompletableFuture<Boolean>();
            var pullTarget = new AtomicReference<CompletableFuture<Boolean>>();
            var pullRetire = Disposable.fromRunnable(() -> {
                var parked = pullTarget.get();
                if (parked != null) {
                    parked.cancel(true);
                }
            });
            var registered = cancellation.add(pullRetire);
            try {
                var pull = streamer.next();
                pull.whenComplete((v, e) -> {
                    if (e != null) {
                        ownPull.completeExceptionally(e);
                    } else {
                        ownPull.complete(v);
                    }
                });
                pullTarget.set(ownPull);
                if (registered && cancellation.isDisposed()) {
                    // the disposal happened before the pull could be armed for it
                    ownPull.cancel(true);
                }
                if (ownPull.join()) {
                    result = streamer.current();
                }
            } finally {
                if (registered) {
                    cancellation.delete(pullRetire);
                }
            }
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            nextException = ex;
        }
        try {
            streamer.awaitFinish();
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            finishException = ex;
        }

        if (nextException != null || finishException != null) {
            throw ExceptionHelper.wrapOrThrow(ExceptionHelper.unwrapAndCombine(nextException, finishException));
        }
        if (result == null) {
            if (defaultItem != null) {
                return defaultItem;
            }
            throw new NoSuchElementException();
        }
        return result;
    }

    /**
     * Consumes all upstream items and returns the very last or throws
     * a {@link NoSuchElementException} if {@code defaultItem} is also {@code null}.
     * @param <T> the element type
     * @param source the source sequence
     * @param defaultItem if not null, item to return if the source is empty
     * @param cancellation the external cancellation manager
     * @return the very last value
     * @throws RuntimeException if the source signals an unchecked exception
     * @throws CompletionException if the source signals a checked exception
     */
    public static <T> T blockingLast(Streamable<T> source, T defaultItem, StreamerCancellation cancellation) {
        var streamer = source.stream(cancellation);
        Throwable nextException = null;
        Throwable finishException = null;
        T result = null;
        try {
            // Every pull is armed with a canceller-owned retirement: a disposal that arrives
            // while this method is parked on the pull settles the await even when the source
            // never settles its pulls itself (one parked on a gate only its own finish()
            // releases), letting this method run its finish sequence.
            var pullTarget = new AtomicReference<CompletableFuture<Boolean>>();
            var pullRetire = Disposable.fromRunnable(() -> {
                var parked = pullTarget.get();
                if (parked != null) {
                    parked.cancel(true);
                }
            });
            var registered = cancellation.add(pullRetire);
            try {
                while (true) {
                    var ownPull = new CompletableFuture<Boolean>();
                    var pull = streamer.next();
                    pull.whenComplete((v, e) -> {
                        if (e != null) {
                            ownPull.completeExceptionally(e);
                        } else {
                            ownPull.complete(v);
                        }
                    });
                    pullTarget.set(ownPull);
                    if (registered && cancellation.isDisposed()) {
                        // the disposal happened before the pull could be armed for it
                        ownPull.cancel(true);
                    }
                    if (!ownPull.join()) {
                        break;
                    }
                    result = streamer.current();
                }
            } finally {
                if (registered) {
                    cancellation.delete(pullRetire);
                }
            }
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            nextException = ex;
        }
        try {
            streamer.awaitFinish();
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            finishException = ex;
        }

        if (nextException != null || finishException != null) {
            throw ExceptionHelper.wrapOrThrow(ExceptionHelper.unwrapAndCombine(nextException, finishException));
        }
        if (result == null) {
            if (defaultItem != null) {
                return defaultItem;
            }
            throw new NoSuchElementException();
        }
        return result;
    }

    /**
     * Consumes the source on the current thread and rethrows any upstream error to the caller,
     * mirroring the no-argument {@code Flowable.blockingSubscribe}.
     * @param <T> the element type of the source
     * @param source the source {@code Streamable} to consume
     * @throws RuntimeException if the source signals an unchecked exception
     * @throws CompletionException if the source signals a checked exception
     */
    public static <T> void blockingSubscribe(@NonNull Streamable<T> source) {
        var error = new AtomicReference<Throwable>();
        blockingSubscribe(source, Functions.emptyConsumer(), error::set, Functions.EMPTY_ACTION);
        var crash = error.get();
        if (crash != null) {
            throw ExceptionHelper.wrapOrThrow(crash);
        }
    }

    /**
     * Consumes the source on the current thread, relaying each item to {@code onNext}; an
     * upstream error is routed to the global {@code RxJavaPlugins.onError} handler because
     * no {@code onError} callback was provided, mirroring the one-argument
     * {@code Flowable.blockingSubscribe}.
     * @param <T> the element type of the source
     * @param source the source {@code Streamable} to consume
     * @param onNext the callback invoked with each non-null item until the sequence terminates
     */
    public static <T> void blockingSubscribe(@NonNull Streamable<T> source, @NonNull Consumer<? super T> onNext) {
        blockingSubscribe(source, onNext, Functions.ON_ERROR_MISSING, Functions.EMPTY_ACTION);
    }

    /**
     * Consumes the source on the current thread, relaying each item to {@code onNext} and exactly
     * one terminal signal to either {@code onError} or {@code onComplete}, mirroring
     * {@code FlowableBlockingSubscribe} over a {@code LambdaSubscriber}.
     * <p>
     * An upstream error and a crash from the {@code onNext} callback are routed to {@code onError};
     * a crash of the {@code onError} or {@code onComplete} callback itself propagates to the caller
     * of this method with the original error attached as suppressed when present. Once the sequence
     * terminates, no more callbacks are invoked.
     * @param <T> the element type of the source
     * @param source the source {@code Streamable} to consume
     * @param onNext the callback invoked with each non-null item until the sequence terminates
     * @param onError the callback invoked with the upstream error or an {@code onNext} crash
     * @param onComplete the callback invoked when the sequence ends normally
     */
    public static <T> void blockingSubscribe(@NonNull Streamable<T> source,
            @NonNull Consumer<? super T> onNext, @NonNull Consumer<? super Throwable> onError) {
        blockingSubscribe(source, onNext, onError, Functions.EMPTY_ACTION);
    }

    /**
     * Consumes the source on the current thread, relaying each item to {@code onNext} and exactly
     * one terminal signal to either {@code onError} or {@code onComplete}, mirroring
     * {@code FlowableBlockingSubscribe} over a {@code LambdaSubscriber}.
     * <p>
     * An upstream error and a crash from the {@code onNext} callback are routed to {@code onError};
     * a crash of the {@code onError} or {@code onComplete} callback itself propagates to the caller
     * of this method with the original error attached as suppressed when present. Once the sequence
     * terminates, no more callbacks are invoked.
     * @param <T> the element type of the source
     * @param source the source {@code Streamable} to consume
     * @param onNext the callback invoked with each non-null item until the sequence terminates
     * @param onError the callback invoked with the upstream error or an {@code onNext} crash
     * @param onComplete the callback invoked when the sequence ends normally
     */
    public static <T> void blockingSubscribe(@NonNull Streamable<T> source,
            @NonNull Consumer<? super T> onNext, @NonNull Consumer<? super Throwable> onError,
            @NonNull Action onComplete) {
        var canceller = new CompositeDisposable();
        var streamer = source.stream(canceller);
        Throwable finallyCrash = null;
        try {
            try {
                while (!canceller.isDisposed()) {
                    if (streamer.awaitNext()) {
                        onNext.accept(Objects.requireNonNull(streamer.current(),
                                "The upstream Streamable " + source.getClass() + " produced a null element!"));
                    } else {
                        break;
                    }
                }
            } finally {
                try {
                    streamer.awaitFinish();
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    finallyCrash = ex;
                }
            }
        } catch (Throwable crash) {
            Exceptions.throwIfFatal(crash);
            finallyCrash = ExceptionHelper.unwrapAndCombine(crash, finallyCrash);
        }
        if (finallyCrash != null) {
            try {
                onError.accept(finallyCrash);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                ex.addSuppressed(finallyCrash);
                throw ExceptionHelper.wrapOrThrow(ex);
            }
        } else {
            try {
                onComplete.run();
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                throw ExceptionHelper.wrapOrThrow(ex);
            }
        }
    }

    /**
     * Consumes the source on the current thread and relays the sequence directly into the given
     * {@link Flow.Subscriber}: its {@code onSubscribe} receives a {@link Flow.Subscription} whose
     * {@code cancel()} stops the pull loop, items are handed over one-by-one and exactly one
     * terminal signal is relayed, mirroring the subscriber-based {@code Flowable.blockingSubscribe}
     * where the subscriber is driven on the calling thread.
     * <p>
     * An upstream error is relayed via {@code onError}; a crash of the {@code onNext} relay
     * propagates to the caller of this method (after the upstream has been finished) instead of
     * being routed to {@code onError}, just like the queue-drain loop of
     * {@code FlowableBlockingSubscribe}.
     * @param <T> the element type of the source
     * @param source the source {@code Streamable} to consume
     * @param subscriber the subscriber to relay the sequence into
     */
    public static <T> void blockingSubscribe(@NonNull Streamable<T> source,
            @NonNull Flow.Subscriber<? super T> subscriber) {
        var canceller = new CompositeDisposable();
        var streamer = source.stream(canceller);
        try {
            subscriber.onSubscribe(new CancellationSubscription(canceller));
        } catch (Throwable crash) {
            Exceptions.throwIfFatal(crash);
            try {
                streamer.awaitFinish();
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                crash.addSuppressed(ex);
            }
            throw ExceptionHelper.wrapOrThrow(crash);
        }
        Throwable finishCrash = null;
        Throwable relayCrash = null;
        try {
            try {
                // Every pull is armed with a canceller-owned retirement: a cancel() that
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
                        var ownPull = new CompletableFuture<Boolean>();
                        var pull = streamer.next();
                        pull.whenComplete((v, e) -> {
                            if (e != null) {
                                ownPull.completeExceptionally(e);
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
                        try {
                            subscriber.onNext(Objects.requireNonNull(streamer.current(),
                                    "The upstream Streamable " + source.getClass() + " produced a null element!"));
                        } catch (Throwable crash) {
                            Exceptions.throwIfFatal(crash);
                            relayCrash = ExceptionHelper.unwrap(crash);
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
                    streamer.awaitFinish();
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    finishCrash = ex;
                }
            }
        } catch (Throwable crash) {
            Exceptions.throwIfFatal(crash);
            finishCrash = ExceptionHelper.unwrapAndCombine(crash, finishCrash);
        }
        if (canceller.isDisposed()) {
            return;
        }
        if (relayCrash != null) {
            if (finishCrash != null) {
                relayCrash.addSuppressed(finishCrash);
            }
            throw ExceptionHelper.wrapOrThrow(relayCrash);
        }
        if (finishCrash != null) {
            subscriber.onError(finishCrash);
        } else {
            subscriber.onComplete();
        }
    }

    /**
     * A {@link Flow.Subscription} view over a disposable canceller: {@code cancel()} disposes it,
     * {@code request()} is a no-op because the pull model hands over one item per
     * {@code Streamer#next()} call, making demand implicit.
     */
    static final class CancellationSubscription implements Flow.Subscription {
        final CompositeDisposable canceller;

        CancellationSubscription(CompositeDisposable canceller) {
            this.canceller = canceller;
        }

        @Override
        public void request(long n) {
            // The pull model hands over one item per awaitNext(); demand is implicit.
        }

        @Override
        public void cancel() {
            canceller.dispose();
        }
    }
}
