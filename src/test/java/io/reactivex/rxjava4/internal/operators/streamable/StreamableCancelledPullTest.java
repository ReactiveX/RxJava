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

import static java.util.Map.entry;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.opentest4j.MultipleFailuresError;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.schedulers.TestScheduler;

/**
 * A {@code next()} stage cancelled by the source must stop the consumption with a {@link CancellationException},
 * the signal the deferred {@code whenComplete} registration delivers for it as well, and must not escape as the
 * {@code IllegalStateException} {@code exceptionNow()} throws for a cancelled stage.
 * <p>
 * The operators read the stage right away and once more after registering their deferred handler,
 * so a stage cancelled before either read is checked.
 */
public class StreamableCancelledPullTest extends StreamableBaseTest {

    @Test
    public void cancelledPullStopsTheStreamableOperators() {
        assertAllStopWithCancellation(streamableOperators(CancelledPullSource::new));
    }

    @Test
    public void cancelledPullStopsTheTimedStreamableOperators() {
        assertAllStopWithCancellation(timedStreamableOperators(CancelledPullSource::new));
    }

    @Test
    public void cancelledPullStopsTheMaybeAndSingleOperators() {
        assertAllStopWithCancellation(maybeAndSingleOperators(CancelledPullSource::new));
    }

    @Test
    public void pullCancelledWhileRegisteringStopsTheStreamableOperators() {
        assertAllStopWithCancellation(streamableOperators(CancelledWhileRegisteringPullSource::new));
    }

    @Test
    public void pullCancelledWhileRegisteringStopsTheTimedStreamableOperators() {
        assertAllStopWithCancellation(timedStreamableOperators(CancelledWhileRegisteringPullSource::new));
    }

    @Test
    public void pullCancelledWhileRegisteringStopsTheMaybeAndSingleOperators() {
        assertAllStopWithCancellation(maybeAndSingleOperators(CancelledWhileRegisteringPullSource::new));
    }

    static List<Map.Entry<String, Executable>> streamableOperators(Supplier<? extends Streamable<Integer>> source) {
        var scheduler = new TestScheduler();

        return List.of(
                entry("filter", subscribesTo(source.get().filter(v -> true))),
                entry("collect(Supplier, BiConsumer)", subscribesTo(source.get().collect(ArrayList::new, ArrayList::add))),
                entry("collect(Collector)", subscribesTo(source.get().collect(Collectors.toList()))),
                entry("mapOptional", subscribesTo(source.get().mapOptional(Optional::of))),
                entry("reduceWith", subscribesTo(source.get().reduceWith(() -> 0, Integer::sum))),
                entry("distinct", subscribesTo(source.get().distinct())),
                entry("distinctUntilChanged", subscribesTo(source.get().distinctUntilChanged())),
                entry("skip(count)", subscribesTo(source.get().skip(1))),
                entry("skip(time)", subscribesTo(source.get().skip(1, TimeUnit.MINUTES, scheduler))),
                entry("skipLast(count)", subscribesTo(source.get().skipLast(1))),
                entry("skipWhile", subscribesTo(source.get().skipWhile(v -> true))),
                entry("takeLast(count)", subscribesTo(source.get().takeLast(1))),
                entry("throttleFirst", subscribesTo(source.get().throttleFirst(1, TimeUnit.MINUTES, scheduler)))
        );
    }

    static List<Map.Entry<String, Executable>> timedStreamableOperators(Supplier<? extends Streamable<Integer>> source) {
        var scheduler = new TestScheduler();

        return List.of(
                entry("skipLast(time)", subscribesTo(source.get().skipLast(1, TimeUnit.MINUTES, scheduler))),
                entry("skipLast(time, delayErrors)",
                        subscribesTo(source.get().skipLast(1, TimeUnit.MINUTES, scheduler, StandardBufferedConfig.DELAY_ERRORS))),
                entry("takeLast(count, time)", subscribesTo(source.get().takeLast(1, 1, TimeUnit.MINUTES, scheduler))),
                entry("takeLast(count, time, delayErrors)",
                        subscribesTo(source.get().takeLast(1, 1, TimeUnit.MINUTES, scheduler, StandardBufferedConfig.DELAY_ERRORS)))
        );
    }

    static List<Map.Entry<String, Executable>> maybeAndSingleOperators(Supplier<? extends Streamable<Integer>> source) {
        return List.of(
                entry("elementAt(index)", subscribesTo(source.get().elementAt(0))),
                entry("elementAt(index, defaultItem)", subscribesTo(source.get().elementAt(0, 0))),
                entry("last(defaultItem)", subscribesTo(source.get().last(0))),
                entry("lastElement", subscribesTo(source.get().lastElement())),
                entry("reduce", subscribesTo(source.get().reduce(Integer::sum))),
                entry("singleElement", subscribesTo(source.get().singleElement())),
                entry("single(defaultItem)", subscribesTo(source.get().single(0)))
        );
    }

    static <T> Executable subscribesTo(Streamable<T> source) {
        return () -> source.test().awaitDone(5, TimeUnit.SECONDS).assertFailure(CancellationException.class);
    }

    static <T> Executable subscribesTo(Maybe<T> source) {
        return () -> source.test().assertFailure(CancellationException.class);
    }

    static <T> Executable subscribesTo(Single<T> source) {
        return () -> source.test().assertFailure(CancellationException.class);
    }

    /**
     * Runs every subscription and reports together the operators that did not stop with the cancellation.
     * @param operators the operator names with their subscription
     */
    static void assertAllStopWithCancellation(List<Map.Entry<String, Executable>> operators) {
        var failures = new ArrayList<Throwable>();
        for (var operator : operators) {
            try {
                operator.getValue().execute();
            } catch (Throwable ex) {
                failures.add(new AssertionError(operator.getKey() + " did not stop with the cancellation of the pull", ex));
            }
        }
        if (!failures.isEmpty()) {
            throw new MultipleFailuresError("A cancelled pull must stop the consumption with a CancellationException", failures);
        }
    }

    /**
     * A source whose {@code next()} stage is already cancelled when the operator reads it;
     * the rest of the lifecycle completes right away.
     */
    static final class CancelledPullSource implements Streamable<Integer>, Streamer<Integer> {

        final CompletableFuture<Boolean> cancelledPull = new CompletableFuture<>();

        CancelledPullSource() {
            cancelledPull.cancel(false);
        }

        @Override
        public @NonNull Streamer<Integer> stream(@NonNull StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            return cancelledPull;
        }

        @Override
        public @NonNull Integer current() {
            return 1;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            return Streamer.FINISHED;
        }
    }

    /**
     * A {@code next()} stage that is cancelled right after a handler is registered on it.
     */
    static final class CancelledWhileRegisteringStage extends CompletableFuture<Boolean> {

        @Override
        public CompletableFuture<Boolean> whenComplete(BiConsumer<? super Boolean, ? super Throwable> action) {
            var dependent = super.whenComplete(action);
            cancel(false);
            return dependent;
        }
    }

    /**
     * A source whose {@code next()} stage is cancelled right after the operator registered
     * its deferred handler on it; the rest of the lifecycle completes right away.
     */
    static final class CancelledWhileRegisteringPullSource implements Streamable<Integer>, Streamer<Integer> {

        final CompletableFuture<Boolean> pull = new CancelledWhileRegisteringStage();

        @Override
        public @NonNull Streamer<Integer> stream(@NonNull StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            return pull;
        }

        @Override
        public @NonNull Integer current() {
            return 1;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            return Streamer.FINISHED;
        }
    }
}
