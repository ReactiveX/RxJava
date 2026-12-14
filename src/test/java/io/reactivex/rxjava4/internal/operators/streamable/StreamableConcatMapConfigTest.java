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

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.processors.DispatchStreamProcessor;
import io.reactivex.rxjava4.schedulers.Schedulers;

public class StreamableConcatMapConfigTest extends StreamableBaseTest {

    /**
     * A single-item inner source whose first {@code next()} waits on a manually
     * completed gate, letting the test freeze the operator mid inner-run.
     */
    static final class GatedInner implements Streamable<Integer>, Streamer<Integer> {

        final CompletableFuture<Void> gate = new CompletableFuture<>();

        final AtomicBoolean nextCalled = new AtomicBoolean();

        final AtomicBoolean settleOnCancel = new AtomicBoolean(true);

        final AtomicBoolean disposed = new AtomicBoolean();

        final AtomicBoolean finished = new AtomicBoolean();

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
            cancellation.add(Disposable.fromRunnable(() -> {
                disposed.set(true);
                if (settleOnCancel.get()) {
                    gate.completeExceptionally(new CancellationException());
                }
            }));
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            if (state == 0) {
                nextCalled.set(true);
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
            finished.set(true);
            state = 2;
            return CompletableFuture.completedFuture(null);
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

    @Test
    public void concatMapConfigNormal() {
        Streamable.range(1, 3)
        .concatMap(v -> Streamable.range(v * 10, 2), new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);
    }

    @Test
    public void concatMapConfigOuterEmpty() {
        Streamable.<Integer>empty()
        .concatMap(v -> Streamable.just(v), new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void concatMapConfigInnerEmpty() {
        Streamable.range(1, 3)
        .concatMap(v -> v == 2 ? Streamable.empty() : Streamable.just(v),
                new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 3);
    }

    @Test
    public void concatMapConfigMapperCrash() {
        Streamable.just(1)
        .concatMap(_ -> {
            throw new TestException();
        }, new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void concatMapConfigNullInner() {
        Streamable.just(1)
        .concatMap(_ -> null, new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void concatMapConfigImmediateInnerError() {
        Streamable.range(1, 3)
        .concatMap(v -> v == 2 ? Streamable.error(new TestException()) : Streamable.just(v * 10),
                new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10);
    }

    @Test
    public void concatMapConfigEndDelaysInnerError() {
        Streamable.range(1, 3)
        .concatMap(v -> v == 2 ? Streamable.error(new TestException()) : Streamable.just(v * 10),
                StandardBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 30);
    }

    @Test
    public void concatMapConfigImmediateStopsAtUpstreamError() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();
        var gated = new GatedInner(10);

        var ts = dsp.concatMap(v -> v == 1 ? gated : Streamable.just(v * 10),
                new StandardBufferedConfig(ErrorMode.IMMEDIATE, 4))
        .test();

        awaitStreamers(dsp, 1000);

        dsp.next(1).toCompletableFuture().join();
        dsp.next(2).toCompletableFuture().join();
        dsp.finish(new TestException("outer")).toCompletableFuture().join();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class)
        .assertValueCount(0);

        gated.release();
    }

    @Test
    public void concatMapConfigBoundaryWaitsForInner() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();
        var gated = new GatedInner(10);

        var ts = dsp.concatMap(v -> v == 1 ? gated : Streamable.just(v * 10),
                StandardBufferedConfig.DELAY_ERRORS_BOUNDARY)
        .test();

        awaitStreamers(dsp, 1000);

        dsp.next(1).toCompletableFuture().join();
        dsp.next(2).toCompletableFuture().join();
        dsp.finish(new TestException("outer")).toCompletableFuture().join();

        ts.assertNotComplete();
        ts.assertNoErrors();
        ts.assertValueCount(0);

        gated.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10);
    }

    @Test
    public void concatMapConfigEndDrainsBufferedItemsAfterUpstreamError() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();
        var gated = new GatedInner(10);

        var ts = dsp.concatMap(v -> v == 1 ? gated : Streamable.just(v * 10),
                StandardBufferedConfig.DELAY_ERRORS)
        .test();

        awaitStreamers(dsp, 1000);

        dsp.next(1).toCompletableFuture().join();
        dsp.next(2).toCompletableFuture().join();
        dsp.finish(new TestException("outer")).toCompletableFuture().join();

        ts.assertNotComplete();
        ts.assertValueCount(0);

        gated.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 20);
    }

    private static void awaitPulls(CountingSource source, int expected) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (source.pulls.get() < expected && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
    }

    @Test
    public void concatMapConfigBufferSizeLimitsLookahead() throws Throwable {
        var source = new CountingSource(10);
        var gated = new GatedInner(100);

        var ts = source.concatMap(v -> v == 1 ? gated : Streamable.just(v * 10),
                new StandardBufferedConfig(ErrorMode.IMMEDIATE, 4))
        .test();

        awaitPulls(source, 4);
        assertEquals(4, source.pulls.get(), "Lookahead exceeded the bufferSize budget");

        gated.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertValueCount(10)
        .assertNoErrors()
        .assertComplete();
    }

    @Test
    public void concatMapConfigNoLookaheadWithBufferSizeOne() throws Throwable {
        var source = new CountingSource(10);
        var gated = new GatedInner(100);

        var ts = source.concatMap(v -> v == 1 ? gated : Streamable.just(v * 10),
                new StandardBufferedConfig(ErrorMode.IMMEDIATE, 1))
        .test();

        awaitPulls(source, 1);
        assertEquals(1, source.pulls.get(), "bufferSize=1 must not pull ahead");

        gated.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertValueCount(10)
        .assertNoErrors()
        .assertComplete();
    }

    @Test
    public void concatMapSchedulerRunsMapperOnScheduler() throws Throwable {
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            var t = new Thread(r, "ConcatMapConfigTestMapper");
            t.setDaemon(true);
            return t;
        });
        try {
            var mapperThread = new AtomicReference<Thread>();
            var mapped = new CountDownLatch(1);

            var ts = Streamable.range(1, 3)
            .concatMap(v -> {
                mapperThread.compareAndSet(null, Thread.currentThread());
                mapped.countDown();
                return Streamable.just(v * 10);
            }, Schedulers.from(executor), new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2))
            .test();

