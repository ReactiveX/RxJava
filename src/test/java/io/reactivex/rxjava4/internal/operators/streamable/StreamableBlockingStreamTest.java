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
import java.util.List;
import java.util.concurrent.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.operators.streamable.StreamableBlockingIterableTest.CountingStreamable;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableBlockingStreamTest extends StreamableBaseTest {

    @Test
    public void blockingStreamNormal() {
        var source = new CountingStreamable<>(Streamable.range(1, 5), null);

        var list = source.blockingStream().toList();

        assertEquals(List.of(1, 2, 3, 4, 5), list);
        assertEquals(6, source.pulls.get(), "the end of the sequence must be pulled exactly once");
        assertEquals(1, source.finishes.get(), "finish awaited exactly once");
    }

    @Test
    public void blockingStreamEmpty() {
        assertEquals(0, Streamable.<Integer>empty().blockingStream().count());
    }

    @Test
    public void blockingStreamIsSequential() {
        assertFalse(Streamable.just(1).blockingStream().isParallel());
    }

    @Test
    public void blockingStreamIntermediateStages() {
        var list = Streamable.range(1, 10).blockingStream()
                .filter(v -> v % 2 == 0)
                .map(v -> v * 10)
                .limit(3)
                .toList();

        assertEquals(List.of(20, 40, 60), list);
    }

    @Test
    public void blockingStreamErrorUncheckedPropagates() {
        var ex = assertThrows(TestException.class, () -> {
            Streamable.<Integer>error(new TestException("test")).blockingStream().toList();
        });

        assertEquals("test", ex.getMessage());
    }

    @Test
    public void blockingStreamErrorCheckedPropagates() {
        var ex = assertThrows(CompletionException.class, () -> {
            Streamable.<Integer>error(new IOException()).blockingStream().toList();
        });

        assertTrue(ex.getCause() instanceof IOException, "Wrong exception? " + ex.getCause());
    }

    @Test
    public void blockingStreamCloseCancelsThePull() {
        var source = new CountingStreamable<>(Streamable.range(1, 5), null);

        try (var stream = source.blockingStream()) {
            var iterator = stream.iterator();

            assertEquals(1, iterator.next());
            assertEquals(0, source.finishes.get(), "finish awaited too early");
        }

        assertEquals(1, source.pulls.get(), "items pulled after close()");
        assertEquals(1, source.finishes.get(), "close() must finish the stream once");
    }

    @Test
    public void blockingStreamCloseAfterConsumptionDoesNotFinishTwice() {
        var source = new CountingStreamable<>(Streamable.range(1, 3), null);

        try (var stream = source.blockingStream()) {
            assertEquals(List.of(1, 2, 3), stream.toList());
        }

        assertEquals(1, source.finishes.get(), "finish awaited more than once");
    }

    @Test
    public void blockingStreamCloseFailurePropagates() {
        var source = new CountingStreamable<>(Streamable.range(1, 5), new TestException("finish"));
        var stream = source.blockingStream();

        var ex = assertThrows(TestException.class, stream::close);

        assertEquals("finish", ex.getMessage());
        assertEquals(1, source.finishes.get(), "finish awaited more than once");
    }

    @Test
    public void blockingStreamUsingResourceIsReleasedOnClose() {
        var released = new CompletableFuture<Void>();
        var stream = Streamable
                .using(() -> 1, _ -> Streamable.range(1, 5), _ -> released.complete(null))
                .blockingStream();

        assertEquals(1, stream.iterator().next());
        assertFalse(released.isDone(), "resource released before close()");

        stream.close();

        assertTrue(released.isDone(), "resource not released by close()");
    }

    @Test
    public void blockingStreamUsingResourceIsReleasedOnExhaustion() {
        var released = new CompletableFuture<Void>();

        var list = Streamable
                .using(() -> 1, _ -> Streamable.range(1, 3), _ -> released.complete(null))
                .blockingStream()
                .toList();

        assertEquals(List.of(1, 2, 3), list);
        assertTrue(released.isDone(), "resource not released by the end of the sequence");
    }

    @Test
    public void blockingStreamWaitsForTheNextItem() throws Throwable {
        var scheduler = new TestScheduler();
        var stream = Streamable
                .intervalRange(1, 3, 1, 1, TimeUnit.SECONDS, scheduler)
                .blockingStream();
        var first = new CompletableFuture<Long>();
        var thread = Thread.ofVirtual().start(() -> first.complete(stream.iterator().next()));

        assertFalse(first.isDone(), "item received without any virtual time passing");

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(1L, first.get(5, TimeUnit.SECONDS));
        thread.join(5000);

        stream.close();
    }
}
