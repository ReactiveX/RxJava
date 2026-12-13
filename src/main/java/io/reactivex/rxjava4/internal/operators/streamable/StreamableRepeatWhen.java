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
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Repeats the upstream as long as the {@code Streamable} the handler returns
 * for the per-subscription notification sequence signals a trigger: each successful
 * upstream completion is offered to the handler's notification sequence (carrying
 * the 0-based completion count) and the next trigger value re-subscribes a fresh
 * upstream run. An upstream error terminates the whole sequence without consulting
 * the handler. The handler sequence completing without a trigger completes the
 * whole sequence, the handler sequence failing relays that failure.
 * <p>
 * The engine is the merged {@link StreamableRepeat}: its repeat function offers the
 * completion count to the notification feed and then pulls one trigger from the
 * handler's sequence.
 */
public record StreamableRepeatWhen<T>(
        Streamable<T> source,
        Function<? super Streamable<Object>, ? extends Streamable<?>> handler
)
implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamable<@NonNull T> source() {
        return source;
    }

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var feed = new WhenNotificationFeed();

        Streamable<?> when;
        try {
            when = Objects.requireNonNull(handler.apply(feed), "The handler returned a null Streamable");
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            return StreamableError.createFailed(ex);
        }

        var whenCanceller = cancellation.derive();
        Streamer<?> whenStreamer;
        try {
            whenStreamer = when.stream(whenCanceller);
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            return StreamableError.createFailed(ex);
        }

        var engine = new StreamableRepeat<>(source, count -> {
            feed.offer(count);
            return whenStreamer.next();
        }).stream(cancellation);

        return new RepeatWhenStreamer<>(engine, whenStreamer, feed);
    }

    static final class RepeatWhenStreamer<T> implements Streamer<T> {

        final Streamer<T> upstream;

        final Streamer<?> whenStreamer;

        final WhenNotificationFeed feed;

        RepeatWhenStreamer(Streamer<T> upstream, Streamer<?> whenStreamer, WhenNotificationFeed feed) {
            this.upstream = upstream;
            this.whenStreamer = whenStreamer;
            this.feed = feed;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            return upstream.next();
        }

        @Override
        public @NonNull T current() {
            return upstream.current();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            feed.terminate();
            var cf = new CompletableFuture<Void>();
            var remaining = new AtomicInteger(2);
            var error = new AtomicReference<Throwable>();
            BiConsumer<Void, Throwable> handler = (_, e) -> {
                if (e != null) {
                    error.updateAndGet(old -> ExceptionHelper.unwrapAndCombine(old, ExceptionHelper.unwrap(e)));
                }
                if (remaining.decrementAndGet() == 0) {
                    var combined = error.get();
                    if (combined != null) {
                        cf.completeExceptionally(combined);
                    } else {
                        cf.complete(null);
                    }
                }
            };
            upstream.finish().whenComplete(handler);
            whenStreamer.finish().whenComplete(handler);
            return cf;
        }
    }

    /**
     * The unicast notification feed handed to the handler: one 0-based completion
     * count per successful upstream run. Only the first {@link #stream(StreamerCancellation)}
     * call is served; later ones fail with an {@link IllegalStateException}, mirroring
     * unicast behavior. The feed is terminated when the downstream finishes so a
     * parked trigger pull settles.
     */
    static final class WhenNotificationFeed implements Streamable<Object>, Streamer<Object> {

        final ArrayDeque<Long> queue = new ArrayDeque<>();

        Long current;

        CompletableFuture<Boolean> waiter;

        boolean streamed;

        boolean terminated;

        @Override
        public Streamer<Object> stream(StreamerCancellation cancellation) {
            synchronized (this) {
                if (streamed) {
                    return StreamableError.createFailed(
                            new IllegalStateException("The repeatWhen notification Streamable allows only one streaming"));
                }
                streamed = true;
            }
            return this;
        }

        /// Adds the 0-based completion count of the current upstream run to the notification sequence.
        void offer(long count) {
            CompletableFuture<Boolean> localWaiter;
            synchronized (this) {
                if (terminated) {
                    return;
                }
                queue.offer(count);
                localWaiter = waiter;
                waiter = null;
            }
            if (localWaiter != null) {
                localWaiter.complete(true);
            }
        }

        /// Terminates the feed because the downstream finished the stream.
        void terminate() {
            CompletableFuture<Boolean> localWaiter;
            synchronized (this) {
                terminated = true;
                localWaiter = waiter;
                waiter = null;
            }
            if (localWaiter != null) {
                localWaiter.complete(false);
            }
        }

        @Override
        public CompletionStage<Boolean> next() {
            synchronized (this) {
                if (!queue.isEmpty()) {
                    current = queue.poll();
                    return NEXT_TRUE;
                }
                if (terminated) {
                    return NEXT_FALSE;
                }
                waiter = new CompletableFuture<>();
                return waiter;
            }
        }

        @Override
        public Long current() {
            return current;
        }

        @Override
        public CompletionStage<Void> finish() {
            return FINISHED;
        }
    }
}
