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

import io.reactivex.rxjava4.core.Scheduler;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableTimestampTest extends StreamableBaseTest {

    @Test
    public void timestampWithScheduler() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 100, 100, TimeUnit.MILLISECONDS, scheduler)
                .timestamp(TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(
                        new Timed<>(1L, 100, TimeUnit.MILLISECONDS),
                        new Timed<>(2L, 200, TimeUnit.MILLISECONDS),
                        new Timed<>(3L, 300, TimeUnit.MILLISECONDS));
    }

    @Test
    public void timestampWithUnitOnly() {
        var scheduler = new TestScheduler();

        RxJavaPlugins.setComputationSchedulerHandler(_ -> scheduler);

        try {
            var to = Streamable.intervalRange(1, 3, 100, 100, TimeUnit.MILLISECONDS, scheduler)
                    .timestamp(TimeUnit.MILLISECONDS)
                    .toObservable()
                    .test();

            scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

            to.assertResult(
                    new Timed<>(1L, 100, TimeUnit.MILLISECONDS),
                    new Timed<>(2L, 200, TimeUnit.MILLISECONDS),
                    new Timed<>(3L, 300, TimeUnit.MILLISECONDS));
        } finally {
            RxJavaPlugins.reset();
        }
    }

    @Test
    public void timestampDefaultUnitAndScheduler() {
        var scheduler = new TestScheduler();

        RxJavaPlugins.setComputationSchedulerHandler(_ -> scheduler);

        try {
            var to = Streamable.intervalRange(1, 3, 100, 100, TimeUnit.MILLISECONDS, scheduler)
                    .timestamp()
                    .toObservable()
                    .test();

            scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

            to.assertResult(
                            new Timed<>(1L, 100, TimeUnit.MILLISECONDS),
                            new Timed<>(2L, 200, TimeUnit.MILLISECONDS),
                            new Timed<>(3L, 300, TimeUnit.MILLISECONDS));
        } finally {
            RxJavaPlugins.reset();
        }
    }

    @Test
    public void timestampSchedulerOnly() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 100, 100, TimeUnit.MILLISECONDS, scheduler)
                .timestamp(scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(
                        new Timed<>(1L, 100, TimeUnit.MILLISECONDS),
                        new Timed<>(2L, 200, TimeUnit.MILLISECONDS),
                        new Timed<>(3L, 300, TimeUnit.MILLISECONDS));
    }

    @Test
    public void timestampEmpty() {
        Streamable.<Integer>empty()
                .timestamp(TimeUnit.MILLISECONDS, Schedulers.trampoline())
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void timestampError() {
        Streamable.<Integer>error(new TestException())
                .timestamp(TimeUnit.MILLISECONDS, Schedulers.trampoline())
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void timestampNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timestamp((TimeUnit) null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timestamp((Scheduler) null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timestamp(null, Schedulers.trampoline()));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timestamp(TimeUnit.SECONDS, null));
    }
}
