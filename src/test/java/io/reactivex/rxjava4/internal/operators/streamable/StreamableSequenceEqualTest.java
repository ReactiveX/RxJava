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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.SequenceEqualConfig;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.processors.DispatchStreamProcessor;

public class StreamableSequenceEqualTest extends StreamableBaseTest {

    /**
     * A source whose pulls park on a stage the test completes manually, giving a deterministic
     * interleaving of the two sources, and counts its pulls and finishes. A single instance
     * supports one parked pull at a time; unless {@code cooperative} is {@code false}, disposing
     * the cancellation the source was streamed with unblocks the parked pull.
     */
    static final class ManualSource implements Streamable<Integer> {

        final boolean cooperative;

        final AtomicInteger pulls = new AtomicInteger();

        final AtomicInteger finishes = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> pending = new AtomicReference<>();

        volatile Integer current;

        ManualSource() {
            this(true);
        }

        ManualSource(boolean cooperative) {
            this.cooperative = cooperative;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            var s = new ManualStreamer(this);
            if (cooperative) {
                cancellation.add(s);
            }
            return s;
        }

        void emit(int item) {
            current = item;
            var cf = pending.getAndSet(null);
            if (cf != null) {
                cf.complete(true);
            }
        }

        void completeSource() {
            var cf = pending.getAndSet(null);
            if (cf != null) {
                cf.complete(false);
            }
        }

        void failSource(Throwable ex) {
            var cf = pending.getAndSet(null);
            if (cf != null) {
                cf.completeExceptionally(ex);
            }
        }

        boolean isParked() {
            return pending.get() != null;
        }

