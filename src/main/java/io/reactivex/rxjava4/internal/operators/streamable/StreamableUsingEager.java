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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.CompositeException;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.*;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * The eager variant of the resource-scoped {@link StreamableUsing}: the resource is
 * cleaned up before the terminal outcome of the upstream source is relayed to the
 * consumer. A cleanup failure on the completion path replaces the completion with
 * that failure; on the error path it is combined with the upstream failure; a cleanup
 * performed while finishing the stream is combined with the finish outcome.
 */
public record StreamableUsingEager<T, R>(
        Supplier<? extends R> resourceSupplier,
        Function<? super R, ? extends Streamable<? extends T>> sourceSupplier,
        Consumer<? super R> resourceCleanup
) implements Streamable<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        R resource;
        Streamable<? extends T> source;
        try {
            resource = resourceSupplier.get();
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            return StreamableError.createFailed(ex);
        }

        try {
            source = Objects.requireNonNull(sourceSupplier.apply(resource), "The sourceSupplier returned a null Streamable");
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            return new EagerUsingStreamer<>(StreamableError.createFailed(ex), resource, resourceCleanup);
        }

        return new EagerUsingStreamer<>(source.stream(cancellation), resource, resourceCleanup);
    }

    static final class EagerUsingStreamer<T, R> implements Streamer<T> {

        final Streamer<? extends T> upstream;

        final R resource;

        final Consumer<? super R> resourceCleanup;

        final AtomicBoolean disposed;

        EagerUsingStreamer(Streamer<? extends T> upstream, R resource, Consumer<? super R> resourceCleanup) {
            this.upstream = upstream;
            this.resource = resource;
            this.resourceCleanup = resourceCleanup;
            this.disposed = new AtomicBoolean();
        }

        /// Runs the cleanup exactly once, returning its failure if any.
        Throwable dispose() {
            if (disposed.compareAndSet(false, true)) {
                try {
                    resourceCleanup.accept(resource);
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    return ex;
                }
            }
            return null;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            upstream.next().whenComplete((v, e) -> {
                if (e != null) {
                    var cleanupError = dispose();
                    if (cleanupError != null) {
                        cf.completeExceptionally(new CompositeException(ExceptionHelper.unwrap(e), cleanupError));
                    } else {
                        cf.completeExceptionally(e);
                    }
                } else
                if (v) {
                    cf.complete(true);
                } else {
                    var cleanupError = dispose();
                    if (cleanupError != null) {
                        cf.completeExceptionally(cleanupError);
                    } else {
                        cf.complete(false);
                    }
                }
            });
            return cf;
        }

        @Override
        public @NonNull T current() {
            return upstream.current();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            var cleanupError = dispose();
            var cf = new CompletableFuture<Void>();
            upstream.finish().whenComplete((_, e) -> {
                var combined = ExceptionHelper.unwrapAndCombine(e, cleanupError);
                if (combined != null) {
                    cf.completeExceptionally(combined);
                } else {
                    cf.complete(null);
                }
            });
            return cf;
        }
    }
}
