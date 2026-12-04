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

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.Schedulers;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableBufferTimedCountTest extends StreamableBaseTest {

    @Test
    public void timedCountRelaysAtMaxSizeMidStream() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 10, 10, TimeUnit.MILLISECONDS, scheduler)
        .buffer(100, TimeUnit.MILLISECONDS, scheduler, 3)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(
                List.of(1L, 2L, 3L),
                List.of(4L, 5L));
    }

    @Test
    public void timedCountRelaysPartialByTimer() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 10, 44, TimeUnit.MILLISECONDS, scheduler)
        .buffer(100, TimeUnit.MILLISECONDS, scheduler, 10)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(
                List.of(1L, 2L, 3L),
                List.of(4L, 5L));
    }

    @Test
    public void timedCountCompletionFlushesPartialBuffer() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 0, 60, TimeUnit.MILLISECONDS, scheduler)
        .buffer(100, TimeUnit.MILLISECONDS, scheduler, 3)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(
                List.of(1L, 2L),
                List.of(3L));
    }

    @Test
    public void timedCountEmptyFlushesEmptyBuffer() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>empty()
        .buffer(100, TimeUnit.MILLISECONDS, scheduler, 2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.<Integer>of());
    }

    @Test
    public void timedCountErrorDropsBuffer() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 10, TimeUnit.MILLISECONDS, scheduler)
        .map(v -> {
            if (v == 3) {
                throw new TestException("error");
            }
            return v;
        })
        .buffer(100, TimeUnit.MILLISECONDS, scheduler, 2)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class, List.of(1L, 2L));
    }

    @Test
    public void timedCountDefaultScheduler() {
        Streamable.range(1, 5)
        .buffer(100, TimeUnit.MILLISECONDS, 2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2), List.of(3, 4), List.of(5));
    }

    @Test
    public void timedCountNoItemsNeverCompletes() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
        .buffer(100, TimeUnit.MILLISECONDS, scheduler, 2)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(450, TimeUnit.MILLISECONDS);

        to.assertValueCount(4);
        for (var value : to.values()) {
            assertEquals(List.of(), value);
        }
        to.assertNotComplete();
    }

    @Test
    public void timedCountZeroRejected() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).buffer(100, TimeUnit.MILLISECONDS, 0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).buffer(100, TimeUnit.MILLISECONDS, Schedulers.single(), -1));
    }

    @Test
    public void timedCountUnitNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer(100, (TimeUnit)null, 2));
    }

    @Test
    public void timedCountSchedulerNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer(100, TimeUnit.MILLISECONDS, null, 2));
    }
}
