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

import java.util.NoSuchElementException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableToFutureTest extends StreamableBaseTest {

    @Test
    public void firstItem() throws Throwable {
        var f = Streamable.just(1, 2, 3).toFuture();

        assertEquals(1, f.get().intValue());
        assertTrue(f.isDone());
    }

    @Test
    public void pullsNoFurtherItemAfterTheFirst() throws Throwable {
        var pulls = new AtomicInteger();

        assertEquals(1, Streamable.range(1, 5)
                .doOnNext(_ -> pulls.incrementAndGet())
                .toFuture()
                .get()
                .intValue());
        assertEquals(1, pulls.get());
    }

    @Test
    public void getWithTimeout() throws Throwable {
        assertEquals(1, Streamable.just(1).toFuture().get(5, TimeUnit.SECONDS).intValue());
    }

    @Test
    public void emptyFailsWithNoSuchElement() {
        var f = Streamable.<Integer>empty().toFuture();

        var ex = assertThrows(ExecutionException.class, f::get);
        assertInstanceOf(NoSuchElementException.class, ex.getCause());
    }

    @Test
    public void failure() {
        var te = new TestException();

        var ex = assertThrows(ExecutionException.class, () -> Streamable.<Integer>error(te).toFuture().get());
        assertSame(te, ex.getCause(), "the future's failure differs");
    }

    @Test
    public void cancelStopsThePull() throws Throwable {
        var started = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        Streamable<Integer> source = cancellation -> {
            started.countDown();
            return Streamable.<Integer>never().stream(cancellation);
        };

        var f = source.doFinally(finished::countDown).toFuture();

        assertTrue(started.await(5, TimeUnit.SECONDS), "The consumption did not start");

        assertTrue(f.cancel(true));
        assertTrue(f.isCancelled());
        assertThrows(CancellationException.class, f::get);
        assertTrue(finished.await(5, TimeUnit.SECONDS), "The stream was not finished");
    }

    @Test
    public void cancelBeforeTheConsumptionStarts() {
        var f = Streamable.<Integer>never().toFuture();

        assertTrue(f.cancel(true));
        assertThrows(CancellationException.class, f::get);
    }

    @Test
    public void cancelAfterCompletionReturnsFalse() throws Throwable {
        var f = Streamable.just(1).toFuture();
        assertEquals(1, f.get().intValue());

        assertFalse(f.cancel(true));
        assertEquals(1, f.get().intValue());
    }
}
