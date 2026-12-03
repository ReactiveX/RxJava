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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future.State;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

/**
 * Collects the upstream items into fixed-size lists of {@code itemCount} items each and
 * relays those lists one by one; a final, possibly smaller list is relayed when the
 * upstream completes with items left over, and an empty upstream results in an
 * empty sequence.
 * @param <T> the upstream value type
 */
public record StreamableBuffer<T>(
        Streamable<T> source,
        int itemCount
) implements Streamable<List<T>>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull List<@NonNull T>> stream(@NonNull StreamerCancellation cancellation) {
        return new BufferStreamer<>(source.stream(cancellation), itemCount);
    }

    static final class BufferStreamer<T> implements Streamer<List<T>> {

        final Streamer<T> upstream;

        final int itemCount;

        List<T> buffer;

        boolean done;

        List<T> current;

        BufferStreamer(Streamer<T> upstream, int itemCount) {
            this.upstream = upstream;
            this.itemCount = itemCount;
            this.buffer = new ArrayList<>(Math.min(itemCount, 32));
            this.current = this.buffer;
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

        boolean step(Boolean hasNext) {
            if (hasNext) {
                buffer.add(upstream.current());
                if (buffer.size() == itemCount) {
                    var full = buffer;
                    buffer = new ArrayList<>(Math.min(itemCount, 32));
                    current = full;
                    return true;
                }
                return false;
            }
            if (!buffer.isEmpty()) {
                var partial = buffer;
                buffer = new ArrayList<>(0);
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
        public @NonNull List<T> current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            buffer = null;
            return upstream.finish();
        }
    }
}
