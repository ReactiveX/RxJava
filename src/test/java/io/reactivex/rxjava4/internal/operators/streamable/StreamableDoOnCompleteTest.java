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

public class StreamableDoOnCompleteTest extends StreamableBaseTest {

    @Test
    public void normal() {
        var count = new AtomicInteger();

        Streamable.range(1, 5)
        .doOnComplete(count::incrementAndGet)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);

        assertEquals(1, count.get());
    }

    @Test
    public void empty() {
        var count = new AtomicInteger();

        Streamable.<Integer>empty()
        .doOnComplete(count::incrementAndGet)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();

        assertEquals(1, count.get());
    }

    @Test
    public void errorDoesNotInvoke() {
        var count = new AtomicInteger();

        Streamable.<Integer>error(new TestException())
        .doOnComplete(count::incrementAndGet)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertEquals(0, count.get());
    }

    @Test
    public void errorAfterItemsDoesNotInvoke() {
        var count = new AtomicInteger();

        Streamable.just(1, 2)
        .concatWith(Streamable.error(new TestException()))
        .doOnComplete(count::incrementAndGet)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1, 2);

        assertEquals(0, count.get());
    }

    @Test
    public void earlyCancelDoesNotInvoke() {
        var count = new AtomicInteger();

        Streamable.range(1, 5)
        .doOnComplete(count::incrementAndGet)
        .take(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(0, count.get());
    }

    @Test
    public void actionCrash() {
        Streamable.range(1, 3)
        .doOnComplete(() -> {
            throw new IOException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class, 1, 2, 3);
    }

    @Test
    public void actionCrashOnEmpty() {
        Streamable.<Integer>empty()
        .doOnComplete(() -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void runsAfterAllItems() {
        var events = new ArrayList<String>();

        Streamable.just(1, 2)
        .doOnNext(v -> events.add("next:" + v))
        .doOnComplete(() -> events.add("complete"))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(List.of("next:1", "next:2", "complete"), events);
    }

    @Test
    public void resubscribe() {
        var count = new AtomicInteger();
        var source = Streamable.just(1, 2).doOnComplete(count::incrementAndGet);

        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2);
        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2);

        assertEquals(2, count.get());
    }

    @Test
    public void nullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).doOnComplete(null));
    }
}
