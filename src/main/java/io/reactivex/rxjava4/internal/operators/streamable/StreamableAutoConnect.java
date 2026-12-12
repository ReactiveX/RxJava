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

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.ConnectableStreamable;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

/**
 * Connects to the upstream {@link ConnectableStreamable} exactly once, after the given
 * number of consumers realized it, never disconnecting afterwards.
 * @param <T> the value type
 */
public final class StreamableAutoConnect<T> implements Streamable<T>, HasUpstreamStreamableSource<T> {

    final ConnectableStreamable<T> source;

    final int numberOfSubscribers;

    final Consumer<? super Disposable> connection;

    final AtomicInteger subscribers;

    public StreamableAutoConnect(ConnectableStreamable<T> source, int numberOfSubscribers,
            Consumer<? super Disposable> connection) {
        this.source = source;
        this.numberOfSubscribers = numberOfSubscribers;
        this.connection = connection;
        this.subscribers = new AtomicInteger();
    }

    @Override
    public @NonNull Streamable<@NonNull T> source() {
        return source;
    }

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var inner = source.stream(cancellation);
        if (subscribers.incrementAndGet() == numberOfSubscribers) {
            source.connect(connection);
        }
        return inner;
    }
}
