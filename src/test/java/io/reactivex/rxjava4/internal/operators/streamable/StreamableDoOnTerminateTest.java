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

import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableDoOnTerminateTest extends StreamableBaseTest {

    @Test
    public void normal() {
        var count = new AtomicInteger();

        Streamable.range(1, 5)
        .doOnTerminate(count::incrementAndGet)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);

        assertEquals(1, count.get());
    }

    @Test
    public void empty() {
        var count = new AtomicInteger();

        Streamable.<Integer>empty()
        .doOnTerminate(count::incrementAndGet)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();

        assertEquals(1, count.get());
    }

    @Test
    public void error() {
        var count = new AtomicInteger();

        Streamable.<Integer>error(new TestException())
        .doOnTerminate(count::incrementAndGet)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertEquals(1, count.get());
    }

    @Test
    public void errorAfterItems() {
        var count = new AtomicInteger();

        Streamable.just(1, 2)
        .concatWith(Streamable.error(new TestException()))
        .doOnTerminate(count::incrementAndGet)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1, 2);

        assertEquals(1, count.get());
    }

    @Test
    public void notCalledOnEarlyCancel() {
        var count = new AtomicInteger();

        Streamable.range(1, 5)
        .doOnTerminate(count::incrementAndGet)
        .take(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(0, count.get());
    }

    @Test
    public void actionCrash() {
        Streamable.range(1, 3)
        .doOnTerminate(() -> {
            throw new IOException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class, 1, 2, 3);
    }

    @Test
    public void actionCrashAfterError() {
        var ts = Streamable.<Integer>error(new TestException())
        .doOnTerminate(() -> {
            throw new IOException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        var suppressed = ts.errors().get(0).getSuppressed();
        assertEquals(1, suppressed.length);
        assertInstanceOf(IOException.class, suppressed[0]);
    }

    @Test
    public void runsBeforeCompletionIsRelayed() {
        var events = new ArrayList<String>();

        Streamable.just(1, 2)
        .doOnNext(v -> events.add("next:" + v))
        .doOnTerminate(() -> events.add("terminate"))
        .doOnComplete(() -> events.add("complete"))
        .doFinally(() -> events.add("finally"))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(List.of("next:1", "next:2", "terminate", "complete", "finally"), events);
    }

    @Test
    public void runsBeforeErrorIsRelayed() {
        var events = new ArrayList<String>();

        Streamable.<Integer>error(new TestException())
        .doOnTerminate(() -> events.add("terminate"))
        .doOnError(e -> events.add("error"))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertEquals(List.of("terminate", "error"), events);
    }

    @Test
    public void resubscribe() {
        var count = new AtomicInteger();
        var source = Streamable.just(1, 2).doOnTerminate(count::incrementAndGet);

        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2);
        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2);

        assertEquals(2, count.get());
    }

    @Test
    public void nullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).doOnTerminate(null));
    }
}
