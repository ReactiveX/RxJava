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
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableSampleStreamableTest extends StreamableBaseTest {

    @Test
    public void sampleNormal() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .sample(Streamable.intervalRange(1, 3, 250, 250, TimeUnit.MILLISECONDS, scheduler))
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void sampleEmitLast() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .sample(Streamable.intervalRange(1, 3, 250, 250, TimeUnit.MILLISECONDS, scheduler), true)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L, 5L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void sampleMultipleTicksNoDuplicates() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 0, 500, TimeUnit.MILLISECONDS, scheduler)
                .sample(Streamable.intervalRange(1, 10, 200, 200, TimeUnit.MILLISECONDS, scheduler), true)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(2, TimeUnit.SECONDS);

        to.assertResult(1L, 2L, 3L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void sampleSamplerTerminatesEarly() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .sample(Streamable.timer(250, TimeUnit.MILLISECONDS, scheduler))
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void sampleSamplerCompletesWithoutEmission() {
        var scheduler = new TestScheduler();

        var noLast = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .sample(Streamable.timer(250, TimeUnit.MILLISECONDS, scheduler).ignoreElements())
                .toObservable()
                .test();

        var withLast = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .sample(Streamable.timer(250, TimeUnit.MILLISECONDS, scheduler).ignoreElements(), true)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        noLast.assertResult();
        withLast.assertResult(3L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void sampleEmptySampler() {
        Streamable.range(1, 5)
                .sample(Streamable.empty())
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();

        Streamable.range(1, 5)
                .sample(Streamable.empty(), true)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void sampleEmptySource() {
        Streamable.<Integer>empty()
                .sample(Streamable.never())
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();

        Streamable.<Integer>empty()
                .sample(Streamable.never(), true)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void sampleSyncSourceWithNeverSampler() {
        Streamable.range(1, 5)
                .sample(Streamable.never())
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();

        Streamable.range(1, 5)
                .sample(Streamable.never(), true)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(5);
    }

    @Test
    public void sampleSourceError() {
        Streamable.<Integer>error(new TestException())
                .sample(Streamable.never())
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void sampleSamplerError() {
        Streamable.<Integer>never()
                .sample(Streamable.error(new TestException()))
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void sampleAsyncSamplerError() {
        var scheduler = new TestScheduler();

        var sampler = Streamable.intervalRange(1, 3, 250, 250, TimeUnit.MILLISECONDS, scheduler)
                .map(v -> {
                    if (v == 2L) {
                        throw new TestException("sampler");
                    }
                    return v;
                });

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .sample(sampler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class, 3L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void sampleTakeEarlyCancel() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .sample(Streamable.intervalRange(1, 5, 250, 250, TimeUnit.MILLISECONDS, scheduler))
                .take(1)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void sampleDisposedWhileWaiting() {
        var to = Streamable.<Integer>never()
                .sample(Streamable.never())
                .toObservable()
                .test();

        to.assertEmpty();
        to.dispose();
        assertTrue(to.isDisposed());
    }

    @Test
    public void sampleNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).sample((Streamable<Integer>)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).sample((Streamable<Integer>)null, true));
    }
}
