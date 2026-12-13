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
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableMergeWithTest extends StreamableBaseTest {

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
    public void mergeWithRelaysFirstReady() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = source1.mergeWith(source2)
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
    public void mergeWithSingleRelaysValue() throws Exception {
        var source1 = new ManualSource<Integer>();

        var streamer = source1.mergeWith(Single.just(10))
        .stream(new CompositeDisposable());

        // the single's success value is queued while the manual source is parked
        source1.awaitParked();

        source1.emit(1);
        source1.awaitParked();
        source1.completeSource();

        assertEquals(List.of(10, 1), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void mergeWithMaybeValueRelays() throws Exception {
        var source1 = new ManualSource<Integer>();

        var streamer = source1.mergeWith(Maybe.just(10))
        .stream(new CompositeDisposable());

        // the maybe's success value is queued while the manual source is parked
        source1.awaitParked();

        source1.emit(1);
        source1.awaitParked();
        source1.completeSource();

        assertEquals(List.of(10, 1), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void mergeWithMaybeEmptyCompletesAfterBoth() throws Exception {
        var source1 = new ManualSource<Integer>();

        var streamer = source1.mergeWith(Maybe.<Integer>empty())
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.completeSource();

        assertEquals(List.of(1), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS),
                "should be completed once both sources completed");
    }

    @Test
    public void mergeWithCompletableRelaysItemsThenCompletes() throws Exception {
        var source1 = new ManualSource<Integer>();

        var streamer = source1.mergeWith(Completable.complete())
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.emit(2);
        source1.awaitParked();
        source1.completeSource();

        assertEquals(List.of(1, 2), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS),
                "should be completed once both sources completed");
    }

    @Test
    public void mergeWithCompletableWaitsForOtherCompletion() throws Exception {
        var source1 = new ManualSource<Integer>();
        var cancellation = new CompositeDisposable();

        var streamer = source1.mergeWith(Completable.never())
        .stream(cancellation);

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.completeSource();

        assertEquals(1, pull(streamer));

        // the merge must not complete while the never-completing other source runs
        var parked = streamer.next().toCompletableFuture();
        assertThrows(TimeoutException.class, () -> parked.get(200, TimeUnit.MILLISECONDS),
                "completion must wait for the other source");

        cancellation.dispose();
        assertThrows(CancellationException.class, () -> parked.get(5, TimeUnit.SECONDS));
    }

    @Test
    public void mergeWithSourceFailureFailsDownstream() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = source1.mergeWith(source2)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.failSource(new TestException());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
        assertTrue(source1.disposedOf(), "other source must be disposed on immediate failure");
    }

    @Test
    public void mergeWithNullOtherRejected() {
        var source = Streamable.<Integer>empty();

        assertThrows(NullPointerException.class, () -> source.mergeWith((Streamable<Integer>) null));
        assertThrows(NullPointerException.class, () -> source.mergeWith((SingleSource<Integer>) null));
        assertThrows(NullPointerException.class, () -> source.mergeWith((MaybeSource<Integer>) null));
        assertThrows(NullPointerException.class, () -> source.mergeWith((CompletableSource) null));
    }
}
