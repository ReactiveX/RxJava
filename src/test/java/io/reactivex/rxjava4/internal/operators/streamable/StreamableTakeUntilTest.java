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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.Schedulers;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableTakeUntilTest extends StreamableBaseTest {

    @Test
    public void passthrough() throws Throwable {
        Streamable.range(1, 5)
        .takeUntil(Streamable.never())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void passthroughError() throws Throwable {
        Streamable.error(new TestException())
        .takeUntil(Streamable.never())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void timer() throws Throwable {
        Streamable.never()
        .takeUntil(Streamable.timer(10, TimeUnit.MILLISECONDS, Schedulers.single()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void empty() throws Throwable {
        Streamable.never()
        .takeUntil(Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void emptyOtherBeforeSynchronousMain() throws Throwable {
        var reads = new AtomicInteger();

        Streamable.range(1, 5)
        .doOnNext(_ -> reads.incrementAndGet())
        .takeUntil(Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();

        assertEquals(0, reads.get());
    }

    @Test
    public void timerFiresDuringSynchronousPull() throws Throwable {
        var scheduler = new TestScheduler();
        var cancelled = Disposable.empty();
        var cancelledDuringPull = new AtomicBoolean();

        Streamable.range(1, 5)
        .withCancellation(cancellation -> {
            cancellation.add(cancelled);
            return cancellation;
        })
        .doOnNext(_ -> {
            scheduler.advanceTimeBy(1, TimeUnit.SECONDS);
            cancelledDuringPull.set(cancelled.isDisposed());
        })
        .takeUntil(Streamable.timer(1, TimeUnit.SECONDS, scheduler))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();

        assertTrue(cancelledDuringPull.get());
    }

    @Test
    public void otherError() throws Throwable {
        Streamable.never()
        .takeUntil(Streamable.error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void realtime() {
        withRetry(3, () -> {
            Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, Schedulers.single())
            .takeUntil(Streamable.timer(250, TimeUnit.MILLISECONDS, Schedulers.virtual()))
            .test()
            .awaitDone(5, TimeUnit.SECONDS)
            .assertResult(1L, 2L, 3L);
        });
    }

    @Test
    public void realtimeDebug() throws Throwable {
        withCachedExecutor(exec -> {
            withRetry(3, () -> {
                Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, Schedulers.single())
                .takeUntil(Streamable.timer(250, TimeUnit.MILLISECONDS, Schedulers.virtual()))
                .test(exec)
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1L, 2L, 3L);
            });
        });
    }

    @Test
    public void neverNeverEMpty() throws Throwable {
        Streamable.never()
        .takeUntil(Streamable.never())
        .takeUntil(Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void longTimer() throws Throwable {
        Streamable.range(1, 5)
        .takeUntil(Streamable.timer(1, TimeUnit.MINUTES, Schedulers.single()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void predicatePassthrough() throws Throwable {
        Streamable.range(1, 5)
        .takeUntil((Integer v) -> v > 10)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void predicateStopsAtFourth() throws Throwable {
        Streamable.range(1, 5)
        .takeUntil((Integer v) -> v == 4)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4);
    }

    @Test
    public void predicateStopsAtFourthDebug() throws Throwable {
        withCachedExecutor(exec -> {
            Streamable.range(1, 5)
            .takeUntil((Integer v) -> v == 4)
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertResult(1, 2, 3, 4);
        });
    }

    @Test
    public void predicateStopsAtFirst() throws Throwable {
        Streamable.range(1, 5)
        .takeUntil((Integer v) -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void predicateErrorPassthrough() throws Throwable {
        Streamable.<Integer>error(new TestException())
        .takeUntil((Integer v) -> v > 10)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void predicateCrashes() throws Throwable {
        Streamable.range(1, 5)
        .takeUntil((Integer v) -> { throw new IOException(); })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class);
    }
}
