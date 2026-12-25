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

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableBlockingLatestTest extends StreamableBaseTest {

    /**
     * A streamer whose pulls wait on per-pull gates the test completes manually, making the
     * background puller's progress fully deterministic.
     */
    static final class GateStreamer implements Streamer<Integer>, Disposable {

        final AtomicInteger pulls = new AtomicInteger();

        final CountDownLatch finished = new CountDownLatch(1);

        final Queue<CompletableFuture<Boolean>> gates = new ConcurrentLinkedQueue<>();

        final Queue<Integer> values = new ConcurrentLinkedQueue<>();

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
    public void deliversTheLatestItems() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingLatest().iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        gate.deliver(1);
        assertTrue(iterator.hasNext());
        assertEquals(1, iterator.next());

        awaitCondition(true, () -> gate.pulls.get() == 2, 5_000, "The puller did not continue");
        gate.deliver(2);
        assertTrue(iterator.hasNext());
        assertEquals(2, iterator.next());
        awaitCondition(true, () -> gate.pulls.get() == 3, 5_000, "The puller did not continue");

        gate.end();
        assertFalse(iterator.hasNext());
        assertThrows(NoSuchElementException.class, iterator::next);
        assertTrue(gate.finished.await(5, TimeUnit.SECONDS));
    }

    @Test
    public void skipsItemsTheIteratorDidNotConsume() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingLatest().iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        gate.deliver(1);
        awaitCondition(true, () -> gate.pulls.get() == 2, 5_000, "The puller did not continue");
        // item 1 sits unconsumed and is overwritten by item 2: values may be skipped
        gate.deliver(2);
        awaitCondition(true, () -> gate.pulls.get() == 3, 5_000, "The puller did not continue");

        assertTrue(iterator.hasNext());
        assertEquals(2, iterator.next());

        ((Disposable)iterator).dispose();
    }

    @Test
    public void hasNextWaitsForTheLatestValue() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingLatest().iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        var awaiting = CompletableFuture.supplyAsync(iterator::hasNext);
        gate.deliver(5);

        assertTrue(awaiting.get(5, TimeUnit.SECONDS), "hasNext reports the latest value");
        assertEquals(5, iterator.next());

        ((Disposable)iterator).dispose();
    }

    @Test
    public void errorIsRethrownAndSticky() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingLatest().iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        gate.fail(new TestException("boom"));

        assertThrows(TestException.class, iterator::hasNext);
        // a second call rethrows the same error
        assertThrows(TestException.class, iterator::hasNext);
    }

    @Test
    public void consumesEveryDeliveredItemThenEnds() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingLatest().iterator();
        var values = new ArrayList<Integer>();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        gate.deliver(1);
        assertTrue(iterator.hasNext());
        values.add(iterator.next());
        awaitCondition(true, () -> gate.pulls.get() == 2, 5_000, "The puller did not continue");
        gate.deliver(2);
        assertTrue(iterator.hasNext());
        values.add(iterator.next());
        awaitCondition(true, () -> gate.pulls.get() == 3, 5_000, "The puller did not continue");
        gate.deliver(3);
        assertTrue(iterator.hasNext());
        values.add(iterator.next());
        awaitCondition(true, () -> gate.pulls.get() == 4, 5_000, "The puller did not continue");

        gate.end();
        assertFalse(iterator.hasNext());
        assertEquals(List.of(1, 2, 3), values);
        assertThrows(NoSuchElementException.class, iterator::next);
    }

    @Test
    public void disposeStopsTheBackgroundPuller() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingLatest().iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        ((Disposable)iterator).dispose();
        // disposing the gate completes the pending pull; the puller reports the end and stops
        awaitCondition(true, () -> gate.finished.getCount() == 0, 5_000, "The puller did not finish");

        assertEquals(1, gate.pulls.get(), "no further pull may happen after disposal");
        assertFalse(iterator.hasNext(), "the iteration is over");
    }

    @Test
    public void disposeUnblocksAWaitingHasNext() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingLatest().iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        var awaiting = CompletableFuture.supplyAsync(iterator::hasNext);
        ((Disposable)iterator).dispose();

        assertFalse(awaiting.get(5, TimeUnit.SECONDS), "disposal ends the iteration");
        assertTrue(gate.finished.await(5, TimeUnit.SECONDS));
    }

    @Test
    public void disposeRetiresAParkedPullTheSourceDoesNotSettle() throws Throwable {
        var gate = new ParkedStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingLatest().iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        var awaiting = CompletableFuture.supplyAsync(iterator::hasNext);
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

        var iterator = source.blockingLatest().iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        var awaiting = CompletableFuture.supplyAsync(iterator::hasNext);
        ((Disposable)iterator).dispose();
        gate.holdPull.countDown();

        assertFalse(awaiting.get(5, TimeUnit.SECONDS), "disposal ends the iteration");
        assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the held puller must be finished by the disposal");
        assertEquals(1, gate.pulls.get(), "no further pull may happen after the disposal");
    }

    @Test
    public void freshSourceStreamingPerIteratorCall() throws Throwable {
        var gate1 = new GateStreamer();
        var gate2 = new GateStreamer();
        var streams = new AtomicInteger();
        Streamable<Integer> source = _ -> streams.incrementAndGet() == 1 ? gate1 : gate2;

        var i1 = source.blockingLatest().iterator();
        awaitCondition(true, () -> gate1.pulls.get() == 1, 5_000, "The first streaming did not start");
        gate1.deliver(1);
        assertTrue(i1.hasNext());
        assertEquals(1, i1.next());
        awaitCondition(true, () -> gate1.pulls.get() == 2, 5_000, "The puller did not continue");
        gate1.end();
        assertFalse(i1.hasNext());

        var i2 = source.blockingLatest().iterator();
        awaitCondition(true, () -> gate2.pulls.get() == 1, 5_000, "The source was not streamed again");
        gate2.deliver(3);
        assertTrue(i2.hasNext());
        assertEquals(3, i2.next());
        awaitCondition(true, () -> gate2.pulls.get() == 2, 5_000, "The puller did not continue");
        gate2.end();
        assertFalse(i2.hasNext());

        assertEquals(2, streams.get(), "each iterator() call streamed the source once");
    }

    @Test
    public void removeIsUnsupported() {
        var iterator = Streamable.range(1, 1).blockingLatest().iterator();
        assertThrows(UnsupportedOperationException.class, iterator::remove);
    }

    @Test
    public void isDisposedReflectsTheCancellation() {
        var iterator = Streamable.<Integer>never().blockingLatest().iterator();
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

            var iterator = source.blockingLatest().iterator();

            awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
            gate.crashOnFinish = true;
            ((Disposable)iterator).dispose();
            assertTrue(gate.finished.await(5, TimeUnit.SECONDS));
            awaitCondition(true, () -> !errors.isEmpty(), 5_000, "The undeliverable was not reported yet");

            assertEquals(1, errors.size(), "undeliverable expected: " + errors);
            assertInstanceOf(TestException.class, errors.get(0).getCause());
            assertFalse(iterator.hasNext());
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

            var iterator = source.blockingLatest().iterator();

            awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
            gate.crashOnFinish = true;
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

            var iterator = source.blockingLatest().iterator();

            awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
            ((Disposable)iterator).dispose();
            assertTrue(gate.finished.await(5, TimeUnit.SECONDS));
            awaitCondition(true, () -> !errors.isEmpty(), 5_000, "The undeliverable was not reported yet");

            assertEquals(1, errors.size(), "undeliverable expected: " + errors);
            assertInstanceOf(TestException.class, errors.get(0).getCause());
            // the puller still unblocks a waiting hasNext() with the end of the iteration
            assertFalse(iterator.hasNext());
        });
    }

    @Test
    public void interruptedHasNextEndsTheIteration() throws Throwable {
        var gate = new GateStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };

        var iterator = source.blockingLatest().iterator();

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The puller did not start");
        var failure = new AtomicReference<Throwable>();
        var consumer = new Thread(() -> {
            try {
                iterator.hasNext();
            } catch (Throwable ex) {
                failure.set(ex);
            }
        });
        consumer.start();
        consumer.interrupt();
        consumer.join(5_000);
        assertFalse(consumer.isAlive(), "the interrupted hasNext returned");

        assertInstanceOf(CompletionException.class, failure.get());
        assertInstanceOf(InterruptedException.class, failure.get().getCause());
        assertTrue(((Disposable)iterator).isDisposed(), "the interrupted hasNext disposed the iterator");
    }
}
