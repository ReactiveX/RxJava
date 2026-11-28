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
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.observers.TestObserver;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableTimeoutTest extends StreamableBaseTest {

    @Test
    public void normal() throws Throwable {
        Streamable.range(1, 5)
        .timeout(1, TimeUnit.MINUTES, Schedulers.single(), Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void crash() throws Throwable {
        Streamable.error(new TestException())
        .timeout(1, TimeUnit.MINUTES, Schedulers.single(), Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void timesOut() throws Throwable {
        Streamable.<Integer>never()
        .timeout(100, TimeUnit.MILLISECONDS, Schedulers.single(), Streamable.range(6, 5))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(6, 7, 8, 9, 10);
    }

    @Test
    public void timesOutDuringSynchronousPull() throws Throwable {
        var scheduler = new TestScheduler();
        var cancelled = Disposable.empty();
        var cancelledDuringPull = new AtomicBoolean();

        Streamable.range(1, 2)
        .withCancellation(cancellation -> {
            cancellation.add(cancelled);
            return cancellation;
        })
        .doOnNext(item -> {
            if (item == 2) {
                scheduler.advanceTimeBy(2, TimeUnit.SECONDS);
                cancelledDuringPull.set(cancelled.isDisposed());
            }
        })
        .timeout(1, TimeUnit.SECONDS, scheduler, Streamable.just(99))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 99);

        assertTrue(cancelledDuringPull.get());
    }

    @Test
    public void timesOutBeforeSynchronousPull() throws Throwable {
        var upstreamPulled = new AtomicBoolean();

        Streamable.just(1)
        .doOnNext(item -> upstreamPulled.set(true))
        .timeout(0, TimeUnit.SECONDS, Schedulers.trampoline(), Streamable.just(99))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(99);

        assertFalse(upstreamPulled.get());
    }

    @Test
    public void timeoutCleanupFailureFinishesUpstreamOnce() {
        var scheduler = new TestScheduler();
        var error = new TestException();

        var observer = Streamable.using(() -> 1, _ -> Streamable.<Integer>never(), _ -> {
            throw error;
        })
        .timeout(1, TimeUnit.SECONDS, scheduler, Streamable.just(99))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(2, TimeUnit.SECONDS);

        observer.assertFailure(TestException.class)
        .assertError(e -> e == error && e.getSuppressed().length == 0);
    }

    @Test
    public void disposalDuringTimeoutCleanupSkipsFallback() {
        var scheduler = new TestScheduler();
        var observer = new TestObserver<Integer>();
        var fallbackStarted = new AtomicBoolean();

        Streamable.using(() -> 1,
                resource -> Streamable.just(resource).doOnNext(_ -> scheduler.advanceTimeBy(2, TimeUnit.SECONDS)),
                _ -> observer.dispose())
        .timeout(1, TimeUnit.SECONDS, scheduler, Streamable.defer(() -> {
            fallbackStarted.set(true);
            return Streamable.just(99);
        }))
        .toObservable()
        .subscribe(observer);

        assertTrue(observer.isDisposed());
        assertFalse(fallbackStarted.get());
        observer.assertEmpty();
    }

    @Test
    public void timesOutError() throws Throwable {
        Streamable.<Integer>never()
        .timeout(100, TimeUnit.MILLISECONDS, Schedulers.single(), Streamable.error(new TimeoutException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TimeoutException.class);
    }

    @Test
    public void timesOutDebug() throws Throwable {
        withCachedExecutor(exec -> {
            Streamable.<Integer>never()
            .timeout(100, TimeUnit.MILLISECONDS, Schedulers.single(), Streamable.range(6, 5))
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertResult(6, 7, 8, 9, 10);
        });
    }

    @Test
    public void finishFails() {
        StreamableFailingFinish.MAIN_COMPLETES
        .timeout(100, TimeUnit.MILLISECONDS, Schedulers.single(), Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }
}
