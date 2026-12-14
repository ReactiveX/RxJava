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
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.observers.BaseTestConsumer;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableWindowTest extends StreamableBaseTest {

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

    // -------------------------------------------------------------------------------------------
    // window(count)

    @Test
    public void countExact() {
        assertEquals(List.of(List.of(1, 2), List.of(3, 4), List.of(5, 6)),
                completed(Streamable.range(1, 6).window(2).test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void countRemainder() {
        assertEquals(List.of(List.of(1, 2), List.of(3, 4), List.of(5)),
                completed(Streamable.range(1, 5).window(2).test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void countEmpty() {
        assertEquals(List.of(), completed(Streamable.<Integer>empty().window(2).test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void countOne() {
        assertEquals(List.of(List.of(1), List.of(2), List.of(3)),
                completed(Streamable.range(1, 3).window(1).test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void countAboveIntRangeIsLimited() {
        assertEquals(List.of(List.of(1, 2, 3)),
                completed(Streamable.range(1, 3).window(3_000_000_000L).test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void countErrorDropsOpenWindow() {
        Streamable.<Integer>error(new TestException("error"))
        .window(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void countErrorAfterClosedWindow() {
        var to = Streamable.just(1, 2).concatWith(Streamable.<Integer>error(new TestException("error")))
        .window(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertValueCount(1)
        .assertError(TestException.class)
        .assertNotComplete();
        assertEquals(List.of(List.of(1, 2)), drained(to.values()));
    }

    @Test
    public void countZeroRejected() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(-1));
    }

    @Test
    public void windowHandedOutResolved() throws Throwable {
        var pulled = new AtomicInteger();
        var cancellation = new CompositeDisposable();
        try {
            var streamer = Streamable.range(1, 4)
            .doOnNext(_ -> pulled.incrementAndGet())
            .window(2)
            .stream(cancellation);

            assertTrue(streamer.awaitNext(), "the first window is handed out");
            assertEquals(2, pulled.get(), "one pull of the outer collects exactly one window");
            var first = streamer.current();
            assertEquals(List.of(1, 2), first.toList().blockingGet());
            assertEquals(2, pulled.get(), "consuming a window pulls nothing more from the source");
            assertEquals(List.of(1, 2), first.toList().blockingGet(), "a window can be consumed again");

            assertTrue(streamer.awaitNext(), "the second window is handed out");
            assertEquals(4, pulled.get());
            assertEquals(List.of(3, 4), streamer.current().toList().blockingGet());

            assertFalse(streamer.awaitNext());
            streamer.awaitFinish();
        } finally {
            cancellation.dispose();
        }
    }

    // -------------------------------------------------------------------------------------------
    // window(count, skip)

    @Test
    public void skipAdjacent() {
        assertEquals(List.of(List.of(1, 2, 3), List.of(4, 5, 6)),
                completed(Streamable.range(1, 6).window(3, 3).test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void skipSkipsItems() {
        assertEquals(List.of(List.of(1, 2), List.of(4, 5), List.of(7)),
                completed(Streamable.range(1, 7).window(2, 3).test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void skipOverlaps() {
        assertEquals(List.of(List.of(1, 2, 3), List.of(3, 4, 5), List.of(5, 6)),
                completed(Streamable.range(1, 6).window(3, 2).test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void skipEmpty() {
        assertEquals(List.of(), completed(Streamable.<Integer>empty().window(2, 3).test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void skipAboveIntRangeIsLimited() {
        assertEquals(List.of(List.of(1, 2, 3)),
                completed(Streamable.range(1, 3).window(3_000_000_000L, 5_000_000_000L).test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void skipError() {
        Streamable.<Integer>error(new TestException("error"))
        .window(2, 3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void skipZeroRejected() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(0, 2));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(-1, 2));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(2, 0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(2, -1));
    }

    // -------------------------------------------------------------------------------------------
    // window(count, skip, bufferSize)

    @Test
    public void skipCapacitySameWindows() {
        assertEquals(List.of(List.of(1, 2), List.of(4, 5), List.of(7)),
                completed(Streamable.range(1, 7).window(2, 3, 16).test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void skipCapacityIsNotALimit() {
        assertEquals(List.of(List.of(1, 2, 3), List.of(4, 5, 6)),
                completed(Streamable.range(1, 6).window(3, 3, 1).test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void skipCapacityEmpty() {
        assertEquals(List.of(), completed(Streamable.<Integer>empty().window(2, 3, 16).test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void skipCapacityError() {
        Streamable.<Integer>error(new TestException("error"))
        .window(2, 3, 16)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void skipCapacityZeroRejected() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(2, 3, 0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(2, 3, -1));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(0, 3, 16));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(2, 0, 16));
    }

    // -------------------------------------------------------------------------------------------
    // window(boundaryIndicator) and window(boundaryIndicator, bufferSize)

    @Test
    public void boundaryNeverEmitsSingleWindow() {
        assertEquals(List.of(List.of(1, 2, 3, 4, 5)),
                completed(Streamable.range(1, 5)
                .window(Streamable.<Integer>never())
                .test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void boundaryTimedMarkers() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 8, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .window(Streamable.intervalRange(1, Long.MAX_VALUE, 120, 120, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L, 3L), List.of(4L, 5L), List.of(6L, 7L, 8L)), completed(to));
    }

    @Test
    public void boundaryEmptyMainFlushesEmptyWindow() {
        assertEquals(List.of(List.of()),
                completed(Streamable.<Integer>empty()
                .window(Streamable.<Integer>never())
                .test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void boundaryCompletionCompletesMainAndFlushes() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .window(Streamable.intervalRange(1, 2, 120, 50, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L), List.of(), List.of()), completed(to));
    }

    @Test
    public void boundaryCapacity() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 8, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .window(Streamable.intervalRange(1, Long.MAX_VALUE, 120, 120, TimeUnit.MILLISECONDS, scheduler), 16)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L, 3L), List.of(4L, 5L), List.of(6L, 7L, 8L)), completed(to));
    }

    @Test
    public void boundaryCapacityIsNotALimit() {
        assertEquals(List.of(List.of(1, 2, 3, 4, 5, 6)),
                completed(Streamable.range(1, 6)
                .window(Streamable.<Integer>never(), 2)
                .test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void boundaryCapacityInvalid() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(Streamable.<Integer>never(), 0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(Streamable.<Integer>never(), -1));
    }

    @Test
    public void boundaryErrorFailsMain() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .window(Streamable.intervalRange(1, 1, 150, 1, TimeUnit.MILLISECONDS, scheduler)
                .map(_ -> {
                    throw new TestException("boundary");
                }))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void boundaryMainErrorFailsSequence() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .map(v -> {
            if (v == 3) {
                throw new TestException("main");
            }
            return v;
        })
        .window(Streamable.intervalRange(1, Long.MAX_VALUE, 50, 50, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L), List.of(2L), List.of()), drained(to.values()));
        to.assertError(TestException.class)
        .assertNotComplete();
    }

    @Test
    public void boundaryNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window((Streamable<Integer>)null));
    }

    @Test
    public void boundaryCapacityNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window((Streamable<Integer>)null, 1));
    }

    // -------------------------------------------------------------------------------------------
    // window(openingIndicator, closingIndicator)

    @Test
    public void openCloseOverlappingWindows() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 12, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .window(Streamable.intervalRange(1, 2, 120, 60, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(4L, 5L), List.of(5L, 6L)), completed(to));
    }

    @Test
    public void openCloseSequentialWindows() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 12, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .window(Streamable.intervalRange(1, 2, 110, 300, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.timer(80, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(4L), List.of(10L)), completed(to));
    }

    @Test
    public void openCloseMainCompletionFlushesOpenWindow() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .window(Streamable.intervalRange(1, 1, 120, 120, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.<Long>never())
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(4L, 5L)), completed(to));
    }

    @Test
    public void openCloseEmptyCloserClosesEmptyWindowImmediately() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 12, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .window(Streamable.intervalRange(1, 2, 120, 60, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.<Long>empty())
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(), List.of()), completed(to));
    }

    @Test
    public void openCloseNoOpeningsMeansNoWindows() {
        assertEquals(List.of(), completed(Streamable.range(1, 5)
                .window(Streamable.<Integer>never(), _ -> Streamable.<Integer>never())
                .test().awaitDone(5, TimeUnit.SECONDS)));
    }

    @Test
    public void openCloseOpeningsCompletionCompletesAfterLastWindowCloses() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Long>never()
        .window(Streamable.intervalRange(1, 1, 100, 100, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.timer(50, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of()), completed(to));
    }

    @Test
    public void openCloseMainErrorPropagates() {
        Streamable.range(1, 3)
        .concatWith(Streamable.error(new TestException("main")))
        .window(Streamable.<Integer>never(), _ -> Streamable.<Integer>never())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void openCloseOpeningsErrorPropagates() {
        Streamable.range(1, 5)
        .concatWith(Streamable.never())
        .window(Streamable.just(1).concatWith(Streamable.<Integer>error(new TestException("openings"))),
                _ -> Streamable.timer(100, TimeUnit.MILLISECONDS))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void openCloseCloserErrorPropagates() {
        Streamable.range(1, 5)
        .concatWith(Streamable.never())
        .window(Streamable.just(1), _ -> Streamable.<Integer>error(new TestException("closer")))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void openCloseNulls() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window((Streamable<Integer>)null, _ -> Streamable.<Integer>never()));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window(Streamable.<Integer>never(), null));
    }

    // -------------------------------------------------------------------------------------------
    // window(openingIndicator, closingIndicator, bufferSize)

    @Test
    public void openCloseCapacityOverlappingWindows() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 12, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .window(Streamable.intervalRange(1, 2, 120, 60, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler), 16)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(4L, 5L), List.of(5L, 6L)), completed(to));
    }

    @Test
    public void openCloseCapacityIsNotALimit() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .window(Streamable.just(1L), _ -> Streamable.timer(1, TimeUnit.SECONDS, scheduler), 2)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(2, TimeUnit.SECONDS);

        assertEquals(List.of(List.of(1L, 2L, 3L, 4L, 5L)), completed(to));
    }

    @Test
    public void openCloseCapacityErrorPropagates() {
        Streamable.range(1, 5)
        .concatWith(Streamable.never())
        .window(Streamable.just(1), _ -> Streamable.<Integer>error(new TestException("closer")), 16)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void openCloseCapacityZeroRejected() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(Streamable.just(1), _ -> Streamable.<Integer>never(), 0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).window(Streamable.just(1), _ -> Streamable.<Integer>never(), -1));
    }

    @Test
    public void openCloseCapacityNulls() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window((Streamable<Integer>)null, _ -> Streamable.<Integer>never(), 16));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).window(Streamable.<Integer>never(), null, 16));
    }
}
