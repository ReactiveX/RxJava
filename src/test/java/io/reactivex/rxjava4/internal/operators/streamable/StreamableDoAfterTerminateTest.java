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
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableDoAfterTerminateTest extends StreamableBaseTest {

    @Test
    public void normal() {
        var count = new AtomicInteger();

        Streamable.range(1, 5)
        .doAfterTerminate(count::incrementAndGet)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);

        assertEquals(1, count.get());
    }

    @Test
    public void empty() {
        var count = new AtomicInteger();

        Streamable.<Integer>empty()
        .doAfterTerminate(count::incrementAndGet)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();

        assertEquals(1, count.get());
    }

    @Test
    public void error() {
        var count = new AtomicInteger();

        Streamable.<Integer>error(new TestException())
        .doAfterTerminate(count::incrementAndGet)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertEquals(1, count.get());
    }

    @Test
    public void errorAfterItems() {
        var count = new AtomicInteger();

        Streamable.just(1, 2)
        .concatWith(Streamable.<Integer>error(new TestException()))
        .doAfterTerminate(count::incrementAndGet)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1, 2);

        assertEquals(1, count.get());
    }

    @Test
    public void notCalledOnEarlyCancel() {
        var count = new AtomicInteger();

        Streamable.range(1, 5)
        .doAfterTerminate(count::incrementAndGet)
        .take(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(0, count.get());
    }

    @Test
    public void notCalledOnCancel() throws Throwable {
        var count = new AtomicInteger();
        var done = new CountDownLatch(1);
        var canceller = new CompositeDisposable();
        var d = Streamable.<Integer>never()
                .doAfterTerminate(count::incrementAndGet)
                .doFinally(done::countDown)
                .forEach(_ -> { }, canceller);

        awaitCondition(true, () -> canceller.size() >= 2, 5_000, "The consumption did not start");

        canceller.dispose();

        assertThrows(CancellationException.class, d::await);
        assertTrue(done.await(5, TimeUnit.SECONDS), "The stream was not finished");

        assertEquals(0, count.get());
    }

    @Test
    public void calledOnUpstreamCancellationException() {
        var count = new AtomicInteger();

        var str = Streamable.<Integer>error(new CancellationException("upstream"))
                .doAfterTerminate(count::incrementAndGet)
                .stream(new CompositeDisposable());

        var ex = assertThrows(CompletionException.class, str::awaitNext);
        assertInstanceOf(CancellationException.class, ex.getCause());
        str.awaitFinish();

        assertEquals(1, count.get());
    }

    @Test
    public void actionCrash() {
        Streamable.range(1, 3)
        .doAfterTerminate(() -> {
            throw new IOException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class, 1, 2, 3);
    }

    @Test
    public void actionCrashAfterError() {
        var ts = Streamable.<Integer>error(new TestException())
        .doAfterTerminate(() -> {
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
    public void runsAfterCompletion() {
        var events = new ArrayList<String>();

        Streamable.just(1, 2)
        .doOnNext(v -> events.add("next:" + v))
        .doAfterTerminate(() -> events.add("afterTerminate"))
        .doOnComplete(() -> events.add("complete"))
        .doFinally(() -> events.add("finally"))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(List.of("next:1", "next:2", "complete", "afterTerminate", "finally"), events);
    }

    @Test
    public void runsAfterTerminalIsRelayed() {
        var events = new ArrayList<String>();

        var str = Streamable.just(1, 2)
                .doAfterTerminate(() -> events.add("afterTerminate"))
                .stream(new CompositeDisposable());

        while (str.awaitNext()) {
            str.current();
            events.add("next");
        }
        events.add("terminal");
        str.awaitFinish();

        assertEquals(List.of("next", "next", "terminal", "afterTerminate"), events);
    }

    @Test
    public void resubscribe() {
        var count = new AtomicInteger();
        var source = Streamable.just(1, 2).doAfterTerminate(count::incrementAndGet);

        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2);
        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2);

        assertEquals(2, count.get());
    }

    @Test
    public void nullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).doAfterTerminate(null));
    }
}
