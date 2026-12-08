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
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    @Test
    public void timedNormal() {
        Streamable.range(1, 5)
        .delaySubscription(100, TimeUnit.MILLISECONDS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void timedSchedulerSubscriptionIndicator() {
        Streamable.range(1, 5)
        .delaySubscription(100, TimeUnit.MILLISECONDS, Schedulers.single())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void timedErrorRelayedAfterDelay() {
        Streamable.<Integer>error(new TestException())
        .delaySubscription(100, TimeUnit.MILLISECONDS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void timedNoSubscriptionBeforeDelay() throws Exception {
        AtomicInteger subscribed = new AtomicInteger();
        Streamable<Integer> source = Streamable.defer(() -> {
            subscribed.incrementAndGet();
            return Streamable.just(1);
        });

        source.delaySubscription(200, TimeUnit.MILLISECONDS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);

        assertEquals(1, subscribed.get());
    }

    @Test
    public void timedNullUnit() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).delaySubscription(1, null));
    }

    @Test
    public void timedNullScheduler() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).delaySubscription(1, TimeUnit.SECONDS, null));
    }
}
