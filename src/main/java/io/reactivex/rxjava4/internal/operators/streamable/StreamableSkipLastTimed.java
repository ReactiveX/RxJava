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
 * Holds back the items of the upstream {@link Streamable} until their timestamp is older
 * than the time window and relays them in order, dropping those still held back when the
 * upstream completes. An error drops the held-back items immediately unless
 * {@code delayError} is set, in which case the already emit-ready items are relayed first
 * and the error afterwards.
 * @param <T> the value type
 * @param source the upstream sequence
 * @param time the length of the time window
 * @param unit the time unit of {@code time}
 * @param scheduler the {@code Scheduler} providing the timestamps for the observed items
 * @param delayError if {@code true}, a failing upstream lets the emit-ready items relay first
 */
public record StreamableSkipLastTimed<T>(
        Streamable<T> source,
        long time,
        TimeUnit unit,
        Scheduler scheduler,
        boolean delayError
) implements Streamable<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        return new SkipLastTimedStreamer<>(source.stream(cancellation), time, unit, scheduler, delayError);
    }

    static final class SkipLastTimedStreamer<T> extends AtomicInteger
    implements Streamer<T>, BiConsumer<Boolean, Throwable> {

        @Serial
        private static final long serialVersionUID = 6284559031740268934L;

        final Streamer<T> upstream;

        final long time;

        final TimeUnit unit;

        final Scheduler scheduler;

        final boolean delayError;

        // alternating timestamp (Long) and value pairs
        final ArrayDeque<Object> deque;

        CompletableFuture<Boolean> waiter;

        T current;

        volatile boolean upstreamDone;

        Throwable error;

        SkipLastTimedStreamer(Streamer<T> upstream, long time, TimeUnit unit,
                Scheduler scheduler, boolean delayError) {
            this.upstream = upstream;
            this.time = time;
            this.unit = unit;
            this.scheduler = scheduler;
            this.delayError = delayError;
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
                if (pollReady()) {
                    return;
                }

                if (upstreamDone) {
                    // nothing emit-ready is left: relay the delayed error or complete
                    if (error != null) {
                        waiter.completeExceptionally(error);
                    } else {
                        waiter.complete(false);
                    }
                    return;
                }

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
                        deque.addLast(scheduler.now(unit));
                        deque.addLast(upstream.current());
                        // keep looping; the held-back head may become emit-ready
                    } else {
                        upstreamDone = true;
                        // keep looping; the still emit-ready items are served,
                        // the too young held-back tail is dropped
                    }
                } else {
                    var e = state == State.CANCELLED ? new CancellationException() : nextStage.exceptionNow();
                    if (delayError) {
                        upstreamDone = true;
                        error = e;
                        // keep looping; the already emit-ready items are served
                        // before the error is relayed
                    } else {
                        waiter.completeExceptionally(e);
                        return;
                    }
                }
            }
        }

        boolean pollReady() {
            if (!deque.isEmpty()) {
                long now = scheduler.now(unit);
                long ts = (Long)deque.peekFirst();
                if (ts <= now - time) {
                    deque.pollFirst();
                    current = cast(deque.pollFirst());
                    waiter.complete(true);
                    return true;
                }
            }
            return false;
        }

        @SuppressWarnings("unchecked")
        T cast(Object o) {
            return (T)o;
        }

        @Override
        public void accept(Boolean t, Throwable u) {
            if (!compareAndSet(1, 2)) {
                if (u != null) {
                    if (delayError) {
                        upstreamDone = true;
                        error = u;
                    } else {
                        waiter.completeExceptionally(u);
                        return;
                    }
                } else {
                    if (t) {
                        deque.addLast(scheduler.now(unit));
                        deque.addLast(upstream.current());
                    } else {
                        upstreamDone = true;
                    }
                }
                drain();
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
