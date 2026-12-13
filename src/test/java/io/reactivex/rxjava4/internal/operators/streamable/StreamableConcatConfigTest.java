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

import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.disposables.DisposableStreamerCancellation;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.CompositeException;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.processors.DispatchStreamProcessor;

public class StreamableConcatConfigTest extends StreamableBaseTest {

    /**
     * A single-item inner source whose first {@code next()} waits on a manually
     * completed gate, letting the test freeze the operator mid inner-run.
     */
    static final class GatedInner implements Streamable<Integer>, Streamer<Integer> {

        final CompletableFuture<Void> gate = new CompletableFuture<>();

        private final int item;

        private int state;

        GatedInner(int item) {
            this.item = item;
        }

        void release() {
            gate.complete(null);
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            if (state == 0) {
                return gate.thenApply(_ -> {
                    state = 1;
                    return true;
                });
            }
            return CompletableFuture.completedFuture(false);
        }

        @Override
        public Integer current() {
            return item;
        }

        @Override
        public CompletionStage<Void> finish() {
            state = 2;
            return CompletableFuture.completedFuture(null);
        }
    }

    /**
     * An iterable of sources whose {@code iterator.next()} calls are counted so the
     * tests can observe how far ahead the outer sequence was consumed. The iterable
     * is its own single-use iterator.
     */
    static final class CountingIterable implements Iterable<Streamable<Integer>>, Iterator<Streamable<Integer>> {

        final AtomicInteger nexts = new AtomicInteger();

        final Iterator<Streamable<Integer>> it;

        @SafeVarargs
        CountingIterable(Streamable<Integer>... items) {
            this.it = List.of(items).iterator();
        }

        @Override
        public Iterator<Streamable<Integer>> iterator() {
            return this;
        }

        @Override
        public boolean hasNext() {
            return it.hasNext();
        }

        @Override
        public Streamable<Integer> next() {
            nexts.incrementAndGet();
            return it.next();
        }
    }

    /**
     * An outer source that serves the given number of inner sources, the first of them
     * gate-blocked, and counts how many times it was pulled ahead.
     */
    static final class CountingOuter implements Streamable<Streamable<Integer>> {

        final AtomicInteger pulls = new AtomicInteger();

        final int count;

        final GatedInner gated;

        CountingOuter(int count, GatedInner gated) {
            this.count = count;
            this.gated = gated;
        }

        @Override
        public Streamer<Streamable<Integer>> stream(StreamerCancellation cancellation) {
            return new CountingOuterStreamer();
        }

        final class CountingOuterStreamer implements Streamer<Streamable<Integer>> {

            int index;

            @Override
            public CompletionStage<Boolean> next() {
                if (index >= count) {
                    return CompletableFuture.completedFuture(false);
                }
                pulls.incrementAndGet();
                index++;
                return CompletableFuture.completedFuture(true);
            }

            @Override
            public Streamable<Integer> current() {
                return index == 1 ? gated : Streamable.just((index - 1) * 10);
            }

            @Override
            public CompletionStage<Void> finish() {
                return FINISHED;
            }
        }
    }

    /**
     * An inner source that counts how many times it was started.
     */
    static final class CountingInner implements Streamable<Integer> {

