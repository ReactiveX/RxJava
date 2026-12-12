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

public class StreamableDebounceTest extends StreamableBaseTest {

    @Test
    public void debounceIndicatorNormal() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .debounce(v -> Streamable.timer(50, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L, 2L, 3L);
    }

    @Test
    public void debounceIndicatorSuppressed() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .debounce(v -> Streamable.timer(150, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
    }

    @Test
    public void debounceIndicatorEmpty() {
        Streamable.range(1, 3)
        .debounce(v -> Streamable.<Integer>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(3);
    }

    @Test
    public void debounceIndicatorErrors() {
        var to = Streamable.just(1).concatWith(Streamable.never())
        .debounce((Function<Integer, Streamable<Integer>>)v -> Streamable.error(new TestException()))
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void debounceIndicatorUpstreamErrorDropsPending() {
        var to = Streamable.range(1, 2)
        .concatWith(Streamable.error(new TestException()))
        .debounce(v -> Streamable.<Integer>never())
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void debounceIndicatorMapperCrash() {
        var to = Streamable.just(1)
        .debounce((Function<Integer, Streamable<Integer>>)v -> {
            throw new TestException();
        })
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void debounceIndicatorMapperReturnsNull() {
        var to = Streamable.just(1)
        .debounce((Function<Integer, Streamable<Integer>>)v -> null)
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(NullPointerException.class)
        .assertError(e -> "The debounceIndicator returned a null Streamable.".equals(e.getMessage()));
    }

    @Test
    public void debounceNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).debounce((Function<Integer, Streamable<Integer>>)null));
    }
}
