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

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.exceptions.UndeliverableException;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

public class StreamableCacheTest extends StreamableBaseTest {

    @Test
    public void cacheLazyAndStreamsSourceOnce() {
        var source = new CountingSource(1, 2, 3);

        var cached = source.cache();

        assertEquals(0, source.realizations.get(), "The source was streamed before a consumer realized the sequence");

        cached.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        cached.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        cached.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        assertEquals(1, source.realizations.get(), "The source was streamed more than once");
        assertEquals(1, source.finishes.get(), "The source was not finished once it terminated");
    }

    @Test
    public void cacheKeepsSessionWhenConsumerLeavesEarly() throws Exception {
        var source = new CountingSource(1, 2, 3, 4, 5);

        var cached = source.cache();

        var first = cached.stream(new CompositeDisposable());

        assertTrue(first.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(1, first.current().intValue());
        assertTrue(first.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(2, first.current().intValue());

        // the first consumer leaves long before the source terminates
        first.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(0, source.finishes.get(), "A consumer leaving must not finish the source");

        var second = cached.stream(new CompositeDisposable());

        // 1 and 2 come from the recording, the source is resumed for the rest
        assertEquals(List.of(1, 2, 3, 4, 5), pullAll(second));
        second.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(1, source.realizations.get(), "A consumer leaving must not re-run the source");
        assertEquals(1, source.finishes.get());
    }

    @Test
    public void cacheLateConsumerAfterCompletion() throws Exception {
        var source = new ManualSource<Integer>();

        var cached = source.cache();

        var first = cached.stream(new CompositeDisposable());

        var f1 = first.next().toCompletableFuture();
        source.emit(1);
        assertTrue(f1.get(5, TimeUnit.SECONDS));

        var f2 = first.next().toCompletableFuture();
        source.emit(2);
        assertTrue(f2.get(5, TimeUnit.SECONDS));

        var f3 = first.next().toCompletableFuture();
        source.completeSource();
        assertFalse(f3.get(5, TimeUnit.SECONDS), "The first consumer did not complete");

        first.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        int pulls = source.pulls.get();

        var second = cached.stream(new CompositeDisposable());

        assertEquals(List.of(1, 2), pullAll(second));
        second.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(pulls, source.pulls.get(), "A terminated recording was replayed by pulling the source again");
        assertEquals(1, source.realizations.get());
    }

    @Test
    public void cachePullsSourceOnlyWhileConsumerWaits() throws Exception {
        var source = new ManualSource<Integer>();

        var cached = source.cache();

        var first = cached.stream(new CompositeDisposable());

        var f1 = first.next().toCompletableFuture();
        assertTrue(source.isParked(), "The source was not pulled for the waiting consumer");

        source.emit(1);
        assertTrue(f1.get(5, TimeUnit.SECONDS));
        assertEquals(1, first.current().intValue());

        // no consumer pull is pending: the source is not pulled any further
        assertFalse(source.isParked(), "The source was pulled without a consumer waiting for an event");

        first.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        var second = cached.stream(new CompositeDisposable());

        // the recorded item is served without touching the source
        var f2 = second.next().toCompletableFuture();
        assertTrue(f2.get(5, TimeUnit.SECONDS));
        assertEquals(1, second.current().intValue());
        assertFalse(source.isParked());

        // the next pull resumes the streaming of the source where it was left
        var f3 = second.next().toCompletableFuture();
        assertTrue(source.isParked(), "The source was not resumed for the waiting consumer");

        source.emit(2);
        assertTrue(f3.get(5, TimeUnit.SECONDS));
        assertEquals(2, second.current().intValue());

        second.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(1, source.realizations.get());
    }

    @Test
    public void cacheOneUpstreamPullServesAllWaitingConsumers() throws Exception {
        var source = new ManualSource<Integer>();

        var cached = source.cache();

        var s1 = cached.stream(new CompositeDisposable());
        var s2 = cached.stream(new CompositeDisposable());

        var f1 = s1.next().toCompletableFuture();
        var f2 = s2.next().toCompletableFuture();

        assertEquals(1, source.pulls.get(), "The source was pulled more than once for the same item");

        source.emit(1);

        assertTrue(f1.get(5, TimeUnit.SECONDS), "s1 did not get an item");
        assertTrue(f2.get(5, TimeUnit.SECONDS), "s2 did not get an item");
        assertEquals(1, s1.current().intValue());
        assertEquals(1, s2.current().intValue());

        var f1b = s1.next().toCompletableFuture();
        var f2b = s2.next().toCompletableFuture();

        source.completeSource();

        assertFalse(f1b.get(5, TimeUnit.SECONDS), "s1 did not complete");
        assertFalse(f2b.get(5, TimeUnit.SECONDS), "s2 did not complete");

        s1.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        s2.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(2, source.pulls.get(), "The source was pulled a wrong number of times");
    }

    @Test
    public void cacheConsumerCancellationFailsItsParkedPullOnly() throws Exception {
        var source = new ManualSource<Integer>();

        var cached = source.cache();

        var cs1 = new CompositeDisposable();
        var s1 = cached.stream(cs1);
        var s2 = cached.stream(new CompositeDisposable());

        var f1 = s1.next().toCompletableFuture();
        var f2 = s2.next().toCompletableFuture();

        cs1.dispose();

        assertThrows(CancellationException.class, () -> f1.get(5, TimeUnit.SECONDS));

        // the other consumer is served as if nothing happened
        source.emit(1);

        assertTrue(f2.get(5, TimeUnit.SECONDS), "s2 did not get an item");
        assertEquals(1, s2.current().intValue());

        s2.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(0, source.finishes.get(), "A cancelled consumer must not finish the source");
    }

    @Test
    public void cacheReplaysFailure() throws Exception {
        var source = new ManualSource<Integer>();

        var cached = source.cache();

        var first = cached.stream(new CompositeDisposable());

        var f1 = first.next().toCompletableFuture();
        source.emit(1);
        assertTrue(f1.get(5, TimeUnit.SECONDS));

        var f2 = first.next().toCompletableFuture();
        source.failSource(new TestException());

        var ex = assertThrows(ExecutionException.class, () -> f2.get(5, TimeUnit.SECONDS));
        assertInstanceOf(TestException.class, ex.getCause());

        first.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        var second = cached.stream(new CompositeDisposable());

        // the late consumer gets the recorded item and then the recorded failure
        assertTrue(second.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(1, second.current().intValue());

        var ex2 = assertThrows(ExecutionException.class, () -> second.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertInstanceOf(TestException.class, ex2.getCause());

        second.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(2, source.pulls.get(), "A terminated recording was replayed by pulling the source again");
        assertEquals(1, source.finishes.get());
    }

    @Test
    public void cacheEmptyCompletesLateConsumers() {
        var cached = Streamable.<Integer>empty().cache();

        cached.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();

        cached.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void cacheUpstreamErrorUnwrappedForConsumers() throws Exception {
        var source = new ManualSource<Integer>();

        var cached = source.cache();

        var s = cached.stream(new CompositeDisposable());

        var f = s.next().toCompletableFuture();
        source.failSource(new CompletionException(new TestException()));

        var ex = assertThrows(ExecutionException.class, () -> f.get(5, TimeUnit.SECONDS));
        assertTrue(ExceptionHelper.unwrap(ex.getCause()) instanceof TestException, "Wrong exception: " + ex.getCause());

        s.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void cacheUpstreamNullValueFails() {
        var cached = new NullValueSource().cache();

        cached.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);

        cached.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void cacheUpstreamFinishFailureReported() throws Exception {
        var source = new ManualSource<Integer>();
        source.failFinish = true;

        var cached = source.cache();

        var s = cached.stream(new CompositeDisposable());

        var f = s.next().toCompletableFuture();
        source.completeSource();

        // the failure of the source's finish is not the consumer's: it goes to the global error handler
        assertFalse(f.get(5, TimeUnit.SECONDS), "The consumer did not complete");
        awaitCondition(true, () -> !errors.isEmpty(), 5_000, "The finish failure was not reported");
        assertTrue(errors.get(0) instanceof UndeliverableException && errors.get(0).getCause() instanceof TestException,
                "Wrong exception: " + errors.get(0));
        errors.clear();

        s.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void cacheUpstreamFinishCancellationNotReported() throws Exception {
        var source = new ManualSource<Integer>();
        source.cancelFinish = true;

        var cached = source.cache();

        var s = cached.stream(new CompositeDisposable());

        var f = s.next().toCompletableFuture();
        source.completeSource();

        // the cancellation of the source's finish is expected, nothing is reported
        assertFalse(f.get(5, TimeUnit.SECONDS), "The consumer did not complete");
        assertEquals(1, source.finishes.get());
        assertTrue(errors.isEmpty(), "Unexpected reported errors: " + errors);
    }

    @Test
    public void cacheConsumerCancelledBetweenPulls() throws Exception {
        var source = new ManualSource<Integer>();

        var cached = source.cache();
        var cs = new CompositeDisposable();
        var s = cached.stream(cs);

        var f = s.next().toCompletableFuture();
        source.emit(1);
        assertTrue(f.get(5, TimeUnit.SECONDS));

        // the consumer is cancelled between two pulls: there is no parked pull to release
        cs.dispose();

        // the recording is unaffected, another consumer still gets the events
        var other = cached.stream(new CompositeDisposable());

        assertTrue(other.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(1, other.current().intValue());

        var f2 = other.next().toCompletableFuture();
        source.emit(2);
        assertTrue(f2.get(5, TimeUnit.SECONDS));
        assertEquals(2, other.current().intValue());

        other.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(1, source.realizations.get());
    }

    @Test
    public void cacheReleasesUsingResourceOnTerminal() {
        var released = new AtomicInteger();

        var cached = Streamable
                .using(() -> new AtomicInteger(), _ -> Streamable.range(1, 3), _ -> released.incrementAndGet())
                .cache();

        cached.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        cached.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        assertEquals(1, released.get(), "The resource must be released once the terminal event was recorded");
    }

    @Test
    public void cacheRealizationFailureFailsWaitingConsumersAndRetries() throws Exception {
        var source = new BlockingFailSource();

        var cached = source.cache();

        try (var executor = Executors.newSingleThreadExecutor()) {
            var failing = executor.submit(
                    () -> assertThrows(TestException.class, () -> cached.stream(new CompositeDisposable())));
            assertTrue(source.realizing.await(5, TimeUnit.SECONDS), "The source was not realized");

            // a consumer realizing itself meanwhile parks its pull on the pending recording
            var waiter = cached.stream(new CompositeDisposable());
            var stage = waiter.next().toCompletableFuture();

            source.release.countDown();
            failing.get(5, TimeUnit.SECONDS);

            var ex = assertThrows(ExecutionException.class, () -> stage.get(5, TimeUnit.SECONDS));
            assertInstanceOf(TestException.class, ex.getCause());
        }

        // the next realization retries the source
        cached.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(2, source.realizations.get());
    }

    @Test
    public void cacheFinishBeforeFirstPullKeepsRecordingOpen() throws Exception {
        var source = new CountingSource(1, 2);

        var cached = source.cache();

        var s = cached.stream(new CompositeDisposable());

        assertSame(Streamer.FINISHED, s.finish());
        assertSame(Streamer.FINISHED, s.finish());
        assertFalse(s.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "A finished consumer must not be served");

        // the source was realized but never pulled, the recording stays open for later consumers
        assertEquals(0, source.pulls.get());
        assertEquals(0, source.finishes.get());

        var s2 = cached.stream(new CompositeDisposable());
        assertEquals(List.of(1, 2), pullAll(s2));
        assertEquals(1, source.realizations.get());
    }

    @Test
    public void finishedConsumerDoesNotRetainCachedValue() throws Exception {
        var holder = finishedCacheConsumer();

        assertReclaimed(holder);
    }

    static StreamerHolder finishedCacheConsumer() throws Exception {
        Object value = new Object();
        var cached = Streamable.just(value).cache();
        var streamer = cached.stream(new CompositeDisposable());

        assertTrue(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertSame(value, streamer.current());
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        return new StreamerHolder(streamer, new WeakReference<>(value));
    }

    static final class StreamerHolder {
        final Streamer<?> streamer;
        final WeakReference<Object> value;

        StreamerHolder(Streamer<?> streamer, WeakReference<Object> value) {
            this.streamer = streamer;
            this.value = value;
        }
    }

    static void assertReclaimed(StreamerHolder holder) throws Exception {
        try {
            for (int i = 0; i < 20 && holder.value.get() != null; i++) {
                System.gc();
                Thread.sleep(50);
            }
            assertNull(holder.value.get(), "A finished cache consumer retained its cached value");
        } finally {
            Reference.reachabilityFence(holder);
        }
    }

    @Test
    public void cacheWithInitialCapacityReplays() {
        var source = new CountingSource(1, 2, 3);

        var cached = source.cacheWithInitialCapacity(100);

        cached.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        cached.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        assertEquals(1, source.realizations.get());
    }

    @Test
    public void cacheWithInitialCapacityOne() {
        var to = Streamable.range(1, 50)
                .cacheWithInitialCapacity(1)
                .test();

        // the hint is not an upper bound on the cache size
        to.awaitDone(5, TimeUnit.SECONDS)
                .assertValueCount(50)
                .assertComplete();
    }

    @Test
    public void cacheWithInitialCapacityValidation() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).cacheWithInitialCapacity(0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).cacheWithInitialCapacity(-1));
    }

    @Test
    public void cacheIsDedicatedOperator() {
        assertTrue(Streamable.just(1).cache() instanceof StreamableCache<?>);
        assertTrue(Streamable.just(1).cacheWithInitialCapacity(16) instanceof StreamableCache<?>);
    }

    @Test
    public void cacheHasSource() {
        var source = Streamable.range(1, 5);

        var operator = source.cache();

        assertTrue(operator instanceof HasUpstreamStreamableSource<?> huss && source == huss.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + operator);
    }

    @Test
    public void cacheOnAssemblyHook() {
        var original = RxJavaPlugins.getOnStreamableAssembly();

        try {
            RxJavaPlugins.setOnStreamableAssembly(_ -> {
                throw new TestException();
            });

            assertThrows(TestException.class, () -> Streamable.range(1, 2).cache());
            assertThrows(TestException.class, () -> Streamable.range(1, 2).cacheWithInitialCapacity(4));
        } finally {
            RxJavaPlugins.setOnStreamableAssembly(original);
        }
    }

    static <T> List<T> pullAll(Streamer<T> streamer) throws Exception {
        var list = new ArrayList<T>();
        while (streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS)) {
            list.add(streamer.current());
        }
        return list;
    }

    /**
     * A pull-driven source emitting the given items then completing, recording the
     * realizations, the pulls and the finishes so the tests can pin the single
     * streaming of the source.
     */
    static final class CountingSource implements Streamable<Integer> {

        final int[] items;

        final AtomicInteger realizations = new AtomicInteger();

        final AtomicInteger pulls = new AtomicInteger();

        final AtomicInteger finishes = new AtomicInteger();

        CountingSource(int... items) {
            this.items = items;
        }

        @Override
        public @NonNull Streamer<@NonNull Integer> stream(@NonNull StreamerCancellation cancellation) {
            realizations.incrementAndGet();
            return new CountingStreamer(this);
        }
    }

    static final class CountingStreamer implements Streamer<Integer> {

        final CountingSource parent;

        int index;

        CountingStreamer(CountingSource parent) {
            this.parent = parent;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            parent.pulls.incrementAndGet();
            return CompletableFuture.completedFuture(index < parent.items.length);
        }

        @Override
        public @NonNull Integer current() {
            return parent.items[index++];
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            parent.finishes.incrementAndGet();
            return FINISHED;
        }
    }

    /**
     * A source whose pulls park until the test emits an item or a terminal event.
     * @param <T> the element type
     */
    static final class ManualSource<T> implements Streamable<T> {

        final AtomicReference<CompletableFuture<Boolean>> pending = new AtomicReference<>();

        final AtomicInteger realizations = new AtomicInteger();

        final AtomicInteger pulls = new AtomicInteger();

        final AtomicInteger finishes = new AtomicInteger();

        volatile T current;

        volatile boolean failFinish;

        volatile boolean cancelFinish;

        @Override
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
            realizations.incrementAndGet();
            return new ManualStreamer<>(this);
        }

        boolean isParked() {
            return pending.get() != null;
        }

        void emit(T item) {
            current = item;
            settle(true, null);
        }

        void completeSource() {
            settle(false, null);
        }

        void failSource(Throwable ex) {
            settle(false, ex);
        }

        void settle(boolean hasNext, Throwable ex) {
            var cf = pending.getAndSet(null);
            if (cf != null) {
                if (ex != null) {
                    cf.completeExceptionally(ex);
                } else {
                    cf.complete(hasNext);
                }
            }
        }
    }

    static final class ManualStreamer<T> implements Streamer<T> {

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
            parent.finishes.incrementAndGet();
            if (parent.cancelFinish) {
                var cf = new CompletableFuture<Void>();
                cf.cancel(false);
                return cf;
            }
            return parent.failFinish ? CompletableFuture.failedFuture(new TestException("finish crash")) : FINISHED;
        }
    }

    /**
     * A source signalling a next item whose value is {@code null}.
     */
    static final class NullValueSource implements Streamable<Integer> {

        @Override
        public @NonNull Streamer<@NonNull Integer> stream(@NonNull StreamerCancellation cancellation) {
            return new NullValueStreamer();
        }
    }

    static final class NullValueStreamer implements Streamer<Integer> {

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            return CompletableFuture.completedFuture(true);
        }

        @Override
        public @NonNull Integer current() {
            return null;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            return FINISHED;
        }
    }

    /**
     * A source whose first realization parks until released and then fails; the
     * later realizations emit 1 and 2.
     */
    static final class BlockingFailSource implements Streamable<Integer> {

        final CountDownLatch realizing = new CountDownLatch(1);

        final CountDownLatch release = new CountDownLatch(1);

        final AtomicInteger realizations = new AtomicInteger();

        @Override
        public @NonNull Streamer<@NonNull Integer> stream(@NonNull StreamerCancellation cancellation) {
            if (realizations.incrementAndGet() == 1) {
                realizing.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("The realization was not released");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                throw new TestException();
            }
            return new CountingStreamer(new CountingSource(1, 2));
        }
    }
}
