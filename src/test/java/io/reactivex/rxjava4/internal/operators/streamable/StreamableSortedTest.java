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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Comparator;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableSortedTest extends StreamableBaseTest {

    @Test
    public void naturalOrder() throws Throwable {
        Streamable.just(5, 3, 1, 4, 2)
        .sorted()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void comparatorOrder() throws Throwable {
        Streamable.just(1, 3, 5, 4, 2)
        .sorted(Comparator.<Integer>comparingInt(v -> -v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(5, 4, 3, 2, 1);
    }

    @Test
    public void singleItem() throws Throwable {
        Streamable.just(1)
        .sorted()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void empty() throws Throwable {
        Streamable.empty()
        .sorted()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void error() throws Throwable {
        Streamable.error(new TestException())
        .sorted()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void itemsThenError() throws Throwable {
        Streamable.just(3, 1).concatWith(Streamable.error(new TestException()))
        .sorted()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void singlePullOnly() throws Throwable {
        var reads = new AtomicInteger();

        Streamable.just(3, 1, 2)
        .doOnNext(v -> reads.incrementAndGet())
        .sorted()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        assertEquals(3, reads.get());
    }

    @Test
    public void comparatorNull() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).sorted(null));
    }
}
