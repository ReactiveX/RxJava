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

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableSwitchIfEmptyTest extends StreamableBaseTest {

    @Test
    public void passthrough() throws Throwable {
        Streamable.range(1, 5)
        .switchIfEmpty(Streamable.just(0))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void passthroughNoOtherPull() throws Throwable {
        var pulls = new AtomicInteger();

        Streamable.range(1, 5)
        .switchIfEmpty(Streamable.defer(() -> {
            pulls.incrementAndGet();
            return Streamable.just(0);
        }))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);

        assertEquals(0, pulls.get());
    }

    @Test
    public void passthroughError() throws Throwable {
        Streamable.error(new TestException())
        .switchIfEmpty(Streamable.just(0))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void mainEmptyOtherSingle() throws Throwable {
        Streamable.empty()
        .switchIfEmpty(Streamable.just(10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10);
    }

    @Test
    public void mainEmptyOtherRange() throws Throwable {
        Streamable.empty()
        .switchIfEmpty(Streamable.range(1, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void mainEmptyOtherError() throws Throwable {
        Streamable.empty()
        .switchIfEmpty(Streamable.error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void mainEmptyOtherEmpty() throws Throwable {
        Streamable.empty()
        .switchIfEmpty(Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void mainEmptyOtherPartialError() throws Throwable {
        Streamable.empty()
        .switchIfEmpty(Streamable.just(1).concatWith(Streamable.error(new TestException())))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void mainErrorOtherNotPulled() throws Throwable {
        var pulls = new AtomicInteger();

        Streamable.error(new TestException())
        .switchIfEmpty(Streamable.defer(() -> {
            pulls.incrementAndGet();
            return Streamable.just(0);
        }))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertEquals(0, pulls.get());
    }

    @Test
    public void defaultIfEmptyPassthrough() throws Throwable {
        Streamable.range(1, 5)
        .defaultIfEmpty(0)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void defaultIfEmptyOnEmpty() throws Throwable {
        Streamable.empty()
        .defaultIfEmpty(42)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(42);
    }

    @Test
    public void defaultIfEmptyError() throws Throwable {
        Streamable.error(new TestException())
        .defaultIfEmpty(42)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }
}
