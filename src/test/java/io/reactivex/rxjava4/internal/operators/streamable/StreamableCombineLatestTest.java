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
import java.util.concurrent.atomic.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableCombineLatestTest extends StreamableBaseTest {

    /**
     * A source whose pulls park on a stage the test completes manually, giving
     * deterministic interleaving of the pumps. A single instance supports one
     * parked pull at a time; unless it was created non-cooperative, disposing the
     * cancellation the source was streamed with unblocks the parked pull.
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
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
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
                Thread.yield();
            }
        }
    }

    static final class ManualStreamer<T> implements Streamer<T>, io.reactivex.rxjava4.disposables.Disposable {

        final ManualSource<T> parent;

        volatile boolean disposed;

        ManualStreamer(ManualSource<T> parent) {
            this.parent = parent;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            if (!parent.pending.compareAndSet(null, cf)) {
                cf.completeExceptionally(new IllegalStateException("overlapping next()"));
            }
            return cf;
        }

        @Override
        public @NonNull T current() {
            return parent.current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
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
     * A source failing synchronously on the first pull.
     */
    static final class FailingSource<T> implements Streamable<T> {

        final Throwable error;

        FailingSource(Throwable error) {
            this.error = error;
        }

        @Override
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
            return new FailingStreamer<>(this);
        }
    }

    static final class FailingStreamer<T> implements Streamer<T> {

        final FailingSource<T> parent;

        FailingStreamer(FailingSource<T> parent) {
            this.parent = parent;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            cf.completeExceptionally(new CompletionException(parent.error));
            return cf;
        }

        @Override
        public @NonNull T current() {
            throw new NoSuchElementException();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            return Streamer.FINISHED;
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

    @Test
    public void twoSourcesCombineLatestRowsOnEmission() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.emit(2);

        source2.awaitParked();
        source2.emit(20);

        source1.awaitParked();
        source1.completeSource();
        source2.awaitParked();
        source2.completeSource();

        assertEquals(List.of("1-10", "2-10", "2-20"), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void preGateIntermediateValuesDropped() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        // emitted before the gate opens: only the last value is remembered
        source2.awaitParked();
        source2.emit(10);
        source2.awaitParked();
        source2.emit(11);
        source2.awaitParked();
        source2.emit(12);

        source1.awaitParked();
        source1.emit(1);

        source1.awaitParked();
        source1.completeSource();
        source2.awaitParked();
        source2.completeSource();

        assertEquals(List.of("1-12"), pullAll(streamer));
    }

    @Test
    public void emissionDrivenRowsFromStaticLatest() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);

        source1.awaitParked();
        source1.emit(1);

        // source1 never emits again; every source2 emission re-combines the latest of source1
        source2.awaitParked();
        source2.emit(20);
        source2.awaitParked();
        source2.emit(30);

        source2.awaitParked();
        source2.completeSource();
        source1.awaitParked();
        source1.completeSource();

        assertEquals(List.of("1-10", "1-20", "1-30"), pullAll(streamer));
    }

    @Test
    public void pullDrainsExactlyOneQueuedRow() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.emit(2);

        assertEquals("1-10", pull(streamer));
        assertEquals("2-10", pull(streamer));

        source1.awaitParked();
        source1.completeSource();
        source2.awaitParked();
        source2.completeSource();

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void queuedRowsAreEmissionTimeSnapshots() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);

        source1.awaitParked();
        source1.emit(1);

        source2.awaitParked();
        source2.emit(20);

        // the first queued row must still hold 10 although latest became 20
        assertEquals("1-10", pull(streamer));
        assertEquals("1-20", pull(streamer));
    }

    @Test
    public void postGateSourceCompletionKeepsLatestCombining() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);
        source2.awaitParked();
        source2.completeSource();

        // source2 completed but its latest keeps combining
        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.emit(2);
        source1.awaitParked();
        source1.completeSource();

        assertEquals(List.of("1-10", "2-10"), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void bothCompleteDeliverQueuedRowsThenComplete() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.emit(2);

        // both complete while two rows are still queued: rows drain first
        source1.awaitParked();
        source1.completeSource();
        source2.awaitParked();
        source2.completeSource();

        assertEquals(List.of("1-10", "2-10"), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void preGateSourceCompletionCompletesWithoutRows() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        // source2 completes without ever emitting an item
        source2.awaitParked();
        source2.completeSource();

        assertEquals(List.of(), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void singleSourceActsAsMap() throws Exception {
        var source1 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(List.<Streamable<Integer>>of(source1),
                a -> "x" + a[0])
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.emit(2);
        source1.awaitParked();
        source1.completeSource();

        assertEquals(List.of("x1", "x2"), pullAll(streamer));
    }

    @Test
    public void emptyIterableCompletesImmediately() throws Exception {
        var streamer = Streamable.combineLatest(List.<Streamable<Integer>>of(), (Object[] a) -> a)
        .stream(new CompositeDisposable());

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void iterableSourcesWithObjectArrayCombiner() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(List.<Streamable<Integer>>of(source1, source2),
                a -> a[0] + "-" + a[1] + "|" + a.length)
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source1.emit(1);
        source2.awaitParked();
        source2.emit(10);

        source1.awaitParked();
        source1.completeSource();
        source2.awaitParked();
        source2.completeSource();

        assertEquals(List.of("1-10|2"), pullAll(streamer));
    }

    @Test
    public void iterableSourcesWithConfig() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(List.<Streamable<Integer>>of(source1, source2),
                (Object[] a) -> a[0] + "-" + a[1],
                StandardBufferedConfig.DEFAULT)
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source1.emit(1);
        source2.awaitParked();
        source2.emit(10);

        source1.awaitParked();
        source1.completeSource();
        source2.awaitParked();
        source2.completeSource();

        assertEquals(List.of("1-10"), pullAll(streamer));
    }

    @Test
    public void bufferSizeBoundsRowBacklogPerSource() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(List.<Streamable<Integer>>of(source1, source2),
                (Object[] a) -> a[0] + "-" + a[1],
                new StandardBufferedConfig(2))
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.emit(2);

        // two un-pulled rows owned by source1: its pump must stop pulling
        Thread.yield();
        assertFalse(source1.isParked(), "owner pump must park at the row cap");

        // consuming one row releases the owner credit and resumes the pump
        assertEquals("1-10", pull(streamer));
        assertTrue(source1.isParked(), "owner pump must resume after its row was pulled");

        source1.emit(3);
        Thread.yield();
        assertFalse(source1.isParked(), "owner pump parks again at the cap");

        // the non-owner source2 is unaffected by source1's cap
        assertTrue(source2.isParked(), "other source must keep pulling");

        // pulling releases the credit again so the pump parks and can be completed
        assertEquals("2-10", pull(streamer));
        source1.awaitParked();
        source1.completeSource();
        source2.awaitParked();
        source2.completeSource();

        assertEquals(List.of("3-10"), pullAll(streamer));
    }

    @Test
    public void immediateErrorFailsWhileWaiterParked() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        var parked = streamer.next().toCompletableFuture();
        assertFalse(parked.isDone());

        source2.awaitParked();
        source2.failSource(new TestException());

        var ex = assertThrows(ExecutionException.class, () -> parked.get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void immediateErrorDropsQueuedRows() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.emit(2);

        source2.awaitParked();
        source2.failSource(new TestException());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void delayErrorsKeepCombiningFailingSourceLatestThenRelayError() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(List.<Streamable<Integer>>of(source1, source2),
                (Object[] a) -> a[0] + "-" + a[1],
                StandardBufferedConfig.DELAY_ERRORS)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);

        source1.awaitParked();
        source1.emit(1);

        // with the error mode END, the failing source's latest keeps combining
        source2.awaitParked();
        source2.failSource(new TestException());

        source1.awaitParked();
        source1.emit(2);
        source1.awaitParked();
        source1.emit(3);
        source1.awaitParked();
        source1.completeSource();

        assertEquals("1-10", pull(streamer));
        assertEquals("2-10", pull(streamer));
        assertEquals("3-10", pull(streamer));

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void delayErrorsErrorBeforeFirstEmissionRelaysError() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(List.<Streamable<Integer>>of(source1, source2),
                (Object[] a) -> a[0] + "-" + a[1],
                StandardBufferedConfig.DELAY_ERRORS)
        .stream(new CompositeDisposable());

        // failing before ever emitting completes the whole sequence with the error
        source2.awaitParked();
        source2.failSource(new TestException());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void lateErrorAfterPreGateCompletionRelayedOverCompletion() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        // source2 completes without emitting: done is set but not delivered yet
        source2.awaitParked();
        source2.completeSource();

        // source1 failing before the completion is pulled must win over the completion
        source1.awaitParked();
        source1.failSource(new TestException());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void combinerThrowFailsDownstream() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (_, _) -> {
            throw new IllegalStateException("combiner");
        })
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);
        source1.awaitParked();
        source1.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof IllegalStateException);
    }

    @Test
    public void nullCombinerResultFailsDownstream() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (_, _) -> null)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);
        source1.awaitParked();
        source1.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof NullPointerException);
    }

    @Test
    public void nullSourceInIterableFailsAtStream() throws Exception {
        var list = new ArrayList<Streamable<Integer>>();
        list.add(new ManualSource<Integer>());
        list.add(null);

        var streamer = Streamable.combineLatest(list, (Object[] a) -> a[0])
        .stream(new CompositeDisposable());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof NullPointerException);
    }

    @Test
    public void nullSourcesRejectedAtAssembly() {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        assertThrows(NullPointerException.class, () -> Streamable.combineLatest(null, (Object[] a) -> a));
        assertThrows(NullPointerException.class, () -> Streamable.combineLatest(List.of(source1), null));
        assertThrows(NullPointerException.class, () -> Streamable.combineLatest(List.of(source1), (Object[] a) -> a, null));
        assertThrows(NullPointerException.class, () -> Streamable.combineLatest(null, source2, (a, _) -> a));
        assertThrows(NullPointerException.class, () -> Streamable.combineLatest(source1, null, (a, _) -> a));
        assertThrows(NullPointerException.class, () -> Streamable.combineLatest(source1, source2, null));
        assertThrows(NullPointerException.class, () -> Streamable.combineLatest(null, source2, source1, (a, _, _) -> a));
    }

    @Test
    public void finishUnblocksWaiter() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        var parked = streamer.next().toCompletableFuture();
        assertFalse(parked.isDone());

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertThrows(CancellationException.class, () -> parked.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void disposeUnblocksWaiter() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var cd = new CompositeDisposable();
        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b).stream(cd);

        var parked = streamer.next().toCompletableFuture();
        assertFalse(parked.isDone());

        cd.dispose();

        assertThrows(CancellationException.class, () -> parked.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void arity3CombinesThreeSources() throws Exception {
        var s1 = new ManualSource<Integer>();
        var s2 = new ManualSource<Integer>();
        var s3 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(s1, s2, s3, (a, b, c) -> a + "-" + b + "-" + c)
        .stream(new CompositeDisposable());

        s2.awaitParked();
        s2.emit(10);
        s3.awaitParked();
        s3.emit(100);

        s1.awaitParked();
        s1.emit(1);

        assertEquals("1-10-100", pull(streamer));

        s1.awaitParked();
        s1.completeSource();
        s2.awaitParked();
        s2.completeSource();
        s3.awaitParked();
        s3.completeSource();

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void arity4CombinesFourSources() throws Exception {
        var streamer = Streamable.combineLatest(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.fromIterable(List.of(10, 20)),
                Streamable.fromIterable(List.of(100, 200)),
                Streamable.fromIterable(List.of(1000, 2000)),
                (a, b, c, d) -> a + "-" + b + "-" + c + "-" + d)
        .stream(new CompositeDisposable());

        assertEquals(List.of("2-20-200-1000", "2-20-200-2000"), pullAll(streamer));
    }

    @Test
    public void arity5CombinesFiveSources() throws Exception {
        var streamer = Streamable.combineLatest(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.fromIterable(List.of(10, 20)),
                Streamable.fromIterable(List.of(100, 200)),
                Streamable.fromIterable(List.of(1000, 2000)),
                Streamable.fromIterable(List.of(10000, 20000)),
                (a, b, c, d, e) -> a + "-" + b + "-" + c + "-" + d + "-" + e)
        .stream(new CompositeDisposable());

        assertEquals(List.of("2-20-200-2000-10000", "2-20-200-2000-20000"), pullAll(streamer));
    }

    @Test
    public void arity6CombinesSixSources() throws Exception {
        var streamer = Streamable.combineLatest(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.fromIterable(List.of(10, 20)),
                Streamable.fromIterable(List.of(100, 200)),
                Streamable.fromIterable(List.of(1000, 2000)),
                Streamable.fromIterable(List.of(10000, 20000)),
                Streamable.fromIterable(List.of(100000, 200000)),
                (a, b, c, d, e, f) -> a + "-" + b + "-" + c + "-" + d + "-" + e + "-" + f)
        .stream(new CompositeDisposable());

        assertEquals(List.of("2-20-200-2000-20000-100000", "2-20-200-2000-20000-200000"), pullAll(streamer));
    }

    @Test
    public void arity7CombinesSevenSources() throws Exception {
        var streamer = Streamable.combineLatest(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.fromIterable(List.of(10, 20)),
                Streamable.fromIterable(List.of(100, 200)),
                Streamable.fromIterable(List.of(1000, 2000)),
                Streamable.fromIterable(List.of(10000, 20000)),
                Streamable.fromIterable(List.of(100000, 200000)),
                Streamable.fromIterable(List.of(1000000, 2000000)),
                (a, b, c, d, e, f, g) -> a + "-" + b + "-" + c + "-" + d + "-" + e + "-" + f + "-" + g)
        .stream(new CompositeDisposable());

        assertEquals(List.of("2-20-200-2000-20000-200000-1000000", "2-20-200-2000-20000-200000-2000000"),
                pullAll(streamer));
    }

    @Test
    public void arity8CombinesEightSources() throws Exception {
        var streamer = Streamable.combineLatest(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.fromIterable(List.of(10, 20)),
                Streamable.fromIterable(List.of(100, 200)),
                Streamable.fromIterable(List.of(1000, 2000)),
                Streamable.fromIterable(List.of(10000, 20000)),
                Streamable.fromIterable(List.of(100000, 200000)),
                Streamable.fromIterable(List.of(1000000, 2000000)),
                Streamable.fromIterable(List.of(10000000, 20000000)),
                (a, b, c, d, e, f, g, h) ->
                    a + "-" + b + "-" + c + "-" + d + "-" + e + "-" + f + "-" + g + "-" + h)
        .stream(new CompositeDisposable());

        assertEquals(List.of(
                "2-20-200-2000-20000-200000-2000000-10000000",
                "2-20-200-2000-20000-200000-2000000-20000000"),
                pullAll(streamer));
    }

    @Test
    public void arity9CombinesNineSources() throws Exception {
        var streamer = Streamable.combineLatest(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.fromIterable(List.of(10, 20)),
                Streamable.fromIterable(List.of(100, 200)),
                Streamable.fromIterable(List.of(1000, 2000)),
                Streamable.fromIterable(List.of(10000, 20000)),
                Streamable.fromIterable(List.of(100000, 200000)),
                Streamable.fromIterable(List.of(1000000, 2000000)),
                Streamable.fromIterable(List.of(10000000, 20000000)),
                Streamable.fromIterable(List.of(100000000, 200000000)),
                (a, b, c, d, e, f, g, h, i) ->
                    a + "-" + b + "-" + c + "-" + d + "-" + e + "-" + f + "-" + g + "-" + h + "-" + i)
        .stream(new CompositeDisposable());

        assertEquals(List.of(
                "2-20-200-2000-20000-200000-2000000-20000000-100000000",
                "2-20-200-2000-20000-200000-2000000-20000000-200000000"),
                pullAll(streamer));
    }

    @Test
    public void finishFinishesParkedPumps() throws Exception {
        // non-cooperative sources: their parked pulls ignore the cancellation and only
        // their own finish() may end them, like a source parked on an external gate
        var source1 = new ManualSource<Integer>(false);
        var source2 = new ManualSource<Integer>(false);

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source2.awaitParked();

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(1, source1.finishes.get(), "The parked source must be finished on finish");
        assertEquals(1, source2.finishes.get(), "The parked source must be finished on finish");
    }

    @Test
    public void pumpSettlingAfterFinishIsFinishedOnlyOnce() throws Exception {
        var source1 = new ManualSource<Integer>(false);
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.combineLatest(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source2.awaitParked();

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(1, source1.finishes.get(), "The parked pump must be finished on finish");
        assertEquals(1, source2.finishes.get(), "The parked pump must be finished on finish");

        // the pull of the non-cooperative source settles afterwards: the pump
        // must not be finished a second time
        source1.emit(5);

        assertEquals(1, source1.finishes.get(), "The pump must not be finished twice");
    }
}
