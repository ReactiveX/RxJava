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
import io.reactivex.rxjava4.core.config.StandardConcurrentConfig;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.functions.Function;

public class StreamableGroupByBufferedTest extends StreamableBaseTest {

    static final StandardBufferedConfig CONFIG = new StandardBufferedConfig(3);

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

        Throwable finishError;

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

        int pulls() {
            return pulls.get();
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
            var error = parent.finishError;
            if (error != null) {
                return CompletableFuture.failedFuture(error);
            }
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

    /**
     * A bounded insertion-ordered map notifying the given action with the value of the
     * entry it evicts, as the {@code evictingMapFactory} contract requires.
     */
    static final class EvictingMap<K, V> extends LinkedHashMap<K, V> {

        private static final long serialVersionUID = 1L;

        final int maxSize;

        final Consumer<Object> evictionAction;

        EvictingMap(int maxSize, Consumer<Object> evictionAction) {
            this.maxSize = maxSize;
            this.evictionAction = evictionAction;
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
            if (size() > maxSize) {
                try {
                    evictionAction.accept(eldest.getValue());
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    throw new RuntimeException(ex);
                }
                return true;
            }
            return false;
        }
    }

    /**
     * A map whose put fails, as a misbehaving evicting map would.
     */
    static final class FailingPutMap<K, V> extends HashMap<K, V> {

        private static final long serialVersionUID = 1L;

        final RuntimeException error = new TestException();

        @Override
        public V put(K key, V value) {
            throw error;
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

    static <K, V> Streamer<V> stream(GroupedStreamable<K, V> group) {
        return group.stream(new CompositeDisposable());
    }

    static ExecutionException failureOf(CompletableFuture<?> cf) throws Exception {
        return assertThrows(ExecutionException.class, () -> cf.get(5, TimeUnit.SECONDS));
    }

    /// Awaits a stage of a [#next()] call: {@code true} when an item is available.
    static Boolean awaitResult(CompletableFuture<?> cf) throws Exception {
        return (Boolean)cf.get(5, TimeUnit.SECONDS);
    }

    static void awaitDone(CompletableFuture<?> cf) throws Exception {
        awaitResult(cf);
    }

    // ------------------------------------------------------------------------------------------
    // abandonment of never-streamed groups
    // ------------------------------------------------------------------------------------------

    @Test
    public void abandonUnstreamedGroupOnFinish() throws Exception {
        var source = new ManualSource<Integer>();
        var cancel = new CompositeDisposable();
        var main = source.groupBy((Integer v) -> v == 1 ? 1 : null, CONFIG).stream(cancel);

        source.awaitParked();
        source.emit(1);
        var group1 = pull(main);
        assertEquals(1, group1.getKey());
        assertEquals(1, pull(stream(group1)));

        source.awaitParked();
        source.emit(2);
        var group2 = pull(main);
        assertNull(group2.getKey());

        ((Disposable)group1).dispose();

        // the never-streamed group held the count: the main finish could not complete before
        var onFinish = main.finish().toCompletableFuture();
        awaitDone(onFinish);
        assertTrue(source.finished, "upstream not finished");

        // the abandoned null-key group delivers its queued item then completes
        var s = stream(group2);
        assertEquals(2, pull(s));
        assertFalse(awaitResult(s.next().toCompletableFuture()));

        cancel.dispose();
    }

    @Test
    public void abandonUnstreamedGroupWithFullQueue() throws Exception {
        var source = new ManualSource<Integer>();
        var cancel = new CompositeDisposable();
        var main = source.groupBy(v -> v, new StandardBufferedConfig(1)).stream(cancel);

        source.awaitParked();
        source.emit(1);
        var group1 = pull(main);
        assertEquals(1, group1.getKey());
        assertEquals(1, pull(stream(group1)));

        source.awaitParked();
        source.emit(2);
        var group2 = pull(main);
        assertEquals(2, group2.getKey());

        // the second item of the never-streamed group parks the main pump and the upstream
        source.emit(2);
        assertFalse(source.isParked(), "the main should be parked on the full group");

        ((Disposable)group1).dispose();

        var onFinish = main.finish().toCompletableFuture();
        awaitDone(onFinish);
        assertTrue(source.finished, "upstream not finished");

        // the abandoned group delivers its queued items then completes
        var s = stream(group2);
        assertEquals(2, pull(s));
        assertEquals(2, pull(s));
        assertFalse(awaitResult(s.next().toCompletableFuture()));

        cancel.dispose();
    }

    @Test
    public void streamedGroupStillHoldsUpstreamAfterFinish() throws Exception {
        var source = new ManualSource<Integer>();
        var cancel = new CompositeDisposable();
        var main = source.groupBy(v -> v, CONFIG).stream(cancel);

        source.awaitParked();
        source.emit(1);
        var group1 = pull(main);
        assertEquals(1, group1.getKey());

        var s = stream(group1);

        var onFinish = main.finish().toCompletableFuture();

        // the streamed active group still keeps the upstream running after the main finish
        assertFalse(onFinish.isDone(), "onFinish completed prematurely");
        assertFalse(source.finished, "upstream finished prematurely");

        assertEquals(1, pull(s));

        ((Disposable)group1).dispose();

        awaitDone(onFinish);
        assertTrue(source.finished, "upstream not finished");

        cancel.dispose();
    }

    // ------------------------------------------------------------------------------------------
    // hand-off
    // ------------------------------------------------------------------------------------------

    @Test
    public void groupRunsAheadToTheBufferSizeThenTheMainParksUntilItIsDrained() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, CONFIG).stream(new CompositeDisposable());

        // the first item creates the group, the next two fill its queue: each hand-off completes at once
        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);
        source.awaitParked();
        source.emit(3);
        assertEquals(4, source.pulls(), "the main is pulled while the group has room");

        // the queue is full: the hand-off of the 4th item parks the main, the upstream is not pulled
        source.awaitParked();
        source.emit(4);
        assertEquals(4, source.pulls(), "the main pulled the upstream beyond a full group");
        assertFalse(source.isParked(), "the main should be parked on the full group");

        var group = pull(main);
        var items = stream(group);
        int first = pull(items);

        // taking one item makes room: the parked item is queued and the main resumes
        assertEquals(1, first);
        source.awaitParked();
        assertEquals(5, source.pulls());

        int second = pull(items);
        int third = pull(items);
        int fourth = pull(items);
        assertEquals(2, second);
        assertEquals(3, third);
        assertEquals(4, fourth);

        source.emit(5);
        int fifth = pull(items);
        assertEquals(5, fifth);

        source.completeSource();
        assertFalse(awaitResult(items.next().toCompletableFuture()), "group should be completed");
        assertFalse(awaitResult(main.next().toCompletableFuture()), "main should be completed");
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void bufferSizeOneParksTheMainAfterEveryHandOff() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, new StandardBufferedConfig(1)).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);
        assertFalse(source.isParked(), "the main should be parked on the full group");

        var items = stream(pull(main));
        int first = pull(items);
        assertEquals(1, first);
        source.awaitParked();

        int second = pull(items);
        assertEquals(2, second);

        source.completeSource();
        assertFalse(awaitResult(items.next().toCompletableFuture()));
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void fullGroupParksTheMainForTheOtherGroupsToo() throws Exception {
        // the odd group is full and parks the main on its next item, the even group
        // receives its following item only once the odd group is drained
        var source = new ManualSource<Integer>();
        var main = source.groupBy(v -> v % 2, v -> v, new StandardBufferedConfig(1)).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);
        source.awaitParked();
        source.emit(3);
        assertFalse(source.isParked());

        var odd = stream(pull(main));
        var even = stream(pull(main));
        int oddFirst = pull(odd);
        assertEquals(1, oddFirst);
        source.awaitParked();
        int oddSecond = pull(odd);
        assertEquals(3, oddSecond);

        source.emit(4);
        int evenFirst = pull(even);
        assertEquals(2, evenFirst);
        int evenSecond = pull(even);
        assertEquals(4, evenSecond);

        source.completeSource();
        assertFalse(awaitResult(odd.next().toCompletableFuture()));
        assertFalse(awaitResult(even.next().toCompletableFuture()));
        assertFalse(awaitResult(main.next().toCompletableFuture()));
        awaitDone(main.finish().toCompletableFuture());
    }

    // ------------------------------------------------------------------------------------------
    // selectors
    // ------------------------------------------------------------------------------------------

    @Test
    public void valueSelectorShapesTheItemsAndTheKeySelectorSeesTheOriginalItem() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(v -> v % 2, v -> "v" + v, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);
        source.awaitParked();
        source.emit(3);
        source.awaitParked();
        source.emit(4);
        source.completeSource();

        var odd = pull(main);
        var even = pull(main);
        assertEquals(1, odd.getKey().intValue());
        assertEquals(0, even.getKey().intValue());
        assertEquals(List.of("v1", "v3"), pullAll(stream(odd)));
        assertEquals(List.of("v2", "v4"), pullAll(stream(even)));
        assertFalse(awaitResult(main.next().toCompletableFuture()));
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void valueSelectorReturningNullFailsTheSequence() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, _ -> null, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);

        var cause = failureOf(main.next().toCompletableFuture()).getCause();
        assertTrue(cause instanceof NullPointerException, cause + "");
        assertEquals("The valueSelector returned a null value.", cause.getMessage());
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void nullKeysShareOneGroup() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy((Integer v) -> (Integer) null, v -> v, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);
        source.completeSource();

        var group = pull(main);
        assertNull(group.getKey());
        assertEquals(List.of(1, 2), pullAll(stream(group)));
        assertFalse(awaitResult(main.next().toCompletableFuture()));
        awaitDone(main.finish().toCompletableFuture());
    }

    // ------------------------------------------------------------------------------------------
    // termination
    // ------------------------------------------------------------------------------------------

    @Test
    public void groupsCompleteAfterTheirQueuedItemsWhenTheSourceCompletes() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);
        source.awaitParked();
        source.emit(3);
        source.completeSource();

        var items = stream(pull(main));
        assertEquals(List.of(1, 2, 3), pullAll(items));
        assertFalse(awaitResult(items.next().toCompletableFuture()));
        assertFalse(awaitResult(main.next().toCompletableFuture()));
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void sourceFailureReachesEveryGroupAndDropsTheQueuedItemsByDefault() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(v -> v % 2, v -> v, CONFIG).stream(new CompositeDisposable());
        var ex = new TestException();

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);
        source.awaitParked();
        source.emit(3);
        source.awaitParked();
        source.emit(4);
        source.failSource(ex);

        var first = stream(pull(main));
        var second = stream(pull(main));
        assertSame(ex, failureOf(first.next().toCompletableFuture()).getCause());
        assertSame(ex, failureOf(second.next().toCompletableFuture()).getCause());
        assertSame(ex, failureOf(main.next().toCompletableFuture()).getCause());
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void delayedErrorsHandTheQueuedItemsOverBeforeTheFailure() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(v -> v % 2, v -> v, new StandardBufferedConfig(ErrorMode.END, CONFIG.bufferSize()))
                .stream(new CompositeDisposable());
        var ex = new TestException();

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);
        source.awaitParked();
        source.emit(3);
        source.awaitParked();
        source.emit(4);
        source.failSource(ex);

        var first = stream(pull(main));
        var second = stream(pull(main));
        assertEquals(1, pull(first).intValue());
        assertEquals(3, pull(first).intValue());
        assertSame(ex, failureOf(first.next().toCompletableFuture()).getCause());
        assertEquals(2, pull(second).intValue());
        assertEquals(4, pull(second).intValue());
        assertSame(ex, failureOf(second.next().toCompletableFuture()).getCause());
        assertSame(ex, failureOf(main.next().toCompletableFuture()).getCause());
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void boundaryErrorsHandTheQueuedItemsOverBeforeTheFailure() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(v -> v, v -> v, new StandardBufferedConfig(ErrorMode.BOUNDARY, 1))
                .stream(new CompositeDisposable());
        var ex = new TestException();

        source.awaitParked();
        source.emit(1);
        source.failSource(ex);

        var items = stream(pull(main));
        int value = pull(items);
        assertEquals(1, value);
        assertSame(ex, failureOf(items.next().toCompletableFuture()).getCause());
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void sourceFailureWithPendingGroupPullFailsThatPull() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, CONFIG).stream(new CompositeDisposable());
        var ex = new TestException();

        source.awaitParked();
        source.emit(1);
        source.awaitParked();

        var items = stream(pull(main));
        int value = pull(items);
        assertEquals(1, value);

        var pending = items.next().toCompletableFuture();
        assertFalse(pending.isDone());
        source.failSource(ex);
        assertSame(ex, failureOf(pending).getCause());
        assertSame(ex, failureOf(main.next().toCompletableFuture()).getCause());
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void sourceCompletionWithPendingGroupPullCompletesThatPull() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();

        var items = stream(pull(main));
        int value = pull(items);
        assertEquals(1, value);

        var pending = items.next().toCompletableFuture();
        assertFalse(pending.isDone());
        source.completeSource();
        assertFalse(awaitResult(pending));
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void keySelectorCrashFailsTheGroupsAndTheMainSequence() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(v -> {
            if (v == 2) {
                throw new TestException();
            }
            return v;
        }, v -> v, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);

        // the group created before the crash is still relayed, then the failure
        var items = stream(pull(main));
        assertTrue(failureOf(items.next().toCompletableFuture()).getCause() instanceof TestException);
        assertTrue(failureOf(main.next().toCompletableFuture()).getCause() instanceof TestException);
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void valueSelectorCrashIsReportedAsIs() throws Exception {
        var source = new ManualSource<Integer>();
        var ex = new TestException();
        var main = source.groupBy(v -> v, v -> {
            if (v == 2) {
                throw ex;
            }
            return v;
        }, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);

        assertEquals(1, pull(main).getKey().intValue());
        assertSame(ex, failureOf(main.next().toCompletableFuture()).getCause());
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void finishFailureIsRelayed() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, CONFIG).stream(new CompositeDisposable());
        var ex = new TestException();
        source.finishError = ex;

        assertSame(ex, failureOf(main.finish().toCompletableFuture()).getCause());
    }

    @Test
    public void finishFailureAfterTheSourceCompletedIsRelayed() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, CONFIG).stream(new CompositeDisposable());
        var ex = new TestException();

        source.awaitParked();
        source.emit(1);
        source.completeSource();
        pull(main);
        source.finishError = ex;

        assertSame(ex, failureOf(main.finish().toCompletableFuture()).getCause());
    }

    // ------------------------------------------------------------------------------------------
    // disposal
    // ------------------------------------------------------------------------------------------

    @Test
    public void disposingAGroupDiscardsTheFurtherItemsOfItsKey() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();

        var group = pull(main);
        var canceller = new CompositeDisposable();
        var items = group.stream(canceller);
        int first = pull(items);
        assertEquals(1, first);
        assertFalse(((Disposable) group).isDisposed());

        // the group is streamed and done with: disposing it discards the later items of its key
        canceller.dispose();
        assertTrue(((Disposable) group).isDisposed());

        source.emit(2);
        source.awaitParked();
        source.emit(3);
        source.completeSource();

        assertFalse(awaitResult(items.next().toCompletableFuture()));
        assertFalse(awaitResult(main.next().toCompletableFuture()), "no new group for the key");
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void disposingAFullGroupReleasesTheParkedMain() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, new StandardBufferedConfig(2)).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);
        source.awaitParked();
        source.emit(3);     // the queue is full: the main parks
        assertFalse(source.isParked());

        var group = pull(main);
        var canceller = new CompositeDisposable();
        var items = group.stream(canceller);
        canceller.dispose();

        // the parked item is discarded and the main goes on
        source.awaitParked();
        assertFalse(awaitResult(items.next().toCompletableFuture()));

        source.emit(4);
        source.awaitParked();
        source.completeSource();

        assertFalse(awaitResult(main.next().toCompletableFuture()));
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void disposingAGroupCompletesItsPendingPull() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();

        var group = pull(main);
        var canceller = new CompositeDisposable();
        var items = group.stream(canceller);
        int first = pull(items);
        assertEquals(1, first);

        var pending = items.next().toCompletableFuture();
        assertFalse(pending.isDone());
        canceller.dispose();
        assertFalse(awaitResult(pending));
        assertFalse(awaitResult(items.next().toCompletableFuture()));
        source.completeSource();
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void secondStreamerOfAGroupIsRejected() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();

        var group = pull(main);
        var first = stream(group);
        var second = stream(group);
        var cause = failureOf(second.next().toCompletableFuture()).getCause();
        assertTrue(cause instanceof IllegalStateException, cause + "");
        assertEquals("Only one streamer is allowed!", cause.getMessage());

        int value = pull(first);
        assertEquals(1, value);
        source.completeSource();
        awaitDone(main.finish().toCompletableFuture());
    }

    // ------------------------------------------------------------------------------------------
    // eviction
    // ------------------------------------------------------------------------------------------

    @Test
    public void evictedGroupHandsItsQueuedItemsOverThenCompletes() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(v -> v, v -> v, action -> new EvictingMap<>(2, action), CONFIG)
                .stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);
        source.awaitParked();
        source.emit(3);     // the map is full: this evicts the group of key 1

        var first = pull(main);
        var second = pull(main);
        var third = pull(main);
        var firstItems = stream(first);
        int value = pull(firstItems);
        assertEquals(1, value);
        // evicted while the source is still running
        assertFalse(awaitResult(firstItems.next().toCompletableFuture()), "evicted group should be completed");
        assertTrue(source.isParked(), "the source should still be running");

        // the other groups keep receiving; the evicted key gets a new group, evicting the group of key 2
        source.emit(2);
        source.awaitParked();
        source.emit(3);
        source.awaitParked();
        source.emit(1);
        source.completeSource();

        var firstAgain = pull(main);
        assertNotSame(first, firstAgain);
        assertEquals(1, firstAgain.getKey().intValue());
        assertFalse(awaitResult(main.next().toCompletableFuture()));

        assertEquals(List.of(2, 2), pullAll(stream(second)));
        assertEquals(List.of(3, 3), pullAll(stream(third)));
        assertEquals(List.of(1), pullAll(stream(firstAgain)));
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void evictionNoticeWithIdleSourceCompletesTheGroupAtOnce() throws Throwable {
        var source = new ManualSource<Integer>();
        var action = new AtomicReference<Consumer<Object>>();
        var main = source.groupBy(v -> v, v -> v, a -> {
            action.set(a);
            return new ConcurrentHashMap<>();
        }, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);
        source.awaitParked();
        source.emit(1);
        source.awaitParked();

        var first = pull(main);
        var second = pull(main);
        var firstItems = stream(first);
        int value = pull(firstItems);
        assertEquals(1, value);

        // the map reports the eviction out of band, with no upstream emission in between
        action.get().accept(first);
        int queued = pull(firstItems);
        assertEquals(1, queued);
        assertFalse(awaitResult(firstItems.next().toCompletableFuture()), "evicted group should be completed");
        action.get().accept(first);     // a repeated notice changes nothing
        assertFalse(awaitResult(firstItems.next().toCompletableFuture()));

        // an evicted group no longer takes items
        source.emit(1);
        assertTrue(source.isParked(), "the main should go on");
        assertFalse(awaitResult(firstItems.next().toCompletableFuture()));

        // the last group goes too: nothing is active, finishing the main ends the upstream at once
        action.get().accept(second);
        assertFalse(source.finished);
        awaitDone(main.finish().toCompletableFuture());
        assertTrue(source.finished);
    }

    @Test
    public void evictingAFullGroupHandsTheParkedItemOverToo() throws Throwable {
        var source = new ManualSource<Integer>();
        var action = new AtomicReference<Consumer<Object>>();
        var main = source.groupBy(_ -> 1, v -> v, a -> {
            action.set(a);
            return new ConcurrentHashMap<>();
        }, new StandardBufferedConfig(1)).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);     // the queue is full: the main parks
        assertFalse(source.isParked());

        // evicted while parked: the parked item is still handed over, the main is released
        var group = pull(main);
        action.get().accept(group);
        source.awaitParked();

        var items = stream(group);
        assertEquals(List.of(1, 2), pullAll(items));
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void disposingAnEvictedGroupDoesNotCountTwice() throws Throwable {
        var source = new ManualSource<Integer>();
        var action = new AtomicReference<Consumer<Object>>();
        var main = source.groupBy(v -> v, v -> v, a -> {
            action.set(a);
            return new ConcurrentHashMap<>();
        }, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);
        source.awaitParked();

        var first = pull(main);
        var second = pull(main);

        // both groups are streamed, so the main finish leaves them with their consumers
        var firstCanceller = new CompositeDisposable();
        first.stream(firstCanceller);
        var secondCanceller = new CompositeDisposable();
        second.stream(secondCanceller);

        var onFinish = main.finish().toCompletableFuture();
        assertFalse(onFinish.isDone());

        action.get().accept(first);
        assertFalse(onFinish.isDone(), "the second group is still active");

        firstCanceller.dispose();       // detaching an already evicted group
        assertFalse(onFinish.isDone(), "the second group must keep the upstream running");

        source.emit(2);                 // still pulled for the second group
        source.awaitParked();

        secondCanceller.dispose();
        onFinish.get(5, TimeUnit.SECONDS);
        assertTrue(source.finished);
    }

    @Test
    public void finishingTheMainKeepsTheUpstreamUntilTheLastGroupIsEvicted() throws Throwable {
        var source = new ManualSource<Integer>();
        var action = new AtomicReference<Consumer<Object>>();
        var main = source.groupBy(v -> v, v -> v, a -> {
            action.set(a);
            return new ConcurrentHashMap<>();
        }, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();
        source.emit(2);
        source.awaitParked();

        var first = pull(main);
        var second = pull(main);

        // both groups are streamed, so the main finish leaves them with their consumers
        first.stream(new CompositeDisposable());
        second.stream(new CompositeDisposable());

        var onFinish = main.finish().toCompletableFuture();
        assertFalse(onFinish.isDone());

        action.get().accept(first);
        assertFalse(onFinish.isDone(), "the second group is still active");

        action.get().accept(second);
        onFinish.get(5, TimeUnit.SECONDS);
        assertTrue(source.finished);
    }

    @Test
    public void evictingMapFactoryCrashFailsTheSequenceWithoutStreamingTheSource() throws Exception {
        var source = new ManualSource<Integer>();
        var ex = new TestException();
        var main = source.groupBy(v -> v, v -> v, _ -> { throw ex; }, CONFIG).stream(new CompositeDisposable());

        assertFalse(source.streamed);
        assertSame(ex, failureOf(main.next().toCompletableFuture()).getCause());
    }

    // ------------------------------------------------------------------------------------------
    // finishing the main
    // ------------------------------------------------------------------------------------------

    @Test
    public void finishingTheMainKeepsTheUpstreamForActiveGroupsUntilTheLastOneIsGone() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(v -> v == 7 ? 7 : 1, v -> v, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();

        var group = pull(main);

        // the group is streamed, so the main finish leaves it with its consumer
        var canceller = new CompositeDisposable();
        var items = group.stream(canceller);

        var onFinish = main.finish().toCompletableFuture();
        assertFalse(onFinish.isDone());

        // the active group still needs the upstream
        source.emit(2);
        source.awaitParked();
        // items of unknown keys create no new groups once the main is finished
        source.emit(7);
        source.awaitParked();

        assertEquals(1, pull(items).intValue());
        assertEquals(2, pull(items).intValue());

        // disposing the last active group finishes the upstream
        canceller.dispose();
        onFinish.get(5, TimeUnit.SECONDS);
        assertTrue(source.finished);
    }

    @Test
    public void finishingTheMainWithDisposedGroupFinishesTheUpstreamAtOnce() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();

        var group = pull(main);
        var canceller = new CompositeDisposable();
        group.stream(canceller);
        canceller.dispose();

        main.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(source.finished);
    }

    @Test
    public void finishingTheMainWithoutGroupsFinishesTheUpstreamAtOnce() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        main.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(source.finished);
    }

    @Test
    public void finishingTheMainAfterTheSourceCompletedFinishesTheUpstream() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.completeSource();
        var items = stream(pull(main));
        assertEquals(1, pull(items).intValue());
        assertFalse(awaitResult(items.next().toCompletableFuture()));

        main.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(source.finished);
    }

    // ------------------------------------------------------------------------------------------
    // rendezvous overload
    // ------------------------------------------------------------------------------------------

    @Test
    public void keySelectorOnlyOverloadStaysRendezvous() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        // the hand-off of the very first item parks the main until the group is pulled
        assertFalse(source.isParked(), "the main should be parked on the first item");

        var items = stream(pull(main));
        int first = pull(items);
        assertEquals(1, first);
        source.awaitParked();

        source.emit(2);
        assertFalse(source.isParked(), "the main should be parked on the second item");
        int second = pull(items);
        assertEquals(2, second);
        source.awaitParked();

        source.completeSource();
        assertFalse(awaitResult(items.next().toCompletableFuture()));
        assertFalse(awaitResult(main.next().toCompletableFuture()));
        awaitDone(main.finish().toCompletableFuture());
    }

    // ------------------------------------------------------------------------------------------
    // whole-sequence
    // ------------------------------------------------------------------------------------------

    @Test
    public void normal() throws Throwable {
        Streamable.range(1, 5)
        .groupBy(v -> v, v -> v, CONFIG)
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void empty() throws Throwable {
        Streamable.empty()
        .groupBy(v -> v, v -> v, CONFIG)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void oneGroup() throws Throwable {
        Streamable.range(1, 5)
        .groupBy(_ -> 1, v -> v, CONFIG)
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void crash() throws Throwable {
        Streamable.error(new TestException())
        .groupBy(v -> v, v -> v, CONFIG)
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void mapperCrash() throws Throwable {
        Streamable.error(new TestException())
        .groupBy(_ -> { throw new TestException(); }, v -> v, CONFIG)
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void cold() throws Throwable {
        var grouped = Streamable.range(1, 3).groupBy(v -> v % 2, v -> v, CONFIG);

        grouped.flatMap(v -> v, StandardConcurrentConfig.DEFAULT).test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2, 3);
        grouped.flatMap(v -> v, StandardConcurrentConfig.DEFAULT).test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2, 3);
    }

    @Test
    public void configOverload() throws Throwable {
        Streamable.range(1, 5)
        .groupBy(v -> v % 2, new StandardBufferedConfig(2))
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void valueSelectorOverload() throws Throwable {
        Streamable.range(1, 5)
        .groupBy(v -> v % 2, v -> v)
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void valueSelectorConfigOverload() throws Throwable {
        Streamable.range(1, 5)
        .groupBy(v -> v % 2, v -> v, StandardBufferedConfig.DEFAULT)
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void evictingMapFactoryOverload() throws Throwable {
        Streamable.range(1, 5)
        .groupBy(v -> v % 2, v -> v, action -> new EvictingMap<>(2, action), CONFIG)
        .flatMap(v -> v, StandardConcurrentConfig.DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void itemArrivingForAWaitingConsumerIsHandedOverAtOnce() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(_ -> 1, v -> v, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();

        var items = stream(pull(main));
        int first = pull(items);
        assertEquals(1, first);

        // the consumer pulls an empty group, then the upstream delivers
        var pending = items.next().toCompletableFuture();
        assertFalse(pending.isDone());
        source.emit(2);
        assertTrue(pending.get(5, TimeUnit.SECONDS));
        int second = items.current();
        assertEquals(2, second);

        source.completeSource();
        assertFalse(awaitResult(items.next().toCompletableFuture()));
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void evictingMapCrashOnPutFailsTheSequence() throws Exception {
        var source = new ManualSource<Integer>();
        var map = new FailingPutMap<Integer, Object>();
        var main = source.groupBy(v -> v, v -> v, _ -> map, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);

        assertSame(map.error, failureOf(main.next().toCompletableFuture()).getCause());
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void evictingMapFactoryReturningNullMapFailsTheSequence() throws Exception {
        var source = new ManualSource<Integer>();
        var main = source.groupBy(v -> v, v -> v, _ -> null, CONFIG).stream(new CompositeDisposable());

        assertFalse(source.streamed);
        var cause = failureOf(main.next().toCompletableFuture()).getCause();
        assertTrue(cause instanceof NullPointerException, cause + "");
        assertEquals("The evictingMapFactory returned a null map.", cause.getMessage());
    }

    @Test
    public void evictionNoticeForANonGroupValueIsIgnored() throws Throwable {
        var source = new ManualSource<Integer>();
        var action = new AtomicReference<Consumer<Object>>();
        var main = source.groupBy(v -> v, v -> v, a -> {
            action.set(a);
            return new ConcurrentHashMap<>();
        }, CONFIG).stream(new CompositeDisposable());

        source.awaitParked();
        source.emit(1);
        source.awaitParked();

        action.get().accept(new Object());
        var items = stream(pull(main));
        assertEquals(1, pull(items).intValue());

        // the group is not completed by the stray notice
        var pending = items.next().toCompletableFuture();
        assertFalse(pending.isDone());
        source.completeSource();
        assertFalse(awaitResult(pending));
        awaitDone(main.finish().toCompletableFuture());
    }

    @Test
    public void groupByNullParameters() {
        var source = Streamable.just(1);
        Function<Integer, Integer> keySelector = v -> v;
        Function<Integer, Integer> valueSelector = v -> v;
        Function<Integer, Integer> nullSelector = null;
        StandardBufferedConfig nullConfig = null;
        Function<Consumer<Object>, Map<Integer, Object>> mapFactory = a -> Map.of();
        Function<Consumer<Object>, Map<Integer, Object>> nullMapFactory = null;

        assertThrows(NullPointerException.class, () -> source.groupBy(nullSelector, CONFIG));
        assertThrows(NullPointerException.class, () -> source.groupBy(keySelector, nullConfig));
        assertThrows(NullPointerException.class, () -> source.groupBy(nullSelector, valueSelector));
        assertThrows(NullPointerException.class, () -> source.groupBy(keySelector, nullSelector));
        assertThrows(NullPointerException.class, () -> source.groupBy(nullSelector, valueSelector, CONFIG));
        assertThrows(NullPointerException.class, () -> source.groupBy(keySelector, nullSelector, CONFIG));
        assertThrows(NullPointerException.class, () -> source.groupBy(keySelector, valueSelector, nullConfig));
        assertThrows(NullPointerException.class, () -> source.groupBy(nullSelector, valueSelector, mapFactory, CONFIG));
        assertThrows(NullPointerException.class, () -> source.groupBy(keySelector, nullSelector, mapFactory, CONFIG));
        assertThrows(NullPointerException.class, () -> source.groupBy(keySelector, valueSelector, nullMapFactory, CONFIG));
        assertThrows(NullPointerException.class, () -> source.groupBy(keySelector, valueSelector, mapFactory, nullConfig));

        assertEquals("keySelector is null", assertThrows(NullPointerException.class, () -> source.groupBy(nullSelector, CONFIG)).getMessage());
        assertEquals("config is null", assertThrows(NullPointerException.class, () -> source.groupBy(keySelector, nullConfig)).getMessage());
        assertEquals("valueSelector is null", assertThrows(NullPointerException.class, () -> source.groupBy(keySelector, nullSelector, CONFIG)).getMessage());
        assertEquals("evictingMapFactory is null",
                assertThrows(NullPointerException.class, () -> source.groupBy(keySelector, valueSelector, nullMapFactory, CONFIG)).getMessage());
    }
}
