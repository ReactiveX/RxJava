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

public record StreamableSkipTimed<T>(
        Streamable<T> source,
        long time,
        TimeUnit unit,
        Scheduler scheduler
) implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var worker = scheduler.createWorker();
        cancellation.add(worker);
        var streamer = new SkipTimedStreamer<>(source.stream(cancellation), worker, cancellation);
        worker.schedule(streamer, time, unit);
        return streamer;
    }

    static final class SkipTimedStreamer<T> extends AtomicInteger
    implements Streamer<T>, BiConsumer<Boolean, Throwable>, Runnable {

        @Serial
        private static final long serialVersionUID = -3966039402546148787L;

        final Streamer<T> upstream;

        final Worker worker;

        final StreamerCancellation cancellation;

        volatile boolean gate;

        CompletableFuture<Boolean> waiter;

        SkipTimedStreamer(Streamer<T> upstream, Worker worker, StreamerCancellation cancellation) {
            this.upstream = upstream;
            this.worker = worker;
            this.cancellation = cancellation;
        }

        @Override
        public void run() {
            gate = true;
            cancellation.delete(worker);
            worker.dispose();
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (gate) {
                return upstream.next();
            }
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
                            waiter.complete(true);
                            return;
                        }
                        // still skipping, try the next upstream value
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

        @Override
        public void accept(Boolean t, Throwable u) {
            if (!compareAndSet(1, 2)) {
                if (u != null) {
                    waiter.completeExceptionally(u);
                } else {
                    if (t) {
                        if (gate) {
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
