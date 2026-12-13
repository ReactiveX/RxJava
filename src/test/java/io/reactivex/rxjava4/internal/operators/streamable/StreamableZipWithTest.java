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

public class StreamableZipWithTest extends StreamableBaseTest {

    /**
     * A source whose pulls park on a stage the test completes manually, giving
     * deterministic interleaving of the pumps. A single instance supports one
     * parked pull at a time; disposing the cancellation the source was streamed
     * with unblocks the parked pull.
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
    public void twoSourcesZipRowsInOrder() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.zip(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.emit(2);

        source2.awaitParked();
        source2.emit(10);
        source2.awaitParked();
        source2.emit(20);

        source1.awaitParked();
        source1.completeSource();
        source2.awaitParked();
        source2.completeSource();

        assertEquals(List.of("1-10", "2-20"), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void iterableSourcesWithObjectArrayZipper() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.zip(List.<Streamable<Integer>>of(source1, source2),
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

        var streamer = Streamable.zip(List.<Streamable<Integer>>of(source1, source2),
                (Object[] a) -> (Integer) a[0] + "-" + (Integer) a[1],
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
    public void shorterSourceCompletesAndDiscardsStagedItems() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.zip(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.emit(2);

        source2.awaitParked();
        source2.completeSource();

        assertEquals(List.of("1-10"), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS),
                "should be completed with the staged items of the longer source discarded");
    }

    @Test
    public void completionDeliveredToParkedWaiter() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.zip(source1, source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        var parked = streamer.next().toCompletableFuture();
        assertFalse(parked.isDone());

        source1.awaitParked();
        source1.completeSource();
        source2.awaitParked();
        source2.completeSource();

        assertFalse(parked.get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void bufferSizeBoundsPerSourceStaging() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.zip(source1, source2, (a, b) -> a + "-" + b,
                new StandardBufferedConfig(2))
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source2.awaitParked();

        // stage the first two items, then the pump must park at the buffer cap
        source2.emit(10);
        source2.awaitParked();
        source2.emit(11);
        Thread.yield();
        assertFalse(source2.isParked(), "pump must be parked at the buffer cap");

        // consuming one item re-kicks the pump which parks again
        source1.emit(1);
        assertEquals("1-10", pull(streamer));
        assertTrue(source2.isParked(), "pump must resume after the buffer drained one item");

        source2.emit(12);

        source1.awaitParked();
        source1.emit(2);
        source1.awaitParked();
        source1.completeSource();

        // the row consumes one item from the buffer, re-kicking the source2 pump
        assertEquals("2-11", pull(streamer));
        source2.awaitParked();
        source2.completeSource();

        // source1 is done and its buffer is empty: the zip terminated above,
        // discarding the still staged source2 item
        assertEquals(List.of(), pullAll(streamer));
    }

    @Test
    public void immediateErrorFailsWithoutDemand() throws Exception {
        var source1 = new ManualSource<Integer>();

        var streamer = Streamable.zip(source1, Streamable.<Integer>error(new TestException()),
                (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void delayErrorsKeepZippingStagedItemsThenRelayError() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.zip(source1, source2, (a, b) -> a + "-" + b,
                StandardBufferedConfig.DELAY_ERRORS)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);
        source2.awaitParked();
        source2.emit(20);

        source2.awaitParked();
        source2.failSource(new TestException());

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.emit(2);

        assertEquals("1-10", pull(streamer));
        assertEquals("2-20", pull(streamer));

        source1.awaitParked();
        source1.completeSource();

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void zipperThrowFailsDownstream() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.zip(source1, source2, (a, b) -> {
            throw new IllegalStateException("zipper");
        })
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source1.emit(1);
        source2.awaitParked();
        source2.emit(10);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof IllegalStateException);
    }

    @Test
    public void nullZipperResultFailsDownstream() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.zip(source1, source2, (a, b) -> null)
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source1.emit(1);
        source2.awaitParked();
        source2.emit(10);

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof NullPointerException);
    }

    @Test
    public void nullSourceInIterableFailsAtStream() throws Exception {
        var list = new ArrayList<Streamable<Integer>>();
        list.add(new ManualSource<Integer>());
        list.add(null);

        var streamer = Streamable.zip(list, (Object[] a) -> a[0])
        .stream(new CompositeDisposable());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof NullPointerException);
    }

    @Test
    public void emptySourcesCompleteImmediately() throws Exception {
        var streamer = Streamable.zip(List.<Streamable<Integer>>of(), (Object[] a) -> a)
        .stream(new CompositeDisposable());

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void finishUnblocksWaiter() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.zip(source1, source2, (a, b) -> a + "-" + b)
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
        var streamer = Streamable.zip(source1, source2, (a, b) -> a + "-" + b).stream(cd);

        var parked = streamer.next().toCompletableFuture();
        assertFalse(parked.isDone());

        cd.dispose();

        assertThrows(CancellationException.class, () -> parked.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void arity3ZipsThreeSources() throws Exception {
        var s1 = Streamable.fromIterable(List.of(1, 2));
        var s2 = Streamable.fromIterable(List.of(10, 20));
        var s3 = Streamable.fromIterable(List.of(100, 200));

        var streamer = Streamable.zip(s1, s2, s3, (a, b, c) -> a + "-" + b + "-" + c)
        .stream(new CompositeDisposable());

        assertEquals(List.of("1-10-100", "2-20-200"), pullAll(streamer));
    }

    @Test
    public void arity4ZipsFourSources() throws Exception {
        var streamer = Streamable.zip(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.fromIterable(List.of(10, 20)),
                Streamable.fromIterable(List.of(100, 200)),
                Streamable.fromIterable(List.of(1000, 2000)),
                (a, b, c, d) -> a + b + c + d)
        .stream(new CompositeDisposable());

        assertEquals(List.of(1111, 2222), pullAll(streamer));
    }

    @Test
    public void arity5ZipsFiveSources() throws Exception {
        var streamer = Streamable.zip(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.fromIterable(List.of(10, 20)),
                Streamable.fromIterable(List.of(100, 200)),
                Streamable.fromIterable(List.of(1000, 2000)),
                Streamable.fromIterable(List.of(10000, 20000)),
                (a, b, c, d, e) -> a + b + c + d + e)
        .stream(new CompositeDisposable());

        assertEquals(List.of(11111, 22222), pullAll(streamer));
    }

    @Test
    public void arity6ZipsSixSources() throws Exception {
        var streamer = Streamable.zip(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.fromIterable(List.of(10, 20)),
                Streamable.fromIterable(List.of(100, 200)),
                Streamable.fromIterable(List.of(1000, 2000)),
                Streamable.fromIterable(List.of(10000, 20000)),
                Streamable.fromIterable(List.of(100000, 200000)),
                (a, b, c, d, e, f) -> a + b + c + d + e + f)
        .stream(new CompositeDisposable());

        assertEquals(List.of(111111, 222222), pullAll(streamer));
    }

    @Test
    public void arity7ZipsSevenSources() throws Exception {
        var streamer = Streamable.zip(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.fromIterable(List.of(10, 20)),
                Streamable.fromIterable(List.of(100, 200)),
                Streamable.fromIterable(List.of(1000, 2000)),
                Streamable.fromIterable(List.of(10000, 20000)),
                Streamable.fromIterable(List.of(100000, 200000)),
                Streamable.fromIterable(List.of(1000000, 2000000)),
                (a, b, c, d, e, f, g) -> a + b + c + d + e + f + g)
        .stream(new CompositeDisposable());

        assertEquals(List.of(1111111, 2222222), pullAll(streamer));
    }

    @Test
    public void arity8ZipsEightSources() throws Exception {
        var streamer = Streamable.zip(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.fromIterable(List.of(10, 20)),
                Streamable.fromIterable(List.of(100, 200)),
                Streamable.fromIterable(List.of(1000, 2000)),
                Streamable.fromIterable(List.of(10000, 20000)),
                Streamable.fromIterable(List.of(100000, 200000)),
                Streamable.fromIterable(List.of(1000000, 2000000)),
                Streamable.fromIterable(List.of(10000000, 20000000)),
                (a, b, c, d, e, f, g, h) -> a + b + c + d + e + f + g + h)
        .stream(new CompositeDisposable());

        assertEquals(List.of(11111111, 22222222), pullAll(streamer));
    }

    @Test
    public void arity9ZipsNineSources() throws Exception {
        var streamer = Streamable.zip(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.fromIterable(List.of(10, 20)),
                Streamable.fromIterable(List.of(100, 200)),
                Streamable.fromIterable(List.of(1000, 2000)),
                Streamable.fromIterable(List.of(10000, 20000)),
                Streamable.fromIterable(List.of(100000, 200000)),
                Streamable.fromIterable(List.of(1000000, 2000000)),
                Streamable.fromIterable(List.of(10000000, 20000000)),
                Streamable.fromIterable(List.of(100000000, 200000000)),
                (a, b, c, d, e, f, g, h, i) -> a + b + c + d + e + f + g + h + i)
        .stream(new CompositeDisposable());

        assertEquals(List.of(111111111, 222222222), pullAll(streamer));
    }

    @Test
    public void twoSourceConfigOverloadZipsWithConfig() throws Exception {
        var s1 = Streamable.fromIterable(List.of(1, 2));
        var s2 = Streamable.fromIterable(List.of(10, 20));

        var streamer = Streamable.zip(s1, s2, (a, b) -> a + "-" + b,
                StandardBufferedConfig.DELAY_ERRORS)
        .stream(new CompositeDisposable());

        assertEquals(List.of("1-10", "2-20"), pullAll(streamer));
    }
}
