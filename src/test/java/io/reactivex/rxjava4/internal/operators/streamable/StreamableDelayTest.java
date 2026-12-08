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

import java.util.List;
import java.util.concurrent.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.schedulers.Schedulers;

import static org.junit.jupiter.api.Assertions.assertThrows;

public class StreamableDelayTest extends StreamableBaseTest {

    @Test
    public void normal() throws Throwable {
        Streamable.range(1, 5)
        .delay(1, TimeUnit.MILLISECONDS, Schedulers.single())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void crash() throws Throwable {
        Streamable.error(new TestException())
        .delay(1, TimeUnit.MILLISECONDS, Schedulers.single())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void timeoutOnDelay() throws Throwable {
        Streamable.just(1)
        .delay(10, TimeUnit.SECONDS, Schedulers.single())
        .timeout(100, TimeUnit.MILLISECONDS, Schedulers.single(), Streamable.error(new TimeoutException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TimeoutException.class);
    }

    @Test
    public void normalDefaultScheduler() throws Throwable {
        Streamable.range(1, 5)
        .delay(1, TimeUnit.MILLISECONDS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void normalZeroDelayDefaultScheduler() throws Throwable {
        Streamable.range(1, 5)
        .delay(0, TimeUnit.MILLISECONDS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void crashDefaultScheduler() throws Throwable {
        Streamable.error(new TestException())
        .delay(1, TimeUnit.MILLISECONDS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void itemDelayNormal() throws Throwable {
        Streamable.just(1)
        .delay(_ -> Streamable.timer(1, TimeUnit.MILLISECONDS, Schedulers.single()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void itemDelayEmptyIndicatorSignalsItem() throws Throwable {
        Streamable.range(1, 5)
        .delay(_ -> Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertValueSet(1, 2, 3, 4, 5)
        .assertNoErrors()
        .assertComplete();
    }

    @Test
    public void itemDelayUpstreamErrorPropagatesImmediately() throws Throwable {
        Streamable.error(new TestException())
        .delay(_ -> Streamable.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void delayErrorFalseDeliversItemsThenError() throws Throwable {
        Streamable.concat(Streamable.just(Streamable.just(1), Streamable.error(new TestException())))
        .delay(10, TimeUnit.MILLISECONDS, Schedulers.single(), false)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void delayErrorTrueDeliversItemsThenError() throws Throwable {
        Streamable.concat(Streamable.just(Streamable.just(1), Streamable.error(new TestException())))
        .delay(10, TimeUnit.MILLISECONDS, Schedulers.single(), true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void delayErrorFalseErrorNotDelayedWinsOverTimeout() throws Throwable {
        Streamable.error(new TestException())
        .delay(10, TimeUnit.SECONDS, Schedulers.single(), false)
        .timeout(100, TimeUnit.MILLISECONDS, Schedulers.single(), Streamable.just(99))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void itemDelayIndicatorErrorPropagates() throws Throwable {
        Streamable.just(1)
        .delay(_ -> Streamable.error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void itemDelayIndicatorCrashPropagates() throws Throwable {
        Streamable.just(1)
        .delay(_ -> { throw new TestException(); })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void itemDelayNullIndicatorStreamable() throws Throwable {
        Function<Integer, Streamable<Integer>> nullIndicator = _ -> null;
        Streamable.just(1)
        .delay(nullIndicator)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void itemDelayNullFunction() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).delay(null));
    }

    @Test
    public void delayErrorTrueDelayedErrorLosesToTimeout() throws Throwable {
        Streamable.error(new TestException())
        .delay(10, TimeUnit.SECONDS, Schedulers.single(), true)
        .timeout(100, TimeUnit.MILLISECONDS, Schedulers.single(), Streamable.just(99))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(99);
    }

    @Test
    public void delayErrorTrueNormal() throws Throwable {
        Streamable.range(1, 5)
        .delay(1, TimeUnit.MILLISECONDS, Schedulers.single(), true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void delayErrorNullUnit() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).delay(1, null, Schedulers.single(), false));
    }

    @Test
    public void delayErrorNullScheduler() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).delay(1, TimeUnit.MILLISECONDS, null, false));
    }

    @Test
    public void twoIndicatorsNormal() throws Throwable {
        Streamable.range(1, 5)
        .delay(Streamable.just(1), v -> Streamable.timer(v * 10L, TimeUnit.MILLISECONDS, Schedulers.single()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void twoIndicatorsTimedSubscriptionIndicator() throws Throwable {
        Streamable.range(1, 5)
        .delay(Streamable.timer(10, TimeUnit.MILLISECONDS, Schedulers.single()), v -> Streamable.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void twoIndicatorsEmptySubscriptionIndicatorSubscribes() throws Throwable {
        Streamable.just(1)
        .delay(Streamable.<Integer>empty(), v -> Streamable.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void twoIndicatorsSubscriptionIndicatorFirstItemOnly() throws Throwable {
        Streamable.just(1)
        .delay(Streamable.concat(List.of(Streamable.just(1), Streamable.<Integer>never())),
                v -> Streamable.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void twoIndicatorsEmptyItemDelayIndicatorRelaysImmediately() throws Throwable {
        Streamable.just(1, 2)
        .delay(Streamable.just(1), _ -> Streamable.<Integer>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);
    }

    @Test
    public void twoIndicatorsSubscriptionIndicatorErrorNotSubscribing() throws Throwable {
        Streamable.just(1)
        .delay(Streamable.<Integer>error(new TestException()), _ -> Streamable.never())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void twoIndicatorsMainErrorRelayed() throws Throwable {
        Streamable.<Integer>error(new TestException())
        .delay(Streamable.just(1), v -> Streamable.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void twoIndicatorsItemDelayIndicatorErrorPropagates() throws Throwable {
        Streamable.just(1)
        .delay(Streamable.just(1), _ -> Streamable.<Integer>error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void twoIndicatorsNullSubscriptionIndicator() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).delay(null, v -> Streamable.just(v)));
    }

    @Test
    public void twoIndicatorsNullItemDelayIndicator() {
        Function<Integer, Streamable<Integer>> nullIndicator = _ -> null;
        Streamable.just(1)
        .delay(Streamable.just(1), nullIndicator)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void twoIndicatorsNullFunction() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).delay(Streamable.just(1), null));
    }
}
