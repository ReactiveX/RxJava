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

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.functions.Function;

/**
 * Bridges the {@link Streamable#concat(Iterable, StandardBufferedConfig)} and
 * {@link Streamable#concat(Streamable, StandardBufferedConfig)} checklist rows onto the merged
 * {@link StreamableConcatMap} engine: a plain concat is a concatMap whose mapper returns
 * each upstream {@code Streamable} itself, so the {@link StandardBufferedConfig#bufferSize() buffer
 * size} bounds how far ahead the outer source sequence is consumed and the
 * {@link StandardBufferedConfig#errorMode() error mode} governs whether a failing source
 * fails the sequence right away or lets the remaining buffered sources run first.
 */
public record StreamableConcatConfig<T>(
        Streamable<? extends Streamable<? extends T>> sources,
        ErrorMode errorMode,
        int bufferSize
) implements Streamable<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        return bridge(sources, errorMode, bufferSize)
                .stream(cancellation);
    }

    /**
     * Captures the wildcarded outer source sequence into a fresh type variable so the
     * merged concatMap engine can be typed over it with the identity mapper.
     */
    private static <S extends Streamable<? extends T>, T> Streamable<T> bridge(
            Streamable<? extends S> sources, ErrorMode errorMode, int bufferSize) {
        Function<S, Streamable<? extends T>> mapper = s -> s;
        return new StreamableConcatMap<>(sources, mapper, bufferSize, errorMode, null);
    }
}
