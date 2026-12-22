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

public class StreamableGroupJoinTest extends StreamableBaseTest {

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
     * {@code Flowable.never()} closer fixtures of FlowableGroupJoinTest.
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
     * {@code Flowable.error(...)} closer fixtures of FlowableGroupJoinTest.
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

    static Integer pull(Streamer<Integer> streamer) throws Exception {
        var b = streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(b, "expected an item but got completion");
        return streamer.current();
    }

    static List<Integer> pullAll(Streamer<Integer> streamer) throws Exception {
        var list = new ArrayList<Integer>();
        while (streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS)) {
            list.add(streamer.current());
        }
        return list;
    }

    static void completeBoth(ManualSource<Integer> left, ManualSource<Integer> right) throws Exception {
        left.awaitParked();
        left.completeSource();
        right.awaitParked();
        right.completeSource();
    }

    @Test
    public void leftEndEmissionClosesWindowWithMatchedRights() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var leftEnd = new ManualSource<Integer>();

        var windowRef = new AtomicReference<Streamable<Integer>>();

        var streamer = left.groupJoin(right, _ -> leftEnd, _ -> new NeverSource<Integer>(), (l, w) -> {
            windowRef.set(w);
            return l;
        }).stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        assertEquals(1, pull(streamer));
        var window = windowRef.get();
        assertNotNull(window);
        var ws = window.stream(new CompositeDisposable());

        right.awaitParked();
        right.emit(10);
        right.awaitParked();
        right.emit(11);

        assertEquals(10, pull(ws));
        assertEquals(11, pull(ws));

        leftEnd.awaitParked();
        leftEnd.emit(99);

        assertFalse(ws.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "window should be completed");

        completeBoth(left, right);

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "outer should be completed");
    }

    @Test
    public void leftEndEmptyCompletionClosesWindow() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var leftEnd = new ManualSource<Integer>();

        var windowRef = new AtomicReference<Streamable<Integer>>();

        var streamer = left.groupJoin(right, _ -> leftEnd, _ -> new NeverSource<Integer>(), (l, w) -> {
            windowRef.set(w);
            return l;
        }).stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);
        assertEquals(1, pull(streamer));

        right.awaitParked();
        right.emit(7);
        var ws = windowRef.get().stream(new CompositeDisposable());
        assertEquals(7, pull(ws));

        leftEnd.awaitParked();
        leftEnd.completeSource();

        assertFalse(ws.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "window should be completed");

        completeBoth(left, right);

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "outer should be completed");
    }

    @Test
    public void bufferedRightReplayedIntoLaterWindow() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var leftEnd = new ManualSource<Integer>();

        var windowRef = new AtomicReference<Streamable<Integer>>();

        var streamer = left.groupJoin(right, _ -> leftEnd, _ -> new NeverSource<Integer>(), (l, w) -> {
            windowRef.set(w);
            return l;
        }).stream(new CompositeDisposable());

        right.awaitParked();
        right.emit(5);

        left.awaitParked();
        left.emit(1);

        assertEquals(1, pull(streamer));
        var ws = windowRef.get().stream(new CompositeDisposable());
        assertEquals(5, pull(ws));

        leftEnd.awaitParked();
        leftEnd.completeSource();

        completeBoth(left, right);

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "outer should be completed");
    }

    @Test
    public void overlappingWindowsMatchIndependently() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var ends = List.of(new ManualSource<Integer>(), new ManualSource<Integer>());
        var endCounter = new AtomicInteger();

        var windows = Collections.synchronizedList(new ArrayList<Streamable<Integer>>());

        var streamer = left.groupJoin(right, _ -> ends.get(endCounter.getAndIncrement()),
                _ -> new NeverSource<Integer>(), (l, w) -> {
                    windows.add(w);
                    return l;
                }).stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);
        left.awaitParked();
        left.emit(2);

        assertEquals(1, pull(streamer));
        assertEquals(2, pull(streamer));

        var ws1 = windows.get(0).stream(new CompositeDisposable());
        var ws2 = windows.get(1).stream(new CompositeDisposable());

        right.awaitParked();
        right.emit(10);

        assertEquals(10, pull(ws1));
        assertEquals(10, pull(ws2));

        ends.get(0).awaitParked();
        ends.get(0).emit(1);

        assertFalse(ws1.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "ws1 should be completed");

        right.awaitParked();
        right.emit(11);

        assertEquals(11, pull(ws2));

        ends.get(1).awaitParked();
        ends.get(1).emit(1);

        assertFalse(ws2.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "ws2 should be completed");

        completeBoth(left, right);

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "outer should be completed");
    }

    @Test
    public void leftSourceErrorFailsDownstream() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.groupJoin(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, _) -> l)
        .stream(new CompositeDisposable());

        right.awaitParked();
        right.emit(1);

        left.awaitParked();
        left.failSource(new TestException());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void rightSourceErrorFailsDownstreamAndOpenWindow() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var leftEnd = new ManualSource<Integer>();

        var windowRef = new AtomicReference<Streamable<Integer>>();

        var streamer = left.groupJoin(right, _ -> leftEnd, _ -> new NeverSource<Integer>(), (l, w) -> {
            windowRef.set(w);
            return l;
        }).stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);
        assertEquals(1, pull(streamer));

        right.awaitParked();
        right.failSource(new TestException());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);

        var ws = windowRef.get().stream(new CompositeDisposable());
        var wex = assertThrows(ExecutionException.class,
                () -> ws.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(wex.getCause() instanceof TestException);
    }

    @Test
    public void leftEndIndicatorErrorFailsBeforeResultSelector() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var selected = new AtomicInteger();

        var streamer = left.groupJoin(right, _ -> new FailingSource<Integer>(new TestException()),
                _ -> new NeverSource<Integer>(), (l, _) -> {
                    selected.incrementAndGet();
                    return l;
                }).stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        assertEquals(0, selected.get(), "resultSelector must not run after a failing leftEnd");

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void rightEndIndicatorErrorFailsDownstream() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var leftEnd = new ManualSource<Integer>();

        var streamer = left.groupJoin(right, _ -> leftEnd,
                _ -> new FailingSource<Integer>(new TestException()), (l, _) -> l)
        .stream(new CompositeDisposable());

        right.awaitParked();
        right.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void leftEndSelectorThrowFails() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.groupJoin(right, _ -> {
            throw new RuntimeException("Forced failure");
        }, _ -> new NeverSource<Integer>(), (l, _) -> l).stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals("Forced failure", ex.getCause().getMessage());
    }

    @Test
    public void rightEndSelectorThrowFails() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var leftEnd = new ManualSource<Integer>();

        var streamer = left.groupJoin(right, _ -> leftEnd, _ -> {
            throw new RuntimeException("Forced failure");
        }, (l, _) -> l).stream(new CompositeDisposable());

        right.awaitParked();
        right.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals("Forced failure", ex.getCause().getMessage());
    }

    @Test
    public void resultSelectorThrowFails() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.groupJoin(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (_, _) -> {
                    throw new RuntimeException("Forced failure");
                }).stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals("Forced failure", ex.getCause().getMessage());
    }

    @Test
    public void resultSelectorNullValueFails() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.groupJoin(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (_, _) -> null)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause().getMessage().contains("resultSelector"));
    }

    @Test
    public void mainCompletionCompletesOpenWindows() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var windowRef = new AtomicReference<Streamable<Integer>>();

        var streamer = left.groupJoin(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, w) -> {
                    windowRef.set(w);
                    return l;
                }).stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);
        assertEquals(1, pull(streamer));

        right.awaitParked();
        right.emit(10);

        var ws = windowRef.get().stream(new CompositeDisposable());
        assertEquals(10, pull(ws));

        completeBoth(left, right);

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "outer should be completed");
        assertFalse(ws.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "open window should be completed");
    }

    @Test
    public void rightCompletionKeepsDownstreamPending() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var leftEnd = new ManualSource<Integer>();

        var windowRef = new AtomicReference<Streamable<Integer>>();

        var streamer = left.groupJoin(right, _ -> leftEnd, _ -> new NeverSource<Integer>(), (l, w) -> {
            windowRef.set(w);
            return l;
        }).stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);
        assertEquals(1, pull(streamer));

        var ws = windowRef.get().stream(new CompositeDisposable());
        var parkedOuter = streamer.next().toCompletableFuture();
        var parkedWindow = ws.next().toCompletableFuture();

        right.awaitParked();
        right.completeSource();

        assertFalse(parkedOuter.isDone(), "right completion alone must not complete the outer");
        assertFalse(parkedWindow.isDone(), "right completion alone must not close the window");

        leftEnd.awaitParked();
        leftEnd.emit(1);

        assertTrue(parkedWindow.isDone(), "window must complete on leftEnd");
        assertFalse(parkedWindow.get(5, TimeUnit.SECONDS), "window should be completed");
        assertFalse(parkedOuter.isDone(), "left source is still running");

        left.awaitParked();
        left.completeSource();

        assertFalse(parkedOuter.get(5, TimeUnit.SECONDS), "outer should be completed");
    }

    @Test
    public void leftCompletionKeepsDownstreamPendingWhileRightRunning() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var windowRef = new AtomicReference<Streamable<Integer>>();

        var streamer = left.groupJoin(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, w) -> {
                    windowRef.set(w);
                    return l;
                }).stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);
        assertEquals(1, pull(streamer));

        var ws = windowRef.get().stream(new CompositeDisposable());
        var parkedOuter = streamer.next().toCompletableFuture();

        left.awaitParked();
        left.completeSource();

        assertFalse(parkedOuter.isDone(), "left completion alone must not complete the outer");

        right.awaitParked();
        right.completeSource();

        assertFalse(parkedOuter.get(5, TimeUnit.SECONDS), "outer should be completed");
        assertFalse(ws.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "open window should be completed");
    }

    @Test
    public void queuedItemDeliveredBeforeCompletion() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.groupJoin(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, _) -> l)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);

        left.awaitParked();
        left.completeSource();
        right.awaitParked();
        right.completeSource();

        assertEquals(1, pull(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "outer should be completed");
    }

    @Test
    public void finishCancelsPumps() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.groupJoin(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, _) -> l)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);
        assertEquals(1, pull(streamer));

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertThrows(CancellationException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
    }

    @Test
    public void disposeCancelsPendingPull() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var cd = new CompositeDisposable();
        var streamer = left.groupJoin(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, _) -> l).stream(cd);

        var parked = streamer.next().toCompletableFuture();
        assertFalse(parked.isDone());

        cd.dispose();

        assertThrows(CancellationException.class, () -> parked.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void secondWindowStreamRejected() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var windowRef = new AtomicReference<Streamable<Integer>>();

        var streamer = left.groupJoin(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, w) -> {
                    windowRef.set(w);
                    return l;
                }).stream(new CompositeDisposable());

        left.awaitParked();
        left.emit(1);
        assertEquals(1, pull(streamer));

        var window = windowRef.get();
        var ws1 = window.stream(new CompositeDisposable());
        var ws2 = window.stream(new CompositeDisposable());

        assertNotSame(ws1, ws2);
        assertThrows(ExecutionException.class,
                () -> ws2.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
    }

    @Test
    public void emptyLeftCompletesWithNoItems() throws Exception {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();

        var streamer = left.groupJoin(right, _ -> new NeverSource<Integer>(),
                _ -> new NeverSource<Integer>(), (l, _) -> l)
        .stream(new CompositeDisposable());

        left.awaitParked();
        left.completeSource();
        right.awaitParked();
        right.completeSource();

        assertEquals(List.of(), pullAll(streamer));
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

    @Test
    public void finishFinishesInFlightClosers() throws Throwable {
        var left = new ManualSource<Integer>();
        var right = new ManualSource<Integer>();
        var closer = new GatedCloser(new CompletableFuture<>());

        var streamer = left.groupJoin(right, _ -> closer, _ -> new NeverSource<Integer>(),
                (l, _) -> l)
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
        var streamer = left.groupJoin(right, _ -> closer, _ -> new NeverSource<Integer>(),
                (l, _) -> l).stream(cd);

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
}
