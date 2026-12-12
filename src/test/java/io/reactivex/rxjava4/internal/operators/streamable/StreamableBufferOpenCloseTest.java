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

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Supplier;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableBufferOpenCloseTest extends StreamableBaseTest {

    @Test
    public void openCloseOverlappingWindows() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 12, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .buffer(Streamable.intervalRange(1, 2, 120, 60, TimeUnit.MILLISECONDS, scheduler),
                o -> Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler))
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
                o -> Streamable.timer(80, TimeUnit.MILLISECONDS, scheduler))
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
                o -> Streamable.<Long>never())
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
                o -> Streamable.<Long>empty())
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(List.of(), List.of());
    }

    @Test
    public void noOpeningsMeansNoValues() {
        Streamable.range(1, 5)
        .buffer(Streamable.<Integer>never(), o -> Streamable.<Integer>never())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void openingsCompletionCompletesAfterLastBufferCloses() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Long>never()
        .buffer(Streamable.intervalRange(1, 1, 100, 100, TimeUnit.MILLISECONDS, scheduler),
                o -> Streamable.timer(50, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(List.<Long>of());
    }

    @Test
    public void mainErrorPropagates() {
        var to = Streamable.range(1, 3)
        .concatWith(Streamable.error(new TestException("main")))
        .buffer(Streamable.<Integer>never(), o -> Streamable.<Integer>never())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void openingsErrorPropagates() {
        var to = Streamable.range(1, 5)
        .concatWith(Streamable.never())
        .buffer(Streamable.just(1).concatWith(Streamable.<Integer>error(new TestException("openings"))),
                o -> Streamable.timer(100, TimeUnit.MILLISECONDS))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void closerErrorPropagates() {
        var to = Streamable.range(1, 5)
        .concatWith(Streamable.never())
        .buffer(Streamable.just(1), o -> Streamable.<Integer>error(new TestException("closer")))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void bufferSupplierCrashFails() {
        Supplier<List<Integer>> crashingSupplier = () -> {
            throw new TestException("supplier");
        };

        Streamable.range(1, 5)
        .concatWith(Streamable.never())
        .buffer(Streamable.just(1), o -> Streamable.timer(100, TimeUnit.MILLISECONDS), crashingSupplier)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void closingIndicatorMapperNullResultFails() {
        Streamable.range(1, 5)
        .concatWith(Streamable.never())
        .buffer(Streamable.just(1), (io.reactivex.rxjava4.functions.Function<Integer, Streamable<Integer>>) o -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void customCollectionSupplier() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 12, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .buffer(Streamable.intervalRange(1, 2, 120, 60, TimeUnit.MILLISECONDS, scheduler),
                o -> Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler),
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
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer(Streamable.just(1), (io.reactivex.rxjava4.functions.Function<Integer, Streamable<Integer>>)null));
    }

    @Test
    public void supplierOverloadNullArguments() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer((Streamable<Integer>)null, o -> Streamable.just(o), () -> new ArrayList<Integer>()));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer(Streamable.just(1), null, () -> new ArrayList<Integer>()));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer(Streamable.just(1), o -> Streamable.just(o), null));
    }
}
