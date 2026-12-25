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
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableBlockingMostRecentTest extends StreamableBaseTest {

    /**
     * A streamer whose pulls wait on per-pull gates the test completes manually, making the
     * background puller's progress fully deterministic.
     */
    static final class GateStreamer implements Streamer<Integer>, Disposable {

        final AtomicInteger pulls = new AtomicInteger();

        final CountDownLatch finished = new CountDownLatch(1);

        final java.util.Queue<CompletableFuture<Boolean>> gates = new ConcurrentLinkedQueue<>();

        final java.util.Queue<Integer> values = new ConcurrentLinkedQueue<>();

        volatile boolean disposed;

        /** When set, dispose() completes the pending pull exceptionally with this throwable. */
        volatile Throwable disposeFailure;

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (disposed) {
                return NEXT_FALSE;
            }
            var gate = new CompletableFuture<Boolean>();
            gates.add(gate);
            // counted after the add so pulls == N implies the Nth gate is queued
            pulls.incrementAndGet();
            return gate;
        }

        @Override
        public @NonNull Integer current() {
            return Objects.requireNonNull(values.poll());
        }

        volatile boolean crashOnFinish;

        @Override
        public @NonNull CompletionStage<Void> finish() {
            finished.countDown();
            if (crashOnFinish) {
                throw new TestException("finish crash");
            }
            return FINISHED;
        }

        @Override
        public void dispose() {
            disposed = true;
            CompletableFuture<Boolean> pending;
            while ((pending = gates.poll()) != null) {
                var failure = disposeFailure;
                if (failure != null) {
                    pending.completeExceptionally(failure);
                } else {
                    pending.complete(false);
                }
            }
        }

        @Override
        public boolean isDisposed() {
            return disposed;
        }

        void deliver(int value) {
            values.add(value);
            assertTrue(gates.poll().complete(true), "a pull must be pending");
        }

        void end() {
            assertTrue(gates.poll().complete(false), "a pull must be pending");
        }

        void fail(Throwable ex) {
            assertTrue(gates.poll().completeExceptionally(ex), "a pull must be pending");
        }
    }

    @Test
    public void yieldsTheInitialItemWithoutBlocking() {
        var iterator = Streamable.<Integer>never().blockingMostRecent(5).iterator();

        assertTrue(iterator.hasNext());
        assertEquals(5, iterator.next());
        assertTrue(iterator.hasNext());
        assertEquals(5, iterator.next());

        ((Disposable)iterator).dispose();
    }

    @Test
    public void yieldsTheLatestSeenValue() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingMostRecent(0).iterator();

        assertEquals(0, iterator.next());

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        gate.deliver(7);
        // the second pull proves the first item was already remembered
        awaitCondition(true, () -> gate.pulls.get() == 2, 5_000, "The puller did not continue");
        assertEquals(7, iterator.next());

        ((Disposable)iterator).dispose();
    }

    @Test
    public void skipsItemsTheIteratorDidNotRead() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingMostRecent(0).iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        gate.deliver(1);
        awaitCondition(true, () -> gate.pulls.get() == 2, 5_000, "The puller did not continue");
        // item 1 is remembered but never read and is overwritten by item 2: values may be skipped
        gate.deliver(2);
        awaitCondition(true, () -> gate.pulls.get() == 3, 5_000, "The puller did not continue");

        assertEquals(2, iterator.next());

        ((Disposable)iterator).dispose();
    }

    @Test
    public void completionEndsTheIteration() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingMostRecent(0).iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        gate.deliver(1);
        awaitCondition(true, () -> gate.pulls.get() == 2, 5_000, "The item was not remembered yet");
        assertTrue(iterator.hasNext());
        assertEquals(1, iterator.next());

        // the pending gate 2 was already queued when pulls == 2 was observed
        gate.end();
        assertTrue(gate.finished.await(5, TimeUnit.SECONDS));
        assertFalse(iterator.hasNext());
        assertThrows(NoSuchElementException.class, iterator::next);
    }

    @Test
    public void errorIsRethrownByNext() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingMostRecent(0).iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        gate.fail(new TestException("boom"));

        assertTrue(gate.finished.await(5, TimeUnit.SECONDS));
        // the error is remembered and rethrown by next(), mostRecent never blocks
        awaitCondition(true, () -> {
            try {
                iterator.next();
                return false;
            } catch (TestException ex) {
                return true;
            }
        }, 5_000, "The error was not relayed yet");
        assertTrue(iterator.hasNext(), "hasNext stays true on error");
        assertThrows(TestException.class, iterator::next);
    }

    @Test
    public void disposeStopsTheBackgroundPuller() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingMostRecent(5).iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        gate.deliver(1);
        awaitCondition(true, () -> gate.pulls.get() == 2, 5_000, "The item was not remembered yet");
        ((Disposable)iterator).dispose();
        // disposing the gate completes the pending pull; the puller reports the end and stops
        awaitCondition(true, () -> gate.finished.getCount() == 0, 5_000, "The puller did not finish");

        assertEquals(2, gate.pulls.get(), "no further pull may happen after disposal");
        // the cancellation ends the sequence for the iterator as well
        assertFalse(iterator.hasNext());
        assertThrows(NoSuchElementException.class, iterator::next);
    }

    @Test
    public void removeIsUnsupported() {
        var iterator = Streamable.range(1, 1).blockingMostRecent(0).iterator();
        assertThrows(UnsupportedOperationException.class, iterator::remove);
    }

    @Test
    public void isDisposedReflectsTheCancellation() {
        var iterator = Streamable.<Integer>never().blockingMostRecent(0).iterator();
        Disposable d = (Disposable)iterator;
        assertFalse(d.isDisposed());
        d.dispose();
        d.dispose();
        assertTrue(d.isDisposed());
    }

    @Test
    public void finishCrashAfterDisposalIsUndeliverable() throws Throwable {
        withErrorTracking(errors -> {
            var gate = new GateStreamer();
            Streamable<Integer> source = cancellation -> {
                cancellation.add(gate);
                return gate;
            };

            var iterator = source.blockingMostRecent(0).iterator();

            awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
            gate.crashOnFinish = true;
            ((Disposable)iterator).dispose();
            assertTrue(gate.finished.await(5, TimeUnit.SECONDS));
            awaitCondition(true, () -> !errors.isEmpty(), 5_000, "The undeliverable was not reported yet");

            assertEquals(1, errors.size(), "undeliverable expected: " + errors);
            assertInstanceOf(TestException.class, errors.get(0).getCause());
        });
    }

    @Test
    public void finishCrashAfterCompletionIsUndeliverable() throws Throwable {
        withErrorTracking(errors -> {
            var gate = new GateStreamer();
            Streamable<Integer> source = cancellation -> {
                cancellation.add(gate);
                return gate;
            };

            var iterator = source.blockingMostRecent(0).iterator();

            awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
            gate.crashOnFinish = true;
            // the pending pull exists already (pull 1); end() completes it
            gate.end();
            assertTrue(gate.finished.await(5, TimeUnit.SECONDS));
            awaitCondition(true, () -> !errors.isEmpty(), 5_000, "The undeliverable was not reported yet");

            assertEquals(1, errors.size(), "undeliverable expected: " + errors);
            assertInstanceOf(TestException.class, errors.get(0).getCause());
            assertFalse(iterator.hasNext());
        });
    }

    @Test
    public void disposalWithAFailingPullReportsTheCrash() throws Throwable {
        withErrorTracking(errors -> {
            var gate = new GateStreamer();
            gate.disposeFailure = new TestException("dispose crash");
            Streamable<Integer> source = cancellation -> {
                cancellation.add(gate);
                return gate;
            };

            var iterator = source.blockingMostRecent(0).iterator();

            awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
            ((Disposable)iterator).dispose();
            assertTrue(gate.finished.await(5, TimeUnit.SECONDS));
            awaitCondition(true, () -> !errors.isEmpty(), 5_000, "The undeliverable was not reported yet");

            assertEquals(1, errors.size(), "undeliverable expected: " + errors);
            assertInstanceOf(TestException.class, errors.get(0).getCause());
            // the disposal ends the iteration for the iterator as well
            assertFalse(iterator.hasNext());
        });
    }

    @Test
    public void disposeRetiresAParkedPullTheSourceDoesNotSettle() throws Throwable {
        var gate = new ParkedStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingMostRecent(0).iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        ((Disposable)iterator).dispose();

        assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the parked puller must be finished by the disposal");
        assertFalse(iterator.hasNext(), "the iteration ended with the disposal");
    }

    @Test
    public void disposeBeforeThePullIsArmedEndsTheIteration() throws Throwable {
        var gate = new ParkedStreamer();
        gate.holdPull = new CountDownLatch(1);
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingMostRecent(0).iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        ((Disposable)iterator).dispose();
        gate.holdPull.countDown();

        assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the held puller must be finished by the disposal");
        assertFalse(iterator.hasNext(), "the iteration ended with the disposal");
        assertEquals(1, gate.pulls.get(), "no further pull may happen after the disposal");
    }

    @Test
    public void nullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).blockingMostRecent(null));
    }
}
