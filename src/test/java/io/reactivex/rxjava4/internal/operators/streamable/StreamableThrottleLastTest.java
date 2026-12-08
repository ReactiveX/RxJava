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

import java.util.*;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableThrottleLastTest extends StreamableBaseTest {

    @Test
    public void throttleLastInterval() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleLast(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
    }

    @Test
    public void throttleLastOnDropped() {
        var scheduler = new TestScheduler();
        var dropped = new ArrayList<Long>();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleLast(250, TimeUnit.MILLISECONDS, scheduler, dropped::add)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
        assertEquals(List.of(1L, 2L, 4L), dropped);
    }

    @Test
    public void throttleLastOnDroppedCrash() {
        var scheduler = new TestScheduler();

        Streamable.range(1, 5)
                .throttleLast(1, TimeUnit.SECONDS, scheduler, _ -> {
                    throw new TestException("dropped");
                })
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void throttleLastEmpty() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>empty()
                .throttleLast(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();

        Streamable.<Integer>empty()
                .throttleLast(1, TimeUnit.MINUTES, scheduler, _ -> { })
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void throttleLastError() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>error(new TestException())
                .throttleLast(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void throttleLastDefaultScheduler() {
        Streamable.<Integer>empty()
                .throttleLast(1, TimeUnit.MINUTES)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void throttleLastTakeEarlyCancel() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleLast(250, TimeUnit.MILLISECONDS, scheduler)
                .take(1)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLastAsyncError() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .map(v -> {
                    if (v == 4L) {
                        throw new TestException("boom");
                    }
                    return v;
                })
                .throttleLast(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class, 3L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLastDisposedWhileWaiting() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
                .throttleLast(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(500, TimeUnit.MILLISECONDS);
        to.assertEmpty();

        to.dispose();
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLastNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleLast(1, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleLast(1, null, Schedulers.trampoline()));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleLast(1, TimeUnit.SECONDS, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleLast(1, null, Schedulers.trampoline(), _ -> { }));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleLast(1, TimeUnit.SECONDS, null, _ -> { }));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleLast(1, TimeUnit.SECONDS, Schedulers.trampoline(), null));
    }
}
