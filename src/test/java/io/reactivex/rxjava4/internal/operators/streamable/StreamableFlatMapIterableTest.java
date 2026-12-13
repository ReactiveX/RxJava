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

import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.core.config.StandardConcurrentBufferedConfig;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.BiFunction;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

public class StreamableFlatMapIterableTest extends StreamableBaseTest {

    /**
     * An iterable that yields two items, except for the upstream item {@code 2} whose
     * iterable crashes right away, failing its inner source.
     */
    static final class CrashIterable implements Iterable<Integer> {

        final int item;

        CrashIterable(int item) {
            this.item = item;
        }

        @Override
        public Iterator<Integer> iterator() {
            if (item == 2) {
                throw new TestException();
            }
            return List.of(item * 10, item * 10 + 1).iterator();
        }
    }

    /**
     * A synchronous upstream that counts how many times it was pulled.
     */
    static final class CountingSource implements Streamable<Integer> {

        final AtomicInteger pulls = new AtomicInteger();

        private final int itemCount;

        CountingSource(int itemCount) {
            this.itemCount = itemCount;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return new CountingStreamer(pulls, itemCount);
        }
    }

    static final class CountingStreamer implements Streamer<Integer> {

        final AtomicInteger pulls;

        final int itemCount;

        int index;

        CountingStreamer(AtomicInteger pulls, int itemCount) {
            this.pulls = pulls;
            this.itemCount = itemCount;
        }

        @Override
        public CompletionStage<Boolean> next() {
            pulls.incrementAndGet();
            if (index < itemCount) {
                index++;
                return CompletableFuture.completedFuture(true);
            }
            return CompletableFuture.completedFuture(false);
        }

        @Override
        public Integer current() {
            return index;
        }

        @Override
        public CompletionStage<Void> finish() {
            return CompletableFuture.completedFuture(null);
        }
    }

    private static void awaitPulls(CountingSource source, int expected) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (source.pulls.get() < expected && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
    }

    @Test
    public void flatMapIterableNormal() {
        Streamable.range(1, 3)
        .flatMapIterable(v -> List.of(v * 10, v * 10 + 1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);
    }

    @Test
    public void flatMapIterableConfigNormal() {
        Streamable.range(1, 3)
        .flatMapIterable(v -> List.of(v * 10, v * 10 + 1), StandardBufferedConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);
    }

    @Test
    public void flatMapIterableInnerEmpty() {
        Streamable.range(1, 3)
        .flatMapIterable(v -> v == 2 ? List.<Integer>of() : List.of(v * 10, v * 10 + 1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 30, 31);
    }

    @Test
    public void flatMapIterableOuterEmpty() {
        Streamable.<Integer>empty()
        .flatMapIterable(v -> List.of(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void flatMapIterableMapperCrash() {
        Streamable.just(1)
        .flatMapIterable(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapIterableNullIterable() {
        Streamable.just(1)
        .flatMapIterable(v -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void flatMapIterableUpstreamErrorImmediate() {
        Streamable.just(1)
        .concatWith(Streamable.error(new TestException()))
        .flatMapIterable(v -> List.of(v * 10), StandardBufferedConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10);
    }

    @Test
    public void flatMapIterableUpstreamErrorEnd() {
        Streamable.just(1)
        .concatWith(Streamable.error(new TestException()))
        .flatMapIterable(v -> List.of(v * 10), StandardBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10);
    }

    @Test
    public void flatMapIterableConfigBufferSizeBoundsLookahead() throws Throwable {
        var source = new CountingSource(3);

        var ts = source
        .flatMapIterable(v -> List.of(v * 10, v * 10 + 1), new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2))
        .test(0);

        awaitPulls(source, 2);
        assertEquals(2, source.pulls.get(), "Lookahead exceeded the bufferSize budget");
        ts.assertValueCount(0);

        ts.requestMore(20);

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);
    }

    @Test
    public void flatMapIterableCombinerNormal() {
        Streamable.range(1, 3)
        .flatMapIterable(v -> List.of(v, v + 1), (t, u) -> t + ":" + u)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult("1:1", "1:2", "2:2", "2:3", "3:3", "3:4");
    }

    @Test
    public void flatMapIterableCombinerConfigNormal() {
        Streamable.range(1, 3)
        .flatMapIterable(v -> List.of(v, v + 1), (t, u) -> t + ":" + u, StandardConcurrentBufferedConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult("1:1", "1:2", "2:2", "2:3", "3:3", "3:4");
    }

    @Test
    public void flatMapIterableCombinerOuterEmpty() {
        Streamable.<Integer>empty()
        .flatMapIterable(v -> List.of(v), (t, u) -> t + "" + u)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void flatMapIterableCombinerCrash() {
        Streamable.just(1)
        .flatMapIterable(v -> List.of(v), (t, u) -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapIterableCombinerInnerErrorImmediate() {
        Streamable.range(1, 3)
        .flatMapIterable(CrashIterable::new, (t, u) -> u, StandardConcurrentBufferedConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapIterableCombinerInnerErrorBoundary() {
        Streamable.range(1, 3)
        .flatMapIterable(CrashIterable::new, (t, u) -> u, StandardConcurrentBufferedConfig.DELAY_ERRORS_BOUNDARY)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 11);
    }

    @Test
    public void flatMapIterableCombinerInnerErrorEnd() {
        Streamable.range(1, 3)
        .flatMapIterable(CrashIterable::new, (t, u) -> u, StandardConcurrentBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 11, 30, 31);
    }

    @Test
    public void flatMapIterableNullChecks() {
        var config = StandardBufferedConfig.DEFAULT;
        var concurrentConfig = StandardConcurrentBufferedConfig.DEFAULT;

        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapIterable(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapIterable(null, config));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapIterable(v -> List.of(v), (StandardBufferedConfig)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapIterable(null, (t, u) -> t));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapIterable(v -> List.of(v), (BiFunction<Integer, Integer, Integer>)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapIterable(null, (t, u) -> t, concurrentConfig));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapIterable(v -> List.of(v), null, concurrentConfig));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapIterable(v -> List.of(v), (t, u) -> t, (StandardConcurrentBufferedConfig)null));
    }

    @Test
    public void flatMapIterableHasSource() {
        var source = Streamable.range(1, 5);

        var m1 = source.flatMapIterable(v -> List.of(v));
        var m2 = source.flatMapIterable(v -> List.of(v), StandardBufferedConfig.DEFAULT);
        var m3 = source.flatMapIterable(v -> List.of(v), (t, u) -> t);
        var m4 = source.flatMapIterable(v -> List.of(v), (t, u) -> t, StandardConcurrentBufferedConfig.DEFAULT);

        assertTrue(m1 instanceof HasUpstreamStreamableSource<?> h1 && source == h1.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + m1);
        assertTrue(m2 instanceof HasUpstreamStreamableSource<?> h2 && source == h2.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + m2);
        assertTrue(m3 instanceof HasUpstreamStreamableSource<?> h3 && source == h3.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + m3);
        assertTrue(m4 instanceof HasUpstreamStreamableSource<?> h4 && source == h4.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + m4);
    }
}
