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
import io.reactivex.rxjava4.core.config.SampleConfig;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableSampleTimedTest extends StreamableBaseTest {

    @Test
    public void sampleTimedInterval() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .sample(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
    }

    @Test
    public void sampleTimedEmitLast() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .sample(250, TimeUnit.MILLISECONDS, scheduler, SampleConfig.EMIT_LAST)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L, 5L);
    }

    @Test
    public void sampleTimedNoDuplicates() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 0, 500, TimeUnit.MILLISECONDS, scheduler)
                .sample(200, TimeUnit.MILLISECONDS, scheduler, SampleConfig.EMIT_LAST)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(2, TimeUnit.SECONDS);

        to.assertResult(1L, 2L, 3L);
    }

    @Test
    public void sampleTimedOnDropped() {
        var scheduler = new TestScheduler();
        var dropped = new ArrayList<Long>();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .sample(250, TimeUnit.MILLISECONDS, scheduler, new SampleConfig<>(false, dropped::add))
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
        assertEquals(List.of(1L, 2L, 4L), dropped);
    }

    @Test
    public void sampleTimedOnDroppedCrash() {
        var scheduler = new TestScheduler();

        Streamable.range(1, 5)
                .sample(1, TimeUnit.SECONDS, scheduler, new SampleConfig<>(false, _ -> {
                    throw new TestException("dropped");
                }))
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void sampleTimedSyncAllUnsampled() {
        var scheduler = new TestScheduler();

        Streamable.range(1, 5)
                .sample(1, TimeUnit.SECONDS, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void sampleTimedSyncEmitLast() {
        var scheduler = new TestScheduler();

        Streamable.range(1, 5)
                .sample(1, TimeUnit.SECONDS, scheduler, SampleConfig.EMIT_LAST)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(5);
    }

    @Test
    public void sampleTimedEmpty() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>empty()
                .sample(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();

        Streamable.<Integer>empty()
                .sample(1, TimeUnit.MINUTES, scheduler, SampleConfig.EMIT_LAST)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void sampleTimedError() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>error(new TestException())
                .sample(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void sampleTimedDefaultScheduler() {
        Streamable.<Integer>empty()
                .sample(1, TimeUnit.MINUTES)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void sampleTimedTakeEarlyCancel() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .sample(250, TimeUnit.MILLISECONDS, scheduler)
                .take(1)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void sampleTimedAsyncError() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .map(v -> {
                    if (v == 4L) {
                        throw new TestException("boom");
                    }
                    return v;
                })
                .sample(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class, 3L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void sampleTimedDisposedWhileWaiting() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
                .sample(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(500, TimeUnit.MILLISECONDS);
        to.assertEmpty();

        to.dispose();
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void sampleTimedNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).sample(1, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).sample(1, null, Schedulers.trampoline()));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).sample(1, TimeUnit.SECONDS, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).sample(1, null, Schedulers.trampoline(), SampleConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).sample(1, TimeUnit.SECONDS, null, SampleConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).sample(1, TimeUnit.SECONDS, Schedulers.trampoline(), null));
    }
}
