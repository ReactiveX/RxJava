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

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.processors.DispatchStreamProcessor;

public class StreamableConcatEagerTest extends StreamableBaseTest {

    /**
     * An inner source that waits on the shared gate before producing two items.
     */
    static final class GatedInner implements Streamable<Integer> {

        final CompletableFuture<Void> gate;

        final AtomicInteger streamed;

        final int base;

        GatedInner(CompletableFuture<Void> gate, AtomicInteger streamed, int base) {
            this.gate = gate;
            this.streamed = streamed;
            this.base = base;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            streamed.incrementAndGet();
            return new Inner();
        }

        final class Inner implements Streamer<Integer> {

            int index;

            @Override
            public CompletionStage<Boolean> next() {
                if (index == 0) {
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
                return CompletableFuture.completedFuture(null);
            }
        }
    }

    static Streamable<Integer> errorSource() {
        return Streamable.error(new TestException("inner"));
    }

    private static void awaitStreamed(AtomicInteger streamed, int expected) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (streamed.get() < expected && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
    }

    // ------------------------------------------------------------------------------------------
    // concatArrayEager(sources)
    // ------------------------------------------------------------------------------------------

    @Test
    public void concatArrayEagerNormal() throws Throwable {
        Streamable.concatArrayEager(Streamable.just(1, 2), Streamable.just(3), Streamable.just(4, 5))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void concatArrayEagerEmpty() throws Throwable {
        Streamable.<Integer>concatArrayEager()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void concatArrayEagerEmptySourcesAmong() throws Throwable {
        Streamable.concatArrayEager(Streamable.<Integer>empty(), Streamable.just(1), Streamable.<Integer>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void concatArrayEagerStreamsAllSourcesAtOnce() throws Throwable {
        var gate = new CompletableFuture<Void>();
        var streamed = new AtomicInteger();

        var ts = Streamable.concatArrayEager(
                new GatedInner(gate, streamed, 10),
                new GatedInner(gate, streamed, 20),
                new GatedInner(gate, streamed, 30))
        .test();

        awaitStreamed(streamed, 3);
        assertEquals(3, streamed.get(), "All sources must be streamed before any of them produced an item");
        ts.assertValueCount(0);

        gate.complete(null);

        // the items are still relayed in the source order
        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);
    }

    @Test
    public void concatArrayEagerInnerErrorStopsImmediately() throws Throwable {
        Streamable.concatArrayEager(Streamable.just(1), errorSource(), Streamable.just(3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void concatArrayEagerNullSourceFails() throws Throwable {
        Streamable.concatArrayEager(Streamable.just(1), null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void concatArrayEagerNullArray() {
        assertThrows(NullPointerException.class, () -> Streamable.<Integer>concatArrayEager((Streamable<Integer>[]) null));
    }

    // ------------------------------------------------------------------------------------------
    // concatEager(Iterable sources)
    // ------------------------------------------------------------------------------------------

    @Test
    public void concatEagerIterableNormal() throws Throwable {
        Streamable.concatEager(List.of(Streamable.just(1, 2), Streamable.just(3), Streamable.just(4, 5)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void concatEagerIterableEmpty() throws Throwable {
        Streamable.<Integer>concatEager(List.of())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void concatEagerIterableStreamsAllSourcesAtOnce() throws Throwable {
        var gate = new CompletableFuture<Void>();
        var streamed = new AtomicInteger();

        var ts = Streamable.concatEager(List.of(
                new GatedInner(gate, streamed, 10),
                new GatedInner(gate, streamed, 20),
                new GatedInner(gate, streamed, 30)))
        .test();

        awaitStreamed(streamed, 3);
        assertEquals(3, streamed.get(), "All sources must be streamed before any of them produced an item");
        ts.assertValueCount(0);

        gate.complete(null);

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);
    }

    @Test
    public void concatEagerIterableErrorDelaysToBoundary() throws Throwable {
        var ts = Streamable.concatEager(List.of(Streamable.just(1), errorSource(), Streamable.just(3)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);

        assertEquals(1, ts.errors().size());
    }

    @Test
    public void concatEagerIterableErrorDelaysToBoundaryAsync() throws Throwable {
        var first = new DispatchStreamProcessor<Integer>();
        var third = new CountingSource();

        var ts = Streamable.concatEager(List.of(first, errorSource(), third))
        .test();

        awaitStreamers(first, 1000);
        awaitStreamed(third.started, 1);
        assertEquals(1, third.started.get(), "eager: the source after the failing one is streamed as well");
        ts.assertNoErrors();
        ts.assertValueCount(0);

        // the error is held until the source before it completed
        first.next(1).toCompletableFuture().join();
        first.finish(null).toCompletableFuture().join();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void concatEagerIterableNullElementFailsAfterEarlierSources() throws Throwable {
        Streamable.concatEager(Arrays.asList(Streamable.just(1), null))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class, 1);
    }

    @Test
    public void concatEagerIterableNullIterable() {
        assertThrows(NullPointerException.class, () -> Streamable.<Integer>concatEager((Iterable<Streamable<Integer>>) null));
    }

    // ------------------------------------------------------------------------------------------
    // concatEager(Streamable sources)
    // ------------------------------------------------------------------------------------------

    @Test
    public void concatEagerStreamableNormal() throws Throwable {
        Streamable.concatEager(Streamable.just(Streamable.just(1, 2), Streamable.just(3), Streamable.just(4, 5)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void concatEagerStreamableOuterEmpty() throws Throwable {
        Streamable.<Integer>concatEager(Streamable.<Streamable<Integer>>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void concatEagerStreamableStreamsAllSourcesAtOnce() throws Throwable {
        var gate = new CompletableFuture<Void>();
        var streamed = new AtomicInteger();

        var ts = Streamable.concatEager(Streamable.just(
                new GatedInner(gate, streamed, 10),
                new GatedInner(gate, streamed, 20),
                new GatedInner(gate, streamed, 30)))
        .test();

        awaitStreamed(streamed, 3);
        assertEquals(3, streamed.get(), "All sources must be streamed before any of them produced an item");
        ts.assertValueCount(0);

        gate.complete(null);

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);
    }

    @Test
    public void concatEagerStreamableInnerErrorDelaysToBoundary() throws Throwable {
        Streamable.concatEager(Streamable.just(Streamable.just(1), errorSource(), Streamable.just(3)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void concatEagerStreamableOuterErrorDelaysToBoundary() throws Throwable {
        Streamable.concatEager(Streamable.just(Streamable.just(1)).concatWith(Streamable.error(new TestException("outer"))))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void concatEagerStreamableNullInnerFailsAfterEarlierSources() throws Throwable {
        var to = Streamable.concatEager(new NullServingOuter())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class, 1);

        assertEquals("The mapper returned a null value.", to.errors().get(0).getMessage());
    }

    @Test
    public void concatEagerStreamableNullSources() {
        assertThrows(NullPointerException.class,
                () -> Streamable.<Integer>concatEager((Streamable<Streamable<Integer>>) null));
    }

    /**
     * A source that counts how many times it was streamed and then signals a single item.
     */
    static final class CountingSource implements Streamable<Integer> {

        final AtomicInteger started = new AtomicInteger();

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            started.incrementAndGet();
            return Streamable.just(9).stream(cancellation);
        }
    }

    /**
     * An outer source serving one inner source, then a {@code null} inner source, then completion.
     */
    static final class NullServingOuter implements Streamable<Streamable<Integer>>, Streamer<Streamable<Integer>> {

        int state;

        @Override
        public Streamer<Streamable<Integer>> stream(StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            if (state < 2) {
                state++;
                return CompletableFuture.completedFuture(true);
            }
            return CompletableFuture.completedFuture(false);
        }

        @Override
        public Streamable<Integer> current() {
            return state == 1 ? Streamable.just(1) : null;
        }

        @Override
        public CompletionStage<Void> finish() {
            return Streamer.FINISHED;
        }
    }
}
