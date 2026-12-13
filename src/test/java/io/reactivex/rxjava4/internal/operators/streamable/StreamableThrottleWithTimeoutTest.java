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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableThrottleWithTimeoutTest extends StreamableBaseTest {

    @Test
    public void throttleWithTimeoutNormal() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleWithTimeout(50, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L, 2L, 3L, 4L, 5L);
    }

    @Test
    public void throttleWithTimeoutSuppressed() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 30, TimeUnit.MILLISECONDS, scheduler)
                .throttleWithTimeout(100, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // each item restarts the timeout, only the last one outlives its window
        to.assertResult(5L);
    }

    @Test
    public void throttleWithTimeoutCompletionEmitsPending() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleWithTimeout(200, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
    }

    @Test
    public void throttleWithTimeoutOnDropped() {
        var scheduler = new TestScheduler();
        var dropped = new ArrayList<Long>();

        var to = Streamable.intervalRange(1, 3, 0, 30, TimeUnit.MILLISECONDS, scheduler)
                .throttleWithTimeout(100, TimeUnit.MILLISECONDS, scheduler, dropped::add)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
        assertEquals(List.of(1L, 2L), dropped);
    }

    @Test
    public void throttleWithTimeoutAliasesDebounce() {
        var source = Streamable.just(1);
        var scheduler = Schedulers.trampoline();
        Consumer<Integer> onDropped = _ -> { };

        // the overloads are aliases of the timed debounce overloads
        assertEquals(source.debounce(1, TimeUnit.SECONDS), source.throttleWithTimeout(1, TimeUnit.SECONDS));
        assertEquals(source.debounce(1, TimeUnit.SECONDS, scheduler), source.throttleWithTimeout(1, TimeUnit.SECONDS, scheduler));
        assertEquals(source.debounce(1, TimeUnit.SECONDS, scheduler, onDropped),
                source.throttleWithTimeout(1, TimeUnit.SECONDS, scheduler, onDropped));
        assertInstanceOf(StreamableDebounceTimed.class, source.throttleWithTimeout(1, TimeUnit.SECONDS, scheduler, onDropped));
    }

    @Test
    public void throttleWithTimeoutDefaultScheduler() {
        Streamable.<Integer>empty()
                .throttleWithTimeout(1, TimeUnit.MINUTES)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void throttleWithTimeoutNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleWithTimeout(1, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleWithTimeout(1, null, Schedulers.trampoline()));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleWithTimeout(1, TimeUnit.SECONDS, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleWithTimeout(1, TimeUnit.SECONDS, Schedulers.trampoline(), null));
    }
}