            assertTrue(mapped.await(5, TimeUnit.SECONDS), "The mapper never ran");
            var workerThread = mapperThread.get();
            assertTrue(workerThread != Thread.currentThread(), "The mapper ran on the test thread: " + workerThread);

            ts.awaitDone(5, TimeUnit.SECONDS)
            .assertResult(10, 20, 30);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void concatMapIterableConfigNormal() {
        Streamable.range(1, 3)
        .concatMapIterable(v -> List.of(v, v * 10), new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 10, 2, 20, 3, 30);
    }

    @Test
    public void concatMapIterableConfigInnerEmpty() {
        Streamable.range(1, 3)
        .concatMapIterable(v -> v == 2 ? List.<Integer>of() : List.<Integer>of(v),
                new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 3);
    }

    @Test
    public void concatMapIterableConfigMapperCrash() {
        Streamable.just(1)
        .concatMapIterable(_ -> {
            throw new TestException();
        }, StandardBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void concatMapConfigNullChecks() {
        var config = new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2);

        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMap(null, config));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMap(v -> Streamable.just(v), (StandardBufferedConfig)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMap(null, Schedulers.single(), config));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMap(v -> Streamable.just(v), (Scheduler)null, config));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMap(v -> Streamable.just(v), Schedulers.single(), (StandardBufferedConfig)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapIterable(null, config));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapIterable(v -> List.of(v), (StandardBufferedConfig)null));
    }

    @Test
    public void concatMapConfigHasSource() {
        var source = Streamable.range(1, 5);

        var operator = source.concatMap(v -> Streamable.just(v), StandardBufferedConfig.DEFAULT);

        assertTrue(operator instanceof HasUpstreamStreamableSource<?> huss && source == huss.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + operator);
    }

    @Test
    public void concatMapStreamConfigNormal() {
        Streamable.range(1, 3)
        .concatMapStream(v -> Stream.of(v * 10), new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);
    }

    @Test
    public void finishFinishesActiveInner() throws Throwable {
        var gated = new GatedInner(1);

        var streamer = Streamable.just(1)
        .concatMap(v -> gated, StandardBufferedConfig.DEFAULT)
        .stream(new CompositeDisposable());

        awaitCondition(true, gated.nextCalled::get, 5000);

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertTrue(gated.disposed.get(), "The active inner must be disposed on finish");
        assertTrue(gated.finished.get(), "The active inner must be finished on finish");
    }

    @Test
    public void cancelUnblocksPendingInner() throws Throwable {
        var gated = new GatedInner(1);
        gated.settleOnCancel.set(false);

        var ts = Streamable.just(1)
        .concatMap(v -> gated, StandardBufferedConfig.DEFAULT)
        .test();

        awaitCondition(true, gated.nextCalled::get, 5000);

        ts.cancel();
        ts.assertNotComplete();

        awaitCondition(true, gated.disposed::get, 5000);
        awaitCondition(true, gated.finished::get, 5000);
    }
}
