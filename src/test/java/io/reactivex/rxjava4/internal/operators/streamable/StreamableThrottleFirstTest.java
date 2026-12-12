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
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableThrottleFirstTest extends StreamableBaseTest {

    @Test
    public void throttleFirstInterval() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleFirst(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L, 4L);
    }

    @Test
    public void throttleFirstEmpty() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>empty()
                .throttleFirst(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void throttleFirstNever() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
                .throttleFirst(1, TimeUnit.MINUTES, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(5, TimeUnit.MINUTES);
        to.assertEmpty();
    }

    @Test
    public void throttleFirstError() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>error(new TestException())
                .throttleFirst(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void throttleFirstDefaultScheduler() {
        Streamable.<Integer>empty()
                .throttleFirst(1, TimeUnit.MINUTES)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void throttleFirstTakeEarlyCancel() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleFirst(250, TimeUnit.MILLISECONDS, scheduler)
                .take(1)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleFirstAsyncError() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .map(v -> {
                    if (v == 4L) {
                        throw new TestException("boom");
                    }
                    return v;
                })
                .throttleFirst(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class, 1L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleFirstDisposedWhileWaiting() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
                .throttleFirst(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(500, TimeUnit.MILLISECONDS);
        to.assertEmpty();

        to.dispose();
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleFirstNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleFirst(1, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleFirst(1, TimeUnit.SECONDS, null));
        assertThrows(NullPointerException.class,
                () -> Streamable.just(1).throttleFirst(1, TimeUnit.SECONDS, Schedulers.single(), null));
    }

    @Test
    public void throttleFirstOnDropped() {
        var scheduler = new TestScheduler();
        var dropped = new ArrayList<Long>();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleFirst(250, TimeUnit.MILLISECONDS, scheduler, dropped::add)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L, 4L);
        // the items 2, 3 and 5 arrived while the window gate was closed
        assertEquals(List.of(2L, 3L, 5L), dropped);
    }

    @Test
    public void throttleFirstOnDroppedNotInvokedWithoutDrops() {
        var scheduler = new TestScheduler();
        var dropped = new ArrayList<Long>();

        var to = Streamable.intervalRange(1, 3, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleFirst(50, TimeUnit.MILLISECONDS, scheduler, dropped::add)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // every item opens its own window, none is dropped
        to.assertResult(1L, 2L, 3L);
        assertEquals(List.of(), dropped);
    }

    @Test
    public void throttleFirstOnDroppedCrash() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleFirst(250, TimeUnit.MILLISECONDS, scheduler, v -> {
                    throw new TestException("drop crash");
                })
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class, 1L);
    }
}
