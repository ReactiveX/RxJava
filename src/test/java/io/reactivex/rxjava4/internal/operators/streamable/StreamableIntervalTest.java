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

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.*;

import org.junit.jupiter.api.*;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.schedulers.Schedulers;

public class StreamableIntervalTest extends StreamableBaseTest {

    @Test
    public void basic() {
        Streamable.interval(50, TimeUnit.MILLISECONDS)
        .take(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(0L, 1L);
    }

    @Test
    public void basicScheduler() {
        Streamable.interval(50, TimeUnit.MILLISECONDS, Schedulers.single())
        .take(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(0L, 1L);
    }

    @Test
    public void initialDelayScheduler() {
        Streamable.interval(100, 20, TimeUnit.MILLISECONDS, Schedulers.single())
        .take(3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(0L, 1L, 2L);
    }

    @Test
    public void initialDelayDefaultScheduler() {
        Streamable.interval(100, 20, TimeUnit.MILLISECONDS)
        .take(3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(0L, 1L, 2L);
    }

    @Test
    public void periodVariantStartsAfterPeriodNotImmediately() throws Throwable {
        // interval(period, unit) uses the period as the initial delay: after half
        // a period nothing must have been emitted yet.
        var ts = Streamable.interval(200, TimeUnit.MILLISECONDS)
        .test();
        Thread.sleep(100);
        ts.assertValueCount(0);
        ts.cancel();
    }

    @Test
    public void negativeTimesClampedLikeFlowable() {
        Streamable.interval(-100, -50, TimeUnit.MILLISECONDS, Schedulers.single())
        .take(3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(0L, 1L, 2L);
    }

    @Test
    public void nullUnitRejected() {
        assertThrows(NullPointerException.class, () -> Streamable.interval(1, null));
        assertThrows(NullPointerException.class, () -> Streamable.interval(1, TimeUnit.SECONDS, null));
        assertThrows(NullPointerException.class, () -> Streamable.interval(1, 2, null));
        assertThrows(NullPointerException.class, () -> Streamable.interval(1, 2, TimeUnit.SECONDS, null));
    }

    @Test
    public void unboundedUntilCancelled() throws Throwable {
        var ts = Streamable.interval(20, TimeUnit.MILLISECONDS, Schedulers.single())
        .test();

        Thread.sleep(1000);

        if (ts.values().isEmpty()) {
            throw new AssertionError("No values emitted within 1s");
        }
        ts.assertNoErrors();
        ts.cancel();

        ts.awaitDone(250, TimeUnit.MILLISECONDS);
        ts.assertError(CancellationException.class);
    }
}
