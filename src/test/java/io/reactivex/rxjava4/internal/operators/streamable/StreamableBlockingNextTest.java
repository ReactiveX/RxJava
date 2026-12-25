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
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableBlockingNextTest extends StreamableBaseTest {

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
    public void deliversEveryItemInOrder() {
        var iterator = Streamable.range(1, 5).blockingNext().iterator();

        var values = new ArrayList<Integer>();
        while (iterator.hasNext()) {
            values.add(iterator.next());
        }

        assertEquals(List.of(1, 2, 3, 4, 5), values);
        assertFalse(iterator.hasNext());
        assertThrows(NoSuchElementException.class, iterator::next);
    }

    @Test
    public void blocksUntilTheNextItemArrives() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingNext().iterator();

        var firstHasNext = CompletableFuture.supplyAsync(iterator::hasNext);
        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        // the first hasNext() parks until the item is delivered
        assertFalse(firstHasNext.isDone(), "hasNext must block for the first item");
        gate.deliver(42);
        assertTrue(firstHasNext.get(5, TimeUnit.SECONDS), "hasNext reports the delivered item");
        assertEquals(42, iterator.next());

        ((Disposable)iterator).dispose();
    }

    @Test
    public void relaysEveryItemBeforeTheTerminal() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingNext().iterator();
        var values = new ArrayList<Integer>();

        var firstHasNext = CompletableFuture.supplyAsync(iterator::hasNext);
        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        gate.deliver(1);
        assertTrue(firstHasNext.get(5, TimeUnit.SECONDS));
        values.add(iterator.next());

        awaitCondition(true, () -> gate.pulls.get() == 2, 5_000, "The puller did not continue");
        gate.deliver(2);
        // item 2 sits queued and unconsumed when the puller reaches the completion:
        // the terminal parks behind it and is relayed only after it, no item is ever skipped
        awaitCondition(true, () -> gate.pulls.get() == 3, 5_000, "The puller did not continue");
        gate.end();
        assertTrue(iterator.hasNext());
        values.add(iterator.next());
        assertEquals(List.of(1, 2), values);
        assertFalse(iterator.hasNext());
        assertThrows(NoSuchElementException.class, iterator::next);
    }

    @Test
    public void errorEndsTheIterationAndIsSticky() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingNext().iterator();

        var firstHasNext = CompletableFuture.supplyAsync(iterator::hasNext);
        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        gate.fail(new TestException("boom"));

        var ex = assertThrows(ExecutionException.class, () -> firstHasNext.get(5, TimeUnit.SECONDS));
        assertInstanceOf(TestException.class, ex.getCause());
        // subsequent hasNext() and next() calls rethrow the same error
        assertThrows(TestException.class, iterator::hasNext);
        assertThrows(TestException.class, iterator::next);
    }

    @Test
    public void deliversItemsThenTheError() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingNext().iterator();

        var firstHasNext = CompletableFuture.supplyAsync(iterator::hasNext);
        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        gate.deliver(1);
        assertTrue(firstHasNext.get(5, TimeUnit.SECONDS));
        assertEquals(1, iterator.next());

        awaitCondition(true, () -> gate.pulls.get() == 2, 5_000, "The puller did not continue");
        gate.deliver(2);
        assertTrue(iterator.hasNext());
        assertEquals(2, iterator.next());
        awaitCondition(true, () -> gate.pulls.get() == 3, 5_000, "The puller did not continue");

        gate.fail(new TestException("boom"));
        assertThrows(TestException.class, iterator::hasNext);
    }

    @Test
    public void disposeUnblocksAWaitingHasNextAndStopsThePuller() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingNext().iterator();

        var firstHasNext = CompletableFuture.supplyAsync(iterator::hasNext);
        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        ((Disposable)iterator).dispose();

        assertFalse(firstHasNext.get(5, TimeUnit.SECONDS), "disposal ends the iteration");
        awaitCondition(true, () -> gate.finished.getCount() == 0, 5_000, "The puller did not finish");
        assertEquals(1, gate.pulls.get(), "no further pull may happen after disposal");
    }

    @Test
    public void removeIsUnsupported() {
        var iterator = Streamable.range(1, 1).blockingNext().iterator();
        assertThrows(UnsupportedOperationException.class, iterator::remove);
    }

    @Test
    public void isDisposedReflectsTheCancellation() {
        var iterator = Streamable.<Integer>never().blockingNext().iterator();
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

            var iterator = source.blockingNext().iterator();

            var firstHasNext = CompletableFuture.supplyAsync(iterator::hasNext);
            awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
            gate.crashOnFinish = true;
            ((Disposable)iterator).dispose();
            assertTrue(gate.finished.await(5, TimeUnit.SECONDS));
            assertFalse(firstHasNext.get(5, TimeUnit.SECONDS), "the iteration is over");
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

            var iterator = source.blockingNext().iterator();

            var firstHasNext = CompletableFuture.supplyAsync(iterator::hasNext);
            awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
            gate.crashOnFinish = true;
            gate.end();
            assertTrue(gate.finished.await(5, TimeUnit.SECONDS));
            awaitCondition(true, () -> !errors.isEmpty(), 5_000, "The undeliverable was not reported yet");
            assertFalse(firstHasNext.get(5, TimeUnit.SECONDS), "the iteration is over");
            awaitCondition(true, () -> !errors.isEmpty(), 5_000, "The undeliverable was not reported yet");

            assertEquals(1, errors.size(), "undeliverable expected: " + errors);
            assertInstanceOf(TestException.class, errors.get(0).getCause());
        });
    }

    @Test
    public void disposeDropsAQueuedItemAndEndsTheIteration() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingNext().iterator();

        var firstHasNext = CompletableFuture.supplyAsync(iterator::hasNext);
        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        gate.deliver(1);
        assertTrue(firstHasNext.get(5, TimeUnit.SECONDS), "the queued item was relayed");
        assertEquals(1, iterator.next());

        // item 2 is queued while the consumer is idle
        awaitCondition(true, () -> gate.pulls.get() == 2, 5_000, "The puller did not continue");
        gate.deliver(2);
        awaitCondition(true, () -> gate.pulls.get() == 3, 5_000, "The puller did not continue");
        ((Disposable)iterator).dispose();

        // the disposal replaced the queued item with the end of the iteration
        assertFalse(iterator.hasNext());
        assertTrue(gate.finished.await(5, TimeUnit.SECONDS));
    }

    @Test
    public void disposeWhileOfferingWithAFinishCrashReportsTheCrash() throws Throwable {
        withErrorTracking(errors -> {
            var gate = new GateStreamer();
            gate.crashOnFinish = true;
            Streamable<Integer> source = cancellation -> {
                cancellation.add(gate);
                return gate;
            };

            var iterator = source.blockingNext().iterator();

            var firstHasNext = CompletableFuture.supplyAsync(iterator::hasNext);
            awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
            gate.deliver(1);
            assertTrue(firstHasNext.get(5, TimeUnit.SECONDS), "the queued item was relayed");

            // item 2 parks the puller on the full queue while the consumer is idle
            awaitCondition(true, () -> gate.pulls.get() == 2, 5_000, "The puller did not continue");
            gate.deliver(2);
            awaitCondition(true, () -> gate.pulls.get() == 3, 5_000, "The puller did not continue");

            // item 2 now sits unconsumed in the queue; item 3 parks the puller on the full queue
            gate.deliver(3);

            ((Disposable)iterator).dispose();
            assertTrue(gate.finished.await(5, TimeUnit.SECONDS));
            awaitCondition(true, () -> !errors.isEmpty(), 5_000, "The undeliverable was not reported yet");

            assertEquals(1, errors.size(), "undeliverable expected: " + errors);
            assertInstanceOf(TestException.class, errors.get(0).getCause());
        });
    }

    @Test
    public void interruptedHasNextEndsTheIteration() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingNext().iterator();

        var failure = new AtomicReference<Throwable>();
        var consumer = new Thread(() -> {
            try {
                iterator.hasNext();
            } catch (Throwable ex) {
                failure.set(ex);
            }
        });
        consumer.start();
        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        consumer.interrupt();
        consumer.join(5_000);
        assertFalse(consumer.isAlive(), "the interrupted hasNext returned");

        assertInstanceOf(CompletionException.class, failure.get());
        assertInstanceOf(InterruptedException.class, failure.get().getCause());
        assertTrue(((Disposable)iterator).isDisposed(), "the interrupted hasNext disposed the iterator");
    }

    @Test
    public void disposalWithAFailingPullEndsQuietly() throws Throwable {
        withErrorTracking(errors -> {
            var gate = new GateStreamer();
            gate.disposeFailure = new TestException("dispose crash");
            Streamable<Integer> source = cancellation -> {
                cancellation.add(gate);
                return gate;
            };

            var iterator = source.blockingNext().iterator();

            var firstHasNext = CompletableFuture.supplyAsync(iterator::hasNext);
            awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
            ((Disposable)iterator).dispose();
            assertTrue(gate.finished.await(5, TimeUnit.SECONDS));

            assertFalse(firstHasNext.get(5, TimeUnit.SECONDS), "the iteration is over");
            assertEquals(0, errors.size(), "no undeliverable expected: " + errors);
        });
    }

    @Test
    public void disposeBeforeTheFirstCallEndsTheIteration() {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingNext().iterator();
        ((Disposable)iterator).dispose();

        assertFalse(iterator.hasNext());
    }

    @Test
    public void disposeRetiresAParkedPullTheSourceDoesNotSettle() throws Throwable {
        var gate = new ParkedStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingNext().iterator();
        var awaiting = CompletableFuture.supplyAsync(iterator::hasNext);

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        ((Disposable)iterator).dispose();

        assertFalse(awaiting.get(5, TimeUnit.SECONDS), "disposal ends the iteration");
        assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the parked puller must be finished by the disposal");
    }

    @Test
    public void disposeBeforeThePullIsArmedEndsTheIteration() throws Throwable {
        var gate = new ParkedStreamer();
        gate.holdPull = new CountDownLatch(1);
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingNext().iterator();
        var awaiting = CompletableFuture.supplyAsync(iterator::hasNext);

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        ((Disposable)iterator).dispose();
        gate.holdPull.countDown();

        assertFalse(awaiting.get(5, TimeUnit.SECONDS), "disposal ends the iteration");
        assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the held puller must be finished by the disposal");
        assertEquals(1, gate.pulls.get(), "no further pull may happen after the disposal");
    }
}
