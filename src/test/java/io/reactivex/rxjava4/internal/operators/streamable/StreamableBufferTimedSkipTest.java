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

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Supplier;
import io.reactivex.rxjava4.schedulers.Schedulers;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableBufferTimedSkipTest extends StreamableBaseTest {

    @Test
    public void timedSkipMarkers() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 16, 0, 41, TimeUnit.MILLISECONDS, scheduler)
        .buffer(150, 100, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(
                List.of(1L, 2L, 3L, 4L),
                List.of(4L, 5L, 6L, 7L),
                List.of(6L, 7L, 8L, 9L),
                List.of(9L, 10L, 11L),
                List.of(11L, 12L, 13L, 14L),
                List.of(14L, 15L, 16L),
                List.of(16L));
    }

    @Test
    public void timedSkipEqualWindowsBehavesLikeExact() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 8, 0, 45, TimeUnit.MILLISECONDS, scheduler)
        .buffer(100, 100, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(
                List.of(1L, 2L, 3L),
                List.of(4L, 5L),
                List.of(6L, 7L),
                List.of(8L));
    }

    @Test
    public void timedSkipEmptyFlushesSingleEmptyBuffer() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>empty()
        .buffer(150, 100, TimeUnit.MILLISECONDS, scheduler)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.<Integer>of());
    }

    @Test
    public void timedSkipErrorDropsOpenBuffers() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 41, TimeUnit.MILLISECONDS, scheduler)
        .map(v -> {
            if (v == 2) {
                throw new TestException("error");
            }
            return v;
        })
        .buffer(150, 100, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void timedSkipDefaultSchedulerFlush() {
        Streamable.range(1, 5)
        .buffer(100, 100, TimeUnit.MILLISECONDS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2, 3, 4, 5));
    }

    @Test
    public void timedSkipCustomSupplier() {
        var scheduler = new TestScheduler();

        Supplier<List<Integer>> linkedListSupplier = java.util.LinkedList<Integer>::new;

        Streamable.range(1, 5)
        .buffer(150, 100, TimeUnit.MILLISECONDS, scheduler, linkedListSupplier)
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2, 3, 4, 5));
    }

    @Test
    public void timedSkipSupplierNullBufferFails() {
        var scheduler = new TestScheduler();

        Streamable.range(1, 5)
        .buffer(150, 100, TimeUnit.MILLISECONDS, scheduler, () -> null)
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void timedSkipSupplierCrashOnSwapFailsSequence() {
        var scheduler = new TestScheduler();

        var calls = new AtomicInteger();

        Supplier<List<Integer>> supplier = () -> {
            if (calls.getAndIncrement() == 0) {
                return new java.util.ArrayList<>();
            }
            throw new TestException("supplier");
        };

        var to = Streamable.<Integer>never()
        .buffer(150, 100, TimeUnit.MILLISECONDS, scheduler, supplier)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void timedSkipNoItemsEmitsEmptyBuffers() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
        .buffer(150, 100, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(500, TimeUnit.MILLISECONDS);

        to.assertValueCount(4);
        for (var value : to.values()) {
            assertEquals(List.of(), value);
        }
        to.assertNotComplete();
    }

    @Test
    public void timedSkipUnitNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer(1, 2, (TimeUnit)null));
    }

    @Test
    public void timedSkipSchedulerNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer(1, 2, TimeUnit.MILLISECONDS, null));
    }

    @Test
    public void timedSkipSupplierNull() {
        assertThrows(NullPointerException.class, () ->
            Streamable.range(1, 5).buffer(1, 2, TimeUnit.MILLISECONDS, Schedulers.single(), null));
    }
}
