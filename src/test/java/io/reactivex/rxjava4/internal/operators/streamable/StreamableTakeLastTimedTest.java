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
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableTakeLastTimedTest extends StreamableBaseTest {

    @Test
    public void takeLastTimedSome() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .takeLast(200, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // the items 3, 4 and 5 were emitted within the last 200ms of the sequence
        to.assertResult(3L, 4L, 5L);
    }

    @Test
    public void takeLastTimedNarrowWindow() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .takeLast(100, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // the items 4 (emitted at t=300) and 5 (at t=400) are the only ones
        // at or after the completion time minus the 100ms window
        to.assertResult(4L, 5L);
    }

    @Test
    public void takeLastTimedWithCount() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .takeLast(2, 200, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // the last 2 of the items 3, 4, 5 inside the window
        to.assertResult(4L, 5L);
    }

    @Test
    public void takeLastTimedWithCountViaConfig() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .takeLast(1, 200, TimeUnit.MILLISECONDS, scheduler, StandardBufferedConfig.DELAY_ERRORS)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(5L);
    }

    @Test
    public void takeLastTimedDefaultScheduler() {
        Streamable.<Integer>empty()
                .takeLast(1, TimeUnit.MINUTES)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void takeLastTimedDefaultSchedulerWithCount() {
        Streamable.<Integer>empty()
                .takeLast(1, 1, TimeUnit.MINUTES)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void takeLastTimedEmpty() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>empty()
                .takeLast(200, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void takeLastTimedError() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>error(new TestException())
                .takeLast(200, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void takeLastTimedErrorDropsBuffered() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .map(v -> {
                    if (v == 5L) {
                        throw new TestException("boom");
                    }
                    return v;
                })
                .takeLast(200, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // the immediate error mode drops the buffered items
        to.assertFailure(TestException.class);
    }

    @Test
    public void takeLastTimedDelayErrorServesBuffered() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .map(v -> {
                    if (v == 5L) {
                        throw new TestException("boom");
                    }
                    return v;
                })
                .takeLast(200, TimeUnit.MILLISECONDS, scheduler, StandardBufferedConfig.DELAY_ERRORS)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // the delayed error mode serves the buffered items in the window first
        to.assertFailure(TestException.class, 3L, 4L);
    }

    @Test
    public void takeLastTimedTakeFirstBuffered() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .takeLast(200, TimeUnit.MILLISECONDS, scheduler)
                .take(1)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
    }

    @Test
    public void takeLastTimedNever() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
                .takeLast(200, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);
        to.assertEmpty();
    }

    @Test
    public void takeLastTimedNullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).takeLast(1, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).takeLast(1, null, Schedulers.single()));
        assertThrows(NullPointerException.class,
                () -> Streamable.just(1).takeLast(1, TimeUnit.SECONDS, Schedulers.single(), null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).takeLast(1, 1, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).takeLast(1, 1, null, Schedulers.single()));
        assertThrows(NullPointerException.class,
                () -> Streamable.just(1).takeLast(1, 1, TimeUnit.SECONDS, Schedulers.single(), null));
    }

    @Test
    public void takeLastTimedNegativeCount() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).takeLast(-1, 1, TimeUnit.SECONDS));
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).takeLast(-1, 1, TimeUnit.SECONDS, Schedulers.single()));
        assertThrows(IllegalArgumentException.class,
                () -> Streamable.just(1).takeLast(-1, 1, TimeUnit.SECONDS, Schedulers.single(), StandardBufferedConfig.DEFAULT));
    }
}
