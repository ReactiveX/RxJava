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
import io.reactivex.rxjava4.core.config.StandardConcurrentBufferedConfig;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableMergeArrayTest extends StreamableBaseTest {

    /**
     * A source whose pulls park on a stage the test completes manually, giving
     * deterministic interleaving of the pumps. A single instance supports one
     * parked pull at a time; disposing the cancellation the source was streamed
     * with unblocks the parked pull.
     */
    static final class ManualSource<T> implements Streamable<T> {

        final AtomicReference<CompletableFuture<Boolean>> pending = new AtomicReference<>();

        volatile T current;

        volatile boolean streamed;

        volatile ManualStreamer<T> streamer;

        @Override
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
            streamed = true;
            var s = new ManualStreamer<>(this);
            this.streamer = s;
            cancellation.add(s);
            return s;
        }

        boolean disposedOf() {
            var s = streamer;
            return s != null && s.disposed;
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
    public void mergeArrayRelaysFirstReady() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.mergeArray(source1, source2)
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

        // items relay in the order the source pulls completed (first-ready)
        assertEquals(List.of(10, 1, 2, 20), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void mergeArrayConfigBufferSizeBoundsBacklogPerSource() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.mergeArray(
                new StandardConcurrentBufferedConfig(ErrorMode.IMMEDIATE, Integer.MAX_VALUE, 2),
                source1, source2)
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.emit(2);

        // two un-pulled items owned by source1: its pump must stop pulling
        Thread.yield();
        assertFalse(source1.isParked(), "owner pump must park at the buffer cap");

        // the other source is unaffected by source1's cap and queues its item
        source2.awaitParked();
        source2.emit(10);

        // consuming one item releases the owner credit and resumes the pump
        assertEquals(1, pull(streamer));
        source1.awaitParked();

        source1.emit(3);
        Thread.yield();
        assertFalse(source1.isParked(), "owner pump parks again at the cap");

        // the non-owner source2 keeps pulling
        assertTrue(source2.isParked(), "other source must keep pulling");

        // pulling releases the credit again so the pump parks and can be completed
        assertEquals(2, pull(streamer));
        source1.awaitParked();
        source1.completeSource();
        source2.awaitParked();
        source2.completeSource();

        // 10 was queued before 3 (first-ready FIFO)
        assertEquals(List.of(10, 3), pullAll(streamer));
    }

    @Test
    public void mergeArrayConfigMaxConcurrencyLimitsActivation() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();
        var source3 = new ManualSource<Integer>();

        var streamer = Streamable.mergeArray(new StandardConcurrentBufferedConfig(false, 1),
                source1, source2, source3)
        .stream(new CompositeDisposable());

        // only the first source activates initially
        source1.awaitParked();
        Thread.yield();
        assertFalse(source2.streamed, "second source must not stream while the first is active");
        assertFalse(source3.streamed, "third source must not stream while the first is active");

        source1.emit(1);
        source1.awaitParked();
        source1.completeSource();

        // the next source activates once the first retires
        source2.awaitParked();
        assertFalse(source3.streamed, "third source must still not stream");

        source2.emit(2);
        source2.awaitParked();
        source2.completeSource();

        source3.awaitParked();
        source3.emit(3);
        source3.awaitParked();
        source3.completeSource();

        assertEquals(List.of(1, 2, 3), pullAll(streamer));
    }

    @Test
    public void mergeArrayEmptyCompletesImmediately() throws Exception {
        var streamer = Streamable.<Integer>mergeArray()
        .stream(new CompositeDisposable());

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void mergeArrayNullElementFailsAtStream() throws Exception {
        var source1 = new ManualSource<Integer>();

        var streamer = Streamable.<Integer>mergeArray(source1, null)
        .stream(new CompositeDisposable());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(NullPointerException.class, ex.getCause().getClass());
        assertEquals("The item at index 1 is null", ex.getCause().getMessage());
    }

    @Test
    public void mergeArraySourceFailureFailsDownstream() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.mergeArray(source1, source2)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.failSource(new TestException());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
        assertTrue(source1.disposedOf(), "other source must be disposed on immediate failure");
    }

    @Test
    public void mergeArrayNullAssemblyParametersRejected() {
        assertThrows(NullPointerException.class,
                () -> Streamable.<Integer>mergeArray((Streamable<Integer>[]) null));
        assertThrows(NullPointerException.class,
                () -> Streamable.mergeArray(null, (Streamable<Integer>[]) null));
        assertThrows(NullPointerException.class,
                () -> Streamable.mergeArray(new StandardConcurrentBufferedConfig(false, 1),
                        (Streamable<Integer>[]) null));
        assertThrows(NullPointerException.class,
                () -> Streamable.<Integer>mergeArray((StandardConcurrentBufferedConfig) null,
                        Streamable.just(1)));
    }
}
