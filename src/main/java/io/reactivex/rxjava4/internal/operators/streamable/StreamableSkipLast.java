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
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.Future.State;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.StreamerCancellation;

/**
 * Holds back the last {@code count} items of the upstream {@link Streamable} and
 * relays the rest in order; the held-back tail is dropped on normal completion
 * and on errors alike.
 * @param <T> the value type
 * @param source the upstream sequence
 * @param itemCount the number of last items to skip
 */
public record StreamableSkipLast<T>(Streamable<T> source, int itemCount) implements Streamable<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        return new SkipLastStreamer<>(source.stream(cancellation), itemCount);
    }

    static final class SkipLastStreamer<T> extends AtomicInteger
    implements Streamer<T>, BiConsumer<Boolean, Throwable> {

        @Serial
        private static final long serialVersionUID = -7634409757799247162L;

        final Streamer<T> upstream;

        final int count;

        final ArrayDeque<T> deque;

        CompletableFuture<Boolean> waiter;

        T current;

        SkipLastStreamer(Streamer<T> upstream, int count) {
            this.upstream = upstream;
            this.count = count;
            this.deque = new ArrayDeque<>();
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            waiter = new CompletableFuture<>();
            drain();
            return waiter;
        }

        void drain() {
            for (;;) {
                var nextStage = upstream.next().toCompletableFuture();
                var state = nextStage.state();
                if (state == State.RUNNING) {
                    set(1);
                    nextStage.whenComplete(this);
                    if (compareAndSet(1, 0)) {
                        return;
                    }
                    state = nextStage.state();
                }

                if (state == State.SUCCESS) {
                    if (nextStage.getNow(false)) {
                        if (emitOrHold(upstream.current())) {
                            return;
                        }
                        // still holding back, try the next upstream value
                    } else {
                        waiter.complete(false);
                        return;
                    }
                } else {
                    waiter.completeExceptionally(state == State.CANCELLED ? new CancellationException() : nextStage.exceptionNow());
                    return;
                }
            }
        }

        boolean emitOrHold(T value) {
            deque.addLast(value);
            if (deque.size() > count) {
                current = deque.pollFirst();
                waiter.complete(true);
                return true;
            }
            return false;
        }

        @Override
        public void accept(Boolean t, Throwable u) {
            if (!compareAndSet(1, 2)) {
                if (u != null) {
                    waiter.completeExceptionally(u);
                } else {
                    if (t) {
                        if (emitOrHold(upstream.current())) {
                            return;
                        }
                        drain();
                    } else {
                        waiter.complete(false);
                    }
                }
            }
        }

        @Override
        public @NonNull T current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            return upstream.finish();
        }
    }
}
