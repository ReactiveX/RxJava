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

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Supplier;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableBufferOpenCloseTest extends StreamableBaseTest {

    @Test
    public void openCloseOverlappingWindows() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 12, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .buffer(Streamable.intervalRange(1, 2, 120, 60, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(List.of(4L, 5L), List.of(5L, 6L));
    }

    @Test
    public void openCloseSequentialWindows() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 12, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .buffer(Streamable.intervalRange(1, 2, 110, 300, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.timer(80, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(List.of(4L), List.of(10L));
    }

    @Test
    public void mainCompletionFlushesOpenBuffer() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .buffer(Streamable.intervalRange(1, 1, 120, 120, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.<Long>never())
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(List.of(4L, 5L));
    }

    @Test
    public void emptyCloserClosesEmptyBufferImmediately() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 12, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .buffer(Streamable.intervalRange(1, 2, 120, 60, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.<Long>empty())
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(List.of(), List.of());
    }

    @Test
    public void noOpeningsMeansNoValues() {
        Streamable.range(1, 5)
        .buffer(Streamable.<Integer>never(), _ -> Streamable.<Integer>never())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void openingsCompletionCompletesAfterLastBufferCloses() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Long>never()
        .buffer(Streamable.intervalRange(1, 1, 100, 100, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.timer(50, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(List.<Long>of());
    }

    @Test
    public void mainErrorPropagates() {
        Streamable.range(1, 3)
        .concatWith(Streamable.error(new TestException("main")))
        .buffer(Streamable.<Integer>never(), _ -> Streamable.<Integer>never())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void openingsErrorPropagates() {
        Streamable.range(1, 5)
        .concatWith(Streamable.never())
        .buffer(Streamable.just(1).concatWith(Streamable.<Integer>error(new TestException("openings"))),
                _ -> Streamable.timer(100, TimeUnit.MILLISECONDS))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void closerErrorPropagates() {
        Streamable.range(1, 5)
        .concatWith(Streamable.never())
        .buffer(Streamable.just(1), _ -> Streamable.<Integer>error(new TestException("closer")))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void bufferSupplierCrashFails() {
        Supplier<List<Integer>> crashingSupplier = () -> {
            throw new TestException("supplier");
        };

        var cancelled = new AtomicBoolean();

        Streamable.<Integer>never()
        .doOnCancel(() -> cancelled.set(true))
        .buffer(Streamable.just(1), _ -> Streamable.timer(100, TimeUnit.MILLISECONDS), crashingSupplier)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertTrue(cancelled.get());
    }

    @Test
    public void closingIndicatorMapperNullResultFails() {
        Streamable.range(1, 5)
        .concatWith(Streamable.never())
        .buffer(Streamable.just(1), (io.reactivex.rxjava4.functions.Function<Integer, Streamable<Integer>>) _ -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void customCollectionSupplier() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 12, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .buffer(Streamable.intervalRange(1, 2, 120, 60, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler),
                ((Supplier<Set<Long>>)() -> new LinkedHashSet<>()))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.awaitDone(5, TimeUnit.SECONDS);
        to.assertValueCount(2);
        var values = to.values();

        for (var value : values) {
            assertInstanceOf(LinkedHashSet.class, value);
        }
        assertEquals(List.of(4L, 5L), new ArrayList<>(values.get(0)));
        assertEquals(List.of(5L, 6L), new ArrayList<>(values.get(1)));
        to.assertComplete();
    }

    @Test
    public void nullOpeningIndicator() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer((Streamable<Integer>)null, o -> Streamable.just(o)));
    }

    @Test
    public void nullClosingIndicator() {
        assertThrows(NullPointerException.class,
                () -> Streamable.range(1, 5).buffer(Streamable.just(1), (io.reactivex.rxjava4.functions.Function<Integer, Streamable<Integer>>)null));
    }

    @Test
    public void supplierOverloadNullArguments() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer((Streamable<Integer>)null, o -> Streamable.just(o), () -> new ArrayList<Integer>()));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer(Streamable.just(1), null, () -> new ArrayList<Integer>()));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer(Streamable.just(1), o -> Streamable.just(o), null));
    }

    @Test
    public void finishFinishesOpenCloser() throws Throwable {
        var upstream = new GatedUpstream(new CompletableFuture<>());
        var closer = new GatedCloser(new CompletableFuture<>());

        var streamer = upstream.buffer(
        Streamable.just("open"),
        _ -> closer,
        () -> new ArrayList<Integer>()
        ).stream(new CompositeDisposable());

        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!closer.nextCalled.get() && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertTrue(closer.disposed.get(), "The active closer must be disposed on finish");
        assertTrue(closer.finished.get(), "The active closer must be finished on finish");
    }

    /**
     * An upstream whose first pull parks on the gate indefinitely, keeping the opened
     * buffer alive; finishing the source is the only way that pending pull ever settles.
     */
    static final class GatedUpstream implements Streamable<Integer> {

        final CompletableFuture<Void> gate;

        final AtomicBoolean disposed = new AtomicBoolean();

        GatedUpstream(CompletableFuture<Void> gate) {
            this.gate = gate;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            cancellation.add(Disposable.fromRunnable(() -> disposed.set(true)));
            return new Upstream();
        }

        final class Upstream implements Streamer<Integer> {

            @Override
            public CompletionStage<Boolean> next() {
                return gate.thenApply(_ -> true);
            }

            @Override
            public Integer current() {
                return 1;
            }

            @Override
            public CompletionStage<Void> finish() {
                return CompletableFuture.completedFuture(null);
            }
        }
    }

    /**
     * A closing indicator whose first pull parks on the gate indefinitely; finishing the
     * source is the only way that pending pull ever settles.
     */
    static final class GatedCloser implements Streamable<Integer> {

        final CompletableFuture<Void> gate;

        final AtomicBoolean nextCalled = new AtomicBoolean();

        final AtomicBoolean disposed = new AtomicBoolean();

        final AtomicBoolean finished = new AtomicBoolean();

        GatedCloser(CompletableFuture<Void> gate) {
            this.gate = gate;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            cancellation.add(Disposable.fromRunnable(() -> disposed.set(true)));
            return new Closer();
        }

        final class Closer implements Streamer<Integer> {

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
}