        void awaitParked() throws Exception {
            var end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!isParked()) {
                if (System.nanoTime() >= end) {
                    throw new TimeoutException("source did not park a pull in time");
                }
                Thread.sleep(1);
            }
        }
    }

    static final class ManualStreamer implements Streamer<Integer>, Disposable {

        final ManualSource parent;

        volatile boolean disposed;

        ManualStreamer(ManualSource parent) {
            this.parent = parent;
        }

        @Override
        public CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            parent.pulls.incrementAndGet();
            if (!parent.pending.compareAndSet(null, cf)) {
                cf.completeExceptionally(new IllegalStateException("overlapping next()"));
            }
            return cf;
        }

        @Override
        public Integer current() {
            return parent.current;
        }

        @Override
        public CompletionStage<Void> finish() {
            parent.finishes.incrementAndGet();
            unblock();
            return Streamer.FINISHED;
        }

        void unblock() {
            var cf = parent.pending.getAndSet(null);
            if (cf != null) {
                cf.completeExceptionally(new CancellationException());
            }
        }

        @Override
        public void dispose() {
            disposed = true;
            unblock();
        }

        @Override
        public boolean isDisposed() {
            return disposed;
        }
    }

    /**
     * A source that signals the given items synchronously and whose {@code finish()} fails.
     */
    static final class FailingFinishSource implements Streamable<Integer> {

        final int[] items;

        FailingFinishSource(int... items) {
            this.items = items;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return new FailingFinishStreamer(items);
        }
    }

    static final class FailingFinishStreamer implements Streamer<Integer> {

        final int[] items;

        int index = -1;

        FailingFinishStreamer(int[] items) {
            this.items = items;
        }

        @Override
        public CompletionStage<Boolean> next() {
            if (++index >= items.length) {
                return Streamer.NEXT_FALSE;
            }
            return Streamer.NEXT_TRUE;
        }

        @Override
        public Integer current() {
            return items[index];
        }

        @Override
        public CompletionStage<Void> finish() {
            return CompletableFuture.failedFuture(new TestException("finish"));
        }
    }

    /**
     * A source that returns the given stages from {@code next()} one after the other and the
     * given stage from {@code finish()}, signaling {@code 1} as its item.
     */
    static final class StageSource implements Streamable<Integer> {

        final List<CompletionStage<Boolean>> nexts;

        final CompletionStage<Void> finish;

        StageSource(List<CompletionStage<Boolean>> nexts, CompletionStage<Void> finish) {
            this.nexts = nexts;
            this.finish = finish;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return new StageStreamer(nexts, finish);
        }
    }

    static final class StageStreamer implements Streamer<Integer> {

        final List<CompletionStage<Boolean>> nexts;

        final CompletionStage<Void> finish;

        int index = -1;

        StageStreamer(List<CompletionStage<Boolean>> nexts, CompletionStage<Void> finish) {
            this.nexts = nexts;
            this.finish = finish;
        }

        @Override
        public CompletionStage<Boolean> next() {
            if (++index >= nexts.size()) {
                return Streamer.NEXT_FALSE;
            }
            return nexts.get(index);
        }

        @Override
        public Integer current() {
            return 1;
        }

        @Override
        public CompletionStage<Void> finish() {
            return finish;
        }
    }

    /**
     * A source that signals a {@code null} item.
     */
    static final class NullItemSource implements Streamable<Integer>, Streamer<Integer> {

        int index = -1;

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            return ++index == 0 ? Streamer.NEXT_TRUE : Streamer.NEXT_FALSE;
        }

        @Override
        public Integer current() {
            return null;
        }

        @Override
        public CompletionStage<Void> finish() {
            return Streamer.FINISHED;
        }
    }

    private static void awaitCount(AtomicInteger counter, int expected) throws Exception {
        var end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (counter.get() < expected) {
            if (System.nanoTime() >= end) {
                throw new TimeoutException("counter did not reach " + expected + " in time");
            }
            Thread.sleep(1);
        }
    }

    // ------------------------------------------------------------------------------------------
    // outcomes
    // ------------------------------------------------------------------------------------------

    @Test
    public void sequenceEqualBothEmpty() throws Throwable {
        Streamable.sequenceEqual(Streamable.<Integer>empty(), Streamable.<Integer>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    @Test
    public void sequenceEqualSameItems() throws Throwable {
        Streamable.sequenceEqual(Streamable.just(1, 2, 3), Streamable.just(1, 2, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    @Test
    public void sequenceEqualFirstPairDiffers() throws Throwable {
        Streamable.sequenceEqual(Streamable.just(1, 2), Streamable.just(3, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void sequenceEqualLaterPairDiffers() throws Throwable {
        Streamable.sequenceEqual(Streamable.just(1, 2, 3), Streamable.just(1, 2, 4))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void sequenceEqualFirstLonger() throws Throwable {
        Streamable.sequenceEqual(Streamable.just(1, 2), Streamable.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void sequenceEqualSecondLonger() throws Throwable {
        Streamable.sequenceEqual(Streamable.<Integer>empty(), Streamable.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void sequenceEqualDefaultComparesWithEquals() throws Throwable {
        Streamable.sequenceEqual(Streamable.just(new int[] { 1 }), Streamable.just(new int[] { 1 }))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);

        var item = new Object();

        Streamable.sequenceEqual(Streamable.just(item), Streamable.just(item))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    // ------------------------------------------------------------------------------------------
    // lockstep pull model
    // ------------------------------------------------------------------------------------------

    @Test
    public void sequenceEqualPullsTheSourcesInLockstep() throws Exception {
        var source1 = new ManualSource();
        var source2 = new ManualSource();

        var to = Streamable.sequenceEqual(source1, source2).test();

        // one pull per source to get the first pair
        source1.awaitParked();
        source2.awaitParked();
        assertEquals(1, source1.pulls.get());
        assertEquals(1, source2.pulls.get());

        // an item at hand does not advance its source past the pending one
        source1.emit(1);
        assertEquals(1, source1.pulls.get(), "A source must not run ahead of the other source");

        // the first pair compared equal: both sources are pulled for the second pair
        source2.emit(1);
        source1.awaitParked();
        source2.awaitParked();
        assertEquals(2, source1.pulls.get());
        assertEquals(2, source2.pulls.get());

        source2.emit(2);
        assertEquals(2, source1.pulls.get(), "A source must not run ahead of the other source");
        source1.emit(2);

        source1.awaitParked();
        source2.awaitParked();
        assertEquals(3, source1.pulls.get());
        assertEquals(3, source2.pulls.get());

        to.assertNotComplete();
        to.assertNoErrors();

        source1.completeSource();
        source2.completeSource();

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);

        // both sources complete together: no further pulls, both are finished once
        assertEquals(3, source1.pulls.get());
        assertEquals(3, source2.pulls.get());
        assertEquals(1, source1.finishes.get());
        assertEquals(1, source2.finishes.get());
    }

    @Test
    public void sequenceEqualStopsPullingAtTheMismatch() throws Exception {
        var source1 = new ManualSource();
        var source2 = new ManualSource();

        var to = Streamable.sequenceEqual(source1, source2).test();

        source1.awaitParked();
        source2.awaitParked();

        source1.emit(1);
        source2.emit(2);

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);

        assertEquals(1, source1.pulls.get(), "The sources must not be pulled past the differing pair");
        assertEquals(1, source2.pulls.get());
        assertEquals(1, source1.finishes.get());
        assertEquals(1, source2.finishes.get());
    }

    @Test
    public void sequenceEqualLengthMismatchWaitsForTheOtherSource() throws Exception {
        var source1 = new ManualSource();
        var source2 = new ManualSource();

        var to = Streamable.sequenceEqual(source1, source2).test();

        source1.awaitParked();
        source2.awaitParked();

        // the first source completed: the outcome depends on the pending pull of the second
        source1.completeSource();
        to.assertNotComplete();
        to.assertNoErrors();

        source2.emit(9);

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);

        assertEquals(1, source1.pulls.get(), "A completed source is not pulled again");
        assertEquals(1, source2.pulls.get());
    }

    @Test
    public void sequenceEqualLengthMatchAfterCompletion() throws Exception {
        var source1 = new ManualSource();
        var source2 = new ManualSource();

        var to = Streamable.sequenceEqual(source1, source2).test();

        source1.awaitParked();
        source2.awaitParked();

        source1.completeSource();
        to.assertNotComplete();

        source2.completeSource();

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    @Test
    public void sequenceEqualAsyncSources() throws Throwable {
        var source1 = new DispatchStreamProcessor<Integer>();
        var source2 = new DispatchStreamProcessor<Integer>();

        var to = Streamable.sequenceEqual(source1, source2).test();

        awaitStreamers(source1, 1000);
        awaitStreamers(source2, 1000);

        source1.next(1).toCompletableFuture().join();
        source2.next(1).toCompletableFuture().join();
        source1.next(2).toCompletableFuture().join();
        source2.next(2).toCompletableFuture().join();

        to.assertNotComplete();
        to.assertNoErrors();

        source1.finish(null).toCompletableFuture().join();
        source2.finish(null).toCompletableFuture().join();

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    // ------------------------------------------------------------------------------------------
    // failures
    // ------------------------------------------------------------------------------------------

    @Test
    public void sequenceEqualFirstFails() throws Throwable {
        Streamable.sequenceEqual(Streamable.<Integer>error(new TestException("first")), Streamable.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void sequenceEqualSecondFails() throws Throwable {
        Streamable.sequenceEqual(Streamable.just(1), Streamable.<Integer>error(new TestException("second")))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void sequenceEqualFailureWinsOverTheItemAtHand() throws Exception {
        var source1 = new ManualSource();
        var source2 = new ManualSource();

        var to = Streamable.sequenceEqual(source1, source2).test();

        source1.awaitParked();
        source2.awaitParked();

        // the first item is at hand, the second source fails instead of producing its item
        source1.emit(1);
        source2.failSource(new TestException("second"));

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertEquals(1, source1.pulls.get(), "The failing pair must not be followed by another pull");
        assertEquals(1, source2.pulls.get());
        assertEquals(1, source1.finishes.get());
        assertEquals(1, source2.finishes.get());
    }

    @Test
    public void sequenceEqualFailureCancelsThePendingPullOfTheOtherSource() throws Exception {
        var source1 = new ManualSource();
        var source2 = new ManualSource();

        var to = Streamable.sequenceEqual(source1, source2).test();

        source1.awaitParked();
        source2.awaitParked();

        source1.failSource(new TestException("first"));

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertEquals(1, source1.pulls.get());
        assertEquals(1, source2.pulls.get());
        assertEquals(1, source2.finishes.get(), "The source with the pending pull must be finished once it settled");
    }

    @Test
    public void sequenceEqualMismatchIsNotFollowedByTheLaterFailure() throws Throwable {
        // the second source would fail right after its differing item: that failure is never pulled
        Streamable.sequenceEqual(Streamable.just(1),
                Streamable.concatArray(Streamable.just(2), Streamable.<Integer>error(new TestException("later"))))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void sequenceEqualLengthMismatchIsNotFollowedByTheLaterFailure() throws Throwable {
        Streamable.sequenceEqual(Streamable.just(1),
                Streamable.concatArray(Streamable.just(1, 2), Streamable.<Integer>error(new TestException("later"))))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void sequenceEqualFailureBeforeThePairDecides() throws Throwable {
        // the second source fails instead of producing the item the first one is compared with
        Streamable.sequenceEqual(Streamable.just(1, 2),
                Streamable.concatArray(Streamable.just(1), Streamable.<Integer>error(new TestException("second"))))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void sequenceEqualComparerCrash() throws Throwable {
        SequenceEqualConfig<Integer> config = new SequenceEqualConfig<>((a, b) -> {
            throw new TestException("comparer");
        });

        Streamable.sequenceEqual(Streamable.just(1), Streamable.just(1), config)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void sequenceEqualNullItemFails() throws Throwable {
        var to = Streamable.sequenceEqual(new NullItemSource(), Streamable.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);

        assertEquals("The upstream signalled a null value", to.errors().get(0).getMessage());
    }

    @Test
    public void sequenceEqualFinishFailureReplacesTheOutcome() throws Throwable {
        Streamable.sequenceEqual(new FailingFinishSource(1), Streamable.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void sequenceEqualFinishFailureIsSuppressedOnTheSourceFailure() throws Throwable {
        var to = Streamable.sequenceEqual(new FailingFinishSource(), Streamable.<Integer>error(new TestException("source")))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        var error = to.errors().get(0);
        assertEquals("source", ((TestException)error).getMessage());
        assertEquals(1, error.getSuppressed().length);
        assertEquals("finish", ((TestException)error.getSuppressed()[0]).getMessage());
    }

    @Test
    public void sequenceEqualCancelledFinishIsNotAFailure() throws Throwable {
        // a source that was cancelled while finishing signals a CancellationException: not an error
        var cancelledFinish = new CompletableFuture<Void>();
        cancelledFinish.cancel(false);

        Streamable.sequenceEqual(new StageSource(List.of(Streamer.NEXT_TRUE), cancelledFinish), Streamable.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    @Test
    public void sequenceEqualCancelledPullIsRelayed() throws Throwable {
        // a pull cancelled by the source itself can not lead to an outcome
        var cancelledPull = new CompletableFuture<Boolean>();
        cancelledPull.cancel(false);

        Streamable.sequenceEqual(new StageSource(List.of(cancelledPull), Streamer.FINISHED), Streamable.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(CancellationException.class);
    }

    // ------------------------------------------------------------------------------------------
    // config
    // ------------------------------------------------------------------------------------------

    @Test
    public void sequenceEqualConfigUsesTheComparer() throws Throwable {
        SequenceEqualConfig<Integer> config = new SequenceEqualConfig<>((a, b) -> a % 2 == b % 2);

        Streamable.sequenceEqual(Streamable.just(1, 2, 3), Streamable.just(5, 4, 7), config)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);

        Streamable.sequenceEqual(Streamable.just(1), Streamable.just(2), config)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void sequenceEqualConfigBufferSizeHasNoEffectOnTheLockstep() throws Exception {
        var source1 = new ManualSource();
        var source2 = new ManualSource();

        var to = Streamable.sequenceEqual(source1, source2, new SequenceEqualConfig<>(1)).test();

        // a buffer size of one still compares item by item
        source1.awaitParked();
        source2.awaitParked();
        source1.emit(1);
        source2.emit(1);
        source1.awaitParked();
        source2.awaitParked();
        assertEquals(2, source1.pulls.get());
        assertEquals(2, source2.pulls.get());

        source2.emit(2);
        source1.completeSource();

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void sequenceEqualConfigBufferSizeOneLongSequence() throws Throwable {
        Streamable.sequenceEqual(Streamable.range(1, 1000), Streamable.range(1, 1000), new SequenceEqualConfig<>(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    @Test
    public void sequenceEqualNullParameters() {
        assertThrows(NullPointerException.class, () -> Streamable.sequenceEqual(null, Streamable.just(1)));
        assertThrows(NullPointerException.class, () -> Streamable.sequenceEqual(Streamable.just(1), null));
        assertThrows(NullPointerException.class, () -> Streamable.sequenceEqual(Streamable.just(1), Streamable.just(1), null));

        var ex = assertThrows(NullPointerException.class, () -> Streamable.sequenceEqual(Streamable.just(1), null));
        assertEquals("source2 is null", ex.getMessage());
    }

    // ------------------------------------------------------------------------------------------
    // lifecycle
    // ------------------------------------------------------------------------------------------

    @Test
    public void sequenceEqualIsCold() throws Throwable {
        var source1 = new DispatchStreamProcessor<Integer>();
        var source2 = new DispatchStreamProcessor<Integer>();

        var single = Streamable.sequenceEqual(source1, source2);

        var to1 = single.test();
        var to2 = single.test();

        awaitStreamers(source1, 2000, 2);
        awaitStreamers(source2, 2000, 2);

        source1.finish(null).toCompletableFuture().join();
        source2.finish(null).toCompletableFuture().join();

        to1.awaitDone(5, TimeUnit.SECONDS).assertResult(true);
        to2.awaitDone(5, TimeUnit.SECONDS).assertResult(true);
    }

    @Test
    public void sequenceEqualDisposeFinishesTheSourcesWithoutSignalling() throws Exception {
        var source1 = new ManualSource();
        var source2 = new ManualSource();

        var to = Streamable.sequenceEqual(source1, source2).test();

        source1.awaitParked();
        source2.awaitParked();

        to.dispose();
        // a repeated disposal is a no-op
        to.dispose();

        // the parked pulls are unblocked by the cancellation and the sources are finished
        awaitCount(source1.finishes, 1);
        awaitCount(source2.finishes, 1);

        to.assertEmpty();
        assertEquals(1, source1.finishes.get(), "The sources must be finished exactly once");
        assertEquals(1, source2.finishes.get(), "The sources must be finished exactly once");
        assertTrue(source1.pending.get() == null && source2.pending.get() == null, "The parked pulls must be unblocked");
    }

    @Test
    public void sequenceEqualDisposeIgnoresTheLateOutcomeOfTheSources() throws Exception {
        var source1 = new ManualSource(false);
        var source2 = new ManualSource(false);

        var to = Streamable.sequenceEqual(source1, source2).test();

        source1.awaitParked();
        source2.awaitParked();

        to.dispose();
        to.assertEmpty();
        assertEquals(0, source1.finishes.get(), "A source with a pending pull can not be finished yet");

        // a source that does not react to the cancellation settles its pull later on
        source1.emit(1);
        source2.emit(1);

        awaitCount(source1.finishes, 1);
        awaitCount(source2.finishes, 1);

        to.assertEmpty();
    }

    @Test
    public void sequenceEqualDisposedInOnSubscribeStillFinishesTheSources() throws Exception {
        var source1 = new ManualSource();
        var source2 = new ManualSource();
        var observer = new DisposingObserver();

        Streamable.sequenceEqual(source1, source2).subscribe(observer);

        // the sources are streamed after onSubscribe and finished right away, without a pull
        assertEquals(1, source1.finishes.get());
        assertEquals(1, source2.finishes.get());
        assertEquals(0, source1.pulls.get());
        assertEquals(0, source2.pulls.get());
        assertEquals(0, observer.terminals, "Nothing must be signalled to the disposed observer");
    }

    /**
     * An observer that disposes itself right within {@code onSubscribe} and counts its terminal events.
     */
    static final class DisposingObserver implements SingleObserver<Boolean> {

        int terminals;

        @Override
        public void onSubscribe(Disposable d) {
            d.dispose();
        }

        @Override
        public void onSuccess(Boolean t) {
            terminals++;
        }

        @Override
        public void onError(Throwable e) {
            terminals++;
        }
    }

    @Test
    public void sequenceEqualNeverDoesNotComplete() throws Exception {
        var source1 = new ManualSource();
        var source2 = new ManualSource();

        var to = Streamable.sequenceEqual(source1, source2).test();

        source1.awaitParked();
        source2.awaitParked();

        source1.completeSource();
        to.assertNotComplete();
        to.assertNoErrors();

        to.dispose();

        awaitCount(source1.finishes, 1);
        awaitCount(source2.finishes, 1);

        to.assertEmpty();
    }
}
