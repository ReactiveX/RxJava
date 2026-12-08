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
import java.util.Collection;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future.State;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Supplier;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.ArrayListSupplier;

/**
 * Collects the upstream items into buffers of at most {@code itemCount} items each, starting a new
 * buffer every {@code skip} items and relaying those buffers one by one; buffers still open when the
 * upstream completes are relayed as well, and an empty upstream results in an empty sequence.
 * @param <T> the upstream value type
 * @param <C> the buffer collection type
 * @param source the upstream sequence
 * @param itemCount the maximum number of upstream items per buffer
 * @param skip the number of upstream items between the start of consecutive buffers
 * @param bufferSupplier the supplier that creates a fresh collection for each buffer
 */
public record StreamableBuffer<T, C extends Collection<? super T>>(
        Streamable<T> source,
        int itemCount,
        int skip,
        Supplier<? extends C> bufferSupplier
) implements Streamable<C>, HasUpstreamStreamableSource<T> {

    /**
     * Creates an exact-size buffering operator using {@link java.util.ArrayList}s.
     * @param source the upstream source
     * @param itemCount the number of items per buffer
     */
    @SuppressWarnings("unchecked")
    public StreamableBuffer(Streamable<T> source, int itemCount) {
        this(source, itemCount, itemCount, (Supplier<C>)ArrayListSupplier.asSupplier());
    }

    @Override
    public @NonNull Streamer<@NonNull C> stream(@NonNull StreamerCancellation cancellation) {
        if (skip == itemCount) {
            return new BufferStreamer<>(source.stream(cancellation), itemCount, bufferSupplier);
        }
        if (skip > itemCount) {
            return new BufferSkipStreamer<>(source.stream(cancellation), itemCount, skip, bufferSupplier);
        }
        return new BufferOverlapStreamer<>(source.stream(cancellation), itemCount, skip, bufferSupplier);
    }

    static final class BufferStreamer<T, C extends Collection<? super T>> implements Streamer<C> {

        final Streamer<T> upstream;

        final int itemCount;

        final Supplier<? extends C> bufferSupplier;

        C buffer;

        int index;

        boolean done;

        C current;

        BufferStreamer(Streamer<T> upstream, int itemCount, Supplier<? extends C> bufferSupplier) {
            this.upstream = upstream;
            this.itemCount = itemCount;
            this.bufferSupplier = bufferSupplier;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (done) {
                return NEXT_FALSE;
            }
            for (;;) {
                var stage = upstream.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == State.SUCCESS) {
                        try {
                            if (step(cf.getNow(false))) {
                                return NEXT_TRUE;
                            }
                        } catch (Throwable ex) {
                            Exceptions.throwIfFatal(ex);
                            done = true;
                            return CompletableFuture.failedFuture(ex);
                        }
                        if (done) {
                            return NEXT_FALSE;
                        }
                        continue;
                    } else
                    if (state == State.FAILED) {
                        done = true;
                        return CompletableFuture.failedFuture(cf.exceptionNow());
                    }
                }
                return stage.thenCompose(this::applyStage);
            }
        }

        boolean step(Boolean hasNext) throws Throwable {
            if (hasNext) {
                if (buffer == null) {
                    buffer = Objects.requireNonNull(bufferSupplier.get(), "The bufferSupplier returned a null buffer");
                }
                buffer.add(upstream.current());
                int i = index + 1;
                if (i == itemCount) {
                    index = 0;
                    var full = buffer;
                    buffer = null;
                    current = full;
                    return true;
                }
                index = i;
                return false;
            }
            if (buffer != null && !buffer.isEmpty()) {
                var partial = buffer;
                buffer = null;
                current = partial;
                done = true;
                return true;
            }
            done = true;
            return false;
        }

        CompletionStage<Boolean> applyStage(Boolean hasNext) {
            if (done) {
                return CompletableFuture.completedFuture(false);
            }
            boolean output;
            try {
                output = step(hasNext);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                done = true;
                return CompletableFuture.failedFuture(ex);
            }
            if (output) {
                return CompletableFuture.completedFuture(true);
            }
            if (done) {
                return CompletableFuture.completedFuture(false);
            }
            return upstream.next().thenCompose(this::applyStage);
        }

        @Override
        public @NonNull C current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            buffer = null;
            current = null;
            return upstream.finish();
        }
    }

    static final class BufferSkipStreamer<T, C extends Collection<? super T>> implements Streamer<C> {

        final Streamer<T> upstream;

        final int itemCount;

        final int skip;

        final Supplier<? extends C> bufferSupplier;

        C buffer;

        boolean done;

        C current;

        long index;

        BufferSkipStreamer(Streamer<T> upstream, int itemCount, int skip, Supplier<? extends C> bufferSupplier) {
            this.upstream = upstream;
            this.itemCount = itemCount;
            this.skip = skip;
            this.bufferSupplier = bufferSupplier;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (done) {
                return NEXT_FALSE;
            }
            for (;;) {
                var stage = upstream.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == State.SUCCESS) {
                        try {
                            if (step(cf.getNow(false))) {
                                return NEXT_TRUE;
                            }
                        } catch (Throwable ex) {
                            Exceptions.throwIfFatal(ex);
                            done = true;
                            return CompletableFuture.failedFuture(ex);
                        }
                        if (done) {
                            return NEXT_FALSE;
                        }
                        continue;
                    } else
                    if (state == State.FAILED) {
                        done = true;
                        return CompletableFuture.failedFuture(cf.exceptionNow());
                    }
                }
                return stage.thenCompose(this::applyStage);
            }
        }

        boolean step(Boolean hasNext) throws Throwable {
            if (hasNext) {
                long i = index;
                if (i++ == 0) {
                    buffer = Objects.requireNonNull(bufferSupplier.get(), "The bufferSupplier returned a null buffer");
                }

                var emitted = false;

                if (buffer != null) {
                    buffer.add(upstream.current());
                    if (i == itemCount) {
                        var full = buffer;
                        buffer = null;
                        current = full;
                        emitted = true;
                    }
                }

                if (i == skip) {
                    i = 0;
                }
                index = i;

                return emitted;
            }
            if (buffer != null && !buffer.isEmpty()) {
                var partial = buffer;
                buffer = null;
                current = partial;
                done = true;
                return true;
            }
            done = true;
            return false;
        }

        CompletionStage<Boolean> applyStage(Boolean hasNext) {
            if (done) {
                return CompletableFuture.completedFuture(false);
            }
            boolean output;
            try {
                output = step(hasNext);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                done = true;
                return CompletableFuture.failedFuture(ex);
            }
            if (output) {
                return CompletableFuture.completedFuture(true);
            }
            if (done) {
                return CompletableFuture.completedFuture(false);
            }
            return upstream.next().thenCompose(this::applyStage);
        }

        @Override
        public @NonNull C current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            buffer = null;
            current = null;
            return upstream.finish();
        }
    }

    static final class BufferOverlapStreamer<T, C extends Collection<? super T>> implements Streamer<C> {

        final Streamer<T> upstream;

        final int itemCount;

        final int skip;

        final Supplier<? extends C> bufferSupplier;

        final ArrayDeque<C> buffers = new ArrayDeque<>();

        boolean upstreamDone;

        boolean done;

        C current;

        long index;

        int emitCountdown;

        BufferOverlapStreamer(Streamer<T> upstream, int itemCount, int skip, Supplier<? extends C> bufferSupplier) {
            this.upstream = upstream;
            this.itemCount = itemCount;
            this.skip = skip;
            this.bufferSupplier = bufferSupplier;
            this.emitCountdown = itemCount;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (done) {
                return NEXT_FALSE;
            }
            if (upstreamDone) {
                var b = buffers.poll();
                if (b != null) {
                    current = b;
                    done = buffers.isEmpty();
                    return NEXT_TRUE;
                }
                done = true;
                return NEXT_FALSE;
            }
            for (;;) {
                var stage = upstream.next();
                if (stage instanceof CompletableFuture<Boolean> cf) {
                    var state = cf.state();
                    if (state == State.SUCCESS) {
                        try {
                            if (step(cf.getNow(false))) {
                                return NEXT_TRUE;
                            }
                        } catch (Throwable ex) {
                            Exceptions.throwIfFatal(ex);
                            done = true;
                            return CompletableFuture.failedFuture(ex);
                        }
                        if (done) {
                            return NEXT_FALSE;
                        }
                        continue;
                    } else
                    if (state == State.FAILED) {
                        done = true;
                        return CompletableFuture.failedFuture(cf.exceptionNow());
                    }
                }
                return stage.thenCompose(this::applyStage);
            }
        }

        boolean step(Boolean hasNext) throws Throwable {
            if (hasNext) {
                long i = index;
                if (i++ == 0) {
                    buffers.offer(Objects.requireNonNull(bufferSupplier.get(), "The bufferSupplier returned a null buffer"));
                }

                var item = upstream.current();
                var emitted = false;

                if (--emitCountdown == 0) {
                    emitCountdown = skip;
                    var b = buffers.poll();
                    b.add(item);
                    current = b;
                    emitted = true;
                }

                for (C b0 : buffers) {
                    b0.add(item);
                }

                if (i == skip) {
                    i = 0;
                }
                index = i;

                return emitted;
            }
            upstreamDone = true;
            var b = buffers.poll();
            if (b != null) {
                current = b;
                done = buffers.isEmpty();
                return true;
            }
            done = true;
            return false;
        }

        CompletionStage<Boolean> applyStage(Boolean hasNext) {
            if (done) {
                return CompletableFuture.completedFuture(false);
            }
            boolean output;
            try {
                output = step(hasNext);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                done = true;
                return CompletableFuture.failedFuture(ex);
            }
            if (output) {
                return CompletableFuture.completedFuture(true);
            }
            if (done) {
                return CompletableFuture.completedFuture(false);
            }
            return upstream.next().thenCompose(this::applyStage);
        }

        @Override
        public @NonNull C current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            buffers.clear();
            current = null;
            return upstream.finish();
        }
    }
}
