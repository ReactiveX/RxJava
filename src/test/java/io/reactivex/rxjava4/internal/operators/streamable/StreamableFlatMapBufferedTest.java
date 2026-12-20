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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardConcurrentBufferedConfig;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

public class StreamableFlatMapBufferedTest extends StreamableBaseTest {

    /**
     * An inner source that waits on the shared gate before producing its first item;
     * the remaining items are produced right away.
     */
    static final class GatedInner implements Streamable<Integer> {

        final CompletableFuture<Void> gate;

        final AtomicInteger subscribed;

        final int base;

        final int count;

        GatedInner(CompletableFuture<Void> gate, AtomicInteger subscribed, int base, int count) {
            this.gate = gate;
            this.subscribed = subscribed;
            this.base = base;
            this.count = count;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            subscribed.incrementAndGet();
            return new Inner();
        }

        final class Inner implements Streamer<Integer> {

            int index;

            @Override
            public CompletionStage<Boolean> next() {
                if (index >= count) {
                    return CompletableFuture.completedFuture(false);
                }
                if (index == 0) {
                    index++;
                    return gate.thenApply(_ -> true);
                }
                index++;
                return CompletableFuture.completedFuture(true);
            }

            @Override
            public Integer current() {
                return base + index - 1;
            }

            @Override
            public CompletionStage<Void> finish() {
                return CompletableFuture.completedFuture(null);
            }
        }
    }

    /**
     * An inner source that produces a single item and then fails.
     */
    static final class ItemThenErrorInner implements Streamable<Integer> {

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return new ItemThenErrorStreamer();
        }

        final class ItemThenErrorStreamer implements Streamer<Integer> {

            int index;

            @Override
            public CompletionStage<Boolean> next() {
                if (index++ == 0) {
                    return CompletableFuture.completedFuture(true);
                }
                return CompletableFuture.failedFuture(new TestException());
            }

            @Override
            public Integer current() {
                return 20;
            }

