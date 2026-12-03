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

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Predicate;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

public record StreamableTakeUntilPredicate<T>(Streamable<T> source, Predicate<? super T> stopPredicate)
implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        return new TakeUntilPredicateStreamer<>(source.stream(cancellation), stopPredicate);
    }

    static final class TakeUntilPredicateStreamer<T>
    implements Streamer<T> {

        @Serial
        private static final long serialVersionUID = -8739634847196837174L;

        final Streamer<T> upstream;

        final Predicate<? super T> stopPredicate;

        boolean done;

        TakeUntilPredicateStreamer(Streamer<T> upstream, Predicate<? super T> stopPredicate) {
            this.upstream = upstream;
            this.stopPredicate = stopPredicate;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (done) {
                return NEXT_FALSE;
            }
            return upstream.next().thenCompose(t -> {
                if (t) {
                    try {
                        if (stopPredicate.test(upstream.current())) {
                            done = true;
                        }
                    } catch (Throwable ex) {
                        Exceptions.throwIfFatal(ex);
                        return CompletableFuture.failedFuture(ex);
                    }
                    return NEXT_TRUE;
                }
                done = true;
                return NEXT_FALSE;
            });
        }

        @Override
        public @NonNull T current() {
            return upstream.current();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            return upstream.finish();
        }
    }
}
