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

public class StreamableSkipTimedTest extends StreamableBaseTest {

    @Test
    public void skipTimedInterval() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .skip(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(4L, 5L);
    }

    @Test
    public void skipTimedAllSyncBeforeWindow() {
        var scheduler = new TestScheduler();

        Streamable.range(1, 5)
                .skip(1, TimeUnit.SECONDS, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void skipTimedZeroTrampoline() {
        Streamable.range(1, 5)
                .skip(0, TimeUnit.MILLISECONDS, Schedulers.trampoline())
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void skipTimedNegativeTrampoline() {
        Streamable.range(1, 5)
                .skip(-100, TimeUnit.MILLISECONDS, Schedulers.trampoline())
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void skipTimedEmpty() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>empty()
                .skip(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void skipTimedError() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>error(new TestException())
                .skip(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void skipTimedDefaultScheduler() {
        Streamable.<Integer>empty()
                .skip(1, TimeUnit.MINUTES)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void skipTimedNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).skip(1, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).skip(1, null, Schedulers.trampoline()));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).skip(1, TimeUnit.SECONDS, null));
    }
}
