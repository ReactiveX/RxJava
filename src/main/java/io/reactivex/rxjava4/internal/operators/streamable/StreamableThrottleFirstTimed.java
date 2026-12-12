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
import java.util.concurrent.*;
import java.util.concurrent.Future.State;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.Scheduler.Worker;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

/**
 * Emits the first item produced by the upstream {@link Streamable} within each
 * fixed time window on the specified {@link Scheduler}, dropping the rest.
 * @param <T> the value type
 * @param source the upstream sequence
 * @param time the window duration
 * @param unit the time unit of {@code time}
 * @param scheduler the {@code Scheduler} on which the periodic window boundaries occur
 */
public record StreamableThrottleFirstTimed<T>(
        Streamable<T> source,
        long time,
        TimeUnit unit,
        Scheduler scheduler
) implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var worker = scheduler.createWorker();
        cancellation.add(worker);
        var streamer = new ThrottleFirstTimedStreamer<>(source.stream(cancellation), worker, cancellation);
        worker.schedulePeriodically(streamer, time, time, unit);
        return streamer;
    }

    static final class ThrottleFirstTimedStreamer<T> extends AtomicInteger
    implements Streamer<T>, BiConsumer<Boolean, Throwable>, Runnable {

        @Serial
        private static final long serialVersionUID = -5818209539393256945L;

        final Streamer<T> upstream;

        final Worker worker;

        final StreamerCancellation cancellation;

        volatile boolean gate;

        CompletableFuture<Boolean> waiter;

        ThrottleFirstTimedStreamer(Streamer<T> upstream, Worker worker, StreamerCancellation cancellation) {
            this.upstream = upstream;
            this.worker = worker;
            this.cancellation = cancellation;
            this.gate = true;
        }

        @Override
        public void run() {
            gate = true;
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
                        if (gate) {
                            gate = false;
                            waiter.complete(true);
                            return;
                        }
                        // window closed, drop the value, try the next upstream one
                    } else {
                        waiter.complete(false);
                        return;
                    }
                } else {
                    waiter.completeExceptionally(nextStage.exceptionNow());
                    return;
                }
            }
        }

        @Override
        public void accept(Boolean t, Throwable u) {
            if (!compareAndSet(1, 2)) {
                if (u != null) {
                    waiter.completeExceptionally(u);
                } else {
                    if (t) {
                        if (gate) {
                            gate = false;
                            waiter.complete(true);
                        } else {
                            drain();
                        }
                    } else {
                        waiter.complete(false);
                    }
                }
            }
        }

        @Override
        public @NonNull T current() {
            return upstream.current();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            cancellation.delete(worker);
            worker.dispose();
            return upstream.finish();
        }
    }
}
