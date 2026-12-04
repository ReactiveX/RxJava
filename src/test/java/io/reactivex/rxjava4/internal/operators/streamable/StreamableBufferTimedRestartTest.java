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

public class StreamableBufferTimedRestartTest extends StreamableBaseTest {

    @Test
    public void restartTimerOnMaxSizeRelaysAndRestarts() {
        var scheduler = new TestScheduler();

        Supplier<List<Long>> supplier = java.util.ArrayList<Long>::new;

        var to = Streamable.intervalRange(1, 5, 10, 31, TimeUnit.MILLISECONDS, scheduler)
        .buffer(100, TimeUnit.MILLISECONDS, scheduler, 2, supplier, true)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(
                List.of(1L, 2L),
                List.of(3L, 4L),
                List.of(5L));
    }

    @Test
    public void restartTimerDisabledKeepsPeriodicTick() {
        var scheduler = new TestScheduler();

        Supplier<List<Long>> supplier = java.util.ArrayList<Long>::new;

        var to = Streamable.intervalRange(1, 5, 10, 31, TimeUnit.MILLISECONDS, scheduler)
        .buffer(100, TimeUnit.MILLISECONDS, scheduler, 2, supplier, false)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(
                List.of(1L, 2L),
                List.of(3L),
                List.of(4L, 5L),
                List.<Long>of());
    }

    @Test
    public void restartWithCustomSupplier() {
        Supplier<List<Integer>> linkedListSupplier = java.util.LinkedList<Integer>::new;

        Streamable.range(1, 5)
        .buffer(50, TimeUnit.MILLISECONDS, Schedulers.single(), 2, linkedListSupplier, true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2), List.of(3, 4), List.of(5));
    }

    @Test
    public void restartSupplierCrashOnSizeRelayFailsSequence() {
        var scheduler = new TestScheduler();

        var calls = new AtomicInteger();

        Supplier<List<Long>> supplier = () -> {
            if (calls.getAndIncrement() == 0) {
                return new java.util.ArrayList<Long>();
            }
            throw new TestException("supplier");
        };

        var to = Streamable.intervalRange(1, 5, 0, 10, TimeUnit.MILLISECONDS, scheduler)
        .buffer(100, TimeUnit.MILLISECONDS, scheduler, 1, supplier, true)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void restartCountZeroRejected() {
        assertThrows(IllegalArgumentException.class, () ->
            Streamable.range(1, 5).buffer(100, TimeUnit.MILLISECONDS, Schedulers.single(), 0, java.util.ArrayList<Integer>::new, true));
    }

    @Test
    public void restartCountNegativeRejected() {
        assertThrows(IllegalArgumentException.class, () ->
            Streamable.range(1, 5).buffer(100, TimeUnit.MILLISECONDS, Schedulers.single(), -1, java.util.ArrayList<Integer>::new, false));
    }

    @Test
    public void restartSupplierNullRejected() {
        assertThrows(NullPointerException.class, () ->
            Streamable.range(1, 5).buffer(100, TimeUnit.MILLISECONDS, Schedulers.single(), 2, null, true));
    }

    @Test
    public void restartSchedulerNullRejected() {
        assertThrows(NullPointerException.class, () ->
            Streamable.range(1, 5).buffer(100, TimeUnit.MILLISECONDS, null, 2, java.util.ArrayList<Integer>::new, true));
    }

    @Test
    public void restartUnitNullRejected() {
        assertThrows(NullPointerException.class, () ->
            Streamable.range(1, 5).buffer(100, (TimeUnit)null, Schedulers.single(), 2, java.util.ArrayList<Integer>::new, true));
    }
}
