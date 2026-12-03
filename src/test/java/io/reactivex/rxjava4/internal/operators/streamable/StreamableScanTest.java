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

public class StreamableScanTest extends StreamableBaseTest {

    @Test
    public void scanNormal() throws Throwable {
        Streamable.just(1, 2, 3)
        .scan((a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 3, 6);
    }

    @Test
    public void scanSingleItem() throws Throwable {
        Streamable.just(5)
        .scan((a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(5);
    }

    @Test
    public void scanEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .scan((a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void scanError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .scan((a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void scanAccumulatorCrash() throws Throwable {
        Streamable.just(1, 2)
        .scan((a, b) -> { throw new TestException("accumulator"); })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void scanSeedNormal() throws Throwable {
        Streamable.just(1, 2, 3)
        .scan(0, Integer::sum)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 3, 6);
    }

    @Test
    public void scanSeedEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .scan(42, (a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void scanSeedError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .scan(0, Integer::sum)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void scanWithNormal() throws Throwable {
        Streamable.just(1, 2, 3)
        .scanWith(() -> 100, (a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(101, 103, 106);
    }

    @Test
    public void scanWithFreshSeedPerSubscriber() throws Throwable {
        Streamable.just(1, 2)
        .scanWith(AtomicInteger::new, (acc, v) -> {
            acc.addAndGet(v);
            return acc;
        })
        .map(AtomicInteger::get)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 3);

        Streamable.just(1, 2)
        .scanWith(AtomicInteger::new, (acc, v) -> {
            acc.addAndGet(v);
            return acc;
        })
        .map(AtomicInteger::get)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 3);
    }

    @Test
    public void seedSupplierCrash() throws Throwable {
        Streamable.just(1)
        .<Integer>scanWith(() -> { throw new TestException("seed"); }, (a, b) -> a + b)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void nullArguments() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).scan(null));
        assertThrows(NullPointerException.class, () -> Streamable.<Integer>just(1).scan(null, (a, b) -> a));
        assertThrows(NullPointerException.class, () -> Streamable.<Integer>just(1).scan(0, null));
        assertThrows(NullPointerException.class, () -> Streamable.<Integer>just(1).scanWith(null, (a, b) -> a));
        assertThrows(NullPointerException.class, () -> Streamable.<Integer>just(1).scanWith(() -> 0, null));
    }
}
