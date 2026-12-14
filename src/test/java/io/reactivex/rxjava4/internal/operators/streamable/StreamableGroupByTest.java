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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.*;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardConcurrentConfig;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.*;
import io.reactivex.rxjava4.processors.PublishProcessor;

public class StreamableGroupByTest extends StreamableBaseTest {

    @Test
    public void normal() throws Throwable {
        Streamable.range(1, 5)
        .groupBy(v -> v)
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void empty() throws Throwable {
        Streamable.empty()
        .groupBy(v -> v)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void oneGroup() throws Throwable {
        Streamable.range(1, 5)
        .groupBy(_ -> 1)
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void crash() throws Throwable {
        Streamable.error(new TestException())
        .groupBy(v -> v)
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void oneGroupDebug() throws Throwable {
        withCachedExecutor(exec -> {
            Streamable.range(1, 5)
            .groupBy(_ -> 1)
            .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertResult(1, 2, 3, 4, 5);
        });
    }

    @Test
    public void crashDebug() throws Throwable {
        withCachedExecutor(exec -> {
            Streamable.error(new TestException())
            .groupBy(v -> v)
            .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertFailure(TestException.class);
        });
    }

    @Test
    public void nullKey() {
        var groups = new ArrayList<GroupedStreamable<Integer, Integer>>();
        Streamable.just(1, 2)
        .groupBy(v -> v == 1 ? 1 : null)
        .map(g -> {
            groups.add(g);
            return g;
        })
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(2, groups.size());
        assertEquals(1, groups.get(0).getKey());
        assertNull(groups.get(1).getKey());
    }

    @Test
    public void nullKeyDispose() throws Exception {
        var source = new ManualSource<Integer>();
        var cancel = new CompositeDisposable();
        var main = source.groupBy((Integer v) -> v == 1 ? 1 : null).stream(cancel);

        source.awaitParked();
        source.emit(1);
        var group1 = pull(main);
        assertEquals(1, group1.getKey());
        assertEquals(1, pull(stream(group1)));

        source.awaitParked();
        source.emit(2);
        var group2 = pull(main);
        assertNull(group2.getKey());
        assertEquals(2, pull(stream(group2)));

        source.completeSource();
        assertFalse(awaitResult(main.next().toCompletableFuture()));
        awaitDone(main.finish().toCompletableFuture());

        ((Disposable)group1).dispose();
        ((Disposable)group2).dispose();
        assertTrue(((Disposable)group1).isDisposed());
        assertTrue(((Disposable)group2).isDisposed());

        cancel.dispose();
    }

    @Test
    public void mod2() throws Throwable {
        Streamable.range(1, 5)
        .groupBy(v -> v % 2)
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void mapperCrash() throws Throwable {
        Streamable.error(new TestException())
        .groupBy(_ -> { throw new TestException(); })
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void mapperCrash2() throws Throwable {
        Streamable.range(1, 5)
        .groupBy(v -> {
            if (v == 1) {
                return 1;
            }
            throw new TestException();
        })
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(CompositeException.class, 1);
    }

    @Test
    public void tombstone() {
        StreamableGroupBy.TombstoneGroup.INSTANCE
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(CancellationException.class);
    }

    @Test
    public void tombstone2() {
        assertSame(Streamer.NEXT_TRUE, StreamableGroupBy.TombstoneGroup.INSTANCE.next(true), "send");
        assertSame(Streamer.FINISHED, StreamableGroupBy.TombstoneGroup.INSTANCE.finish(null), "terminate");
    }

    @Test
    public void innerMultiTest() {
        var ts = Streamable.just(1)
        .groupBy(v -> v)
        .map(g -> List.of(g.test(), g.test()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        var ts1 = ts.values().get(0).get(0)
        .withTag("1")
        .awaitDone(5, TimeUnit.SECONDS);

        var ts2 = ts.values().get(0).get(1)
        .withTag("2")
        .awaitDone(5, TimeUnit.SECONDS);

        if (ts1.errors().isEmpty() && !ts2.errors().isEmpty()) {
            ts1.assertResult(1);
            ts2.assertFailure(IllegalStateException.class);
        } else
        if (!ts1.errors().isEmpty() && ts2.errors().isEmpty()) {
            ts2.assertResult(1);
            ts1.assertFailure(IllegalStateException.class);
        } else {
            fail("Wrong failure state. " + ts1.toString() + " | " + ts2.toString());
        }
    }

    @Test
    public void innerMultiTestDebug() throws Throwable {
        withCachedExecutor(exec -> {
            var ts = Streamable.just(1)
            .groupBy(v -> v)
            .map(g -> List.of(g.test(exec), g.test(exec)))
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS);

            var ts1 = ts.values().get(0).get(0)
            .withTag("1")
            .awaitDone(5, TimeUnit.SECONDS);

            var ts2 = ts.values().get(0).get(1)
            .withTag("2")
            .awaitDone(5, TimeUnit.SECONDS);

            if (ts1.errors().isEmpty() && !ts2.errors().isEmpty()) {
                ts1.assertResult(1);
                ts2.assertFailure(IllegalStateException.class);
            } else
            if (!ts1.errors().isEmpty() && ts2.errors().isEmpty()) {
                ts2.assertResult(1);
                ts1.assertFailure(IllegalStateException.class);
            } else {
                fail("Wrong failure state. " + ts1.toString() + " | " + ts2.toString());
            }
        });
    }

    @Test
    public void upstreamErrorWithOneGroup() {
        Streamable.range(1, 2)
        .map(v -> {
            if (v == 2) {
                throw new TestException();
            }
            return v;
        })
        .groupBy(v -> v)
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(CompositeException.class, 1)
        ;
    }

    @Test
    @Disabled("TimeoutException(\"gr.get\"), not sure why sometimes it doesn't emit that first group")
    public void groupDisposeTest() throws Throwable {
        withCachedExecutor(exec -> {
            var pp = PublishProcessor.<Integer>create();
            var gr = new AtomicReference<GroupedStreamable<Integer, Integer>>();

            var ts = pp.toStreamable(exec)
            .groupBy(v -> v)
            .map(g -> {
                gr.lazySet(g);
                return g.test(exec);
            })
            .test(exec);

            ts.awaitOnSubscribe(1, TimeUnit.SECONDS);

            int n = 1000;
            while (!pp.hasSubscribers()) {
                Thread.sleep(1);
                if (n-- < 0) {
                    throw new TimeoutException("hasSubscribers");
                }
            }

            pp.onNext(1);

            n = 1000;
            while (gr.get() == null) {
                Thread.sleep(1);
                if (n-- < 0) {
                    throw new TimeoutException("gr.get"); // FIXME why sometimes we get here bc gr.set never runs?
                }
            }

            assertFalse(((Disposable)gr.get()).isDisposed(), "Group already disposed?");

            pp.onComplete();

            ts.awaitDone(5, TimeUnit.SECONDS)
            .assertValueCount(1);

            assertTrue(((Disposable)gr.get()).isDisposed(), "Group not disposed");
        });
    }

    @Test
    public void finishFails() {
        StreamableFailingFinish.MAIN_COMPLETES
        .groupBy(v -> v)
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void finishFailsDebug() throws Throwable {
        withCachedExecutor(exec -> {
            StreamableFailingFinish.MAIN_COMPLETES
            .groupBy(v -> v)
            .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertFailure(TestException.class);
        });
    }

    @Test
    public void finishFails2Debug() throws Throwable {
        withCachedExecutor(exec -> {
            StreamableFailingFinish.MAIN_COMPLETES
            .groupBy(v -> v)
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertFailure(TestException.class);
        });
    }

    @Test
    public void abandonUnstreamedGroupOnFinish() throws Exception {
        var source = new ManualSource<Integer>();
        var cancel = new CompositeDisposable();
        var main = source.groupBy(v -> v).stream(cancel);

        source.awaitParked();
        source.emit(1);
        var group1 = pull(main);
        assertEquals(1, group1.getKey());
        assertEquals(1, pull(stream(group1)));

        source.awaitParked();
        source.emit(2);
        var group2 = pull(main);
        assertEquals(2, group2.getKey());

        // a disposed group stays in the map as a tombstone and is left alone
        ((Disposable)group1).dispose();

        awaitDone(main.finish().toCompletableFuture());
        assertTrue(source.finished, "upstream not finished");

        // the abandoned group completes immediately instead of parking the first pull forever;
        // its parked item was dropped
        var s2 = stream(group2);
        assertFalse(awaitResult(s2.next().toCompletableFuture()));
        assertTrue(((Disposable)group2).isDisposed(), "abandoned group not detached");

        cancel.dispose();
    }

    @Test
    public void abandonNullKeyGroup() throws Exception {
        var source = new ManualSource<Integer>();
        var cancel = new CompositeDisposable();
        var parent = new StreamableGroupBy.GroupByStreamer<Integer, Integer>(source.stream(cancel), v -> v);
        var group = new StreamableGroupBy.AsyncGroup<Integer, Integer>(null, parent);
        parent.groups.put(StreamableGroupBy.GroupByStreamer.NULL_KEY, group);

        assertFalse(((Disposable)group).isDisposed());

        assertTrue(group.abandon());
        assertTrue(((Disposable)group).isDisposed(), "abandoned group not detached");
        assertFalse(awaitResult(group.next().toCompletableFuture()));

        // abandoning an already abandoned group is a harmless no-op
        assertTrue(group.abandon());

        cancel.dispose();
    }

    @Test
    public void streamedGroupNotAbandoned() throws Exception {
        var source = new ManualSource<Integer>();
        var cancel = new CompositeDisposable();
        var main = source.groupBy(v -> v).stream(cancel);

        source.awaitParked();
        source.emit(1);
        var group1 = pull(main);
        assertEquals(1, group1.getKey());

        var s = stream(group1);

        // the streamed group is left alone by the main finish and its parked item survives
        awaitDone(main.finish().toCompletableFuture());
        assertTrue(source.finished, "upstream not finished");
        assertFalse(((Disposable)group1).isDisposed(), "streamed group abandoned");
        assertEquals(1, pull(s));

        cancel.dispose();
    }

    /**
     * A source whose pulls park on a stage the test completes manually, giving
     * deterministic interleaving of the pump. The stages are completed on the test
     * thread, so the main pump runs inline and its state is settled when an
     * emission call returns.
     */
    static final class ManualSource<T> implements Streamable<T> {

        final AtomicReference<CompletableFuture<Boolean>> pending = new AtomicReference<>();

        final AtomicInteger pulls = new AtomicInteger();

        volatile T current;

        volatile boolean streamed;

        volatile boolean finished;

        @Override
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
            streamed = true;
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

    static final class ManualStreamer<T> implements Streamer<T>, Disposable {

        final ManualSource<T> parent;

        ManualStreamer(ManualSource<T> parent) {
            this.parent = parent;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            parent.pulls.incrementAndGet();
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
            parent.finished = true;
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
            unblock();
        }

        @Override
        public boolean isDisposed() {
            return parent.finished;
        }
    }

    static <T> T pull(Streamer<T> streamer) throws Exception {
        var b = streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(b, "expected an item but got completion");
        return streamer.current();
    }

    static <K, V> Streamer<V> stream(GroupedStreamable<K, V> group) {
        return group.stream(new CompositeDisposable());
    }

    /// Awaits a stage of a [#next()] call: {@code true} when an item is available.
    static Boolean awaitResult(CompletableFuture<?> cf) throws Exception {
        return (Boolean)cf.get(5, TimeUnit.SECONDS);
    }

    static void awaitDone(CompletableFuture<?> cf) throws Exception {
        awaitResult(cf);
    }
}
