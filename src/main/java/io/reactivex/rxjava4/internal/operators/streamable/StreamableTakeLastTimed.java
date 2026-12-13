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
 * Buffers the items of the upstream {@link Streamable} emitted within a time window before
 * the upstream completes and relays them in order; at most {@code itemCount} items are kept.
 * An error drops the buffer immediately unless {@code delayError} is set, in which case
 * the buffered items are relayed first and the error afterwards.
 * @param <T> the value type
 * @param source the upstream sequence
 * @param itemCount the maximum number of last items to relay, {@link Long#MAX_VALUE} for unbounded
 * @param time the length of the time window
 * @param unit the time unit of {@code time}
 * @param scheduler the {@code Scheduler} providing the timestamps for the observed items
 * @param delayError if {@code true}, a failing upstream lets the buffered items relay first
 */
public record StreamableTakeLastTimed<T>(
        Streamable<T> source,
        long itemCount,
        long time,
        TimeUnit unit,
        Scheduler scheduler,
        boolean delayError
) implements Streamable<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        return new TakeLastTimedStreamer<>(source.stream(cancellation), itemCount, time, unit, scheduler, delayError);
    }

    static final class TakeLastTimedStreamer<T> extends AtomicInteger
    implements Streamer<T>, BiConsumer<Boolean, Throwable> {

        @Serial
        private static final long serialVersionUID = -4802736109823475601L;

        final Streamer<T> upstream;

        final long itemCount;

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

        TakeLastTimedStreamer(Streamer<T> upstream, long itemCount, long time, TimeUnit unit,
                Scheduler scheduler, boolean delayError) {
            this.upstream = upstream;
            this.itemCount = itemCount;
            this.time = time;
            this.unit = unit;
            this.scheduler = scheduler;
            this.delayError = delayError;
            this.deque = new ArrayDeque<>();
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            waiter = new CompletableFuture<>();
            if (!deque.isEmpty()) {
                popAndServe();
            } else
            if (upstreamDone) {
                terminate();
            } else {
                drain();
            }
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
                        long now = scheduler.now(unit);
                        deque.addLast(now);
                        deque.addLast(upstream.current());
                        trim(now);
                        // the buffered items can only be known and served
                        // once the upstream completes
                    } else {
                        upstreamDone = true;
                        trim(scheduler.now(unit));
                        serveOrTerminate();
                        return;
                    }
                } else {
                    onError(state == State.CANCELLED ? new CancellationException() : nextStage.exceptionNow());
                    return;
                }
            }
        }

        void onError(Throwable e) {
            if (delayError) {
                upstreamDone = true;
                error = e;
                trim(scheduler.now(unit));
                serveOrTerminate();
            } else {
                waiter.completeExceptionally(e);
            }
        }

        void trim(long now) {
            long limit = now - time;
            boolean unbounded = itemCount == Long.MAX_VALUE;
            while (!deque.isEmpty()) {
                long ts = (Long)deque.peekFirst();
                if (ts < limit || (!unbounded && (deque.size() >> 1) > itemCount)) {
                    deque.pollFirst();
                    deque.pollFirst();
                } else {
                    break;
                }
            }
        }

        @SuppressWarnings("unchecked")
        void popAndServe() {
            deque.pollFirst();
            current = (T)deque.pollFirst();
            waiter.complete(true);
        }

        void serveOrTerminate() {
            if (!deque.isEmpty()) {
                popAndServe();
            } else {
                terminate();
            }
        }

        void terminate() {
            if (error != null) {
                waiter.completeExceptionally(error);
            } else {
                waiter.complete(false);
            }
        }

        @Override
        public void accept(Boolean t, Throwable u) {
            if (!compareAndSet(1, 2)) {
                if (u != null) {
                    onError(u);
                } else {
                    if (t) {
                        long now = scheduler.now(unit);
                        deque.addLast(now);
                        deque.addLast(upstream.current());
                        trim(now);
                        drain();
                    } else {
                        upstreamDone = true;
                        trim(scheduler.now(unit));
                        serveOrTerminate();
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
