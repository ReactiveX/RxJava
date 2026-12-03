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

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableTakeTimedTest extends StreamableBaseTest {

    @Test
    public void takeTimedInterval() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .take(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L, 2L, 3L);
    }

    @Test
    public void takeTimedAllSyncBeforeWindow() {
        var scheduler = new TestScheduler();

        Streamable.range(1, 5)
                .take(1, TimeUnit.SECONDS, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void takeTimedZeroTrampoline() {
        Streamable.range(1, 5)
                .take(0, TimeUnit.MILLISECONDS, Schedulers.trampoline())
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void takeTimedNegativeTrampoline() {
        Streamable.range(1, 5)
                .take(-100, TimeUnit.MILLISECONDS, Schedulers.trampoline())
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void takeTimedNever() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
                .take(100, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(100, TimeUnit.MILLISECONDS);

        to.assertResult();
    }

    @Test
    public void takeTimedEmpty() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>empty()
                .take(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void takeTimedError() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>error(new TestException())
                .take(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void takeTimedDefaultScheduler() {
        Streamable.range(1, 5)
                .take(1, TimeUnit.MINUTES)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void takeTimedNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).take(1, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).take(1, null, Schedulers.trampoline()));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).take(1, TimeUnit.SECONDS, null));
    }
}
