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
import java.util.NoSuchElementException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableBlockingSingleTest extends StreamableBaseTest {

    @Test
    public void blockingSingleNormal() {
        assertEquals(1, Streamable.just(1).blockingSingle());
    }

    @Test
    public void blockingSingleEmptyThrows() {
        assertThrows(NoSuchElementException.class, () -> Streamable.<Integer>empty().blockingSingle());
    }

    @Test
    public void blockingSingleManyThrowsAndStopsThePull() {
        var source = new CountingStreamable<>(Streamable.range(1, 5));

        var ex = assertThrows(IllegalArgumentException.class, source::blockingSingle);

        assertEquals("Sequence contains more than one element!", ex.getMessage());
        assertEquals(2, source.pulls.get(), "the pull must stop at the second item");
        assertEquals(1, source.finishes.get(), "finish awaited exactly once");
    }

    @Test
    public void blockingSingleErrorUnchecked() {
        var ex = assertThrows(TestException.class, () -> Streamable.<Integer>error(new TestException("test")).blockingSingle());

        assertEquals("test", ex.getMessage());
    }

    @Test
    public void blockingSingleErrorChecked() {
        var ex = assertThrows(CompletionException.class, () -> Streamable.<Integer>error(new IOException()).blockingSingle());

        assertTrue(ex.getCause() instanceof IOException, "Wrong exception? " + ex.getCause());
    }

    @Test
    public void blockingSingleErrorFatalIsRethrownAsIs() {
        var ex = assertThrows(AssertionError.class, () -> Streamable.<Integer>error(new AssertionError("fatal")).blockingSingle());

        assertEquals("fatal", ex.getMessage());
    }

    @Test
    public void blockingSingleNextAndFinishCrash() {
        var ex = assertThrows(TestException.class, StreamableFailingFinish.MAIN_FAILS::blockingSingle);

        assertEquals("StreamableFailingFinish.next()", ex.getMessage());
        assertTrue(ex.getSuppressed()[0] instanceof TestException, "Wrong exception? " + ex.getSuppressed()[0]);
        assertEquals("StreamableFailingFinish.finish()", ex.getSuppressed()[0].getMessage());
    }

    @Test
    public void blockingSingleFinishCrash() {
        var ex = assertThrows(TestException.class, StreamableFailingFinish.MAIN_COMPLETES::blockingSingle);

        assertEquals("StreamableFailingFinish.finish()", ex.getMessage());
    }

    @Test
    public void blockingSingleWaitsForTheItem() throws Throwable {
        var scheduler = new TestScheduler();
        var source = new CountingStreamable<>(Streamable.timer(1, TimeUnit.SECONDS, scheduler));
        var result = new CompletableFuture<Long>();
        var thread = Thread.ofVirtual().start(() -> result.complete(source.blockingSingle()));

        // the timer is scheduled when the blocking call opens the stream
        assertTrue(source.opened.await(5, TimeUnit.SECONDS), "the stream was not opened");
        assertFalse(result.isDone(), "item received without any virtual time passing");

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(0L, result.get(5, TimeUnit.SECONDS));
        thread.join(5000);
        assertEquals(1, source.finishes.get(), "finish awaited exactly once");
    }

    @Test
    public void blockingSingleDefaultNormal() {
        assertEquals(1, Streamable.just(1).blockingSingle(2));
    }

    @Test
    public void blockingSingleDefaultEmpty() {
        assertEquals(2, Streamable.<Integer>empty().blockingSingle(2));
    }

    @Test
    public void blockingSingleDefaultManyThrowsAndStopsThePull() {
        var source = new CountingStreamable<>(Streamable.range(1, 5));

        var ex = assertThrows(IllegalArgumentException.class, () -> source.blockingSingle(0));

        assertEquals("Sequence contains more than one element!", ex.getMessage());
        assertEquals(2, source.pulls.get(), "the pull must stop at the second item");
        assertEquals(1, source.finishes.get(), "finish awaited exactly once");
    }

    @Test
    public void blockingSingleDefaultErrorUnchecked() {
        var ex = assertThrows(TestException.class, () -> Streamable.<Integer>error(new TestException("test")).blockingSingle(0));

        assertEquals("test", ex.getMessage());
    }

    @Test
    public void blockingSingleDefaultNull() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).blockingSingle(null));
    }

    @Test
    public void blockingSingleAgreesWithTheSingleOperator() throws Exception {
        List<Streamable<Integer>> sources = List.of(
                Streamable.just(1),
                Streamable.empty(),
                Streamable.range(1, 3),
                Streamable.error(new TestException("test")),
                Streamable.error(new IOException()));

        for (var source : sources) {
            assertSameOutcome(() -> source.singleOrError().blockingGet(), source::blockingSingle);
            assertSameOutcome(() -> source.single(0).blockingGet(), () -> source.blockingSingle(0));
        }
    }

    /**
     * Asserts that both callables return an equal value or fail with an exception of the same
     * class carrying the same message.
     */
    static void assertSameOutcome(Callable<?> expected, Callable<?> actual) throws Exception {
        Object expectedValue;
        Exception expectedFailure;
        try {
            expectedValue = expected.call();
            expectedFailure = null;
        } catch (Exception ex) {
            expectedValue = null;
            expectedFailure = ex;
        }
        if (expectedFailure != null) {
            var actualFailure = assertThrows(expectedFailure.getClass(), actual::call);
            assertEquals(expectedFailure.getMessage(), actualFailure.getMessage(), "different failure?");
        } else {
            assertEquals(expectedValue, actual.call(), "different value?");
        }
    }

    /** Counts the {@code next()} and {@code finish()} invocations of the wrapped streamer. */
    static final class CountingStreamable<T> implements Streamable<T> {

        final Streamable<T> source;

        final CountDownLatch opened = new CountDownLatch(1);

        final AtomicInteger pulls = new AtomicInteger();

        final AtomicInteger finishes = new AtomicInteger();

        CountingStreamable(Streamable<T> source) {
            this.source = source;
        }

        @Override
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
            var streamer = source.stream(cancellation);
            opened.countDown();
            return new CountingStreamer<>(streamer, this);
        }
    }

    static final class CountingStreamer<T> implements Streamer<T> {

        final Streamer<T> upstream;

        final CountingStreamable<T> parent;

        CountingStreamer(Streamer<T> upstream, CountingStreamable<T> parent) {
            this.upstream = upstream;
            this.parent = parent;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            parent.pulls.incrementAndGet();
            return upstream.next();
        }

        @Override
        public @NonNull T current() {
            return upstream.current();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            parent.finishes.incrementAndGet();
            return upstream.finish();
        }
    }
}
