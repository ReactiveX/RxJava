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

package io.reactivex.rxjava4.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.*;

import io.reactivex.rxjava4.annotations.*;
import io.reactivex.rxjava4.core.config.*;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.functions.*;
import io.reactivex.rxjava4.internal.functions.*;
import io.reactivex.rxjava4.internal.operators.streamable.*;
import io.reactivex.rxjava4.internal.util.*;
import io.reactivex.rxjava4.internal.virtual.FlowableVirtualCreateExecutor;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;
import io.reactivex.rxjava4.schedulers.*;
import io.reactivex.rxjava4.subscribers.TestSubscriber;

/// Represents a virtual-thread capable, multi-valued (a)synchronous sequence of values that
/// builds upon the Java [CompletionStage]-based concurrency-coordination model.
///
/// The lifecycle of the sequence is as follows:
///
/// - consumer calls {@link #stream(StreamerCancellation)}
/// - consumer calls {@link Streamer#next()} in a loop and consumer checks if what
///   the {@link CompletionStage} outcome is:
///   - if it succeeded with a boolean {@code true}, it is safe to call {@link Streamer#current()}.
///   - if it succeeded with a boolean {@code false}, no further values are coming.
///   - if it failed with a {@code Throwable}, no further values are coming and the error can be propagated further
/// - consumer calls {@link Streamer#finish()}
///
/// It is always necessary to have the consumer call {@code finish} because that is responsible for cleaning up
/// resources of the upstream.
///
/// Downstream cancellations are signaled via the [StreamerCancellation], where operators can register their own
/// [Disposable]s that get disposed. Because dispose can happen at any time and asynchronously to the consumption loop,
/// the sensitive sources must complete their waiting `CompletionStage` returned by `next` exceptionally via a
/// [CancellationException]. This will unblock the loops and invoke the `finish` method of the lifecycle at
/// the consumer thread. Depending on the operator, the `CancellationException` may not be propagated further.
///
/// If a source wishes to fail, it must signal the [Throwable] via the returned {@code CompletionStage} of {@code next}.
/// If the `finish` also throws, its `Throwable` should be added as suppressed exception to the original `Throwable`.
///
/// The `Streamer` methods must be invoked sequentially and non-overlappingly, similar to the
/// <a href='https://github.com/reactive-streams/reactive-streams-jvm#1.3'>Reactive Streams rule §1.3</a>.
///
/// This reactive type was modeled after the C# `IAsyncEnumerable` and `IAsyncEnumerator` interfaces. Unfortunately,
/// Java never added any `async`/`await` infrastructure, plus `CompletionStage` doesn't even have any native way to blockingly
/// join to it. Therefore, when running in a (virtual) blocking fashion, one may use the {@link Streamer#awaitNext()}
/// or {@link Streamer#awaitFinish()} helper methods.
///
/// @param <T> the element type of the {@code Streamable} sequence.
/// @since 4.0.0
@FunctionalInterface
public interface Streamable<@NonNull T> {

    // oooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooo
    // API
    // oooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooo

    /**
     * Realizes the stream and returns an interface that lets one consume it.
     * <p>
     * Implementations are not meant to dispose the {@code cancellation} as it is the
     * privilege of whatever calls the {@code stream} method. If you need to talk to other
     * {@code Streamable}s, use the {@link StreamerCancellation#derive()} to gain access to
     * a fully fledged {@link DisposableStreamerCancellation} where you can dispose it without disposing
     * the parent {@code cancellation} instance by accident.
     * <p>
     * It is recommended you {@link StreamerCancellation#remove(Disposable)} or
     * {@link StreamerCancellation#delete(Disposable)} any extra resources you added
     * via {@link StreamerCancellation#add(Disposable)} when your operator
     * reaches the {@link Streamer#finish()} call.
     * @param cancellation where to register, check and listen for cancellation calls via
     *                     its {@link StreamerCancellation#isDisposed()}
     * @return the Streamer instance to consume.
     */
    @CheckReturnValue
    @NonNull
    Streamer<T> stream(@NonNull StreamerCancellation cancellation);

    // oooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooo
    // Data sources and wrappers
    // oooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooo

    /**
     * Combines the most recent items of the given {@code Streamable} sequences together: after
     * each source has emitted at least once, every emission of any source applies the
     * {@code combiner} to the array of the latest item of each source and signals the resulting
     * item downstream.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * un-combined rows per source. If a source completed, its latest item keeps participating in
     * the combination until the remaining sources complete; a source completing without ever
     * emitting an item completes the whole sequence.
     * @param <T> the common element type of the sequences
     * @param <R> the result value type
     * @param sources the {@link Iterable} sequence of the source {@code Streamable}s
     * @param combiner the function receiving the array of the latest item per source and
     *                returning the item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} or {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T, R> Streamable<R> combineLatest(Iterable<? extends Streamable<? extends T>> sources,
            @NonNull Function<? super Object[], ? extends R> combiner) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return RxJavaPlugins.onAssembly(new StreamableCombineLatest<>(sources, combiner, StandardBufferedConfig.DEFAULT));
    }

    /**
     * Combines the most recent items of the given {@code Streamable} sequences together: after
     * each source has emitted at least once, every emission of any source applies the
     * {@code combiner} to the array of the latest item of each source and signals the resulting
     * item downstream.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to
     * {@link StandardBufferedConfig#bufferSize() config.bufferSize()} un-combined rows per
     * source. If a source completed, its latest item keeps participating in the combination
     * until the remaining sources complete; a source completing without ever emitting an item
     * completes the whole sequence. The {@link StandardBufferedConfig#errorMode()
     * config.errorMode()} governs error handling: {@code IMMEDIATE} terminates at the failure,
     * {@code END} and {@code BOUNDARY} keep combining with the latest item of the failing source
     * and relay the error when the sequence would otherwise complete.
     * @param <T> the common element type of the sequences
     * @param <R> the result value type
     * @param sources the {@link Iterable} sequence of the source {@code Streamable}s
     * @param combiner the function receiving the array of the latest item per source and
     *                returning the item to signal downstream
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources}, {@code combiner} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T, R> Streamable<R> combineLatest(Iterable<? extends Streamable<? extends T>> sources,
            @NonNull Function<? super Object[], ? extends R> combiner,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(combiner, "combiner is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableCombineLatest<>(sources, combiner, config));
    }

    /**
     * Combines the most recent items of the two {@code Streamable} sequences together: after
     * both sources have emitted at least once, every emission of any source applies the
     * {@code combiner} to the latest item of each source and signals the resulting item
     * downstream.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * un-combined rows per source. If a source completed, its latest item keeps participating in
     * the combination until the other source completes; a source completing without ever
     * emitting an item completes the whole sequence.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param combiner the function receiving the latest item of each source and returning the
     *                item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2} or {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, R> Streamable<R> combineLatest(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull BiFunction<? super T1, ? super T2, ? extends R> combiner) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return RxJavaPlugins.onAssembly(new StreamableCombineLatest<>(List.of(source1, source2),
                StreamableCombineLatest.combiner2(combiner), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Combines the most recent items of the three {@code Streamable} sequences together: after
     * each source has emitted at least once, every emission of any source applies the
     * {@code combiner} to the latest item of each source and signals the resulting item
     * downstream.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * un-combined rows per source. If a source completed, its latest item keeps participating in
     * the combination until the remaining sources complete; a source completing without ever
     * emitting an item completes the whole sequence.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param combiner the function receiving the latest item of each source and returning the
     *                item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3} or
     *                              {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, R> Streamable<R> combineLatest(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Function3<? super T1, ? super T2, ? super T3, ? extends R> combiner) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return RxJavaPlugins.onAssembly(new StreamableCombineLatest<>(List.of(source1, source2, source3),
                StreamableCombineLatest.combiner3(combiner), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Combines the most recent items of the four {@code Streamable} sequences together: after
     * each source has emitted at least once, every emission of any source applies the
     * {@code combiner} to the latest item of each source and signals the resulting item
     * downstream.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * un-combined rows per source. If a source completed, its latest item keeps participating in
     * the combination until the remaining sources complete; a source completing without ever
     * emitting an item completes the whole sequence.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <T4> the element type of the fourth source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param source4 the fourth source {@code Streamable}
     * @param combiner the function receiving the latest item of each source and returning the
     *                item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3},
     *                              {@code source4} or {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, T4, R> Streamable<R> combineLatest(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Streamable<? extends T4> source4,
            @NonNull Function4<? super T1, ? super T2, ? super T3, ? super T4, ? extends R> combiner) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(source4, "source4 is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return RxJavaPlugins.onAssembly(new StreamableCombineLatest<>(List.of(source1, source2, source3, source4),
                StreamableCombineLatest.combiner4(combiner), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Combines the most recent items of the five {@code Streamable} sequences together: after
     * each source has emitted at least once, every emission of any source applies the
     * {@code combiner} to the latest item of each source and signals the resulting item
     * downstream.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * un-combined rows per source. If a source completed, its latest item keeps participating in
     * the combination until the remaining sources complete; a source completing without ever
     * emitting an item completes the whole sequence.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <T4> the element type of the fourth source
     * @param <T5> the element type of the fifth source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param source4 the fourth source {@code Streamable}
     * @param source5 the fifth source {@code Streamable}
     * @param combiner the function receiving the latest item of each source and returning the
     *                item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3},
     *                              {@code source4}, {@code source5} or {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, T4, T5, R> Streamable<R> combineLatest(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Streamable<? extends T4> source4,
            @NonNull Streamable<? extends T5> source5,
            @NonNull Function5<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? extends R> combiner) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(source4, "source4 is null");
        Objects.requireNonNull(source5, "source5 is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return RxJavaPlugins.onAssembly(new StreamableCombineLatest<>(
                List.of(source1, source2, source3, source4, source5),
                StreamableCombineLatest.combiner5(combiner), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Combines the most recent items of the six {@code Streamable} sequences together: after
     * each source has emitted at least once, every emission of any source applies the
     * {@code combiner} to the latest item of each source and signals the resulting item
     * downstream.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * un-combined rows per source. If a source completed, its latest item keeps participating in
     * the combination until the remaining sources complete; a source completing without ever
     * emitting an item completes the whole sequence.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <T4> the element type of the fourth source
     * @param <T5> the element type of the fifth source
     * @param <T6> the element type of the sixth source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param source4 the fourth source {@code Streamable}
     * @param source5 the fifth source {@code Streamable}
     * @param source6 the sixth source {@code Streamable}
     * @param combiner the function receiving the latest item of each source and returning the
     *                item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3},
     *                              {@code source4}, {@code source5}, {@code source6} or
     *                              {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, T4, T5, T6, R> Streamable<R> combineLatest(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Streamable<? extends T4> source4,
            @NonNull Streamable<? extends T5> source5,
            @NonNull Streamable<? extends T6> source6,
            @NonNull Function6<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? extends R> combiner) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(source4, "source4 is null");
        Objects.requireNonNull(source5, "source5 is null");
        Objects.requireNonNull(source6, "source6 is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return RxJavaPlugins.onAssembly(new StreamableCombineLatest<>(
                List.of(source1, source2, source3, source4, source5, source6),
                StreamableCombineLatest.combiner6(combiner), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Combines the most recent items of the seven {@code Streamable} sequences together: after
     * each source has emitted at least once, every emission of any source applies the
     * {@code combiner} to the latest item of each source and signals the resulting item
     * downstream.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * un-combined rows per source. If a source completed, its latest item keeps participating in
     * the combination until the remaining sources complete; a source completing without ever
     * emitting an item completes the whole sequence.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <T4> the element type of the fourth source
     * @param <T5> the element type of the fifth source
     * @param <T6> the element type of the sixth source
     * @param <T7> the element type of the seventh source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param source4 the fourth source {@code Streamable}
     * @param source5 the fifth source {@code Streamable}
     * @param source6 the sixth source {@code Streamable}
     * @param source7 the seventh source {@code Streamable}
     * @param combiner the function receiving the latest item of each source and returning the
     *                item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3},
     *                              {@code source4}, {@code source5}, {@code source6},
     *                              {@code source7} or {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, T4, T5, T6, T7, R> Streamable<R> combineLatest(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Streamable<? extends T4> source4,
            @NonNull Streamable<? extends T5> source5,
            @NonNull Streamable<? extends T6> source6,
            @NonNull Streamable<? extends T7> source7,
            @NonNull Function7<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? super T7, ? extends R> combiner) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(source4, "source4 is null");
        Objects.requireNonNull(source5, "source5 is null");
        Objects.requireNonNull(source6, "source6 is null");
        Objects.requireNonNull(source7, "source7 is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return RxJavaPlugins.onAssembly(new StreamableCombineLatest<>(
                List.of(source1, source2, source3, source4, source5, source6, source7),
                StreamableCombineLatest.combiner7(combiner), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Combines the most recent items of the eight {@code Streamable} sequences together: after
     * each source has emitted at least once, every emission of any source applies the
     * {@code combiner} to the latest item of each source and signals the resulting item
     * downstream.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * un-combined rows per source. If a source completed, its latest item keeps participating in
     * the combination until the remaining sources complete; a source completing without ever
     * emitting an item completes the whole sequence.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <T4> the element type of the fourth source
     * @param <T5> the element type of the fifth source
     * @param <T6> the element type of the sixth source
     * @param <T7> the element type of the seventh source
     * @param <T8> the element type of the eighth source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param source4 the fourth source {@code Streamable}
     * @param source5 the fifth source {@code Streamable}
     * @param source6 the sixth source {@code Streamable}
     * @param source7 the seventh source {@code Streamable}
     * @param source8 the eighth source {@code Streamable}
     * @param combiner the function receiving the latest item of each source and returning the
     *                item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3},
     *                              {@code source4}, {@code source5}, {@code source6},
     *                              {@code source7}, {@code source8} or {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, T4, T5, T6, T7, T8, R> Streamable<R> combineLatest(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Streamable<? extends T4> source4,
            @NonNull Streamable<? extends T5> source5,
            @NonNull Streamable<? extends T6> source6,
            @NonNull Streamable<? extends T7> source7,
            @NonNull Streamable<? extends T8> source8,
            @NonNull Function8<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? super T7, ? super T8, ? extends R> combiner) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(source4, "source4 is null");
        Objects.requireNonNull(source5, "source5 is null");
        Objects.requireNonNull(source6, "source6 is null");
        Objects.requireNonNull(source7, "source7 is null");
        Objects.requireNonNull(source8, "source8 is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return RxJavaPlugins.onAssembly(new StreamableCombineLatest<>(
                List.of(source1, source2, source3, source4, source5, source6, source7, source8),
                StreamableCombineLatest.combiner8(combiner), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Combines the most recent items of the nine {@code Streamable} sequences together: after
     * each source has emitted at least once, every emission of any source applies the
     * {@code combiner} to the latest item of each source and signals the resulting item
     * downstream.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * un-combined rows per source. If a source completed, its latest item keeps participating in
     * the combination until the remaining sources complete; a source completing without ever
     * emitting an item completes the whole sequence.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <T4> the element type of the fourth source
     * @param <T5> the element type of the fifth source
     * @param <T6> the element type of the sixth source
     * @param <T7> the element type of the seventh source
     * @param <T8> the element type of the eighth source
     * @param <T9> the element type of the ninth source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param source4 the fourth source {@code Streamable}
     * @param source5 the fifth source {@code Streamable}
     * @param source6 the sixth source {@code Streamable}
     * @param source7 the seventh source {@code Streamable}
     * @param source8 the eighth source {@code Streamable}
     * @param source9 the ninth source {@code Streamable}
     * @param combiner the function receiving the latest item of each source and returning the
     *                item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3},
     *                              {@code source4}, {@code source5}, {@code source6},
     *                              {@code source7}, {@code source8}, {@code source9} or
     *                              {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, T4, T5, T6, T7, T8, T9, R> Streamable<R> combineLatest(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Streamable<? extends T4> source4,
            @NonNull Streamable<? extends T5> source5,
            @NonNull Streamable<? extends T6> source6,
            @NonNull Streamable<? extends T7> source7,
            @NonNull Streamable<? extends T8> source8,
            @NonNull Streamable<? extends T9> source9,
            @NonNull Function9<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? super T7, ? super T8, ? super T9, ? extends R> combiner) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(source4, "source4 is null");
        Objects.requireNonNull(source5, "source5 is null");
        Objects.requireNonNull(source6, "source6 is null");
        Objects.requireNonNull(source7, "source7 is null");
        Objects.requireNonNull(source8, "source8 is null");
        Objects.requireNonNull(source9, "source9 is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return RxJavaPlugins.onAssembly(new StreamableCombineLatest<>(
                List.of(source1, source2, source3, source4, source5, source6, source7, source8, source9),
                StreamableCombineLatest.combiner9(combiner), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Combines the most recent items of the given {@code Streamable} sequences together: after
     * each source has emitted at least once, every emission of any source applies the
     * {@code combiner} to the array of the latest item of each source and signals the resulting
     * item downstream.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * un-combined rows per source. If a source completed, its latest item keeps participating in
     * the combination until the remaining sources complete; a source completing without ever
     * emitting an item completes the whole sequence.
     * @param <T> the common element type of the sequences
     * @param <R> the result value type
     * @param sources the array of the source {@code Streamable}s
     * @param combiner the function receiving the array of the latest item per source and
     *                returning the item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} or {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T, R> Streamable<R> combineLatestArray(@NonNull Streamable<? extends T>[] sources,
            @NonNull Function<? super Object[], ? extends R> combiner) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return RxJavaPlugins.onAssembly(new StreamableCombineLatest<>(Arrays.asList(sources), combiner, StandardBufferedConfig.DEFAULT));
    }

    /**
     * Combines the most recent items of the given {@code Streamable} sequences together: after
     * each source has emitted at least once, every emission of any source applies the
     * {@code combiner} to the array of the latest item of each source and signals the resulting
     * item downstream.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to
     * {@link StandardBufferedConfig#bufferSize() config.bufferSize()} un-combined rows per
     * source. If a source completed, its latest item keeps participating in the combination
     * until the remaining sources complete; a source completing without ever emitting an item
     * completes the whole sequence. The {@link StandardBufferedConfig#errorMode()
     * config.errorMode()} governs error handling: {@code IMMEDIATE} terminates at the failure,
     * {@code END} and {@code BOUNDARY} keep combining with the latest item of the failing source
     * and relay the error when the sequence would otherwise complete.
     * @param <T> the common element type of the sequences
     * @param <R> the result value type
     * @param sources the array of the source {@code Streamable}s
     * @param combiner the function receiving the array of the latest item per source and
     *                returning the item to signal downstream
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources}, {@code combiner} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T, R> Streamable<R> combineLatestArray(@NonNull Streamable<? extends T>[] sources,
            @NonNull Function<? super Object[], ? extends R> combiner,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(combiner, "combiner is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableCombineLatest<>(Arrays.asList(sources), combiner, config));
    }

    /**
     * Emits the elements of each inner sequence produced by the outer sequence.
     * @param <T> the common element type
     * @param sources a streamable of inner streamables
     * @param executor the executorservice where to run the virtual wait
     * @return the new {@code Streamable} instance.
     * @throws NullPointerException if {@code sources} or {@code executor} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> concat(Streamable<? extends Streamable<? extends T>> sources, ExecutorService executor) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(executor, "executor is null");
        return create(emitter -> {
            try (var mainSource = sources.forEach(item -> {
                try (var innerSource = item.forEach(emitter::emit, emitter.canceller().derive(), executor)) {
                    innerSource.await();
                }
            }, emitter.canceller(), executor)) {
                mainSource.await();
            }
        }, executor);
    }

    /**
     * Streams the {@code Streamable}s one after the other from the given
     * sequence of {@code Streamable}s.
     * <p>
     * The blocking waits run on a fresh virtual-thread executor per streaming,
     * the same way the no-executor {@code forEach(...)} consumption methods do.
     * @param <T> the common element type of the inner and resulting {@code Streamable}s
     * @param sources the sequence of {@code Streamable}s.
     * @return the new {@code Streamable} source
     * @throws NullPointerException if {@code sources} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> concat(Streamable<? extends Streamable<? extends T>> sources) {
        Objects.requireNonNull(sources, "sources is null");
        return create(emitter -> {
            try (var mainSource = sources.forEach(item -> {
                try (var innerSource = item.forEach(emitter::emit, emitter.canceller().derive())) {
                    innerSource.await();
                }
            }, emitter.canceller())) {
                mainSource.await();
            }
        });
    }

    /**
     * Streams the {@code Streamable}s one after the other from the given iterable sequence
     * of {@code Streamable}s.
     * @param <T> the element type of the inner and resulting {@code Streamable}s
     * @param sources the iterable sequence of {@code Streamable}s.
     * @return the new {@code Streamable} source
     * @throws NullPointerException if {@code sources} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> concat(Iterable<? extends Streamable<? extends T>> sources) {
        Objects.requireNonNull(sources, "sources is null");
        return RxJavaPlugins.onAssembly(new StreamableConcatIterable<>(sources, ErrorMode.IMMEDIATE)); // TODO implement
    }

    /**
     * Streams the {@code Streamable}s one after the other from the given iterable sequence
     * of {@code Streamable}s, consuming the source sequence up to the configured buffer size
     * ahead of the consumption of the current source.
     * <p>
     * If a source fails, the sequence fails with that error right away and the remaining
     * sources are not consumed, unless {@code config} indicates delayed errors; then the
     * already buffered sources are still consumed and the held error(s) are relayed when
     * the sequence would otherwise complete.
     * <p>
     * A {@code null} element in the iterable fails the sequence with a
     * {@link NullPointerException} indicating the index of the element.
     * @param <T> the element type of the inner and resulting {@code Streamable}s
     * @param sources the iterable sequence of {@code Streamable}s.
     * @param config the configuration bounding the source look-ahead and the error relay
     * @return the new {@code Streamable} source
     * @throws NullPointerException if {@code sources} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> concat(Iterable<? extends Streamable<? extends T>> sources, @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableConcatConfig<>(fromIterable(sources), config.errorMode(), config.bufferSize()));
    }

    /**
     * Streams the {@code Streamable}s one after the other from the given sequence
     * of {@code Streamable}s, consuming the outer source up to the configured buffer size
     * ahead of the consumption of the current inner source.
     * <p>
     * If a source fails, the sequence fails with that error right away and the remaining
     * sources are not consumed, unless {@code config} indicates delayed errors; then the
     * already buffered sources are still consumed and the held error(s) are relayed when
     * the sequence would otherwise complete.
     * <p>
     * A {@code null} inner {@code Streamable} fails the sequence with a
     * {@link NullPointerException}.
     * @param <T> the element type of the inner and resulting {@code Streamable}s
     * @param sources the sequence of {@code Streamable}s.
     * @param config the configuration bounding the source look-ahead and the error relay
     * @return the new {@code Streamable} source
     * @throws NullPointerException if {@code sources} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> concat(Streamable<? extends Streamable<? extends T>> sources, @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableConcatConfig<>(sources, config.errorMode(), config.bufferSize()));
    }

    /**
     * Streams the {@code Streamable}s one after the other from the given array of
     * {@code Streamable}s, the same way {@link #concat(Iterable)} does.
     * <p>
     * A source failing fails the sequence right away and the remaining sources are not
     * streamed. A {@code null} array element fails the sequence with a
     * {@link NullPointerException}.
     * @param <T> the element type of the inner and resulting {@code Streamable}s
     * @param sources the array of {@code Streamable}s.
     * @return the new {@code Streamable} source
     * @throws NullPointerException if {@code sources} is {@code null}
     */
    @SafeVarargs
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> concatArray(Streamable<? extends T>... sources) {
        Objects.requireNonNull(sources, "sources is null");
        return concat(Arrays.asList(sources));
    }

    /**
     * Streams the {@code Streamable}s one after the other from the given array of
     * {@code Streamable}s, reading the array up to the configured buffer size ahead of the
     * consumption of the current source, the same way
     * {@link #concat(Iterable, StandardBufferedConfig)} does.
     * <p>
     * If a source fails, the sequence fails with that error right away and the remaining
     * sources are not consumed, unless {@code config} indicates delayed errors; then the
     * already buffered sources are still consumed and the held error(s) are relayed when
     * the sequence would otherwise complete.
     * <p>
     * A {@code null} array element fails the sequence with a
     * {@link NullPointerException} indicating the index of the element.
     * @param <T> the element type of the inner and resulting {@code Streamable}s
     * @param config the configuration bounding the source look-ahead and the error relay
     * @param sources the array of {@code Streamable}s.
     * @return the new {@code Streamable} source
     * @throws NullPointerException if {@code sources} or {@code config} is {@code null}
     */
    @SafeVarargs
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> concatArray(@NonNull StandardBufferedConfig config,
            Streamable<? extends T>... sources) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(config, "config is null");
        return concat(Arrays.asList(sources), config);
    }

    /**
     * Streams the {@code Streamable}s of the given array eagerly: all sources are streamed
     * at once (up to the default maximum concurrency) and their items are buffered, while
     * the items are still signaled in the array order, each source after the previous one
     * completed.
     * <p>
     * Each running source is consumed ahead of the downstream pulls, up to the default
     * buffer size of un-drained items, the same way
     * {@link #concatMapEager(Function, StandardConcurrentBufferedConfig)} does. A source
     * failing fails the sequence right away.
     * @param <T> the element type of the inner and resulting {@code Streamable}s
     * @param sources the array of {@code Streamable}s.
     * @return the new {@code Streamable} source
     * @throws NullPointerException if {@code sources} is {@code null}
     */
    @SafeVarargs
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> concatArrayEager(Streamable<? extends T>... sources) {
        Objects.requireNonNull(sources, "sources is null");
        var config = StandardConcurrentBufferedConfig.DEFAULT;
        return RxJavaPlugins.onAssembly(new StreamableConcatMapEager<>(fromArray(sources), s -> s,
                config.maxConcurrency(), config.bufferSize(), config.errorMode()));
    }

    /**
     * Streams the {@code Streamable}s of the given sequence eagerly: all sources are
     * streamed at once (up to the default maximum concurrency) and their items are buffered,
     * while the items are still signaled in the source order, each source after the previous
     * one completed.
     * <p>
     * Each running source is consumed ahead of the downstream pulls, up to the default
     * buffer size of un-drained items. The default
     * {@link StandardConcurrentBufferedConfig#DELAY_ERRORS_BOUNDARY} configuration applies:
     * when a source fails, the items of the sources before it are still signaled and the
     * error is relayed once the source right before the failing one completed; the sources
     * after the failing one are not signaled.
     * @param <T> the element type of the inner and resulting {@code Streamable}s
     * @param sources the iterable sequence of {@code Streamable}s.
     * @return the new {@code Streamable} source
     * @throws NullPointerException if {@code sources} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> concatEager(Iterable<? extends Streamable<? extends T>> sources) {
        Objects.requireNonNull(sources, "sources is null");
        var config = StandardConcurrentBufferedConfig.DELAY_ERRORS_BOUNDARY;
        return RxJavaPlugins.onAssembly(new StreamableConcatMapEager<>(fromIterable(sources), s -> s,
                config.maxConcurrency(), config.bufferSize(), config.errorMode()));
    }

    /**
     * Streams the {@code Streamable}s of the given sequence of {@code Streamable}s eagerly:
     * all sources are streamed at once (up to the default maximum concurrency) and their
     * items are buffered, while the items are still signaled in the source order, each source
     * after the previous one completed.
     * <p>
     * Each running source is consumed ahead of the downstream pulls, up to the default
     * buffer size of un-drained items. The default
     * {@link StandardConcurrentBufferedConfig#DELAY_ERRORS_BOUNDARY} configuration applies:
     * when a source fails, the items of the sources before it are still signaled and the
     * error is relayed once the source right before the failing one completed; the sources
     * after the failing one are not signaled.
     * @param <T> the element type of the inner and resulting {@code Streamable}s
     * @param sources the sequence of {@code Streamable}s.
     * @return the new {@code Streamable} source
     * @throws NullPointerException if {@code sources} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> concatEager(Streamable<? extends Streamable<? extends T>> sources) {
        Objects.requireNonNull(sources, "sources is null");
        var config = StandardConcurrentBufferedConfig.DELAY_ERRORS_BOUNDARY;
        return RxJavaPlugins.onAssembly(new StreamableConcatMapEager<>(sources, s -> s,
                config.maxConcurrency(), config.bufferSize(), config.errorMode()));
    }

    /**
     * Generate a sequence of values via a virtual generator callback (yielder)
     * which is free to block and is natively backpressured.
     * <p>
     * Runs on the {@link Schedulers#virtual()} scheduler.
     * <p>
     * Example
     * <pre><code>
     * Streamable.create(emitter -> {
     *     emitter.emit(1);
     *     emitter.emit(2);
     *     emitter.emit(3);
     * })
     * .forEach(System.out::println)
     * ;
     * </code></pre>
     * @param <T> the element type
     * @param generator the generator to use
     * @return the streamable instance
     * @throws NullPointerException if {@code generator} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> create(@NonNull VirtualGenerator<T> generator) {
        // FIXME native implementation
        Objects.requireNonNull(generator, "generator is null");
        return new FlowableVirtualCreateExecutor<T>(generator, null, Schedulers.virtual(), false)
                .toStreamable();
    }

    /**
     * Generate a sequence of values via a virtual generator callback (yielder)
     * which is free to block and is natively backpressured.
     * <p>
     * Runs on the given scheduler.
     * <p>
     * Example
     * <pre><code>
     * Streamable.create(emitter -> {
     *     emitter.emit(1);
     *     emitter.emit(2);
     *     emitter.emit(3);
     * }, Schedulers.cached())
     * .forEach(System.out::println)
     * ;
     * </code></pre>
     * @param <T> the element type
     * @param generator the generator to use
     * @param scheduler the scheduler to run the virtual generator on
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code generator} or {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> create(@NonNull VirtualGenerator<T> generator, @NonNull Scheduler scheduler) {
        // FIXME native implementation
        Objects.requireNonNull(generator, "generator is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return new FlowableVirtualCreateExecutor<T>(generator, null, scheduler, false)
                .toStreamable();
    }

    /**
     * Generate a sequence of values via a virtual generator callback (yielder)
     * which is free to block and is natively backpressured.
     * <p>
     * Runs on the given executor service.
     * @param <T> the element type
     * @param generator the generator to use
     * @param executor the executor to run the virtual generator on
     * @return the streamable instance
     * @throws NullPointerException if {@code generator} or {@code executor} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> create(@NonNull VirtualGenerator<T> generator, @NonNull ExecutorService executor) {
        // FIXME native implementation
        Objects.requireNonNull(generator, "generator is null");
        Objects.requireNonNull(executor, "executor is null");
        return new FlowableVirtualCreateExecutor<T>(generator, executor, null, false)
                .toStreamable();
    }

    /**
     * Defers the creation of the actual {@code Streamable}, allowing a per streamer
     * state to be created along with it.
     * @param <T> the element type of the {@code Streamable}
     * @param supplier the callback that returns the actual {@code Streamable} to be streamed
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code supplier} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> defer(Supplier<? extends Streamable<? extends T>> supplier) {
        Objects.requireNonNull(supplier, "supplier is null");
        return RxJavaPlugins.onAssembly(new StreamableDefer<>(supplier));
    }

    /**
     * Creates a {@code Streamable} that signals the given {@link Throwable} immediately when it begins streaming,
     * ending the sequence.
     * @param <T> the element type of the sequence
     * @param throwable the {@code Throwable} to signal immediately upon streaming
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code throwable} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> error(Throwable throwable) {
        Objects.requireNonNull(throwable, "throwable is null");
        return RxJavaPlugins.onAssembly(new StreamableError<>(throwable));
    }

    /**
     * Creates a {@code Streamable} that invokes the given {@link Supplier} to produce a {@link Throwable}
     * that will be immediately signaled when the streaming begins.
     * @param <T> the element type of the sequence
     * @param throwableSupplier the {@code Supplier} to produce a {@code Throwable} for each of the streamers.
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code throwableSupplier} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> error(Supplier<? extends Throwable> throwableSupplier) {
        Objects.requireNonNull(throwableSupplier, "throwableSupplier is null");
        return defer(() -> error(throwableSupplier.get()));
    }

    /**
     * Returns an empty {@code Streamable} that never produces an item and just completes.
     * @param <T> the element type
     * @return the {@code Streamable} instance
     */
    @SuppressWarnings("unchecked")
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> empty() {
        return RxJavaPlugins.onAssembly((Streamable<T>)StreamableEmpty.INSTANCE);
    }

    /**
     * Filters out the upstream items that do not pass the given predicate.
     * @param predicate the callback that should return {@code true} to let the upstream value pass
     *                  or {@code false} to ignore it and continue with the next upstream item
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code predicate} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> filter(@NonNull Predicate<? super T> predicate) {
        Objects.requireNonNull(predicate, "predicate is null");
        return RxJavaPlugins.onAssembly(new StreamableFilter<>(this, predicate));
    }

    /**
     * Returns a {@code Streamable} that invokes the specified {@link Action} for each
     * subscriber and then completes without emitting any items, or signals any exception
     * thrown by the action.
     * @param <T> the target element type of the sequence
     * @param action the action to invoke
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code action} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> fromAction(@NonNull Action action) {
        Objects.requireNonNull(action, "action is null");
        return fromCompletable(Completable.fromAction(action));
    }

    /**
     * Streams all elements of the given items array.
     * @param <T> the element type of the items
     * @param items the array of items to stream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code items} is {@code null}
     */
    @SafeVarargs
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> fromArray(@NonNull T... items) {
        Objects.requireNonNull(items, "items is null");
        return RxJavaPlugins.onAssembly(new StreamableFromArray<>(items));
    }

    /**
     * Returns a {@code Streamable} that, when streamed, invokes the specified {@link Callable}
     * and emits its returned item, or signals any exception thrown by the callable.
     * @param <T> the element type of the sequence
     * @param callable the callable producing the item
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code callable} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> fromCallable(@NonNull Callable<? extends T> callable) {
        Objects.requireNonNull(callable, "callable is null");
        return fromSingle(Single.fromCallable(callable));
    }

    /**
     * Convert a {@link CompletableSource} into a {@code Streamable} and
     * relay its terminal events.
     * <p>
     * The resulting {@code Streamable} will never produce any items.
     * @param <T> the target type of the sequence
     * @param source the source {@code CompletableSource} to convert
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source} is {@code null}
     */
    static <@NonNull T> Streamable<T> fromCompletable(@NonNull CompletableSource source) {
        Objects.requireNonNull(source, "source is null");
        return RxJavaPlugins.onAssembly(new StreamableFromCompletable<T>(source));
    }

    /**
     * Converts a {@link CompletionStage} into a {@code Streamable} that emits the stage's
     * completion value or signals its failure. If the stage completes with {@code null}, a
     * {@link NullPointerException} is signaled.
     * @param <T> the element type of the sequence
     * @param stage the source {@code CompletionStage} to convert
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code stage} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> fromCompletionStage(@NonNull CompletionStage<T> stage) {
        Objects.requireNonNull(stage, "stage is null");
        return fromSingle(Single.fromCompletionStage(stage));
    }

    /**
     * Converts a {@link Future} into a {@code Streamable} that emits the future's
     * completion value or signals its failure wrapped in an {@link ExecutionException},
     * just like {@link Single#fromFuture(Future)}. If the future completes with
     * {@code null}, a {@link NullPointerException} is signaled.
     * <p>
     * This operator calls {@link Future#get()}, which is a blocking method, on the thread
     * that starts the consumption of this sequence. Unlike 1.x, disposing the sequence
     * won't cancel the future; one can use composition to achieve the cancellation effect:
     * {@code streamable.doOnCancel(() -> future.cancel(true));}
     * @param <T> the element type of the sequence
     * @param future the source {@code Future} to convert
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code future} is {@code null}
     * @see #fromCompletionStage(CompletionStage)
     */
    @CheckReturnValue
    @NonNull
    static <T> Streamable<T> fromFuture(@NonNull Future<? extends T> future) {
        Objects.requireNonNull(future, "future is null");
        return fromSingle(Single.fromFuture(future));
    }

    /**
     * Converts a {@link Future} into a {@code Streamable} that emits the future's
     * completion value or signals its failure wrapped in an {@link ExecutionException},
     * just like {@link Single#fromFuture(Future, long, TimeUnit)}, waiting at most the
     * given {@code timeout} for the value. If the future completes with {@code null},
     * a {@link NullPointerException} is signaled.
     * <p>
     * This operator calls {@link Future#get(long, TimeUnit)}, which is a blocking method,
     * on the thread that starts the consumption of this sequence. Unlike 1.x, disposing the
     * sequence won't cancel the future; one can use composition to achieve the cancellation
     * effect: {@code streamable.doOnCancel(() -> future.cancel(true));}
     * @param <T> the element type of the sequence
     * @param future the source {@code Future} to convert
     * @param timeout the maximum time to wait for the future's completion value
     * @param unit the {@link TimeUnit} of the {@code timeout} argument
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code future} or {@code unit} is {@code null}
     * @see #fromCompletionStage(CompletionStage)
     */
    @CheckReturnValue
    @NonNull
    static <T> Streamable<T> fromFuture(@NonNull Future<? extends T> future, long timeout, @NonNull TimeUnit unit) {
        Objects.requireNonNull(future, "future is null");
        Objects.requireNonNull(unit, "unit is null");
        return fromSingle(Single.fromFuture(future, timeout, unit));
    }

    /**
     * Convert an {@link ObservableSource} into a {@code Streamable} sequence, reconciling
     * the source's unbounded push with the pull-based consumption via the given
     * {@link BackpressureStrategy}.
     * @param <T> the element type of the sequence
     * @param source the {@code ObservableSource} to convert
     * @param strategy the strategy applied when the source emits more values than have been pulled
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source} or {@code strategy} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T> Streamable<T> fromObservable(@NonNull ObservableSource<T> source, @NonNull BackpressureStrategy strategy) {
        Objects.requireNonNull(source, "source is null");
        Objects.requireNonNull(strategy, "strategy is null");
        return fromPublisher(Flowable.fromObservable(source, strategy));
    }

    /**
     * Streams all elements of the given {@link Iterable} sequence.
     * @param <T> the element type of the items
     * @param items the iterable of items to stream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code items} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> fromIterable(@NonNull Iterable<? extends T> items) {
        Objects.requireNonNull(items, "items is null");
        return RxJavaPlugins.onAssembly(new StreamableFromIterable<>(items));
    }

    /**
     * Convert a {@link MaybeSource} into a {@code Streamable} and
     * relay its terminal events.
     * <p>
     * The resulting {@code Streamable} will never produce any items.
     * @param <T> the target type of the sequence
     * @param source the source {@code MaybeSource} to convert
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source} is {@code null}
     */
    static <@NonNull T> Streamable<T> fromMaybe(@NonNull MaybeSource<T> source) {
        Objects.requireNonNull(source, "source is null");
        return RxJavaPlugins.onAssembly(new StreamableFromMaybe<T>(source));
    }

    /**
     * Converts an {@link Optional} into a {@code Streamable} that emits the contained item
     * if present or completes empty otherwise.
     * @param <T> the element type of the optional value
     * @param optional the optional value to convert
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code optional} is {@code null}
     * @see #just(Object)
     * @see #empty()
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> fromOptional(@NonNull Optional<T> optional) {
        Objects.requireNonNull(optional, "optional is null");
        return optional.map(Streamable::just).orElseGet(Streamable::empty);
    }

    /**
     * Convert any {@link java.util.concurrent.Flow.Publisher} into a {@code Streamable} sequence.
     * @param <T> the element type
     * @param source Flow.Publisher to convert
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T> Streamable<T> fromPublisher(@NonNull Flow.Publisher<T> source) {
        Objects.requireNonNull(source, "source is null");
        return fromPublisher(source, Executors.newVirtualThreadPerTaskExecutor());
    }

    /**
     * Convert any {@link java.util.concurrent.Flow.Publisher} into a {@code Streamable} sequence.
     * @param <T> the element type
     * @param source Flow.Publisher to convert
     * @param executor where the conversion will run
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source} or {@code executor} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T> Streamable<T> fromPublisher(@NonNull Flow.Publisher<T> source, @NonNull ExecutorService executor) {
        Objects.requireNonNull(source, "source is null");
        Objects.requireNonNull(executor, "executor is null");
        return RxJavaPlugins.onAssembly(new StreamableFromPublisher<>(source, executor));
    }

    /**
     * Returns a {@code Streamable} that invokes the specified {@link Runnable} for each
     * subscriber and then completes without emitting any items, or signals any exception
     * thrown by the runnable.
     * @param <T> the target element type of the sequence
     * @param run the runnable to invoke
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code run} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> fromRunnable(@NonNull Runnable run) {
        Objects.requireNonNull(run, "run is null");
        return fromCompletable(Completable.fromRunnable(run));
    }

    /**
     * Convert a {@link SingleSource} into a {@code Streamable} and
     * relay its terminal events.
     * <p>
     * The resulting {@code Streamable} will never produce any items.
     * @param <T> the target type of the sequence
     * @param source the source {@code SingleSource} to convert
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source} is {@code null}
     */
    static <@NonNull T> Streamable<T> fromSingle(@NonNull SingleSource<T> source) {
        Objects.requireNonNull(source, "source is null");
        return RxJavaPlugins.onAssembly(new StreamableFromSingle<T>(source));
    }

    /**
     * Streams all elements of the given {@link Stream} sequence.
     * @param <T> the element type of the items
     * @param items the stream of items to stream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code items} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> fromStream(@NonNull Stream<? extends T> items) {
        Objects.requireNonNull(items, "items is null");
        return RxJavaPlugins.onAssembly(new StreamableFromStream<>(items));
    }

    /**
     * Returns a {@code Streamable} that, when streamed, invokes the specified {@link Supplier}
     * and emits its returned item, or signals any exception thrown by the supplier.
     * @param <T> the element type of the sequence
     * @param supplier the supplier producing the item
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code supplier} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> fromSupplier(@NonNull Supplier<? extends T> supplier) {
        Objects.requireNonNull(supplier, "supplier is null");
        return fromSingle(Single.fromSupplier(supplier));
    }

    /**
     * Returns a cold, synchronous and stateless generator of items where the generator callback
     * is invoked once per downstream pull and should call exactly one of {@link Emitter#onNext},
     * {@link Emitter#onError} or {@link Emitter#onComplete} per invocation.
     * <p>
     * Signaling multiple {@code onNext} in one invocation makes the operator signal
     * {@link IllegalStateException}.
     * @param <T> the generated value type
     * @param generator the {@code Consumer} invoked once per downstream pull to signal a value
     *                  or a terminal event
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code generator} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    public static <@NonNull T> Streamable<T> generate(@NonNull Consumer<@NonNull Emitter<T>> generator) {
        Objects.requireNonNull(generator, "generator is null");
        return generate(Functions.nullSupplier(), (state, emitter) -> {
            generator.accept(emitter);
            return state;
        }, Functions.emptyConsumer());
    }

    /**
     * Returns a cold, synchronous and stateful generator of items where the generator callback
     * is invoked once per downstream pull with the current state and should call exactly one of
     * {@link Emitter#onNext}, {@link Emitter#onError} or {@link Emitter#onComplete} per invocation.
     * <p>
     * Signaling multiple {@code onNext} in one invocation makes the operator signal
     * {@link IllegalStateException}.
     * @param <T> the generated value type
     * @param <S> the type of the per-streamer state
     * @param initialState the {@code Supplier} of the initial state for each streamer
     * @param generator the {@code Consumer} invoked with the current state once per downstream
     *                  pull to signal a value or a terminal event
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code initialState} or {@code generator} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    public static <@NonNull T, @NonNull S> Streamable<T> generate(@NonNull Supplier<S> initialState,
            @NonNull BiConsumer<S, Emitter<T>> generator) {
        Objects.requireNonNull(initialState, "initialState is null");
        Objects.requireNonNull(generator, "generator is null");
        return generate(initialState, (state, emitter) -> {
            generator.accept(state, emitter);
            return state;
        }, Functions.emptyConsumer());
    }

    /**
     * Returns a cold, synchronous and stateful generator of items where the generator callback
     * is invoked once per downstream pull with the current state and should call exactly one of
     * {@link Emitter#onNext}, {@link Emitter#onError} or {@link Emitter#onComplete} per invocation;
     * the last state is disposed via {@code disposeState} upon termination, error or cancellation.
     * <p>
     * Signaling multiple {@code onNext} in one invocation makes the operator signal
     * {@link IllegalStateException}.
     * @param <T> the generated value type
     * @param <S> the type of the per-streamer state
     * @param initialState the {@code Supplier} of the initial state for each streamer
     * @param generator the {@code Consumer} invoked with the current state once per downstream
     *                  pull to signal a value or a terminal event
     * @param disposeState the {@code Consumer} invoked with the last state when the generator
     *                     terminates the sequence or it gets cancelled
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code initialState}, {@code generator} or {@code disposeState} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    public static <@NonNull T, @NonNull S> Streamable<T> generate(@NonNull Supplier<S> initialState,
            @NonNull BiConsumer<S, Emitter<T>> generator, @NonNull Consumer<? super S> disposeState) {
        Objects.requireNonNull(initialState, "initialState is null");
        Objects.requireNonNull(generator, "generator is null");
        Objects.requireNonNull(disposeState, "disposeState is null");
        return generate(initialState, (state, emitter) -> {
            generator.accept(state, emitter);
            return state;
        }, disposeState);
    }

    /**
     * Returns a cold, synchronous and stateful generator of items where the generator callback
     * is invoked once per downstream pull with the current state and should call exactly one of
     * {@link Emitter#onNext}, {@link Emitter#onError} or {@link Emitter#onComplete} per invocation.
     * <p>
     * Signaling multiple {@code onNext} in one invocation makes the operator signal
     * {@link IllegalStateException}.
     * @param <T> the generated value type
     * @param <S> the type of the per-streamer state
     * @param initialState the {@code Supplier} of the initial state for each streamer
     * @param generator the function invoked with the current state once per downstream pull to
     *                  signal a value or a terminal event and return the next state
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code initialState} or {@code generator} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    public static <@NonNull T, @NonNull S> Streamable<T> generate(@NonNull Supplier<S> initialState,
            @NonNull BiFunction<S, @NonNull Emitter<T>, S> generator) {
        Objects.requireNonNull(initialState, "initialState is null");
        Objects.requireNonNull(generator, "generator is null");
        return generate(initialState, generator, Functions.emptyConsumer());
    }

    /**
     * Returns a cold, synchronous and stateful generator of items where the generator callback
     * is invoked once per downstream pull with the current state and should call exactly one of
     * {@link Emitter#onNext}, {@link Emitter#onError} or {@link Emitter#onComplete} per invocation;
     * the last state is disposed via {@code disposeState} upon termination, error or cancellation.
     * <p>
     * Signaling multiple {@code onNext} in one invocation makes the operator signal
     * {@link IllegalStateException}.
     * @param <T> the generated value type
     * @param <S> the type of the per-streamer state
     * @param initialState the {@code Supplier} of the initial state for each streamer
     * @param generator the function invoked with the current state once per downstream pull to
     *                  signal a value or a terminal event and return the next state
     * @param disposeState the {@code Consumer} invoked with the last state when the generator
     *                     terminates the sequence or it gets cancelled
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code initialState}, {@code generator} or {@code disposeState} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    public static <@NonNull T, @NonNull S> Streamable<T> generate(@NonNull Supplier<S> initialState,
            @NonNull BiFunction<S, @NonNull Emitter<T>, S> generator, @NonNull Consumer<? super S> disposeState) {
        Objects.requireNonNull(initialState, "initialState is null");
        Objects.requireNonNull(generator, "generator is null");
        Objects.requireNonNull(disposeState, "disposeState is null");
        return RxJavaPlugins.onAssembly(new StreamableGenerate<>(initialState, generator, disposeState));
    }

    /**
     * Constructs a {@code Streamable} that emits an ever increasing number every given period,
     * where the first item is emitted after the same period.
     * <p>
     * The emissions happen on the {@link Schedulers#computation() computation} scheduler.
     * <p>
     * If there are processing delays, this source may emit multiple queued up items in a quick succession.
     * @param period the period of how often emit the next item
     * @param unit the time unit of the period
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @see #intervalRange(long, long, long, long, TimeUnit)
     */
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @CheckReturnValue
    @NonNull
    static Streamable<Long> interval(long period, TimeUnit unit) {
        Objects.requireNonNull(unit, "unit is null");
        return intervalRange(0, Long.MAX_VALUE, Math.max(0L, period), Math.max(0L, period), unit);
    }

    /**
     * Constructs a {@code Streamable} that emits an ever increasing number every given period,
     * where the first item is emitted after the same period.
     * <p>
     * If there are processing delays, this source may emit multiple queued up items in a quick succession.
     * @param period the period of how often emit the next item
     * @param unit the time unit of the period
     * @param scheduler the scheduler to use for the timed waiting
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @see #intervalRange(long, long, long, long, TimeUnit, Scheduler)
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    static Streamable<Long> interval(long period, TimeUnit unit, Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return intervalRange(0, Long.MAX_VALUE, Math.max(0L, period), Math.max(0L, period), unit, scheduler);
    }

    /**
     * Constructs a {@code Streamable} that after the initial delay, starts emitting an ever increasing
     * numbers with the given period.
     * <p>
     * The emissions happen on the {@link Schedulers#computation() computation} scheduler.
     * <p>
     * If there are processing delays, this source may emit multiple queued up items in a quick succession.
     * @param initialDelay the time to delay before the {@code 0} item is emitted
     * @param period the period of how often emit the next item
     * @param unit the time unit for both {@code initialDelay} and {@code period}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @see #intervalRange(long, long, long, long, TimeUnit)
     */
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @CheckReturnValue
    @NonNull
    static Streamable<Long> interval(long initialDelay, long period, TimeUnit unit) {
        Objects.requireNonNull(unit, "unit is null");
        return intervalRange(0, Long.MAX_VALUE, Math.max(0L, initialDelay), Math.max(0L, period), unit);
    }

    /**
     * Constructs a {@code Streamable} that after the initial delay, starts emitting an ever increasing
     * numbers with the given period.
     * <p>
     * If there are processing delays, this source may emit multiple queued up items in a quick succession.
     * @param initialDelay the time to delay before the {@code 0} item is emitted
     * @param period the period of how often emit the next item
     * @param unit the time unit for both {@code initialDelay} and {@code period}
     * @param scheduler the scheduler to use for the timed waiting
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @see #intervalRange(long, long, long, long, TimeUnit, Scheduler)
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    static Streamable<Long> interval(long initialDelay, long period, TimeUnit unit, Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return intervalRange(0, Long.MAX_VALUE, Math.max(0L, initialDelay), Math.max(0L, period), unit, scheduler);
    }

    /**
     * Constructs a {@code Streamable} that after the initial delay, starts emitting an ever increasing
     * numbers from {@code start} up to {@code start + count} exclusive with the given period.
     * <p>
     * If there are processing delays, this source may emit multiple queued up items in a quick succession.
     * @param start the first long value to emit
     * @param count the number of items to emit, use {@link Long#MAX_VALUE} for an unlimited range
     * @param initialDelay the time to delay before the {@code start} item is emitted
     * @param period the period of how often emit the next item
     * @param unit the time unit for both {@code initialDelay} and {@code period}
     * @param scheduler the scheduler to use for the timed waiting
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code count} is negative
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    static Streamable<Long> intervalRange(long start, long count,
            long initialDelay, long period, TimeUnit unit, Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        if (count < 0) {
            throw new IllegalArgumentException("count >= 0 required but it was " + count);
        }

        long end = start + (count - 1);
        if (start > 0 && end < 0) {
            throw new IllegalArgumentException("Overflow! start + count is bigger than Long.MAX_VALUE");
        }

        return RxJavaPlugins.onAssembly(new StreamableIntervalRange(start, count, initialDelay, period, unit, scheduler, null));
    }

    /**
     * Constructs a {@code Streamable} that after the initial delay, starts emitting an ever increasing
     * numbers from {@code start} up to {@code start + count} exclusive with the given period.
     * <p>
     * If the provided {@link ExecutorService} is a {@link ScheduledExecutorService}, its
     * {@link ScheduledExecutorService#scheduleAtFixedRate(Runnable, long, long, TimeUnit)} will be used.
     * Otherwise, a plain {@code ExecutorService} will be wrapped via {@link Schedulers#from(Executor)}.
     * <p>
     * If there are processing delays, this source may emit multiple queued up items in a quick succession.
     * @param start the first long value to emit
     * @param count the number of items to emit, use {@link Long#MAX_VALUE} for an unlimited range
     * @param initialDelay the time to delay before the {@code start} item is emitted
     * @param period the period of how often emit the next item
     * @param unit the time unit for both {@code initialDelay} and {@code period}
     * @param executor the executor to use
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code executor} is {@code null}
     * @throws IllegalArgumentException if {@code count} is negative
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    static Streamable<Long> intervalRange(long start, long count,
            long initialDelay, long period, TimeUnit unit, ExecutorService executor) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(executor, "executor is null");
        if (count < 0) {
            throw new IllegalArgumentException("count >= 0 required but it was " + count);
        }

        long end = start + (count - 1);
        if (start > 0 && end < 0) {
            throw new IllegalArgumentException("Overflow! start + count is bigger than Long.MAX_VALUE");
        }
        return RxJavaPlugins.onAssembly(new StreamableIntervalRange(start, count, initialDelay, period, unit, null, executor));
    }

    /**
     * Constructs a {@code Streamable} that after the initial delay, starts emitting an ever increasing
     * numbers from {@code start} up to {@code start + count} exclusive with the given period.
     * <p>
     * The emissions happen on the {@link Schedulers#computation() computation} scheduler.
     * <p>
     * If there are processing delays, this source may emit multiple queued up items in a quick succession.
     * @param start the first long value to emit
     * @param count the number of items to emit, use {@link Long#MAX_VALUE} for an unlimited range
     * @param initialDelay the time to delay before the {@code start} item is emitted
     * @param period the period of how often emit the next item
     * @param unit the time unit for both {@code initialDelay} and {@code period}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @throws IllegalArgumentException if {@code count} is negative
     */
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @CheckReturnValue
    @NonNull
    static Streamable<Long> intervalRange(long start, long count,
            long initialDelay, long period, TimeUnit unit) {
        return intervalRange(start, count, initialDelay, period, unit, Schedulers.computation());
    }

    /**
     * Returns a single-element {@code Streamable} that produces the constant item and completes.
     * @param <T> the element type
     * @param item the constant item to produce
     * @return the {@code Streamable} instance
     * @throws NullPointerException if {@code item} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> just(@NonNull T item) {
        Objects.requireNonNull(item, "item is null");
        return RxJavaPlugins.onAssembly(new StreamableJust<>(item));
    }

    /**
     * Returns a {@code Streamable} that produces the given two items in order and completes.
     * @param <T> the element type
     * @param item1 the first item to produce
     * @param item2 the second item to produce
     * @return the {@code Streamable} instance
     * @throws NullPointerException if {@code item1} or {@code item2} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> just(@NonNull T item1, @NonNull T item2) {
        Objects.requireNonNull(item1, "item1 is null");
        Objects.requireNonNull(item2, "item2 is null");
        return fromArray(item1, item2);
    }

    /**
     * Returns a {@code Streamable} that produces the given three items in order and completes.
     * @param <T> the element type
     * @param item1 the first item to produce
     * @param item2 the second item to produce
     * @param item3 the third item to produce
     * @return the {@code Streamable} instance
     * @throws NullPointerException if {@code item1}, {@code item2} or {@code item3} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> just(@NonNull T item1, @NonNull T item2, @NonNull T item3) {
        Objects.requireNonNull(item1, "item1 is null");
        Objects.requireNonNull(item2, "item2 is null");
        Objects.requireNonNull(item3, "item3 is null");
        return fromArray(item1, item2, item3);
    }

    /**
     * Returns a {@code Streamable} that produces the given four items in order and completes.
     * @param <T> the element type
     * @param item1 the first item to produce
     * @param item2 the second item to produce
     * @param item3 the third item to produce
     * @param item4 the fourth item to produce
     * @return the {@code Streamable} instance
     * @throws NullPointerException if {@code item1}, {@code item2}, {@code item3} or {@code item4} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> just(@NonNull T item1, @NonNull T item2, @NonNull T item3, @NonNull T item4) {
        Objects.requireNonNull(item1, "item1 is null");
        Objects.requireNonNull(item2, "item2 is null");
        Objects.requireNonNull(item3, "item3 is null");
        Objects.requireNonNull(item4, "item4 is null");
        return fromArray(item1, item2, item3, item4);
    }

    /**
     * Returns a {@code Streamable} that produces the given five items in order and completes.
     * @param <T> the element type
     * @param item1 the first item to produce
     * @param item2 the second item to produce
     * @param item3 the third item to produce
     * @param item4 the fourth item to produce
     * @param item5 the fifth item to produce
     * @return the {@code Streamable} instance
     * @throws NullPointerException if {@code item1}, {@code item2}, {@code item3}, {@code item4} or {@code item5} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> just(@NonNull T item1, @NonNull T item2, @NonNull T item3, @NonNull T item4, @NonNull T item5) {
        Objects.requireNonNull(item1, "item1 is null");
        Objects.requireNonNull(item2, "item2 is null");
        Objects.requireNonNull(item3, "item3 is null");
        Objects.requireNonNull(item4, "item4 is null");
        Objects.requireNonNull(item5, "item5 is null");
        return fromArray(item1, item2, item3, item4, item5);
    }

    /**
     * Returns a {@code Streamable} that produces the given six items in order and completes.
     * @param <T> the element type
     * @param item1 the first item to produce
     * @param item2 the second item to produce
     * @param item3 the third item to produce
     * @param item4 the fourth item to produce
     * @param item5 the fifth item to produce
     * @param item6 the sixth item to produce
     * @return the {@code Streamable} instance
     * @throws NullPointerException if {@code item1}, {@code item2}, {@code item3}, {@code item4}, {@code item5} or {@code item6} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> just(@NonNull T item1, @NonNull T item2, @NonNull T item3, @NonNull T item4, @NonNull T item5, @NonNull T item6) {
        Objects.requireNonNull(item1, "item1 is null");
        Objects.requireNonNull(item2, "item2 is null");
        Objects.requireNonNull(item3, "item3 is null");
        Objects.requireNonNull(item4, "item4 is null");
        Objects.requireNonNull(item5, "item5 is null");
        Objects.requireNonNull(item6, "item6 is null");
        return fromArray(item1, item2, item3, item4, item5, item6);
    }

    /**
     * Returns a {@code Streamable} that produces the given seven items in order and completes.
     * @param <T> the element type
     * @param item1 the first item to produce
     * @param item2 the second item to produce
     * @param item3 the third item to produce
     * @param item4 the fourth item to produce
     * @param item5 the fifth item to produce
     * @param item6 the sixth item to produce
     * @param item7 the seventh item to produce
     * @return the {@code Streamable} instance
     * @throws NullPointerException if {@code item1}, {@code item2}, {@code item3}, {@code item4},
     *                              {@code item5}, {@code item6} or {@code item7} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> just(@NonNull T item1, @NonNull T item2, @NonNull T item3, @NonNull T item4, @NonNull T item5, @NonNull T item6, @NonNull T item7) {
        Objects.requireNonNull(item1, "item1 is null");
        Objects.requireNonNull(item2, "item2 is null");
        Objects.requireNonNull(item3, "item3 is null");
        Objects.requireNonNull(item4, "item4 is null");
        Objects.requireNonNull(item5, "item5 is null");
        Objects.requireNonNull(item6, "item6 is null");
        Objects.requireNonNull(item7, "item7 is null");
        return fromArray(item1, item2, item3, item4, item5, item6, item7);
    }

    /**
     * Returns a {@code Streamable} that produces the given eight items in order and completes.
     * @param <T> the element type
     * @param item1 the first item to produce
     * @param item2 the second item to produce
     * @param item3 the third item to produce
     * @param item4 the fourth item to produce
     * @param item5 the fifth item to produce
     * @param item6 the sixth item to produce
     * @param item7 the seventh item to produce
     * @param item8 the eighth item to produce
     * @return the {@code Streamable} instance
     * @throws NullPointerException if {@code item1}, {@code item2}, {@code item3}, {@code item4},
     *                              {@code item5}, {@code item6}, {@code item7} or {@code item8} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> just(@NonNull T item1, @NonNull T item2, @NonNull T item3, @NonNull T item4,
            @NonNull T item5, @NonNull T item6, @NonNull T item7, @NonNull T item8) {
        Objects.requireNonNull(item1, "item1 is null");
        Objects.requireNonNull(item2, "item2 is null");
        Objects.requireNonNull(item3, "item3 is null");
        Objects.requireNonNull(item4, "item4 is null");
        Objects.requireNonNull(item5, "item5 is null");
        Objects.requireNonNull(item6, "item6 is null");
        Objects.requireNonNull(item7, "item7 is null");
        Objects.requireNonNull(item8, "item8 is null");
        return fromArray(item1, item2, item3, item4, item5, item6, item7, item8);
    }

    /**
     * Returns a {@code Streamable} that produces the given nine items in order and completes.
     * @param <T> the element type
     * @param item1 the first item to produce
     * @param item2 the second item to produce
     * @param item3 the third item to produce
     * @param item4 the fourth item to produce
     * @param item5 the fifth item to produce
     * @param item6 the sixth item to produce
     * @param item7 the seventh item to produce
     * @param item8 the eighth item to produce
     * @param item9 the ninth item to produce
     * @return the {@code Streamable} instance
     * @throws NullPointerException if {@code item1}, {@code item2}, {@code item3}, {@code item4},
     *                              {@code item5}, {@code item6}, {@code item7}, {@code item8} or {@code item9} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> just(@NonNull T item1, @NonNull T item2, @NonNull T item3, @NonNull T item4,
            @NonNull T item5, @NonNull T item6, @NonNull T item7, @NonNull T item8, @NonNull T item9) {
        Objects.requireNonNull(item1, "item1 is null");
        Objects.requireNonNull(item2, "item2 is null");
        Objects.requireNonNull(item3, "item3 is null");
        Objects.requireNonNull(item4, "item4 is null");
        Objects.requireNonNull(item5, "item5 is null");
        Objects.requireNonNull(item6, "item6 is null");
        Objects.requireNonNull(item7, "item7 is null");
        Objects.requireNonNull(item8, "item8 is null");
        Objects.requireNonNull(item9, "item9 is null");
        return fromArray(item1, item2, item3, item4, item5, item6, item7, item8, item9);
    }

    /**
     * Returns a {@code Streamable} that produces the given ten items in order and completes.
     * @param <T> the element type
     * @param item1 the first item to produce
     * @param item2 the second item to produce
     * @param item3 the third item to produce
     * @param item4 the fourth item to produce
     * @param item5 the fifth item to produce
     * @param item6 the sixth item to produce
     * @param item7 the seventh item to produce
     * @param item8 the eighth item to produce
     * @param item9 the ninth item to produce
     * @param item10 the tenth item to produce
     * @return the {@code Streamable} instance
     * @throws NullPointerException if {@code item1}, {@code item2}, {@code item3}, {@code item4}, {@code item5},
     *                              {@code item6}, {@code item7}, {@code item8}, {@code item9} or {@code item10} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> just(@NonNull T item1, @NonNull T item2, @NonNull T item3, @NonNull T item4,
            @NonNull T item5, @NonNull T item6, @NonNull T item7, @NonNull T item8, @NonNull T item9, @NonNull T item10) {
        Objects.requireNonNull(item1, "item1 is null");
        Objects.requireNonNull(item2, "item2 is null");
        Objects.requireNonNull(item3, "item3 is null");
        Objects.requireNonNull(item4, "item4 is null");
        Objects.requireNonNull(item5, "item5 is null");
        Objects.requireNonNull(item6, "item6 is null");
        Objects.requireNonNull(item7, "item7 is null");
        Objects.requireNonNull(item8, "item8 is null");
        Objects.requireNonNull(item9, "item9 is null");
        Objects.requireNonNull(item10, "item10 is null");
        return fromArray(item1, item2, item3, item4, item5, item6, item7, item8, item9, item10);
    }

    /**
     * Merges the items of the given {@code Streamable} sequences together: every item of every
     * source is signaled as it arrives (first-come-first-served across the sources), and the
     * sequence completes when all sources have completed and their items have been delivered.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * items per source, with all sources running concurrently. A source failure terminates the
     * whole sequence immediately.
     * @param <T> the common element type of the sequences
     * @param sources the {@link Iterable} sequence of the source {@code Streamable}s
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T> Streamable<T> merge(Iterable<? extends Streamable<? extends T>> sources) {
        Objects.requireNonNull(sources, "sources is null");
        return RxJavaPlugins.onAssembly(new StreamableMerge<>(sources, null,
                StandardConcurrentBufferedConfig.MAX_DEFAULT));
    }

    /**
     * Merges the items of the given {@code Streamable} sequences together: every item of every
     * source is signaled as it arrives (first-come-first-served across the sources), and the
     * sequence completes when all sources have completed and their items have been delivered.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to
     * {@link StandardConcurrentBufferedConfig#bufferSize() config.bufferSize()} items per source,
     * with at most {@link StandardConcurrentBufferedConfig#maxConcurrency() config.maxConcurrency()}
     * sources running concurrently: the sources are activated in the {@code sources} order and the
     * next one starts as a running one completes. The
     * {@link StandardConcurrentBufferedConfig#errorMode() config.errorMode()} governs error
     * handling: {@code IMMEDIATE} terminates at the failure and disposes the running sources,
     * {@code END} and {@code BOUNDARY} keep relaying the remaining sources and relay the error
     * when the sequence would otherwise complete.
     * @param <T> the common element type of the sequences
     * @param sources the {@link Iterable} sequence of the source {@code Streamable}s
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T> Streamable<T> merge(Iterable<? extends Streamable<? extends T>> sources,
            @NonNull StandardConcurrentBufferedConfig config) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableMerge<>(sources, null, config));
    }

    /**
     * Merges the items of the {@code Streamable} sequences the given sequence of sequences
     * produces: every item of every source is signaled as it arrives (first-come-first-served
     * across the sources), and the sequence completes when the outer sequence and all its sources
     * have completed and their items have been delivered.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * items per source, with all sources running concurrently: the outer sequence is consumed as
     * sources keep activating. A source failure terminates the whole sequence immediately.
     * @param <T> the common element type of the inner and resulting sequences
     * @param sources the sequence of {@code Streamable} sequences to merge
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T> Streamable<T> merge(Streamable<? extends Streamable<? extends T>> sources) {
        Objects.requireNonNull(sources, "sources is null");
        return RxJavaPlugins.onAssembly(new StreamableMerge<>(null, sources,
                StandardConcurrentBufferedConfig.MAX_DEFAULT));
    }

    /**
     * Merges the items of the {@code Streamable} sequences the given sequence of sequences
     * produces: every item of every source is signaled as it arrives (first-come-first-served
     * across the sources), and the sequence completes when the outer sequence and all its sources
     * have completed and their items have been delivered.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to
     * {@link StandardConcurrentBufferedConfig#bufferSize() config.bufferSize()} items per source,
     * with at most {@link StandardConcurrentBufferedConfig#maxConcurrency() config.maxConcurrency()}
     * sources running concurrently: the outer sequence is consumed only while sources keep
     * activating. The {@link StandardConcurrentBufferedConfig#errorMode() config.errorMode()}
     * governs error handling: {@code IMMEDIATE} terminates at the failure and disposes the
     * running sources, {@code END} and {@code BOUNDARY} keep relaying the remaining sources and
     * relay the error when the sequence would otherwise complete.
     * @param <T> the common element type of the inner and resulting sequences
     * @param sources the sequence of {@code Streamable} sequences to merge
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T> Streamable<T> merge(Streamable<? extends Streamable<? extends T>> sources,
            @NonNull StandardConcurrentBufferedConfig config) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableMerge<>(null, sources, config));
    }

    /**
     * Merges the items of the given {@code Streamable} sequences together: every item of every
     * source is signaled as it arrives (first-come-first-served across the sources), and the
     * sequence completes when all sources have completed and their items have been delivered.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * items per source, with all sources running concurrently. A source failure terminates the
     * whole sequence immediately.
     * @param <T> the common element type of the sequences
     * @param sources the array of the source {@code Streamable}s
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} is {@code null}
     */
    @SafeVarargs
    @CheckReturnValue
    @NonNull
    static <T> Streamable<T> mergeArray(Streamable<? extends T>... sources) {
        Objects.requireNonNull(sources, "sources is null");
        return merge(Arrays.asList(sources));
    }

    /**
     * Merges the items of the given {@code Streamable} sequences together: every item of every
     * source is signaled as it arrives (first-come-first-served across the sources), and the
     * sequence completes when all sources have completed and their items have been delivered.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to
     * {@link StandardConcurrentBufferedConfig#bufferSize() config.bufferSize()} items per source,
     * with at most {@link StandardConcurrentBufferedConfig#maxConcurrency() config.maxConcurrency()}
     * sources running concurrently: the sources are activated in the {@code sources} order and the
     * next one starts as a running one completes. The
     * {@link StandardConcurrentBufferedConfig#errorMode() config.errorMode()} governs error
     * handling: {@code IMMEDIATE} terminates at the failure and disposes the running sources,
     * {@code END} and {@code BOUNDARY} keep relaying the remaining sources and relay the error
     * when the sequence would otherwise complete.
     * @param <T> the common element type of the sequences
     * @param config the configuration record for this operator
     * @param sources the array of the source {@code Streamable}s
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} or {@code config} is {@code null}
     */
    @SafeVarargs
    @CheckReturnValue
    @NonNull
    static <T> Streamable<T> mergeArray(@NonNull StandardConcurrentBufferedConfig config,
            Streamable<? extends T>... sources) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(config, "config is null");
        return merge(Arrays.asList(sources), config);
    }

    /**
     * Merges the items of the current sequence with the items of the given {@code Streamable}:
     * every item of either sequence is signaled as it arrives (first-come-first-served between
     * the two), and the sequence completes when both sources have completed and their items have
     * been delivered.
     * <p>
     * Each source is consumed ahead of the downstream pulls, up to the default buffer size of
     * items per source, with both sources running concurrently. A source failure terminates the
     * whole sequence immediately.
     * @param other the {@code Streamable} whose items to merge with the current sequence
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> mergeWith(@NonNull Streamable<? extends T> other) {
        Objects.requireNonNull(other, "other is null");
        return merge(Streamable.just(this, other));
    }

    /**
     * Merges the items of the current sequence with the success value of the given
     * {@link SingleSource}: the value can be interleaved at any point of the current sequence,
     * and the sequence completes when the current sequence has completed and the value has been
     * delivered.
     * @param other the {@code SingleSource} whose success value to merge with the current
     *              sequence
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> mergeWith(@NonNull SingleSource<? extends T> other) {
        Objects.requireNonNull(other, "other is null");
        return merge(Streamable.just(this, fromSingle(other)));
    }

    /**
     * Merges the items of the current sequence with the success value of the given
     * {@link MaybeSource} or completes when both sources have completed normally if the
     * {@code MaybeSource} is empty: the value can be interleaved at any point of the current
     * sequence.
     * @param other the {@code MaybeSource} whose success value to merge with the current
     *              sequence or whose completion to await
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> mergeWith(@NonNull MaybeSource<? extends T> other) {
        Objects.requireNonNull(other, "other is null");
        return merge(Streamable.just(this, fromMaybe(other)));
    }

    /**
     * Relays the items of the current sequence and completes only when the given
     * {@link CompletableSource} completes as well.
     * @param other the {@code CompletableSource} to await for completion
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> mergeWith(@NonNull CompletableSource other) {
        Objects.requireNonNull(other, "other is null");
        return merge(Streamable.just(this, fromCompletable(other)));
    }

    /**
     * Returns an {@code Streamable} that never produces an item and never terminates.
     * @param <T> the element type
     * @return the {@code Streamable} instance
     */
    @SuppressWarnings("unchecked")
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> never() {
        return RxJavaPlugins.onAssembly((Streamable<T>)StreamableNever.INSTANCE);
    }

    /**
     * Emits elements from start up to start + count exclusive.
     * @param start the start element
     * @param count the number of elements to emit
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is negative
     */
    @CheckReturnValue
    @NonNull
    static Streamable<Integer> range(int start, int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count >= 0 required but it was " + count);
        } else
        if (count == 0) {
            return empty();
        } else
        if (count == 1) {
            return just(start);
        } else
        if ((long)start + (count - 1) > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Integer overflow");
        }
        return RxJavaPlugins.onAssembly(new StreamableRange(start, count));
    }

    /**
     * Emits elements from start up to start + count exclusive.
     * @param start the start element
     * @param count the number of elements to emit
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is negative
     */
    @CheckReturnValue
    @NonNull
    static Streamable<Long> rangeLong(long start, long count) {
        if (count < 0) {
            throw new IllegalArgumentException("count >= 0 required but it was " + count);
        }

        if (count == 0) {
            return empty();
        }

        if (count == 1) {
            return just(start);
        }

        long end = start + (count - 1);
        if (start > 0 && end < 0) {
            throw new IllegalArgumentException("Overflow! start + count is bigger than Long.MAX_VALUE");
        }
        return RxJavaPlugins.onAssembly(new StreamableRangeLong(start, count));
    }

    /**
     * Signals a single 0L and completes after the given delay amount of time.
     * @param delay the amount to delay the signaling of a single item
     * @param unit the time unit
     * @param scheduler where the timed delay should happen
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    static Streamable<Long> timer(long delay, TimeUnit unit, Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return RxJavaPlugins.onAssembly(new StreamableTimer(delay, unit, scheduler, null));
    }

    /**
     * Signals a single 0L and completes after the given delay amount of time.
     * <p>
     * If the {@code executor} is a {@link ScheduledExecutorService}, the operator will use
     * its {@link ScheduledExecutorService#schedule(Runnable, long, TimeUnit)} method.
     * Otherwise, the {@link ExecutorService#submit(Callable)} will be invoked with an upfront
     * {@link TimeUnit#sleep(long)}.
     * @param delay the amount to delay the signaling of a single item
     * @param unit the time unit
     * @param executor where the timed delay should happen
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code executor} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    static Streamable<Long> timer(long delay, TimeUnit unit, ExecutorService executor) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(executor, "executor is null");
        return RxJavaPlugins.onAssembly(new StreamableTimer(delay, unit, null, executor));
    }

    /**
     * Signals a single 0L and completes after the given delay amount of time.
     * <p>
     * The signal happens on the {@link Schedulers#computation() computation} scheduler.
     * @param delay the amount to delay the signaling of a single item
     * @param unit the time unit
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @CheckReturnValue
    @NonNull
    static Streamable<Long> timer(long delay, TimeUnit unit) {
        return timer(delay, unit, Schedulers.computation());
    }

    /**
     * For each incoming streamer, this operator creates a resource, then
     * uses that resource to create the actual {@code Streamable} instance to
     * stream value of and then uses a cleaner callback to dissolve the resource
     * once the {@code Streamable} terminated.
     * @param <T> the element type of the sequence
     * @param <R> the resource type
     * @param resourceSupplier supplies a resource object per {@link #stream(StreamerCancellation)} call
     * @param resourceMapper maps the supplied resource into a {@code Streamable} source
     * @param resourceCleaner cleans up the supplied resource
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code resourceSupplier} or {@code resourceMapper}
     *                              or {@code resourceCleaner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T, R> Streamable<T> using(Supplier<? extends R> resourceSupplier,
            Function<? super R, ? extends Streamable<? extends T>> resourceMapper,
            Consumer<? super R> resourceCleaner) {
        Objects.requireNonNull(resourceSupplier, "resourceSupplier is null");
        Objects.requireNonNull(resourceMapper, "resourceMapper is null");
        Objects.requireNonNull(resourceCleaner, "resourceCleaner is null");
        return RxJavaPlugins.onAssembly(new StreamableUsing<>(resourceSupplier, resourceMapper, resourceCleaner));
    }

    /**
     * For each incoming streamer, this operator creates a resource, then
     * uses that resource to create the actual {@code Streamable} instance to
     * stream value of and then uses a cleaner callback to dissolve the resource
     * once the {@code Streamable} terminated.
     * <p>
     * With {@code eager} set, the resource is cleaned up before the terminal
     * outcome of the source is relayed to the consumer: a cleanup crash on the
     * completion path replaces the completion with that crash and on the error
     * path it is combined with the upstream failure. Otherwise the cleanup runs
     * when the consumer finishes the stream.
     * @param <T> the element type of the sequence
     * @param <R> the resource type
     * @param resourceSupplier supplies a resource object per {@link #stream(StreamerCancellation)} call
     * @param sourceSupplier maps the supplied resource into a {@code Streamable} source
     * @param resourceCleanup cleans up the supplied resource
     * @param eager if {@code true}, the resource is cleaned up before the terminal
     *              outcome is relayed, if {@code false} the cleanup runs when the
     *              consumer finishes the stream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code resourceSupplier} or {@code sourceSupplier}
     *                              or {@code resourceCleanup} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T, R> Streamable<T> using(Supplier<? extends R> resourceSupplier,
            Function<? super R, ? extends Streamable<? extends T>> sourceSupplier,
            Consumer<? super R> resourceCleanup, boolean eager) {
        Objects.requireNonNull(resourceSupplier, "resourceSupplier is null");
        Objects.requireNonNull(sourceSupplier, "sourceSupplier is null");
        Objects.requireNonNull(resourceCleanup, "resourceCleanup is null");
        return RxJavaPlugins.onAssembly(eager
                ? new StreamableUsingEager<>(resourceSupplier, sourceSupplier, resourceCleanup)
                : new StreamableUsing<>(resourceSupplier, sourceSupplier, resourceCleanup));
    }

    /**
     * Takes the next element from each source {@code Streamable} and emits them a a single
     * row of {@link List}.
     * <p>
     * If any of the sources is shorter than the rest or any of them fails, the
     * sequence is completed early normally or with an exception, respectively.
     * @param <T> the common element type of the sequences
     * @param sources the {@link Iterable} sequence of the source {@code Streamable}s
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T> Streamable<List<T>> zip(Iterable<? extends Streamable<? extends T>> sources) {
        Objects.requireNonNull(sources, "sources is null");
        return RxJavaPlugins.onAssembly(new StreamableZip<>(sources));
    }

    /**
     * Zips the items of the given {@code Streamable} sequences together: the {@code n}-th result
     * item is produced by applying the {@code zipper} to the array of the {@code n}-th item of
     * each source, and the shortest source determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to the default buffer size of items per
     * source. If a source completed and its buffered items ran out, the sequence terminates,
     * discarding the still buffered items of the other sources.
     * @param <T> the common element type of the sequences
     * @param <R> the result value type
     * @param sources the {@link Iterable} sequence of the source {@code Streamable}s
     * @param zipper the function receiving the array of one item per source and returning the
     *               item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} or {@code zipper} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T, R> Streamable<R> zip(Iterable<? extends Streamable<? extends T>> sources,
            @NonNull Function<? super Object[], ? extends R> zipper) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(zipper, "zipper is null");
        return RxJavaPlugins.onAssembly(new StreamableZipWith<>(sources, zipper, StandardBufferedConfig.DEFAULT));
    }

    /**
     * Zips the items of the given {@code Streamable} sequences together: the {@code n}-th result
     * item is produced by applying the {@code zipper} to the array of the {@code n}-th item of
     * each source, and the shortest source determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to
     * {@link StandardBufferedConfig#bufferSize() config.bufferSize()} items per source. If a
     * source completed and its buffered items ran out, the sequence terminates, discarding the
     * still buffered items of the other sources. The
     * {@link StandardBufferedConfig#errorMode() config.errorMode()} governs error handling:
     * {@code IMMEDIATE} terminates at the failure, {@code END} and {@code BOUNDARY} keep zipping
     * the items buffered by the failing source and relay the error when the sequence would
     * otherwise complete.
     * @param <T> the common element type of the sequences
     * @param <R> the result value type
     * @param sources the {@link Iterable} sequence of the source {@code Streamable}s
     * @param zipper the function receiving the array of one item per source and returning the
     *               item to signal downstream
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources}, {@code zipper} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T, R> Streamable<R> zip(Iterable<? extends Streamable<? extends T>> sources,
            @NonNull Function<? super Object[], ? extends R> zipper,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(zipper, "zipper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableZipWith<>(sources, zipper, config));
    }

    /**
     * Zips the items of the two {@code Streamable} sequences together: the {@code n}-th result
     * item is produced by applying the {@code zipper} to the {@code n}-th item of each source,
     * and the shortest source determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to the default buffer size of items per
     * source. If a source completed and its buffered items ran out, the sequence terminates,
     * discarding the still buffered items of the other source.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param zipper the function receiving one item from each source and returning the item to
     *               signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2} or {@code zipper} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, R> Streamable<R> zip(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull BiFunction<? super T1, ? super T2, ? extends R> zipper) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(zipper, "zipper is null");
        return RxJavaPlugins.onAssembly(new StreamableZipWith<>(List.of(source1, source2),
                StreamableZipWith.zipper2(zipper), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Zips the items of the two {@code Streamable} sequences together: the {@code n}-th result
     * item is produced by applying the {@code zipper} to the {@code n}-th item of each source,
     * and the shortest source determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to
     * {@link StandardBufferedConfig#bufferSize() config.bufferSize()} items per source. If a
     * source completed and its buffered items ran out, the sequence terminates, discarding the
     * still buffered items of the other source. The
     * {@link StandardBufferedConfig#errorMode() config.errorMode()} governs error handling:
     * {@code IMMEDIATE} terminates at the failure, {@code END} and {@code BOUNDARY} keep zipping
     * the items buffered by the failing source and relay the error when the sequence would
     * otherwise complete.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param zipper the function receiving one item from each source and returning the item to
     *               signal downstream
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code zipper} or
     *                              {@code config} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, R> Streamable<R> zip(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull BiFunction<? super T1, ? super T2, ? extends R> zipper,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(zipper, "zipper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableZipWith<>(List.of(source1, source2),
                StreamableZipWith.zipper2(zipper), config));
    }

    /**
     * Zips the items of the three {@code Streamable} sequences together: the {@code n}-th result
     * item is produced by applying the {@code zipper} to the {@code n}-th item of each source,
     * and the shortest source determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to the default buffer size of items per
     * source. If a source completed and its buffered items ran out, the sequence terminates,
     * discarding the still buffered items of the other sources.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param zipper the function receiving one item from each source and returning the item to
     *               signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3} or
     *                              {@code zipper} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, R> Streamable<R> zip(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Function3<? super T1, ? super T2, ? super T3, ? extends R> zipper) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(zipper, "zipper is null");
        return RxJavaPlugins.onAssembly(new StreamableZipWith<>(List.of(source1, source2, source3),
                StreamableZipWith.zipper3(zipper), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Zips the items of the four {@code Streamable} sequences together: the {@code n}-th result
     * item is produced by applying the {@code zipper} to the {@code n}-th item of each source,
     * and the shortest source determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to the default buffer size of items per
     * source. If a source completed and its buffered items ran out, the sequence terminates,
     * discarding the still buffered items of the other sources.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <T4> the element type of the fourth source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param source4 the fourth source {@code Streamable}
     * @param zipper the function receiving one item from each source and returning the item to
     *               signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3},
     *                              {@code source4} or {@code zipper} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, T4, R> Streamable<R> zip(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Streamable<? extends T4> source4,
            @NonNull Function4<? super T1, ? super T2, ? super T3, ? super T4, ? extends R> zipper) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(source4, "source4 is null");
        Objects.requireNonNull(zipper, "zipper is null");
        return RxJavaPlugins.onAssembly(new StreamableZipWith<>(List.of(source1, source2, source3, source4),
                StreamableZipWith.zipper4(zipper), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Zips the items of the five {@code Streamable} sequences together: the {@code n}-th result
     * item is produced by applying the {@code zipper} to the {@code n}-th item of each source,
     * and the shortest source determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to the default buffer size of items per
     * source. If a source completed and its buffered items ran out, the sequence terminates,
     * discarding the still buffered items of the other sources.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <T4> the element type of the fourth source
     * @param <T5> the element type of the fifth source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param source4 the fourth source {@code Streamable}
     * @param source5 the fifth source {@code Streamable}
     * @param zipper the function receiving one item from each source and returning the item to
     *               signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3},
     *                              {@code source4}, {@code source5} or {@code zipper} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, T4, T5, R> Streamable<R> zip(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Streamable<? extends T4> source4,
            @NonNull Streamable<? extends T5> source5,
            @NonNull Function5<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? extends R> zipper) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(source4, "source4 is null");
        Objects.requireNonNull(source5, "source5 is null");
        Objects.requireNonNull(zipper, "zipper is null");
        return RxJavaPlugins.onAssembly(new StreamableZipWith<>(List.of(source1, source2, source3, source4, source5),
                StreamableZipWith.zipper5(zipper), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Zips the items of the six {@code Streamable} sequences together: the {@code n}-th result
     * item is produced by applying the {@code zipper} to the {@code n}-th item of each source,
     * and the shortest source determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to the default buffer size of items per
     * source. If a source completed and its buffered items ran out, the sequence terminates,
     * discarding the still buffered items of the other sources.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <T4> the element type of the fourth source
     * @param <T5> the element type of the fifth source
     * @param <T6> the element type of the sixth source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param source4 the fourth source {@code Streamable}
     * @param source5 the fifth source {@code Streamable}
     * @param source6 the sixth source {@code Streamable}
     * @param zipper the function receiving one item from each source and returning the item to
     *               signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3},
     *                              {@code source4}, {@code source5}, {@code source6} or
     *                              {@code zipper} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, T4, T5, T6, R> Streamable<R> zip(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Streamable<? extends T4> source4,
            @NonNull Streamable<? extends T5> source5,
            @NonNull Streamable<? extends T6> source6,
            @NonNull Function6<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? extends R> zipper) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(source4, "source4 is null");
        Objects.requireNonNull(source5, "source5 is null");
        Objects.requireNonNull(source6, "source6 is null");
        Objects.requireNonNull(zipper, "zipper is null");
        return RxJavaPlugins.onAssembly(new StreamableZipWith<>(
                List.of(source1, source2, source3, source4, source5, source6),
                StreamableZipWith.zipper6(zipper), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Zips the items of the seven {@code Streamable} sequences together: the {@code n}-th result
     * item is produced by applying the {@code zipper} to the {@code n}-th item of each source,
     * and the shortest source determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to the default buffer size of items per
     * source. If a source completed and its buffered items ran out, the sequence terminates,
     * discarding the still buffered items of the other sources.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <T4> the element type of the fourth source
     * @param <T5> the element type of the fifth source
     * @param <T6> the element type of the sixth source
     * @param <T7> the element type of the seventh source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param source4 the fourth source {@code Streamable}
     * @param source5 the fifth source {@code Streamable}
     * @param source6 the sixth source {@code Streamable}
     * @param source7 the seventh source {@code Streamable}
     * @param zipper the function receiving one item from each source and returning the item to
     *               signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3},
     *                              {@code source4}, {@code source5}, {@code source6},
     *                              {@code source7} or {@code zipper} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, T4, T5, T6, T7, R> Streamable<R> zip(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Streamable<? extends T4> source4,
            @NonNull Streamable<? extends T5> source5,
            @NonNull Streamable<? extends T6> source6,
            @NonNull Streamable<? extends T7> source7,
            @NonNull Function7<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? super T7, ? extends R> zipper) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(source4, "source4 is null");
        Objects.requireNonNull(source5, "source5 is null");
        Objects.requireNonNull(source6, "source6 is null");
        Objects.requireNonNull(source7, "source7 is null");
        Objects.requireNonNull(zipper, "zipper is null");
        return RxJavaPlugins.onAssembly(new StreamableZipWith<>(
                List.of(source1, source2, source3, source4, source5, source6, source7),
                StreamableZipWith.zipper7(zipper), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Zips the items of the eight {@code Streamable} sequences together: the {@code n}-th result
     * item is produced by applying the {@code zipper} to the {@code n}-th item of each source,
     * and the shortest source determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to the default buffer size of items per
     * source. If a source completed and its buffered items ran out, the sequence terminates,
     * discarding the still buffered items of the other sources.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <T4> the element type of the fourth source
     * @param <T5> the element type of the fifth source
     * @param <T6> the element type of the sixth source
     * @param <T7> the element type of the seventh source
     * @param <T8> the element type of the eighth source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param source4 the fourth source {@code Streamable}
     * @param source5 the fifth source {@code Streamable}
     * @param source6 the sixth source {@code Streamable}
     * @param source7 the seventh source {@code Streamable}
     * @param source8 the eighth source {@code Streamable}
     * @param zipper the function receiving one item from each source and returning the item to
     *               signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3},
     *                              {@code source4}, {@code source5}, {@code source6},
     *                              {@code source7}, {@code source8} or {@code zipper} is
     *                              {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, T4, T5, T6, T7, T8, R> Streamable<R> zip(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Streamable<? extends T4> source4,
            @NonNull Streamable<? extends T5> source5,
            @NonNull Streamable<? extends T6> source6,
            @NonNull Streamable<? extends T7> source7,
            @NonNull Streamable<? extends T8> source8,
            @NonNull Function8<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? super T7, ? super T8, ? extends R> zipper) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(source4, "source4 is null");
        Objects.requireNonNull(source5, "source5 is null");
        Objects.requireNonNull(source6, "source6 is null");
        Objects.requireNonNull(source7, "source7 is null");
        Objects.requireNonNull(source8, "source8 is null");
        Objects.requireNonNull(zipper, "zipper is null");
        return RxJavaPlugins.onAssembly(new StreamableZipWith<>(
                List.of(source1, source2, source3, source4, source5, source6, source7, source8),
                StreamableZipWith.zipper8(zipper), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Zips the items of the nine {@code Streamable} sequences together: the {@code n}-th result
     * item is produced by applying the {@code zipper} to the {@code n}-th item of each source,
     * and the shortest source determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to the default buffer size of items per
     * source. If a source completed and its buffered items ran out, the sequence terminates,
     * discarding the still buffered items of the other sources.
     * @param <T1> the element type of the first source
     * @param <T2> the element type of the second source
     * @param <T3> the element type of the third source
     * @param <T4> the element type of the fourth source
     * @param <T5> the element type of the fifth source
     * @param <T6> the element type of the sixth source
     * @param <T7> the element type of the seventh source
     * @param <T8> the element type of the eighth source
     * @param <T9> the element type of the ninth source
     * @param <R> the result value type
     * @param source1 the first source {@code Streamable}
     * @param source2 the second source {@code Streamable}
     * @param source3 the third source {@code Streamable}
     * @param source4 the fourth source {@code Streamable}
     * @param source5 the fifth source {@code Streamable}
     * @param source6 the sixth source {@code Streamable}
     * @param source7 the seventh source {@code Streamable}
     * @param source8 the eighth source {@code Streamable}
     * @param source9 the ninth source {@code Streamable}
     * @param zipper the function receiving one item from each source and returning the item to
     *               signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3},
     *                              {@code source4}, {@code source5}, {@code source6},
     *                              {@code source7}, {@code source8}, {@code source9} or
     *                              {@code zipper} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T1, T2, T3, T4, T5, T6, T7, T8, T9, R> Streamable<R> zip(@NonNull Streamable<? extends T1> source1,
            @NonNull Streamable<? extends T2> source2,
            @NonNull Streamable<? extends T3> source3,
            @NonNull Streamable<? extends T4> source4,
            @NonNull Streamable<? extends T5> source5,
            @NonNull Streamable<? extends T6> source6,
            @NonNull Streamable<? extends T7> source7,
            @NonNull Streamable<? extends T8> source8,
            @NonNull Streamable<? extends T9> source9,
            @NonNull Function9<? super T1, ? super T2, ? super T3, ? super T4, ? super T5, ? super T6, ? super T7, ? super T8, ? super T9, ? extends R> zipper) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(source4, "source4 is null");
        Objects.requireNonNull(source5, "source5 is null");
        Objects.requireNonNull(source6, "source6 is null");
        Objects.requireNonNull(source7, "source7 is null");
        Objects.requireNonNull(source8, "source8 is null");
        Objects.requireNonNull(source9, "source9 is null");
        Objects.requireNonNull(zipper, "zipper is null");
        return RxJavaPlugins.onAssembly(new StreamableZipWith<>(
                List.of(source1, source2, source3, source4, source5, source6, source7, source8, source9),
                StreamableZipWith.zipper9(zipper), StandardBufferedConfig.DEFAULT));
    }

    /**
     * Zips the items of the given {@code Streamable} sequences together: the {@code n}-th result
     * item is produced by applying the {@code zipper} to the array of the {@code n}-th item of
     * each source, and the shortest source determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to
     * {@link StandardBufferedConfig#bufferSize() config.bufferSize()} items per source. If a
     * source completed and its buffered items ran out, the sequence terminates, discarding the
     * still buffered items of the other sources. The
     * {@link StandardBufferedConfig#errorMode() config.errorMode()} governs error handling:
     * {@code IMMEDIATE} terminates at the failure, {@code END} and {@code BOUNDARY} keep zipping
     * the items buffered by the failing source and relay the error when the sequence would
     * otherwise complete.
     * @param <T> the common element type of the sequences
     * @param <R> the result value type
     * @param sources the array of the source {@code Streamable}s
     * @param zipper the function receiving the array of one item per source and returning the
     *               item to signal downstream
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources}, {@code zipper} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <T, R> Streamable<R> zipArray(@NonNull Streamable<? extends T>[] sources,
            @NonNull Function<? super Object[], ? extends R> zipper,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(zipper, "zipper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableZipWith<>(Arrays.asList(sources), zipper, config));
    }

    // oooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooo
    // Operators
    // oooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooo

    /**
     * Mirrors the one {@code Streamable} in an iterable of several {@code Streamable}s that
     * first either emits an item or terminates, cancelling the rest.
     * <p>
     * The sources are subscribed in order and each subscription immediately starts the first
     * pull so the sources race for the first staged outcome: the pull-model counterpart of
     * the push-based amb. A source whose pull completes synchronously wins before the next
     * source is even subscribed. Once a source wins, the losing sources are disposed; their
     * already in-flight pull, if any, settles asynchronously and is dropped, after which the
     * loser is finished silently. Failures surfacing from losing sources are routed to the
     * global error handler.
     * <p>
     * If the iterable is empty, the resulting sequence completes immediately. A single
     * source is consumed directly.
     * @param <T> the value type of the sources and the result
     * @param sources the iterable sequence of racing {@code Streamable}s.
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} is {@code null} or an element of it is
     *                              {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> amb(@NonNull Iterable<@NonNull ? extends Streamable<? extends T>> sources) {
        Objects.requireNonNull(sources, "sources is null");
        return RxJavaPlugins.onAssembly(new StreamableAmb<>(sources));
    }

    /**
     * Mirrors the one {@code Streamable} in an array of several {@code Streamable}s that
     * first either emits an item or terminates, cancelling the rest.
     * <p>
     * See {@link #amb(Iterable)} for the pull-model race semantics.
     * @param <T> the value type of the sources and the result
     * @param sources the array of racing {@code Streamable}s.
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} is {@code null} or an element of it is
     *                              {@code null}
     */
    @CheckReturnValue
    @NonNull
    @SuppressWarnings("unchecked")
    static <@NonNull T> Streamable<T> ambArray(@NonNull Streamable<? extends T>... sources) {
        Objects.requireNonNull(sources, "sources is null");
        return RxJavaPlugins.onAssembly(new StreamableAmb<>(Arrays.asList(sources)));
    }

    /**
     * Mirrors the one {@code Streamable} of the current sequence and the {@code other}
     * sequence that first either emits an item or terminates, cancelling the loser.
     * <p>
     * See {@link #amb(Iterable)} for the pull-model race semantics.
     * @param other the other {@code Streamable} to race the current one against
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> ambWith(@NonNull Streamable<? extends T> other) {
        Objects.requireNonNull(other, "other is null");
        return ambArray(this, other);
    }

    /**
     * Returns a {@link Single} that emits {@code true} if all items emitted by the current
     * {@code Streamable} satisfy the given {@link Predicate}, otherwise {@code false}.
     * <p>
     * The predicate is evaluated for each item until it returns {@code false} for the first time,
     * at which point {@code false} is emitted to the {@link Single} and the rest of the current
     * {@code Streamable} is not consumed further.
     * @param predicate the predicate that receives each item and is expected to return {@code true}
     *                  for as long as the sequence is considered passing
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code predicate} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Single<Boolean> all(@NonNull Predicate<? super T> predicate) {
        Objects.requireNonNull(predicate, "predicate is null");
        return filter(v -> !predicate.test(v)).take(1).elementAt(0).isEmpty();
    }

    /**
     * Returns a {@link Single} that emits {@code true} if the current {@code Streamable}
     * emits at least one item satisfying the given {@link Predicate}, otherwise {@code false}.
     * <p>
     * The predicate is evaluated for each item until it returns {@code true} for the first time,
     * at which point {@code true} is emitted to the {@link Single} and the rest of the current
     * {@code Streamable} is not consumed further.
     * @param predicate the predicate that receives each item and is expected to return {@code true}
     *                  for the first satisfying item
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code predicate} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Single<Boolean> any(@NonNull Predicate<? super T> predicate) {
        Objects.requireNonNull(predicate, "predicate is null");
        return filter(predicate).take(1).elementAt(0).isEmpty().map(v -> !v);
    }

    /**
     * Blocks the current thread until this {@code Streamable} produces one item, which is then returned.
     * @return the first item of this {@code Streamable}
     * @throws NoSuchElementException if the this {@code Streamable} is empty
     * @throws CancellationException if this {@code Streamable} failed with a checked exception
     * @throws RuntimeException if this {@code Streamable} failed with an unchecked exception
     */
    @CheckReturnValue
    @NonNull
    default T blockingFirst() {
        return StreamableBlocking.blockingFirst(this, null, new CompositeDisposable());
    }

    /**
     * Blocks the current thread until this {@code Streamable} produces one item, which is then returned immediately,
     * or the {@code defaultItem} is returned if the upstream is empty.
     * @param defaultItem if the upstream is empty
     * @return the first item of this {@code Streamable}
     * @throws CancellationException if this {@code Streamable} failed with a checked exception
     * @throws RuntimeException if this {@code Streamable} failed with an unchecked exception
     * @throws NullPointerException if {@code defaultItem} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default T blockingFirst(@NonNull T defaultItem) {
        Objects.requireNonNull(defaultItem, "defaultItem is null");
        return StreamableBlocking.blockingFirst(this, defaultItem, new CompositeDisposable());
    }

    /**
     * Blocks the current thread until this {@code Streamable} produces one item, which is then returned.
     * @param cancellation the external cancellation resource to pass into the chain
     * @return the first item of this {@code Streamable}
     * @throws NoSuchElementException if the this {@code Streamable} is empty
     * @throws CancellationException if this {@code Streamable} failed with a checked exception
     * @throws RuntimeException if this {@code Streamable} failed with an unchecked exception
     * @throws NullPointerException if {@code cancellation} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default T blockingFirst(@NonNull StreamerCancellation cancellation) {
        Objects.requireNonNull(cancellation, "cancellation is null");
        return StreamableBlocking.blockingFirst(this, null, cancellation);
    }

    /**
     * Blocks the current thread until this {@code Streamable} produces one item, which is then returned immediately,
     * or the {@code defaultItem} is returned if the upstream is empty.
     * @param defaultItem if the upstream is empty
     * @param cancellation the external cancellation resource to pass into the chain
     * @return the first item of this {@code Streamable}
     * @throws CancellationException if this {@code Streamable} failed with a checked exception
     * @throws RuntimeException if this {@code Streamable} failed with an unchecked exception
     * @throws NullPointerException if {@code defaultItem} or {@code cancellation} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default T blockingFirst(@NonNull T defaultItem, @NonNull StreamerCancellation cancellation) {
        Objects.requireNonNull(defaultItem, "defaultItem is null");
        Objects.requireNonNull(cancellation, "cancellation is null");
        return StreamableBlocking.blockingFirst(this, defaultItem, cancellation);
    }

    /**
     * Consumes this {@code Streamable} entirely on the current thread and invokes the given
     * {@link Consumer} with each item until the sequence terminates; an upstream error is rethrown
     * to the caller, the same way {@code Flowable.blockingForEach} does.
     * <p>
     * A crash of the {@code onNext} callback cancels the pull, finishes the sequence and is rethrown
     * to the caller as well, with a failure of that finish attached as suppressed when present.
     * @param onNext the callback that gets the items of this {@code Streamable} until it terminates
     * @throws NullPointerException if {@code onNext} is {@code null}
     * @throws RuntimeException if this {@code Streamable} failed with an unchecked exception
     * @throws CompletionException if this {@code Streamable} failed with a checked exception
     * @see #blockingIterable()
     */
    default void blockingForEach(@NonNull Consumer<? super T> onNext) {
        Objects.requireNonNull(onNext, "onNext is null");
        StreamableBlockingIterable.blockingForEach(this, onNext);
    }

    /**
     * Converts this {@code Streamable} into an {@link Iterable} whose {@link Iterator} pulls the
     * source on the calling thread: each {@code hasNext()} call waits for one item of the sequence
     * and returns {@code true} when it is available, the same way {@code Flowable.blockingIterable}
     * does.
     * <p>
     * An upstream error is rethrown to the caller of the iterator method that ran into it. The
     * iterator does not support {@code remove()}, its {@code next()} throws a
     * {@link NoSuchElementException} when the sequence ended and the source is streamed anew for
     * each {@code iterator()} call.
     * <p>
     * Note the pull model hands over one item per {@code Streamer#next()} call, so there is no
     * prefetching or buffering here. The iterator is also a
     * {@link io.reactivex.rxjava4.disposables.Disposable}: disposing it cancels the pull, finishes
     * the sequence and makes {@code hasNext()} report {@code false}. The iterator methods
     * themselves must be invoked sequentially, like the {@code Streamer} they drive.
     * @return the new {@code Iterable} instance
     * @see #blockingStream()
     */
    @CheckReturnValue
    @NonNull
    default Iterable<T> blockingIterable() {
        return new StreamableBlockingIterable<>(this);
    }

    /**
     * Blocks the current thread until this {@code Streamable} produces all of its items
     * and the very last is then returned.
     * @return the very last item of this {@code Streamable}
     * @throws NoSuchElementException if the this {@code Streamable} is empty
     * @throws CancellationException if this {@code Streamable} failed with a checked exception
     * @throws RuntimeException if this {@code Streamable} failed with an unchecked exception
     */
    @CheckReturnValue
    @NonNull
    default T blockingLast() {
        return StreamableBlocking.blockingLast(this, null, new CompositeDisposable());
    }

    /**
     * Blocks the current thread until this {@code Streamable} produces all of its items
     * and the very last is then returned, or returns the {@code defaultItem} if the
     * upstream is empty.
     * @param defaultItem if the upstream is empty
     * @return the very last item of this {@code Streamable}
     * @throws NoSuchElementException if the this {@code Streamable} is empty
     * @throws CancellationException if this {@code Streamable} failed with a checked exception
     * @throws RuntimeException if this {@code Streamable} failed with an unchecked exception
     * @throws NullPointerException if {@code defaultItem} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default T blockingLast(@NonNull T defaultItem) {
        Objects.requireNonNull(defaultItem, "defaultItem is null");
        return StreamableBlocking.blockingLast(this, defaultItem, new CompositeDisposable());
    }

    /**
     * Blocks the current thread until this {@code Streamable} produces all of its items
     * and the very last is then returned.
     * @param cancellation the external cancellation resource to pass into the chain
     * @return the very last item of this {@code Streamable}
     * @throws NoSuchElementException if the this {@code Streamable} is empty
     * @throws CancellationException if this {@code Streamable} failed with a checked exception
     * @throws RuntimeException if this {@code Streamable} failed with an unchecked exception
     * @throws NullPointerException if {@code cancellation} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default T blockingLast(@NonNull StreamerCancellation cancellation) {
        Objects.requireNonNull(cancellation, "cancellation is null");
        return StreamableBlocking.blockingLast(this, null, cancellation);
    }

    /**
     * Blocks the current thread until this {@code Streamable} produces all of its items
     * and the very last is then returned, or returns the {@code defaultItem} if the
     * upstream is empty.
     * @param defaultItem if the upstream is empty
     * @param cancellation the external cancellation resource to pass into the chain
     * @return the very last item of this {@code Streamable}
     * @throws NoSuchElementException if the this {@code Streamable} is empty
     * @throws CancellationException if this {@code Streamable} failed with a checked exception
     * @throws RuntimeException if this {@code Streamable} failed with an unchecked exception
     * @throws NullPointerException if {@code defaultItem} or {@code cancellation} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default T blockingLast(@NonNull T defaultItem, @NonNull StreamerCancellation cancellation) {
        Objects.requireNonNull(defaultItem, "defaultItem is null");
        Objects.requireNonNull(cancellation, "cancellation is null");
        return StreamableBlocking.blockingLast(this, defaultItem, cancellation);
    }

    /**
     * Converts this {@code Streamable} into an {@link Iterable} whose {@link Iterator} returns the
     * latest item the sequence has produced, waiting if necessary for one to become available, the
     * same way {@code Flowable.blockingLatest} does.
     * <p>
     * Unlike {@link #blockingIterable()}, which pulls the source on the calling thread, a background
     * pull loop runs on {@link Executors#newVirtualThreadPerTaskExecutor()}: it pulls the source as
     * fast as the iterator consumes it and overwrites an unconsumed item with the next one, so items
     * may be skipped when the source produces them faster than {@code Iterator.next} takes them,
     * while an error or the completion is never skipped. Note also that an item directly followed by
     * the completion might hide the item.
     * <p>
     * The source is streamed anew for each {@code iterator()} call, the iterator does not support
     * {@code remove()}, and it is a {@link io.reactivex.rxjava4.disposables.Disposable}: disposing
     * it stops the background puller, makes a waiting {@code hasNext()} report {@code false} and
     * ends the iteration.
     * @return the new {@code Iterable} instance
     * @see #blockingIterable()
     * @see #blockingNext()
     */
    @CheckReturnValue
    @NonNull
    default Iterable<T> blockingLatest() {
        return new StreamableBlockingLatest<>(this);
    }

    /**
     * Converts this {@code Streamable} into an {@link Iterable} that always returns the item most
     * recently pulled from the sequence, or the {@code initialItem} until the first item arrives,
     * without ever blocking, the same way {@code Flowable.blockingMostRecent} does.
     * <p>
     * Unlike {@link #blockingIterable()}, which pulls the source on the calling thread, a background
     * pull loop runs on {@link Executors#newVirtualThreadPerTaskExecutor()}: it pulls the source as
     * fast as the iterator reads it and overwrites the remembered item with every new one, so items
     * may be skipped when the source produces them faster than {@code Iterator.next} reads them.
     * After the sequence completed, {@code hasNext()} reports {@code false}; if it failed, the
     * failure is rethrown by {@code next()}.
     * <p>
     * The source is streamed anew for each {@code iterator()} call, the iterator does not support
     * {@code remove()}, and it is a {@link io.reactivex.rxjava4.disposables.Disposable}: disposing
     * it cancels the background puller and, once the cancelled pull returned, the iteration ends.
     * @param initialItem the initial item the sequence yields until the first item arrives
     * @return the new {@code Iterable} instance
     * @throws NullPointerException if {@code initialItem} is {@code null}
     * @see #blockingIterable()
     * @see #blockingNext()
     */
    @CheckReturnValue
    @NonNull
    default Iterable<T> blockingMostRecent(@NonNull T initialItem) {
        Objects.requireNonNull(initialItem, "initialItem is null");
        return new StreamableBlockingMostRecent<>(this, initialItem);
    }

    /**
     * Converts this {@code Streamable} into an {@link Iterable} that blocks until the sequence
     * produces another item, then returns that item, the same way {@code Flowable.blockingNext}
     * does.
     * <p>
     * Unlike {@link #blockingIterable()}, which pulls the source on the calling thread, a background
     * pull loop runs on {@link Executors#newVirtualThreadPerTaskExecutor()}: it pulls the source
     * ahead of the iterator through a one-slot handoff queue and parks there while the iterator is
     * not consuming, so no item is ever skipped; an error or the completion is relayed after any
     * item already taken from the queue.
     * <p>
     * The source is streamed anew for each {@code iterator()} call (the background puller starts on
     * the first iterator call), the iterator does not support {@code remove()}, and it is a
     * {@link io.reactivex.rxjava4.disposables.Disposable}: disposing it stops the background puller,
     * unblocks a waiting {@code hasNext()} with the end of the iteration and drops any item still
     * queued, so dispose of it when stopping early.
     * @return the new {@code Iterable} instance
     * @see #blockingIterable()
     * @see #blockingLatest()
     */
    @CheckReturnValue
    @NonNull
    default Iterable<T> blockingNext() {
        return new StreamableBlockingNext<>(this);
    }

    /**
     * Blocks the current thread until this {@code Streamable} terminates and returns its only item,
     * the same way {@code Flowable.blockingSingle} does over {@code singleOrError()}.
     * @return the single item of this {@code Streamable}
     * @throws NoSuchElementException if this {@code Streamable} is empty
     * @throws IllegalArgumentException if this {@code Streamable} has more than one item
     * @throws CompletionException if this {@code Streamable} failed with a checked exception
     * @throws RuntimeException if this {@code Streamable} failed with an unchecked exception
     * @see #singleOrError()
     */
    @CheckReturnValue
    @NonNull
    default T blockingSingle() {
        return singleOrError().blockingGet();
    }

    /**
     * Blocks the current thread until this {@code Streamable} terminates and returns its only item,
     * or the {@code defaultItem} if the upstream is empty, the same way {@code Flowable.blockingSingle}
     * does over {@code single(defaultItem)}.
     * @param defaultItem if the upstream is empty
     * @return the single item of this {@code Streamable}
     * @throws IllegalArgumentException if this {@code Streamable} has more than one item
     * @throws CompletionException if this {@code Streamable} failed with a checked exception
     * @throws RuntimeException if this {@code Streamable} failed with an unchecked exception
     * @throws NullPointerException if {@code defaultItem} is {@code null}
     * @see #single(Object)
     */
    @CheckReturnValue
    @NonNull
    default T blockingSingle(@NonNull T defaultItem) {
        Objects.requireNonNull(defaultItem, "defaultItem is null");
        return single(defaultItem).blockingGet();
    }

    /**
     * Creates a sequential {@link Stream} to consume or process this {@code Streamable} in a
     * blocking manner via the Java {@code Stream} API, over {@link #blockingIterable()}.
     * <p>
     * Cancellation of the upstream is done via {@link Stream#close()}, therefore, it is strongly
     * recommended the consumption is performed within a try-with-resources construct:
     * <pre><code>
     * try (Stream&lt;Integer&gt; stream = Streamable.range(1, 10).blockingStream()) {
     *     stream.limit(3).forEach(System.out::println);
     * }
     * </code></pre>
     * An upstream error is rethrown to the caller of the terminal operation that ran into it;
     * a failure of the cleanup performed by {@link Stream#close()} propagates to its caller.
     * @return the new {@code Stream} instance
     */
    @CheckReturnValue
    @NonNull
    default Stream<T> blockingStream() {
        return StreamableBlockingStream.blockingStream(this);
    }

    /**
     * Consumes this {@code Streamable} entirely on the current thread without handling
     * the items or the terminal signal in any way; an upstream error is rethrown to the caller,
     * the same way the no-argument {@code Flowable.blockingSubscribe} does.
     * @throws RuntimeException if this {@code Streamable} failed with an unchecked exception
     * @throws CompletionException if this {@code Streamable} failed with a checked exception
     * @see #blockingSubscribe(Consumer, Consumer, Action)
     */
    default void blockingSubscribe() {
        StreamableBlocking.blockingSubscribe(this);
    }

    /**
     * Consumes this {@code Streamable} entirely on the current thread and provides a callback
     * to handle the items it emits. An upstream error is routed to the
     * {@link RxJavaPlugins#onError(Throwable)} global error handler because no {@code onError}
     * callback was provided, the same way the one-argument {@code Flowable.blockingSubscribe} does.
     * @param onNext the callback that gets the items of this {@code Streamable} until it terminates
     * @throws NullPointerException if {@code onNext} is {@code null}
     * @see #blockingSubscribe(Consumer, Consumer, Action)
     */
    default void blockingSubscribe(@NonNull Consumer<? super T> onNext) {
        Objects.requireNonNull(onNext, "onNext is null");
        StreamableBlocking.blockingSubscribe(this, onNext);
    }

    /**
     * Consumes this {@code Streamable} entirely on the current thread and relays the sequence
     * directly into the given {@link Flow.Subscriber}: its {@code onSubscribe} receives a
     * {@link Flow.Subscription} whose {@code cancel()} stops the consumption loop, the items are
     * handed over one-by-one and exactly one terminal signal is relayed.
     * <p>
     * Note the pull model hands over one item per {@code Streamer#next()} call, so there is no
     * demand-batching dimension here.
     * @param subscriber the {@code Flow.Subscriber} to relay the sequence into
     * @throws NullPointerException if {@code subscriber} is {@code null}
     * @see #blockingSubscribe(Consumer, Consumer, Action)
     */
    default void blockingSubscribe(@NonNull Flow.Subscriber<? super T> subscriber) {
        Objects.requireNonNull(subscriber, "subscriber is null");
        StreamableBlocking.blockingSubscribe(this, subscriber);
    }

    /**
     * Consumes this {@code Streamable} entirely on the current thread and provides callbacks
     * to handle the items it emits and any error notification it issues.
     * @param onNext the callback that gets the items of this {@code Streamable} until it terminates
     * @param onError the callback that gets the upstream error or a crash from {@code onNext}
     * @throws NullPointerException if {@code onNext} or {@code onError} is {@code null}
     * @see #blockingSubscribe(Consumer, Consumer, Action)
     */
    default void blockingSubscribe(@NonNull Consumer<? super T> onNext,
            @NonNull Consumer<? super Throwable> onError) {
        Objects.requireNonNull(onNext, "onNext is null");
        Objects.requireNonNull(onError, "onError is null");
        StreamableBlocking.blockingSubscribe(this, onNext, onError);
    }

    /**
     * Consumes this {@code Streamable} entirely on the current thread and provides callbacks
     * to handle the items it emits and any error or completion notification it issues.
     * <p>
     * An upstream error (as well as a crash of the {@code onNext} callback) is routed to the
     * {@code onError} callback; a crash of the {@code onError} or {@code onComplete} callback
     * itself propagates to the caller of this method with the original error attached as
     * suppressed when present. At most one of the terminal callbacks is invoked.
     * @param onNext the callback that gets the items of this {@code Streamable} until it terminates
     * @param onError the callback that gets the upstream error or a crash from {@code onNext}
     * @param onComplete the callback invoked when the sequence ends normally
     * @throws NullPointerException if {@code onNext}, {@code onError} or {@code onComplete} is {@code null}
     */
    default void blockingSubscribe(@NonNull Consumer<? super T> onNext,
            @NonNull Consumer<? super Throwable> onError, @NonNull Action onComplete) {
        Objects.requireNonNull(onNext, "onNext is null");
        Objects.requireNonNull(onError, "onError is null");
        Objects.requireNonNull(onComplete, "onComplete is null");
        StreamableBlocking.blockingSubscribe(this, onNext, onError, onComplete);
    }

    /**
     * Collects the upstream items into fixed-size lists of the given size and relays those
     * lists one by one; a final, possibly smaller list is relayed when the upstream completes
     * with items left over, and an empty upstream results in an empty sequence.
     * @param count the maximum number of upstream items per list
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    default Streamable<List<T>> buffer(int count) {
        if (count <= 0) {
            throw new IllegalArgumentException("count > 0 required but it was " + count);
        }
        return RxJavaPlugins.onAssembly(new StreamableBuffer<>(this, count));
    }

    /**
     * Collects the upstream items into lists of at most {@code count} items each, starting a new
     * list every {@code skip} items and relaying those lists one by one; lists still open when
     * the upstream completes are relayed as well, and an empty upstream results in an empty sequence.
     * @param count the maximum number of upstream items per list
     * @param skip the number of upstream items between the start of consecutive lists
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} or {@code skip} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    default Streamable<List<T>> buffer(int count, int skip) {
        return buffer(count, skip, ArrayListSupplier.asSupplier());
    }

    /**
     * Collects the upstream items into buffers created by {@code bufferSupplier} of at most
     * {@code count} items each and relays those buffers one by one; a final, possibly smaller
     * buffer is relayed when the upstream completes with items left over, and an empty upstream
     * results in an empty sequence.
     * @param <U> the buffer collection type
     * @param count the maximum number of upstream items per buffer
     * @param bufferSupplier the supplier that creates a fresh collection for each buffer
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is zero or negative
     * @throws NullPointerException if {@code bufferSupplier} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull U extends Collection<? super T>> Streamable<U> buffer(int count, @NonNull Supplier<U> bufferSupplier) {
        return buffer(count, count, bufferSupplier);
    }

    /**
     * Collects the upstream items into buffers created by {@code bufferSupplier} of at most
     * {@code count} items each, starting a new buffer every {@code skip} items and relaying those
     * buffers one by one; buffers still open when the upstream completes are relayed as well, and
     * an empty upstream results in an empty sequence.
     * @param <U> the buffer collection type
     * @param count the maximum number of upstream items per buffer
     * @param skip the number of upstream items between the start of consecutive buffers
     * @param bufferSupplier the supplier that creates a fresh collection for each buffer
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} or {@code skip} is zero or negative
     * @throws NullPointerException if {@code bufferSupplier} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull U extends Collection<? super T>> Streamable<U> buffer(int count, int skip, @NonNull Supplier<U> bufferSupplier) {
        if (count <= 0) {
            throw new IllegalArgumentException("count > 0 required but it was " + count);
        }
        if (skip <= 0) {
            throw new IllegalArgumentException("skip > 0 required but it was " + skip);
        }
        Objects.requireNonNull(bufferSupplier, "bufferSupplier is null");
        return RxJavaPlugins.onAssembly(new StreamableBuffer<>(this, count, skip, bufferSupplier));
    }

    /**
     * Collects the upstream items into non-overlapping lists, each relayed when the
     * {@code boundaryIndicator} {@code Streamable} indicates it; completion of either the
     * upstream or the boundary indicator relays the latest list before completing, and if
     * either of them fails, the failure is propagated immediately.
     * @param <B> the boundary value type (ignored)
     * @param boundaryIndicator the boundary {@code Streamable}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code boundaryIndicator} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull B> Streamable<List<T>> buffer(@NonNull Streamable<B> boundaryIndicator) {
        return buffer(boundaryIndicator, ArrayListSupplier.asSupplier());
    }

    /**
     * Collects the upstream items into non-overlapping lists of the given initial capacity,
     * each relayed when the {@code boundaryIndicator} {@code Streamable} indicates it;
     * completion of either the upstream or the boundary indicator relays the latest list
     * before completing, and if either of them fails, the failure is propagated immediately.
     * @param <B> the boundary value type (ignored)
     * @param boundaryIndicator the boundary {@code Streamable}
     * @param initialCapacity the initial capacity of each list
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code boundaryIndicator} is {@code null}
     * @throws IllegalArgumentException if {@code initialCapacity} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull B> Streamable<List<T>> buffer(@NonNull Streamable<B> boundaryIndicator, int initialCapacity) {
        if (initialCapacity <= 0) {
            throw new IllegalArgumentException("initialCapacity > 0 required but it was " + initialCapacity);
        }
        return buffer(boundaryIndicator, () -> new ArrayList<>(initialCapacity));
    }

    /**
     * Collects the upstream items into non-overlapping custom collections, each relayed when
     * the {@code boundaryIndicator} {@code Streamable} indicates it; completion of either the
     * upstream or the boundary indicator relays the latest collection before completing, and if
     * either of them fails, the failure is propagated immediately.
     * @param <B> the boundary value type (ignored)
     * @param <U> the collection subclass type to buffer into
     * @param boundaryIndicator the boundary {@code Streamable}
     * @param bufferSupplier the callback providing an individual collection for each buffer
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code boundaryIndicator} or {@code bufferSupplier} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull B, @NonNull U extends Collection<? super T>> Streamable<U> buffer(
            @NonNull Streamable<B> boundaryIndicator, @NonNull Supplier<U> bufferSupplier) {
        Objects.requireNonNull(boundaryIndicator, "boundaryIndicator is null");
        Objects.requireNonNull(bufferSupplier, "bufferSupplier is null");
        return RxJavaPlugins.onAssembly(new StreamableBufferBoundary<>(this, boundaryIndicator, bufferSupplier));
    }

    /**
     * Collects the upstream items into buffers whose lifetimes are driven by an opening
     * indicator and per-opening closing indicators: each emission of the {@code openingIndicator}
     * starts a new buffer that is emitted when the {@code Streamable} returned by the
     * {@code closingIndicator} for that opening token emits its first item or completes;
     * the upstream completion flushes all open buffers before completing, and if any of the
     * involved sequences fail, the failure is propagated immediately.
     * @param <TOpening> the opening indicator value type
     * @param <TClosing> the closing indicator value type (ignored)
     * @param openingIndicator the {@code Streamable} whose emissions open new buffers
     * @param closingIndicator the function mapping an opening token to the closing indicator {@code Streamable}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code openingIndicator} or {@code closingIndicator} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull TOpening, @NonNull TClosing> Streamable<List<T>> buffer(
            @NonNull Streamable<? extends TOpening> openingIndicator,
            @NonNull Function<? super TOpening, ? extends Streamable<? extends TClosing>> closingIndicator) {
        return buffer(openingIndicator, closingIndicator, ArrayListSupplier.asSupplier());
    }

    /**
     * Collects the upstream items into custom collections whose lifetimes are driven by an
     * opening indicator and per-opening closing indicators: each emission of the
     * {@code openingIndicator} starts a new collection that is emitted when the {@code Streamable}
     * returned by the {@code closingIndicator} for that opening token emits its first item or
     * completes; the upstream completion flushes all open collections before completing, and if
     * any of the involved sequences fail, the failure is propagated immediately.
     * @param <TOpening> the opening indicator value type
     * @param <TClosing> the closing indicator value type (ignored)
     * @param <U> the collection subclass type to buffer into
     * @param openingIndicator the {@code Streamable} whose emissions open new buffers
     * @param closingIndicator the function mapping an opening token to the closing indicator {@code Streamable}
     * @param bufferSupplier the callback providing an individual collection for each buffer
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code openingIndicator}, {@code closingIndicator}
     *                              or {@code bufferSupplier} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull TOpening, @NonNull TClosing, @NonNull U extends Collection<? super T>> Streamable<U> buffer(
            @NonNull Streamable<? extends TOpening> openingIndicator,
            @NonNull Function<? super TOpening, ? extends Streamable<? extends TClosing>> closingIndicator,
            @NonNull Supplier<U> bufferSupplier) {
        Objects.requireNonNull(openingIndicator, "openingIndicator is null");
        Objects.requireNonNull(closingIndicator, "closingIndicator is null");
        Objects.requireNonNull(bufferSupplier, "bufferSupplier is null");
        return RxJavaPlugins.onAssembly(new StreamableBufferOpenClose<>(this, openingIndicator, closingIndicator, bufferSupplier));
    }

    /**
     * Collects the upstream items into non-overlapping lists, each relayed after the
     * {@code timespan} elapses; the upstream completion relays the latest list before
     * completing, and if the upstream fails, the failure is propagated immediately.
     * <p>
     * This version of {@code buffer} operates by default on the {@code computation} {@link Scheduler}.
     * @param timespan the period of time each list collects upstream items before it is relayed
     *                 and replaced with a new list
     * @param unit the unit of time that applies to the {@code timespan} argument
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    default Streamable<List<T>> buffer(long timespan, @NonNull TimeUnit unit) {
        return buffer(timespan, unit, Schedulers.computation());
    }

    /**
     * Collects the upstream items into non-overlapping lists, each relayed after the
     * {@code timespan} elapses; the upstream completion relays the latest list before
     * completing, and if the upstream fails, the failure is propagated immediately.
     * @param timespan the period of time each list collects upstream items before it is relayed
     *                 and replaced with a new list
     * @param unit the unit of time that applies to the {@code timespan} argument
     * @param scheduler the {@code Scheduler} to use when relaying and replacing the lists
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    default Streamable<List<T>> buffer(long timespan, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return RxJavaPlugins.onAssembly(new StreamableBufferTimed<>(this, timespan, timespan, unit, scheduler, ArrayListSupplier.asSupplier(), Integer.MAX_VALUE, false));
    }

    /**
     * Collects the upstream items into overlapping lists: a new list is started every
     * {@code timeskip} and each list is relayed once it has been collecting for {@code timespan};
     * the upstream completion relays all still-open lists before completing, and if the upstream
     * fails, the failure is propagated immediately.
     * <p>
     * This version of {@code buffer} operates by default on the {@code computation} {@link Scheduler}.
     * @param timespan the period of time each list collects upstream items before it is relayed
     * @param timeskip the interval at which a new list is started
     * @param unit the unit of time that applies to the {@code timespan} and {@code timeskip} arguments
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    default Streamable<List<T>> buffer(long timespan, long timeskip, @NonNull TimeUnit unit) {
        return buffer(timespan, timeskip, unit, Schedulers.computation());
    }

    /**
     * Collects the upstream items into overlapping lists: a new list is started every
     * {@code timeskip} and each list is relayed once it has been collecting for {@code timespan};
     * the upstream completion relays all still-open lists before completing, and if the upstream
     * fails, the failure is propagated immediately.
     * @param timespan the period of time each list collects upstream items before it is relayed
     * @param timeskip the interval at which a new list is started
     * @param unit the unit of time that applies to the {@code timespan} and {@code timeskip} arguments
     * @param scheduler the {@code Scheduler} to use when starting and relaying the lists
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    default Streamable<List<T>> buffer(long timespan, long timeskip, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        return buffer(timespan, timeskip, unit, scheduler, ArrayListSupplier.asSupplier());
    }

    /**
     * Collects the upstream items into overlapping collections: a new collection is started every
     * {@code timeskip} and each collection is relayed once it has been collecting for {@code timespan};
     * the upstream completion relays all still-open collections before completing, and if the upstream
     * fails, the failure is propagated immediately.
     * @param <U> the collection subclass type to buffer into
     * @param timespan the period of time each collection collects upstream items before it is relayed
     * @param timeskip the interval at which a new collection is started
     * @param unit the unit of time that applies to the {@code timespan} and {@code timeskip} arguments
     * @param scheduler the {@code Scheduler} to use when starting and relaying the collections
     * @param bufferSupplier the callback providing an individual collection for each buffer
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit}, {@code scheduler} or {@code bufferSupplier} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    default <@NonNull U extends Collection<? super T>> Streamable<U> buffer(long timespan, long timeskip, @NonNull TimeUnit unit,
            @NonNull Scheduler scheduler, @NonNull Supplier<U> bufferSupplier) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        Objects.requireNonNull(bufferSupplier, "bufferSupplier is null");
        return RxJavaPlugins.onAssembly(new StreamableBufferTimed<>(this, timespan, timeskip, unit, scheduler, bufferSupplier, Integer.MAX_VALUE, false));
    }

    /**
     * Collects the upstream items into non-overlapping lists, each relayed after the
     * {@code timespan} elapses or when the list reaches {@code count} items, whichever
     * happens first; the upstream completion relays the latest list before completing,
     * and if the upstream fails, the failure is propagated immediately.
     * <p>
     * This version of {@code buffer} operates by default on the {@code computation} {@link Scheduler}.
     * @param timespan the period of time each list collects upstream items before it is relayed
     *                 and replaced with a new list
     * @param unit the unit of time that applies to the {@code timespan} argument
     * @param count the maximum size of each list before it is relayed and a new one is started
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @throws IllegalArgumentException if {@code count} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    default Streamable<List<T>> buffer(long timespan, @NonNull TimeUnit unit, int count) {
        return buffer(timespan, unit, Schedulers.computation(), count);
    }

    /**
     * Collects the upstream items into non-overlapping lists, each relayed after the
     * {@code timespan} elapses or when the list reaches {@code count} items, whichever
     * happens first; the upstream completion relays the latest list before completing,
     * and if the upstream fails, the failure is propagated immediately.
     * @param timespan the period of time each list collects upstream items before it is relayed
     *                 and replaced with a new list
     * @param unit the unit of time that applies to the {@code timespan} argument
     * @param scheduler the {@code Scheduler} to use when relaying and replacing the lists
     * @param count the maximum size of each list before it is relayed and a new one is started
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code count} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    default Streamable<List<T>> buffer(long timespan, @NonNull TimeUnit unit, @NonNull Scheduler scheduler, int count) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        if (count <= 0) {
            throw new IllegalArgumentException("count > 0 required but it was " + count);
        }
        return RxJavaPlugins.onAssembly(new StreamableBufferTimed<>(this, timespan, timespan, unit, scheduler, ArrayListSupplier.asSupplier(), count, false));
    }

    /**
     * Collects the upstream items into collections provided by the {@code bufferSupplier}, each relayed
     * after the {@code timespan} elapses or when it reaches {@code count} items, whichever happens first;
     * if {@code restartTimerOnMaxSize} is {@code true}, reaching {@code count} items also restarts the
     * time window, otherwise the timer keeps its original schedule; the upstream completion relays the
     * latest collection before completing, and if the upstream fails, the failure is propagated immediately.
     * @param <U> the collection subclass type to buffer into
     * @param timespan the period of time each collection collects upstream items before it is relayed
     *                 and replaced with a new collection
     * @param unit the unit of time that applies to the {@code timespan} argument
     * @param scheduler the {@code Scheduler} to use when relaying and replacing the collections
     * @param count the maximum size of each collection before it is relayed and a new one is started
     * @param bufferSupplier the callback providing an individual collection for each buffer
     * @param restartTimerOnMaxSize if {@code true}, the time window is restarted when the maximum size
     *                              of the current collection is reached
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit}, {@code scheduler} or {@code bufferSupplier} is {@code null}
     * @throws IllegalArgumentException if {@code count} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    default <@NonNull U extends Collection<? super T>> Streamable<U> buffer(
            long timespan, @NonNull TimeUnit unit,
            @NonNull Scheduler scheduler, int count,
            @NonNull Supplier<U> bufferSupplier,
            boolean restartTimerOnMaxSize) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        Objects.requireNonNull(bufferSupplier, "bufferSupplier is null");
        if (count <= 0) {
            throw new IllegalArgumentException("count > 0 required but it was " + count);
        }
        return RxJavaPlugins.onAssembly(new StreamableBufferTimed<>(this, timespan, timespan, unit, scheduler, bufferSupplier, count, restartTimerOnMaxSize));
    }

    /**
     * Returns a {@code Streamable} that streams the current {@code Streamable} lazily once,
     * records all of its events and replays them, in the same order as received, to every
     * consumer, including those realizing themselves after the recording finished.
     * <p>
     * This is useful when you want a {@code Streamable} to cache responses and you can't
     * control the realize/cancel behavior of all the consumers.
     * <p>
     * The source is streamed when the first consumer realizes the sequence and at most once,
     * no matter how the consumers come and go: a consumer leaving neither cancels the source
     * nor drops the recording, unlike with {@link ConnectableStreamable#refCount() refCount()}.
     * The recording is demand-driven like {@link #replay()}: the source is pulled only while a
     * consumer waits for an event and is not consumed ahead of the consumers as
     * {@code Flowable.cache()} does. Once the terminal event is recorded, the source is finished
     * and a later consumer receives the recording without streaming the source again.
     * <p>
     * <em>Note:</em> You sacrifice the ability to cancel the origin when you use the {@code cache}
     * operator so be careful not to use this operator on {@code Streamable}s that produce an
     * infinite or very large number of items that will use up memory.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>{@code cache} does not operate by default on a particular {@link Scheduler}.</dd>
     * </dl>
     *
     * @return the new {@code Streamable} instance
     * @see #cacheWithInitialCapacity(int)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    @NonNull
    default Streamable<T> cache() {
        return cacheWithInitialCapacity(16);
    }

    /**
     * Returns a {@code Streamable} that streams the current {@code Streamable} lazily once,
     * records all of its events and replays them, in the same order as received, to every
     * consumer, including those realizing themselves after the recording finished.
     * <p>
     * This is useful when you want a {@code Streamable} to cache responses and you can't
     * control the realize/cancel behavior of all the consumers.
     * <p>
     * The source is streamed when the first consumer realizes the sequence and at most once,
     * no matter how the consumers come and go: a consumer leaving neither cancels the source
     * nor drops the recording, unlike with {@link ConnectableStreamable#refCount() refCount()}.
     * The recording is demand-driven like {@link #replay()}: the source is pulled only while a
     * consumer waits for an event and is not consumed ahead of the consumers as
     * {@code Flowable.cacheWithInitialCapacity(int)} does. Once the terminal event is recorded,
     * the source is finished and a later consumer receives the recording without streaming
     * the source again.
     * <p>
     * <em>Note:</em> You sacrifice the ability to cancel the origin when you use the
     * {@code cacheWithInitialCapacity} operator so be careful not to use this operator on
     * {@code Streamable}s that produce an infinite or very large number of items that will use up memory.
     * <p>
     * <em>Note:</em> The capacity hint is not an upper bound on cache size. For that, consider
     * {@link #replay(int)} in combination with
     * {@link ConnectableStreamable#autoConnect() autoConnect()} or similar.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>{@code cacheWithInitialCapacity} does not operate by default on a particular {@link Scheduler}.</dd>
     * </dl>
     *
     * @param initialCapacity hint for number of items to cache (for optimizing underlying data structure)
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code initialCapacity} is non-positive
     * @see #cache()
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    @NonNull
    default Streamable<T> cacheWithInitialCapacity(int initialCapacity) {
        ObjectHelper.verifyPositive(initialCapacity, "initialCapacity");
        return RxJavaPlugins.onAssembly(new StreamableCache<>(this, initialCapacity));
    }

    /**
     * Returns a {@code Streamable} that emits the upstream items while
     * they can be cast via {@link Class#cast(Object)} until the upstream terminates,
     * or until the upstream signals an item which can't be cast,
     * resulting in a {@link ClassCastException} to be signaled to the downstream.
     * @param <U> the output value type cast to
     * @param clazz the target class to use to try and cast the upstream items into
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code clazz} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull U> Streamable<U> cast(@NonNull Class<U> clazz) {
        Objects.requireNonNull(clazz, "clazz is null");
        return map(Functions.castFunction(clazz));
    }

    /**
     * Collects all upstream items into the given mutable data structure and emits it as a {@code Single}.
     * @param <U> the accumulator and output type
     * @param initialItem the mutable data structure that will collect the items
     * @param collector the callback that modifies the data structure with each upstream item
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code initialItem} or {@code collector} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull U> Single<U> collectInto(@NonNull U initialItem, @NonNull BiConsumer<? super U, ? super T> collector) {
        Objects.requireNonNull(initialItem, "initialItem is null");
        return collect(() -> initialItem, collector).lastOrError();
    }

    /**
     * Maps each upstream item onto a {@code Streamable} and relays the inner sequences
     * one after the other: an inner sequence runs to completion before the next one starts.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> concatMap(@NonNull Function<? super T, ? extends Streamable<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return concat(map(mapper));
    }

    /**
     * Maps each upstream item onto a {@code Streamable} and runs up to
     * {@code maxConcurrency} of them concurrently while relaying their items in source order:
     * the items of an inner sequence are buffered and only emitted after all the earlier
     * inner sequences completed.
     * <p>
     * The memory contract: up to {@code maxConcurrency} inner sequences may buffer up to
     * {@code bufferSize} items each ahead of the item currently being emitted, i.e., items
     * of the later inner sequences accumulate in memory while the earlier ones are drained.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> concatMapEager(@NonNull Function<? super T, ? extends Streamable<? extends R>> mapper) {
        return concatMapEager(mapper, StandardConcurrentBufferedConfig.DEFAULT);
    }

    /**
     * Maps each upstream item onto a {@code Streamable} and runs up to
     * {@link StandardConcurrentBufferedConfig#maxConcurrency() maxConcurrency} of them
     * concurrently while relaying their items in source order: the items of an inner
     * sequence are buffered (up to {@link StandardConcurrentBufferedConfig#bufferSize()
     * bufferSize} items per inner) and only emitted after all the earlier inner sequences
     * completed.
     * <p>
     * The memory contract: up to {@code maxConcurrency} inner sequences may buffer up to
     * {@code bufferSize} items each ahead of the item currently being emitted, i.e., items
     * of the later inner sequences accumulate in memory while the earlier ones are drained.
     * The {@link StandardConcurrentBufferedConfig#errorMode() errorMode} governs error
     * handling: {@link ErrorMode#IMMEDIATE} stops at the failure, {@link ErrorMode#BOUNDARY}
     * drains the currently emitted inner sequence before signaling the error and
     * {@link ErrorMode#END} drains all the buffered inner sequences before relaying the
     * error(s) at the very end.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> concatMapEager(@NonNull Function<? super T, ? extends Streamable<? extends R>> mapper,
            @NonNull StandardConcurrentBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableConcatMapEager<>(this, mapper, config.maxConcurrency(), config.bufferSize(), config.errorMode()));
    }

    /**
     * Maps each upstream item onto an {@link Iterable} and relays their elements one after
     * the other: the elements of an iterable are emitted before the next one starts.
     * @param <U> the element type of the output sequence
     * @param mapper the function that turns an upstream item into an {@code Iterable} of elements
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <U> Streamable<U> concatMapIterable(@NonNull Function<? super T, ? extends Iterable<? extends U>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return concat(map(v -> fromIterable(mapper.apply(v))));
    }

    /**
     * Maps each upstream item onto an {@link Iterable} and relays their elements one after
     * the other: the elements of an iterable are emitted before the next one starts.
     * <p>
     * In this pull-based variant the {@link StandardBufferedConfig#bufferSize() bufferSize} limits
     * how many upstream items may be pulled ahead of the iterable currently being relayed
     * (the item being processed counts towards the budget), and the
     * {@link StandardBufferedConfig#errorMode() errorMode} governs error handling the same way
     * as with {@link #concatMap(Function, StandardBufferedConfig)}.
     * @param <U> the element type of the output sequence
     * @param mapper the function that turns an upstream item into an {@code Iterable} of elements
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <U> Streamable<U> concatMapIterable(@NonNull Function<? super T, ? extends Iterable<? extends U>> mapper,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableConcatMap<>(this, v -> fromIterable(mapper.apply(v)), config.bufferSize(), config.errorMode(), null));
    }

    /**
     * Maps each upstream item onto a {@link MaybeSource} and relays the inner values one after
     * the other: an inner source's value (if present) is emitted before the next one starts.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code MaybeSource}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> concatMapMaybe(@NonNull Function<? super T, ? extends MaybeSource<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return concat(map(v -> {
            var m = mapper.apply(v);
            return fromMaybe(m);
        }));
    }

    /**
     * Maps each upstream item onto a {@link MaybeSource} and relays the inner values one after
     * the other: an inner source's value (if present) is emitted before the next one starts.
     * <p>
     * The {@code config} behaves the same way as with
     * {@link #concatMap(Function, StandardBufferedConfig)}.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code MaybeSource}
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> concatMapMaybe(@NonNull Function<? super T, ? extends MaybeSource<? extends R>> mapper,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableConcatMap<>(this, v -> {
                    var m = mapper.apply(v);
                    return fromMaybe(m);
                }, config.bufferSize(), config.errorMode(), null));
    }

    /**
     * Maps each upstream item onto a {@link SingleSource} and relays the inner values one after
     * the other: an inner value is emitted before the next one starts.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code SingleSource}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> concatMapSingle(@NonNull Function<? super T, ? extends SingleSource<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return concat(map(v -> {
                    // Workaround for Eclipse compiler and JLS inference grey area
                    var m = mapper.apply(v);
                    return fromSingle(m);
                }));
    }

    /**
     * Maps each upstream item onto a {@link SingleSource} and relays the inner values one after
     * the other: an inner value is emitted before the next one starts.
     * <p>
     * The {@code config} behaves the same way as with
     * {@link #concatMap(Function, StandardBufferedConfig)}.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code SingleSource}
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> concatMapSingle(@NonNull Function<? super T, ? extends SingleSource<? extends R>> mapper,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableConcatMap<>(this, v -> {
                    // Workaround for Eclipse compiler and JLS inference grey area
                    var m = mapper.apply(v);
                    return fromSingle(m);
                }, config.bufferSize(), config.errorMode(), null));
    }

    /**
     * Maps each upstream item onto a {@link Stream} and relays the inner values one after
     * the other: the values of a stream are emitted before the next one starts. The stream
     * is closed when its values have been relayed.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code Stream} of elements
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> concatMapStream(@NonNull Function<? super T, ? extends Stream<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return concat(map(v -> fromStream(mapper.apply(v))));
    }

    /**
     * Maps each upstream item onto a {@link Stream} and relays the inner values one after
     * the other: the values of a stream are emitted before the next one starts. The stream
     * is closed when its values have been relayed.
     * <p>
     * The {@code config} behaves the same way as with
     * {@link #concatMap(Function, StandardBufferedConfig)}.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code Stream} of elements
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> concatMapStream(@NonNull Function<? super T, ? extends Stream<? extends R>> mapper,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableConcatMap<>(this, v -> fromStream(mapper.apply(v)), config.bufferSize(), config.errorMode(), null));
    }

    /**
     * Maps each upstream item onto a {@code Streamable} and relays the inner sequences
     * one after the other: an inner sequence runs to completion before the next one starts.
     * <p>
     * In this pull-based variant the {@link StandardBufferedConfig#bufferSize() bufferSize} limits
     * how many upstream items may be pulled ahead of the currently running inner sequence
     * (the item being processed counts towards the budget), and the
     * {@link StandardBufferedConfig#errorMode() errorMode} governs error handling:
     * {@link ErrorMode#IMMEDIATE} stops at the failure, {@link ErrorMode#BOUNDARY} drops the
     * buffered items and finishes the current inner sequence before signaling the error and
     * {@link ErrorMode#END} still processes the buffered items and relays the error(s) at the very end.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> concatMap(@NonNull Function<? super T, ? extends Streamable<? extends R>> mapper,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableConcatMap<>(this, mapper, config.bufferSize(), config.errorMode(), null));
    }

    /**
     * Maps each upstream item onto a {@code Streamable} and relays the inner sequences
     * one after the other: an inner sequence runs to completion before the next one starts,
     * with the {@code mapper} function executed on the provided {@link Scheduler}.
     * <p>
     * The {@code config} behaves the same way as with
     * {@link #concatMap(Function, StandardBufferedConfig)}.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @param scheduler the scheduler where the {@code mapper} function is executed
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code scheduler} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> concatMap(@NonNull Function<? super T, ? extends Streamable<? extends R>> mapper,
            @NonNull Scheduler scheduler, @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableConcatMap<>(this, mapper, config.bufferSize(), config.errorMode(), scheduler));
    }

    /**
     * Maps each upstream item onto a {@link CompletableSource} and subscribes to them one after
     * the other completes.
     * @param mapper the function that turns an upstream item into a {@code CompletableSource}
     * @return the new {@code Completable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default Completable concatMapCompletable(@NonNull Function<? super T, ? extends CompletableSource> mapper) {
        return concatMapCompletable(mapper, StandardBufferedConfig.MIN_DEFAULT);
    }

    /**
     * Maps each upstream item onto a {@link CompletableSource} and subscribes to them one after
     * the other completes.
     * <p>
     * In this pull-based variant the {@link StandardBufferedConfig#bufferSize() bufferSize} limits
     * how many upstream items may be pulled ahead of the currently subscribed
     * {@code CompletableSource} (the one being subscribed counts towards the budget), and the
     * {@link StandardBufferedConfig#errorMode() errorMode} governs error handling:
     * {@link ErrorMode#IMMEDIATE} stops at the failure and disposes the running source,
     * {@link ErrorMode#BOUNDARY} drops the buffered items and lets the current source finish
     * before signaling the error and {@link ErrorMode#END} still subscribes to the buffered
     * sources and relays the error(s) at the very end.
     * @param mapper the function that turns an upstream item into a {@code CompletableSource}
     * @param config the configuration record for this operator
     * @return the new {@code Completable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default Completable concatMapCompletable(@NonNull Function<? super T, ? extends CompletableSource> mapper,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableConcatMapCompletable<>(this, mapper, config.errorMode(), config.bufferSize()));
    }

    /**
     * Concatenates the current sequence with the given {@code Streamable}: all items of the current
     * {@code Streamable} are emitted, then the items of the other {@code Streamable}.
     * @param other the {@code Streamable} to append after the current sequence completes
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> concatWith(@NonNull Streamable<? extends T> other) {
        Objects.requireNonNull(other, "other is null");
        return concat(Streamable.just(this, other));
    }

    /**
     * Concatenates the current sequence with the given {@link SingleSource}: all items of the current
     * {@code Streamable} are emitted, then the single value.
     * @param other the {@code SingleSource} to append after the current sequence completes
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> concatWith(@NonNull SingleSource<? extends T> other) {
        Objects.requireNonNull(other, "other is null");
        return concat(Streamable.just(this, fromSingle(other)));
    }

    /**
     * Concatenates the current sequence with the given {@link MaybeSource}: all items of the current
     * {@code Streamable} are emitted, then the optional value if present.
     * @param other the {@code MaybeSource} to append after the current sequence completes
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> concatWith(@NonNull MaybeSource<? extends T> other) {
        Objects.requireNonNull(other, "other is null");
        return concat(Streamable.just(this, fromMaybe(other)));
    }

    /**
     * Concatenates the current sequence with the given {@link CompletableSource}: all items of the current
     * {@code Streamable} are emitted, then the completion of the other source.
     * @param other the {@code CompletableSource} to append after the current sequence completes
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> concatWith(@NonNull CompletableSource other) {
        Objects.requireNonNull(other, "other is null");
        return concat(Streamable.just(this, fromCompletable(other)));
    }

    /**
     * Transforms the current {@code Streamable} by applying the given {@link StreamableTransformer}
     * function to it.
     * <p>
     * This method operates on the {@code Streamable} itself whereas {@link #lift} operates on the
     * {@code Streamable}'s {@link Streamer}s. If the operator you are creating is designed to act
     * on the individual items of the current {@code Streamable}, use {@link #lift}. If your operator
     * is designed to transform the current {@code Streamable} as a whole, use {@code compose}.
     * @param <R> the value type of the output {@code Streamable}
     * @param composer the function that transforms the current {@code Streamable}
     * @return the new composed {@code Streamable} instance
     * @throws NullPointerException if {@code composer} is {@code null} or returns a {@code null} {@code Streamable}
     */
    @SuppressWarnings("unchecked")
    @CheckReturnValue
    @NonNull
    default <@NonNull R> Streamable<R> compose(@NonNull StreamableTransformer<? super T, ? extends R> composer) {
        Objects.requireNonNull(composer, "composer is null");
        var result = ((StreamableTransformer<T, R>) composer).apply(this);
        if (result == null) {
            throw new NullPointerException("The composer returned a null Streamable");
        }
        return RxJavaPlugins.onAssembly(result);
    }

    /**
     * Signals {@code true} if the upstream emitted the given item (via
     * {@code equals}-based comparison) before completing, {@code false} otherwise.
     * <p>
     * The upstream is cancelled as soon as the item is found.
     * @param item the item to look for (not {@code null})
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code item} is {@code null}
     * @see #any(Predicate)
     */
    @CheckReturnValue
    @NonNull
    default Single<Boolean> contains(@NonNull Object item) {
        Objects.requireNonNull(item, "item is null");
        return any(Functions.equalsWith(item));
    }

    /**
     * Counts all upstream items and emits the count as a {@code Single}.
     * @return the new {@code Single} instance
     */
    @CheckReturnValue
    @NonNull
    default Single<Long> count() {
        return collect(Collectors.counting()).lastOrError();
    }

    /**
     * Collects all upstream values via the use of a {@link Collector} configuration
     * and emits its resulting value as a single item of the returned {@code Streamable}.
     * <p>
     * See {@link Collectors} for the most typical collector standard implementations.
     * @param <A> the accumulator type of the collector
     * @param <R> the result type of the collector and the returned {@code Streamamble}
     * @param collector the Java collector instance to use
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code collector} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <A, R> Streamable<R> collect(@NonNull Collector<T, A, R> collector) {
        Objects.requireNonNull(collector, "collector is null");
        return RxJavaPlugins.onAssembly(new StreamableCollector<>(this, collector));
    }

    /**
     * Collects all upstream values into a data structure, provided for each streamer, via
     * a custom collector callback and emits this single item as the result of the returned
     * {@code Streamable}.
     * @param <U> the element type of the data structure and returned value
     * @param initialItemSupplier provides an individual item for each streamer to collect upstream items into
     * @param collector the callback that receives the individual data structure item and the current upstream value
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code initialItemSupplier} or {@code collector} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <U> Streamable<U> collect(Supplier<? extends U> initialItemSupplier, BiConsumer<? super U, ? super T> collector) {
        Objects.requireNonNull(initialItemSupplier, "initialItemSupplier is null");
        Objects.requireNonNull(collector, "collector is null");
        return RxJavaPlugins.onAssembly(new StreamableCollect<>(this, initialItemSupplier, collector));
    }

    /**
     * Delays the delivery of each upstream item via a per-item indicator
     * {@code Streamable}: the item is relayed only after its indicator emitted
     * its first item, or immediately if the indicator turns out to be empty.
     * <p>
     * An {@code onError} from the current {@code Streamable} or from an indicator
     * is relayed immediately.
     * @param <U> the element type of the indicator sequences (ignored)
     * @param itemDelayIndicator the function that returns a {@code Streamable} for each
     *                           upstream item to indicate when that item should be relayed
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code itemDelayIndicator} is {@code null}
     *                              or returns a {@code null} {@code Streamable}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <@NonNull U> Streamable<T> delay(@NonNull Function<? super T, ? extends Streamable<U>> itemDelayIndicator) {
        Objects.requireNonNull(itemDelayIndicator, "itemDelayIndicator is null");
        return flatMap(v -> fromSingle(itemDelayIndicator.apply(v).elementAt(0).map(_ -> v).defaultIfEmpty(v)),
                StandardConcurrentConfig.DEFAULT);
    }

    /**
     * Debounces the current {@code Streamable} via a per-item indicator {@code Streamable}:
     * each item is held back and emitted only when the indicator returned for it emitted
     * its first item; an item superseded by a subsequent item is dropped.
     * <p>
     * An indicator turning out to be empty means its item is emitted only when the current
     * {@code Streamable} completes.
     * @param <U> the element type of the indicator sequences (ignored)
     * @param debounceIndicator the function that returns a {@code Streamable} for each upstream
     *                          item to indicate when that item should be emitted
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code debounceIndicator} is {@code null}
     *                              or returns a {@code null} {@code Streamable}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <@NonNull U> Streamable<T> debounce(@NonNull Function<? super T, ? extends Streamable<U>> debounceIndicator) {
        Objects.requireNonNull(debounceIndicator, "debounceIndicator is null");
        return RxJavaPlugins.onAssembly(new StreamableDebounce<>(this, debounceIndicator));
    }

    /**
     * Debounces the current {@code Streamable} by holding back each item for the given
     * time window on the computation {@link Scheduler}: the latest held item is emitted
     * when a window turns out to be quiet, items superseded within their window are dropped.
     * @param timeout the time a produced item has to be quiet for before it is emitted
     * @param unit the time unit of the timeout
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @CheckReturnValue
    @NonNull
    default Streamable<T> debounce(long timeout, @NonNull TimeUnit unit) {
        return debounce(timeout, unit, Schedulers.computation());
    }

    /**
     * Debounces the current {@code Streamable} by holding back each item for the given
     * time window on the specified {@link Scheduler}: the latest held item is emitted
     * when a window turns out to be quiet, items superseded within their window are dropped.
     * @param timeout the time a produced item has to be quiet for before it is emitted
     * @param unit the time unit of the timeout
     * @param scheduler the {@code Scheduler} where the windows are awaited
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    default Streamable<T> debounce(long timeout, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return RxJavaPlugins.onAssembly(new StreamableDebounceTimed<>(this, timeout, unit, scheduler, null));
    }

    /**
     * Debounces the current {@code Streamable} by holding back each item for the given
     * time window on the specified {@link Scheduler}: the latest held item is emitted
     * when a window turns out to be quiet and items superseded within their window are
     * reported via {@code onDropped} and dropped.
     * @param timeout the time a produced item has to be quiet for before it is emitted
     * @param unit the time unit of the timeout
     * @param scheduler the {@code Scheduler} where the windows are awaited
     * @param onDropped the callback invoked with each item dropped by a subsequent item
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit}, {@code scheduler} or {@code onDropped} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    default Streamable<T> debounce(long timeout, @NonNull TimeUnit unit, @NonNull Scheduler scheduler,
            @NonNull Consumer<? super T> onDropped) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        Objects.requireNonNull(onDropped, "onDropped is null");
        return RxJavaPlugins.onAssembly(new StreamableDebounceTimed<>(this, timeout, unit, scheduler, onDropped));
    }

    /**
     * Signals the given default item if the current sequence turns out to be empty.
     * @param defaultItem the item to signal when the current sequence is empty
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code defaultItem} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> defaultIfEmpty(@NonNull T defaultItem) {
        Objects.requireNonNull(defaultItem, "defaultItem is null");
        return switchIfEmpty(just(defaultItem));
    }

    /**
     * Delays the delivery of each upstream item by the given time amount.
     * @param time the delay time
     * @param unit the time unit
     * @param scheduler the scheduler where the timed wait is happening
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    default Streamable<T> delay(long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        return delay(time, unit, scheduler, false);
    }

    /**
     * Delays the delivery of each upstream item by the given time amount
     * and optionally the error signal as well.
     * @param time the delay time
     * @param unit the time unit
     * @param scheduler the scheduler where the timed wait is happening
     * @param delayError if {@code true}, the error signal is delayed by the same time
     *                   amount, otherwise it is relayed immediately
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    default Streamable<T> delay(long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler, boolean delayError) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return RxJavaPlugins.onAssembly(new StreamableDelay<>(this, time, unit, scheduler, delayError));
    }

    /**
     * Delays the delivery of each upstream item by the given time amount.
     * <p>
     * The timed wait happens on the {@link Schedulers#computation() computation} scheduler.
     * @param time the delay time
     * @param unit the time unit
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @CheckReturnValue
    @NonNull
    default Streamable<T> delay(long time, @NonNull TimeUnit unit) {
        return delay(time, unit, Schedulers.computation());
    }

    /**
     * Delays the subscription to the current {@code Streamable} until the
     * {@code subscriptionIndicator} {@code Streamable} emits its first item or
     * completes normally, then delays the delivery of each upstream item via a
     * per-item indicator {@code Streamable}: the item is relayed only after its
     * indicator emitted its first item, or immediately if the indicator turns out
     * to be empty.
     * <p>
     * An {@code onError} from the current {@code Streamable} or from either indicator
     * is relayed immediately.
     * @param <U> the element type of the subscription indicator (ignored)
     * @param <V> the element type of the item indicator sequences (ignored)
     * @param subscriptionIndicator the {@code Streamable} that triggers the subscription
     *                              to the current {@code Streamable} once it emits its
     *                              first item or completes normally
     * @param itemDelayIndicator the function that returns a {@code Streamable} for each
     *                           upstream item to indicate when that item should be relayed
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code subscriptionIndicator} or {@code itemDelayIndicator}
     *                              is {@code null} or the item indicator returns a
     *                              {@code null} {@code Streamable}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <@NonNull U, @NonNull V> Streamable<T> delay(@NonNull Streamable<U> subscriptionIndicator,
            @NonNull Function<? super T, ? extends Streamable<V>> itemDelayIndicator) {
        Objects.requireNonNull(subscriptionIndicator, "subscriptionIndicator is null");
        Objects.requireNonNull(itemDelayIndicator, "itemDelayIndicator is null");
        return subscriptionIndicator.take(1)
                .flatMap(_ -> Streamable.<T>empty(), StandardConcurrentConfig.DEFAULT)
                .concatWith(this.delay(itemDelayIndicator));
    }

    /**
     * Delays the subscription to the current {@code Streamable} until the other
     * {@code Streamable} emits its first item or completes normally; the items of
     * the indicator are not relayed to the returned {@code Streamable}.
     * <p>
     * If the indicator fails, that error is relayed and the current {@code Streamable}
     * is not subscribed at all.
     * @param <U> the element type of the indicator sequence (ignored)
     * @param subscriptionIndicator the {@code Streamable} that triggers the subscription
     *                              to the current {@code Streamable} once it emits its
     *                              first item or completes normally
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code subscriptionIndicator} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <@NonNull U> Streamable<T> delaySubscription(@NonNull Streamable<U> subscriptionIndicator) {
        Objects.requireNonNull(subscriptionIndicator, "subscriptionIndicator is null");
        return subscriptionIndicator.take(1)
                .flatMap(_ -> Streamable.<T>empty(), StandardConcurrentConfig.DEFAULT)
                .concatWith(this);
    }

    /**
     * Delays the subscription to the current {@code Streamable} by the given time amount
     * while the wait happens on the {@link Schedulers#computation() computation} scheduler.
     * <p>
     * If the current {@code Streamable} fails, the error is relayed only after the delay
     * elapsed as well.
     * @param time the time amount to wait before subscribing to the current {@code Streamable}
     * @param unit the time unit of {@code time}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @see #delaySubscription(Streamable)
     */
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @CheckReturnValue
    @NonNull
    default Streamable<T> delaySubscription(long time, @NonNull TimeUnit unit) {
        return delaySubscription(time, unit, Schedulers.computation());
    }

    /**
     * Delays the subscription to the current {@code Streamable} by the given time amount
     * while the wait happens on the given {@link Scheduler}.
     * <p>
     * If the current {@code Streamable} fails, the error is relayed only after the delay
     * elapsed as well.
     * @param time the time amount to wait before subscribing to the current {@code Streamable}
     * @param unit the time unit of {@code time}
     * @param scheduler the scheduler where the timed wait is happening
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @see #delaySubscription(Streamable)
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    default Streamable<T> delaySubscription(long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return delaySubscription(timer(time, unit, scheduler));
    }

    /**
     * Maps each upstream item to a {@link Notification} via the given {@code selector} and relays
     * it accordingly: an {@code onNext} notification yields its value, an {@code onComplete} or
     * {@code onError} notification terminates the sequence and the upstream is not pulled any further.
     * @param <R> the element type of the resulting sequence
     * @param selector the function that returns the {@code Notification} for an upstream item
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code selector} is {@code null} or returns a {@code null} {@code Notification}
     */
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> dematerialize(@NonNull Function<? super T, Notification<R>> selector) {
        Objects.requireNonNull(selector, "selector is null");
        return RxJavaPlugins.onAssembly(new StreamableDematerialize<>(this, selector));
    }

    /**
     * Relays only those items of the current sequence realization that haven't been seen before,
     * comparing the items directly.
     * @return the new {@code Streamable} instance
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> distinct() {
        return distinct(v -> v, () -> new HashSet<>());
    }

    /**
     * Relays only those items of the current sequence realization whose key, extracted by the
     * given selector, hasn't been seen before.
     * @param <K> the key type
     * @param keySelector the function to extract a key from each item
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code keySelector} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull K> Streamable<T> distinct(@NonNull Function<? super T, ? extends K> keySelector) {
        return distinct(keySelector, () -> new HashSet<>());
    }

    /**
     * Relays only those items of the current sequence realization whose key, extracted by the
     * given selector, hasn't been seen before in the given collection.
     * @param <K> the key type
     * @param keySelector the function to extract a key from each item
     * @param collectionSupplier the supplier of the collection tracking the already seen keys;
     *                           adding a key returning {@code false} marks the item a duplicate
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code keySelector} or {@code collectionSupplier} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull K> Streamable<T> distinct(@NonNull Function<? super T, ? extends K> keySelector,
            @NonNull Supplier<? extends Collection<? super K>> collectionSupplier) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        Objects.requireNonNull(collectionSupplier, "collectionSupplier is null");
        return RxJavaPlugins.onAssembly(new StreamableDistinct<>(this, keySelector, collectionSupplier));
    }

    /**
     * Relays only those items of the current sequence realization that are distinct from their
     * immediate predecessors, comparing the items directly.
     * <p>
     * Note that the operator always retains the latest item from upstream regardless of the
     * comparison result and uses it in the next comparison with the next upstream item.
     * @return the new {@code Streamable} instance
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> distinctUntilChanged() {
        return distinctUntilChanged(v -> v);
    }

    /**
     * Relays only those items of the current sequence realization that are distinct from their
     * immediate predecessors, according to the key extracted by the given selector and compared
     * via {@link Object#equals(Object)}.
     * <p>
     * Note that the operator always retains the latest item from upstream regardless of the
     * comparison result and uses it in the next comparison with the next upstream item.
     * @param <K> the key type
     * @param keySelector the function to extract a key from each item
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code keySelector} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull K> Streamable<T> distinctUntilChanged(@NonNull Function<? super T, ? extends K> keySelector) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        return RxJavaPlugins.onAssembly(new StreamableDistinctUntilChanged<T, K>(this, keySelector, ObjectHelper.equalsPredicate()));
    }

    /**
     * Relays only those items of the current sequence realization that are distinct from their
     * immediate predecessors, according to the given {@link BiPredicate} comparer.
     * <p>
     * Note that the operator always retains the latest item from upstream regardless of the
     * comparison result and uses it in the next comparison with the next upstream item.
     * @param comparer the function that receives the previous item and the current item and is
     *                 expected to return {@code true} if the two are equal, thus skipping the current item
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code comparer} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> distinctUntilChanged(@NonNull BiPredicate<? super T, ? super T> comparer) {
        Objects.requireNonNull(comparer, "comparer is null");
        return RxJavaPlugins.onAssembly(new StreamableDistinctUntilChanged<T, T>(this, v -> v, comparer));
    }

    /**
     * Calls the given consumer with each item after the downstream moved past it: when it pulls
     * for the next item, before that pull is relayed to the upstream, or when it finishes the
     * stream, whichever happens first.
     * <p>
     * Unlike {@link Flowable#doAfterNext(Consumer)}, the pull model hands an item over through
     * {@link Streamer#current()} and has no signal for a failing downstream handler, therefore
     * the consumer is also invoked when the downstream finishes the stream right after taking
     * the item. The item is relayed downstream unmodified.
     * <p>
     * If the consumer throws at a pull, the exception replaces the outcome of that pull; if it
     * throws at the end of the stream, the exception is relayed through the {@code finish()}
     * stage of the stream, combined with the upstream failure, if any.
     * @param onAfterNext the callback to invoke with the item the downstream moved past
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code onAfterNext} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> doAfterNext(@NonNull Consumer<? super T> onAfterNext) {
        Objects.requireNonNull(onAfterNext, "onAfterNext is null");
        return RxJavaPlugins.onAssembly(new StreamableDoAfterNext<>(this, onAfterNext));
    }

    /**
     * Calls the specified {@link Action} after the terminal signal, the normal completion or
     * a failure, was relayed to the downstream: when the stream is finished, after the upstream's
     * {@link Streamer#finish() finish} completed.
     * <p>
     * Unlike {@link #doFinally(Action)}, the action is not called if the consumer stops early or
     * the stream was cancelled. If the action throws, the exception is relayed through the
     * {@code finish()} stage of the stream, combined with the upstream failure, if any.
     * @param onAfterTerminate the action to invoke once the stream ended with a terminal signal
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code onAfterTerminate} is {@code null}
     * @see #doOnTerminate(Action)
     * @see #doFinally(Action)
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> doAfterTerminate(@NonNull Action onAfterTerminate) {
        Objects.requireNonNull(onAfterTerminate, "onAfterTerminate is null");
        return RxJavaPlugins.onAssembly(new StreamableDoAfterTerminate<>(this, onAfterTerminate));
    }

    /**
     * Calls the specified {@link Action} once the sequence ends: after the upstream completes,
     * fails or the consumer stops early, when the stream is finished.
     * <p>
     * If the action throws, the exception is relayed through the {@code finish()} stage of the
     * stream, combined with the upstream failure, if any.
     * @param onFinally the action to invoke when the sequence ends for any reason
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code onFinally} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> doFinally(@NonNull Action onFinally) {
        Objects.requireNonNull(onFinally, "onFinally is null");
        return intercept(StreamableHelper.createOnFinally(onFinally));
    }

    /**
     * Calls the specified {@link Action} when the downstream cancels the stream, that is, disposes
     * the {@link StreamerCancellation} it handed to {@link #stream(StreamerCancellation)}.
     * <p>
     * The action is invoked on the thread that disposes the cancellation, at most once per stream,
     * and not after the terminal signal was relayed or the stream was finished. Unlike
     * {@link Flowable#doOnCancel(Action)}, stopping early, such as via {@link #take(long)}, finishes
     * the stream instead of cancelling it and does not invoke the action. If the action throws,
     * the exception is routed to the {@link RxJavaPlugins#onError(Throwable)} global error handler.
     * @param onCancel the action to invoke when the downstream cancels the stream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code onCancel} is {@code null}
     * @see #doFinally(Action)
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> doOnCancel(@NonNull Action onCancel) {
        Objects.requireNonNull(onCancel, "onCancel is null");
        return RxJavaPlugins.onAssembly(new StreamableDoOnCancel<>(this, onCancel));
    }

    /**
     * Calls the specified {@link Action} when the upstream completes normally without an error.
     * @param onComplete the action to invoke upon normal completion
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code onComplete} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> doOnComplete(@NonNull Action onComplete) {
        Objects.requireNonNull(onComplete, "onComplete is null");
        return intercept(StreamableHelper.createOnComplete(onComplete));
    }

    /**
     * Calls the given consumer with a {@link Notification} for each upstream signal:
     * an item wrapped into {@code Notification.createOnNext}, the normal completion
     * wrapped into {@code Notification.createOnComplete} and a failure wrapped into
     * {@code Notification.createOnError}, before the signal is relayed downstream.
     * @param onNotification the callback to invoke with the {@code Notification} of each signal
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code onNotification} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> doOnEach(@NonNull Consumer<@NonNull ? super Notification<T>> onNotification) {
        Objects.requireNonNull(onNotification, "onNotification is null");
        return intercept(StreamableHelper.createOnEach(onNotification));
    }

    /**
     * Calls the specified {@link java.util.concurrent.Flow.Subscriber Flow.Subscriber}'s {@code onNext}, {@code onError} and {@code onComplete}
     * methods with the respective upstream signals before the signal is relayed downstream.
     * <p>
     * Any {@link Throwable} thrown from the {@code Subscriber}'s methods is relayed to the downstream
     * as-is, replacing the original signal if any.
     * @param subscriber
     *            the {@code Subscriber} to be notified about {@code onNext}, {@code onError} and
     *            {@code onComplete} events on its respective methods before the actual downstream
     *            {@code Subscriber} gets notified
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code subscriber} is {@code null}
     * @see <a href="http://reactivex.io/documentation/operators/do.html">ReactiveX operators documentation: Do</a>
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> doOnEach(@NonNull Flow.Subscriber<? super T> subscriber) {
        Objects.requireNonNull(subscriber, "subscriber is null");
        return doOnEach(notification -> {
            if (notification.isOnNext()) {
                subscriber.onNext(notification.getValue());
            } else
            if (notification.isOnError()) {
                subscriber.onError(notification.getError());
            } else {
                subscriber.onComplete();
            }
        });
    }

    /**
     * Calls the specific {@link Consumer} if there is an error from the upstream.
     * @param consumer the consumer to call with the Throwable
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code consumer} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> doOnError(@NonNull Consumer<? super Throwable> consumer) {
        Objects.requireNonNull(consumer, "consumer is null");
        return intercept(StreamableHelper.createOnError(consumer));
    }

    /**
     * Calls the appropriate callbacks for the lifecycle events of the sequence: the handshake,
     * the pulls and the cancellation.
     * <p>
     * Unlike {@link Flowable#doOnLifecycle(Consumer, LongConsumer, Action)}, the pull model has no
     * {@code Subscription} and no request amounts: {@code onSubscribe} receives the
     * {@code StreamerCancellation} itself, the same instance the downstream registers its resources
     * with and whose disposal cancels the stream, and {@code onRequest} is called with {@code 1}
     * before every pull relayed to the upstream, including the pull that observes the end of the
     * sequence, because one {@link Streamer#next()} call is one request of one item in this model.
     * <p>
     * {@code onSubscribe} runs before the first pull is relayed to the upstream; if it throws, the
     * exception is signaled as the failure of the first pull. If {@code onRequest} throws, the
     * exception is signaled as the failure of that pull. {@code onCancel} runs when the downstream
     * disposes the cancellation, at most once per stream, and not after the terminal signal was
     * relayed or the stream was finished: stopping early, such as via {@link #take(long)}, finishes
     * the stream instead of cancelling it and does not invoke the action. If {@code onCancel}
     * throws, the exception is routed to the {@link RxJavaPlugins#onError(Throwable)} global error
     * handler.
     * @param onSubscribe the callback to invoke with the downstream's {@code StreamerCancellation}
     * @param onRequest the callback to invoke with {@code 1} before every pull
     * @param onCancel the action to invoke when the downstream cancels the stream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code onSubscribe}, {@code onRequest} or {@code onCancel} is {@code null}
     * @see #doOnSubscribe(Consumer)
     * @see #doOnCancel(Action)
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> doOnLifecycle(@NonNull Consumer<? super StreamerCancellation> onSubscribe,
            @NonNull LongConsumer onRequest, @NonNull Action onCancel) {
        Objects.requireNonNull(onSubscribe, "onSubscribe is null");
        Objects.requireNonNull(onRequest, "onRequest is null");
        Objects.requireNonNull(onCancel, "onCancel is null");
        return RxJavaPlugins.onAssembly(new StreamableDoOnLifecycle<>(this, onSubscribe, onRequest, onCancel));
    }

    /**
     * Calls the given consumer whenever an upstream item becomes available.
     * @param consumer the callback to invoke with the next item from upstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code consumer} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> doOnNext(@NonNull Consumer<? super T> consumer) {
        Objects.requireNonNull(consumer, "consumer is null");
        return intercept(new StreamableInterceptConfig<>(v -> { consumer.accept(v); return v; } ));
    }

    /**
     * Calls the given consumer with the {@link StreamerCancellation} the downstream provided when
     * it realized this {@code Streamable} via {@link #stream(StreamerCancellation)}, before the
     * first pull is relayed to the upstream.
     * <p>
     * Unlike {@link Flowable#doOnSubscribe(Consumer)}, the pull model has no {@code Subscription}:
     * the consumer receives the {@code StreamerCancellation} itself, the same instance the
     * downstream registers its resources with and whose disposal cancels the stream. If the
     * consumer throws, the exception is signaled as the failure of the first pull.
     * @param onSubscribe the callback to invoke with the downstream's {@code StreamerCancellation}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code onSubscribe} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> doOnSubscribe(@NonNull Consumer<? super StreamerCancellation> onSubscribe) {
        Objects.requireNonNull(onSubscribe, "onSubscribe is null");
        return intercept(new StreamableInterceptConfig<>((cancellation, v) -> {
            onSubscribe.accept(cancellation);
            return v;
        }, (_, v) -> v, v -> v, (_, v) -> v));
    }

    /**
     * Calls the specified {@link Action} when the upstream completes normally or fails,
     * before the terminal signal is relayed downstream.
     * <p>
     * Unlike {@link #doFinally(Action)}, the action is not called if the consumer stops early.
     * If the action throws, its exception replaces the normal completion, or is added as
     * suppressed to the upstream failure.
     * @param onTerminate the action to invoke upon normal completion or failure
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code onTerminate} is {@code null}
     * @see #doFinally(Action)
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> doOnTerminate(@NonNull Action onTerminate) {
        Objects.requireNonNull(onTerminate, "onTerminate is null");
        return intercept(StreamableHelper.createOnTerminate(onTerminate));
    }

    /**
     * Returns a {@link Maybe} that emits the item found at a specified index in a sequence of emissions from
     * this {@code Streamable} or completes if this {@code Streamable} has fewer elements than index.
     * @param index the zero-based index of the item to retrieve
     * @return the new {@code Maybe} instance
     * @throws IllegalArgumentException if {@code index} is negative
     * @see #elementAt(long, Object)
     * @see #elementAtOrError(long)
     */
    @CheckReturnValue
    @NonNull
    default Maybe<T> elementAt(long index) {
        if (index < 0) {
            throw new IllegalArgumentException("index >= 0 required but it was " + index);
        }
        return RxJavaPlugins.onAssembly(new StreamableElementAtMaybe<>(this, index));
    }

    /**
     * Returns a {@link Single} that emits the item found at a specified index in a sequence of emissions from
     * this {@code Streamable}, or a default item if that index is out of range.
     * @param index the zero-based index of the item to retrieve
     * @param defaultItem the item to signal if the index is out of range
     * @return the new {@code Single} instance
     * @throws IllegalArgumentException if {@code index} is negative
     * @throws NullPointerException if {@code defaultItem} is {@code null}
     * @see #elementAt(long)
     * @see #elementAtOrError(long)
     */
    @CheckReturnValue
    @NonNull
    default Single<T> elementAt(long index, @NonNull T defaultItem) {
        if (index < 0) {
            throw new IllegalArgumentException("index >= 0 required but it was " + index);
        }
        Objects.requireNonNull(defaultItem, "defaultItem is null");
        return RxJavaPlugins.onAssembly(new StreamableElementAtSingle<>(this, index, defaultItem));
    }

    /**
     * Returns a {@link Single} that emits the item found at a specified index in a sequence of emissions from
     * this {@code Streamable} or signals a {@link NoSuchElementException} if this {@code Streamable}
     * has fewer elements than index.
     * @param index the zero-based index of the item to retrieve
     * @return the new {@code Single} instance
     * @throws IllegalArgumentException if {@code index} is negative
     * @see #elementAt(long)
     * @see #elementAt(long, Object)
     */
    @CheckReturnValue
    @NonNull
    default Single<T> elementAtOrError(long index) {
        if (index < 0) {
            throw new IllegalArgumentException("index >= 0 required but it was " + index);
        }
        return RxJavaPlugins.onAssembly(new StreamableElementAtSingle<>(this, index, null));
    }

    /**
     * Maps each upstream item onto a {@code Streamable} and runs them concurrently while
     * relaying inner items as first-come-first-served manner.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> flatMap(@NonNull Function<? super T, ? extends Streamable<? extends R>> mapper,
            @NonNull StandardConcurrentConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableFlatMap<>(this, mapper, config.maxConcurrency()));
    }

    /**
     * Maps each upstream item onto a {@code Streamable} and runs up to
     * {@link StandardConcurrentBufferedConfig#maxConcurrency() maxConcurrency} of them
     * concurrently while relaying their items as they arrive in a first-come-first-served
     * manner.
     * <p>
     * This operator works like
     * {@link #flatMap(Function, StandardConcurrentBufferedConfig)} with
     * {@link StandardConcurrentBufferedConfig#DEFAULT} and works like {@link Flowable#flatMap(Function)}
     * with its default settings.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> flatMap(@NonNull Function<? super T, ? extends Streamable<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return flatMap(mapper, StandardConcurrentBufferedConfig.DEFAULT);
    }

    /**
     * Maps each upstream item onto a {@code Streamable} and runs up to
     * {@link StandardConcurrentBufferedConfig#maxConcurrency() maxConcurrency} of them
     * concurrently while relaying their items as they arrive in a first-come-first-served
     * manner.
     * <p>
     * The memory contract: up to {@code maxConcurrency} inner sequences may buffer up to
     * {@link StandardConcurrentBufferedConfig#bufferSize() bufferSize} items each ahead of
     * the merge point, i.e., up to {@code maxConcurrency * bufferSize} items may accumulate
     * in memory while the downstream consumes slowly. The
     * {@link StandardConcurrentBufferedConfig#errorMode() errorMode} governs error handling:
     * {@link ErrorMode#IMMEDIATE} stops at the failure and disposes the running sources,
     * {@link ErrorMode#BOUNDARY} relays the buffered items of the failing inner source before
     * disposing the others and signaling the error and {@link ErrorMode#END} drains all the
     * running and buffered inner sources before relaying the error(s) at the very end.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> flatMap(@NonNull Function<? super T, ? extends Streamable<? extends R>> mapper,
            @NonNull StandardConcurrentBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableFlatMapBuffered<>(this, mapper,
                config.maxConcurrency(), config.bufferSize(), config.errorMode(), null, null));
    }

    /**
     * Maps each upstream item onto a {@code Streamable}, merges these inner sequences
     * concurrently (first-come-first-served) and combines each inner item with the very
     * outer item the inner sequence was created from via a function.
     * <p>
     * This operator works like
     * {@link #flatMap(Function, BiFunction, StandardConcurrentBufferedConfig)} with
     * {@link StandardConcurrentBufferedConfig#DEFAULT} and works like
     * {@link Flowable#flatMap(Function, BiFunction)} with its default settings.
     * @param <U> the element type of the inner sequences
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @param combiner the function that combines an outer item with an inner item of the
     *                 sequence the outer item created
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code combiner} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <U, R> Streamable<R> flatMap(@NonNull Function<? super T, ? extends Streamable<? extends U>> mapper,
            @NonNull BiFunction<? super T, ? super U, ? extends R> combiner) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return flatMap(StreamableFlatMapBuffered.withCombiner(mapper, combiner),
                StandardConcurrentBufferedConfig.DEFAULT);
    }

    /**
     * Maps each upstream item or the upstream's terminal event onto a {@code Streamable},
     * runs up to {@link StandardConcurrentBufferedConfig#maxConcurrency() maxConcurrency} of
     * them concurrently and relays their items as they arrive in a first-come-first-served
     * manner: an upstream error is replaced by the inner sequence the {@code onErrorMapper}
     * maps it onto and the upstream completion is replaced by the inner sequence the
     * {@code onCompleteSupplier} provides; both continuation sequences are merged like any
     * other inner sequence.
     * <p>
     * This operator works like
     * {@link #flatMap(Function, Function, Supplier, StandardConcurrentBufferedConfig)} with
     * {@link StandardConcurrentBufferedConfig#DEFAULT} and works like
     * {@link Flowable#flatMap(Function, Function, Supplier)} with its default settings.
     * @param <R> the element type of the output sequence
     * @param onNextMapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @param onErrorMapper the function that turns an upstream error into a {@code Streamable} inner sequence
     * @param onCompleteSupplier the supplier that returns a {@code Streamable} inner sequence
     *                           to be merged when the upstream completes normally
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code onNextMapper} or {@code onErrorMapper} or {@code onCompleteSupplier} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> flatMap(@NonNull Function<? super T, ? extends Streamable<? extends R>> onNextMapper,
            @NonNull Function<? super Throwable, ? extends Streamable<? extends R>> onErrorMapper,
            @NonNull Supplier<? extends Streamable<? extends R>> onCompleteSupplier) {
        Objects.requireNonNull(onNextMapper, "onNextMapper is null");
        Objects.requireNonNull(onErrorMapper, "onErrorMapper is null");
        Objects.requireNonNull(onCompleteSupplier, "onCompleteSupplier is null");
        return RxJavaPlugins.onAssembly(new StreamableFlatMapBuffered<>(this, onNextMapper,
                StandardConcurrentBufferedConfig.DEFAULT.maxConcurrency(),
                StandardConcurrentBufferedConfig.DEFAULT.bufferSize(),
                StandardConcurrentBufferedConfig.DEFAULT.errorMode(), onErrorMapper, onCompleteSupplier));
    }

    /**
     * Maps each upstream item onto a {@code Streamable}, merges these inner sequences
     * concurrently (first-come-first-served) and combines each inner item with the very
     * outer item the inner sequence was created from via a function.
     * <p>
     * The {@code config} behaves the same way as with
     * {@link #flatMap(Function, StandardConcurrentBufferedConfig)}.
     * @param <U> the element type of the inner sequences
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @param combiner the function that combines an outer item with an inner item of the
     *                 sequence the outer item created
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code combiner} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <U, R> Streamable<R> flatMap(@NonNull Function<? super T, ? extends Streamable<? extends U>> mapper,
            @NonNull BiFunction<? super T, ? super U, ? extends R> combiner,
            @NonNull StandardConcurrentBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(combiner, "combiner is null");
        Objects.requireNonNull(config, "config is null");
        return flatMap(StreamableFlatMapBuffered.withCombiner(mapper, combiner), config);
    }

    /**
     * Maps each upstream item or the upstream's terminal event onto a {@code Streamable},
     * runs up to {@link StandardConcurrentBufferedConfig#maxConcurrency() maxConcurrency} of
     * them concurrently and relays their items as they arrive in a first-come-first-served
     * manner: an upstream error is replaced by the inner sequence the {@code onErrorMapper}
     * maps it onto and the upstream completion is replaced by the inner sequence the
     * {@code onCompleteSupplier} provides; both continuation sequences are merged like any
     * other inner sequence.
     * <p>
     * The {@code config} behaves the same way as with
     * {@link #flatMap(Function, StandardConcurrentBufferedConfig)}.
     * @param <R> the element type of the output sequence
     * @param onNextMapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @param onErrorMapper the function that turns an upstream error into a {@code Streamable} inner sequence
     * @param onCompleteSupplier the supplier that returns a {@code Streamable} inner sequence
     *                           to be merged when the upstream completes normally
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code onNextMapper} or {@code onErrorMapper} or {@code onCompleteSupplier} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> flatMap(@NonNull Function<? super T, ? extends Streamable<? extends R>> onNextMapper,
            @NonNull Function<Throwable, ? extends Streamable<? extends R>> onErrorMapper,
            @NonNull Supplier<? extends Streamable<? extends R>> onCompleteSupplier,
            @NonNull StandardConcurrentBufferedConfig config) {
        Objects.requireNonNull(onNextMapper, "onNextMapper is null");
        Objects.requireNonNull(onErrorMapper, "onErrorMapper is null");
        Objects.requireNonNull(onCompleteSupplier, "onCompleteSupplier is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableFlatMapBuffered<>(this, onNextMapper,
                config.maxConcurrency(), config.bufferSize(), config.errorMode(), onErrorMapper, onCompleteSupplier));
    }

    /**
     * Maps each upstream item onto a {@link CompletableSource} and subscribes to them as they
     * arrive, up to {@link StandardConcurrentConfig#maxConcurrency() maxConcurrency} of them
     * concurrently, completing when the upstream and all the inner sources have completed.
     * <p>
     * This operator works like
     * {@link #flatMapCompletable(Function, StandardConcurrentConfig)} with
     * {@link StandardConcurrentConfig#DEFAULT} and works like
     * {@link Flowable#flatMapCompletable(Function)} with its default settings.
     * <p>
     * The {@link StandardConcurrentConfig#errorMode() errorMode} of the configuration governs
     * error handling: {@link ErrorMode#IMMEDIATE} stops at the failure and disposes the running
     * sources, {@link ErrorMode#BOUNDARY} lets the currently running sources finish before
     * signaling the error and {@link ErrorMode#END} runs all the remaining buffered sources
     * before relaying the error(s) at the very end. Inner errors do not route through any
     * continuation because {@code flatMapCompletable} has none.
     * @param mapper the function that turns an upstream item into a {@code CompletableSource}
     * @return the new {@code Completable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     * @see #concatMapCompletable(Function)
     * @see #flatMapCompletable(Function, StandardConcurrentConfig)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default Completable flatMapCompletable(@NonNull Function<? super T, ? extends CompletableSource> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return flatMapCompletable(mapper, StandardConcurrentConfig.DEFAULT);
    }

    /**
     * Maps each upstream item onto a {@link CompletableSource} and subscribes to them as they
     * arrive, up to {@link StandardConcurrentConfig#maxConcurrency() maxConcurrency} of them
     * concurrently, completing when the upstream and all the inner sources have completed.
     * <p>
     * The {@link StandardConcurrentConfig#errorMode() errorMode} of the configuration governs
     * error handling: {@link ErrorMode#IMMEDIATE} stops at the failure and disposes the running
     * sources, {@link ErrorMode#BOUNDARY} lets the currently running sources finish before
     * signaling the error and {@link ErrorMode#END} runs all the remaining buffered sources
     * before relaying the error(s) at the very end. Inner errors do not route through any
     * continuation because {@code flatMapCompletable} has none. The underlying merge engine
     * buffers up to the default {@link Flowable#bufferSize() bufferSize} items per inner source
     * because {@link StandardConcurrentConfig} does not carry a buffer size.
     * @param mapper the function that turns an upstream item into a {@code CompletableSource}
     * @param config the configuration record for this operator
     * @return the new {@code Completable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     * @see #concatMapCompletable(Function, StandardBufferedConfig)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default Completable flatMapCompletable(@NonNull Function<? super T, ? extends CompletableSource> mapper,
            @NonNull StandardConcurrentConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableFlatMapCompletable<>(this, mapper,
                config.maxConcurrency(), Flowable.bufferSize(), config.errorMode()));
    }

    /**
     * Maps each upstream item onto a {@link MaybeSource} and subscribes to them as they arrive,
     * up to {@link StandardConcurrentConfig#maxConcurrency() maxConcurrency} of them
     * concurrently, relaying their values as they arrive in a first-come-first-served manner;
     * an empty inner source contributes no value.
     * <p>
     * This operator works like
     * {@link #flatMapMaybe(Function, StandardConcurrentConfig)} with
     * {@link StandardConcurrentConfig#DEFAULT} and works like
     * {@link Flowable#flatMapMaybe(Function)} with its default settings.
     * <p>
     * The {@link StandardConcurrentConfig#errorMode() errorMode} of the configuration governs
     * error handling: {@link ErrorMode#IMMEDIATE} stops at the failure and disposes the running
     * sources, {@link ErrorMode#BOUNDARY} lets the currently running sources finish before
     * signaling the error and {@link ErrorMode#END} runs all the remaining buffered sources
     * before relaying the error(s) at the very end. Inner errors do not route through any
     * continuation because {@code flatMapMaybe} has none.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code MaybeSource}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     * @see #concatMapMaybe(Function)
     * @see #flatMapMaybe(Function, StandardConcurrentConfig)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> flatMapMaybe(@NonNull Function<? super T, ? extends MaybeSource<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return flatMapMaybe(mapper, StandardConcurrentConfig.DEFAULT);
    }

    /**
     * Maps each upstream item onto a {@link MaybeSource} and subscribes to them as they arrive,
     * up to {@link StandardConcurrentConfig#maxConcurrency() maxConcurrency} of them
     * concurrently, relaying their values as they arrive in a first-come-first-served manner;
     * an empty inner source contributes no value.
     * <p>
     * The {@link StandardConcurrentConfig#errorMode() errorMode} of the configuration governs
     * error handling: {@link ErrorMode#IMMEDIATE} stops at the failure and disposes the running
     * sources, {@link ErrorMode#BOUNDARY} lets the currently running sources finish before
     * signaling the error and {@link ErrorMode#END} runs all the remaining buffered sources
     * before relaying the error(s) at the very end. Inner errors do not route through any
     * continuation because {@code flatMapMaybe} has none. The underlying merge engine buffers
     * up to the default {@link Flowable#bufferSize() bufferSize} items per inner source because
     * {@link StandardConcurrentConfig} does not carry a buffer size.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code MaybeSource}
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     * @see #concatMapMaybe(Function, StandardBufferedConfig)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> flatMapMaybe(@NonNull Function<? super T, ? extends MaybeSource<? extends R>> mapper,
            @NonNull StandardConcurrentConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableFlatMapBuffered<>(this, v -> {
                    var m = mapper.apply(v);
                    return fromMaybe(m);
                }, config.maxConcurrency(), Flowable.bufferSize(), config.errorMode(), null, null));
    }

    /**
     * Maps each upstream item onto a {@link SingleSource} and subscribes to them as they arrive,
     * up to {@link StandardConcurrentConfig#maxConcurrency() maxConcurrency} of them
     * concurrently, relaying their values as they arrive in a first-come-first-served manner.
     * <p>
     * This operator works like
     * {@link #flatMapSingle(Function, StandardConcurrentConfig)} with
     * {@link StandardConcurrentConfig#DEFAULT} and works like
     * {@link Flowable#flatMapSingle(Function)} with its default settings.
     * <p>
     * The {@link StandardConcurrentConfig#errorMode() errorMode} of the configuration governs
     * error handling: {@link ErrorMode#IMMEDIATE} stops at the failure and disposes the running
     * sources, {@link ErrorMode#BOUNDARY} lets the currently running sources finish before
     * signaling the error and {@link ErrorMode#END} runs all the remaining buffered sources
     * before relaying the error(s) at the very end. Inner errors do not route through any
     * continuation because {@code flatMapSingle} has none.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code SingleSource}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     * @see #concatMapSingle(Function)
     * @see #flatMapSingle(Function, StandardConcurrentConfig)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> flatMapSingle(@NonNull Function<? super T, ? extends SingleSource<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return flatMapSingle(mapper, StandardConcurrentConfig.DEFAULT);
    }

    /**
     * Maps each upstream item onto a {@link SingleSource} and subscribes to them as they arrive,
     * up to {@link StandardConcurrentConfig#maxConcurrency() maxConcurrency} of them
     * concurrently, relaying their values as they arrive in a first-come-first-served manner.
     * <p>
     * The {@link StandardConcurrentConfig#errorMode() errorMode} of the configuration governs
     * error handling: {@link ErrorMode#IMMEDIATE} stops at the failure and disposes the running
     * sources, {@link ErrorMode#BOUNDARY} lets the currently running sources finish before
     * signaling the error and {@link ErrorMode#END} runs all the remaining buffered sources
     * before relaying the error(s) at the very end. Inner errors do not route through any
     * continuation because {@code flatMapSingle} has none. The underlying merge engine buffers
     * up to the default {@link Flowable#bufferSize() bufferSize} items per inner source because
     * {@link StandardConcurrentConfig} does not carry a buffer size.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code SingleSource}
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     * @see #concatMapSingle(Function, StandardBufferedConfig)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> flatMapSingle(@NonNull Function<? super T, ? extends SingleSource<? extends R>> mapper,
            @NonNull StandardConcurrentConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableFlatMapBuffered<>(this, v -> {
                    // Workaround for Eclipse compiler and JLS inference grey area
                    var m = mapper.apply(v);
                    return fromSingle(m);
                }, config.maxConcurrency(), Flowable.bufferSize(), config.errorMode(), null, null));
    }

    /**
     * Signals the very first item from the upstream {@code Streamable} via
     * {@link #elementAt(long) elementAt(0)} as the success value of a {@link Maybe};
     * an empty upstream results in an empty {@code Maybe}.
     * @return the new {@code Maybe} instance
     * @see #first(Object)
     * @see #firstOrError()
     */
    @CheckReturnValue
    @NonNull
    default Maybe<T> firstElement() {
        return elementAt(0);
    }

    /**
     * Signals the very first item from the upstream {@code Streamable} or
     * the provided {@code defaultItem} if the upstream is empty, via
     * {@link #elementAt(long, Object) elementAt(0, defaultItem)}, as the
     * success value of a {@link Single}.
     * @param defaultItem the item to signal if the upstream turns out to be empty
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code defaultItem} is {@code null}
     * @see #firstElement()
     * @see #firstOrError()
     */
    @CheckReturnValue
    @NonNull
    default Single<T> first(@NonNull T defaultItem) {
        return elementAt(0, defaultItem);
    }

    /**
     * Signals the very first item from the upstream {@code Streamable} or a
     * {@link NoSuchElementException} if the upstream is empty, via
     * {@link #elementAtOrError(long) elementAtOrError(0)}, as the
     * success value of a {@link Single}.
     * @return the new {@code Single} instance
     * @see #firstElement()
     * @see #first(Object)
     */
    @CheckReturnValue
    @NonNull
    default Single<T> firstOrError() {
        return elementAtOrError(0);
    }

    /**
     * Signals the very first item from the upstream {@code Streamable} or a
     * {@link NoSuchElementException} if the upstream is empty, via
     * {@link #firstOrError() firstOrError()}, as the completed value of a
     * {@link CompletionStage}.
     * <p>
     * The upstream can be cancelled by converting the resulting {@code CompletionStage} into
     * {@link CompletableFuture} via {@link CompletionStage#toCompletableFuture()} and
     * calling {@link CompletableFuture#cancel(boolean)} on it.
     * @return the new {@code CompletionStage} instance
     * @see #firstStage(Object)
     */
    @CheckReturnValue
    @NonNull
    default CompletionStage<T> firstOrErrorStage() {
        return firstOrError().toCompletionStage();
    }

    /**
     * Signals the very first item from the upstream {@code Streamable} or
     * the provided {@code defaultItem} if the upstream is empty, via
     * {@link #first(Object) first(defaultItem)}, as the completed value of a
     * {@link CompletionStage}.
     * <p>
     * The upstream can be cancelled by converting the resulting {@code CompletionStage} into
     * {@link CompletableFuture} via {@link CompletionStage#toCompletableFuture()} and
     * calling {@link CompletableFuture#cancel(boolean)} on it.
     * @param defaultItem the item to signal if the upstream turns out to be empty
     * @return the new {@code CompletionStage} instance
     * @throws NullPointerException if {@code defaultItem} is {@code null}
     * @see #firstOrErrorStage()
     */
    @CheckReturnValue
    @NonNull
    default CompletionStage<T> firstStage(@NonNull T defaultItem) {
        return first(defaultItem).toCompletionStage();
    }

    /**
     * Merges the {@link Iterable}s generated by the {@code mapper} function for each upstream
     * item into a single sequence: the elements of an iterable are emitted before the elements
     * of the next one, with the upstream pulled ahead of the iterable currently being relayed
     * by the default buffer size.
     * <p>
     * This is the same flattening machinery {@link #concatMapIterable(Function)} uses, with
     * {@link StandardBufferedConfig#DEFAULT} as the default configuration.
     * @param <U> the element type of the output sequence
     * @param mapper the function that turns an upstream item into an {@code Iterable} of elements
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     * @see #flatMapIterable(Function, StandardBufferedConfig)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <U> Streamable<U> flatMapIterable(@NonNull Function<? super T, ? extends Iterable<? extends U>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return flatMapIterable(mapper, StandardBufferedConfig.DEFAULT);
    }

    /**
     * Merges the {@link Iterable}s generated by the {@code mapper} function for each upstream
     * item into a single sequence: the elements of an iterable are emitted before the elements
     * of the next one.
     * <p>
     * In this pull-based variant the {@link StandardBufferedConfig#bufferSize() bufferSize} limits
     * how many upstream items may be pulled ahead of the iterable currently being relayed
     * (the item being processed counts towards the budget), and the
     * {@link StandardBufferedConfig#errorMode() errorMode} governs error handling the same way
     * as with {@link #concatMap(Function, StandardBufferedConfig)}.
     * @param <U> the element type of the output sequence
     * @param mapper the function that turns an upstream item into an {@code Iterable} of elements
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <U> Streamable<U> flatMapIterable(@NonNull Function<? super T, ? extends Iterable<? extends U>> mapper,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableConcatMap<>(this, v -> fromIterable(mapper.apply(v)), config.bufferSize(), config.errorMode(), null));
    }

    /**
     * Merges the {@link Iterable}s generated by the {@code mapper} function for each upstream
     * item into a single sequence where the resulting items are the combination of the original
     * item and each element of the respective iterable as returned by the {@code combiner}
     * function.
     * <p>
     * Up to the {@link StandardConcurrentBufferedConfig#DEFAULT default} max concurrency of
     * iterable-derived inner sequences run eagerly while their elements are relayed in source
     * order (see
     * {@link #flatMapIterable(Function, BiFunction, StandardConcurrentBufferedConfig)}).
     * @param <U> the element type of the {@code Iterable}s
     * @param <V> the output value type as determined by the combiner
     * @param mapper the function that turns an upstream item into an {@code Iterable} of elements
     * @param combiner the function that combines an upstream item with an element of its iterable
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code combiner} is {@code null}
     * @see #flatMapIterable(Function, BiFunction, StandardConcurrentBufferedConfig)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <U, V> Streamable<V> flatMapIterable(@NonNull Function<? super T, ? extends Iterable<? extends U>> mapper,
            @NonNull BiFunction<? super T, ? super U, ? extends V> combiner) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return flatMapIterable(mapper, combiner, StandardConcurrentBufferedConfig.DEFAULT);
    }

    /**
     * Merges the {@link Iterable}s generated by the {@code mapper} function for each upstream
     * item into a single sequence where the resulting items are the combination of the original
     * item and each element of the respective iterable as returned by the {@code combiner}
     * function.
     * <p>
     * Up to {@link StandardConcurrentBufferedConfig#maxConcurrency() maxConcurrency} of the
     * iterable-derived inner sequences run eagerly, each buffering up to
     * {@link StandardConcurrentBufferedConfig#bufferSize() bufferSize} elements, while their
     * elements are relayed in source order.
     * <p>
     * The memory contract: up to {@code maxConcurrency} inner sequences may buffer up to
     * {@code bufferSize} elements each ahead of the element currently being emitted.
     * The {@link StandardConcurrentBufferedConfig#errorMode() errorMode} governs error
     * handling: {@link ErrorMode#IMMEDIATE} stops at the failure, {@link ErrorMode#BOUNDARY}
     * drains the currently relayed inner sequence before signaling the error and
     * {@link ErrorMode#END} drains all the buffered inner sequences before relaying the
     * error(s) at the very end.
     * @param <U> the element type of the {@code Iterable}s
     * @param <V> the output value type as determined by the combiner
     * @param mapper the function that turns an upstream item into an {@code Iterable} of elements
     * @param combiner the function that combines an upstream item with an element of its iterable
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper}, {@code combiner} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <U, V> Streamable<V> flatMapIterable(@NonNull Function<? super T, ? extends Iterable<? extends U>> mapper,
            @NonNull BiFunction<? super T, ? super U, ? extends V> combiner,
            @NonNull StandardConcurrentBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(combiner, "combiner is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableConcatMapEager<>(this,
                StreamableConcatMapEager.withCombiner(mapper, combiner),
                config.maxConcurrency(), config.bufferSize(), config.errorMode()));
    }

    /**
     * Maps each upstream item into a {@link Stream} and relays the stream's items one after the
     * other: the values of a stream are emitted before the next one starts. Due to the blocking
     * and sequential nature of Java {@code Stream}s, {@code flatMapStream} and
     * {@link #concatMapStream(Function) concatMapStream} are identical operators and are provided
     * as aliases.
     * <p>
     * A {@code Stream} can be consumed only once; any subsequent attempt to consume it results in
     * an {@link IllegalStateException}. The stream is closed when its values have been relayed or
     * when the inner sequence itself fails; an exception thrown while closing surfaces through
     * the error signal of the sequence.
     * <p>
     * Primitive streams are not supported and items have to be boxed manually (e.g., via
     * {@link java.util.stream.IntStream#boxed()}).
     * @param <R> the element type of the {@code Stream}s and the result
     * @param mapper the function that turns an upstream item into a {@code Stream} of elements
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     * @see #concatMapStream(Function)
     * @see #flatMapStream(Function, StandardBufferedConfig)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> flatMapStream(@NonNull Function<? super T, ? extends Stream<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return concatMapStream(mapper);
    }

    /**
     * Maps each upstream item into a {@link Stream} and relays the stream's items one after the
     * other: the values of a stream are emitted before the next one starts. Due to the blocking
     * and sequential nature of Java {@code Stream}s, {@code flatMapStream} and
     * {@link #concatMapStream(Function, StandardBufferedConfig) concatMapStream} are identical
     * operators and are provided as aliases.
     * <p>
     * The {@code config} behaves the same way as with
     * {@link #concatMapStream(Function, StandardBufferedConfig)}.
     * <p>
     * A {@code Stream} can be consumed only once; any subsequent attempt to consume it results in
     * an {@link IllegalStateException}. The stream is closed when its values have been relayed or
     * when the inner sequence itself fails; an exception thrown while closing surfaces through
     * the error signal of the sequence.
     * <p>
     * Primitive streams are not supported and items have to be boxed manually (e.g., via
     * {@link java.util.stream.IntStream#boxed()}).
     * @param <R> the element type of the {@code Stream}s and the result
     * @param mapper the function that turns an upstream item into a {@code Stream} of elements
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     * @see #concatMapStream(Function, StandardBufferedConfig)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> flatMapStream(@NonNull Function<? super T, ? extends Stream<? extends R>> mapper,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return concatMapStream(mapper, config);
    }

    /**
     * Maps each upstream item into a {@code GroupedStreamable} group, emits those groups and keeps
     * relaying the upstream items into those groups.
     * @param <K> the key type, {@code null}s allowed
     * @param keySelector the function that receives the upstream item and returns a key that determines
     *                    which group the item will go into
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code keySelector} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@Nullable K> Streamable<GroupedStreamable<K, T>> groupBy(@NonNull Function<? super T, ? extends K> keySelector) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        return RxJavaPlugins.onAssembly(new StreamableGroupBy<>(this, keySelector));
    }

    /**
     * Maps each upstream item into a {@code GroupedStreamable} group and keeps relaying the
     * upstream items into those groups, each group holding up to
     * {@link StandardBufferedConfig#bufferSize() config.bufferSize()} items ahead of its consumer.
     * <p>
     * Unlike {@link #groupBy(Function)}, the upstream does not wait for a group's consumer to take
     * each item: an item is handed over to its group right away while that group has room, and the
     * upstream is pulled no further while that group is full, until its consumer takes an item. The
     * groups still have to be streamed for the upstream to make progress. A group can be streamed
     * once; disposing it discards the further items of its key and no new group is created for the
     * key.
     * <p>
     * A group completes after the upstream completed and its queued items were taken, and fails
     * when the upstream or the {@code keySelector} fails. The
     * {@link StandardBufferedConfig#errorMode() errorMode} of the configuration decides whether a
     * failing group hands its queued items over before the failure ({@link ErrorMode#END} and
     * {@link ErrorMode#BOUNDARY}) or drops them and fails right away ({@link ErrorMode#IMMEDIATE}).
     * Once this sequence is finished, the upstream is still pulled for the existing groups until
     * the last one of them is disposed.
     * @param <K> the key type, {@code null}s allowed
     * @param keySelector the function that receives the upstream item and returns a key that determines
     *                    which group the item will go into
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code keySelector} or {@code config} is {@code null}
     * @see #groupBy(Function, Function, StandardBufferedConfig)
     */
    @CheckReturnValue
    @NonNull
    default <@Nullable K> Streamable<GroupedStreamable<K, T>> groupBy(@NonNull Function<? super T, ? extends K> keySelector,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        Objects.requireNonNull(config, "config is null");
        return groupBy(keySelector, Functions.identity(), config);
    }

    /**
     * Maps each upstream item into a {@code GroupedStreamable} group and keeps relaying the
     * {@code valueSelector}'s result into those groups.
     * <p>
     * This is the same grouping {@link #groupBy(Function, Function, StandardBufferedConfig)} does,
     * with {@link StandardBufferedConfig#DEFAULT} as the default configuration.
     * @param <K> the key type, {@code null}s allowed
     * @param <V> the element type of the groups
     * @param keySelector the function that receives the upstream item and returns a key that determines
     *                    which group the item will go into
     * @param valueSelector the function that receives the upstream item and returns the item
     *                      relayed to its group
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code keySelector} or {@code valueSelector} is {@code null}
     * @see #groupBy(Function, Function, StandardBufferedConfig)
     */
    @CheckReturnValue
    @NonNull
    default <@Nullable K, V> Streamable<GroupedStreamable<K, V>> groupBy(@NonNull Function<? super T, ? extends K> keySelector,
            @NonNull Function<? super T, ? extends V> valueSelector) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        Objects.requireNonNull(valueSelector, "valueSelector is null");
        return groupBy(keySelector, valueSelector, StandardBufferedConfig.DEFAULT);
    }

    /**
     * Maps each upstream item into a {@code GroupedStreamable} group and keeps relaying the
     * {@code valueSelector}'s result into those groups, each group holding up to
     * {@link StandardBufferedConfig#bufferSize() config.bufferSize()} items ahead of its consumer.
     * <p>
     * Both functions receive the original upstream item. Unlike {@link #groupBy(Function)}, the
     * upstream does not wait for a group's consumer to take each item: an item is handed over to
     * its group right away while that group has room, and the upstream is pulled no further while
     * that group is full, until its consumer takes an item. The groups still have to be streamed
     * for the upstream to make progress. A group can be streamed once; disposing it discards the
     * further items of its key and no new group is created for the key.
     * <p>
     * A group completes after the upstream completed and its queued items were taken, and fails
     * when the upstream, the {@code keySelector} or the {@code valueSelector} fails. The
     * {@link StandardBufferedConfig#errorMode() errorMode} of the configuration decides whether a
     * failing group hands its queued items over before the failure ({@link ErrorMode#END} and
     * {@link ErrorMode#BOUNDARY}) or drops them and fails right away ({@link ErrorMode#IMMEDIATE}).
     * Once this sequence is finished, the upstream is still pulled for the existing groups until
     * the last one of them is disposed.
     * @param <K> the key type, {@code null}s allowed
     * @param <V> the element type of the groups
     * @param keySelector the function that receives the upstream item and returns a key that determines
     *                    which group the item will go into
     * @param valueSelector the function that receives the upstream item and returns the item
     *                      relayed to its group
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code keySelector}, {@code valueSelector} or {@code config} is {@code null}
     * @see #groupBy(Function, Function, Function, StandardBufferedConfig)
     */
    @CheckReturnValue
    @NonNull
    default <@Nullable K, V> Streamable<GroupedStreamable<K, V>> groupBy(@NonNull Function<? super T, ? extends K> keySelector,
            @NonNull Function<? super T, ? extends V> valueSelector, @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        Objects.requireNonNull(valueSelector, "valueSelector is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableGroupByBuffered<>(this, keySelector, valueSelector,
                config.bufferSize(), config.delayErrors(), null));
    }

    /**
     * Maps each upstream item into a {@code GroupedStreamable} group and keeps relaying the
     * {@code valueSelector}'s result into those groups, each group holding up to
     * {@link StandardBufferedConfig#bufferSize() config.bufferSize()} items ahead of its consumer.
     * The {@code evictingMapFactory} creates the map that holds the groups by key.
     * <p>
     * The map has to be thread-safe and has to notify the {@link Consumer} it receives with the
     * group of an entry when the map evicts that entry. An evicted group completes after its queued
     * items were taken, and the next item of its key brings about a new group. Once this sequence
     * is finished, the upstream is still pulled for the existing groups until the last one of them
     * is evicted or disposed.
     * <p>
     * Otherwise this behaves like {@link #groupBy(Function, Function, StandardBufferedConfig)}.
     * @param <K> the key type, {@code null}s allowed
     * @param <V> the element type of the groups
     * @param keySelector the function that receives the upstream item and returns a key that determines
     *                    which group the item will go into
     * @param valueSelector the function that receives the upstream item and returns the item
     *                      relayed to its group
     * @param evictingMapFactory the function that receives the eviction callback and returns the map
     *                           holding the groups by key
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code keySelector}, {@code valueSelector},
     *         {@code evictingMapFactory} or {@code config} is {@code null}
     * @see #groupBy(Function, Function, StandardBufferedConfig)
     */
    @CheckReturnValue
    @NonNull
    default <@Nullable K, V> Streamable<GroupedStreamable<K, V>> groupBy(@NonNull Function<? super T, ? extends K> keySelector,
            @NonNull Function<? super T, ? extends V> valueSelector,
            @NonNull Function<? super Consumer<Object>, ? extends Map<K, Object>> evictingMapFactory,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        Objects.requireNonNull(valueSelector, "valueSelector is null");
        Objects.requireNonNull(evictingMapFactory, "evictingMapFactory is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableGroupByBuffered<>(this, keySelector, valueSelector,
                config.bufferSize(), config.delayErrors(), evictingMapFactory));
    }

    /**
     * Joins the items of this {@code Streamable} (the left sequence) with the items of the
     * {@code other} {@code Streamable} (the right sequence) by pairing each left item with the
     * right items that arrive while its window is open: a left item opens a window that closes
     * when the indicator returned by {@code leftEnd} emits or completes, a right item is added to
     * the windows of all left items whose window is still open (and is remembered so windows
     * opened later still see it) until the indicator returned by {@code rightEnd} emits or
     * completes for it.
     * <p>
     * Each left item is turned into one result item via the {@code resultSelector}, receiving the
     * left item and a single-consumer {@code Streamable} that relays the matched right items in
     * arrival order. Pulling this inner streamable is independent of pulling the outer sequence:
     * right items keep matching into open windows even while nobody pulls, and a window completes
     * when its indicator fires or, with the window still open, when both sequences complete.
     * <p>
     * Any failure of the two sequences, the indicators or the {@code resultSelector} fails the
     * result sequence and all currently open windows immediately.
     * @param <TRight> the right sequence's value type
     * @param <TLeftEnd> the left window duration indicator value type
     * @param <TRightEnd> the right item duration indicator value type
     * @param <R> the result value type
     * @param other the right sequence whose items are matched into the left windows
     * @param leftEnd the function receiving a left item and returning the {@code Streamable}
     *                whose emission or completion closes that item's window
     * @param rightEnd the function receiving a right item and returning the {@code Streamable}
     *                 whose emission or completion removes it from the matchable right items
     * @param resultSelector the function receiving a left item and the window of its matched
     *                       right items and returning the item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other}, {@code leftEnd}, {@code rightEnd} or
     *                              {@code resultSelector} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull TRight, @NonNull TLeftEnd, @NonNull TRightEnd, @NonNull R> Streamable<R> groupJoin(
            @NonNull Streamable<? extends TRight> other,
            @NonNull Function<? super T, ? extends Streamable<TLeftEnd>> leftEnd,
            @NonNull Function<? super TRight, ? extends Streamable<TRightEnd>> rightEnd,
            @NonNull BiFunction<? super T, ? super Streamable<TRight>, ? extends R> resultSelector
    ) {
        Objects.requireNonNull(other, "other is null");
        Objects.requireNonNull(leftEnd, "leftEnd is null");
        Objects.requireNonNull(rightEnd, "rightEnd is null");
        Objects.requireNonNull(resultSelector, "resultSelector is null");
        return RxJavaPlugins.onAssembly(new StreamableGroupJoin<>(this, other, leftEnd, rightEnd, resultSelector));
    }

    /**
     * Hides the identity of this {@code Streamable} and its {@link Streamer}.
     * <p>
     * Use it to break optimizations or hide concrete implementations.
     * @return the new {@code Streamable} instance
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> hide() {
        return RxJavaPlugins.onAssembly(new StreamableHide<>(this));
    }

    /**
     * Ignores all elements from the current {@link Streamable} and completes.
     * @return the new {@code Streamable} instance
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> ignoreElements() {
        return RxJavaPlugins.onAssembly(new StreamableIgnoreElements<>(this));
    }

    /**
     * Intercepts the lifecycle method calls of {@code Streamable} and {@link Streamer}
     * and allows the modification of them via Function callbacks.
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code config} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> intercept(StreamableInterceptConfig<T> config) {
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableIntercept<T>(this,
                config.onStream(), config.onNext(), config.onCurrent(), config.onFinish()));
    }

    /**
     * Returns a {@link Single} that emits {@code true} if the current {@code Streamable} is empty,
     * otherwise {@code false}.
     * <p>
     * The current {@code Streamable} is consumed only until its first item; if there is at least
     * one item, the rest of it is not consumed further.
     * @return the new {@code Single} instance
     */
    @CheckReturnValue
    @NonNull
    default Single<Boolean> isEmpty() {
        return elementAt(0).isEmpty();
    }

    /**
     * Joins the items of this {@code Streamable} (the left sequence) with the items of the
     * {@code other} {@code Streamable} (the right sequence) by pairing the items whose
     * durations overlap: a left item stays matchable until the indicator returned by
     * {@code leftEnd} emits or completes, a right item stays matchable until the indicator
     * returned by {@code rightEnd} emits or completes, and every (left, right) pair whose
     * items were matchable at the same time is turned into one result item via the
     * {@code resultSelector} exactly once, at the arrival of the later of the two items.
     * <p>
     * Any failure of the two sequences, the indicators or the {@code resultSelector} fails
     * the result sequence immediately. If one of the sequences completes, the still matchable
     * items of the other sequence keep pairing with the later arrivals; the sequences
     * completing does not pair the items that were left with no match.
     * @param <TRight> the right sequence's value type
     * @param <TLeftEnd> the left duration indicator value type
     * @param <TRightEnd> the right item duration indicator value type
     * @param <R> the result value type
     * @param other the right sequence whose items are paired with the matchable left items
     * @param leftEnd the function receiving a left item and returning the {@code Streamable}
     *                whose emission or completion ends that item's matchability
     * @param rightEnd the function receiving a right item and returning the {@code Streamable}
     *                 whose emission or completion ends that item's matchability
     * @param resultSelector the function receiving a matched left and right item and returning
     *                       the item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other}, {@code leftEnd}, {@code rightEnd} or
     *                              {@code resultSelector} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull TRight, @NonNull TLeftEnd, @NonNull TRightEnd, @NonNull R> Streamable<R> join(
            @NonNull Streamable<? extends TRight> other,
            @NonNull Function<? super T, ? extends Streamable<TLeftEnd>> leftEnd,
            @NonNull Function<? super TRight, ? extends Streamable<TRightEnd>> rightEnd,
            @NonNull BiFunction<? super T, ? super TRight, ? extends R> resultSelector
    ) {
        Objects.requireNonNull(other, "other is null");
        Objects.requireNonNull(leftEnd, "leftEnd is null");
        Objects.requireNonNull(rightEnd, "rightEnd is null");
        Objects.requireNonNull(resultSelector, "resultSelector is null");
        return RxJavaPlugins.onAssembly(new StreamableJoin<>(this, other, leftEnd, rightEnd, resultSelector));
    }

    /**
     * Signals the last item from the upstream {@code Streamable} or
     * the provided {@code defaultItem} if the upstream is empty, as a
     * {@link Single} instance.
     * @param defaultItem the item to signal if the upstream turns out to be empty
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code defaultItem} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Single<T> last(@NonNull T defaultItem) {
        Objects.requireNonNull(defaultItem, "defaultItem is null");
        return RxJavaPlugins.onAssembly(new StreamableLastAsSingle<>(this, defaultItem));
    }

    /**
     * Signals the last item from the upstream {@code Streamable} or
     * completes if the upstream is empty, as a {@link Maybe} instance.
     * @return the new {@code Maybe} instance
     * @see #last(Object)
     * @see #lastOrError()
     */
    @CheckReturnValue
    @NonNull
    default Maybe<T> lastElement() {
        return RxJavaPlugins.onAssembly(new StreamableLastMaybe<>(this));
    }

    /**
     * Signals the last item from the upstream {@code Streamable} or a
     * {@link NoSuchElementException} if the upstream is empty, as a
     * {@link Single} instance.
     * @return the new {@code Single} instance
     */
    @CheckReturnValue
    @NonNull
    default Single<T> lastOrError() {
        return RxJavaPlugins.onAssembly(new StreamableLastAsSingle<>(this, null));
    }

    /**
     * Signals the last item from the upstream {@code Streamable} or a
     * {@link NoSuchElementException} if the upstream is empty, via
     * {@link #lastOrError() lastOrError()}, as the completed value of a
     * {@link CompletionStage}.
     * <p>
     * The upstream can be cancelled by converting the resulting {@code CompletionStage} into
     * {@link CompletableFuture} via {@link CompletionStage#toCompletableFuture()} and
     * calling {@link CompletableFuture#cancel(boolean)} on it.
     * @return the new {@code CompletionStage} instance
     * @see #lastStage(Object)
     */
    @CheckReturnValue
    @NonNull
    default CompletionStage<T> lastOrErrorStage() {
        return lastOrError().toCompletionStage();
    }

    /**
     * Signals the last item from the upstream {@code Streamable} or
     * the provided {@code defaultItem} if the upstream is empty, via
     * {@link #last(Object) last(defaultItem)}, as the completed value of a
     * {@link CompletionStage}.
     * <p>
     * The upstream can be cancelled by converting the resulting {@code CompletionStage} into
     * {@link CompletableFuture} via {@link CompletionStage#toCompletableFuture()} and
     * calling {@link CompletableFuture#cancel(boolean)} on it.
     * @param defaultItem the item to signal if the upstream turns out to be empty
     * @return the new {@code CompletionStage} instance
     * @throws NullPointerException if {@code defaultItem} is {@code null}
     * @see #lastOrErrorStage()
     */
    @CheckReturnValue
    @NonNull
    default CompletionStage<T> lastStage(@NonNull T defaultItem) {
        return last(defaultItem).toCompletionStage();
    }

    /**
     * <strong>This method requires advanced knowledge about building operators, please consider
     * other standard composition methods first;</strong>
     * Returns a {@code Streamable} instance which when its {@link #stream(StreamerCancellation)} is invoked,
     * applies the specified operator callback to the upstream {@link Streamer} to produce
     * an actual {@code Streamer} instance to be handed downstream.
     * <p>
     * Use it to implement operators without creating the surrounding {@code Streamable} class.
     * <p>
     * If the {@code lifter} returns {@code null} or throws, the downstream will receive a
     * standard error streamer.
     * @param <R> the downstream type of the sequence
     * @param lifter the callback that will be invoked with the upstream {@code Streamer} and is expected
     *               to produce a {@code Streamer} for the downstream.
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code lifter} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull R> Streamable<R> lift(@NonNull StreamableOperator<? super T, ? extends R> lifter) {
        Objects.requireNonNull(lifter, "lifter is null");
        return RxJavaPlugins.onAssembly(new StreamableLift<T, R>(this, lifter));
    }

    /**
     * Maps each upstream item into another item via a mapper function.
     * @param <R> the element type of the mapping
     * @param mapper the function that takes an upstream item and returns an item to be emitted
     *               to the downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull R> Streamable<R> map(@NonNull Function<? super T, ? extends R> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return RxJavaPlugins.onAssembly(new StreamableMap<>(this, mapper));
    }

    /**
     * Maps each upstream item into another, optional item via a mapper function that skips the empty optionals.
     * @param <R> the element type of the mapping
     * @param mapper the function that takes an upstream item and returns an optional item to be emitted / skipped
     *               to the downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull R> Streamable<R> mapOptional(@NonNull Function<? super T, ? extends Optional<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return RxJavaPlugins.onAssembly(new StreamableMapOptional<>(this, mapper));
    }

    /**
     * Turns the items and the terminal signal of the upstream into {@link Notification}s: each
     * item is signaled as {@code Notification.createOnNext} and the terminal signal, the normal
     * completion as {@code Notification.createOnComplete} or a failure as
     * {@code Notification.createOnError}, becomes one last item after which the sequence completes.
     * @return the new {@code Streamable} instance
     */
    @CheckReturnValue
    @NonNull
    default Streamable<Notification<T>> materialize() {
        return RxJavaPlugins.onAssembly(new StreamableMaterialize<>(this));
    }

    /**
     * Filters the items emitted by the current {@code Streamable}, only emitting those of the specified type.
     * @param <U> the output type
     * @param clazz the class type to filter the items emitted by the current {@code Streamable}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code clazz} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull U> Streamable<U> ofType(@NonNull Class<U> clazz) {
        Objects.requireNonNull(clazz, "clazz is null");
        return filter(Functions.isInstanceOf(clazz)).cast(clazz);
    }

    /**
     * Completes the sequence normally when the upstream fails instead of signaling the error
     * via the failed stage.
     * @return the new {@code Streamable} instance
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> onErrorComplete() {
        return onErrorResumeNext(_ -> empty());
    }

    /**
     * Completes the sequence normally when the upstream fails with an exception the given predicate
     * accepts instead of signaling the error via the failed stage.
     * @param predicate the predicate that receives the upstream {@link Throwable} and should return
     *                  {@code true} if the sequence should complete normally instead
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code predicate} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> onErrorComplete(@NonNull Predicate<? super Throwable> predicate) {
        Objects.requireNonNull(predicate, "predicate is null");
        return onErrorResumeNext(e -> predicate.test(e) ? empty() : error(e));
    }

    /**
     * When the upstream fails, the sequence is resumed by the {@code Streamable} that is returned for the
     * failure {@link Throwable}.
     * @param fallbackMapper the function that receives the upstream error and should return a
     *                       {@code Streamable} to resume the sequence with
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code fallbackMapper} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> onErrorResumeNext(@NonNull Function<? super Throwable, ? extends Streamable<? extends T>> fallbackMapper) {
        Objects.requireNonNull(fallbackMapper, "fallbackMapper is null");
        return RxJavaPlugins.onAssembly(new StreamableOnErrorResumeNext<>(this, fallbackMapper));
    }

    /**

     * When the upstream fails, the sequence is resumed by the given {@code Streamable}.
     * @param fallback the {@code Streamable} to resume the sequence with in case the current
     *                 {@code Streamable} signals an exception
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code fallback} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> onErrorResumeWith(@NonNull Streamable<? extends T> fallback) {
        Objects.requireNonNull(fallback, "fallback is null");
        return onErrorResumeNext(_ -> fallback);
    }

    /**
     * When the upstream fails, ends the flow with the single item returned by the given function
     * instead of signaling the error via the failed stage.
     * @param itemSupplier the function that receives the upstream {@link Throwable} and should return
     *                     the value that is emitted along with a regular completion
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code itemSupplier} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> onErrorReturn(@NonNull Function<? super Throwable, ? extends T> itemSupplier) {
        Objects.requireNonNull(itemSupplier, "itemSupplier is null");
        return onErrorResumeNext(e -> just(itemSupplier.apply(e)));

    }

    /**
     * Ends the flow with the given last item when the current sequence fails
     * instead of signaling the error via the failed stage.
     * @param item the value that is emitted along with a regular completion in case the current
     *             {@code Streamable} signals an exception
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code item} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> onErrorReturnItem(@NonNull T item) {
        Objects.requireNonNull(item, "item is null");
        return onErrorResumeNext(_ -> just(item));
    }

    /**
     * Passes the items and the terminal events of this {@code Streamable} through while
     * dropping the reference to the upstream {@link Streamer} of the realized streamer once
     * the sequence terminated: the pull resolved {@code false} or exceptionally, or the
     * {@code finish()} cleanup completed. A long-lived reference to such a realized streamer
     * then no longer retains the pipeline above it.
     * @return the new {@code Streamable} instance
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> onTerminateDetach() {
        return RxJavaPlugins.onAssembly(new StreamableOnTerminateDetach<>(this));
    }

    /**
     * Returns a {@link ConnectableStreamable} that shares a single streaming of the underlying
     * {@code Streamable} with the consumers that realize themselves before
     * {@link ConnectableStreamable#connect() connect()} is called. A connectable
     * {@code Streamable} resembles an ordinary {@code Streamable}, except that it does not
     * begin streaming items when it is realized by a consumer, but only when its
     * {@code connect} method is called.
     * <p>
     * Unlike {@link #replay()}, the multicast does not record the past events: consumers
     * realizing themselves after the connection was established receive only the items
     * emitted past their realization.
     * <p>
     * The connection is demand-driven: consumer pulls are served through one shared
     * streaming of the upstream and the upstream is never pulled without downstream demand.
     * The default in-flight window of {@link Flowable#bufferSize() bufferSize()} items
     * bounds how far a consumer may run ahead of the slowest active consumer before the
     * multicast fails with a
     * {@link io.reactivex.rxjava4.exceptions.MissingBackpressureException}.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code publish} does not operate by default on a particular {@link Scheduler}.</dd>
     * </dl>
     *
     * @return the new {@code ConnectableStreamable} instance
     * @see <a href="http://reactivex.io/documentation/operators/publish.html">ReactiveX operators documentation: Publish</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    @NonNull
    default ConnectableStreamable<T> publish() {
        return publish(Flowable.bufferSize());
    }

    /**
     * Returns a {@code Streamable} that emits items that are the results of invoking a
     * specified selector on the items emitted by a {@link ConnectableStreamable} that shares
     * a single streaming of the current {@code Streamable}.
     * <p>
     * Each consumer of the returned {@code Streamable} gets its own fresh connectable
     * session, applies the selector to it and keeps it connected for the lifetime of
     * the consumer's streaming.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code publish} does not operate by default on a particular {@link Scheduler}.</dd>
     * </dl>
     *
     * @param <R> the result type
     * @param selector the function that receives a {@code Streamable} and should return
     *                 another {@code Streamable} that will be streamed to the consumer
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code selector} is {@code null}
     * @see <a href="http://reactivex.io/documentation/operators/publish.html">ReactiveX operators documentation: Publish</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    @NonNull
    default <@NonNull R> Streamable<R> publish(@NonNull Function<? super Streamable<T>, ? extends Streamable<R>> selector) {
        Objects.requireNonNull(selector, "selector is null");
        return StreamableReplay.multicastSelector(this::publish, selector);
    }

    /**
     * Returns a {@link ConnectableStreamable} that shares a single streaming of the underlying
     * {@code Streamable} with the consumers that realize themselves before
     * {@link ConnectableStreamable#connect() connect()} is called. A connectable
     * {@code Streamable} resembles an ordinary {@code Streamable}, except that it does not
     * begin streaming items when it is realized by a consumer, but only when its
     * {@code connect} method is called.
     * <p>
     * Unlike {@link #replay(int)}, the multicast does not record the past events: consumers
     * realizing themselves after the connection was established receive only the items
     * emitted past their realization.
     * <p>
     * The connection is demand-driven: consumer pulls are served through one shared
     * streaming of the upstream and the upstream is never pulled without downstream demand.
     * The {@code bufferSize} bounds the in-flight window: a consumer may run at most
     * {@code bufferSize} items ahead of the slowest active consumer; a pulled item that
     * would exceed this window fails the whole multicast with a
     * {@link io.reactivex.rxjava4.exceptions.MissingBackpressureException}, mirroring the
     * bounded queue of {@code Flowable.publish(int)}.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code publish} does not operate by default on a particular {@link Scheduler}.</dd>
     * </dl>
     *
     * @param bufferSize the maximum number of items that may be pending for the slowest
     *                   active consumer
     * @return the new {@code ConnectableStreamable} instance
     * @throws IllegalArgumentException if {@code bufferSize} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/publish.html">ReactiveX operators documentation: Publish</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    @NonNull
    default ConnectableStreamable<T> publish(int bufferSize) {
        ObjectHelper.verifyPositive(bufferSize, "bufferSize");
        return StreamablePublish.create(this, bufferSize);
    }

    /**
     * Returns a {@code Streamable} that emits items that are the results of invoking a
     * specified selector on the items emitted by a {@link ConnectableStreamable} that shares
     * a single streaming of the current {@code Streamable}, with an in-flight window of
     * {@code prefetch} items before the multicast fails with a
     * {@link io.reactivex.rxjava4.exceptions.MissingBackpressureException}.
     * <p>
     * Each consumer of the returned {@code Streamable} gets its own fresh connectable
     * session, applies the selector to it and keeps it connected for the lifetime of
     * the consumer's streaming.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code publish} does not operate by default on a particular {@link Scheduler}.</dd>
     * </dl>
     *
     * @param <R> the result type
     * @param selector the function that receives a {@code Streamable} and should return
     *                 another {@code Streamable} that will be streamed to the consumer
     * @param prefetch the maximum number of items that may be pending for the slowest
     *                 active consumer of the per-consumer session
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code selector} is {@code null}
     * @throws IllegalArgumentException if {@code prefetch} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/publish.html">ReactiveX operators documentation: Publish</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    @NonNull
    @SuppressWarnings("unchecked")
    default <@NonNull R> Streamable<R> publish(@NonNull Function<? super Streamable<T>, ? extends Streamable<? extends R>> selector,
            int prefetch) {
        Objects.requireNonNull(selector, "selector is null");
        ObjectHelper.verifyPositive(prefetch, "prefetch");
        // the selector promises Streamable items so reading their values as R is sound
        var f = (Function<? super Streamable<T>, ? extends Streamable<R>>)selector;
        return StreamableReplay.multicastSelector(() -> publish(prefetch), f);
    }

    /**
     * Reduces the upstream items into a single value by starting with the first upstream item
     * and applying the reducer callback to the previously accumulated value and each subsequent
     * upstream item, then signals the final accumulated value as a {@link Maybe}; an empty
     * upstream results in an empty {@code Maybe}.
     * @param reducer the callback that combines the previously accumulated value with the current upstream item
     * @return the new {@code Maybe} instance
     * @throws NullPointerException if {@code reducer} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Maybe<T> reduce(@NonNull BiFunction<T, T, T> reducer) {
        Objects.requireNonNull(reducer, "reducer is null");
        return RxJavaPlugins.onAssembly(new StreamableReduceMaybe<>(this, reducer));
    }

    /**
     * Reduces the upstream items into a single value by starting with the provided seed value
     * and applying the reducer callback to the previously accumulated value and each upstream
     * item, then signals the final accumulated value as a {@code Single}; an empty upstream
     * signals the seed value itself.
     * @param <R> the accumulator and output type
     * @param seed the initial accumulator value
     * @param reducer the callback that combines the previously accumulated value with the current upstream item
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code seed} or {@code reducer} is {@code null}
     * @see #reduceWith(Supplier, BiFunction)
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull R> Single<R> reduce(@NonNull R seed, @NonNull BiFunction<R, ? super T, R> reducer) {
        Objects.requireNonNull(seed, "seed is null");
        return reduceWith(() -> seed, reducer);
    }

    /**
     * Reduces the upstream items into a single value by starting with a seed value provided per
     * streamer via a supplier and applying the reducer callback to the previously accumulated
     * value and each upstream item, then signals the final accumulated value as a {@code Single};
     * an empty upstream signals the seed value itself.
     * @param <R> the accumulator and output type
     * @param seedSupplier provides the initial accumulator value for each individual streamer
     * @param reducer the callback that combines the previously accumulated value with the current upstream item
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code seedSupplier} or {@code reducer} is {@code null}
     * @see #reduce(Object, BiFunction)
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull R> Single<R> reduceWith(@NonNull Supplier<R> seedSupplier, @NonNull BiFunction<R, ? super T, R> reducer) {
        Objects.requireNonNull(seedSupplier, "seedSupplier is null");
        Objects.requireNonNull(reducer, "reducer is null");
        return RxJavaPlugins.onAssembly(new StreamableReduce<>(this, seedSupplier, reducer)).lastOrError();
    }

    /**
     * Returns a {@code Streamable} that repeats the sequence of items emitted by the current
     * {@code Streamable} indefinitely as long as it completes successfully.
     * <p>
     * Each successful completion of the upstream triggers another run; an upstream
     * error terminates the resulting sequence with that error.
     * @return the new {@code Streamable} instance
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> repeat() {
        return RxJavaPlugins.onAssembly(new StreamableRepeat<>(this, _ -> Streamer.NEXT_TRUE));
    }

    /**
     * Runs the upstream at most the given {@code count} times while it succeeds.
     * <p>
     * So a {@code repeat(1)} will try to consume the upstream once.
     * @param count the number of retries if the upstream fails
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is negative
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> repeat(long count) {
        if (count < 0) {
            throw new IllegalArgumentException("count >= 0 required but it was " + count);
        }
        if (count == 0) {
            return empty();
        }
        return RxJavaPlugins.onAssembly(new StreamableRepeat<>(this,
                v -> v + 1 < count ? Streamer.NEXT_TRUE : Streamer.NEXT_FALSE));
    }

    /**
     * Returns a {@code Streamable} that repeats the sequence of items emitted by the current
     * {@code Streamable} until the provided stop function returns {@code true} when the
     * upstream completes.
     * <p>
     * Each successful completion of the upstream invokes {@code stop}; returning {@code true}
     * completes the resulting sequence, returning {@code false} triggers another run of the
     * upstream. An upstream error terminates the resulting sequence with that error.
     * @param stop the function called when the upstream completes
     *             and should return {@code true} to stop repeating
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code stop} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> repeatUntil(BooleanSupplier stop) {
        Objects.requireNonNull(stop, "stop is null");
        return RxJavaPlugins.onAssembly(new StreamableRepeat<>(this,
                _ -> stop.getAsBoolean() ? Streamer.NEXT_FALSE : Streamer.NEXT_TRUE));
    }

    /**
     * Repeats the upstream when the given function signals {@code true} via the
     * {@link CompletionStage} for the count how many times the upstream was streamed.
     * <p>
     * The first repeat run will present 0 for the function.
     * @param whenFunction the function to call with the run index,
     *                     it should signal {@code true} to repeat the source, {@code false}
     *                     to complete without error or complete exceptionally to become the
     *                     failure result of the sequence.
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code whenFunction} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> repeatWhenStage(Function<? super Long, ? extends CompletionStage<Boolean>> whenFunction) {
        Objects.requireNonNull(whenFunction, "whenFunction is null");
        return RxJavaPlugins.onAssembly(new StreamableRepeat<>(this, whenFunction));
    }

    /**
     * Repeats the upstream as long as the {@code Streamable} the handler returns for
     * the per-subscription notification sequence signals a trigger.
     * <p>
     * Each successful completion of the upstream is offered to the notification sequence
     * the handler receives; every value that sequence signals re-subscribes a fresh upstream
     * run. The handler sequence completing without a trigger completes the whole sequence;
     * the handler sequence failing terminates the whole sequence with that failure. An
     * upstream error terminates the whole sequence with that error without consulting
     * the handler.
     * <p>
     * The notification sequence carries the 0-based count of upstream completions so far
     * ({@code 0L} for the first completion), the same run index {@code repeatWhenStage}
     * presents. The handler is invoked once per subscription with a unicast notification
     * sequence that may be streamed only once. The handler's returned sequence is streamed
     * eagerly (its assembly side effects run) but pulled on demand, when a trigger is needed.
     * @param handler the function that receives the sequence of upstream completion signals
     *                and returns the sequence of repeat triggers
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code handler} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> repeatWhen(@NonNull Function<? super Streamable<Object>, ? extends Streamable<?>> handler) {
        Objects.requireNonNull(handler, "handler is null");
        return RxJavaPlugins.onAssembly(new StreamableRepeatWhen<>(this, handler));
    }

    /**
     * Returns a {@link ConnectableStreamable} that shares a single streaming of the underlying
     * {@code Streamable} that will replay all of its items and notifications to any future
     * consumer. A connectable {@code Streamable} resembles an ordinary {@code Streamable},
     * except that it does not begin streaming items when it is realized by a consumer,
     * but only when its {@code connect} method is called.
     * <p>
     * The connection is demand-driven: consumer pulls are served from the replay buffer when
     * possible, otherwise a single shared upstream pull is issued whose result is recorded
     * once and delivered to every waiting consumer; the upstream is never pulled without
     * downstream demand.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} does not operate by default on a particular {@link Scheduler}.</dd>
     * </dl>
     *
     * @return the new {@code ConnectableStreamable} instance
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    @NonNull
    default ConnectableStreamable<T> replay() {
        return StreamableReplay.createFrom(this);
    }

    /**
     * Returns a {@code Streamable} that emits items that are the results of invoking a
     * specified selector on the items emitted by a {@link ConnectableStreamable} that shares
     * a single streaming of the current {@code Streamable}.
     * <p>
     * Each consumer of the returned {@code Streamable} gets its own fresh connectable
     * session, applies the selector to it and keeps it connected for the lifetime of
     * the consumer's streaming.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} does not operate by default on a particular {@link Scheduler}.</dd>
     * </dl>
     *
     * @param <R> the result type
     * @param selector the function that receives a {@code Streamable} and should return
     *                 another {@code Streamable} that will be streamed to the consumer
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code selector} is {@code null}
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    @NonNull
    default <@NonNull R> Streamable<R> replay(@NonNull Function<? super Streamable<T>, ? extends Streamable<R>> selector) {
        Objects.requireNonNull(selector, "selector is null");
        return StreamableReplay.multicastSelector(() -> StreamableReplay.createFrom(this), selector);
    }

    /**
     * Returns a {@link ConnectableStreamable} that shares a single streaming of the underlying
     * {@code Streamable} and replays at most {@code bufferSize} items emitted by it to late
     * consumers. A connectable {@code Streamable} resembles an ordinary {@code Streamable},
     * except that it does not begin streaming items when it is realized by a consumer,
     * but only when its {@code connect} method is called.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} does not operate by default on a particular {@link Scheduler}.</dd>
     * </dl>
     *
     * @param bufferSize the maximum number of buffered items to replay to late consumers
     * @return the new {@code ConnectableStreamable} instance
     * @throws IllegalArgumentException if {@code bufferSize} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    @NonNull
    default ConnectableStreamable<T> replay(int bufferSize) {
        ObjectHelper.verifyPositive(bufferSize, "bufferSize");
        return StreamableReplay.create(this, bufferSize, false);
    }

    /**
     * Returns a {@code Streamable} that emits items that are the results of invoking a
     * specified selector on the items emitted by a {@link ConnectableStreamable} that shares
     * a single streaming of the current {@code Streamable}, replaying at most
     * {@code bufferSize} items to each consumer.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} does not operate by default on a particular {@link Scheduler}.</dd>
     * </dl>
     *
     * @param <R> the result type
     * @param selector the function that receives a {@code Streamable} and should return
     *                 another {@code Streamable} that will be streamed to the consumer
     * @param bufferSize the maximum number of buffered items to replay to each consumer
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code selector} is {@code null}
     * @throws IllegalArgumentException if {@code bufferSize} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    @NonNull
    default <@NonNull R> Streamable<R> replay(@NonNull Function<? super Streamable<T>, ? extends Streamable<R>> selector,
            int bufferSize) {
        Objects.requireNonNull(selector, "selector is null");
        ObjectHelper.verifyPositive(bufferSize, "bufferSize");
        return StreamableReplay.multicastSelector(() -> StreamableReplay.create(this, bufferSize, false), selector);
    }

    /**
     * Returns a {@link ConnectableStreamable} that shares a single streaming of the underlying
     * {@code Streamable} and replays at most {@code bufferSize} items emitted by it to late
     * consumers. A connectable {@code Streamable} resembles an ordinary {@code Streamable},
     * except that it does not begin streaming items when it is realized by a consumer,
     * but only when its {@code connect} method is called.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} does not operate by default on a particular {@link Scheduler}.</dd>
     * </dl>
     *
     * @param bufferSize the maximum number of buffered items to replay to late consumers
     * @param eagerTruncate if true, the head reference is refreshed to avoid unwanted item retention
     * @return the new {@code ConnectableStreamable} instance
     * @throws IllegalArgumentException if {@code bufferSize} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    @NonNull
    default ConnectableStreamable<T> replay(int bufferSize, boolean eagerTruncate) {
        ObjectHelper.verifyPositive(bufferSize, "bufferSize");
        return StreamableReplay.create(this, bufferSize, eagerTruncate);
    }

    /**
     * Returns a {@code Streamable} that emits items that are the results of invoking a
     * specified selector on the items emitted by a {@link ConnectableStreamable} that shares
     * a single streaming of the current {@code Streamable}, replaying at most
     * {@code bufferSize} items to each consumer.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} does not operate by default on a particular {@link Scheduler}.</dd>
     * </dl>
     *
     * @param <R> the result type
     * @param selector the function that receives a {@code Streamable} and should return
     *                 another {@code Streamable} that will be streamed to the consumer
     * @param bufferSize the maximum number of buffered items to replay to each consumer
     * @param eagerTruncate if true, the head reference is refreshed to avoid unwanted item retention
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code selector} is {@code null}
     * @throws IllegalArgumentException if {@code bufferSize} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    @NonNull
    default <@NonNull R> Streamable<R> replay(@NonNull Function<? super Streamable<T>, ? extends Streamable<R>> selector,
            int bufferSize, boolean eagerTruncate) {
        Objects.requireNonNull(selector, "selector is null");
        ObjectHelper.verifyPositive(bufferSize, "bufferSize");
        return StreamableReplay.multicastSelector(() -> StreamableReplay.create(this, bufferSize, eagerTruncate), selector);
    }

    /**
     * Returns a {@link ConnectableStreamable} that shares a single streaming of the current
     * {@code Streamable} and replays all items emitted by it within a specified time window
     * to late consumers, on the default computation {@link Scheduler}.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} operates by default on the {@code computation} {@link Scheduler}.</dd>
     * </dl>
     *
     * @param time the duration of the window in which the replayed items must have been emitted
     * @param unit the time unit of {@code time}
     * @return the new {@code ConnectableStreamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @throws IllegalArgumentException if {@code time} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default ConnectableStreamable<T> replay(long time, @NonNull TimeUnit unit) {
        return replay(time, unit, Schedulers.computation());
    }

    /**
     * Returns a {@code Streamable} that emits items that are the results of invoking a
     * specified selector on the items emitted by a {@link ConnectableStreamable} that shares
     * a single streaming of the current {@code Streamable}, replaying all items emitted
     * within a specified time window, on the default computation {@link Scheduler}.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} operates by default on the {@code computation} {@link Scheduler}.</dd>
     * </dl>
     *
     * @param <R> the result type
     * @param selector the function that receives a {@code Streamable} and should return
     *                 another {@code Streamable} that will be streamed to the consumer
     * @param time the duration of the window in which the replayed items must have been emitted
     * @param unit the time unit of {@code time}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code selector} or {@code unit} is {@code null}
     * @throws IllegalArgumentException if {@code time} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default <@NonNull R> Streamable<R> replay(@NonNull Function<? super Streamable<T>, ? extends Streamable<R>> selector,
            long time, @NonNull TimeUnit unit) {
        return replay(selector, time, unit, Schedulers.computation());
    }

    /**
     * Returns a {@link ConnectableStreamable} that shares a single streaming of the current
     * {@code Streamable} and replays all items emitted by it within a specified time window
     * to late consumers.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} operates on the {@link Scheduler} the consumer specifies.</dd>
     * </dl>
     *
     * @param time the duration of the window in which the replayed items must have been emitted
     * @param unit the time unit of {@code time}
     * @param scheduler the {@link Scheduler} providing the current time of the window
     * @return the new {@code ConnectableStreamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code time} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default ConnectableStreamable<T> replay(long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        ObjectHelper.verifyPositive(time, "time");
        return StreamableReplay.create(this, time, unit, scheduler, false);
    }

    /**
     * Returns a {@code Streamable} that emits items that are the results of invoking a
     * specified selector on the items emitted by a {@link ConnectableStreamable} that shares
     * a single streaming of the current {@code Streamable}, replaying all items emitted
     * within a specified time window.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} operates on the {@link Scheduler} the consumer specifies.</dd>
     * </dl>
     *
     * @param <R> the result type
     * @param selector the function that receives a {@code Streamable} and should return
     *                 another {@code Streamable} that will be streamed to the consumer
     * @param time the duration of the window in which the replayed items must have been emitted
     * @param unit the time unit of {@code time}
     * @param scheduler the {@link Scheduler} providing the current time of the window
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code selector}, {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code time} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default <@NonNull R> Streamable<R> replay(@NonNull Function<? super Streamable<T>, ? extends Streamable<R>> selector,
            long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(selector, "selector is null");
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        ObjectHelper.verifyPositive(time, "time");
        return StreamableReplay.multicastSelector(
                () -> StreamableReplay.create(this, time, unit, scheduler, false), selector);
    }

    /**
     * Returns a {@link ConnectableStreamable} that shares a single streaming of the current
     * {@code Streamable} and replays all items emitted by it within a specified time window
     * to late consumers.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} operates on the {@link Scheduler} the consumer specifies.</dd>
     * </dl>
     *
     * @param time the duration of the window in which the replayed items must have been emitted
     * @param unit the time unit of {@code time}
     * @param scheduler the {@link Scheduler} providing the current time of the window
     * @param eagerTruncate if true, the head reference is refreshed to avoid unwanted item retention
     * @return the new {@code ConnectableStreamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code time} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default ConnectableStreamable<T> replay(long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler,
            boolean eagerTruncate) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        ObjectHelper.verifyPositive(time, "time");
        return StreamableReplay.create(this, time, unit, scheduler, eagerTruncate);
    }

    /**
     * Returns a {@code Streamable} that emits items that are the results of invoking a
     * specified selector on the items emitted by a {@link ConnectableStreamable} that shares
     * a single streaming of the current {@code Streamable}, replaying all items emitted
     * within a specified time window.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} operates on the {@link Scheduler} the consumer specifies.</dd>
     * </dl>
     *
     * @param <R> the result type
     * @param selector the function that receives a {@code Streamable} and should return
     *                 another {@code Streamable} that will be streamed to the consumer
     * @param time the duration of the window in which the replayed items must have been emitted
     * @param unit the time unit of {@code time}
     * @param scheduler the {@link Scheduler} providing the current time of the window
     * @param eagerTruncate if true, the head reference is refreshed to avoid unwanted item retention
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code selector}, {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code time} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default <@NonNull R> Streamable<R> replay(@NonNull Function<? super Streamable<T>, ? extends Streamable<R>> selector,
            long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler, boolean eagerTruncate) {
        Objects.requireNonNull(selector, "selector is null");
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        ObjectHelper.verifyPositive(time, "time");
        return StreamableReplay.multicastSelector(
                () -> StreamableReplay.create(this, time, unit, scheduler, eagerTruncate), selector);
    }

    /**
     * Returns a {@link ConnectableStreamable} that shares a single streaming of the current
     * {@code Streamable} and replays at most {@code bufferSize} items emitted by it within
     * a specified time window to late consumers, on the default computation {@link Scheduler}.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} operates by default on the {@code computation} {@link Scheduler}.</dd>
     * </dl>
     *
     * @param bufferSize the maximum number of buffered items to replay to late consumers
     * @param time the duration of the window in which the replayed items must have been emitted
     * @param unit the time unit of {@code time}
     * @return the new {@code ConnectableStreamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @throws IllegalArgumentException if {@code bufferSize} or {@code time} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default ConnectableStreamable<T> replay(int bufferSize, long time, @NonNull TimeUnit unit) {
        return replay(bufferSize, time, unit, Schedulers.computation());
    }

    /**
     * Returns a {@code Streamable} that emits items that are the results of invoking a
     * specified selector on the items emitted by a {@link ConnectableStreamable} that shares
     * a single streaming of the current {@code Streamable}, replaying at most
     * {@code bufferSize} items emitted within a specified time window, on the default
     * computation {@link Scheduler}.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} operates by default on the {@code computation} {@link Scheduler}.</dd>
     * </dl>
     *
     * @param <R> the result type
     * @param selector the function that receives a {@code Streamable} and should return
     *                 another {@code Streamable} that will be streamed to the consumer
     * @param bufferSize the maximum number of buffered items to replay to each consumer
     * @param time the duration of the window in which the replayed items must have been emitted
     * @param unit the time unit of {@code time}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code selector} or {@code unit} is {@code null}
     * @throws IllegalArgumentException if {@code bufferSize} or {@code time} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default <@NonNull R> Streamable<R> replay(@NonNull Function<? super Streamable<T>, ? extends Streamable<R>> selector,
            int bufferSize, long time, @NonNull TimeUnit unit) {
        return replay(selector, bufferSize, time, unit, Schedulers.computation());
    }

    /**
     * Returns a {@link ConnectableStreamable} that shares a single streaming of the current
     * {@code Streamable} and replays at most {@code bufferSize} items emitted by it within
     * a specified time window to late consumers.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} operates on the {@link Scheduler} the consumer specifies.</dd>
     * </dl>
     *
     * @param bufferSize the maximum number of buffered items to replay to late consumers
     * @param time the duration of the window in which the replayed items must have been emitted
     * @param unit the time unit of {@code time}
     * @param scheduler the {@link Scheduler} providing the current time of the window
     * @return the new {@code ConnectableStreamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code bufferSize} or {@code time} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default ConnectableStreamable<T> replay(int bufferSize, long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        ObjectHelper.verifyPositive(bufferSize, "bufferSize");
        ObjectHelper.verifyPositive(time, "time");
        return StreamableReplay.create(this, bufferSize, time, unit, scheduler, false);
    }

    /**
     * Returns a {@code Streamable} that emits items that are the results of invoking a
     * specified selector on the items emitted by a {@link ConnectableStreamable} that shares
     * a single streaming of the current {@code Streamable}, replaying at most
     * {@code bufferSize} items emitted within a specified time window.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} operates on the {@link Scheduler} the consumer specifies.</dd>
     * </dl>
     *
     * @param <R> the result type
     * @param selector the function that receives a {@code Streamable} and should return
     *                 another {@code Streamable} that will be streamed to the consumer
     * @param bufferSize the maximum number of buffered items to replay to each consumer
     * @param time the duration of the window in which the replayed items must have been emitted
     * @param unit the time unit of {@code time}
     * @param scheduler the {@link Scheduler} providing the current time of the window
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code selector}, {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code bufferSize} or {@code time} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default <@NonNull R> Streamable<R> replay(@NonNull Function<? super Streamable<T>, ? extends Streamable<R>> selector,
            int bufferSize, long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(selector, "selector is null");
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        ObjectHelper.verifyPositive(bufferSize, "bufferSize");
        ObjectHelper.verifyPositive(time, "time");
        return StreamableReplay.multicastSelector(
                () -> StreamableReplay.create(this, bufferSize, time, unit, scheduler, false), selector);
    }

    /**
     * Returns a {@link ConnectableStreamable} that shares a single streaming of the current
     * {@code Streamable} and replays at most {@code bufferSize} items emitted by it within
     * a specified time window to late consumers.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} operates on the {@link Scheduler} the consumer specifies.</dd>
     * </dl>
     *
     * @param bufferSize the maximum number of buffered items to replay to late consumers
     * @param time the duration of the window in which the replayed items must have been emitted
     * @param unit the time unit of {@code time}
     * @param scheduler the {@link Scheduler} providing the current time of the window
     * @param eagerTruncate if true, the head reference is refreshed to avoid unwanted item retention
     * @return the new {@code ConnectableStreamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code bufferSize} or {@code time} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default ConnectableStreamable<T> replay(int bufferSize, long time, @NonNull TimeUnit unit,
            @NonNull Scheduler scheduler, boolean eagerTruncate) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        ObjectHelper.verifyPositive(bufferSize, "bufferSize");
        ObjectHelper.verifyPositive(time, "time");
        return StreamableReplay.create(this, bufferSize, time, unit, scheduler, eagerTruncate);
    }

    /**
     * Returns a {@code Streamable} that emits items that are the results of invoking a
     * specified selector on the items emitted by a {@link ConnectableStreamable} that shares
     * a single streaming of the current {@code Streamable}, replaying at most
     * {@code bufferSize} items emitted within a specified time window.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This version of {@code replay} operates on the {@link Scheduler} the consumer specifies.</dd>
     * </dl>
     *
     * @param <R> the result type
     * @param selector the function that receives a {@code Streamable} and should return
     *                 another {@code Streamable} that will be streamed to the consumer
     * @param bufferSize the maximum number of buffered items to replay to each consumer
     * @param time the duration of the window in which the replayed items must have been emitted
     * @param unit the time unit of {@code time}
     * @param scheduler the {@link Scheduler} providing the current time of the window
     * @param eagerTruncate if true, the head reference is refreshed to avoid unwanted item retention
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code selector}, {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code bufferSize} or {@code time} is non-positive
     * @see <a href="http://reactivex.io/documentation/operators/replay.html">ReactiveX operators documentation: Replay</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default <@NonNull R> Streamable<R> replay(@NonNull Function<? super Streamable<T>, ? extends Streamable<R>> selector,
            int bufferSize, long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler, boolean eagerTruncate) {
        Objects.requireNonNull(selector, "selector is null");
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        ObjectHelper.verifyPositive(bufferSize, "bufferSize");
        ObjectHelper.verifyPositive(time, "time");
        return StreamableReplay.multicastSelector(
                () -> StreamableReplay.create(this, bufferSize, time, unit, scheduler, eagerTruncate), selector);
    }

    /**
     * Retries the upstream indefinitely while it keeps failing with any error.
     * <p>
     * Each failure of the upstream triggers another run; a successful run
     * completes the resulting sequence with that success.
     * @return the new {@code Streamable} instance
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> retry() {
        return RxJavaPlugins.onAssembly(new StreamableRetry<>(this, (_, _) -> Streamer.NEXT_TRUE));
    }

    /**
     * Retries at most the given {@code count} times the upstream if it fails with any error.
     * <p>
     * So a {@code retry(1)} will try to consume the upstream twice.
     * @param count the number of retries if the upstream fails
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is negative
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> retry(long count) {
        if (count < 0) {
            throw new IllegalArgumentException("count >= 0 required but it was " + count);
        }
        return RxJavaPlugins.onAssembly(new StreamableRetry<>(this,
                (v, e) -> v < count ? Streamer.NEXT_TRUE : CompletableFuture.failedStage(e)));
    }

    /**
     * Retries at most the given {@code count} times the upstream if it fails
     * with any error and the given predicate returns {@code true} for the
     * failure {@link Throwable} of the last streaming of the upstream.
     * <p>
     * So a {@code retry(1, predicate)} will try to consume the upstream twice
     * at most, with each retry subject to the predicate.
     * @param count the number of retries if the upstream fails
     * @param predicate the predicate called with the failure {@link Throwable}
     *                  and should return {@code true} to trigger a retry
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code predicate} is {@code null}
     * @throws IllegalArgumentException if {@code count} is negative
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> retry(long count, Predicate<? super Throwable> predicate) {
        if (count < 0) {
            throw new IllegalArgumentException("count >= 0 required but it was " + count);
        }
        Objects.requireNonNull(predicate, "predicate is null");
        return RxJavaPlugins.onAssembly(new StreamableRetry<>(this,
                (v, e) -> v < count && predicate.test(e) ? Streamer.NEXT_TRUE : CompletableFuture.failedStage(e)));
    }

    /**
     * Retries the upstream if the given predicate returns {@code true} for the
     * failure {@link Throwable} of the last streaming of the upstream.
     * @param predicate the p
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code predicate} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> retry(Predicate<? super Throwable> predicate) {
        Objects.requireNonNull(predicate, "predicate is null");
        return RxJavaPlugins.onAssembly(new StreamableRetry<>(this,
                (_, e) -> predicate.test(e) ? Streamer.NEXT_TRUE : CompletableFuture.failedStage(e)));
    }

    /**
     * Retries the upstream if the given predicate returns {@code true} for the
     * failure count and {@link Throwable} of the last streaming of the upstream.
     * <p>
     * The first failure run will present 0 for the predicate.
     * @param predicate the function to call with the failure index and {@code Throwable}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code predicate} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> retry(BiPredicate<? super Long, ? super Throwable> predicate) {
        Objects.requireNonNull(predicate, "predicate is null");
        return RxJavaPlugins.onAssembly(new StreamableRetry<>(this,
                (v, e) -> predicate.test(v, e) ? Streamer.NEXT_TRUE : CompletableFuture.failedStage(e)));
    }

    /**
     * Retries the upstream until the provided stop function returns {@code true} when
     * the upstream fails.
     * <p>
     * Each failure of the upstream invokes {@code stop}; returning {@code true} terminates
     * the resulting sequence with that failure, returning {@code false} triggers another run
     * of the upstream. A successful run completes the resulting sequence with that success.
     * @param stop the function called when the upstream fails
     *             and should return {@code true} to stop retrying
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code stop} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> retryUntil(BooleanSupplier stop) {
        Objects.requireNonNull(stop, "stop is null");
        return RxJavaPlugins.onAssembly(new StreamableRetry<>(this,
                (_, e) -> stop.getAsBoolean() ? CompletableFuture.failedStage(e) : Streamer.NEXT_TRUE));
    }

    /**
     * Retries the upstream when the given predicate signals {@code true} via the
     * {@link CompletionStage} for the failure count and {@link Throwable} of the last
     * streaming of the upstream.
     * <p>
     * The first failure run will present 0 for the predicate.
     * @param whenFunction the function to call with the failure index and {@code Throwable},
     *                     it should signal {@code true} to retry the source, {@code false}
     *                     to complete without error or complete exceptionally to become the
     *                     failure result of the sequence.
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code whenFunction} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> retryWhen(BiFunction<? super Long, ? super Throwable, ? extends CompletionStage<Boolean>> whenFunction) {
        Objects.requireNonNull(whenFunction, "whenFunction is null");
        return RxJavaPlugins.onAssembly(new StreamableRetry<>(this, whenFunction));
    }

    /**
     * Retries the upstream as long as the {@code Streamable} the handler returns for
     * the per-subscription notification sequence signals a trigger.
     * <p>
     * Each failure of the upstream is offered to the notification sequence the handler
     * receives; every value that sequence signals re-subscribes a fresh upstream run.
     * The handler sequence completing without a trigger completes the whole sequence,
     * swallowing the pending failure; the handler sequence failing terminates the whole
     * sequence with that failure. A successful upstream run completes the sequence
     * without consulting the handler.
     * <p>
     * The handler is invoked once per subscription with a unicast notification sequence
     * that may be streamed only once. The handler's returned sequence is streamed eagerly
     * (its assembly side effects run) but pulled on demand, when a trigger is needed.
     * @param handler the function that receives the sequence of upstream failures and
     *                returns the sequence of retry triggers
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code handler} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> retryWhen(@NonNull Function<? super Streamable<Throwable>, ? extends Streamable<?>> handler) {
        Objects.requireNonNull(handler, "handler is null");
        return RxJavaPlugins.onAssembly(new StreamableRetryWhen<>(this, handler));
    }

    /**
     * Emits the most recently produced item (if any) from this {@code Streamable} within periodic
     * time intervals on the default computation {@link Scheduler}.
     * @param period the sampling interval
     * @param unit the time unit of {@code period}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default Streamable<T> sample(long period, @NonNull TimeUnit unit) {
        return sample(period, unit, Schedulers.computation());
    }

    /**
     * Emits the most recently produced item (if any) from this {@code Streamable} within periodic
     * time intervals on the specified {@link Scheduler}.
     * @param period the sampling interval
     * @param unit the time unit of {@code period}
     * @param scheduler the {@code Scheduler} on which the periodic sampling occurs
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> sample(long period, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return RxJavaPlugins.onAssembly(new StreamableSampleTimed<>(this, period, unit, scheduler, false, null));
    }

    /**
     * Emits the most recently produced item (if any) from this {@code Streamable} within periodic
     * time intervals on the specified {@link Scheduler}, configured via {@link SampleConfig}.
     * @param period the sampling interval
     * @param unit the time unit of {@code period}
     * @param scheduler the {@code Scheduler} on which the periodic sampling occurs
     * @param config the configuration specifying {@code emitLast} and {@code onDropped} behavior
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit}, {@code scheduler}, or {@code config} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> sample(long period, @NonNull TimeUnit unit, @NonNull Scheduler scheduler,
            @NonNull SampleConfig<? super T> config) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableSampleTimed<>(this, period, unit, scheduler, config.emitLast(), config.onDropped()));
    }

    /**
     * Emits the most recently produced item (if any) from this {@code Streamable} whenever the
     * specified {@code sampler} {@code Streamable} produces an item.
     * @param <U> the element type of the sampler {@code Streamable}
     * @param sampler the {@code Streamable} whose items trigger sampling of this {@code Streamable}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sampler} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull U> Streamable<T> sample(@NonNull Streamable<U> sampler) {
        return sample(sampler, false);
    }

    /**
     * Emits the most recently produced item (if any) from this {@code Streamable} whenever the
     * specified {@code sampler} {@code Streamable} produces an item, optionally emitting any
     * unsampled last item when either sequence completes.
     * @param <U> the element type of the sampler {@code Streamable}
     * @param sampler the {@code Streamable} whose items trigger sampling of this {@code Streamable}
     * @param emitLast if {@code true}, any unsampled latest item is emitted upon completion
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sampler} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull U> Streamable<T> sample(@NonNull Streamable<U> sampler, boolean emitLast) {
        Objects.requireNonNull(sampler, "sampler is null");
        return RxJavaPlugins.onAssembly(new StreamableSampleStreamable<>(this, sampler, emitLast));
    }

    /**
     * Relays the first upstream item as is, then applies the accumulator callback to the
     * previously accumulated value and each subsequent upstream item and relays every
     * intermediate accumulated value; an empty upstream is relayed as an empty sequence.
     * @param accumulator the callback that combines the previously accumulated value with the current upstream item
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code accumulator} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> scan(@NonNull BiFunction<T, T, T> accumulator) {
        Objects.requireNonNull(accumulator, "accumulator is null");
        return RxJavaPlugins.onAssembly(new StreamableScan<>(this, null, accumulator));
    }

    /**
     * Applies the accumulator callback to the initial value and the first upstream item,
     * then to the previously accumulated value and each subsequent upstream item, and relays
     * every intermediate accumulated value; an empty upstream is relayed as an empty sequence.
     * @param <R> the accumulator and output type
     * @param initialValue the initial accumulator value, not relayed on its own
     * @param accumulator the callback that combines the previously accumulated value with the current upstream item
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code initialValue} or {@code accumulator} is {@code null}
     * @see #scanWith(Supplier, BiFunction)
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull R> Streamable<R> scan(@NonNull R initialValue, @NonNull BiFunction<R, ? super T, R> accumulator) {
        Objects.requireNonNull(initialValue, "initialValue is null");
        return scanWith(() -> initialValue, accumulator);
    }

    /**
     * Applies the accumulator callback to a seed value provided per streamer and the first
     * upstream item, then to the previously accumulated value and each subsequent upstream
     * item, and relays every intermediate accumulated value; an empty upstream is relayed
     * as an empty sequence.
     * @param <R> the accumulator and output type
     * @param seedSupplier provides the initial accumulator value for each individual streamer
     * @param accumulator the callback that combines the previously accumulated value with the current upstream item
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code seedSupplier} or {@code accumulator} is {@code null}
     * @see #scan(Object, BiFunction)
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull R> Streamable<R> scanWith(@NonNull Supplier<R> seedSupplier, @NonNull BiFunction<R, ? super T, R> accumulator) {
        Objects.requireNonNull(seedSupplier, "seedSupplier is null");
        Objects.requireNonNull(accumulator, "accumulator is null");
        return RxJavaPlugins.onAssembly(new StreamableScan<>(this, seedSupplier, accumulator));
    }

    /**
     * Returns a {@link Single} that emits a {@link Boolean} value indicating whether two
     * {@code Streamable} sequences are the same by comparing the items of each sequence
     * pairwise via {@link Object#equals(Object)}.
     * <p>
     * The two sources are pulled in lockstep, one item from each source per comparison: the
     * comparison stops with {@code false} at the first pair that differs or when one source
     * completed while the other still has an item, and signals {@code true} when both
     * sources complete at the same time. If either source fails, the {@code Single} fails
     * with that error. The sources are not pulled past the pair that decided the outcome.
     * @param <T> the element type of the sequences being compared
     * @param source1 the first {@code Streamable} to compare
     * @param source2 the second {@code Streamable} to compare
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code source1} or {@code source2} is {@code null}
     * @see #sequenceEqual(Streamable, Streamable, SequenceEqualConfig)
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Single<Boolean> sequenceEqual(@NonNull Streamable<? extends T> source1, @NonNull Streamable<? extends T> source2) {
        return sequenceEqual(source1, source2, SequenceEqualConfig.DEFAULT);
    }

    /**
     * Returns a {@link Single} that emits a {@link Boolean} value indicating whether two
     * {@code Streamable} sequences are the same by comparing the items of each sequence
     * pairwise via the {@link SequenceEqualConfig#isEqual() isEqual} predicate of the given
     * configuration.
     * <p>
     * The two sources are pulled in lockstep, one item from each source per comparison: the
     * comparison stops with {@code false} at the first pair that differs or when one source
     * completed while the other still has an item, and signals {@code true} when both
     * sources complete at the same time. If either source fails, the {@code Single} fails
     * with that error. The sources are not pulled past the pair that decided the outcome.
     * <p>
     * The {@link SequenceEqualConfig#bufferSize() bufferSize} of the configuration has no
     * effect here: the sources are pulled one item at a time, so no items are buffered.
     * @param <T> the element type of the sequences being compared
     * @param source1 the first {@code Streamable} to compare
     * @param source2 the second {@code Streamable} to compare
     * @param config the configuration record for this operator
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code source1}, {@code source2} or {@code config} is {@code null}
     * @see #sequenceEqual(Streamable, Streamable)
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Single<Boolean> sequenceEqual(@NonNull Streamable<? extends T> source1, @NonNull Streamable<? extends T> source2,
            @NonNull SequenceEqualConfig<T> config) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableSequenceEqual<>(source1, source2, config.isEqual()));
    }

    /**
     * Returns a new {@code Streamable} that multicasts (and shares a single streaming of) the
     * current {@code Streamable}. As long as there is at least one active consumer, the
     * current {@code Streamable} will be streamed and emitting data. When all consumers have
     * finished their consumption, the connection is cancelled and renewed for the next wave
     * of consumers.
     * <p>
     * This is an alias for {@link #publish()}.{@link ConnectableStreamable#refCount() refCount()}.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>{@code share} does not operate by default on a particular {@link Scheduler}.</dd>
     * </dl>
     *
     * @return the new {@code Streamable} instance
     * @see <a href="http://reactivex.io/documentation/operators/refcount.html">ReactiveX operators documentation: RefCount</a>
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    @NonNull
    default Streamable<T> share() {
        return publish().refCount();
    }

    /**
     * Returns a {@link Single} that emits the single item emitted by this {@code Streamable} if it
     * emits only a single item, or a default item if this {@code Streamable} emits no items. If
     * this {@code Streamable} emits more than one item, an {@link IllegalArgumentException} is
     * signaled instead.
     * @param defaultItem the item to signal if the upstream turns out to be empty
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code defaultItem} is {@code null}
     * @see #singleElement()
     * @see #singleOrError()
     */
    @CheckReturnValue
    @NonNull
    default Single<T> single(@NonNull T defaultItem) {
        Objects.requireNonNull(defaultItem, "defaultItem is null");
        return RxJavaPlugins.onAssembly(new StreamableSingleSingle<>(this, defaultItem));
    }

    /**
     * Returns a {@link Maybe} that completes if this {@code Streamable} is empty, signals one item
     * if this {@code Streamable} signals exactly one item or signals an {@link IllegalArgumentException}
     * if this {@code Streamable} signals more than one item.
     * @return the new {@code Maybe} instance
     * @see #single(Object)
     * @see #singleOrError()
     */
    @CheckReturnValue
    @NonNull
    default Maybe<T> singleElement() {
        return RxJavaPlugins.onAssembly(new StreamableSingleMaybe<>(this));
    }

    /**
     * Returns a {@link Single} that emits the single item emitted by this {@code Streamable}, if
     * this {@code Streamable} emits only a single item, signals a {@link NoSuchElementException}
     * if this {@code Streamable} completes without emitting any items and signals an
     * {@link IllegalArgumentException} if this {@code Streamable} emits more than one item.
     * @return the new {@code Single} instance
     * @see #single(Object)
     * @see #singleElement()
     */
    @CheckReturnValue
    @NonNull
    default Single<T> singleOrError() {
        return RxJavaPlugins.onAssembly(new StreamableSingleSingle<>(this, null));
    }

    /**
     * Signals the only expected upstream item, a {@link NoSuchElementException} if the
     * upstream is empty or an {@link IllegalArgumentException} if the upstream has more
     * than one item, via {@link #singleOrError() singleOrError()}, as the completed
     * value of a {@link CompletionStage}.
     * <p>
     * The upstream can be cancelled by converting the resulting {@code CompletionStage} into
     * {@link CompletableFuture} via {@link CompletionStage#toCompletableFuture()} and
     * calling {@link CompletableFuture#cancel(boolean)} on it.
     * @return the new {@code CompletionStage} instance
     * @see #singleStage(Object)
     */
    @CheckReturnValue
    @NonNull
    default CompletionStage<T> singleOrErrorStage() {
        return singleOrError().toCompletionStage();
    }

    /**
     * Signals the only expected upstream item or the provided {@code defaultItem} if the
     * upstream is empty, via {@link #single(Object) single(defaultItem)}, as the completed
     * value of a {@link CompletionStage}; an {@link IllegalArgumentException} is signaled
     * if the upstream has more than one item.
     * <p>
     * The upstream can be cancelled by converting the resulting {@code CompletionStage} into
     * {@link CompletableFuture} via {@link CompletionStage#toCompletableFuture()} and
     * calling {@link CompletableFuture#cancel(boolean)} on it.
     * @param defaultItem the item to signal if the upstream turns out to be empty
     * @return the new {@code CompletionStage} instance
     * @throws NullPointerException if {@code defaultItem} is {@code null}
     * @see #singleOrErrorStage()
     */
    @CheckReturnValue
    @NonNull
    default CompletionStage<T> singleStage(@NonNull T defaultItem) {
        return single(defaultItem).toCompletionStage();
    }

    /**
     * Skips the first {@code count} items and relays the rest to the downstream.
     * @param count the number of items to skip
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is negative
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> skip(long count) {
        if (count < 0) {
            throw new IllegalArgumentException("count >= 0 expected but it was " + count);
        }
        return RxJavaPlugins.onAssembly(new StreamableSkip<>(this, count));
    }

    /**
     * Skips items emitted by this {@code Streamable} during the specified initial time window
     * on the default computation {@link Scheduler} and relays the rest to the downstream.
     * @param time the length of the time window to skip
     * @param unit the time unit of {@code time}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default Streamable<T> skip(long time, @NonNull TimeUnit unit) {
        return skip(time, unit, Schedulers.computation());
    }

    /**
     * Skips items emitted by this {@code Streamable} during the specified initial time window
     * on the specified {@link Scheduler} and relays the rest to the downstream.
     * @param time the length of the time window to skip
     * @param unit the time unit of {@code time}
     * @param scheduler the {@code Scheduler} on which the timed wait happens
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> skip(long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return RxJavaPlugins.onAssembly(new StreamableSkipTimed<>(this, time, unit, scheduler));
    }

    /**
     * Drops the upstream items until the given indicator {@code Streamable} emits
     * its first item, then relays the rest of the upstream items as they are.
     * <p>
     * If the indicator turns out to be empty, all upstream items are dropped.
     * @param <U> the element type of the indicator sequence (ignored)
     * @param other the indicator {@code Streamable} whose first item
     *              starts the relay of the upstream items
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull U> Streamable<T> skipUntil(@NonNull Streamable<U> other) {
        Objects.requireNonNull(other, "other is null");
        return RxJavaPlugins.onAssembly(new StreamableSkipUntil<>(this, other));
    }

    /**
     * Drops the last {@code count} items of this {@code Streamable} and relays the rest;
     * if an error occurs, the held-back items are dropped as well.
     * @param count the number of last items to skip
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is negative
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> skipLast(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count >= 0 required but it was " + count);
        }
        if (count == 0) {
            return RxJavaPlugins.onAssembly(this);
        }
        return RxJavaPlugins.onAssembly(new StreamableSkipLast<>(this, count));
    }

    /**
     * Drops the items of this {@code Streamable} that were emitted within a specified time
     * window before it completes normally, on the default computation {@link Scheduler};
     * if an error occurs, the held-back items are dropped and the error is relayed.
     * @param time the length of the time window
     * @param unit the time unit of {@code time}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @see #skipLast(long, TimeUnit, Scheduler)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default Streamable<T> skipLast(long time, @NonNull TimeUnit unit) {
        return skipLast(time, unit, Schedulers.computation(), StandardBufferedConfig.DEFAULT);
    }

    /**
     * Drops the items of this {@code Streamable} that were emitted within a specified time
     * window before it completes normally, where the timing is provided by a specified
     * {@link Scheduler}; if an error occurs, the held-back items are dropped and the
     * error is relayed.
     * @param time the length of the time window
     * @param unit the time unit of {@code time}
     * @param scheduler the {@code Scheduler} that provides the timestamps for the observed items
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> skipLast(long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        return skipLast(time, unit, scheduler, StandardBufferedConfig.DEFAULT);
    }

    /**
     * Drops the items of this {@code Streamable} that were emitted within a specified time
     * window before it completes normally, where the timing is provided by a specified
     * {@link Scheduler} and the error handling mode by the configuration;
     * if an error occurs immediately, the held-back items are dropped and the error is relayed,
     * with a delayed error mode the already emit-ready items are relayed first.
     * @param time the length of the time window
     * @param unit the time unit of {@code time}
     * @param scheduler the {@code Scheduler} that provides the timestamps for the observed items
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit}, {@code scheduler} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> skipLast(long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableSkipLastTimed<>(this, time, unit, scheduler,
                config.delayErrors()));
    }

    /**
     * Drops the leading items while the predicate returns {@code true} for them
     * and relays the rest, including the first item the predicate returned
     * {@code false} for.
     * @param predicate the predicate to test if the sequence should keep skipping
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code predicate} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> skipWhile(@NonNull Predicate<? super T> predicate) {
        Objects.requireNonNull(predicate, "predicate is null");
        return RxJavaPlugins.onAssembly(new StreamableSkipWhile<>(this, predicate));
    }

    /**
     * Collects all upstream items, sorts them with their natural ordering
     * and relays them in that order.
     * @return the new {@code Streamable} instance
     * @see #sorted(Comparator)
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> sorted() {
        return sorted(Functions.naturalComparator());
    }

    /**
     * Collects all upstream items, sorts them with the given comparator
     * and relays them in that order.
     * @param comparator the comparator that compares two upstream items during the sort
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code comparator} is {@code null}
     * @see #sorted()
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> sorted(@NonNull Comparator<? super T> comparator) {
        Objects.requireNonNull(comparator, "comparator is null");
        return RxJavaPlugins.onAssembly(toSortedList(comparator).flattenAsStreamable(v -> v));
    }

    /**
     * Prepends the completion of the given {@link CompletableSource} to the current sequence:
     * the other source runs first, then the items of the current {@code Streamable}.
     * @param other the {@code CompletableSource} to prepend before the current sequence
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> startWith(@NonNull CompletableSource other) {
        Objects.requireNonNull(other, "other is null");
        return concat(Streamable.just(fromCompletable(other), this));
    }

    /**
     * Prepends the value of the given {@link MaybeSource} to the current sequence: the optional
     * value, if present, is emitted first, then the items of the current {@code Streamable}.
     * @param other the {@code MaybeSource} to prepend before the current sequence
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> startWith(@NonNull MaybeSource<T> other) {
        Objects.requireNonNull(other, "other is null");
        return concat(Streamable.just(fromMaybe(other), this));
    }

    /**
     * Prepends the value of the given {@link SingleSource} to the current sequence: the single
     * value is emitted first, then the items of the current {@code Streamable}.
     * @param other the {@code SingleSource} to prepend before the current sequence
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> startWith(@NonNull SingleSource<T> other) {
        Objects.requireNonNull(other, "other is null");
        return concat(Streamable.just(fromSingle(other), this));
    }

    /**
     * Prepends the items of the given {@code Streamable} to the current sequence.
     * @param other the {@code Streamable} to prepend before the current sequence
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> startWith(@NonNull Streamable<? extends T> other) {
        Objects.requireNonNull(other, "other is null");
        return concat(Streamable.just(other, this));
    }

    /**
     * Prepends the given array of items to the current sequence.
     * @param items the items to prepend before the current sequence
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code items} is {@code null}
     */
    @SuppressWarnings("unchecked")
    @CheckReturnValue
    @NonNull
    default Streamable<T> startWithArray(@NonNull T... items) {
        Objects.requireNonNull(items, "items is null");
        return startWith(fromArray(items));
    }

    /**
     * Prepends the given item to the current sequence.
     * @param item the item to prepend before the current sequence
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code item} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> startWithItem(@NonNull T item) {
        Objects.requireNonNull(item, "item is null");
        return startWith(Streamable.just(item));
    }

    /**
     * Prepends the given iterable of items to the current sequence.
     * @param items the items to prepend before the current sequence
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code items} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> startWithIterable(@NonNull Iterable<? extends T> items) {
        Objects.requireNonNull(items, "items is null");
        return startWith(fromIterable(items));
    }

    /**
     * Continues with the items of the given alternate {@code Streamable} if the
     * current sequence turns out to be empty.
     * @param other the alternate {@code Streamable} to consume when the current one is empty
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> switchIfEmpty(@NonNull Streamable<? extends T> other) {
        Objects.requireNonNull(other, "other is null");
        return RxJavaPlugins.onAssembly(new StreamableSwitchIfEmpty<>(this, other));
    }

    /**
     * Maps each upstream item onto an inner {@code Streamable} and relays the items of the
     * most recent one, switching to each new inner as its emission is consumed and disposing
     * the previous one.
     * <p>
     * The outer source is consumed ahead of the drain point so the next emission can
     * arrive while an inner source is running: the switch applies in emission order, an
     * inner item whose pull already completed is relayed before the switch takes effect
     * and a pull still pending is cancelled by it, with the switched-away inner source
     * disposed and finished silently. With the default settings the outer source is
     * consumed one emission ahead of the active inner source; a
     * {@link StandardBufferedConfig} with a buffer size of {@code 1} disables this
     * concurrent outer consumption and the inner sources run one after the other. If a
     * source fails, the sequence fails with that error right away, cancelling the running
     * inner source.
     * @param <R> the element type of the inner and output sequences
     * @param mapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     * @see #switchMap(Function, StandardBufferedConfig)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> switchMap(@NonNull Function<? super T, ? extends Streamable<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return RxJavaPlugins.onAssembly(new StreamableSwitchMap<>(this, mapper, ErrorMode.IMMEDIATE, Flowable.bufferSize()));
    }

    /**
     * Maps each upstream item onto an inner {@code Streamable} and relays the items of the
     * most recent one, switching to each new inner as its emission is consumed and disposing
     * the previous one, consuming the outer source up to the configured buffer size ahead of
     * the consumption of the current inner source.
     * <p>
     * The switch applies in emission order, an inner item whose pull already completed is
     * relayed before the switch takes effect and a pull still pending is cancelled by it,
     * with the switched-away inner source disposed and finished silently. A buffer size of
     * {@code 1} disables the concurrent outer consumption and the inner sources run one
     * after the other. The {@link StandardBufferedConfig#errorMode() errorMode} of the
     * configuration governs error handling: {@link ErrorMode#IMMEDIATE} stops at the failure
     * and cancels the running inner source, {@link ErrorMode#BOUNDARY} drops the staged
     * items and finishes the current inner source before signaling the error and
     * {@link ErrorMode#END} still processes the staged items and relays the error(s) at the
     * very end.
     * @param <R> the element type of the inner and output sequences
     * @param mapper the function that turns an upstream item into a {@code Streamable} inner sequence
     * @param config the configuration bounding the outer look-ahead and the error relay
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} or {@code config} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> switchMap(@NonNull Function<? super T, ? extends Streamable<? extends R>> mapper,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(mapper, "mapper is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableSwitchMap<>(this, mapper, config.errorMode(), config.bufferSize()));
    }

    /**
     * Maps each upstream item onto a {@link CompletableSource}, switches to each newer one
     * by disposing the previous one (whose signals are then ignored) and signals the terminal
     * event of the current sequence: the completion of the outer source and the last inner
     * source, or their failure.
     * <p>
     * The switch applies in emission order the same way
     * {@link #switchMap(Function, StandardBufferedConfig)} does: a terminal event whose pull
     * already completed is honored before the switch takes effect and a pull still pending is
     * cancelled by it, with the switched-away source disposed and finished silently. Since a
     * {@code CompletableSource} doesn't produce any items, the resulting type is a
     * {@link Completable} that can only indicate successful completion or a failure in the
     * inner sources or the outer source. If either fails, the resulting {@code Completable}
     * is terminated immediately with that {@code Throwable}; use
     * {@link #switchMapCompletableDelayError(Function)} to delay such failures until every
     * running source terminates.
     * @param mapper the function that turns an upstream item into a {@code CompletableSource}
     * @return the new {@code Completable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     * @see #switchMapCompletableDelayError(Function)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default Completable switchMapCompletable(@NonNull Function<? super T, ? extends CompletableSource> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return RxJavaPlugins.onAssembly(new StreamableSwitchMapCompletable<>(this, mapper, ErrorMode.IMMEDIATE));
    }

    /**
     * Maps each upstream item onto a {@link CompletableSource}, switches to each newer one
     * by disposing the previous one (whose signals are then ignored) and signals the terminal
     * event once the outer source and the inner sources have terminated in some fashion.
     * <p>
     * The switch applies in emission order the same way
     * {@link #switchMap(Function, StandardBufferedConfig)} does. Unlike the immediate
     * variant, a failure doesn't terminate the sequence right away: the remaining sources
     * still run and the held error(s) are relayed when the sequence would otherwise
     * complete, possibly as a
     * {@link io.reactivex.rxjava4.exceptions.CompositeException CompositeException}.
     * @param mapper the function that turns an upstream item into a {@code CompletableSource}
     * @return the new {@code Completable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     * @see #switchMapCompletable(Function)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default Completable switchMapCompletableDelayError(@NonNull Function<? super T, ? extends CompletableSource> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return RxJavaPlugins.onAssembly(new StreamableSwitchMapCompletable<>(this, mapper, ErrorMode.END));
    }

    /**
     * Maps each upstream item onto a {@link MaybeSource}, switches to each newer one by
     * disposing the previous one (whose signals are then ignored) and relays the success
     * value of the current one; an empty inner source contributes no value.
     * <p>
     * The switch applies in emission order the same way
     * {@link #switchMap(Function, StandardBufferedConfig)} does: a success whose pull
     * already completed is relayed before the switch takes effect and a pull still pending
     * is cancelled by it, with the switched-away source disposed and finished silently. If
     * either the outer source or an inner source fails, the sequence fails with that error
     * right away; use {@link #switchMapMaybeDelayError(Function)} to delay such inner
     * failures until the sequence would otherwise complete.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code MaybeSource}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     * @see #switchMapMaybeDelayError(Function)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> switchMapMaybe(@NonNull Function<? super T, ? extends MaybeSource<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return RxJavaPlugins.onAssembly(new StreamableSwitchMap<>(this, v -> {
                // Workaround for Eclipse compiler and JLS inference grey area
                var m = mapper.apply(v);
                return fromMaybe(m);
            }, ErrorMode.IMMEDIATE, Flowable.bufferSize()));
    }

    /**
     * Maps each upstream item onto a {@link MaybeSource}, switches to each newer one by
     * disposing the previous one (whose signals are then ignored) and relays the success
     * value of the current one; an empty inner source contributes no value.
     * <p>
     * The switch applies in emission order the same way
     * {@link #switchMap(Function, StandardBufferedConfig)} does. Unlike the immediate
     * variant, an inner failure doesn't terminate the sequence right away: the remaining
     * sources still run and the held error(s) are relayed when the sequence would otherwise
     * complete, possibly as a
     * {@link io.reactivex.rxjava4.exceptions.CompositeException CompositeException}.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code MaybeSource}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     * @see #switchMapMaybe(Function)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> switchMapMaybeDelayError(@NonNull Function<? super T, ? extends MaybeSource<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return RxJavaPlugins.onAssembly(new StreamableSwitchMap<>(this, v -> {
                    // Workaround for Eclipse compiler and JLS inference grey area
                    var m = mapper.apply(v);
                    return fromMaybe(m);
                }, ErrorMode.END, Flowable.bufferSize()));
    }

    /**
     * Maps each upstream item onto a {@link SingleSource}, switches to each newer one by
     * disposing the previous one (whose signals are then ignored) and relays the success
     * value of the current one.
     * <p>
     * The switch applies in emission order the same way
     * {@link #switchMap(Function, StandardBufferedConfig)} does: a success whose pull
     * already completed is relayed before the switch takes effect and a pull still pending
     * is cancelled by it, with the switched-away source disposed and finished silently. If
     * either the outer source or an inner source fails, the sequence fails with that error
     * right away; use {@link #switchMapSingleDelayError(Function)} to delay such inner
     * failures until the sequence would otherwise complete.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code SingleSource}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     * @see #switchMapSingleDelayError(Function)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> switchMapSingle(@NonNull Function<? super T, ? extends SingleSource<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return RxJavaPlugins.onAssembly(new StreamableSwitchMap<>(this, v -> {
                    // Workaround for Eclipse compiler and JLS inference grey area
                    var m = mapper.apply(v);
                    return fromSingle(m);
                }, ErrorMode.IMMEDIATE, Flowable.bufferSize()));
    }

    /**
     * Maps each upstream item onto a {@link SingleSource}, switches to each newer one by
     * disposing the previous one (whose signals are then ignored) and relays the success
     * value of the current one.
     * <p>
     * The switch applies in emission order the same way
     * {@link #switchMap(Function, StandardBufferedConfig)} does. Unlike the immediate
     * variant, an inner failure doesn't terminate the sequence right away: the remaining
     * sources still run and the held error(s) are relayed when the sequence would otherwise
     * complete, possibly as a
     * {@link io.reactivex.rxjava4.exceptions.CompositeException CompositeException}.
     * @param <R> the element type of the output sequence
     * @param mapper the function that turns an upstream item into a {@code SingleSource}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code mapper} is {@code null}
     * @see #switchMapSingle(Function)
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> switchMapSingleDelayError(@NonNull Function<? super T, ? extends SingleSource<? extends R>> mapper) {
        Objects.requireNonNull(mapper, "mapper is null");
        return RxJavaPlugins.onAssembly(new StreamableSwitchMap<>(this, v -> {
                    // Workaround for Eclipse compiler and JLS inference grey area
                    var m = mapper.apply(v);
                    return fromSingle(m);
                }, ErrorMode.END, Flowable.bufferSize()));
    }
    /**
     * Emits the items of the most recent inner {@code Streamable} produced by the given
     * sequence of inner {@code Streamable}s, switching to each new inner as its emission
     * is consumed and disposing the previous one.
     * <p>
     * The outer source is consumed ahead of the drain point so the next emission can
     * arrive while an inner source is running: the switch applies in emission order, an
     * inner item whose pull already completed is relayed before the switch takes effect
     * and a pull still pending is cancelled by it, with the switched-away inner source
     * disposed and finished silently. With the default configuration the outer source is
     * consumed one emission ahead of the active inner source; a
     * {@link StandardBufferedConfig} with a buffer size of {@code 1} disables this
     * concurrent outer consumption and the inner sources run one after the other. The
     * {@link StandardBufferedConfig#errorMode() error mode} governs error handling the
     * same way the concat operators do.
     * <p>
     * If the outer sequence is empty, the resulting sequence completes immediately. A
     * {@code null} inner {@code Streamable} fails the sequence with a
     * {@link NullPointerException}.
     * @param <T> the common element type of the inner and resulting sequences
     * @param sources the sequence of {@code Streamable}s to switch over.
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> switchOnNext(@NonNull Streamable<? extends Streamable<? extends T>> sources) {
        Objects.requireNonNull(sources, "sources is null");
        return RxJavaPlugins.onAssembly(new StreamableSwitchOnNext<>(sources, ErrorMode.IMMEDIATE, Flowable.bufferSize()));
    }

    /**
     * Emits the items of the most recent inner {@code Streamable} produced by the given
     * sequence of inner {@code Streamable}s, switching to each new inner as its emission
     * is consumed and disposing the previous one, consuming the outer source up to the
     * configured buffer size ahead of the consumption of the current inner source.
     * <p>
     * The switch applies in emission order, an inner item whose pull already completed is
     * relayed before the switch takes effect and a pull still pending is cancelled by it,
     * with the switched-away inner source disposed and finished silently. A buffer size of
     * {@code 1} disables the concurrent outer consumption and the inner sources run one
     * after the other. If a source fails, the sequence fails with that error right away,
     * unless {@code config} indicates delayed errors; then the current and already staged
     * sources are still consumed and the held error is relayed when the sequence would
     * otherwise complete.
     * @param <T> the common element type of the inner and resulting sequences
     * @param sources the sequence of {@code Streamable}s to switch over.
     * @param config the configuration bounding the outer look-ahead and the error relay
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code sources} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    static <@NonNull T> Streamable<T> switchOnNext(@NonNull Streamable<? extends Streamable<? extends T>> sources,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(sources, "sources is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableSwitchOnNext<>(sources, config.errorMode(), config.bufferSize()));
    }

    /**
     * Takes at most the given number of items from the upstream and relays it to the downstream,
     * then cancels the rest of the sequence.
     * <p>
     * Note that cancellation of the upstream happens when the downstream
     * calls {@link Streamer#next()} because unlike the push-based {@code take}
     * implementations, the current upstream value has to remain accessible until
     * the downstream calls {@code next} or {@link Streamer#finish()}.
     * @param count the maximum number of items to relay
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is negative
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> take(long count) {
        if (count < 0) {
            throw new IllegalArgumentException("count >= 0 required but it was " + count);
        }
        return RxJavaPlugins.onAssembly(new StreamableTake<>(this, count));
    }

    /**
     * Takes items emitted by this {@code Streamable} before the specified time window
     * on the default computation {@link Scheduler} elapses, then completes and cancels the rest.
     * @param time the length of the time window
     * @param unit the time unit of {@code time}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default Streamable<T> take(long time, @NonNull TimeUnit unit) {
        return takeUntil(timer(time, unit));
    }

    /**
     * Takes items emitted by this {@code Streamable} before the specified time window
     * on the specified {@link Scheduler} elapses, then completes and cancels the rest.
     * @param time the length of the time window
     * @param unit the time unit of {@code time}
     * @param scheduler the {@code Scheduler} used for the time source
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> take(long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        return takeUntil(timer(time, unit, scheduler));
    }

    /**
     * Relays items from this {@code Streamable} until the other {@code Streamable} signals
     * an item or completes.
     * @param <U> the element type of the other {@code Streamable}
     * @param other the {@code Streamable} expected to signal when to stop taking items from this {@code Streamable}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <U> Streamable<T> takeUntil(@NonNull Streamable<U> other) {
        Objects.requireNonNull(other, "other is null");
        return RxJavaPlugins.onAssembly(new StreamableTakeUntil<>(this, other));
    }

    /**
     * Relays items from this {@code Streamable} until the stop predicate returns {@code true}
     * for the current item, relaying that item as the last one and completing the sequence
     * right after it.
     * @param stopPredicate the predicate to test if the sequence should stop
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code stopPredicate} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> takeUntil(@NonNull Predicate<? super T> stopPredicate) {
        Objects.requireNonNull(stopPredicate, "stopPredicate is null");
        return RxJavaPlugins.onAssembly(new StreamableTakeUntilPredicate<>(this, stopPredicate));
    }

    /**
     * Relays items from this {@code Streamable} while the predicate returns {@code true}
     * @param predicate the predicate to test if the sequence should keep going
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code predicate} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> takeWhile(@NonNull Predicate<? super T> predicate) {
        Objects.requireNonNull(predicate, "predicate is null");
        return RxJavaPlugins.onAssembly(new StreamableTakeWhile<>(this, predicate));
    }

    /**
     * Relays the last {@code count} items of this {@code Streamable} in order once it
     * completes normally; if an error occurs, the buffered items are dropped and the
     * error is relayed.
     * @param count the number of last items to relay
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is negative
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> takeLast(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("count >= 0 required but it was " + count);
        }
        return RxJavaPlugins.onAssembly(new StreamableTakeLast<>(this, count));
    }

    /**
     * Relays the items of this {@code Streamable} that were emitted within a specified time
     * window before it completes normally, on the default computation {@link Scheduler};
     * if an error occurs, the buffered items are dropped and the error is relayed.
     * @param time the length of the time window
     * @param unit the time unit of {@code time}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @see #takeLast(long, TimeUnit, Scheduler)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default Streamable<T> takeLast(long time, @NonNull TimeUnit unit) {
        return takeLast(time, unit, Schedulers.computation(), StandardBufferedConfig.DEFAULT);
    }

    /**
     * Relays the items of this {@code Streamable} that were emitted within a specified time
     * window before it completes normally, where the timing is provided by a specified
     * {@link Scheduler}; if an error occurs, the buffered items are dropped and the
     * error is relayed.
     * @param time the length of the time window
     * @param unit the time unit of {@code time}
     * @param scheduler the {@code Scheduler} that provides the timestamps for the observed items
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> takeLast(long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        return takeLast(time, unit, scheduler, StandardBufferedConfig.DEFAULT);
    }

    /**
     * Relays the items of this {@code Streamable} that were emitted within a specified time
     * window before it completes normally, where the timing is provided by a specified
     * {@link Scheduler} and the error handling mode by the configuration;
     * if an error occurs immediately, the buffered items are dropped and the error is relayed,
     * with a delayed error mode the buffered items are relayed first.
     * @param time the length of the time window
     * @param unit the time unit of {@code time}
     * @param scheduler the {@code Scheduler} that provides the timestamps for the observed items
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit}, {@code scheduler} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> takeLast(long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        Objects.requireNonNull(config, "config is null");
        return takeLast(Long.MAX_VALUE, time, unit, scheduler, config);
    }

    /**
     * Relays at most the specified number of items of this {@code Streamable} that were emitted
     * within a specified time window before it completes normally, on the default computation
     * {@link Scheduler}; if an error occurs, the buffered items are dropped and the error is relayed.
     * @param count the maximum number of last items to relay
     * @param time the length of the time window
     * @param unit the time unit of {@code time}
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is negative
     * @throws NullPointerException if {@code unit} is {@code null}
     * @see #takeLast(long, long, TimeUnit, Scheduler)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default Streamable<T> takeLast(long count, long time, @NonNull TimeUnit unit) {
        return takeLast(count, time, unit, Schedulers.computation());
    }

    /**
     * Relays at most the specified number of items of this {@code Streamable} that were emitted
     * within a specified time window before it completes normally, where the timing is provided
     * by a specified {@link Scheduler}; if an error occurs, the buffered items are dropped
     * and the error is relayed.
     * @param count the maximum number of last items to relay
     * @param time the length of the time window
     * @param unit the time unit of {@code time}
     * @param scheduler the {@code Scheduler} that provides the timestamps for the observed items
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is negative
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> takeLast(long count, long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        return takeLast(count, time, unit, scheduler, StandardBufferedConfig.DEFAULT);
    }

    /**
     * Relays at most the specified number of items of this {@code Streamable} that were emitted
     * within a specified time window before it completes normally, where the timing is provided
     * by a specified {@link Scheduler} and the error handling mode by the configuration;
     * if an error occurs immediately, the buffered items are dropped and the error is relayed,
     * with a delayed error mode the buffered items are relayed first.
     * @param count the maximum number of last items to relay
     * @param time the length of the time window
     * @param unit the time unit of {@code time}
     * @param scheduler the {@code Scheduler} that provides the timestamps for the observed items
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is negative
     * @throws NullPointerException if {@code unit}, {@code scheduler} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> takeLast(long count, long time, @NonNull TimeUnit unit, @NonNull Scheduler scheduler,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        Objects.requireNonNull(config, "config is null");
        if (count < 0) {
            throw new IllegalArgumentException("count >= 0 required but it was " + count);
        }
        return RxJavaPlugins.onAssembly(new StreamableTakeLastTimed<>(this, count, time, unit, scheduler,
                config.delayErrors()));
    }

    /**
     * Emits only the last item emitted by this {@code Streamable} during sequential time windows
     * of a specified duration on the default computation {@link Scheduler}.
     * @param intervalDuration the length of the window in {@code unit}s
     * @param unit the unit of time that applies to the {@code intervalDuration} argument
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @see #sample(long, TimeUnit)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default Streamable<T> throttleLast(long intervalDuration, @NonNull TimeUnit unit) {
        return sample(intervalDuration, unit);
    }

    /**
     * Emits only the last item emitted by this {@code Streamable} during sequential time windows
     * of a specified duration on the specified {@link Scheduler}.
     * @param intervalDuration the length of the window in {@code unit}s
     * @param unit the unit of time that applies to the {@code intervalDuration} argument
     * @param scheduler the {@code Scheduler} on which the periodic sampling occurs
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @see #sample(long, TimeUnit, Scheduler)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> throttleLast(long intervalDuration, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        return sample(intervalDuration, unit, scheduler);
    }

    /**
     * Emits only the last item emitted by this {@code Streamable} during sequential time windows
     * of a specified duration on the specified {@link Scheduler}, notifying a callback whenever an
     * upstream item is dropped due to being replaced by a newer item.
     * @param intervalDuration the length of the window in {@code unit}s
     * @param unit the unit of time that applies to the {@code intervalDuration} argument
     * @param scheduler the {@code Scheduler} on which the periodic sampling occurs
     * @param onDropped the callback called with an item that was dropped due to a newer item arriving
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit}, {@code scheduler}, or {@code onDropped} is {@code null}
     * @see #sample(long, TimeUnit, Scheduler, SampleConfig)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> throttleLast(long intervalDuration, @NonNull TimeUnit unit, @NonNull Scheduler scheduler,
            @NonNull Consumer<? super T> onDropped) {
        return sample(intervalDuration, unit, scheduler, new SampleConfig<>(false, onDropped));
    }

    /**
     * Throttles the current {@code Streamable} by emitting the first upstream item of a time
     * window at once and only the latest of the further items of that window when it closes
     * on the default computation {@link Scheduler}; items replaced within their window are dropped.
     * <p>
     * If no upstream item arrives before the window closes, the next upstream item is emitted
     * at once and the window starts from it.
     * <p>
     * This differs from {@link #throttleLast(long, TimeUnit)} in that the window starts with
     * the item emitted at once instead of ticking at scheduled intervals, which holds back
     * every item until the end of its interval.
     * <p>
     * An item still held back when the upstream completes is not emitted.
     * <p>
     * The upstream is pulled continuously as soon as the sequence is realized, also while the
     * consumer is not pulling: the emitted items are queued for the consumer instead of
     * failing with a {@link io.reactivex.rxjava4.exceptions.MissingBackpressureException}
     * as {@code Flowable.throttleLatest} does when the downstream is not ready.
     * @param timeout the time to wait after an item emission towards the downstream
     *                before trying to emit the latest item from upstream again
     * @param unit the time unit of {@code timeout}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @see #throttleLatest(long, TimeUnit, Scheduler)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default Streamable<T> throttleLatest(long timeout, @NonNull TimeUnit unit) {
        return throttleLatest(timeout, unit, Schedulers.computation(), SampleConfig.DEFAULT);
    }

    /**
     * Throttles the current {@code Streamable} by emitting the first upstream item of a time
     * window at once and only the latest of the further items of that window when it closes
     * on the specified {@link Scheduler}; items replaced within their window are dropped.
     * <p>
     * If no upstream item arrives before the window closes, the next upstream item is emitted
     * at once and the window starts from it.
     * <p>
     * This differs from {@link #throttleLast(long, TimeUnit, Scheduler)} in that the window
     * starts with the item emitted at once instead of ticking at scheduled intervals, which
     * holds back every item until the end of its interval.
     * <p>
     * An item still held back when the upstream completes is not emitted.
     * <p>
     * The upstream is pulled continuously as soon as the sequence is realized, also while the
     * consumer is not pulling: the emitted items are queued for the consumer instead of
     * failing with a {@link io.reactivex.rxjava4.exceptions.MissingBackpressureException}
     * as {@code Flowable.throttleLatest} does when the downstream is not ready.
     * @param timeout the time to wait after an item emission towards the downstream
     *                before trying to emit the latest item from upstream again
     * @param unit the time unit of {@code timeout}
     * @param scheduler the {@code Scheduler} where the timed wait and the latest item
     *                  emission are performed
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @see #throttleLatest(long, TimeUnit, Scheduler, SampleConfig)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> throttleLatest(long timeout, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return RxJavaPlugins.onAssembly(new StreamableThrottleLatest<>(this, timeout, unit, scheduler, false, null));
    }

    /**
     * Throttles the current {@code Streamable} by emitting the first upstream item of a time
     * window at once and only the latest of the further items of that window when it closes
     * on the specified {@link Scheduler}, configured via {@link SampleConfig}; items replaced
     * within their window are dropped.
     * <p>
     * If no upstream item arrives before the window closes, the next upstream item is emitted
     * at once and the window starts from it.
     * <p>
     * This differs from {@link #throttleLast(long, TimeUnit, Scheduler)} in that the window
     * starts with the item emitted at once instead of ticking at scheduled intervals, which
     * holds back every item until the end of its interval.
     * <p>
     * The {@code emitLast} option decides whether an item still held back when the upstream
     * completes is emitted, {@code onDropped} receives the items replaced within their window
     * and the held item dropped on completion. An item still held when the consumer finishes
     * its consumption is dropped without invoking {@code onDropped}.
     * <p>
     * The upstream is pulled continuously as soon as the sequence is realized, also while the
     * consumer is not pulling: the emitted items are queued for the consumer instead of
     * failing with a {@link io.reactivex.rxjava4.exceptions.MissingBackpressureException}
     * as {@code Flowable.throttleLatest} does when the downstream is not ready.
     * @param timeout the time to wait after an item emission towards the downstream
     *                before trying to emit the latest item from upstream again
     * @param unit the time unit of {@code timeout}
     * @param scheduler the {@code Scheduler} where the timed wait and the latest item
     *                  emission are performed
     * @param config the configuration specifying {@code emitLast} and {@code onDropped} behavior
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit}, {@code scheduler}, or {@code config} is {@code null}
     * @see #throttleLatest(long, TimeUnit, Scheduler)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> throttleLatest(long timeout, @NonNull TimeUnit unit, @NonNull Scheduler scheduler,
            @NonNull SampleConfig<? super T> config) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        Objects.requireNonNull(config, "config is null");
        return RxJavaPlugins.onAssembly(new StreamableThrottleLatest<>(this, timeout, unit, scheduler,
                config.emitLast(), config.onDropped()));
    }

    /**
     * Returns a {@code Streamable} that mirrors the current {@code Streamable}, except that it drops
     * items followed by newer items before a timeout value expires on the default computation
     * {@link Scheduler}; the timer resets on each item (alias to {@link #debounce(long, TimeUnit)}).
     * <p>
     * If items keep being produced by the current {@code Streamable} faster than the timeout then
     * no items will be emitted by the resulting {@code Streamable}.
     * @param timeout the length of the window of time that must pass after an item was produced by
     *            the current {@code Streamable} in which it produces no items in order for the item
     *            to be emitted by the resulting {@code Streamable}
     * @param unit the unit of time for the specified {@code timeout}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @see #debounce(long, TimeUnit)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default Streamable<T> throttleWithTimeout(long timeout, @NonNull TimeUnit unit) {
        return debounce(timeout, unit);
    }

    /**
     * Returns a {@code Streamable} that mirrors the current {@code Streamable}, except that it drops
     * items followed by newer items before a timeout value expires on the specified
     * {@link Scheduler}; the timer resets on each item (alias to {@link #debounce(long, TimeUnit, Scheduler)}).
     * <p>
     * If items keep being produced by the current {@code Streamable} faster than the timeout then
     * no items will be emitted by the resulting {@code Streamable}.
     * @param timeout the length of the window of time that must pass after an item was produced by
     *            the current {@code Streamable} in which it produces no items in order for the item
     *            to be emitted by the resulting {@code Streamable}
     * @param unit the unit of time for the specified {@code timeout}
     * @param scheduler the {@code Scheduler} to use internally to manage the timers that handle
     *            the timeout for each item
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @see #debounce(long, TimeUnit, Scheduler)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> throttleWithTimeout(long timeout, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        return debounce(timeout, unit, scheduler);
    }

    /**
     * Returns a {@code Streamable} that mirrors the current {@code Streamable}, except that it drops
     * items followed by newer items before a timeout value expires on the specified
     * {@link Scheduler}; the timer resets on each item
     * (alias to {@link #debounce(long, TimeUnit, Scheduler, Consumer)}).
     * <p>
     * If items keep being produced by the current {@code Streamable} faster than the timeout then
     * no items will be emitted by the resulting {@code Streamable}.
     * @param timeout the length of the window of time that must pass after an item was produced by
     *            the current {@code Streamable} in which it produces no items in order for the item
     *            to be emitted by the resulting {@code Streamable}
     * @param unit the unit of time for the specified {@code timeout}
     * @param scheduler the {@code Scheduler} to use internally to manage the timers that handle
     *            the timeout for each item
     * @param onDropped the callback called with an item that has been replaced by a new one
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit}, {@code scheduler} or {@code onDropped} is {@code null}
     * @see #debounce(long, TimeUnit, Scheduler, Consumer)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> throttleWithTimeout(long timeout, @NonNull TimeUnit unit, @NonNull Scheduler scheduler,
            @NonNull Consumer<? super T> onDropped) {
        return debounce(timeout, unit, scheduler, onDropped);
    }

    /**
     * Emits only the first item emitted by this {@code Streamable} during sequential time windows
     * of a specified duration on the default computation {@link Scheduler}, dropping the rest.
     * <p>
     * This differs from {@link #throttleLast(long, TimeUnit)} in that this only tracks the passage
     * of time whereas {@code throttleLast} ticks at scheduled intervals.
     * @param windowDuration the length of the window in {@code unit}s
     * @param unit the unit of time that applies to the {@code windowDuration} argument
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @see #throttleLast(long, TimeUnit)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default Streamable<T> throttleFirst(long windowDuration, @NonNull TimeUnit unit) {
        return throttleFirst(windowDuration, unit, Schedulers.computation());
    }

    /**
     * Emits only the first item emitted by this {@code Streamable} during sequential time windows
     * of a specified duration on the specified {@link Scheduler}, dropping the rest.
     * <p>
     * This differs from {@link #throttleLast(long, TimeUnit, Scheduler)} in that this only tracks
     * the passage of time whereas {@code throttleLast} ticks at scheduled intervals.
     * @param skipDuration the length of the window in {@code unit}s
     * @param unit the unit of time that applies to the {@code skipDuration} argument
     * @param scheduler the {@code Scheduler} on which the periodic window boundaries occur
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @see #throttleLast(long, TimeUnit, Scheduler)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> throttleFirst(long skipDuration, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return RxJavaPlugins.onAssembly(new StreamableThrottleFirstTimed<>(this, skipDuration, unit, scheduler, null));
    }

    /**
     * Emits only the first item emitted by this {@code Streamable} during sequential time windows
     * of a specified duration on the specified {@link Scheduler}, dropping the rest and calling
     * the specified callback with each dropped item.
     * <p>
     * This differs from {@link #throttleLast(long, TimeUnit, Scheduler)} in that this only tracks
     * the passage of time whereas {@code throttleLast} ticks at scheduled intervals.
     * @param skipDuration the length of the window in {@code unit}s
     * @param unit the unit of time that applies to the {@code skipDuration} argument
     * @param scheduler the {@code Scheduler} on which the periodic window boundaries occur
     * @param onDropped the callback called with an item that was dropped because it arrived
     *                  while the window gate was closed
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit}, {@code scheduler} or {@code onDropped} is {@code null}
     * @see #throttleLast(long, TimeUnit, Scheduler)
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<T> throttleFirst(long skipDuration, @NonNull TimeUnit unit, @NonNull Scheduler scheduler,
            @NonNull Consumer<? super T> onDropped) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        Objects.requireNonNull(onDropped, "onDropped is null");
        return RxJavaPlugins.onAssembly(new StreamableThrottleFirstTimed<>(this, skipDuration, unit, scheduler,
                onDropped));
    }

        /**
     * Wraps each upstream item into a {@link Timed} record carrying the absolute timestamp
     * of the item's arrival measured in milliseconds on the default computation {@link Scheduler}.
     * @return the new {@code Streamable} instance
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default Streamable<Timed<T>> timestamp() {
        return timestamp(TimeUnit.MILLISECONDS, Schedulers.computation());
    }

    /**
     * Wraps each upstream item into a {@link Timed} record carrying the absolute timestamp
     * of the item's arrival measured in milliseconds on the specified {@link Scheduler}.
     * @param scheduler the {@code Scheduler} used to timestamp the items
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<Timed<T>> timestamp(@NonNull Scheduler scheduler) {
        Objects.requireNonNull(scheduler, "scheduler is null");
        return timestamp(TimeUnit.MILLISECONDS, scheduler);
    }

    /**
     * Wraps each upstream item into a {@link Timed} record carrying the absolute timestamp
     * of the item's arrival measured in the given time unit on the default computation
     * {@link Scheduler}.
     * @param unit the time unit of the timestamp
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<Timed<T>> timestamp(@NonNull TimeUnit unit) {
        Objects.requireNonNull(unit, "unit is null");
        return timestamp(unit, Schedulers.computation());
    }

    /**
     * Wraps each upstream item into a {@link Timed} record carrying the absolute timestamp
     * of the item's arrival measured in the given time unit on the specified {@link Scheduler}.
     * @param unit the time unit of the timestamp
     * @param scheduler the {@code Scheduler} used to timestamp the items
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<Timed<T>> timestamp(@NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return map(v -> new Timed<>(v, scheduler.now(unit), unit));
    }

    /**
     * Applies a timeout to each upstream item on the default computation {@link Scheduler}
     * and signals a {@link TimeoutException} if the upstream doesn't produce an item within
     * the given timeout period.
     * @param timeout the time to wait for each upstream item
     * @param unit the time unit
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @CheckReturnValue
    @NonNull
    default Streamable<T> timeout(long timeout, @NonNull TimeUnit unit) {
        return timeout(timeout, unit, Schedulers.computation());
    }

    /**
     * Applies a timeout to each upstream item on the default computation {@link Scheduler}
     * and switches to the fallback {@code Streamable} if the upstream doesn't produce an item
     * within the given timeout period.
     * @param timeout the time to wait for each upstream item
     * @param unit the time unit
     * @param fallback the {@code Streamable} to switch to if the upstream doesn't produce an item
     *                 within the time limit
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code fallback} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @CheckReturnValue
    @NonNull
    default Streamable<T> timeout(long timeout, @NonNull TimeUnit unit, @NonNull Streamable<? extends T> fallback) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(fallback, "fallback is null");
        return RxJavaPlugins.onAssembly(new StreamableTimeout<>(this, timeout, unit, Schedulers.computation(), fallback));
    }

    /**
     * Applies a timeout to each upstream item on the specified {@link Scheduler}
     * and signals a {@link TimeoutException} if the upstream doesn't produce an item within
     * the given timeout period.
     * @param timeout the time to wait for each upstream item
     * @param unit the time unit
     * @param scheduler the scheduler where to wait for the next upstream item
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    default Streamable<T> timeout(long timeout, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return RxJavaPlugins.onAssembly(new StreamableTimeout<>(this, timeout, unit, scheduler,
                Streamable.error(() -> new TimeoutException(ExceptionHelper.timeoutMessage(timeout, unit)))));
    }

    /**
     * Applies a timeout to each upstream item and switches to the fallback {@code Streamable}
     * if the upstream doesn't produce an item within the given timeout period.
     * @param timeout the time to wait for each upstream item
     * @param unit the time unit
     * @param scheduler the scheduler where to wait for the next upstream item
     * @param fallback the {@code Streamable} to switch to if the upstream doesn't produce an item
     *                 within the time limit
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} or {@code fallback} is {@code null}
     */
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @CheckReturnValue
    @NonNull
    default Streamable<T> timeout(long timeout, @NonNull TimeUnit unit, @NonNull Scheduler scheduler, @NonNull Streamable<T> fallback) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        Objects.requireNonNull(fallback, "fallback is null");
        return RxJavaPlugins.onAssembly(new StreamableTimeout<>(this, timeout, unit, scheduler, fallback));
    }

    /**
     * Returns a {@code Streamable} that mirrors the current {@code Streamable}, but signals a
     * {@link TimeoutException} if an item doesn't arrive within a window of time after the
     * emission of the previous item, where that window is determined by a {@code Streamable}
     * that is a function of the previous item.
     * <p>
     * The first item of the current {@code Streamable} is never timed out and an indicator
     * turning out to be empty means the next item has no time window.
     * @param <V> the element type of the indicator sequences (ignored)
     * @param itemTimeoutIndicator the function that returns a {@code Streamable} for each upstream
     *                             item to indicate the time window the next item has to arrive within
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code itemTimeoutIndicator} is {@code null}
     *                              or returns a {@code null} {@code Streamable}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <@NonNull V> Streamable<T> timeout(@NonNull Function<? super T, ? extends Streamable<V>> itemTimeoutIndicator) {
        Objects.requireNonNull(itemTimeoutIndicator, "itemTimeoutIndicator is null");
        return timeout(itemTimeoutIndicator, Streamable.error(() -> new TimeoutException()));
    }

    /**
     * Returns a {@code Streamable} that mirrors the current {@code Streamable}, but switches to the
     * fallback {@code Streamable} if an item doesn't arrive within a window of time after the emission
     * of the previous item, where that window is determined by a {@code Streamable} that is a function
     * of the previous item.
     * <p>
     * The first item of the current {@code Streamable} is never timed out and an indicator
     * turning out to be empty means the next item has no time window.
     * @param <V> the element type of the indicator sequences (ignored)
     * @param itemTimeoutIndicator the function that returns a {@code Streamable} for each upstream
     *                             item to indicate the time window the next item has to arrive within
     * @param fallback the {@code Streamable} to switch to if a subsequent item doesn't arrive
     *                 within its time window
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code itemTimeoutIndicator} or {@code fallback} is {@code null}
     *                              or {@code itemTimeoutIndicator} returns a {@code null} {@code Streamable}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <@NonNull V> Streamable<T> timeout(@NonNull Function<? super T, ? extends Streamable<V>> itemTimeoutIndicator,
            @NonNull Streamable<? extends T> fallback) {
        Objects.requireNonNull(itemTimeoutIndicator, "itemTimeoutIndicator is null");
        Objects.requireNonNull(fallback, "fallback is null");
        return RxJavaPlugins.onAssembly(new StreamableTimeoutIndicator<>(this, null, itemTimeoutIndicator, fallback));
    }

    /**
     * Returns a {@code Streamable} that mirrors the current {@code Streamable}, but signals a
     * {@link TimeoutException} if either the first item or any subsequent item doesn't arrive
     * within time windows defined by indicator {@code Streamable}s.
     * <p>
     * An indicator turning out to be empty means the item it guards has no time window.
     * @param <U> the element type of the first-item indicator sequence (ignored)
     * @param <V> the element type of the per-item indicator sequences (ignored)
     * @param firstTimeoutIndicator the {@code Streamable} indicating the time window the first
     *                              upstream item has to arrive within
     * @param itemTimeoutIndicator the function that returns a {@code Streamable} for each upstream
     *                             item to indicate the time window the next item has to arrive within
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code firstTimeoutIndicator} or {@code itemTimeoutIndicator}
     *                              is {@code null} or {@code itemTimeoutIndicator} returns a
     *                              {@code null} {@code Streamable}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <@NonNull U, @NonNull V> Streamable<T> timeout(@NonNull Streamable<U> firstTimeoutIndicator,
            @NonNull Function<? super T, ? extends Streamable<V>> itemTimeoutIndicator) {
        Objects.requireNonNull(firstTimeoutIndicator, "firstTimeoutIndicator is null");
        Objects.requireNonNull(itemTimeoutIndicator, "itemTimeoutIndicator is null");
        return timeout(firstTimeoutIndicator, itemTimeoutIndicator, Streamable.error(() -> new TimeoutException()));
    }

    /**
     * Returns a {@code Streamable} that mirrors the current {@code Streamable}, but switches to the
     * fallback {@code Streamable} if either the first item or any subsequent item doesn't arrive
     * within time windows defined by indicator {@code Streamable}s.
     * <p>
     * An indicator turning out to be empty means the item it guards has no time window.
     * @param <U> the element type of the first-item indicator sequence (ignored)
     * @param <V> the element type of the per-item indicator sequences (ignored)
     * @param firstTimeoutIndicator the {@code Streamable} indicating the time window the first
     *                              upstream item has to arrive within
     * @param itemTimeoutIndicator the function that returns a {@code Streamable} for each upstream
     *                             item to indicate the time window the next item has to arrive within
     * @param fallback the {@code Streamable} to switch to if an item doesn't arrive within its
     *                 time window
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code firstTimeoutIndicator}, {@code itemTimeoutIndicator}
     *                              or {@code fallback} is {@code null} or {@code itemTimeoutIndicator}
     *                              returns a {@code null} {@code Streamable}
     */
    @SchedulerSupport(SchedulerSupport.NONE)
    @CheckReturnValue
    @NonNull
    default <@NonNull U, @NonNull V> Streamable<T> timeout(@NonNull Streamable<U> firstTimeoutIndicator,
            @NonNull Function<? super T, ? extends Streamable<V>> itemTimeoutIndicator,
            @NonNull Streamable<? extends T> fallback) {
        Objects.requireNonNull(firstTimeoutIndicator, "firstTimeoutIndicator is null");
        Objects.requireNonNull(itemTimeoutIndicator, "itemTimeoutIndicator is null");
        Objects.requireNonNull(fallback, "fallback is null");
        return RxJavaPlugins.onAssembly(new StreamableTimeoutIndicator<>(this, firstTimeoutIndicator, itemTimeoutIndicator, fallback));
    }

        /**
     * Wraps each upstream item into a {@link Timed} record carrying the elapsed time between
     * the current and the previous item (or between subscription and the first item) measured
     * in milliseconds on the default computation {@link Scheduler}.
     * @return the new {@code Streamable} instance
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    @NonNull
    default Streamable<Timed<T>> timeInterval() {
        return timeInterval(TimeUnit.MILLISECONDS, Schedulers.computation());
    }

    /**
     * Wraps each upstream item into a {@link Timed} record carrying the elapsed time between
     * the current and the previous item (or between subscription and the first item) measured
     * in milliseconds on the specified {@link Scheduler}.
     * @param scheduler the {@code Scheduler} used to measure the elapsed time
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<Timed<T>> timeInterval(@NonNull Scheduler scheduler) {
        Objects.requireNonNull(scheduler, "scheduler is null");
        return timeInterval(TimeUnit.MILLISECONDS, scheduler);
    }

    /**
     * Wraps each upstream item into a {@link Timed} record carrying the elapsed time between
     * the current and the previous item (or between subscription and the first item) measured
     * in the given time unit on the default computation {@link Scheduler}.
     * @param unit the time unit of the elapsed time
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<Timed<T>> timeInterval(@NonNull TimeUnit unit) {
        Objects.requireNonNull(unit, "unit is null");
        return timeInterval(unit, Schedulers.computation());
    }

    /**
     * Wraps each upstream item into a {@link Timed} record carrying the elapsed time between
     * the current and the previous item (or between subscription and the first item) measured
     * in the given time unit on the specified {@link Scheduler}.
     * @param unit the time unit of the elapsed time
     * @param scheduler the {@code Scheduler} used to measure the elapsed time
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    @NonNull
    default Streamable<Timed<T>> timeInterval(@NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        return defer(() -> {
            // per-subscription tracker of the previous item's (or subscription's) timestamp
            var prevNow = new AtomicLong(scheduler.now(unit));
            return map(v -> {
                long now = scheduler.now(unit);
                return new Timed<>(v, now - prevNow.getAndSet(now), unit);
            });
        });
    }

    /**
     * Calls the specified converter function during assembly time and returns its resulting value.
     * <p>
     * This allows fluent conversion to any other type.
     * @param <R> the resulting object type
     * @param converter the function that receives the current {@code Observable} instance and returns a value
     * @return the converted value
     * @throws NullPointerException if {@code converter} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull R> R to(@NonNull StreamableConverter<T, ? extends R> converter) {
        return Objects.requireNonNull(converter, "converter is null").apply(this);
    }

    /**
     * Converts the streamable into a Flowable representation, running
     * on the default Executors.newVirtualThreadPerTaskExecutor() virtual thread.
     * @return the new Flowable instance
     */
    @CheckReturnValue
    @NonNull
    default Flowable<T> toFlowable() {
        return toFlowable(Executors.newVirtualThreadPerTaskExecutor());
    }

    /**
     * Converts this {@code Streamable} into a {@link Flowable} representation, running
     * on the provided executor service.
     * @param executor the executor to use
     * @return the new {@code Flowable} instance
     * @throws NullPointerException if {@code executor} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Flowable<T> toFlowable(@NonNull ExecutorService executor) {
        Objects.requireNonNull(executor, "executor is null");
        var me = this;
        return Flowable.virtualCreate(emitter -> me.forEach(emitter::emit).await(), executor);
    }

    /**
     * Converts this {@code Streamable} into a {@link Observable} representation,
     * emitting items on whatever thread produces items in the current {@code Streamable}.
     * <p>
     * Unlike {@link #toFlowable(ExecutorService)}, the lack of backpressure doesn't require
     * any blocking thus any need to run the conversion on any particular {@link Scheduler}
     * or {@link ExecutorService} on its own.
     * @return the new {@code Observable} instance
     */
    @CheckReturnValue
    @NonNull
    default Observable<T> toObservable() {
        return RxJavaPlugins.onAssembly(new StreamableToObservable<>(this));
    }

    /**
     * Returns a {@link Future} that is completed with the first item of this {@code Streamable}
     * or, via {@link ExecutionException}, with its failure; if this {@code Streamable} is empty,
     * the {@code Future} receives a {@link NoSuchElementException}.
     * <p>
     * The sequence is consumed on a virtual thread via the standard
     * {@link Executors#newVirtualThreadPerTaskExecutor()}, the same way {@link #blockingFirst()}
     * consumes it. The stream is finished right after the first item, therefore the upstream
     * does not have to terminate and no {@code IndexOutOfBoundsException} is signaled for a
     * multi-valued source, unlike with {@link Flowable#toFuture()}. Cancelling the returned
     * {@code Future} via {@link Future#cancel(boolean)} stops the consumption.
     * @return the new {@code Future} instance
     */
    @CheckReturnValue
    @NonNull
    default Future<T> toFuture() {
        var canceller = new CompositeDisposable();
        var future = CompletableFuture.supplyAsync(() -> blockingFirst(canceller),
                Executors.newVirtualThreadPerTaskExecutor());
        future.whenComplete((_, _) -> {
            if (future.isCancelled()) {
                canceller.dispose();
            }
        });
        return future;
    }

    /**

     * Collects all upstream items into a {@link List} and emits that list as the success value
     * of the returned {@code Single}.
     * @return the new {@code Single} instance
     * @see #toList(int)
     * @see #toList(Supplier)
     */
    @CheckReturnValue
    @NonNull
    default Single<List<T>> toList() {
        return this.<List<T>>collect(ArrayList::new, List::add).lastOrError();
    }

    /**
     * Collects all upstream items into a {@link List} created with the given initial capacity hint
     * and emits that list as the success value of the returned {@code Single}.
     * @param capacityHint the initial capacity hint for the {@code List}
     * @return the new {@code Single} instance
     * @throws IllegalArgumentException if {@code capacityHint} is non-positive
     * @see #toList()
     * @see #toList(Supplier)
     */
    @CheckReturnValue
    @NonNull
    default Single<List<T>> toList(int capacityHint) {
        ObjectHelper.verifyPositive(capacityHint, "capacityHint");
        return this.<List<T>>collect(Functions.createArrayList(capacityHint), List::add).lastOrError();
    }

    /**
     * Collects all upstream items into a mutable collection the given supplier provides
     * and emits it as the success value of the returned {@code Single}.
     * @param <U> the collection type of the collected items
     * @param collectionSupplier the supplier that returns the mutable collection to collect the upstream items into
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code collectionSupplier} is {@code null}
     * @see #toList()
     * @see #toList(int)
     */
    @CheckReturnValue
    @NonNull
    default <U extends Collection<? super T>> Single<U> toList(Supplier<U> collectionSupplier) {
        Objects.requireNonNull(collectionSupplier, "collectionSupplier is null");
        return collect(collectionSupplier, Collection::add).lastOrError();
    }

    /**
     * Collects all upstream items into a {@link Map} where the given key selector
     * function assigns each upstream item its key and the item itself is used as the
     * value, then emits this map as the success value of the returned {@code Single}.
     * <p>
     * If some upstream items map to the same key, the last of them wins.
     * @param <K> the key type of the resulting {@code Map}
     * @param keySelector the function that returns the {@code Map} key for each upstream item
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code keySelector} is {@code null}
     * @see #toMap(Function, Function)
     * @see #toMap(Function, Function, Supplier)
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull K> Single<Map<K, T>> toMap(@NonNull Function<? super T, ? extends K> keySelector) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        return this.<Map<K, T>>collect(HashMapSupplier.asSupplier(), Functions.toMapKeySelector(keySelector)).lastOrError();
    }

    /**
     * Collects all upstream items into a {@link Map} where the given key and value
     * selector functions assign each upstream item its key and value, then emits this
     * map as the success value of the returned {@code Single}.
     * <p>
     * If some upstream items map to the same key, the last of them wins.
     * @param <K> the key type of the resulting {@code Map}
     * @param <V> the value type of the resulting {@code Map}
     * @param keySelector the function that returns the {@code Map} key for each upstream item
     * @param valueSelector the function that returns the {@code Map} value for each upstream item
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code keySelector} or {@code valueSelector} is {@code null}
     * @see #toMap(Function)
     * @see #toMap(Function, Function, Supplier)
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull K, @NonNull V> Single<Map<K, V>> toMap(@NonNull Function<? super T, ? extends K> keySelector,
            @NonNull Function<? super T, ? extends V> valueSelector) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        Objects.requireNonNull(valueSelector, "valueSelector is null");
        return this.<Map<K, V>>collect(HashMapSupplier.asSupplier(), Functions.toMapKeyValueSelector(keySelector, valueSelector)).lastOrError();
    }

    /**
     * Collects all upstream items into a {@link Map} the given supplier provides, where
     * the given key and value selector functions assign each upstream item its key and
     * value, then emits this map as the success value of the returned {@code Single}.
     * <p>
     * If some upstream items map to the same key, the last of them wins.
     * @param <K> the key type of the resulting {@code Map}
     * @param <V> the value type of the resulting {@code Map}
     * @param keySelector the function that returns the {@code Map} key for each upstream item
     * @param valueSelector the function that returns the {@code Map} value for each upstream item
     * @param mapSupplier the supplier that returns the mutable {@code Map} to collect upstream items into
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code keySelector}, {@code valueSelector}
     *                              or {@code mapSupplier} is {@code null}
     * @see #toMap(Function)
     * @see #toMap(Function, Function)
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull K, @NonNull V> Single<Map<K, V>> toMap(@NonNull Function<? super T, ? extends K> keySelector,
            @NonNull Function<? super T, ? extends V> valueSelector,
            @NonNull Supplier<? extends Map<K, V>> mapSupplier) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        Objects.requireNonNull(valueSelector, "valueSelector is null");
        Objects.requireNonNull(mapSupplier, "mapSupplier is null");
        return this.<Map<K, V>>collect(mapSupplier, Functions.toMapKeyValueSelector(keySelector, valueSelector)).lastOrError();
    }

    /**
     * Collects all upstream items into a {@link Map} of {@link Collection}s where the
     * given key selector function assigns each upstream item its key, the item itself is
     * used as the value and items with equal keys are accumulated into a {@link List} per
     * key, then emits this map as the success value of the returned {@code Single}.
     * @param <K> the key type of the resulting {@code Map}
     * @param keySelector the function that returns the {@code Map} key for each upstream item
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code keySelector} is {@code null}
     * @see #toMultimap(Function, Function)
     * @see #toMultimap(Function, Function, Supplier)
     * @see #toMultimap(Function, Function, Supplier, Function)
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull K> Single<Map<K, Collection<T>>> toMultimap(@NonNull Function<? super T, ? extends K> keySelector) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        return toMultimap(keySelector, Functions.identity(), HashMapSupplier.asSupplier(), ArrayListSupplier.asFunction());
    }

    /**
     * Collects all upstream items into a {@link Map} of {@link Collection}s where the
     * given key and value selector functions assign each upstream item its key and value,
     * and items with equal keys are accumulated into a {@link List} per key, then emits
     * this map as the success value of the returned {@code Single}.
     * @param <K> the key type of the resulting {@code Map}
     * @param <V> the value type of the resulting {@code Map}
     * @param keySelector the function that returns the {@code Map} key for each upstream item
     * @param valueSelector the function that returns the {@code Map} value for each upstream item
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code keySelector} or {@code valueSelector} is {@code null}
     * @see #toMultimap(Function)
     * @see #toMultimap(Function, Function, Supplier)
     * @see #toMultimap(Function, Function, Supplier, Function)
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull K, @NonNull V> Single<Map<K, Collection<V>>> toMultimap(@NonNull Function<? super T, ? extends K> keySelector,
            @NonNull Function<? super T, ? extends V> valueSelector) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        Objects.requireNonNull(valueSelector, "valueSelector is null");
        return toMultimap(keySelector, valueSelector, HashMapSupplier.asSupplier(), ArrayListSupplier.asFunction());
    }

    /**
     * Collects all upstream items into a {@link Map} of {@link Collection}s the given
     * supplier provides, where the given key and value selector functions assign each
     * upstream item its key and value, and items with equal keys are accumulated into
     * a {@link List} per key, then emits this map as the success value of the returned
     * {@code Single}.
     * @param <K> the key type of the resulting {@code Map}
     * @param <V> the value type of the resulting {@code Map}
     * @param keySelector the function that returns the {@code Map} key for each upstream item
     * @param valueSelector the function that returns the {@code Map} value for each upstream item
     * @param mapSupplier the supplier that returns the mutable {@code Map} to collect upstream items into
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code keySelector}, {@code valueSelector}
     *                              or {@code mapSupplier} is {@code null}
     * @see #toMultimap(Function)
     * @see #toMultimap(Function, Function)
     * @see #toMultimap(Function, Function, Supplier, Function)
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull K, @NonNull V> Single<Map<K, Collection<V>>> toMultimap(@NonNull Function<? super T, ? extends K> keySelector,
            @NonNull Function<? super T, ? extends V> valueSelector,
            @NonNull Supplier<Map<K, Collection<V>>> mapSupplier) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        Objects.requireNonNull(valueSelector, "valueSelector is null");
        Objects.requireNonNull(mapSupplier, "mapSupplier is null");
        return toMultimap(keySelector, valueSelector, mapSupplier, ArrayListSupplier.asFunction());
    }

    /**
     * Collects all upstream items into a {@link Map} of {@link Collection}s the given
     * supplier provides, where the given key and value selector functions assign each
     * upstream item its key and value, and items with equal keys are accumulated into
     * a collection the given collection factory creates per key, then emits this map as
     * the success value of the returned {@code Single}.
     * @param <K> the key type of the resulting {@code Map}
     * @param <V> the value type of the resulting {@code Map}
     * @param keySelector the function that returns the {@code Map} key for each upstream item
     * @param valueSelector the function that returns the {@code Map} value for each upstream item
     * @param mapSupplier the supplier that returns the mutable {@code Map} to collect upstream items into
     * @param collectionFactory the function that returns the mutable {@code Collection} to collect
     *                          values for each distinct key into
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code keySelector}, {@code valueSelector},
     *                              {@code mapSupplier} or {@code collectionFactory} is {@code null}
     * @see #toMultimap(Function)
     * @see #toMultimap(Function, Function)
     * @see #toMultimap(Function, Function, Supplier)
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull K, @NonNull V> Single<Map<K, Collection<V>>> toMultimap(@NonNull Function<? super T, ? extends K> keySelector,
            @NonNull Function<? super T, ? extends V> valueSelector,
            @NonNull Supplier<? extends Map<K, Collection<V>>> mapSupplier,
            @NonNull Function<? super K, ? extends Collection<? super V>> collectionFactory) {
        Objects.requireNonNull(keySelector, "keySelector is null");
        Objects.requireNonNull(valueSelector, "valueSelector is null");
        Objects.requireNonNull(mapSupplier, "mapSupplier is null");
        Objects.requireNonNull(collectionFactory, "collectionFactory is null");
        return this.<Map<K, Collection<V>>>collect(mapSupplier, Functions.toMultimapKeyValueSelector(keySelector, valueSelector, collectionFactory)).lastOrError();
    }

    /**

     * Collects all upstream items into a {@link List}, sorts it with the natural ordering
     * and emits that list as the success value of the returned {@code Single}.
     * @return the new {@code Single} instance
     * @see #toSortedList(Comparator)
     * @see #toSortedList(int)
     * @see #toSortedList(Comparator, int)
     */
    @CheckReturnValue
    @NonNull
    default Single<List<T>> toSortedList() {
        return toSortedList(Functions.naturalComparator());
    }

    /**
     * Collects all upstream items into a {@link List}, sorts it with the given comparator
     * and emits that list as the success value of the returned {@code Single}.
     * @param comparator the comparator that compares two upstream items during the sort
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code comparator} is {@code null}
     * @see #toSortedList()
     * @see #toSortedList(int)
     * @see #toSortedList(Comparator, int)
     */
    @CheckReturnValue
    @NonNull
    default Single<List<T>> toSortedList(@NonNull Comparator<? super T> comparator) {
        Objects.requireNonNull(comparator, "comparator is null");
        return this.<List<T>>collect(ArrayList::new, List::add).lastOrError().map(Functions.listSorter(comparator));
    }

    /**
     * Collects all upstream items into a {@link List}, sorts it with the given comparator
     * and emits that list as the success value of the returned {@code Single}.
     * @param comparator the comparator that compares two upstream items during the sort
     * @param capacityHint the initial capacity hint for the {@code List}
     * @return the new {@code Single} instance
     * @throws NullPointerException if {@code comparator} is {@code null}
     * @throws IllegalArgumentException if {@code capacityHint} is non-positive
     * @see #toSortedList()
     * @see #toSortedList(Comparator)
     * @see #toSortedList(int)
     */
    @CheckReturnValue
    @NonNull
    default Single<List<T>> toSortedList(@NonNull Comparator<? super T> comparator, int capacityHint) {
        Objects.requireNonNull(comparator, "comparator is null");
        ObjectHelper.verifyPositive(capacityHint, "capacityHint");
        return this.<List<T>>collect(Functions.createArrayList(capacityHint), List::add).lastOrError().map(Functions.listSorter(comparator));
    }

    /**
     * Collects all upstream items into a {@link List}, sorts it with the natural ordering
     * and emits that list as the success value of the returned {@code Single}.
     * @param capacityHint the initial capacity hint for the {@code List}
     * @return the new {@code Single} instance
     * @throws IllegalArgumentException if {@code capacityHint} is non-positive
     * @see #toSortedList()
     * @see #toSortedList(Comparator)
     * @see #toSortedList(Comparator, int)
     */
    @CheckReturnValue
    @NonNull
    default Single<List<T>> toSortedList(int capacityHint) {
        return toSortedList(Functions.naturalComparator(), capacityHint);
    }

    /**
     * Transforms the upstream sequence into zero or more elements for the downstream.
     * @param <R> the result element type
     * @param transformer the interface to implement the transforming logic
     * @return the new {@code Streamable} instance
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull R> Streamable<R> transform(@NonNull VirtualTransformer<T, R> transformer) {
        return transform(transformer, Executors.newVirtualThreadPerTaskExecutor());
    }

    /**
     * Transforms the upstream sequence into zero or more elements for the downstream.
     * @param <R> the result element type
     * @param transformer the interface to implement the transforming logic
     * @param executor where to run the transform and blocking operations
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code transformer} or {@code executor} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull R> Streamable<R> transform(@NonNull VirtualTransformer<T, R> transformer,
            @NonNull ExecutorService executor) {
        Objects.requireNonNull(transformer, "transformer is null");
        Objects.requireNonNull(executor, "executor is null");
        var me = this;
        return create(emitter -> me.forEach((item, stopper) -> {
            // System.out.println("item " + item);
            transformer.transform(item, emitter, stopper);
        }, emitter.canceller(), executor)
        .await(), executor);
    }

    /**
     * Replaces the {@link StreamerCancellation} instance of the downstream travelling through
     * this operator with the provided instance to allow external cancellation.
     * @param cancellation the new {@code StreamerCancellation} to use
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code cancellation} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> withCancellation(StreamerCancellation cancellation) {
        Objects.requireNonNull(cancellation, "cancellation is null");
        return withCancellation(_ -> cancellation);
    }

    /**
     * Replaces the {@link StreamerCancellation} instance of the downstream travelling through
     * this operator with the instance returned by the {@code onStream} callback to allow external,
     * possibly dependent cancellation.
     * @param onStream the function called with the downstream {@code StreamerCancellation} and expected
     *                 to return a {@code StreamerCancellation} to pass it to the upstream source
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code onStream} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default Streamable<T> withCancellation(Function<? super StreamerCancellation, ? extends StreamerCancellation> onStream) {
        Objects.requireNonNull(onStream, "onStream is null");
        return RxJavaPlugins.onAssembly(new StreamableWithCancellation<>(this, onStream));
    }

    /**
     * Combines each item of the current {@code Streamable} sequence with the latest item of
     * the {@code other} sequence via the {@code combiner}: a result item is signaled only
     * when the current sequence produces an item (and not when the {@code other} produces
     * one, unlike {@link #combineLatest(Streamable, Streamable, BiFunction)}).
     * <p>
     * The {@code other} sequence is consumed ahead of the downstream pulls without any bound
     * and is started before the current sequence, so a synchronous {@code other} is consumed
     * completely before the first item of the current sequence is combined and only its
     * latest item takes part. The current sequence is consumed ahead of the downstream pulls,
     * up to the default buffer size of un-pulled items: one downstream pull delivers the item
     * the {@code combiner} returned for one item of the current sequence and the latest item
     * of the {@code other} at the moment that item arrived. Items of the current sequence that
     * arrive before the {@code other} produced its first item are skipped.
     * <p>
     * If the {@code other} completes after producing an item, its latest item keeps taking
     * part until the current sequence completes; if it completes without producing an item,
     * the resulting sequence completes right away. If any source or the {@code combiner}
     * fails, the resulting sequence fails; the completion of the current sequence completes it.
     * @param <U> the element type of the other sequence
     * @param <R> the result value type
     * @param other the other {@code Streamable} to combine the latest item of
     * @param combiner the function receiving one item of the current sequence and the latest
     *                 item of the other sequence and returning the item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} or {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <U, R> Streamable<R> withLatestFrom(@NonNull Streamable<? extends U> other,
            @NonNull BiFunction<? super T, ? super U, ? extends R> combiner) {
        Objects.requireNonNull(other, "other is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return withLatestFrom(List.of(other), StreamableWithLatestFrom.combiner2(combiner));
    }

    /**
     * Combines each item of the current {@code Streamable} sequence with the latest item of
     * each of the {@code source1} and {@code source2} sequences via the {@code combiner}: a
     * result item is signaled only when the current sequence produces an item (and not when
     * any of the other sequences does, unlike {@link #combineLatest(Streamable, Streamable, BiFunction)}).
     * <p>
     * The other sequences are consumed ahead of the downstream pulls without any bound and
     * are started before the current sequence, so a synchronous other sequence is consumed
     * completely before the first item of the current sequence is combined and only its
     * latest item takes part. The current sequence is consumed ahead of the downstream pulls,
     * up to the default buffer size of un-pulled items: one downstream pull delivers the item
     * the {@code combiner} returned for one item of the current sequence and the latest item
     * of each other sequence at the moment that item arrived. Items of the current sequence
     * that arrive before every other sequence produced an item are skipped.
     * <p>
     * If an other sequence completes after producing an item, its latest item keeps taking
     * part until the current sequence completes; if it completes without producing an item,
     * the resulting sequence completes right away. If any source or the {@code combiner}
     * fails, the resulting sequence fails; the completion of the current sequence completes it.
     * @param <T1> the element type of the first other sequence
     * @param <T2> the element type of the second other sequence
     * @param <R> the result value type
     * @param source1 the first other {@code Streamable} to combine the latest item of
     * @param source2 the second other {@code Streamable} to combine the latest item of
     * @param combiner the function receiving one item of the current sequence and the latest
     *                 item of each other sequence and returning the item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2} or {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <T1, T2, R> Streamable<R> withLatestFrom(@NonNull Streamable<T1> source1, @NonNull Streamable<T2> source2,
            @NonNull Function3<? super T, ? super T1, ? super T2, ? extends R> combiner) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return withLatestFrom(List.of(source1, source2), StreamableWithLatestFrom.combiner3(combiner));
    }

    /**
     * Combines each item of the current {@code Streamable} sequence with the latest item of
     * each of the {@code source1}, {@code source2} and {@code source3} sequences via the
     * {@code combiner}: a result item is signaled only when the current sequence produces an
     * item (and not when any of the other sequences does, unlike
     * {@link #combineLatest(Streamable, Streamable, BiFunction)}).
     * <p>
     * The other sequences are consumed ahead of the downstream pulls without any bound and
     * are started before the current sequence, so a synchronous other sequence is consumed
     * completely before the first item of the current sequence is combined and only its
     * latest item takes part. The current sequence is consumed ahead of the downstream pulls,
     * up to the default buffer size of un-pulled items: one downstream pull delivers the item
     * the {@code combiner} returned for one item of the current sequence and the latest item
     * of each other sequence at the moment that item arrived. Items of the current sequence
     * that arrive before every other sequence produced an item are skipped.
     * <p>
     * If an other sequence completes after producing an item, its latest item keeps taking
     * part until the current sequence completes; if it completes without producing an item,
     * the resulting sequence completes right away. If any source or the {@code combiner}
     * fails, the resulting sequence fails; the completion of the current sequence completes it.
     * @param <T1> the element type of the first other sequence
     * @param <T2> the element type of the second other sequence
     * @param <T3> the element type of the third other sequence
     * @param <R> the result value type
     * @param source1 the first other {@code Streamable} to combine the latest item of
     * @param source2 the second other {@code Streamable} to combine the latest item of
     * @param source3 the third other {@code Streamable} to combine the latest item of
     * @param combiner the function receiving one item of the current sequence and the latest
     *                 item of each other sequence and returning the item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3} or
     *                              {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <T1, T2, T3, R> Streamable<R> withLatestFrom(@NonNull Streamable<T1> source1, @NonNull Streamable<T2> source2,
            @NonNull Streamable<T3> source3,
            @NonNull Function4<? super T, ? super T1, ? super T2, ? super T3, ? extends R> combiner) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return withLatestFrom(List.of(source1, source2, source3), StreamableWithLatestFrom.combiner4(combiner));
    }

    /**
     * Combines each item of the current {@code Streamable} sequence with the latest item of
     * each of the {@code source1}, {@code source2}, {@code source3} and {@code source4}
     * sequences via the {@code combiner}: a result item is signaled only when the current
     * sequence produces an item (and not when any of the other sequences does, unlike
     * {@link #combineLatest(Streamable, Streamable, BiFunction)}).
     * <p>
     * The other sequences are consumed ahead of the downstream pulls without any bound and
     * are started before the current sequence, so a synchronous other sequence is consumed
     * completely before the first item of the current sequence is combined and only its
     * latest item takes part. The current sequence is consumed ahead of the downstream pulls,
     * up to the default buffer size of un-pulled items: one downstream pull delivers the item
     * the {@code combiner} returned for one item of the current sequence and the latest item
     * of each other sequence at the moment that item arrived. Items of the current sequence
     * that arrive before every other sequence produced an item are skipped.
     * <p>
     * If an other sequence completes after producing an item, its latest item keeps taking
     * part until the current sequence completes; if it completes without producing an item,
     * the resulting sequence completes right away. If any source or the {@code combiner}
     * fails, the resulting sequence fails; the completion of the current sequence completes it.
     * @param <T1> the element type of the first other sequence
     * @param <T2> the element type of the second other sequence
     * @param <T3> the element type of the third other sequence
     * @param <T4> the element type of the fourth other sequence
     * @param <R> the result value type
     * @param source1 the first other {@code Streamable} to combine the latest item of
     * @param source2 the second other {@code Streamable} to combine the latest item of
     * @param source3 the third other {@code Streamable} to combine the latest item of
     * @param source4 the fourth other {@code Streamable} to combine the latest item of
     * @param combiner the function receiving one item of the current sequence and the latest
     *                 item of each other sequence and returning the item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code source1}, {@code source2}, {@code source3},
     *                              {@code source4} or {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <T1, T2, T3, T4, R> Streamable<R> withLatestFrom(@NonNull Streamable<T1> source1, @NonNull Streamable<T2> source2,
            @NonNull Streamable<T3> source3, @NonNull Streamable<T4> source4,
            @NonNull Function5<? super T, ? super T1, ? super T2, ? super T3, ? super T4, ? extends R> combiner) {
        Objects.requireNonNull(source1, "source1 is null");
        Objects.requireNonNull(source2, "source2 is null");
        Objects.requireNonNull(source3, "source3 is null");
        Objects.requireNonNull(source4, "source4 is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return withLatestFrom(List.of(source1, source2, source3, source4), StreamableWithLatestFrom.combiner5(combiner));
    }

    /**
     * Combines each item of the current {@code Streamable} sequence with the latest item of
     * each of the given {@code Streamable} sequences via the {@code combiner}: a result item
     * is signaled only when the current sequence produces an item (and not when any of the
     * other sequences does, unlike {@link #combineLatest(Streamable, Streamable, BiFunction)}).
     * <p>
     * The other sequences are consumed ahead of the downstream pulls without any bound and
     * are started before the current sequence in the array order, so a synchronous other
     * sequence is consumed completely before the first item of the current sequence is
     * combined and only its latest item takes part. The current sequence is consumed ahead of
     * the downstream pulls, up to the default buffer size of un-pulled items: one downstream
     * pull delivers the item the {@code combiner} returned for one item of the current
     * sequence and the latest item of each other sequence at the moment that item arrived.
     * Items of the current sequence that arrive before every other sequence produced an item
     * are skipped.
     * <p>
     * If an other sequence completes after producing an item, its latest item keeps taking
     * part until the current sequence completes; if it completes without producing an item,
     * the resulting sequence completes right away. If any source or the {@code combiner}
     * fails, the resulting sequence fails; the completion of the current sequence completes it.
     * <p>
     * The {@code combiner} receives an array holding the item of the current sequence first,
     * followed by the latest item of each other sequence in the array order. An empty
     * {@code others} array combines every item of the current sequence with an array that
     * holds that item alone. A {@code null} array element fails the sequence with a
     * {@link NullPointerException} indicating the index of the element.
     * @param <R> the result value type
     * @param others the array of the other {@code Streamable}s to combine the latest items of
     * @param combiner the function receiving the array of the current item and the latest item
     *                 of each other sequence and returning the item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code others} or {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> withLatestFrom(@NonNull Streamable<?>[] others, @NonNull Function<? super Object[], R> combiner) {
        Objects.requireNonNull(others, "others is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return RxJavaPlugins.onAssembly(new StreamableWithLatestFrom<>(this, Arrays.asList(others), combiner,
                StandardBufferedConfig.DEFAULT.bufferSize()));
    }

    /**
     * Combines each item of the current {@code Streamable} sequence with the latest item of
     * each of the given {@code Streamable} sequences via the {@code combiner}: a result item
     * is signaled only when the current sequence produces an item (and not when any of the
     * other sequences does, unlike {@link #combineLatest(Streamable, Streamable, BiFunction)}).
     * <p>
     * The other sequences are consumed ahead of the downstream pulls without any bound and
     * are started before the current sequence in the {@code others} order, so a synchronous
     * other sequence is consumed completely before the first item of the current sequence is
     * combined and only its latest item takes part. The current sequence is consumed ahead of
     * the downstream pulls, up to the default buffer size of un-pulled items: one downstream
     * pull delivers the item the {@code combiner} returned for one item of the current
     * sequence and the latest item of each other sequence at the moment that item arrived.
     * Items of the current sequence that arrive before every other sequence produced an item
     * are skipped.
     * <p>
     * If an other sequence completes after producing an item, its latest item keeps taking
     * part until the current sequence completes; if it completes without producing an item,
     * the resulting sequence completes right away. If any source or the {@code combiner}
     * fails, the resulting sequence fails; the completion of the current sequence completes it.
     * <p>
     * The {@code combiner} receives an array holding the item of the current sequence first,
     * followed by the latest item of each other sequence in the {@code others} order. An empty
     * {@code others} sequence combines every item of the current sequence with an array that
     * holds that item alone. A {@code null} element fails the sequence with a
     * {@link NullPointerException} indicating the index of the element.
     * @param <R> the result value type
     * @param others the {@link Iterable} sequence of the other {@code Streamable}s to combine
     *               the latest items of
     * @param combiner the function receiving the array of the current item and the latest item
     *                 of each other sequence and returning the item to signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code others} or {@code combiner} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <R> Streamable<R> withLatestFrom(@NonNull Iterable<? extends Streamable<?>> others, @NonNull Function<? super Object[], R> combiner) {
        Objects.requireNonNull(others, "others is null");
        Objects.requireNonNull(combiner, "combiner is null");
        return RxJavaPlugins.onAssembly(new StreamableWithLatestFrom<>(this, others, combiner,
                StandardBufferedConfig.DEFAULT.bufferSize()));
    }

    /**
     * Collects the upstream items into consecutive windows of the given size and relays those
     * windows one by one; a final, possibly smaller window is relayed when the upstream completes
     * with items left over, and an empty upstream results in an empty sequence.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * <p>
     * A {@code count} above {@link Integer#MAX_VALUE} is limited to {@code Integer#MAX_VALUE}.
     * @param count the maximum number of upstream items per window
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    default Streamable<Streamable<T>> window(long count) {
        return buffer((int) Math.min(count, Integer.MAX_VALUE)).map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into windows of at most {@code count} items each, starting a new
     * window every {@code skip} items and relaying those windows one by one; windows still open when
     * the upstream completes are relayed as well, and an empty upstream results in an empty sequence.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * <p>
     * A {@code count} or {@code skip} above {@link Integer#MAX_VALUE} is limited to
     * {@code Integer#MAX_VALUE}.
     * @param count the maximum number of upstream items per window
     * @param skip the number of upstream items between the start of consecutive windows
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count} or {@code skip} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    default Streamable<Streamable<T>> window(long count, long skip) {
        return buffer((int) Math.min(count, Integer.MAX_VALUE), (int) Math.min(skip, Integer.MAX_VALUE))
                .map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into windows of at most {@code count} items each, starting a new
     * window every {@code skip} items and relaying those windows one by one; windows still open when
     * the upstream completes are relayed as well, and an empty upstream results in an empty sequence.
     * <p>
     * The {@code bufferSize} is the initial capacity of the list each window is collected into, a
     * sizing hint only that does not limit the number of items a window can hold.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param count the maximum number of upstream items per window
     * @param skip the number of upstream items between the start of consecutive windows
     * @param bufferSize the initial capacity of the list each window is collected into
     * @return the new {@code Streamable} instance
     * @throws IllegalArgumentException if {@code count}, {@code skip} or {@code bufferSize} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    default Streamable<Streamable<T>> window(long count, long skip, int bufferSize) {
        if (bufferSize <= 0) {
            throw new IllegalArgumentException("bufferSize > 0 required but it was " + bufferSize);
        }
        return buffer((int) Math.min(count, Integer.MAX_VALUE), (int) Math.min(skip, Integer.MAX_VALUE),
                () -> new ArrayList<>(bufferSize))
                .map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into non-overlapping windows, each relayed when the
     * {@code boundaryIndicator} {@code Streamable} indicates it; completion of either the
     * upstream or the boundary indicator relays the latest window before completing, and if
     * either of them fails, the failure is propagated immediately.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param <B> the boundary value type (ignored)
     * @param boundaryIndicator the boundary {@code Streamable}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code boundaryIndicator} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull B> Streamable<Streamable<T>> window(@NonNull Streamable<B> boundaryIndicator) {
        return buffer(boundaryIndicator).map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into non-overlapping windows, each relayed when the
     * {@code boundaryIndicator} {@code Streamable} indicates it; completion of either the
     * upstream or the boundary indicator relays the latest window before completing, and if
     * either of them fails, the failure is propagated immediately.
     * <p>
     * The {@code bufferSize} is the initial capacity of the list a window is collected into, a
     * sizing hint only that does not limit the number of items a window can hold.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param <B> the boundary value type (ignored)
     * @param boundaryIndicator the boundary {@code Streamable}
     * @param bufferSize the initial capacity of the list each window is collected into
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code boundaryIndicator} is {@code null}
     * @throws IllegalArgumentException if {@code bufferSize} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull B> Streamable<Streamable<T>> window(@NonNull Streamable<B> boundaryIndicator, int bufferSize) {
        return buffer(boundaryIndicator, bufferSize).map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into windows whose lifetimes are driven by an opening
     * indicator and per-opening closing indicators: each emission of the {@code openingIndicator}
     * starts a new window that is relayed when the {@code Streamable} returned by the
     * {@code closingIndicator} for that opening token emits its first item or completes;
     * the upstream completion flushes all open windows before completing, and if any of the
     * involved sequences fail, the failure is propagated immediately.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param <U> the opening indicator value type
     * @param <V> the closing indicator value type (ignored)
     * @param openingIndicator the {@code Streamable} whose emissions open new windows
     * @param closingIndicator the function mapping an opening token to the closing indicator {@code Streamable}
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code openingIndicator} or {@code closingIndicator} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull U, @NonNull V> Streamable<Streamable<T>> window(
            @NonNull Streamable<? extends U> openingIndicator,
            @NonNull Function<? super U, ? extends Streamable<? extends V>> closingIndicator) {
        return buffer(openingIndicator, closingIndicator).map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into windows whose lifetimes are driven by an opening
     * indicator and per-opening closing indicators: each emission of the {@code openingIndicator}
     * starts a new window that is relayed when the {@code Streamable} returned by the
     * {@code closingIndicator} for that opening token emits its first item or completes;
     * the upstream completion flushes all open windows before completing, and if any of the
     * involved sequences fail, the failure is propagated immediately.
     * <p>
     * The {@code bufferSize} is the initial capacity of the list each window is collected into, a
     * sizing hint only that does not limit the number of items a window can hold.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param <U> the opening indicator value type
     * @param <V> the closing indicator value type (ignored)
     * @param openingIndicator the {@code Streamable} whose emissions open new windows
     * @param closingIndicator the function mapping an opening token to the closing indicator {@code Streamable}
     * @param bufferSize the initial capacity of the list each window is collected into
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code openingIndicator} or {@code closingIndicator} is {@code null}
     * @throws IllegalArgumentException if {@code bufferSize} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull U, @NonNull V> Streamable<Streamable<T>> window(
            @NonNull Streamable<? extends U> openingIndicator,
            @NonNull Function<? super U, ? extends Streamable<? extends V>> closingIndicator,
            int bufferSize) {
        if (bufferSize <= 0) {
            throw new IllegalArgumentException("bufferSize > 0 required but it was " + bufferSize);
        }
        return buffer(openingIndicator, closingIndicator, () -> new ArrayList<>(bufferSize))
                .map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into non-overlapping windows, each relayed after the
     * {@code timespan} elapses; the upstream completion relays the latest window before
     * completing, and if the upstream fails, the failure is propagated immediately.
     * <p>
     * This version of {@code window} operates by default on the {@code computation} {@link Scheduler}.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param timespan the period of time each window collects upstream items before it is relayed
     *                 and replaced with a new window
     * @param unit the unit of time that applies to the {@code timespan} argument
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    default Streamable<Streamable<T>> window(long timespan, @NonNull TimeUnit unit) {
        return buffer(timespan, unit).map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into non-overlapping windows, each relayed after the
     * {@code timespan} elapses; the upstream completion relays the latest window before
     * completing, and if the upstream fails, the failure is propagated immediately.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param timespan the period of time each window collects upstream items before it is relayed
     *                 and replaced with a new window
     * @param unit the unit of time that applies to the {@code timespan} argument
     * @param scheduler the {@code Scheduler} to use when relaying and replacing the windows
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    default Streamable<Streamable<T>> window(long timespan, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        return buffer(timespan, unit, scheduler).map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into overlapping windows: a new window is started every
     * {@code timeskip} and each window is relayed once it has been collecting for {@code timespan};
     * the upstream completion relays all still-open windows before completing, and if the upstream
     * fails, the failure is propagated immediately.
     * <p>
     * This version of {@code window} operates by default on the {@code computation} {@link Scheduler}.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param timespan the period of time each window collects upstream items before it is relayed
     * @param timeskip the interval at which a new window is started
     * @param unit the unit of time that applies to the {@code timespan} and {@code timeskip} arguments
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    default Streamable<Streamable<T>> window(long timespan, long timeskip, @NonNull TimeUnit unit) {
        return buffer(timespan, timeskip, unit).map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into overlapping windows: a new window is started every
     * {@code timeskip} and each window is relayed once it has been collecting for {@code timespan};
     * the upstream completion relays all still-open windows before completing, and if the upstream
     * fails, the failure is propagated immediately.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param timespan the period of time each window collects upstream items before it is relayed
     * @param timeskip the interval at which a new window is started
     * @param unit the unit of time that applies to the {@code timespan} and {@code timeskip} arguments
     * @param scheduler the {@code Scheduler} to use when starting and relaying the windows
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    default Streamable<Streamable<T>> window(long timespan, long timeskip, @NonNull TimeUnit unit, @NonNull Scheduler scheduler) {
        return buffer(timespan, timeskip, unit, scheduler).map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into overlapping windows: a new window is started every
     * {@code timeskip} and each window is relayed once it has been collecting for {@code timespan};
     * the upstream completion relays all still-open windows before completing, and if the upstream
     * fails, the failure is propagated immediately.
     * <p>
     * The {@code bufferSize} is the initial capacity of the list each window is collected into, a
     * sizing hint only that does not limit the number of items a window can hold.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param timespan the period of time each window collects upstream items before it is relayed
     * @param timeskip the interval at which a new window is started
     * @param unit the unit of time that applies to the {@code timespan} and {@code timeskip} arguments
     * @param scheduler the {@code Scheduler} to use when starting and relaying the windows
     * @param bufferSize the initial capacity of the list each window is collected into
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code bufferSize} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    default Streamable<Streamable<T>> window(long timespan, long timeskip, @NonNull TimeUnit unit,
            @NonNull Scheduler scheduler, int bufferSize) {
        if (bufferSize <= 0) {
            throw new IllegalArgumentException("bufferSize > 0 required but it was " + bufferSize);
        }
        return buffer(timespan, timeskip, unit, scheduler, () -> new ArrayList<>(bufferSize))
                .map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into non-overlapping windows, each relayed after the
     * {@code timespan} elapses or when a window reaches {@code count} items, whichever
     * happens first; the upstream completion relays the latest window before completing,
     * and if the upstream fails, the failure is propagated immediately.
     * <p>
     * This version of {@code window} operates by default on the {@code computation} {@link Scheduler}.
     * <p>
     * A {@code count} above {@link Integer#MAX_VALUE} is limited to {@code Integer#MAX_VALUE}.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param timespan the period of time each window collects upstream items before it is relayed
     *                 and replaced with a new window
     * @param unit the unit of time that applies to the {@code timespan} argument
     * @param count the maximum size of each window before it is relayed and a new one is started
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @throws IllegalArgumentException if {@code count} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    default Streamable<Streamable<T>> window(long timespan, @NonNull TimeUnit unit, long count) {
        return buffer(timespan, unit, (int) Math.min(count, Integer.MAX_VALUE)).map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into non-overlapping windows, each relayed after the
     * {@code timespan} elapses or when a window reaches {@code count} items, whichever
     * happens first; the upstream completion relays the latest window before completing,
     * and if the upstream fails, the failure is propagated immediately.
     * <p>
     * A {@code count} above {@link Integer#MAX_VALUE} is limited to {@code Integer#MAX_VALUE}.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param timespan the period of time each window collects upstream items before it is relayed
     *                 and replaced with a new window
     * @param unit the unit of time that applies to the {@code timespan} argument
     * @param scheduler the {@code Scheduler} to use when relaying and replacing the windows
     * @param count the maximum size of each window before it is relayed and a new one is started
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code count} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    default Streamable<Streamable<T>> window(long timespan, @NonNull TimeUnit unit, @NonNull Scheduler scheduler, long count) {
        return buffer(timespan, unit, scheduler, (int) Math.min(count, Integer.MAX_VALUE)).map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into non-overlapping windows, each relayed after the
     * {@code timespan} elapses or when a window reaches {@code count} items, whichever
     * happens first; the upstream completion relays the latest window before completing,
     * and if the upstream fails, the failure is propagated immediately. If {@code restart}
     * is {@code true}, reaching {@code count} items also restarts the time window, otherwise
     * the timer keeps its original schedule.
     * <p>
     * This version of {@code window} operates by default on the {@code computation} {@link Scheduler}.
     * <p>
     * A {@code count} above {@link Integer#MAX_VALUE} is limited to {@code Integer#MAX_VALUE}.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param timespan the period of time each window collects upstream items before it is relayed
     *                 and replaced with a new window
     * @param unit the unit of time that applies to the {@code timespan} argument
     * @param count the maximum size of each window before it is relayed and a new one is started
     * @param restart if {@code true}, the time window is restarted when the maximum size of the
     *                current window is reached
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} is {@code null}
     * @throws IllegalArgumentException if {@code count} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.COMPUTATION)
    default Streamable<Streamable<T>> window(long timespan, @NonNull TimeUnit unit, long count, boolean restart) {
        return buffer(timespan, unit, Schedulers.computation(), (int) Math.min(count, Integer.MAX_VALUE),
                ArrayListSupplier.asSupplier(), restart).map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into non-overlapping windows, each relayed after the
     * {@code timespan} elapses or when a window reaches {@code count} items, whichever
     * happens first; the upstream completion relays the latest window before completing,
     * and if the upstream fails, the failure is propagated immediately. If {@code restart}
     * is {@code true}, reaching {@code count} items also restarts the time window, otherwise
     * the timer keeps its original schedule.
     * <p>
     * A {@code count} above {@link Integer#MAX_VALUE} is limited to {@code Integer#MAX_VALUE}.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param timespan the period of time each window collects upstream items before it is relayed
     *                 and replaced with a new window
     * @param unit the unit of time that applies to the {@code timespan} argument
     * @param scheduler the {@code Scheduler} to use when relaying and replacing the windows
     * @param count the maximum size of each window before it is relayed and a new one is started
     * @param restart if {@code true}, the time window is restarted when the maximum size of the
     *                current window is reached
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code count} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    default Streamable<Streamable<T>> window(long timespan, @NonNull TimeUnit unit, @NonNull Scheduler scheduler,
            long count, boolean restart) {
        return buffer(timespan, unit, scheduler, (int) Math.min(count, Integer.MAX_VALUE),
                ArrayListSupplier.asSupplier(), restart).map(Streamable::fromIterable);
    }

    /**
     * Collects the upstream items into non-overlapping windows, each relayed after the
     * {@code timespan} elapses or when a window reaches {@code count} items, whichever
     * happens first; the upstream completion relays the latest window before completing,
     * and if the upstream fails, the failure is propagated immediately. If {@code restart}
     * is {@code true}, reaching {@code count} items also restarts the time window, otherwise
     * the timer keeps its original schedule.
     * <p>
     * A {@code count} above {@link Integer#MAX_VALUE} is limited to {@code Integer#MAX_VALUE}.
     * <p>
     * The {@code bufferSize} is the initial capacity of the list each window is collected into, a
     * sizing hint only that does not limit the number of items a window can hold.
     * <p>
     * Unlike {@code Flowable.window()}, which hands out live windows receiving the upstream items
     * as they arrive, this operator hands out resolved windows: one pull of the resulting sequence
     * collects one window completely and only then receives it, as a {@code Streamable} over the
     * already collected items that can be consumed independently of the source and more than once.
     * @param timespan the period of time each window collects upstream items before it is relayed
     *                 and replaced with a new window
     * @param unit the unit of time that applies to the {@code timespan} argument
     * @param scheduler the {@code Scheduler} to use when relaying and replacing the windows
     * @param count the maximum size of each window before it is relayed and a new one is started
     * @param restart if {@code true}, the time window is restarted when the maximum size of the
     *                current window is reached
     * @param bufferSize the initial capacity of the list each window is collected into
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code unit} or {@code scheduler} is {@code null}
     * @throws IllegalArgumentException if {@code count} or {@code bufferSize} is zero or negative
     */
    @CheckReturnValue
    @NonNull
    @SchedulerSupport(SchedulerSupport.CUSTOM)
    default Streamable<Streamable<T>> window(long timespan, @NonNull TimeUnit unit, @NonNull Scheduler scheduler,
            long count, boolean restart, int bufferSize) {
        if (bufferSize <= 0) {
            throw new IllegalArgumentException("bufferSize > 0 required but it was " + bufferSize);
        }
        return buffer(timespan, unit, scheduler, (int) Math.min(count, Integer.MAX_VALUE),
                () -> new ArrayList<>(bufferSize), restart).map(Streamable::fromIterable);
    }

    /**
     * Zips the items of the current {@code Streamable} sequence with the items of the given
     * {@code Iterable} sequence together: the {@code n}-th result item is produced by applying
     * the {@code zipper} to the {@code n}-th item of each sequence, and the shorter sequence
     * determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to the default buffer size of items per
     * source. If a source completed and its buffered items ran out, the sequence terminates,
     * discarding the still buffered items of the other source.
     * @param <U> the element type of the other sequence
     * @param <R> the result value type
     * @param other the {@code Iterable} sequence to zip with
     * @param zipper the function receiving one item from each sequence and returning the item to
     *               signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} or {@code zipper} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <U, R> Streamable<R> zipWith(@NonNull Iterable<U> other,
            @NonNull BiFunction<? super T, ? super U, ? extends R> zipper) {
        Objects.requireNonNull(other, "other is null");
        Objects.requireNonNull(zipper, "zipper is null");
        return zip(this, Streamable.fromIterable(other), zipper);
    }

    /**
     * Zips the items of the current {@code Streamable} sequence with the items of the given
     * {@code Streamable} sequence together: the {@code n}-th result item is produced by applying
     * the {@code zipper} to the {@code n}-th item of each source, and the shorter source
     * determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to the default buffer size of items per
     * source. If a source completed and its buffered items ran out, the sequence terminates,
     * discarding the still buffered items of the other source.
     * @param <U> the element type of the other sequence
     * @param <R> the result value type
     * @param other the other {@code Streamable} to zip with
     * @param zipper the function receiving one item from each source and returning the item to
     *               signal downstream
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other} or {@code zipper} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <U, R> Streamable<R> zipWith(@NonNull Streamable<? extends U> other,
            @NonNull BiFunction<? super T, ? super U, ? extends R> zipper) {
        Objects.requireNonNull(other, "other is null");
        Objects.requireNonNull(zipper, "zipper is null");
        return zip(this, other, zipper);
    }

    /**
     * Zips the items of the current {@code Streamable} sequence with the items of the given
     * {@code Streamable} sequence together: the {@code n}-th result item is produced by applying
     * the {@code zipper} to the {@code n}-th item of each source, and the shorter source
     * determines the length of the result sequence.
     * <p>
     * Each source is consumed ahead of the row pulls, up to
     * {@link StandardBufferedConfig#bufferSize() config.bufferSize()} items per source. If a
     * source completed and its buffered items ran out, the sequence terminates, discarding the
     * still buffered items of the other source. The
     * {@link StandardBufferedConfig#errorMode() config.errorMode()} governs error handling:
     * {@code IMMEDIATE} terminates at the failure, {@code END} and {@code BOUNDARY} keep zipping
     * the items buffered by the failing source and relay the error when the sequence would
     * otherwise complete.
     * @param <U> the element type of the other sequence
     * @param <R> the result value type
     * @param other the other {@code Streamable} to zip with
     * @param zipper the function receiving one item from each source and returning the item to
     *               signal downstream
     * @param config the configuration record for this operator
     * @return the new {@code Streamable} instance
     * @throws NullPointerException if {@code other}, {@code zipper} or {@code config} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <U, R> Streamable<R> zipWith(@NonNull Streamable<? extends U> other,
            @NonNull BiFunction<? super T, ? super U, ? extends R> zipper,
            @NonNull StandardBufferedConfig config) {
        Objects.requireNonNull(other, "other is null");
        Objects.requireNonNull(zipper, "zipper is null");
        Objects.requireNonNull(config, "config is null");
        return zip(this, other, zipper, config);
    }

    // oooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooo
    // Consumption methods and outgoing converters
    // oooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooo

    /**
     * Consumes elements from this {@code Streamable} via the provided executor service.
     * @param consumer the callback that gets the elements until completion
     * @return a Disposable that lets one cancel the sequence asynchronously.
     */
    @CheckReturnValue
    @NonNull
    default CompletionStageDisposable<Void> forEach(@NonNull Consumer<? super T> consumer) {
        CompositeDisposable canceller = new CompositeDisposable();
        return forEach(consumer, canceller, Executors.newVirtualThreadPerTaskExecutor());
    }

    /**
     * Consumes elements from this {@code Streamable} via the provided executor service.
     * @param consumer the callback that gets the elements until completion
     * @param canceller the container to trigger cancellation of the sequence
     * @return the {@code CompletionStage} that gets notified when the sequence ends
     */
    @CheckReturnValue
    @NonNull
    default CompletionStageDisposable<Void> forEach(@NonNull Consumer<? super T> consumer,
            @NonNull DisposableStreamerCancellation canceller) {
        return forEach(consumer, canceller, Executors.newVirtualThreadPerTaskExecutor());
    }

    /**
     * Consumes elements from this {@code Streamable} via the provided executor service.
     * @param consumer the callback that gets the elements until completion
     * @param executor the service that hosts the blocking waits.
     * @return a Disposable that lets one cancel the sequence asynchronously.
     */
    @CheckReturnValue
    @NonNull
    default CompletionStageDisposable<Void> forEach(@NonNull Consumer<? super T> consumer, @NonNull ExecutorService executor) {
        CompositeDisposable canceller = new CompositeDisposable();
        return forEach(consumer, canceller, executor);
    }

    /**
     * Consumes elements from this {@code Streamable} via the provided executor service.
     * @param consumer the callback that gets the elements until completion
     * @param canceller the container to trigger cancellation of the sequence
     * @param executor the service that hosts the blocking waits.
     * @return the new {@code CompletionStageDisposable} that gets notified when the sequence ends
     * @throws NullPointerException if {@code consumer} or {@code canceller} or {@code executor} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default CompletionStageDisposable<Void> forEach(@NonNull Consumer<? super T> consumer,
            @NonNull DisposableStreamerCancellation canceller, @NonNull ExecutorService executor) {
        Objects.requireNonNull(consumer, "consumer is null");
        Objects.requireNonNull(canceller, "canceller is null");
        Objects.requireNonNull(executor, "executor is null");
        return StreamableForEach.forEach(this, consumer, canceller, executor);
    }

    /**
     * Consumes elements from this {@code Streamable} via the provided executor service.
     * @param consumer the callback that gets the elements until completion
     * @param canceller the container to trigger cancellation of the sequence
     * @param executor the service that hosts the blocking waits.
     * @return the {@code CompletionStage} that gets notified when the sequence ends
     * @throws NullPointerException if {@code consumer} or {@code canceller} or {@code executor} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default CompletionStageDisposable<Void> forEach(
            @NonNull BiConsumer<? super T, ? super Disposable> consumer,
            @NonNull DisposableStreamerCancellation canceller,
            @NonNull ExecutorService executor) {
        Objects.requireNonNull(consumer, "consumer is null");
        Objects.requireNonNull(canceller, "canceller is null");
        Objects.requireNonNull(executor, "executor is null");
        return StreamableForEach.forEach(this, consumer, canceller, executor);
    }

    /**
     * Consumes elements from this {@code Streamable} until the given {@link Predicate} returns
     * {@code false} for an item or the sequence terminates.
     * <p>
     * The consumption happens on a virtual thread via the standard
     * {@link Executors#newVirtualThreadPerTaskExecutor()}, as {@link #forEach(Consumer)} does.
     * If the upstream fails, the returned {@code CompletionStageDisposable} completes
     * exceptionally, the same way {@link #forEach(Consumer)} does for the otherwise identical
     * consumption.
     * @param onNext the predicate that receives the items of this {@code Streamable} and indicates
     *               with {@code false} that the consumption should stop
     * @return the new {@code CompletionStageDisposable} that completes when the sequence ended or
     *         {@code onNext} returned {@code false} and lets one cancel the sequence asynchronously
     * @throws NullPointerException if {@code onNext} is {@code null}
     * @see #forEachWhile(Predicate, Consumer, Action)
     */
    @CheckReturnValue
    @NonNull
    default CompletionStageDisposable<Void> forEachWhile(@NonNull Predicate<? super T> onNext) {
        Objects.requireNonNull(onNext, "onNext is null");
        var canceller = new CompositeDisposable();
        return StreamableForEachWhile.forEachWhile(this, onNext, null, Functions.EMPTY_ACTION, canceller,
                Executors.newVirtualThreadPerTaskExecutor());
    }

    /**
     * Consumes elements from this {@code Streamable} until the given {@link Predicate} returns
     * {@code false} for an item or the sequence terminates, and provides a callback to handle
     * any error notification it issues.
     * <p>
     * The consumption happens on a virtual thread via the standard
     * {@link Executors#newVirtualThreadPerTaskExecutor()}. The upstream error (as well as a
     * crash of the {@code onNext} predicate) is routed to the {@code onError} callback and the
     * returned {@code CompletionStageDisposable} completes normally after it returned; a crash
     * of the {@code onError} callback itself completes the stage exceptionally.
     * @param onNext the predicate that receives the items of this {@code Streamable} and indicates
     *               with {@code false} that the consumption should stop
     * @param onError the callback that gets the upstream error or a crash from {@code onNext}
     * @return the new {@code CompletionStageDisposable} that completes when the sequence ends
     *         and lets one cancel the sequence asynchronously
     * @throws NullPointerException if {@code onNext} or {@code onError} is {@code null}
     * @see #forEachWhile(Predicate, Consumer, Action)
     */
    @CheckReturnValue
    @NonNull
    default CompletionStageDisposable<Void> forEachWhile(@NonNull Predicate<? super T> onNext,
            @NonNull Consumer<? super Throwable> onError) {
        return forEachWhile(onNext, onError, Functions.EMPTY_ACTION);
    }

    /**
     * Consumes elements from this {@code Streamable} until the given {@link Predicate} returns
     * {@code false} for an item or the sequence terminates, and provides callbacks to handle
     * any error or completion notification it issues.
     * <p>
     * The consumption happens on a virtual thread via the standard
     * {@link Executors#newVirtualThreadPerTaskExecutor()}. The upstream error (as well as a
     * crash of the {@code onNext} predicate) is routed to the {@code onError} callback and the
     * returned {@code CompletionStageDisposable} completes normally after it returned; the
     * {@code onComplete} action is invoked when the upstream completed or when {@code onNext}
     * returned {@code false}, and a crash of the {@code onError} or {@code onComplete} callback
     * itself completes the stage exceptionally. At most one of the terminal callbacks is invoked.
     * <p>
     * The item the {@code onNext} predicate returned {@code false} for was already pulled; the
     * upstream is not pulled any further and the stream is finished after it.
     * @param onNext the predicate that receives the items of this {@code Streamable} and indicates
     *               with {@code false} that the consumption should stop
     * @param onError the callback that gets the upstream error or a crash from {@code onNext}
     * @param onComplete the callback invoked when the sequence ends normally
     * @return the new {@code CompletionStageDisposable} that completes when the terminal callback
     *         returned and lets one cancel the sequence asynchronously
     * @throws NullPointerException if {@code onNext}, {@code onError} or {@code onComplete} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default CompletionStageDisposable<Void> forEachWhile(@NonNull Predicate<? super T> onNext,
            @NonNull Consumer<? super Throwable> onError, @NonNull Action onComplete) {
        Objects.requireNonNull(onNext, "onNext is null");
        Objects.requireNonNull(onError, "onError is null");
        Objects.requireNonNull(onComplete, "onComplete is null");
        var canceller = new CompositeDisposable();
        return StreamableForEachWhile.forEachWhile(this, onNext, onError, onComplete, canceller,
                Executors.newVirtualThreadPerTaskExecutor());
    }

    /**
     * Consume this {@code Streamable} via the given flow-reactive-streams subscriber.
     * @param subscriber the subscriber to consume with.
     * @param executor the service that hosts the blocking waits.
     */
    default void subscribe(@NonNull Flow.Subscriber<? super T> subscriber, @NonNull ExecutorService executor) {
        final Streamable<T> me = this;
        new FlowableVirtualCreateExecutor<T>(emitter -> {
            var cf = me.forEach(emitter::emit, emitter.canceller().derive(), executor);
            cf.await();
        }, executor, null, false)
        .subscribe(subscriber);
    }

    /**
     * Consume this {@code Streamable} via the given flow-reactive-streams subscriber
     * on a virtual thread backed executor service.
     * @param subscriber the subscriber to consume with.
     */
    default void subscribe(@NonNull Flow.Subscriber<? super T> subscriber) {
        subscribe(subscriber, Executors.newVirtualThreadPerTaskExecutor());
    }

    /**
     * Relays the events of the upstream into a {@link StreamSink} consumer
     * via the help of the standard {@link Executors#newVirtualThreadPerTaskExecutor()}
     *  as a mediator for pull-to-push.
     * @param consumer the consumer to relay events into
     * @return the stage that gets completed normally or with an exception when this
     *         {@code Streamable} terminates
     * @throws NullPointerException if {@code consumer} is {@code null}
     */
    @NonNull
    default CompletionStage<Void> subscribe(@NonNull StreamSink<? super T> consumer) {
        return subscribe(consumer, Executors.newVirtualThreadPerTaskExecutor());
    }

    /**
     * Relays the events of the upstream into a {@link StreamSink} consumer
     * via the help of the given {@link ExecutorService} as a mediator for pull-to-push.
     * @param consumer the consumer to relay events into
     * @param executor the {@link ExecutorService} to run the blocking consume and emissions
     * @return the stage that gets completed normally or with an exception when this
     *         {@code Streamable} terminates
     * @throws NullPointerException if {@code consumer} or {@code executor} is {@code null}
     */
    @NonNull
    default CompletionStage<Void> subscribe(@NonNull StreamSink<? super T> consumer, ExecutorService executor) {
        Objects.requireNonNull(consumer, "consumer is null");
        Objects.requireNonNull(executor, "executor is null");
        return StreamableForEach.forEach(this, consumer, executor);
    }

    /**
     * Subscribes to this {@code Streamable} and consumes it entirely, without handling
     * the items or the terminal signal in any way.
     * <p>
     * The consumption happens on a virtual thread via the standard
     * {@link Executors#newVirtualThreadPerTaskExecutor()}. If the upstream fails, the
     * returned {@code CompletionStageDisposable} completes exceptionally, the same way
     * {@link #forEach(Consumer)} does for the otherwise identical consumption.
     * @return the new {@code CompletionStageDisposable} that completes when the sequence ends
     *         and lets one cancel the sequence asynchronously
     * @see #subscribe(Consumer, Consumer, Action)
     */
    @CheckReturnValue
    @NonNull
    default CompletionStageDisposable<Void> subscribe() {
        return subscribe(_ -> { });
    }

    /**
     * Subscribes to this {@code Streamable} and provides a callback to handle the items it emits.
     * <p>
     * The consumption happens on a virtual thread via the standard
     * {@link Executors#newVirtualThreadPerTaskExecutor()}. If the upstream fails, the
     * returned {@code CompletionStageDisposable} completes exceptionally, the same way
     * {@link #forEach(Consumer)} does for the otherwise identical consumption.
     * @param onNext the callback that gets the items of this {@code Streamable} until it terminates
     * @return the new {@code CompletionStageDisposable} that completes when the sequence ends
     *         and lets one cancel the sequence asynchronously
     * @throws NullPointerException if {@code onNext} is {@code null}
     * @see #subscribe(Consumer, Consumer, Action)
     */
    @CheckReturnValue
    @NonNull
    default CompletionStageDisposable<Void> subscribe(@NonNull Consumer<? super T> onNext) {
        return forEach(onNext);
    }

    /**
     * Subscribes to this {@code Streamable} and provides callbacks to handle the items it emits
     * and any error notification it issues.
     * <p>
     * The consumption happens on a virtual thread via the standard
     * {@link Executors#newVirtualThreadPerTaskExecutor()}. The upstream error (as well as a
     * crash of the {@code onNext} callback) is routed to the {@code onError} callback and the
     * returned {@code CompletionStageDisposable} completes normally after it returned; a crash
     * of the {@code onError} callback itself completes the stage exceptionally.
     * @param onNext the callback that gets the items of this {@code Streamable} until it terminates
     * @param onError the callback that gets the upstream error or a crash from {@code onNext}
     * @return the new {@code CompletionStageDisposable} that completes when the sequence ends
     *         and lets one cancel the sequence asynchronously
     * @throws NullPointerException if {@code onNext} or {@code onError} is {@code null}
     * @see #subscribe(Consumer, Consumer, Action)
     */
    @CheckReturnValue
    @NonNull
    default CompletionStageDisposable<Void> subscribe(@NonNull Consumer<? super T> onNext,
            @NonNull Consumer<? super Throwable> onError) {
        return subscribe(onNext, onError, Functions.EMPTY_ACTION);
    }

    /**
     * Subscribes to this {@code Streamable} and provides callbacks to handle the items it emits
     * and any error or completion notification it issues.
     * <p>
     * The consumption happens on a virtual thread via the standard
     * {@link Executors#newVirtualThreadPerTaskExecutor()}. The upstream error (as well as a
     * crash of the {@code onNext} callback) is routed to the {@code onError} callback and the
     * returned {@code CompletionStageDisposable} completes normally after it returned; a crash
     * of the {@code onError} or {@code onComplete} callback itself completes the stage
     * exceptionally. At most one of the terminal callbacks is invoked.
     * @param onNext the callback that gets the items of this {@code Streamable} until it terminates
     * @param onError the callback that gets the upstream error or a crash from {@code onNext}
     * @param onComplete the callback invoked when the sequence ends normally
     * @return the new {@code CompletionStageDisposable} that completes when the terminal callback
     *         returned and lets one cancel the sequence asynchronously
     * @throws NullPointerException if {@code onNext}, {@code onError} or {@code onComplete} is {@code null}
     * @see #subscribe(Consumer, Consumer, Action, DisposableContainer)
     */
    @CheckReturnValue
    @NonNull
    default CompletionStageDisposable<Void> subscribe(@NonNull Consumer<? super T> onNext,
            @NonNull Consumer<? super Throwable> onError, @NonNull Action onComplete) {
        Objects.requireNonNull(onNext, "onNext is null");
        Objects.requireNonNull(onError, "onError is null");
        Objects.requireNonNull(onComplete, "onComplete is null");
        var canceller = new CompositeDisposable();
        var future = StreamableSubscribe.subscribe(this, onNext, onError, onComplete, canceller,
                Executors.newVirtualThreadPerTaskExecutor());
        return new CompletionStageDisposable<>(future, canceller);
    }

    /**
     * Wraps the subscription of the {@code subscribe(Consumer, Consumer, Action)} consumption into a
     * {@link Disposable}, adds it to the given {@link DisposableContainer} and ensures, that if the
     * upstream terminates or this particular {@code Disposable} is disposed, it is removed
     * from the given container.
     * <p>
     * The subscription is removed after the callback for the terminal event has been invoked.
     * @param onNext the callback for upstream items
     * @param onError the callback for an upstream error (or an {@code onNext} crash) if any
     * @param onComplete the callback for the upstream completion if any
     * @param container the {@code DisposableContainer} (such as {@link CompositeDisposable}) to add and remove the
     *                  created {@code Disposable} subscription
     * @return the new {@code CompletionStageDisposable} whose disposal removes the wrapped subscription
     *         from the container and cancels the sequence asynchronously
     * @throws NullPointerException if {@code onNext}, {@code onError},
     *         {@code onComplete} or {@code container} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default CompletionStageDisposable<Void> subscribe(@NonNull Consumer<? super T> onNext,
            @NonNull Consumer<? super Throwable> onError, @NonNull Action onComplete,
            @NonNull DisposableContainer container) {
        Objects.requireNonNull(onNext, "onNext is null");
        Objects.requireNonNull(onError, "onError is null");
        Objects.requireNonNull(onComplete, "onComplete is null");
        Objects.requireNonNull(container, "container is null");
        var canceller = new CompositeDisposable();
        var future = StreamableSubscribe.subscribe(this, onNext, onError, onComplete, canceller,
                Executors.newVirtualThreadPerTaskExecutor());
        var wrapper = new StreamableSubscribe.AutoReleaseDisposable(container, canceller);
        container.add(wrapper);
        future.whenComplete((_, _) -> container.delete(wrapper));
        return new CompletionStageDisposable<>(future, wrapper);
    }

    /**
     * Subscribes the given {@link Flow.Subscriber} to this {@code Streamable}, the same way
     * {@link #subscribe(Flow.Subscriber)} consumes the sequence, and returns that subscriber so
     * that it can be used right away.
     * @param <E> the type of the {@code Subscriber} to use and return
     * @param subscriber the {@code Subscriber} to use and return
     * @return the input {@code subscriber}
     * @throws NullPointerException if {@code subscriber} is {@code null}
     */
    @CheckReturnValue
    @NonNull
    default <@NonNull E extends Flow.Subscriber<? super T>> E subscribeWith(E subscriber) {
        subscribe(subscriber);
        return subscriber;
    }

    /**
     * Creates a new {@link TestSubscriber} and subscribes it to this {@code Streamable}.
     * @return the created test subscriber
     */
    @CheckReturnValue
    @NonNull
    default TestSubscriber<T> test() {
        var ts = new TestSubscriber<T>();
        subscribe(ts);
        return ts;
    }

    /**
     * Creates a new {@link TestSubscriber} with the given initial request amount
     * and subscribes it to this {@code Streamable}.
     * @param initialRequest the initial request amount
     * @return the created test subscriber
     */
    @CheckReturnValue
    @NonNull
    default TestSubscriber<T> test(long initialRequest) {
        var ts = new TestSubscriber<T>(initialRequest);
        subscribe(ts);
        return ts;
    }

    /**
     * Creates a new {@link TestSubscriber} with the given initial request amount,
     * cancels it before the subscription if so indicated and subscribes it to
     * this {@code Streamable}.
     * @param initialRequest the initial request amount
     * @param cancel if {@code true}, the test subscriber is cancelled before
     *               the subscription happens
     * @return the created test subscriber
     */
    @CheckReturnValue
    @NonNull
    default TestSubscriber<T> test(long initialRequest, boolean cancel) {
        var ts = new TestSubscriber<T>(initialRequest);
        if (cancel) {
            ts.cancel();
        }
        subscribe(ts);
        return ts;
    }

    /**
     * Creates a new {@link TestSubscriber} and subscribes it to this {@code Streamable}.
     * @param executor the executor to use
     * @return the created test subscriber
     */
    @CheckReturnValue
    @NonNull
    default TestSubscriber<T> test(@NonNull ExecutorService executor) {
        var ts = new TestSubscriber<T>();
        subscribe(ts, executor);
        return ts;
    }
}
