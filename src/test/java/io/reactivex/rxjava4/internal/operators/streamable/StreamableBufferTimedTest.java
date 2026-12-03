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

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableBufferTimedTest extends StreamableBaseTest {

    @Test
    public void timedMarkers() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 8, 0, 50, TimeUnit.MILLISECONDS, scheduler)
        .buffer(120, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(List.of(1L, 2L, 3L), List.of(4L, 5L), List.of(6L, 7L, 8L));
    }

    @Test
    public void timedEmptyMainFlushesEmptyBuffer() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>empty()
        .buffer(1, TimeUnit.MINUTES, scheduler)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.<Integer>of());
    }

    @Test
    public void timedErrorDropsBuffer() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>error(new TestException("error"))
        .buffer(1, TimeUnit.MINUTES, scheduler)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void timedDefaultSchedulerFlush() {
        Streamable.range(1, 5)
        .buffer(100, TimeUnit.MILLISECONDS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2, 3, 4, 5));
    }

    @Test
    public void timedUnitNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer(1, (TimeUnit)null));
    }

    @Test
    public void timedSchedulerNull() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).buffer(1, TimeUnit.MILLISECONDS, null));
    }

    @Test
    public void timedNoItemsEmitsEmptyBuffers() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
        .buffer(100, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(450, TimeUnit.MILLISECONDS);

        to.assertValueCount(4);
        for (var value : to.values()) {
            assertEquals(List.of(), value);
        }
        to.assertNotComplete();
    }
}
