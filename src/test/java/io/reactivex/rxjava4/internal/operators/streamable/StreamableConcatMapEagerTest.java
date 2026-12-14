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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

public class StreamableConcatMapEagerTest extends StreamableBaseTest {

    /**
     * An inner source that waits on the shared gate before producing two items.
     */
    static final class GatedEagerInner implements Streamable<Integer> {

        final CompletableFuture<Void> gate;

        final AtomicInteger subscribed;

        final AtomicBoolean nextCalled = new AtomicBoolean();

        final AtomicBoolean disposed = new AtomicBoolean();

        final AtomicBoolean finished = new AtomicBoolean();

        final int base;

        GatedEagerInner(CompletableFuture<Void> gate, AtomicInteger subscribed, int base) {
            this.gate = gate;
            this.subscribed = subscribed;
            this.base = base;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            subscribed.incrementAndGet();
            cancellation.add(Disposable.fromRunnable(() -> disposed.set(true)));
            return new Inner();
        }

        final class Inner implements Streamer<Integer> {

            int index;

            @Override
            public CompletionStage<Boolean> next() {
                if (index == 0) {
                    nextCalled.set(true);
                    index++;
                    return gate.thenApply(_ -> true);
                }
                if (index == 1) {
                    index++;
                    return CompletableFuture.completedFuture(true);
                }
                return CompletableFuture.completedFuture(false);
            }

            @Override
            public Integer current() {
                return base + index - 1;
            }

            @Override
            public CompletionStage<Void> finish() {
                finished.set(true);
                return CompletableFuture.completedFuture(null);
            }
        }
    }

    private static void awaitSubscribed(AtomicInteger subscribed, int expected) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (subscribed.get() < expected && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
    }

    @Test
    public void concatMapEagerNormal() {
        Streamable.range(1, 3)
        .concatMapEager(v -> Streamable.range(v * 10, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 12, 20, 21, 22, 30, 31, 32);
    }

    @Test
    public void concatMapEagerConfigNormal() {
        Streamable.range(1, 3)
        .concatMapEager(v -> Streamable.range(v * 10, 3), StandardConcurrentBufferedConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 12, 20, 21, 22, 30, 31, 32);
    }

    @Test
    public void concatMapEagerOuterEmpty() {
        Streamable.<Integer>empty()
        .concatMapEager(v -> Streamable.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void concatMapEagerInnerEmpty() {
        Streamable.range(1, 3)
        .concatMapEager(v -> v == 2 ? Streamable.empty() : Streamable.range(v * 10, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 30, 31);
    }

    @Test
    public void concatMapEagerMapperCrash() {
        Streamable.just(1)
        .concatMapEager(_ -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void concatMapEagerNullInner() {
        Streamable.just(1)
        .concatMapEager(_ -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void concatMapEagerInnerErrorImmediate() {
        Streamable.range(1, 3)
        .concatMapEager(v -> v == 2 ? Streamable.<Integer>error(new TestException()) : Streamable.range(v * 10, 3),
                StandardConcurrentBufferedConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void concatMapEagerInnerErrorBoundaryDrainsCurrentThenErrors() {
        Streamable.range(1, 3)
        .concatMapEager(v -> v == 2 ? Streamable.<Integer>error(new TestException()) : Streamable.range(v * 10, 3),
                StandardConcurrentBufferedConfig.DELAY_ERRORS_BOUNDARY)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 11, 12);
    }

    @Test
    public void concatMapEagerInnerErrorEndDrainsEverything() {
        Streamable.range(1, 3)
        .concatMapEager(v -> v == 2 ? Streamable.<Integer>error(new TestException()) : Streamable.range(v * 10, 3),
                StandardConcurrentBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 11, 12, 30, 31, 32);
    }

    @Test
    public void concatMapEagerUpstreamErrorEnd() {
        Streamable.just(1)
        .concatWith(Streamable.error(new TestException()))
        .concatMapEager(v -> Streamable.range(v * 10, 2), StandardConcurrentBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 11);
    }

    @Test
    public void concatMapEagerMaxConcurrencyLimitsInners() throws Throwable {
        var gate = new CompletableFuture<Void>();
        var subscribed = new AtomicInteger();

        var ts = Streamable.range(1, 3)
        .concatMapEager(v -> new GatedEagerInner(gate, subscribed, v * 10),
                new StandardConcurrentBufferedConfig(ErrorMode.IMMEDIATE, 2, 128))
        .test();

        awaitSubscribed(subscribed, 2);
        assertEquals(2, subscribed.get(), "More than maxConcurrency inner sources were subscribed");

        gate.complete(null);

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);
    }

    @Test
    public void finishFinishesActiveInner() throws Throwable {
        var gate = new CompletableFuture<Void>();
        var subscribed = new AtomicInteger();
        var first = new GatedEagerInner(gate, subscribed, 1);

        var streamer = Streamable.just(1)
        .concatMapEager(v -> first, StandardConcurrentBufferedConfig.DEFAULT)
        .stream(new CompositeDisposable());

        awaitSubscribed(subscribed, 1);
        awaitCondition(true, first.nextCalled::get, 5000);

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertTrue(first.disposed.get(), "The active inner must be disposed on finish");
        assertTrue(first.finished.get(), "The active inner must be finished on finish");
    }

    @Test
    public void cancelUnblocksPendingInner() throws Throwable {
        var gate = new CompletableFuture<Void>();
        var subscribed = new AtomicInteger();
        var first = new GatedEagerInner(gate, subscribed, 1);

        var ts = Streamable.just(1)
        .concatMapEager(v -> first, StandardConcurrentBufferedConfig.DEFAULT)
        .test();

        awaitSubscribed(subscribed, 1);
        awaitCondition(true, first.nextCalled::get, 5000);

        ts.cancel();
        ts.assertNotComplete();

        awaitCondition(true, first.disposed::get, 5000);
        awaitCondition(true, first.finished::get, 5000);
    }

    @Test
    public void concatMapEagerNullChecks() {
        var config = StandardConcurrentBufferedConfig.DEFAULT;

        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapEager(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapEager(null, config));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapEager(v -> Streamable.just(v), (StandardConcurrentBufferedConfig)null));
    }

    @Test
    public void concatMapEagerHasSource() {
        var source = Streamable.range(1, 5);

        var operator = source.concatMapEager(v -> Streamable.just(v));

        assertTrue(operator instanceof HasUpstreamStreamableSource<?> huss && source == huss.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + operator);
    }
}