        final AtomicInteger started = new AtomicInteger();

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            started.incrementAndGet();
            return Streamable.just(9).stream(cancellation);
        }
    }

    /**
     * An outer source serving one real inner, then a {@code null} inner source, then completion.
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
            return FINISHED;
        }
    }

    static Streamable<Integer> errorSource() {
        return Streamable.error(new TestException("inner"));
    }

    @Test
    public void iterableConfigStreamsSequentially() {
        Streamable.concat(List.of(Streamable.just(1, 2), Streamable.just(3), Streamable.just(4)),
                new StandardBufferedConfig(ErrorMode.IMMEDIATE, 8))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4);
    }

    @Test
    public void streamableConfigStreamsSequentially() throws Throwable {
        var outer = new DispatchStreamProcessor<Streamable<Integer>>();

        var ts = Streamable.concat(outer, new StandardBufferedConfig(ErrorMode.IMMEDIATE, 8))
                .test();

        awaitStreamers(outer, 1000);

        outer.next(Streamable.just(1)).toCompletableFuture().join();
        outer.next(Streamable.just(2)).toCompletableFuture().join();
        outer.next(Streamable.just(3)).toCompletableFuture().join();
        outer.finish(null).toCompletableFuture().join();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void iterableConfigBufferSizeOneLimitsLookahead() throws Throwable {
        var gated = new GatedInner(100);
        var iterable = new CountingIterable(gated, Streamable.just(10), Streamable.just(20));

        var ts = Streamable.concat(iterable, new StandardBufferedConfig(ErrorMode.IMMEDIATE, 1))
                .test();

        awaitPulls(iterable.nexts, 1);
        assertEquals(1, iterable.nexts.get(), "Lookahead exceeded the bufferSize budget");

        gated.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(100, 10, 20);

        assertEquals(3, iterable.nexts.get(), "All sources should have been consumed eventually");
    }

    @Test
    public void streamableConfigBufferSizeBoundsLookahead() throws Throwable {
        var gated = new GatedInner(100);
        var outer = new CountingOuter(4, gated);

        var ts = Streamable.concat(outer, new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2))
                .test();

        awaitPulls(outer.pulls, 2);
        assertEquals(2, outer.pulls.get(), "Lookahead exceeded the bufferSize budget");

        gated.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(100, 10, 20, 30);

        assertEquals(4, outer.pulls.get(), "All sources should have been consumed eventually");
    }

    @Test
    public void iterableConfigImmediateErrorSkipsBufferedSources() throws Throwable {
        var third = new CountingInner();

        Streamable.concat(List.of(Streamable.just(1), errorSource(), third),
                new StandardBufferedConfig(ErrorMode.IMMEDIATE, 8))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);

        assertEquals(0, third.started.get(), "The source after the failure must not start");
    }

    @Test
    public void streamableConfigImmediateErrorSkipsBufferedSources() throws Throwable {
        var outer = new DispatchStreamProcessor<Streamable<Integer>>();
        var third = new CountingInner();

        var ts = Streamable.concat(outer, new StandardBufferedConfig(ErrorMode.IMMEDIATE, 8))
                .test();

        awaitStreamers(outer, 1000);

        outer.next(Streamable.just(1)).toCompletableFuture().join();
        outer.next(errorSource()).toCompletableFuture().join();
        outer.next(third).toCompletableFuture().join();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);

        assertEquals(0, third.started.get(), "The buffered source after the failure must not start");
    }

    @Test
    public void streamableConfigImmediateStopsAtOuterError() throws Throwable {
        var outer = new DispatchStreamProcessor<Streamable<Integer>>();
        var gated = new GatedInner(10);

        var ts = Streamable.concat(outer, new StandardBufferedConfig(ErrorMode.IMMEDIATE, 4))
                .test();

        awaitStreamers(outer, 1000);

        outer.next(gated).toCompletableFuture().join();
        outer.finish(new TestException("outer")).toCompletableFuture().join();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class)
        .assertValueCount(0);

        gated.release();
    }

    @Test
    public void streamableConfigBoundaryWaitsForInner() throws Throwable {
        var outer = new DispatchStreamProcessor<Streamable<Integer>>();
        var gated = new GatedInner(10);

        var ts = Streamable.concat(outer, StandardBufferedConfig.DELAY_ERRORS_BOUNDARY)
                .test();

        awaitStreamers(outer, 1000);

        outer.next(gated).toCompletableFuture().join();
        outer.finish(new TestException("outer")).toCompletableFuture().join();

        ts.assertNotComplete();
        ts.assertNoErrors();
        ts.assertValueCount(0);

        gated.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10);
    }

    @Test
    public void streamableConfigEndDrainsBufferedSourcesAfterOuterError() throws Throwable {
        var outer = new DispatchStreamProcessor<Streamable<Integer>>();
        var gated = new GatedInner(10);

        var ts = Streamable.concat(outer, StandardBufferedConfig.DELAY_ERRORS)
                .test();

        awaitStreamers(outer, 1000);

        outer.next(gated).toCompletableFuture().join();
        outer.next(Streamable.just(20)).toCompletableFuture().join();
        outer.finish(new TestException("outer")).toCompletableFuture().join();

        ts.assertNotComplete();
        ts.assertValueCount(0);

        gated.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 20);
    }

    @Test
    public void iterableConfigEndDelaysInnerError() {
        Streamable.concat(List.of(Streamable.just(1), errorSource(), Streamable.just(3)),
                StandardBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1, 3);
    }

    @Test
    public void iterableConfigEndCompositesMultipleErrors() {
        var ts = Streamable.concat(List.of(errorSource(), errorSource()),
                StandardBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        var errors = ts.errors();
        assertEquals(1, errors.size());
        var composite = (CompositeException) errors.get(0);
        assertEquals(2, composite.size());
        ts.assertNotComplete();
    }

    @Test
    public void iterableConfigEmptyCompletes() {
        Streamable.<Streamable<Integer>>concat(List.of(), StandardBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void streamableConfigEmptyCompletes() {
        Streamable.concat(Streamable.<Streamable<Integer>>empty(), StandardBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void iterableConfigNullElementFailsAtIndex() {
        var ts = Streamable.concat(Arrays.asList(Streamable.just(1), (Streamable<Integer>) null),
                new StandardBufferedConfig(ErrorMode.IMMEDIATE, 1))
                .test()
                .awaitDone(5, TimeUnit.SECONDS);

        var errors = ts.errors();
        assertEquals(1, errors.size());
        var npe = (NullPointerException) errors.get(0);
        assertEquals("Item at index 1 is null.", npe.getMessage());
        ts.assertValues(1);
        ts.assertNotComplete();
    }

    @Test
    public void streamableConfigNullInnerSourceFailsAtStaging() {
        var ts = Streamable.concat(new NullServingOuter(), new StandardBufferedConfig(ErrorMode.IMMEDIATE, 8))
                .test()
                .awaitDone(5, TimeUnit.SECONDS);

        var errors = ts.errors();
        assertEquals(1, errors.size());
        assertTrue(errors.get(0) instanceof NullPointerException);
        ts.assertValueCount(0);
        ts.assertNotComplete();
    }

    @Test
    public void iterableConfigNullParameters() {
        assertThrows(NullPointerException.class, () -> Streamable.concat((Iterable<Streamable<Integer>>) null, StandardBufferedConfig.DELAY_ERRORS));
        assertThrows(NullPointerException.class, () -> Streamable.concat(List.of(Streamable.just(1)), (StandardBufferedConfig) null));
    }

    @Test
    public void streamableConfigNullParameters() {
        assertThrows(NullPointerException.class, () -> Streamable.concat((Streamable<Streamable<Integer>>) null, StandardBufferedConfig.DELAY_ERRORS));
        assertThrows(NullPointerException.class, () -> Streamable.concat(Streamable.<Streamable<Integer>>empty(), (StandardBufferedConfig) null));
    }

    @Test
    public void iterableConfigFinishSettlesWhilePulled() throws Throwable {
        var iterable = new CountingIterable(new GatedInner(100));
        var canceller = DisposableStreamerCancellation.never();

        var streamer = Streamable.concat(iterable, new StandardBufferedConfig(ErrorMode.IMMEDIATE, 4))
                .stream(canceller);

        streamer.next();
        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();
    }

    private static void awaitPulls(AtomicInteger counter, int expected) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (counter.get() < expected && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
    }
}
