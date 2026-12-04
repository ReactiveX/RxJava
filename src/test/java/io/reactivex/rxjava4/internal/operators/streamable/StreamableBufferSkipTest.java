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

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Supplier;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableBufferSkipTest extends StreamableBaseTest {

    @Test
    public void bufferSkip() throws Throwable {
        Streamable.range(1, 10)
        .buffer(2, 3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2), List.of(4, 5), List.of(7, 8), List.of(10));
    }

    @Test
    public void bufferSkipRemainder() throws Throwable {
        Streamable.range(1, 7)
        .buffer(2, 3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2), List.of(4, 5), List.of(7));
    }

    @Test
    public void bufferSkipEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .buffer(2, 3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void bufferSkipError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .buffer(2, 3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void bufferOverlapping() throws Throwable {
        Streamable.range(1, 5)
        .buffer(3, 1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2, 3), List.of(2, 3, 4), List.of(3, 4, 5), List.of(4, 5), List.of(5));
    }

    @Test
    public void bufferOverlappingEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .buffer(3, 1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void bufferOverlappingError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .buffer(3, 1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void bufferSupplier() throws Throwable {
        Streamable.range(1, 5)
        .buffer(2, (Supplier<List<Integer>>)ArrayList::new)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2), List.of(3, 4), List.of(5));
    }

    @Test
    public void bufferSupplierSkip() throws Throwable {
        Streamable.range(1, 10)
        .buffer(2, 3, (Supplier<List<Integer>>)ArrayList::new)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2), List.of(4, 5), List.of(7, 8), List.of(10));
    }

    @Test
    public void bufferSupplierOverlapping() throws Throwable {
        Streamable.range(1, 5)
        .buffer(3, 1, (Supplier<List<Integer>>)ArrayList::new)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2, 3), List.of(2, 3, 4), List.of(3, 4, 5), List.of(4, 5), List.of(5));
    }

    @Test
    public void bufferSupplierEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .buffer(2, () -> new ArrayList<Integer>())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void bufferSupplierReturnsNull() throws Throwable {
        Streamable.just(1)
        .buffer(1, () -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void bufferSupplierCrashes() throws Throwable {
        Streamable.just(1)
        .buffer(1, () -> {
            throw new TestException("supplier");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void bufferSkipSupplierCrashes() throws Throwable {
        Streamable.just(1)
        .buffer(1, 2, () -> {
            throw new TestException("supplier");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void bufferOverlapSupplierCrashes() throws Throwable {
        Streamable.just(1)
        .buffer(2, 1, () -> {
            throw new TestException("supplier");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void bufferCustomCollectionSet() throws Throwable {
        Streamable.just(1, 1, 2, 2, 3, 3, 4, 4)
        .buffer(3, (Supplier<Set<Integer>>)LinkedHashSet::new)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(Set.of(1, 2), Set.of(2, 3), Set.of(4));
    }

    @Test
    public void bufferAsyncSkipAndOverlap() throws Throwable {
        var scheduler = new TestScheduler();

        var skipTo = Streamable.intervalRange(1, 5, 10, 10, TimeUnit.MILLISECONDS, scheduler)
        .buffer(2, 3)
        .toObservable()
        .test();

        var overlapTo = Streamable.intervalRange(1, 4, 10, 10, TimeUnit.MILLISECONDS, scheduler)
        .buffer(3, 2)
        .toObservable()
        .test();

        var exactTo = Streamable.intervalRange(1, 5, 10, 10, TimeUnit.MILLISECONDS, scheduler)
        .buffer(2, (Supplier<List<Long>>)ArrayList::new)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        skipTo.assertResult(List.of(1L, 2L), List.of(4L, 5L));
        overlapTo.assertResult(List.of(1L, 2L, 3L), List.of(3L, 4L));
        exactTo.assertResult(List.of(1L, 2L), List.of(3L, 4L), List.of(5L));
    }

    @Test
    public void bufferInvalidArgumentsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).buffer(0, 1));
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).buffer(-1, 1));
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).buffer(1, 0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).buffer(1, -1));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).buffer(1, (Supplier<List<Integer>>)null));
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).buffer(0, (Supplier<List<Integer>>)null));
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).buffer(1, 0, (Supplier<List<Integer>>)null));
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).buffer(0, 1, (Supplier<List<Integer>>)null));
    }
}
