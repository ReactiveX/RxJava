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

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.BiFunction;

public class StreamableReduceTest extends StreamableBaseTest {

    @Test
    public void reduceNormal() throws Throwable {
        Streamable.just(1, 2, 3, 4)
        .reduce((a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10);
    }

    @Test
    public void reduceSingleItem() throws Throwable {
        Streamable.just(5)
        .reduce((a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(5);
    }

    @Test
    public void reduceEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .reduce((a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void reduceError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .reduce((a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void reduceCrash() throws Throwable {
        Streamable.just(1, 2)
        .reduce((a, b) -> { throw new TestException("reducer"); })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void reduceSeedNormal() throws Throwable {
        Streamable.just(1, 2, 3, 4)
        .reduce(0, Integer::sum)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10);
    }

    @Test
    public void reduceSeedEmptyBackfillsSeed() throws Throwable {
        Streamable.<Integer>empty()
        .reduce(42, (a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(42);
    }

    @Test
    public void reduceSeedError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .reduce(0, Integer::sum)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void reduceWithNormal() throws Throwable {
        Streamable.just(1, 2, 3, 4)
        .reduceWith(() -> 0, (a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10);
    }

    @Test
    public void reduceWithEmptyBackfillsSeed() throws Throwable {
        Streamable.<Integer>empty()
        .reduceWith(() -> 42, (a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(42);
    }

    @Test
    public void reduceWithFreshSeedPerSubscriber() throws Throwable {
        Streamable.just(1, 2)
        .reduceWith(java.util.concurrent.atomic.AtomicInteger::new, (acc, v) -> {
            acc.addAndGet(v);
            return acc;
        })
        .map(AtomicInteger::get)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(3);
    }

    @Test
    public void seedSupplierCrash() throws Throwable {
        Streamable.just(1)
        .<Integer>reduceWith(() -> { throw new TestException("seed"); }, (a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void nullArguments() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).reduce((BiFunction<Integer, Integer, Integer>) null));
        assertThrows(NullPointerException.class, () -> Streamable.<Integer>just(1).reduce(null, (a, b) -> a));
        assertThrows(NullPointerException.class, () -> Streamable.<Integer>just(1).reduce(0, null));
        assertThrows(NullPointerException.class, () -> Streamable.<Integer>just(1).reduceWith(null, (a, b) -> a));
        assertThrows(NullPointerException.class, () -> Streamable.<Integer>just(1).reduceWith(() -> 0, null));
    }
}
