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

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

/**
 * Passes the upstream items and terminal events through while dropping the reference to the
 * upstream {@link Streamer} once the sequence terminated: the pull resolved {@code false} or
 * exceptionally, or the {@code finish()} cleanup completed. A long-lived reference to such a
 * realized streamer then no longer retains the rest of the pipeline above it.
 */
public record StreamableOnTerminateDetach<T>(Streamable<T> source)
implements Streamable<T>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        return new DetachStreamer<>(source.stream(cancellation));
    }

    static final class DetachStreamer<T> implements Streamer<T> {

        /// The upstream while the sequence is running; {@code null} once it terminated and the
        /// cleanup was initiated.
        volatile Streamer<T> upstream;

        /// The cleanup stage initiated at the termination, awaited by a late [#finish()].
        volatile CompletionStage<Void> finishStage = FINISHED;

        DetachStreamer(Streamer<T> upstream) {
            this.upstream = upstream;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var u = upstream;
            if (u == null) {
                return NEXT_FALSE;
            }
            return u.next().whenComplete((v, e) -> {
                if (v == null || !v) {
                    // the sequence terminated: run the cleanup now, keep its stage for a late
                    // finish() and drop the upstream reference
                    finishStage = u.finish();
                    upstream = null;
                }
            });
        }

        @Override
        public @NonNull T current() {
            var u = upstream;
            return u != null ? u.current() : null;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            var u = upstream;
            if (u != null) {
                return u.finish().whenComplete((_, e) -> upstream = null);
            }
            return finishStage;
        }
    }
}
