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
import java.util.concurrent.atomic.AtomicBoolean;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.*;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

/**
 * Generates a sequence of items by invoking the generator callback once per downstream pull
 * with the current per-streamer state; the callback signals exactly one of
 * {@link Emitter#onNext}, {@link Emitter#onError} or {@link Emitter#onComplete} per invocation.
 * @param <T> the generated value type
 * @param <S> the type of the per-streamer state
 * @param initialState the supplier of the initial state for each streamer
 * @param generator the callback invoked with the current state and an {@code Emitter} per pull,
 *                  returning the next state
 * @param disposeState the callback invoked with the last state when the sequence terminates,
 *                     errors out or gets cancelled
 */
public record StreamableGenerate<T, S>(
        Supplier<S> initialState,
        BiFunction<S, ? super Emitter<T>, S> generator,
        Consumer<? super S> disposeState)
implements Streamable<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        S state;

        try {
            state = initialState.get();
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            return StreamableError.createFailed(ex);
        }

        var streamer = new GenerateStreamer<>(state, generator, disposeState, cancellation);
        cancellation.add(streamer);
        return streamer;
    }

    static final class GenerateStreamer<T, S> implements Streamer<T>, Disposable {

        final BiFunction<S, ? super Emitter<T>, S> generator;

        final Consumer<? super S> disposeState;

        final StreamerCancellation cancellation;

        final AtomicBoolean stateDisposed = new AtomicBoolean();

        S state;

        Throwable pendingError;

        boolean pendingComplete;

        volatile boolean terminated;

        volatile T current;

        GenerateStreamer(S state,
                BiFunction<S, ? super Emitter<T>, S> generator,
                Consumer<? super S> disposeState,
                StreamerCancellation cancellation) {
            this.state = state;
            this.generator = generator;
            this.disposeState = disposeState;
            this.cancellation = cancellation;
        }

        void disposeState() {
            if (stateDisposed.compareAndSet(false, true)) {
                S s = state;
                state = null;
                if (s != null) {
                    try {
                        disposeState.accept(s);
                    } catch (Throwable ex) {
                        Exceptions.throwIfFatal(ex);
                        RxJavaPlugins.onError(ex);
                    }
                }
            }
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();

            if (pendingError != null) {
                var ex = pendingError;
                pendingError = null;
                cf.completeExceptionally(ex);
                return cf;
            }
            if (pendingComplete) {
                pendingComplete = false;
                cf.complete(false);
                return cf;
            }
            if (stateDisposed.get() || terminated) {
                return NEXT_FALSE;
            }

            for (;;) {
                var emitter = new GenerateEmitter<>(this);
                try {
                    state = generator.apply(state, emitter);
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    disposeState();
                    cf.completeExceptionally(ex);
                    return cf;
                }
                if (emitter.terminated) {
                    terminated = true;
                    disposeState();
                    if (emitter.error != null) {
                        if (emitter.emitted) {
                            // the value of this turn is relayed first, the error follows on the next pull
                            pendingError = emitter.error;
                            cf.complete(true);
                        } else {
                            cf.completeExceptionally(emitter.error);
                        }
                        return cf;
                    }
                    if (emitter.emitted) {
                        // the value of this turn is relayed first, completion follows on the next pull
                        pendingComplete = true;
                        cf.complete(true);
                    } else {
                        cf.complete(false);
                    }
                    return cf;
                }
                if (emitter.emitted) {
                    cf.complete(true);
                    return cf;
                }
                // the callback signaled nothing, invoke it again
            }
        }

        @Override
        public @NonNull T current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            disposeState();
            return FINISHED;
        }

        @Override
        public void dispose() {
            disposeState();
        }

        @Override
        public boolean isDisposed() {
            return stateDisposed.get();
        }
    }

    static final class GenerateEmitter<T, S> implements Emitter<T> {

        final GenerateStreamer<T, S> streamer;

        boolean emitted;

        boolean terminated;

        Throwable error;

        GenerateEmitter(GenerateStreamer<T, S> streamer) {
            this.streamer = streamer;
        }

        @Override
        public void onNext(@NonNull T value) {
            if (terminated) {
                return;
            }
            if (emitted) {
                onError(new IllegalStateException("onNext already called in this generate turn"));
                return;
            }
            if (value == null) {
                onError(ExceptionHelper.createNullPointerException("onNext called with a null value."));
                return;
            }
            emitted = true;
            streamer.current = value;
        }

        @Override
        public void onError(@NonNull Throwable error) {
            if (terminated) {
                RxJavaPlugins.onError(error);
                return;
            }
            terminated = true;
            Throwable t = error;
            if (t == null) {
                t = ExceptionHelper.createNullPointerException("onError called with a null Throwable.");
            }
            this.error = t;
        }

        @Override
        public void onComplete() {
            if (terminated) {
                return;
            }
            terminated = true;
        }
    }
}
