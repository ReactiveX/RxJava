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
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableJoinTest extends StreamableBaseTest {

    /**
     * A source whose pulls park on a stage the test completes manually, giving
     * deterministic interleaving of the left, right and closer pumps. A single
     * instance supports one parked pull at a time; disposing the cancellation
     * the source was streamed with unblocks the parked pull.
     */
    static final class ManualSource<T> implements Streamable<T> {

        final AtomicReference<CompletableFuture<Boolean>> pending = new AtomicReference<>();

        volatile T current;

        @Override
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
            var s = new ManualStreamer<>(this);
            cancellation.add(s);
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
     * A never-completing source where each streamer parks independently, mirroring the
     * {@code Flowable.never()} closer fixtures of FlowableJoinTest.
     */
    static final class NeverSource<T> implements Streamable<T> {

        @Override
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
            return new NeverStreamer<>(cancellation);
        }
    }

    static final class NeverStreamer<T> implements Streamer<T>, io.reactivex.rxjava4.disposables.Disposable {

        final StreamerCancellation cancellation;

        volatile CompletableFuture<Boolean> pending;

        volatile boolean disposed;

        NeverStreamer(StreamerCancellation cancellation) {
            this.cancellation = cancellation;
            cancellation.add(this);
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            pending = cf;
            return cf;
        }

        @Override
        public @NonNull T current() {
            throw new NoSuchElementException();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            cancellation.remove(this);
            return Streamer.FINISHED;
        }

        @Override
        public void dispose() {
            disposed = true;
            var cf = pending;
            pending = null;
            if (cf != null) {
                cf.completeExceptionally(new CancellationException());
            }
        }

        @Override
        public boolean isDisposed() {
            return disposed;
        }
    }

    /**
     * A source failing synchronously on the first pull, mirroring the
     * {@code Flowable.error(...)} closer fixtures of FlowableJoinTest.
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

    /**
     * A duration indicator whose first pull parks on the gate indefinitely; finishing the
     * source is the only way that pending pull ever settles.
     */
    static final class GatedCloser implements Streamable<Integer> {

        final CompletableFuture<Void> gate;

        final AtomicBoolean nextCalled = new AtomicBoolean();

        final AtomicBoolean disposed = new AtomicBoolean();

        final AtomicBoolean finished = new AtomicBoolean();

        GatedCloser(CompletableFuture<Void> gate) {
            this.gate = gate;
        }

        @Override
        public @NonNull Streamer<@NonNull Integer> stream(@NonNull StreamerCancellation cancellation) {
            cancellation.add(Disposable.fromRunnable(() -> disposed.set(true)));
            return new Closer();
        }

        final class Closer implements Streamer<Integer> {

            @Override
            public @NonNull CompletionStage<Boolean> next() {
                nextCalled.set(true);
                return gate.thenApply(_ -> true);
            }

            @Override
            public @NonNull Integer current() {
                return 1;
            }

            @Override
            public @NonNull CompletionStage<Void> finish() {
                finished.set(true);
                return CompletableFuture.completedFuture(null);
            }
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
    public void rightArrivingFirstPairsOnLeftArrival() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, r) -> l + "-" + r)
        .stream(new CompositeDisposable());

        right.awaitParked();
        right.emit(10);

        left.awaitParked();
        left.emit(1);

        assertEquals("1-10", pull(streamer));

        completeBoth(left, right);

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void leftArrivingFirstPairsOnRightArrival() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, r) -> l + "-" + r)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        right.awaitParked();
        right.emit(10);

        assertEquals("1-10", pull(streamer));

        completeBoth(left, right);

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void multipleRightsPairWithOpenLeftInArrivalOrder() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, r) -> l + "-" + r)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        right.awaitParked();
        right.emit(10);
        right.awaitParked();
        right.emit(11);
        right.awaitParked();
        right.emit(12);

        completeBoth(left, right);

        assertEquals(List.of("1-10", "1-11", "1-12"), pullAll(streamer));

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void multipleLeftsPairWithOpenRightInArrivalOrder() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, r) -> l + "-" + r)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);
        left.awaitParked();
        left.emit(2);
        left.awaitParked();
        left.emit(3);

        right.awaitParked();
        right.emit(10);

        completeBoth(left, right);

        assertEquals(List.of("1-10", "2-10", "3-10"), pullAll(streamer));

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void leftEndEmissionEndsLeftMatchability() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var leftEnd = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> leftEnd, _ -> new NeverSource<Integer>(),
                (l, r) -> l + "-" + r)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        right.awaitParked();
        right.emit(10);

        assertEquals("1-10", pull(streamer));

        leftEnd.awaitParked();
        leftEnd.emit(99);

        right.awaitParked();
        right.emit(11);

        completeBoth(left, right);

        assertEquals(List.of(), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void leftEndEmptyCompletionEndsLeftMatchability() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var leftEnd = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> leftEnd, _ -> new NeverSource<Integer>(),
                (l, r) -> l + "-" + r)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        leftEnd.awaitParked();
        leftEnd.completeSource();

        right.awaitParked();
        right.emit(10);

        completeBoth(left, right);

        assertEquals(List.of(), pullAll(streamer));
    }

    @Test
    public void rightEndEmissionRemovesRightMatchability() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var ends = List.of(new ManualSource<Integer>(), new ManualSource<Integer>());
        var endCounter = new AtomicInteger();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> ends.get(endCounter.getAndIncrement()), (l, r) -> l + "-" + r)
        .stream(new CompositeDisposable());

        right.awaitParked();
        right.emit(10);

        ends.get(0).awaitParked();
        ends.get(0).emit(1);

        left.awaitParked();
        left.emit(1);

        right.awaitParked();
        right.emit(11);

        completeBoth(left, right);

        assertEquals(List.of("1-11"), pullAll(streamer));

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void eachPairFormsExactlyOnce() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var ends = List.of(new ManualSource<Integer>());
        var endCounter = new AtomicInteger();

        var pairs = Collections.synchronizedList(new ArrayList<String>());

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> ends.get(endCounter.getAndIncrement() % ends.size()),
                (l, r) -> {
                    var pair = l + "-" + r;
                    pairs.add(pair);
                    return pair;
                })
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        right.awaitParked();
        right.emit(10);

        assertEquals("1-10", pull(streamer));

        left.awaitParked();
        left.emit(2);

        assertEquals("2-10", pull(streamer));

        ends.get(0).awaitParked();
        ends.get(0).emit(1);

        left.awaitParked();
        left.emit(3);

        completeBoth(left, right);

        assertEquals(List.of(), pullAll(streamer));
        assertEquals(List.of("1-10", "2-10"), pairs);
    }

    @Test
    public void leftSourceErrorFailsDownstream() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, _) -> l)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.failSource(new TestException());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void rightSourceErrorFailsDownstream() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, _) -> l)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        right.awaitParked();
        right.failSource(new TestException());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void leftEndMapperThrowsFailsDownstream() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> {
            throw new IllegalArgumentException("leftEnd");
        }, _ -> new NeverSource<Integer>(), (l, _) -> l)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof IllegalArgumentException);
    }

    @Test
    public void rightEndMapperThrowsFailsDownstream() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(), _ -> {
            throw new IllegalArgumentException("rightEnd");
        }, (l, _) -> l)
        .stream(new CompositeDisposable());

        right.awaitParked();
        right.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof IllegalArgumentException);
    }

    @Test
    public void leftEndIndicatorErrorFailsDownstream() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new FailingSource<Integer>(new TestException()),
                _ -> new NeverSource<Integer>(), (l, _) -> l)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void rightEndIndicatorErrorFailsDownstream() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new FailingSource<Integer>(new TestException()), (l, _) -> l)
        .stream(new CompositeDisposable());

        right.awaitParked();
        right.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void nullLeftEndStreamableFailsDownstream() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> null, _ -> new NeverSource<Integer>(), (l, _) -> l)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof NullPointerException);
    }

    @Test
    public void resultSelectorThrowFailsDownstream() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (_, _) -> {
                    throw new IllegalStateException("selector");
                })
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        right.awaitParked();
        right.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof IllegalStateException);
    }

    @Test
    public void resultSelectorNullResultFailsDownstream() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (_, _) -> null)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        right.awaitParked();
        right.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof NullPointerException);
    }

    @Test
    public void leftCompletionKeepsPairingWhileRightRunning() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, r) -> l + "-" + r)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        left.awaitParked();
        left.completeSource();

        var parked = streamer.next().toCompletableFuture();
        assertFalse(parked.isDone(), "left completion alone must not complete the outer");

        right.awaitParked();
        right.emit(10);

        assertTrue(parked.get(5, TimeUnit.SECONDS), "pair delivered to the parked pull");
        assertEquals("1-10", streamer.current());

        var parked2 = streamer.next().toCompletableFuture();
        right.awaitParked();
        right.completeSource();

        assertFalse(parked2.get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void queuedPairDeliveredBeforeCompletion() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, r) -> l + "-" + r)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        right.awaitParked();
        right.emit(10);

        left.awaitParked();
        left.completeSource();
        right.awaitParked();
        right.completeSource();

        assertEquals("1-10", pull(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void bothSourcesCompleteDropUnpairedLeftovers() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, r) -> l + "-" + r)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        right.awaitParked();
        right.completeSource();
        left.awaitParked();
        left.completeSource();

        assertEquals(List.of(), pullAll(streamer));
    }

    @Test
    public void emptySourcesCompleteWithNoItems() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, r) -> l + "-" + r)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.completeSource();
        right.awaitParked();
        right.completeSource();

        assertEquals(List.of(), pullAll(streamer));
    }

    @Test
    public void finishCancelsPumps() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, r) -> l + "-" + r)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        right.awaitParked();
        right.emit(10);
        assertEquals("1-10", pull(streamer));

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertThrows(CancellationException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
    }

    @Test
    public void finishFinishesInFlightClosers() throws Throwable {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var closer = new GatedCloser(new CompletableFuture<>());

        var streamer = left.join(right, _ -> closer, _ -> new NeverSource<Integer>(),
                (l, r) -> l + "-" + r)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!closer.nextCalled.get() && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertTrue(closer.disposed.get(), "The active closer must be disposed on finish");
        assertTrue(closer.finished.get(), "The active closer must be finished on finish");
    }

    @Test
    public void disposeDoesNotFinishClosers() throws Throwable {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var closer = new GatedCloser(new CompletableFuture<>());

        var cd = new CompositeDisposable();
        var streamer = left.join(right, _ -> closer, _ -> new NeverSource<Integer>(),
                (l, r) -> l + "-" + r)
        .stream(cd);

        left.awaitParked();
        left.emit(1);

        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!closer.nextCalled.get() && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }

        cd.dispose();

        assertTrue(closer.disposed.get(), "The active closer must be disposed on hard cancel");
        assertFalse(closer.finished.get(), "Hard cancel must remain dispose-only");
    }

    @Test
    public void disposeCancelsPendingPull() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var cd = new CompositeDisposable();
        var streamer = left.join(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, _) -> l).stream(cd);

        var parked = streamer.next().toCompletableFuture();
        assertFalse(parked.isDone());

        cd.dispose();

        assertThrows(CancellationException.class, () -> parked.get(5, TimeUnit.SECONDS));
    }

    static void completeBoth(ManualSource<Integer> left, ManualSource<Integer> right) throws Exception {
        left.awaitParked();
        left.completeSource();
        right.awaitParked();
        right.completeSource();
    }
}
