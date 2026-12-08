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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Supplier;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableBufferBoundaryTest extends StreamableBaseTest {

    @Test
    public void boundaryNeverEmitsSingleFlush() {
        Streamable.range(1, 5)
        .buffer(Streamable.<Integer>never())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2, 3, 4, 5));
    }

    @Test
    public void boundaryTimedMarkers() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 8, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .buffer(Streamable.intervalRange(1, Long.MAX_VALUE, 120, 120, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(List.of(1L, 2L, 3L), List.of(4L, 5L), List.of(6L, 7L, 8L));
    }

    @Test
    public void boundaryEmptyMainFlushesEmptyBuffer() {
        Streamable.<Integer>empty()
        .buffer(Streamable.<Integer>never())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.<Integer>of());
    }

    @Test
    public void boundaryCompletionCompletesMainAndFlushes() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .buffer(Streamable.intervalRange(1, 2, 120, 50, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(List.of(1L, 2L), List.<Long>of(), List.<Long>of());
    }

    @Test
    public void boundaryWithInitialCapacity() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 8, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .buffer(Streamable.intervalRange(1, Long.MAX_VALUE, 120, 120, TimeUnit.MILLISECONDS, scheduler), 16)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(List.of(1L, 2L, 3L), List.of(4L, 5L), List.of(6L, 7L, 8L));
    }

    @Test
    public void boundaryInitialCapacityInvalid() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).buffer(Streamable.<Integer>never(), 0));
    }

    @Test
    public void boundaryNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer((Streamable<Integer>)null));
    }

    @Test
    public void boundaryInitialCapacityOverloadNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer((Streamable<Integer>)null, 1));
    }

    @Test
    public void boundarySupplierOverloadNullSupplier() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer(Streamable.<Integer>never(), (Supplier<List<Integer>>)null));
    }

    @Test
    public void boundarySupplierCustomCollection() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 8, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .buffer(Streamable.intervalRange(1, Long.MAX_VALUE, 120, 120, TimeUnit.MILLISECONDS, scheduler), ((Supplier<Set<Long>>)() -> new LinkedHashSet<>()))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.awaitDone(5, TimeUnit.SECONDS);
        to.assertValueCount(3);
        var values = to.values();

        for (var value : values) {
            assertInstanceOf(LinkedHashSet.class, value);
        }
        assertEquals(List.of(1L, 2L, 3L), new ArrayList<>(values.get(0)));
        assertEquals(List.of(4L, 5L), new ArrayList<>(values.get(1)));
        assertEquals(List.of(6L, 7L, 8L), new ArrayList<>(values.get(2)));
        to.assertComplete();
    }

    @Test
    public void initialSupplierCrashFailsImmediately() {
        Supplier<List<Integer>> crashingSupplier = () -> {
            throw new TestException("supplier");
        };

        Streamable.range(1, 5)
        .buffer(Streamable.<Integer>never(), crashingSupplier)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void initialSupplierNullFailsImmediately() {
        Streamable.range(1, 5)
        .buffer(Streamable.<Integer>never(), () -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void swapSupplierCrashFailsSequence() {
        var scheduler = new TestScheduler();

        AtomicInteger calls = new AtomicInteger();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .buffer(Streamable.intervalRange(1, Long.MAX_VALUE, 150, 150, TimeUnit.MILLISECONDS, scheduler), () -> {
            if (calls.getAndIncrement() == 0) {
                return new ArrayList<Long>();
            }
            throw new TestException("supplier");
        })
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void boundaryErrorFailsMain() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .buffer(Streamable.intervalRange(1, 1, 150, 1, TimeUnit.MILLISECONDS, scheduler)
                .map(_ -> {
                    throw new TestException("boundary");
                }))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void mainErrorFailsSequence() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .map(v -> {
            if (v == 3) {
                throw new TestException("main");
            }
            return v;
        })
        .buffer(Streamable.intervalRange(1, Long.MAX_VALUE, 50, 50, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class, List.of(1L), List.of(2L), List.<Long>of());
    }
}