            @Override
            public CompletionStage<Void> finish() {
                return CompletableFuture.completedFuture(null);
            }
        }
    }

    /**
     * An inner source with five pre-completed items that counts how many of them
     * the operator actually pulled (and buffered).
     */
    static final class StagingInner implements Streamable<Integer> {

        final CompletableFuture<Void>[] gates;

        final AtomicInteger produced = new AtomicInteger();

        @SuppressWarnings("unchecked")
        StagingInner(int count) {
            var arr = new CompletableFuture[count];
            for (var i = 0; i < count; i++) {
                arr[i] = new CompletableFuture<Void>();
                arr[i].complete(null);
            }
            gates = arr;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return new Inner();
        }

        final class Inner implements Streamer<Integer> {

            int index;

            @Override
            public CompletionStage<Boolean> next() {
                if (index >= gates.length) {
                    return CompletableFuture.completedFuture(false);
                }
                var i = index++;
                return gates[i].thenApply(_ -> true);
            }

            @Override
            public Integer current() {
                produced.incrementAndGet();
                return 100 + index - 1;
            }

            @Override
            public CompletionStage<Void> finish() {
                return CompletableFuture.completedFuture(null);
            }
        }
    }

    private static void awaitProduced(AtomicInteger produced, int expected) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (produced.get() < expected && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
    }

    private static void awaitSubscribed(AtomicInteger subscribed, int expected) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (subscribed.get() < expected && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
    }

    private static <T> T pull(Streamer<T> streamer) throws Throwable {
        assertTrue(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "expected an item");
        return streamer.current();
    }

    @Test
    public void flatMapNormal() {
        Streamable.range(1, 3)
        .flatMap(v -> Streamable.range(v * 10, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 12, 20, 21, 22, 30, 31, 32);
    }

    @Test
    public void flatMapConfigNormal() {
        Streamable.range(1, 3)
        .flatMap(v -> Streamable.range(v * 10, 3), StandardConcurrentBufferedConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 12, 20, 21, 22, 30, 31, 32);
    }

    @Test
    public void flatMapMergesInFirstComeFirstServedOrder() throws Throwable {
        var gate = new CompletableFuture<Void>();
        var subscribed = new AtomicInteger();

        var streamer = Streamable.range(1, 2)
        .flatMap(v -> v == 1
                ? new GatedInner(gate, subscribed, 10, 3)
                : Streamable.range(20, 3))
        .stream(new CompositeDisposable());

        // the second inner is not gated and wins the race while the first one is parked
        assertEquals(20, pull(streamer));
        assertEquals(21, pull(streamer));
        assertEquals(22, pull(streamer));

        gate.complete(null);

        assertEquals(10, pull(streamer));
        assertEquals(11, pull(streamer));
        assertEquals(12, pull(streamer));

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void flatMapOuterEmpty() {
        Streamable.<Integer>empty()
        .flatMap(v -> Streamable.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void flatMapInnerEmpty() {
        Streamable.range(1, 3)
        .flatMap(v -> v == 2 ? Streamable.empty() : Streamable.range(v * 10, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 30, 31);
    }

    @Test
    public void flatMapMapperCrash() {
        Streamable.just(1)
        .flatMap(_ -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapNullInner() {
        Streamable.just(1)
        .flatMap(_ -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void flatMapInnerErrorImmediateDropsStagedItems() {
        var gate = new CompletableFuture<Void>();
        var subscribed = new AtomicInteger();

        Streamable.range(1, 2)
        .flatMap(v -> v == 1 ? new GatedInner(gate, subscribed, 10, 2) : Streamable.<Integer>error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapInnerErrorEndDrainsEverything() {
        Streamable.range(1, 3)
        .flatMap(v -> v == 2 ? Streamable.<Integer>error(new TestException()) : Streamable.range(v * 10, 3),
                StandardConcurrentBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 11, 12, 30, 31, 32);
    }

    @Test
    public void flatMapUpstreamErrorEnd() {
        Streamable.just(1)
        .concatWith(Streamable.error(new TestException()))
        .flatMap(v -> Streamable.range(v * 10, 2), StandardConcurrentBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 11);
    }

    @Test
    public void flatMapUpstreamErrorBoundaryFailsRightAway() {
        var gate = new CompletableFuture<Void>();
        var subscribed = new AtomicInteger();

        Streamable.just(1)
        .concatWith(Streamable.error(new TestException()))
        .flatMap(_ -> new GatedInner(gate, subscribed, 10, 2), StandardConcurrentBufferedConfig.DELAY_ERRORS_BOUNDARY)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapBoundaryRelaysFailingSourceBufferedItems() {
        Streamable.just(1)
        .flatMap(_ -> new ItemThenErrorInner(), StandardConcurrentBufferedConfig.DELAY_ERRORS_BOUNDARY)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 20);
    }

    @Test
    public void flatMapErrorContinuationReplacesUpstreamError() {
        Streamable.just(1)
        .concatWith(Streamable.error(new TestException()))
        .flatMap(v -> Streamable.range(v * 10, 1), _ -> Streamable.just(-1), () -> Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, -1);
    }

    @Test
    public void flatMapCompleteContinuationRuns() {
        Streamable.just(1)
        .flatMap(_ -> Streamable.empty(), _ -> Streamable.<Integer>error(new TestException()),
                () -> Streamable.just(99))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(99);
    }

    @Test
    public void flatMapInnerErrorDoesNotRouteThroughErrorContinuation() {
        Streamable.just(1)
        .flatMap(_ -> Streamable.<Integer>error(new TestException()), _ -> Streamable.just(-1),
                () -> Streamable.<Integer>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapErrorContinuationMapperCrashFails() {
        Streamable.<Integer>error(new TestException())
        .flatMap(v -> Streamable.just(v), _ -> {
            throw new IllegalArgumentException("crash");
        }, () -> Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IllegalArgumentException.class);
    }

    @Test
    public void flatMapErrorContinuationNullResultFails() {
        Streamable.<Integer>error(new TestException())
        .flatMap(v -> Streamable.just(v), _ -> null, () -> Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void flatMapCompleteContinuationSupplierCrashFails() {
        Streamable.just(1)
        .flatMap(_ -> Streamable.empty(), _ -> Streamable.<Integer>error(new TestException()), () -> {
            throw new IllegalArgumentException("crash");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IllegalArgumentException.class);
    }

    @Test
    public void flatMapErrorContinuationWithConfigDrainsThenCompletes() {
        Streamable.just(1)
        .concatWith(Streamable.error(new TestException()))
        .flatMap(v -> Streamable.range(v * 10, 1), _ -> Streamable.just(-1), () -> Streamable.empty(),
                StandardConcurrentBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, -1);
    }

    @Test
    public void flatMapInnerErrorEndWithContinuationDelaysAndStillFails() {
        Streamable.just(1)
        .flatMap(_ -> Streamable.<Integer>error(new TestException()), _ -> Streamable.just(-1),
                () -> Streamable.just(99), StandardConcurrentBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 99);
    }

    @Test
    public void flatMapCombinerRow() {
        Streamable.range(1, 3)
        .flatMap(v -> Streamable.range(v * 10, 2), (t, u) -> t + "-" + u)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult("1-10", "1-11", "2-20", "2-21", "3-30", "3-31");
    }

    @Test
    public void flatMapCombinerRowWithConfig() {
        Streamable.range(1, 3)
        .flatMap(v -> Streamable.range(v * 10, 2), (t, u) -> t + "-" + u,
                new StandardConcurrentBufferedConfig(ErrorMode.IMMEDIATE, 2, 128))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult("1-10", "1-11", "2-20", "2-21", "3-30", "3-31");
    }

    @Test
    public void flatMapCombinerCrashFails() {
        Streamable.just(1)
        .flatMap(_ -> Streamable.range(10, 2), (_, _) -> {
            throw new IllegalArgumentException("combiner");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IllegalArgumentException.class);
    }

    @Test
    public void flatMapCombinerNullInner() {
        Streamable.just(1)
        .flatMap(_ -> null, (t, _) -> t)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void flatMapMaxConcurrencyLimitsInners() throws Throwable {
        var gate = new CompletableFuture<Void>();
        var subscribed = new AtomicInteger();

        var ts = Streamable.range(1, 3)
        .flatMap(v -> new GatedInner(gate, subscribed, v * 10, 2),
                new StandardConcurrentBufferedConfig(ErrorMode.IMMEDIATE, 2, 128))
        .test();

        // With every inner source parked on the gate, none of them can retire, so the
        // third one may only be subscribed once maxConcurrency allows a new slot.
        awaitSubscribed(subscribed, 2);
        assertEquals(2, subscribed.get(), "More than maxConcurrency inner sources were subscribed");

        gate.complete(null);

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertComplete()
        .assertNoErrors();
        assertEquals(Set.of(10, 11, 20, 21, 30, 31), Set.copyOf(ts.values()),
                "The values of all three inner sources should have been relayed");
    }

    @Test
    public void flatMapBufferSizeBoundsPerInnerStaging() throws Throwable {
        var staging = new StagingInner(5);

        // A consumer that never pulls: the eager inner pulls may only stage bufferSize items
        Streamable.just(1)
        .flatMap(_ -> staging, new StandardConcurrentBufferedConfig(ErrorMode.IMMEDIATE, 1, 2))
        .stream(new CompositeDisposable());

        awaitProduced(staging.produced, 2);
        assertEquals(2, staging.produced.get(), "bufferSize did not bound the staged items");
    }

    @Test
    public void flatMapFinishCancelsParkedPull() throws Throwable {
        var gate = new CompletableFuture<Void>();
        var subscribed = new AtomicInteger();

        var streamer = Streamable.just(1)
        .flatMap(_ -> new GatedInner(gate, subscribed, 10, 2))
        .stream(new CompositeDisposable());

        awaitSubscribed(subscribed, 1);
        var parked = streamer.next().toCompletableFuture();
        assertFalse(parked.isDone());

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertThrows(CancellationException.class, () -> parked.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void flatMapDisposeCancelsPendingPull() throws Throwable {
        var gate = new CompletableFuture<Void>();
        var subscribed = new AtomicInteger();

        var cd = new CompositeDisposable();
        var streamer = Streamable.just(1)
        .flatMap(_ -> new GatedInner(gate, subscribed, 10, 2))
        .stream(cd);

        awaitSubscribed(subscribed, 1);
        var parked = streamer.next().toCompletableFuture();
        assertFalse(parked.isDone());

        cd.dispose();

        assertTrue(streamer instanceof io.reactivex.rxjava4.disposables.Disposable d && d.isDisposed());
        assertThrows(CancellationException.class, () -> parked.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void flatMapNullChecks() {
        var config = StandardConcurrentBufferedConfig.DEFAULT;

        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(null, config));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(v -> Streamable.just(v), (StandardConcurrentBufferedConfig)null));

        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(null, (Integer t, Integer _) -> t));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(v -> Streamable.just(v),
                (io.reactivex.rxjava4.functions.BiFunction<Integer, Integer, Integer>)null));

        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(null, _ -> Streamable.just(1), () -> Streamable.just(1)));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(v -> Streamable.just(v), null, () -> Streamable.just(1)));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(v -> Streamable.just(v), _ -> Streamable.just(1), null));

        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(null, (Integer t, Integer _) -> t, config));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(v -> Streamable.just(v), null, config));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(v -> Streamable.just(v),
                (Integer t, Integer _) -> t, (StandardConcurrentBufferedConfig)null));

        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(null, _ -> Streamable.just(1), () -> Streamable.just(1), config));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(v -> Streamable.just(v), null, () -> Streamable.just(1), config));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(v -> Streamable.just(v), _ -> Streamable.just(1), null, config));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMap(v -> Streamable.just(v), _ -> Streamable.just(1),
                () -> Streamable.just(1), (StandardConcurrentBufferedConfig)null));
    }

    @Test
    public void flatMapHasSource() {
        var source = Streamable.range(1, 5);

        var operator = source.flatMap(v -> Streamable.just(v), StandardConcurrentBufferedConfig.DEFAULT);

        assertTrue(operator instanceof HasUpstreamStreamableSource<?> huss && source == huss.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + operator);
    }

    /**
     * An inner source whose first pull parks on the gate indefinitely; finishing the
     * source is the only way that pending pull ever settles.
     */
    static final class GatedTrackedInner implements Streamable<Integer> {

        final CompletableFuture<Void> gate;

        final AtomicBoolean nextCalled = new AtomicBoolean();

        final AtomicBoolean disposed = new AtomicBoolean();

        final AtomicBoolean finished = new AtomicBoolean();

        GatedTrackedInner(CompletableFuture<Void> gate) {
            this.gate = gate;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            cancellation.add(Disposable.fromRunnable(() -> disposed.set(true)));
            return new Inner();
        }

        final class Inner implements Streamer<Integer> {

            @Override
            public CompletionStage<Boolean> next() {
                nextCalled.set(true);
                return gate.thenApply(_ -> true);
            }

            @Override
            public Integer current() {
                return 1;
            }

            @Override
            public CompletionStage<Void> finish() {
                finished.set(true);
                return CompletableFuture.completedFuture(null);
            }
        }
    }

    @Test
    public void finishFinishesActiveInner() throws Throwable {
        var inner = new GatedTrackedInner(new CompletableFuture<>());

        var streamer = Streamable.just(1)
        .flatMap(v -> inner)
        .stream(new CompositeDisposable());

        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!inner.nextCalled.get() && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertTrue(inner.disposed.get(), "The active inner must be disposed on finish");
        assertTrue(inner.finished.get(), "The active inner must be finished on finish");
    }
}
