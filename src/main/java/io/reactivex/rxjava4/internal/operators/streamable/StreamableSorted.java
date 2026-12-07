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
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

/**
 * Consume the whole upstream upon the first pull, sort the collected items and
 * then relay them in the sorted order.
 * @param <T> the element type of the sequence
 */
public record StreamableSorted<T>(
        Streamable<T> source,
        Comparator<? super T> comparator
) implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        return new SortedStreamer<>(source.stream(cancellation), comparator);
    }

    static final class SortedStreamer<T> implements Streamer<T> {

        final Streamer<T> upstream;

        final Comparator<? super T> comparator;

        Iterator<T> iterator;

        T current;

        boolean drained;

        SortedStreamer(Streamer<T> upstream, Comparator<? super T> comparator) {
            this.upstream = upstream;
            this.comparator = comparator;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (iterator == null) {
                var result = new CompletableFuture<Boolean>();
                var list = new ArrayList<T>();
                Throwable drainError = null;
                try {
                    while (upstream.awaitNext()) {
                        list.add(upstream.current());
                    }
                    upstream.awaitFinish();
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    drainError = ex;
                }
                if (drainError == null) {
                    try {
                        list.sort(comparator);
                    } catch (Throwable ex) {
                        Exceptions.throwIfFatal(ex);
                        drainError = ex;
                    }
                }
                drained = true;
                if (drainError == null) {
                    iterator = list.iterator();
                    result.complete(hasNext());
                } else {
                    result.completeExceptionally(drainError);
                }
                return result;
            }
            return CompletableFuture.completedFuture(hasNext());
        }

        boolean hasNext() {
            if (iterator.hasNext()) {
                current = iterator.next();
                return true;
            }
            return false;
        }

        @Override
        public @NonNull T current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            if (drained) {
                return FINISHED;
            }
            return upstream.finish();
        }
    }
}
