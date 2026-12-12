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

public class StreamableSkipLastTimedTest extends StreamableBaseTest {

    @Test
    public void skipLastTimedSome() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .skipLast(150, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // the items 4 and 5 are emitted within the last 150ms before the completion
        // and are skipped, the held-back item 3 is no longer emit-ready by then
        to.assertResult(1L, 2L, 3L);
    }

    @Test
    public void skipLastTimedAllDropped() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .skipLast(10, TimeUnit.SECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // no item becomes emit-ready within a 10 seconds window
        to.assertResult();
    }

    @Test
    public void skipLastTimedZeroWindow() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .skipLast(0, TimeUnit.SECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // every item is emit-ready at its own timestamp
        to.assertResult(1L, 2L, 3L, 4L, 5L);
    }

    @Test
    public void skipLastTimedTakeFirst() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .skipLast(150, TimeUnit.MILLISECONDS, scheduler)
                .take(2)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L, 2L);
    }

    @Test
    public void skipLastTimedDefaultScheduler() {
        Streamable.<Integer>empty()
                .skipLast(1, TimeUnit.MINUTES)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void skipLastTimedEmpty() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>empty()
                .skipLast(150, TimeUnit.MILLISECONDS, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void skipLastTimedError() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>error(new TestException())
                .skipLast(150, TimeUnit.MILLISECONDS, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void skipLastTimedErrorDropsHeld() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .map(v -> {
                    if (v == 5L) {
                        throw new TestException("boom");
                    }
                    return v;
                })
                .skipLast(150, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // the immediate error mode drops the still held-back items 3 and 4;
        // the already relayed items 1 and 2 stay
        to.assertFailure(TestException.class, 1L, 2L);
    }

    @Test
    public void skipLastTimedDelayErrorServesReady() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .map(v -> {
                    if (v == 5L) {
                        throw new TestException("boom");
                    }
                    return v;
                })
                .skipLast(150, TimeUnit.MILLISECONDS, scheduler, StandardBufferedConfig.DELAY_ERRORS)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // the delayed error mode had already served the emit-ready items
        // before the upstream failed
        to.assertFailure(TestException.class, 1L, 2L, 3L);
    }

    @Test
    public void skipLastTimedNever() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
                .skipLast(150, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);
        to.assertEmpty();
    }

    @Test
    public void skipLastTimedNullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).skipLast(1, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).skipLast(1, null, Schedulers.single()));
        assertThrows(NullPointerException.class,
                () -> Streamable.just(1).skipLast(1, TimeUnit.SECONDS, Schedulers.single(), null));
    }
}
