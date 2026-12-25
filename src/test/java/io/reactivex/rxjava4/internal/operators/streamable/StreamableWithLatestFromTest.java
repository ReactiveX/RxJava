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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.BiFunction;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.functions.Function3;
import io.reactivex.rxjava4.functions.Function4;
import io.reactivex.rxjava4.functions.Function5;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

public class StreamableWithLatestFromTest extends StreamableBaseTest {

    /**
     * A source whose pulls park on a stage the test completes manually, giving a deterministic
     * interleaving of the sources. A single instance supports one parked pull at a time, counts
     * its finishes and, unless it was created non-cooperative, disposing the cancellation the
     * source was streamed with unblocks the parked pull.
     */
    static final class ManualSource<T> implements Streamable<T> {

        final AtomicInteger finishes = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> pending = new AtomicReference<>();

        volatile T current;

        final boolean cooperative;

        ManualSource() {
            this(true);
        }

        ManualSource(boolean cooperative) {
            this.cooperative = cooperative;
        }

        @Override
        public Streamer<T> stream(StreamerCancellation cancellation) {
            var s = new ManualStreamer<>(this);
            if (cooperative) {
                cancellation.add(s);
            }
            return s;
        }

        void emit(T item) {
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

    static final class ManualStreamer<T> implements Streamer<T>, Disposable {

        final ManualSource<T> parent;

        volatile boolean disposed;

        ManualStreamer(ManualSource<T> parent) {
            this.parent = parent;
        }

        @Override
        public CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            if (!parent.pending.compareAndSet(null, cf)) {
                cf.completeExceptionally(new IllegalStateException("overlapping next()"));
            }
            return cf;
        }

        @Override
        public T current() {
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
     * A source that resolves every pull synchronously and counts its pulls.
     */
    static final class CountingSyncSource implements Streamable<Integer>, Streamer<Integer> {

        final AtomicInteger pulls = new AtomicInteger();

        final int count;

        int index = -1;

        CountingSyncSource(int count) {
            this.count = count;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            pulls.incrementAndGet();
            return ++index < count ? Streamer.NEXT_TRUE : Streamer.NEXT_FALSE;
        }

        @Override
        public Integer current() {
            return index + 1;
        }

        @Override
        public CompletionStage<Void> finish() {
            return Streamer.FINISHED;
        }
    }

    static final class Fixture {

        final ManualSource<Integer> main = new ManualSource<>();

        final ManualSource<Integer> other = new ManualSource<>();

        final Streamer<Integer> streamer;

        Fixture() {
            streamer = main.withLatestFrom(other, Integer::sum).stream(new CompositeDisposable());
        }

        void parked() throws Exception {
            // the other source is pulled first, then the main one
            other.awaitParked();
            main.awaitParked();
        }
    }

    static <T> T pull(Streamer<T> streamer) throws Exception {
        var b = streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(b, "expected an item but got completion");
        return streamer.current();
    }

    static <T> List<T> pullAll(Streamer<T> streamer) throws Exception {
        var list = new ArrayList<T>();
        while (streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS)) {
            list.add(streamer.current());
        }
        return list;
    }

    /// The failure of a completed stage: a plain failure arrives wrapped, a cancelled one directly.
    static Throwable failureOf(CompletionStage<?> stage) throws Exception {
        try {
            stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
        } catch (ExecutionException ex) {
            return ex.getCause();
        } catch (CancellationException ex) {
            return ex;
        }
        throw new AssertionError("expected the stage to fail");
    }

    // ------------------------------------------------------------------------------------------
    // the two-source overload
    // ------------------------------------------------------------------------------------------

    @Test
    public void withLatestFromNormal() throws Throwable {
        Streamable.just(1, 2)
        .withLatestFrom(Streamable.just(10, 20), Integer::sum)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(21, 22);
    }

    @Test
    public void withLatestFromSynchronousOtherIsConsumedBeforeTheMain() throws Throwable {
        // the other source runs to completion before the first main item is combined:
        // only its latest item takes part (the same as the Flowable variant)
        Streamable.just(1, 2, 3)
        .withLatestFrom(Streamable.just(10, 20, 30), (t, u) -> t * 100 + u)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(130, 230, 330);
    }

    @Test
    public void withLatestFromEmptyMainCompletes() throws Throwable {
        Streamable.<Integer>empty()
        .withLatestFrom(Streamable.just(10), Integer::sum)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void withLatestFromEmptyOtherCompletesWithoutEmission() throws Throwable {
        Streamable.just(1, 2)
        .withLatestFrom(Streamable.<Integer>empty(), Integer::sum)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void withLatestFromEmitsOnlyForMainItems() throws Exception {
        var f = new Fixture();
        f.parked();

        // an other item alone forms nothing: the main is not pulled and no row exists
        f.other.emit(10);
        assertTrue(f.main.isParked(), "The main source must not be pulled for an other item");

        f.main.emit(1);
        f.main.awaitParked();
        f.other.awaitParked();
        f.other.emit(20);
        f.other.awaitParked();

        f.main.emit(2);
        f.main.awaitParked();
        f.main.completeSource();
        f.other.completeSource();

        assertEquals(List.of(11, 22), pullAll(f.streamer));
    }

    @Test
    public void withLatestFromSkipsMainItemsBeforeTheOtherProducedAnItem() throws Exception {
        var f = new Fixture();
        f.parked();

        f.main.emit(1);
        f.main.awaitParked();
        f.main.emit(2);
        f.main.awaitParked();
        f.main.completeSource();

        // the main completed before the other produced an item: nothing is combined
        f.other.emit(10);

        assertEquals(List.of(), pullAll(f.streamer));
    }

    @Test
    public void withLatestFromLatestItemOfTheOtherWins() throws Exception {
        var f = new Fixture();
        f.parked();

        f.other.emit(10);
        f.other.awaitParked();
        f.other.emit(20);
        f.other.awaitParked();

        f.main.emit(1);
        f.main.awaitParked();
        f.main.completeSource();
        f.other.completeSource();

        assertEquals(List.of(21), pullAll(f.streamer));
    }

    @Test
    public void withLatestFromRowIsTheSnapshotWhenTheMainItemArrived() throws Exception {
        var f = new Fixture();
        f.parked();

        f.other.emit(10);
        f.other.awaitParked();
        f.main.emit(1);
        f.main.awaitParked();

        // the other moves on after the row was formed: the row keeps the item it saw
        f.other.emit(20);
        f.other.awaitParked();

        assertEquals(11, pull(f.streamer));

        f.main.emit(2);
        f.main.awaitParked();
        f.main.completeSource();
        f.other.completeSource();

        assertEquals(List.of(22), pullAll(f.streamer));
    }

    @Test
    public void withLatestFromOtherCompletingAfterItsItemKeepsTheItem() throws Exception {
        var f = new Fixture();
        f.parked();

        f.other.emit(10);
        f.other.completeSource();

        f.main.emit(1);
        f.main.awaitParked();
        f.main.emit(2);
        f.main.awaitParked();
        f.main.completeSource();

        assertEquals(List.of(11, 12), pullAll(f.streamer));
    }

    @Test
    public void withLatestFromOtherCompletingWithoutAnItemCompletesTheSequence() throws Exception {
        var f = new Fixture();
        f.parked();

        f.other.completeSource();

        // the sequence completes right away, even though the main is still pending
        assertFalse(f.streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));

        // finishing releases the main source
        f.streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(1, f.main.finishes.get());
        assertEquals(1, f.other.finishes.get());
    }

    @Test
    public void withLatestFromMainCompletingDeliversTheQueuedRowsFirst() throws Exception {
        var f = new Fixture();
        f.parked();

        f.other.emit(10);
        f.other.awaitParked();
        f.main.emit(1);
        f.main.awaitParked();
        f.main.emit(2);
        f.main.awaitParked();
        f.main.completeSource();

        assertEquals(List.of(11, 12), pullAll(f.streamer));
    }

    @Test
    public void withLatestFromOnePullDeliversOneRow() throws Exception {
        var f = new Fixture();
        f.parked();

        f.other.emit(10);
        f.other.awaitParked();
        f.main.emit(1);
        f.main.awaitParked();
        f.main.emit(2);
        f.main.awaitParked();
        f.main.emit(3);
        f.main.awaitParked();

        // no row was combined before the downstream pulled anything
        assertEquals(11, pull(f.streamer));
        assertEquals(12, pull(f.streamer));

        f.main.completeSource();
        f.other.completeSource();

        assertEquals(List.of(13), pullAll(f.streamer));
    }

    @Test
    public void withLatestFromMainRunsAheadOnlyUpToTheBufferSize() throws Exception {
        var f = new Fixture();
        f.parked();

        int bufferSize = Observable.bufferSize();

        f.other.emit(10);
        f.other.awaitParked();

        // without a downstream pull the main may form at most bufferSize un-pulled rows
        for (int i = 0; i < bufferSize; i++) {
            f.main.awaitParked();
            f.main.emit(i);
        }
        assertFalse(f.main.isParked(), "The main source must not be pulled past the buffer size of un-pulled rows");

        // one downstream pull releases one slot and resumes the main source
        assertEquals(10, pull(f.streamer));
        f.main.awaitParked();

        f.main.completeSource();
        f.other.completeSource();

        var expected = new ArrayList<Integer>();
        for (int i = 1; i < bufferSize; i++) {
            expected.add(i + 10);
        }
        assertEquals(expected, pullAll(f.streamer));
    }

    @Test
    public void withLatestFromSynchronousMainIsPulledAheadOnlyUpToTheBufferSize() throws Exception {
        // the main items resolve synchronously, so the run-ahead has to be bounded inside
        // the pump loop itself, without an asynchronous result in between
        var bufferSize = Observable.bufferSize();
        var main = new CountingSyncSource(bufferSize * 2 + 40);

        var streamer = main.withLatestFrom(Streamable.just(10), Integer::sum).stream(new CompositeDisposable());

        assertEquals(bufferSize, main.pulls.get(),
                "The main source must not be pulled past the buffer size of un-pulled rows");

        // every downstream pull releases one slot again, so all items get combined in the end
        var result = pullAll(streamer);
        assertEquals(bufferSize * 2 + 40, result.size());
        assertEquals(10 + bufferSize * 2 + 40, result.get(result.size() - 1));
    }

    @Test
    public void withLatestFromOtherFailureFailsTheSequence() throws Throwable {
        Streamable.just(1)
        .withLatestFrom(Streamable.<Integer>error(new TestException("other")), Integer::sum)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void withLatestFromOtherFailureDropsTheQueuedRows() throws Exception {
        var f = new Fixture();
        f.parked();

        f.other.emit(10);
        f.other.awaitParked();
        f.main.emit(1);
        f.main.awaitParked();

        f.other.failSource(new TestException("other"));

        assertTrue(failureOf(f.streamer.next()) instanceof TestException);
    }

    @Test
    public void withLatestFromMainFailureFailsTheSequence() throws Exception {
        var f = new Fixture();
        f.parked();

        f.other.emit(10);
        f.other.awaitParked();

        f.main.failSource(new TestException("main"));

        assertTrue(failureOf(f.streamer.next()) instanceof TestException);
    }

    @Test
    public void withLatestFromMainFailureDropsTheQueuedRows() throws Exception {
        var f = new Fixture();
        f.parked();

        f.other.emit(10);
        f.other.awaitParked();
        f.main.emit(1);
        f.main.awaitParked();

        f.main.failSource(new TestException("main"));

        assertTrue(failureOf(f.streamer.next()) instanceof TestException);
    }

    @Test
    public void withLatestFromCombinerCrash() throws Throwable {
        Streamable.just(1)
        .withLatestFrom(Streamable.just(10), (t, u) -> {
            throw new TestException("combiner");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void withLatestFromCombinerReturnsNull() throws Throwable {
        Streamable.just(1)
        .withLatestFrom(Streamable.just(10), (t, u) -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void withLatestFromCombinerReturnsNullFailsThePull() throws Exception {
        var streamer = Streamable.just(1)
                .withLatestFrom(Streamable.just(10), (t, u) -> null)
                .stream(new CompositeDisposable());

        // the null result is caught by the operator: the pull fails instead of delivering it
        var ex = failureOf(streamer.next());
        assertEquals(NullPointerException.class, ex.getClass());
        assertEquals("The combiner returned a null value", ex.getMessage());
    }

    @Test
    public void withLatestFromCombinerRunsOncePerMainItem() throws Exception {
        var calls = new AtomicInteger();

        var streamer = Streamable.just(1, 2, 3)
                .withLatestFrom(Streamable.just(10, 20), (t, u) -> {
                    calls.incrementAndGet();
                    return t + u;
                })
                .stream(new CompositeDisposable());

        assertEquals(List.of(21, 22, 23), pullAll(streamer));

        // the other source emitted twice and the main three times: three combinations
        assertEquals(3, calls.get());
    }

    @Test
    public void withLatestFromArrayNullElementFailsAtIndex() throws Exception {
        var streamer = Streamable.just(1)
                .withLatestFrom(new Streamable[] { Streamable.just(10), null }, a -> a[0])
                .stream(new CompositeDisposable());

        var ex = failureOf(streamer.next());
        assertEquals(NullPointerException.class, ex.getClass());
        assertEquals("The item at index 1 is null", ex.getMessage());
    }

    @Test
    public void withLatestFromIterableNullElementFailsAtIndex() throws Exception {
        var streamer = Streamable.just(1)
                .withLatestFrom(Arrays.asList(Streamable.just(10), null), a -> a[0])
                .stream(new CompositeDisposable());

        var ex = failureOf(streamer.next());
        assertEquals(NullPointerException.class, ex.getClass());
        assertEquals("The item at index 1 is null", ex.getMessage());
    }

    @Test
    public void withLatestFromArrayEmptyCombinesWithTheMainItemAlone() throws Throwable {
        Streamable.just(1, 2)
        .withLatestFrom(new Streamable<?>[0], a -> (Integer)a[0] * 2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2, 4);
    }

    @Test
    public void withLatestFromIterableEmptyCombinesWithTheMainItemAlone() throws Throwable {
        Streamable.just(1, 2)
        .withLatestFrom(List.<Streamable<?>>of(), a -> (Integer)a[0] * 2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2, 4);
    }

    // ------------------------------------------------------------------------------------------
    // the array and iterable overloads
    // ------------------------------------------------------------------------------------------

    @Test
    public void withLatestFromArrayNormal() throws Throwable {
        Streamable.just(1, 2)
        .withLatestFrom(new Streamable[] { Streamable.just(10, 20), Streamable.just(100, 200) }, a -> (Integer)a[0] + (Integer)a[1] + (Integer)a[2])
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(221, 222);
    }

    @Test
    public void withLatestFromIterableNormal() throws Throwable {
        Streamable.just(1, 2)
        .withLatestFrom(List.of(Streamable.just(10, 20), Streamable.just(100, 200)), a -> (Integer)a[0] + (Integer)a[1] + (Integer)a[2])
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(221, 222);
    }

    @Test
    public void withLatestFromArraySkipsMainItemsUntilEveryOtherProducedAnItem() throws Exception {
        var main = new ManualSource<Integer>();
        var other1 = new ManualSource<Integer>();
        var other2 = new ManualSource<Integer>();

        var streamer = main.withLatestFrom(List.of(other1, other2), a -> (Integer)a[0] + (Integer)a[1] + (Integer)a[2])
                .stream(new CompositeDisposable());

        other1.awaitParked();
        other2.awaitParked();
        main.awaitParked();

        // only the first other produced an item so far
        other1.emit(10);
        other1.awaitParked();
        main.emit(1);
        main.awaitParked();

        other2.emit(100);
        other2.awaitParked();

        main.emit(2);
        main.awaitParked();
        main.completeSource();
        other1.completeSource();
        other2.completeSource();

        assertEquals(List.of(112), pullAll(streamer));
    }

    @Test
    public void withLatestFromArrayOtherCompletingWithoutAnItemCompletesTheSequence() throws Throwable {
        Streamable.just(1, 2)
        .withLatestFrom(new Streamable[] { Streamable.just(10), Streamable.<Integer>empty() }, a -> a[0])
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void withLatestFromArrayOtherFailureFailsTheSequence() throws Throwable {
        Streamable.just(1, 2)
        .withLatestFrom(new Streamable[] { Streamable.just(10), Streamable.<Integer>error(new TestException("second")) }, a -> a[0])
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void withLatestFromIterableThrowingFailsTheStream() throws Exception {
        var streamer = Streamable.just(1).withLatestFrom(new ThrowingIterable(), a -> a[0])
                .stream(new CompositeDisposable());

        var ex = failureOf(streamer.next());
        assertEquals(TestException.class, ex.getClass());
        assertEquals("iterator", ((TestException)ex).getMessage());
    }

    @Test
    public void withLatestFromCancelledPullFailsTheSequence() throws Exception {
        // a source that cancels its own pull can not take part any more
        var streamer = Streamable.just(1).withLatestFrom(List.of(new CancelledPullSource()), a -> a[0])
                .stream(new CompositeDisposable());

        assertTrue(failureOf(streamer.next()) instanceof CancellationException);
    }

    @Test
    public void withLatestFromFinishFailureFailsTheFinishStage() throws Exception {
        var streamer = Streamable.just(1).withLatestFrom(List.of(new FailingFinishSource()), a -> a[0])
                .stream(new CompositeDisposable());

        assertEquals(1, pull(streamer));

        // the finish stage is the one reporting the cleanup failure
        var ex = failureOf(streamer.finish());
        assertEquals(TestException.class, ex.getClass());
        assertEquals("finish", ((TestException)ex).getMessage());
    }

    // ------------------------------------------------------------------------------------------
    // the typed overloads
    // ------------------------------------------------------------------------------------------

    @Test
    public void withLatestFromTwoOtherSources() throws Throwable {
        Streamable.just(1, 2)
        .withLatestFrom(Streamable.just(10, 20), Streamable.just(100, 200), (t, s1, s2) -> t + "|" + s1 + "|" + s2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult("1|20|200", "2|20|200");
    }

    @Test
    public void withLatestFromTwoOtherSourcesCombinerCrash() throws Throwable {
        Streamable.just(1)
        .withLatestFrom(Streamable.just(10), Streamable.just(100), (t, s1, s2) -> {
            throw new TestException("combiner");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void withLatestFromThreeOtherSources() throws Throwable {
        Streamable.just(1)
        .withLatestFrom(Streamable.just(10), Streamable.just(100), Streamable.just(1000), (t, s1, s2, s3) -> t + "|" + s1 + "|" + s2 + "|" + s3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult("1|10|100|1000");
    }

    @Test
    public void withLatestFromThreeOtherSourcesCombinerReturnsNull() throws Throwable {
        Streamable.just(1)
        .withLatestFrom(Streamable.just(10), Streamable.just(100), Streamable.just(1000), (t, s1, s2, s3) -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void withLatestFromFourOtherSources() throws Throwable {
        Streamable.just(1)
        .withLatestFrom(Streamable.just(10), Streamable.just(100), Streamable.just(1000), Streamable.just(10000),
                (t, s1, s2, s3, s4) -> t + "|" + s1 + "|" + s2 + "|" + s3 + "|" + s4)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult("1|10|100|1000|10000");
    }

    @Test
    public void withLatestFromFourOtherSourcesCombinerCrash() throws Throwable {
        Streamable.just(1)
        .withLatestFrom(Streamable.just(10), Streamable.just(100), Streamable.just(1000), Streamable.just(10000),
                (t, s1, s2, s3, s4) -> {
                    throw new TestException("combiner");
                })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void withLatestFromNullParameters() {
        var source = Streamable.just(1);

        assertThrows(NullPointerException.class, () -> source.withLatestFrom((Streamable<Integer>) null, Integer::sum));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom(Streamable.just(1), (BiFunction<Integer, Integer, Integer>) null));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom((Streamable<?>[]) null, a -> a));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom(new Streamable<?>[0], (Function<Object[], Object>) null));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom((Iterable<Streamable<?>>) null, a -> a));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom(List.<Streamable<?>>of(), (Function<Object[], Object>) null));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom((Streamable<Integer>) null, Streamable.just(1), (t, s1, s2) -> t));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom(Streamable.just(1), (Streamable<Integer>) null, (t, s1, s2) -> t));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom(Streamable.just(1), Streamable.just(1), (Function3<Integer, Integer, Integer, Integer>) null));
        // three other sources
        assertThrows(NullPointerException.class, () -> source.withLatestFrom((Streamable<Integer>) null, Streamable.just(1), Streamable.just(1), (t, s1, s2, s3) -> t));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom(Streamable.just(1), (Streamable<Integer>) null, Streamable.just(1), (t, s1, s2, s3) -> t));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom(Streamable.just(1), Streamable.just(1), (Streamable<Integer>) null, (t, s1, s2, s3) -> t));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom(Streamable.just(1), Streamable.just(1), Streamable.just(1),
                (Function4<Integer, Integer, Integer, Integer, Integer>) null));
        // four other sources
        assertThrows(NullPointerException.class, () -> source.withLatestFrom((Streamable<Integer>) null, Streamable.just(1), Streamable.just(1),
                Streamable.just(1), (t, s1, s2, s3, s4) -> t));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom(Streamable.just(1), Streamable.just(1), (Streamable<Integer>) null,
                Streamable.just(1), (t, s1, s2, s3, s4) -> t));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom(Streamable.just(1), Streamable.just(1), Streamable.just(1),
                (Streamable<Integer>) null, (t, s1, s2, s3, s4) -> t));
        assertThrows(NullPointerException.class, () -> source.withLatestFrom(Streamable.just(1), Streamable.just(1), Streamable.just(1),
                Streamable.just(1), (Function5<Integer, Integer, Integer, Integer, Integer, Integer>) null));
    }

    @Test
    public void withLatestFromHasSource() {
        var source = Streamable.range(1, 5);

        var operator = source.withLatestFrom(Streamable.just(1), Integer::sum);

        assertTrue(operator instanceof HasUpstreamStreamableSource<?> huss && source == huss.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + operator);
    }

    // ------------------------------------------------------------------------------------------
    // lifecycle
    // ------------------------------------------------------------------------------------------

    @Test
    public void withLatestFromFinishSettlesAfterTheSourcesFinished() throws Exception {
        var f = new Fixture();
        f.parked();

        f.streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(1, f.main.finishes.get());
        assertEquals(1, f.other.finishes.get());
    }

    @Test
    public void withLatestFromFinishUnblocksAParkedPull() throws Exception {
        var f = new Fixture();
        f.parked();

        var next = f.streamer.next();

        f.streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertTrue(failureOf(next) instanceof CancellationException);
        assertEquals(1, f.main.finishes.get());
        assertEquals(1, f.other.finishes.get());
    }

    @Test
    public void withLatestFromIsCold() throws Throwable {
        var operator = Streamable.just(1).withLatestFrom(Streamable.just(10), Integer::sum);

        // every subscription streams both sources afresh
        operator.test().awaitDone(5, TimeUnit.SECONDS).assertResult(11);
        operator.test().awaitDone(5, TimeUnit.SECONDS).assertResult(11);
    }

    @Test
    public void withLatestFromDisposingTheCancellationFinishesTheSources() throws Exception {
        var main = new ManualSource<Integer>();
        var other = new ManualSource<Integer>();
        var cancellation = new CompositeDisposable();

        var streamer = main.withLatestFrom(other, Integer::sum).stream(cancellation);
        other.awaitParked();
        main.awaitParked();

        var disposable = (Disposable)streamer;
        assertFalse(disposable.isDisposed());

        var next = streamer.next();

        cancellation.dispose();
        // a repeated disposal is a no-op
        disposable.dispose();

        assertTrue(disposable.isDisposed());
        assertTrue(failureOf(next) instanceof CancellationException);
        assertEquals(1, main.finishes.get());
        assertEquals(1, other.finishes.get());
    }

    @Test
    public void withLatestFromLateSignalsAfterCancellationAreIgnored() throws Exception {
        // sources that ignore the cancellation keep their outstanding pull
        var main = new ManualSource<Integer>(false);
        var other = new ManualSource<Integer>(false);
        var streamer = main.withLatestFrom(other, Integer::sum).stream(new CompositeDisposable());
        other.awaitParked();
        main.awaitParked();

        var finished = streamer.finish();

        // a late item and a late real failure settle the pulls; neither is a signal any more
        other.emit(10);
        main.failSource(new TestException("late"));
        finished.toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(1, main.finishes.get());
        assertEquals(1, other.finishes.get());
    }

    @Test
    public void withLatestFromLateCompletionAfterCancellationIsIgnored() throws Exception {
        var main = new ManualSource<Integer>(false);
        var other = new ManualSource<Integer>(false);
        var streamer = main.withLatestFrom(other, Integer::sum).stream(new CompositeDisposable());
        other.awaitParked();
        main.awaitParked();

        var finished = streamer.finish();

        other.completeSource();
        main.completeSource();
        finished.toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(1, main.finishes.get());
        assertEquals(1, other.finishes.get());
    }

    @Test
    public void finishFinishesParkedPumps() throws Exception {
        // non-cooperative sources: their parked pulls ignore the cancellation and only
        // their own finish() may end them, like a source parked on an external gate
        var main = new ManualSource<Integer>(false);
        var other = new ManualSource<Integer>(false);

        var streamer = main.withLatestFrom(other, Integer::sum).stream(new CompositeDisposable());

        other.awaitParked();
        main.awaitParked();

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(1, other.finishes.get(), "The parked other source must be finished on finish");
        assertEquals(1, main.finishes.get(), "The parked main source must be finished on finish");
    }

    @Test
    public void pumpSettlingAfterFinishIsFinishedOnlyOnce() throws Exception {
        var main = new ManualSource<Integer>(false);
        var other = new ManualSource<Integer>();

        var streamer = main.withLatestFrom(other, Integer::sum).stream(new CompositeDisposable());

        other.awaitParked();
        main.awaitParked();

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(1, main.finishes.get(), "The parked main pump must be finished on finish");
        assertEquals(1, other.finishes.get(), "The parked other pump must be finished on finish");

        // the pull of the non-cooperative source settles afterwards: the pump
        // must not be finished a second time
        main.emit(5);

        assertEquals(1, main.finishes.get(), "The pump must not be finished twice");
    }

    /**
     * An iterable of other sources whose {@code iterator()} fails.
     */
    static final class ThrowingIterable implements Iterable<Streamable<?>> {

        @Override
        public Iterator<Streamable<?>> iterator() {
            throw new TestException("iterator");
        }
    }

    /**
     * A source whose first pull is already cancelled when it is returned.
     */
    static final class CancelledPullSource implements Streamable<Integer>, Streamer<Integer> {

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            return CompletableFuture.failedFuture(new CancellationException());
        }

        @Override
        public Integer current() {
            return 10;
        }

        @Override
        public CompletionStage<Void> finish() {
            return Streamer.FINISHED;
        }
    }

    /**
     * A source that signals one item synchronously and whose {@code finish()} fails.
     */
    static final class FailingFinishSource implements Streamable<Integer>, Streamer<Integer> {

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
            return 10;
        }

        @Override
        public CompletionStage<Void> finish() {
            return CompletableFuture.failedFuture(new TestException("finish"));
        }
    }
}
