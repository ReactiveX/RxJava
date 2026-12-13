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

public class StreamableZipVariantsTest extends StreamableBaseTest {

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
    public void zipArrayZipsArraySourcesWithConfig() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.zipArray(new Streamable<?>[] { source1, source2 },
                (Object[] a) -> (Integer) a[0] + "-" + (Integer) a[1] + "|" + a.length,
                StandardBufferedConfig.DEFAULT)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);

        source1.awaitParked();
        source1.emit(1);

        source1.awaitParked();
        source1.completeSource();
        source2.awaitParked();
        source2.completeSource();

        assertEquals(List.of("1-10|2"), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void zipArrayConfigBoundsStagingAndDiscardsLeftovers() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = Streamable.zipArray(new Streamable<?>[] { source1, source2 },
                (Object[] a) -> (Integer) a[0] + "-" + (Integer) a[1],
                new StandardBufferedConfig(1))
        .stream(new CompositeDisposable());

        // one staged item fills the per-source buffer completely: the pump stops pulling
        source2.awaitParked();
        source2.emit(10);
        Thread.yield();
        assertFalse(source2.isParked(), "pump must park at the buffer cap");

        source1.awaitParked();
        source1.emit(1);

        assertEquals("1-10", pull(streamer));
        source2.awaitParked();
        source2.emit(11);
        Thread.yield();
        assertFalse(source2.isParked(), "pump parks again at the cap");

        // source1 done and empty terminates the zip, discarding the staged 11
        source1.awaitParked();
        source1.completeSource();

        assertEquals(List.of(), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void zipArrayNullElementFailsAtStream() {
        var source1 = new ManualSource<Integer>();

        var streamer = Streamable.zipArray(new Streamable<?>[] { source1, null },
                (Object[] a) -> a[0], StandardBufferedConfig.DEFAULT)
        .stream(new CompositeDisposable());

        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof NullPointerException);
    }

    @Test
    public void zipArrayNullParamsRejectedAtAssembly() {
        var source1 = new ManualSource<Integer>();

        assertThrows(NullPointerException.class, () -> Streamable.zipArray(null, (Object[] a) -> a, StandardBufferedConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.zipArray(new Streamable<?>[] { source1 }, null, StandardBufferedConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.zipArray(new Streamable<?>[] { source1 }, (Object[] a) -> a, null));
    }

    @Test
    public void zipWithIterableZipsPairs() throws Exception {
        var source1 = new ManualSource<Integer>();

        var streamer = source1.zipWith(List.of(10, 20), (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source1.emit(1);

        assertEquals("1-10", pull(streamer));
        source1.awaitParked();
        source1.emit(2);

        assertEquals("2-20", pull(streamer));

        source1.awaitParked();
        source1.completeSource();

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void zipWithStreamableZipsPairs() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = source1.zipWith(source2, (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);

        source1.awaitParked();
        source1.emit(1);

        source1.awaitParked();
        source1.completeSource();
        source2.awaitParked();
        source2.completeSource();

        assertEquals(List.of("1-10"), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void zipWithStreamableWithConfigDelaysErrors() throws Exception {
        var source1 = new ManualSource<Integer>();
        var source2 = new ManualSource<Integer>();

        var streamer = source1.zipWith(source2, (a, b) -> a + "-" + b, StandardBufferedConfig.DELAY_ERRORS)
        .stream(new CompositeDisposable());

        source2.awaitParked();
        source2.emit(10);
        source2.awaitParked();
        source2.failSource(new TestException());

        source1.awaitParked();
        source1.emit(1);

        // the failing source's staged item still zips while the error is held
        assertEquals("1-10", pull(streamer));

        // the failing source is done and drained: the next pull relays the held error
        var ex = assertThrows(ExecutionException.class,
                () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);
    }

    @Test
    public void zipWithEmptyOtherCompletes() throws Exception {
        var source1 = new ManualSource<Integer>();

        var streamer = source1.zipWith(List.<Integer>of(), (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }

    @Test
    public void zipWithNullParamsRejectedAtAssembly() {
        var source1 = new ManualSource<Integer>();

        assertThrows(NullPointerException.class, () -> source1.zipWith((Iterable<Integer>) null, (a, b) -> a));
        assertThrows(NullPointerException.class, () -> source1.zipWith(List.of(1), null));
        assertThrows(NullPointerException.class, () -> source1.zipWith((Streamable<Integer>) null, (a, b) -> a));
        assertThrows(NullPointerException.class, () -> source1.zipWith(null, (a, b) -> a, StandardBufferedConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> source1.zipWith(Streamable.just(1), (a, b) -> a, null));
        assertThrows(NullPointerException.class, () -> source1.zipWith((Streamable<Integer>) null, (a, b) -> a, StandardBufferedConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> source1.zipWith(Streamable.<Integer>never(), null, StandardBufferedConfig.DEFAULT));
    }

    @Test
    public void zipWithShorterOtherDiscardsStagedItems() throws Exception {
        var source1 = new ManualSource<Integer>();

        var streamer = source1.zipWith(Streamable.fromIterable(List.of(10)), (a, b) -> a + "-" + b)
        .stream(new CompositeDisposable());

        source1.awaitParked();
        source1.emit(1);
        source1.awaitParked();
        source1.emit(2);

        // the other source completed and ran out: the zip terminates,
        // discarding the still staged 2
        assertEquals(List.of("1-10"), pullAll(streamer));
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "should be completed");
    }
}
