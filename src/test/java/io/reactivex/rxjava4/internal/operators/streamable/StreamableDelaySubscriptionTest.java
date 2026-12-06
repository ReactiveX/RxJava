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
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.Schedulers;

public class StreamableDelaySubscriptionTest extends StreamableBaseTest {

    @Test
    public void normal() {
        Streamable.just(1, 2, 3)
        .delaySubscription(Streamable.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void timedSubscriptionIndicator() {
        Streamable.range(1, 5)
        .delaySubscription(Streamable.timer(10, TimeUnit.MILLISECONDS, Schedulers.single()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void emptySubscriptionIndicatorSubscribes() {
        Streamable.just(1)
        .delaySubscription(Streamable.<Integer>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void subscriptionIndicatorFirstItemOnly() {
        Streamable.just(1)
        .delaySubscription(Streamable.concat(List.of(Streamable.just(1), Streamable.<Integer>never())))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void subscriptionIndicatorErrorNotSubscribing() {
        Streamable.just(1)
        .delaySubscription(Streamable.<Integer>error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void mainErrorRelayed() {
        Streamable.<Integer>error(new TestException())
        .delaySubscription(Streamable.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void nullSubscriptionIndicator() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).delaySubscription(null));
    }
}
