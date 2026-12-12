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

import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.ConnectableStreamable;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

/**
 * Connects to the upstream {@link ConnectableStreamable} when the first consumer realizes it
 * and disconnects once the last consumer finished its streaming, renewing the connection
 * for subsequent consumers.
 * @param <T> the value type
 */
public final class StreamableRefCount<T> implements Streamable<T>, HasUpstreamStreamableSource<T> {

    final ConnectableStreamable<T> source;

    final AtomicInteger subscribers;

    final AtomicReference<Disposable> connection;

    public StreamableRefCount(ConnectableStreamable<T> source) {
        this.source = source;
        this.subscribers = new AtomicInteger();
        this.connection = new AtomicReference<>();
    }

    @Override
    public @NonNull Streamable<@NonNull T> source() {
        return source;
    }

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var inner = source.stream(cancellation);
        synchronized (this) {
            if (subscribers.incrementAndGet() == 1) {
                source.connect(connection::set);
            }
        }
        return new RefCountStreamer<>(inner, this);
    }

    void terminate() {
        synchronized (this) {
            if (subscribers.decrementAndGet() == 0) {
                var d = connection.getAndSet(null);
                if (d != null) {
                    d.dispose();
                }
            }
        }
    }

    static final class RefCountStreamer<T> implements Streamer<T> {

        final Streamer<T> upstream;

        final StreamableRefCount<T> parent;

        boolean done;

        RefCountStreamer(Streamer<T> upstream, StreamableRefCount<T> parent) {
            this.upstream = upstream;
            this.parent = parent;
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
            try {
                return upstream.finish();
            } finally {
                if (!done) {
                    done = true;
                    parent.terminate();
                }
            }
        }
    }
}
