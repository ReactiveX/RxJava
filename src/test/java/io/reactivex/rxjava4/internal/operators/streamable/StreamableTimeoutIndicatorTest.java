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
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableTimeoutIndicatorTest extends StreamableBaseTest {

    @Test
    public void timeoutItemIndicatorNormal() {
        var scheduler = new TestScheduler();

        Streamable.range(1, 5)
        .timeout(v -> Streamable.timer(1, TimeUnit.MINUTES, scheduler))
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void timeoutItemIndicatorTimesOut() {
        var scheduler = new TestScheduler();

        var to = Streamable.just(1).concatWith(Streamable.never())
        .timeout(v -> Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        to.awaitCount(1);

        scheduler.advanceTimeBy(100, TimeUnit.MILLISECONDS);

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertValues(1)
        .assertError(TimeoutException.class);
    }

    @Test
    public void timeoutItemIndicatorFallback() {
        var scheduler = new TestScheduler();

        var to = Streamable.just(1).concatWith(Streamable.never())
        .timeout(v -> Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler), Streamable.just(99))
        .toObservable()
        .test();

        to.awaitCount(1);

        scheduler.advanceTimeBy(100, TimeUnit.MILLISECONDS);

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 99);
    }

    @Test
    public void timeoutItemIndicatorEmptyNeverTimesOut() {
        Streamable.range(1, 5)
        .timeout(v -> Streamable.<Integer>empty())
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void timeoutItemIndicatorErrors() {
        var to = Streamable.just(1).concatWith(Streamable.never())
        .timeout((Function<Integer, Streamable<Integer>>)v -> Streamable.error(new TestException()))
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertValues(1)
        .assertError(TestException.class);
    }

    @Test
    public void timeoutFirstIndicatorErrors() {
        var to = Streamable.<Integer>never()
        .timeout(Streamable.error(new TestException()), v -> Streamable.<Integer>never())
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void timeoutItemIndicatorMapperCrash() {
        var to = Streamable.just(1)
        .timeout((Function<Integer, Streamable<Integer>>)v -> {
            throw new TestException();
        })
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void timeoutItemIndicatorMapperReturnsNull() {
        var to = Streamable.just(1)
        .timeout((Function<Integer, Streamable<Integer>>)v -> null)
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(NullPointerException.class)
        .assertError(e -> "The itemTimeoutIndicator returned a null Streamable.".equals(e.getMessage()));
    }

    @Test
    public void timeoutFirstIndicatorNormal() {
        var scheduler = new TestScheduler();

        Streamable.range(1, 5)
        .timeout(Streamable.timer(1, TimeUnit.MINUTES, scheduler), v -> Streamable.timer(1, TimeUnit.MINUTES, scheduler))
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void timeoutFirstIndicatorTimesOut() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
        .timeout(Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler),
                v -> Streamable.timer(1, TimeUnit.MINUTES, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(100, TimeUnit.MILLISECONDS);

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TimeoutException.class);
    }

    @Test
    public void timeoutFirstIndicatorFallback() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
        .timeout(Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler),
                v -> Streamable.timer(1, TimeUnit.MINUTES, scheduler),
                Streamable.range(6, 5))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(100, TimeUnit.MILLISECONDS);

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(6, 7, 8, 9, 10);
    }

    @Test
    public void timeoutItemIndicatorFallbackTimesOutInFallback() {
        var scheduler = new TestScheduler();

        var to = Streamable.just(1).concatWith(Streamable.never())
        .timeout(v -> Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler),
                Streamable.just(99).concatWith(Streamable.never())
                .timeout(w -> Streamable.timer(200, TimeUnit.MILLISECONDS, scheduler)))
        .toObservable()
        .test();

        to.awaitCount(1);

        scheduler.advanceTimeBy(100, TimeUnit.MILLISECONDS);

        to.awaitCount(2);

        scheduler.advanceTimeBy(200, TimeUnit.MILLISECONDS);

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertValues(1, 99)
        .assertError(TimeoutException.class);
    }

    @Test
    public void timeoutNullChecks() {
        Function<Integer, Streamable<Integer>> f = v -> Streamable.just(v);

        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout((Function<Integer, Streamable<Integer>>)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout((Function<Integer, Streamable<Integer>>)null, Streamable.just(2)));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout(f, (Streamable<Integer>)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout((Streamable<Integer>)null, f));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout((Streamable<Integer>)null, f, Streamable.just(2)));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout(Streamable.just(1), (Function<Integer, Streamable<Integer>>)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout(Streamable.just(1), f, (Streamable<Integer>)null));
    }
}
