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

import java.util.concurrent.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableTimeoutOverloadsTest extends StreamableBaseTest {

    @Test
    public void timeoutWithSchedulerNormal() {
        var scheduler = new TestScheduler();

        Streamable.range(1, 5)
                .timeout(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void timeoutWithSchedulerTimesOut() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
                .timeout(100, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(100, TimeUnit.MILLISECONDS);

        to.assertFailure(TimeoutException.class)
                .assertError(e -> ExceptionHelper.timeoutMessage(100, TimeUnit.MILLISECONDS).equals(e.getMessage()));
    }

    @Test
    public void timeoutWithSchedulerError() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>error(new TestException())
                .timeout(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void timeoutDefaultSchedulerNormal() {
        Streamable.range(1, 5)
                .timeout(1, TimeUnit.MINUTES)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void timeoutDefaultSchedulerTimesOut() {
        Streamable.<Integer>never()
                .timeout(50, TimeUnit.MILLISECONDS)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TimeoutException.class);
    }

    @Test
    public void timeoutWithFallbackNormal() {
        Streamable.range(1, 5)
                .timeout(1, TimeUnit.MINUTES, Streamable.just(99))
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void timeoutWithFallbackTimesOut() {
        Streamable.<Number>never()
                .timeout(50, TimeUnit.MILLISECONDS, Streamable.just(99))
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(99);
    }

    @Test
    public void timeoutNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout(1, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout(1, null, Schedulers.trampoline()));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout(1, TimeUnit.SECONDS, (io.reactivex.rxjava4.core.Scheduler)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout(1, null, Streamable.just(2)));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout(1, TimeUnit.SECONDS, (Streamable<Integer>)null));
    }
}
