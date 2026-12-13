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

import java.util.Spliterators;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import io.reactivex.rxjava4.core.Streamable;

public record StreamableBlockingStream() {

    /**
     * Creates a sequential {@link Stream} over the blocking iterator of the source, the pull-model
     * counterpart of {@code Flowable.blockingStream}.
     * <p>
     * Closing the stream disposes the underlying iterator, which cancels the pull and finishes
     * the streamer; a failure of that finish propagates to the caller of {@link Stream#close()}.
     * @param <T> the element type of the source
     * @param source the source {@code Streamable} to consume
     * @return the new {@code Stream} instance
     */
    public static <T> Stream<T> blockingStream(Streamable<T> source) {
        var iterator = new StreamableBlockingIterable.BlockingIterator<>(source);
        return StreamSupport.stream(Spliterators.spliteratorUnknownSize(iterator, 0), false)
                .onClose(iterator::dispose);
    }
}
