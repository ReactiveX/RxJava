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
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.observers.BaseTestConsumer;
import io.reactivex.rxjava4.schedulers.Schedulers;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableWindowTimedTest extends StreamableBaseTest {

    static <T> List<List<T>> completed(BaseTestConsumer<Streamable<T>, ?> to) {
        to.assertNoErrors()
        .assertComplete();
        return drained(to.values());
    }

    static <T> List<List<T>> drained(List<? extends Streamable<T>> windows) {
        List<List<T>> result = new ArrayList<>();
        for (var window : windows) {
            result.add(window.toList().blockingGet());
        }
        return result;
    }

    static void assertAllEmptyWindows(int expectedCount, List<? extends Streamable<?>> windows) {
        assertEquals(expectedCount, windows.size());
        for (var window : windows) {
            assertTrue(window.toList().blockingGet().isEmpty());
        }
    }

    // -------------------------------------------------------------------------------------------
    // window(timespan, unit) and window(timespan, unit, scheduler)

    @Test
    public void timedMarkers() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 8, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .window(120, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L, 3L), List.of(4L, 5L), List.of(6L, 7L, 8L)), completed(to));
    }

    @Test
    public void timedEmptyMainFlushesEmptyWindow() {
        var scheduler = new TestScheduler();

        assertEquals(List.of(List.of()), completed(Streamable.<Integer>empty()
                .window(1, TimeUnit.MINUTES, scheduler)
                .test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void timedErrorDropsWindow() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>error(new TestException("error"))
        .window(1, TimeUnit.MINUTES, scheduler)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void timedErrorAfterClosedWindow() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .map(v -> {
            if (v == 3) {
                throw new TestException("error");
            }
            return v;
        })
        .window(150, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L)), drained(to.values()));
        to.assertError(TestException.class)
        .assertNotComplete();
    }

    @Test
    public void timedNoItemsEmitsEmptyWindows() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
        .window(100, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(450, TimeUnit.MILLISECONDS);

        assertAllEmptyWindows(4, to.values());
        to.assertNotComplete();
    }

    @Test
    public void timedDefaultSchedulerFlush() {
        assertEquals(List.of(List.of(1, 2, 3, 4, 5)), completed(Streamable.range(1, 5)
                .window(100, TimeUnit.MILLISECONDS)
                .test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void timedDefaultSchedulerError() {
        Streamable.<Integer>error(new TestException("error"))
        .window(1, TimeUnit.MINUTES)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void timedUnitNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window(1, (TimeUnit)null));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window(1, (TimeUnit)null, Schedulers.single()));
    }

    @Test
    public void timedSchedulerNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window(1, TimeUnit.MILLISECONDS, null));
    }

    @Test
    public void timedWindowHandedOutResolved() throws Throwable {
        var scheduler = new TestScheduler();
        var cancellation = new CompositeDisposable();
        try {
            var streamer = Streamable.intervalRange(1, 10, 10, 50, TimeUnit.MILLISECONDS, scheduler)
            .window(100, TimeUnit.MILLISECONDS, scheduler)
            .stream(cancellation);

            var firstPull = streamer.next().toCompletableFuture();
            assertFalse(firstPull.isDone(), "no window before the first timespan elapsed");

            scheduler.advanceTimeBy(150, TimeUnit.MILLISECONDS);

            assertTrue(firstPull.get(5, TimeUnit.SECONDS), "the first window is handed out");
            var first = streamer.current();
            assertEquals(List.of(1L, 2L), first.toList().blockingGet());
            assertEquals(List.of(1L, 2L), first.toList().blockingGet(), "a window can be consumed again");
        } finally {
            cancellation.dispose();
        }
    }

    // -------------------------------------------------------------------------------------------
    // window(timespan, timeskip, unit) and window(timespan, timeskip, unit, scheduler)

    @Test
    public void timedSkipMarkers() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 16, 0, 41, TimeUnit.MILLISECONDS, scheduler)
        .window(150, 100, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(
                List.of(1L, 2L, 3L, 4L),
                List.of(4L, 5L, 6L, 7L),
                List.of(6L, 7L, 8L, 9L),
                List.of(9L, 10L, 11L),
                List.of(11L, 12L, 13L, 14L),
                List.of(14L, 15L, 16L),
                List.of(16L)), completed(to));
    }

    @Test
    public void timedSkipEqualWindowsBehavesLikeExact() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 8, 0, 45, TimeUnit.MILLISECONDS, scheduler)
        .window(100, 100, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L, 3L), List.of(4L, 5L), List.of(6L, 7L), List.of(8L)), completed(to));
    }

    @Test
    public void timedSkipEmptyFlushesSingleEmptyWindow() {
        var scheduler = new TestScheduler();

        assertEquals(List.of(List.of()), completed(Streamable.<Integer>empty()
                .window(150, 100, TimeUnit.MILLISECONDS, scheduler)
                .test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void timedSkipErrorDropsOpenWindows() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 41, TimeUnit.MILLISECONDS, scheduler)
        .map(v -> {
            if (v == 2) {
                throw new TestException("error");
            }
            return v;
        })
        .window(150, 100, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void timedSkipNoItemsEmitsEmptyWindows() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
        .window(150, 100, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(500, TimeUnit.MILLISECONDS);

        assertAllEmptyWindows(4, to.values());
        to.assertNotComplete();
    }

    @Test
    public void timedSkipDefaultSchedulerFlush() {
        assertEquals(List.of(List.of(1, 2, 3, 4, 5)), completed(Streamable.range(1, 5)
                .window(100, 100, TimeUnit.MILLISECONDS)
                .test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void timedSkipDefaultSchedulerError() {
        Streamable.<Integer>error(new TestException("error"))
        .window(1, 2, TimeUnit.MINUTES)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void timedSkipUnitNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window(1, 2, (TimeUnit)null));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window(1, 2, (TimeUnit)null, Schedulers.single()));
    }

    @Test
    public void timedSkipSchedulerNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window(1, 2, TimeUnit.MILLISECONDS, null));
    }

    // -------------------------------------------------------------------------------------------
    // window(timespan, timeskip, unit, scheduler, bufferSize)

    @Test
    public void timedSkipCapacityMarkers() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 16, 0, 41, TimeUnit.MILLISECONDS, scheduler)
        .window(150, 100, TimeUnit.MILLISECONDS, scheduler, 16)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(
                List.of(1L, 2L, 3L, 4L),
                List.of(4L, 5L, 6L, 7L),
                List.of(6L, 7L, 8L, 9L),
                List.of(9L, 10L, 11L),
                List.of(11L, 12L, 13L, 14L),
                List.of(14L, 15L, 16L),
                List.of(16L)), completed(to));
    }

    @Test
    public void timedSkipCapacityIsNotALimit() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 16, 0, 41, TimeUnit.MILLISECONDS, scheduler)
        .window(150, 100, TimeUnit.MILLISECONDS, scheduler, 2)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(
                List.of(1L, 2L, 3L, 4L),
                List.of(4L, 5L, 6L, 7L),
                List.of(6L, 7L, 8L, 9L),
                List.of(9L, 10L, 11L),
                List.of(11L, 12L, 13L, 14L),
                List.of(14L, 15L, 16L),
                List.of(16L)), completed(to));
    }

    @Test
    public void timedSkipCapacityErrorDropsOpenWindows() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 41, TimeUnit.MILLISECONDS, scheduler)
        .map(v -> {
            if (v == 2) {
                throw new TestException("error");
            }
            return v;
        })
        .window(150, 100, TimeUnit.MILLISECONDS, scheduler, 16)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void timedSkipCapacityZeroRejected() {
        assertThrows(IllegalArgumentException.class, () ->
            Streamable.range(1, 5).window(1, 2, TimeUnit.MILLISECONDS, Schedulers.single(), 0));
        assertThrows(IllegalArgumentException.class, () ->
            Streamable.range(1, 5).window(1, 2, TimeUnit.MILLISECONDS, Schedulers.single(), -1));
    }

    @Test
    public void timedSkipCapacityUnitNull() {
        assertThrows(NullPointerException.class, () ->
            Streamable.range(1, 5).window(1, 2, (TimeUnit)null, Schedulers.single(), 16));
    }

    @Test
    public void timedSkipCapacitySchedulerNull() {
        assertThrows(NullPointerException.class, () ->
            Streamable.range(1, 5).window(1, 2, TimeUnit.MILLISECONDS, null, 16));
    }

    // -------------------------------------------------------------------------------------------
    // window(timespan, unit, count) and window(timespan, unit, scheduler, count)

    @Test
    public void timedCountRelaysAtMaxSizeMidStream() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 10, 10, TimeUnit.MILLISECONDS, scheduler)
        .window(100, TimeUnit.MILLISECONDS, scheduler, 3)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L, 3L), List.of(4L, 5L)), completed(to));
    }

    @Test
    public void timedCountRelaysPartialByTimer() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 10, 44, TimeUnit.MILLISECONDS, scheduler)
        .window(100, TimeUnit.MILLISECONDS, scheduler, 10)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L, 3L), List.of(4L, 5L)), completed(to));
    }

    @Test
    public void timedCountCompletionFlushesPartialWindow() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 0, 60, TimeUnit.MILLISECONDS, scheduler)
        .window(100, TimeUnit.MILLISECONDS, scheduler, 3)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L), List.of(3L)), completed(to));
    }

    @Test
    public void timedCountEmptyFlushesEmptyWindow() {
        var scheduler = new TestScheduler();

        assertEquals(List.of(List.of()), completed(Streamable.<Integer>empty()
                .window(100, TimeUnit.MILLISECONDS, scheduler, 2)
                .test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void timedCountErrorDropsWindow() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 10, TimeUnit.MILLISECONDS, scheduler)
        .map(v -> {
            if (v == 3) {
                throw new TestException("error");
            }
            return v;
        })
        .window(100, TimeUnit.MILLISECONDS, scheduler, 2)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L)), drained(to.values()));
        to.assertError(TestException.class)
        .assertNotComplete();
    }

    @Test
    public void timedCountNoItemsNeverCompletes() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
        .window(100, TimeUnit.MILLISECONDS, scheduler, 2)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(450, TimeUnit.MILLISECONDS);

        assertAllEmptyWindows(4, to.values());
        to.assertNotComplete();
    }

    @Test
    public void timedCountDefaultScheduler() {
        assertEquals(List.of(List.of(1, 2), List.of(3, 4), List.of(5)), completed(Streamable.range(1, 5)
                .window(100, TimeUnit.MILLISECONDS, 2)
                .test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void timedCountDefaultSchedulerError() {
        Streamable.<Integer>error(new TestException("error"))
        .window(1, TimeUnit.MINUTES, 2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void timedCountAboveIntRangeIsLimited() {
        assertEquals(List.of(List.of(1, 2)), completed(Streamable.range(1, 2)
                .window(100, TimeUnit.MILLISECONDS, Schedulers.single(), 3_000_000_000L)
                .test().awaitDone(5, TimeUnit.SECONDS)));
        assertEquals(List.of(List.of(1, 2)), completed(Streamable.range(1, 2)
                .window(100, TimeUnit.MILLISECONDS, 3_000_000_000L)
                .test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void timedCountZeroRejected() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(100, TimeUnit.MILLISECONDS, 0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(100, TimeUnit.MILLISECONDS, Schedulers.single(), -1));
    }

    @Test
    public void timedCountUnitNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window(100, (TimeUnit)null, 2));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window(100, (TimeUnit)null, Schedulers.single(), 2));
    }

    @Test
    public void timedCountSchedulerNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window(100, TimeUnit.MILLISECONDS, null, 2));
    }

    // -------------------------------------------------------------------------------------------
    // window(timespan, unit, count, restart) and window(timespan, unit, scheduler, count, restart)

    @Test
    public void restartTimerOnMaxSizeRelaysAndRestarts() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 10, 31, TimeUnit.MILLISECONDS, scheduler)
        .window(100, TimeUnit.MILLISECONDS, scheduler, 2, true)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L), List.of(3L, 4L), List.of(5L)), completed(to));
    }

    @Test
    public void restartTimerDisabledKeepsPeriodicTick() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 10, 31, TimeUnit.MILLISECONDS, scheduler)
        .window(100, TimeUnit.MILLISECONDS, scheduler, 2, false)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L), List.of(3L), List.of(4L, 5L), List.of()), completed(to));
    }

    @Test
    public void restartAboveIntRangeIsLimited() {
        assertEquals(List.of(List.of(1, 2)), completed(Streamable.range(1, 2)
                .window(100, TimeUnit.MILLISECONDS, Schedulers.single(), 3_000_000_000L, true)
                .test().awaitDone(5, TimeUnit.SECONDS)));
        assertEquals(List.of(List.of(1, 2)), completed(Streamable.range(1, 2)
                .window(50, TimeUnit.MILLISECONDS, 3_000_000_000L, true)
                .test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void restartDefaultScheduler() {
        assertEquals(List.of(List.of(1, 2), List.of(3, 4), List.of(5)), completed(Streamable.range(1, 5)
                .window(50, TimeUnit.MILLISECONDS, 2, true)
                .test().awaitDone(5, TimeUnit.SECONDS)));
        assertEquals(List.of(List.of(1, 2), List.of(3, 4), List.of(5)), completed(Streamable.range(1, 5)
                .window(50, TimeUnit.MILLISECONDS, 2, false)
                .test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void restartDefaultSchedulerError() {
        Streamable.<Integer>error(new TestException("error"))
        .window(1, TimeUnit.MINUTES, 2, true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void restartErrorDropsWindow() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 10, TimeUnit.MILLISECONDS, scheduler)
        .map(v -> {
            if (v == 3) {
                throw new TestException("error");
            }
            return v;
        })
        .window(100, TimeUnit.MILLISECONDS, scheduler, 2, true)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L)), drained(to.values()));
        to.assertError(TestException.class)
        .assertNotComplete();
    }

    @Test
    public void restartCountZeroRejected() {
        assertThrows(IllegalArgumentException.class, () ->
            Streamable.range(1, 5).window(100, TimeUnit.MILLISECONDS, Schedulers.single(), 0, true));
        assertThrows(IllegalArgumentException.class, () ->
            Streamable.range(1, 5).window(100, TimeUnit.MILLISECONDS, 0, false));
    }

    @Test
    public void restartCountNegativeRejected() {
        assertThrows(IllegalArgumentException.class, () ->
            Streamable.range(1, 5).window(100, TimeUnit.MILLISECONDS, Schedulers.single(), -1, false));
        assertThrows(IllegalArgumentException.class, () ->
            Streamable.range(1, 5).window(100, TimeUnit.MILLISECONDS, -1, true));
    }

    @Test
    public void restartSchedulerNullRejected() {
        assertThrows(NullPointerException.class, () ->
            Streamable.range(1, 5).window(100, TimeUnit.MILLISECONDS, null, 2, true));
    }

    @Test
    public void restartUnitNullRejected() {
        assertThrows(NullPointerException.class, () ->
            Streamable.range(1, 5).window(100, (TimeUnit)null, Schedulers.single(), 2, true));
        assertThrows(NullPointerException.class, () ->
            Streamable.range(1, 5).window(100, (TimeUnit)null, 2, true));
    }

    // -------------------------------------------------------------------------------------------
    // window(timespan, unit, scheduler, count, restart, bufferSize)

    @Test
    public void restartCapacityRelaysAndRestarts() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 10, 31, TimeUnit.MILLISECONDS, scheduler)
        .window(100, TimeUnit.MILLISECONDS, scheduler, 2, true, 16)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L), List.of(3L, 4L), List.of(5L)), completed(to));
    }

    @Test
    public void restartCapacityDisabledKeepsPeriodicTick() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 10, 31, TimeUnit.MILLISECONDS, scheduler)
        .window(100, TimeUnit.MILLISECONDS, scheduler, 2, false, 16)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L), List.of(3L), List.of(4L, 5L), List.of()), completed(to));
    }

    @Test
    public void restartCapacityIsNotALimit() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 10, 31, TimeUnit.MILLISECONDS, scheduler)
        .window(100, TimeUnit.MILLISECONDS, scheduler, 3, true, 2)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L, 3L), List.of(4L, 5L)), completed(to));
    }

    @Test
    public void restartCapacityErrorDropsWindow() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 10, TimeUnit.MILLISECONDS, scheduler)
        .map(v -> {
            if (v == 3) {
                throw new TestException("error");
            }
            return v;
        })
        .window(100, TimeUnit.MILLISECONDS, scheduler, 2, true, 16)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L)), drained(to.values()));
        to.assertError(TestException.class)
        .assertNotComplete();
    }

    @Test
    public void restartCapacityZeroRejected() {
        assertThrows(IllegalArgumentException.class, () ->
            Streamable.range(1, 5).window(100, TimeUnit.MILLISECONDS, Schedulers.single(), 2, true, 0));
        assertThrows(IllegalArgumentException.class, () ->
            Streamable.range(1, 5).window(100, TimeUnit.MILLISECONDS, Schedulers.single(), 2, true, -1));
    }

    @Test
    public void restartCapacityCountZeroRejected() {
        assertThrows(IllegalArgumentException.class, () ->
            Streamable.range(1, 5).window(100, TimeUnit.MILLISECONDS, Schedulers.single(), 0, true, 16));
    }

    @Test
    public void restartCapacityUnitNullRejected() {
        assertThrows(NullPointerException.class, () ->
            Streamable.range(1, 5).window(100, (TimeUnit)null, Schedulers.single(), 2, true, 16));
    }

    @Test
    public void restartCapacitySchedulerNullRejected() {
        assertThrows(NullPointerException.class, () ->
            Streamable.range(1, 5).window(100, TimeUnit.MILLISECONDS, null, 2, true, 16));
    }
}
