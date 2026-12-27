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
import java.util.NoSuchElementException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;
import io.reactivex.rxjava4.processors.DispatchStreamProcessor;
import io.reactivex.rxjava4.schedulers.Schedulers;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableReplayTest extends StreamableBaseTest {

    /**
     * A pull-driven source emitting the given items then completing, recording
     * the number of pulls and subscriptions so the tests can pin the
     * demand-driven connection behavior.
     */
    static final class CountingSource implements Streamable<Integer> {

        final int[] items;

        final AtomicInteger pulls = new AtomicInteger();

        final AtomicInteger subscriptions = new AtomicInteger();

        CountingSource(int... items) {
            this.items = items;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            subscriptions.incrementAndGet();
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
        public CompletionStage<Boolean> next() {
            parent.pulls.incrementAndGet();
            if (index < parent.items.length) {
                return CompletableFuture.completedFuture(true);
            }
            return CompletableFuture.completedFuture(false);
        }

        @Override
        public Integer current() {
            return parent.items[index++];
        }

        @Override
        public CompletionStage<Void> finish() {
            return Streamer.FINISHED;
        }
    }

    /**
     * A pull-driven source emitting one item then failing with the given error.
     */
    static final class OneItemThenErrorSource implements Streamable<Integer> {

        final Throwable error;

        OneItemThenErrorSource(Throwable error) {
            this.error = error;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return new OneItemThenErrorStreamer(this);
        }
    }

    static final class OneItemThenErrorStreamer implements Streamer<Integer> {

        final OneItemThenErrorSource parent;

        int state;

        OneItemThenErrorStreamer(OneItemThenErrorSource parent) {
            this.parent = parent;
        }

        @Override
        public CompletionStage<Boolean> next() {
            if (state++ == 0) {
                return CompletableFuture.completedFuture(true);
            }
            return CompletableFuture.failedStage(parent.error);
        }

        @Override
        public Integer current() {
            return 1;
        }

        @Override
        public CompletionStage<Void> finish() {
            return Streamer.FINISHED;
        }
    }

    /**
     * A source failing immediately with the given exception wrapped the way
     * CompletionStage-based plumbing wraps failures.
     */
    static final class WrappedFailureSource implements Streamable<Integer> {

        final Throwable error;

        WrappedFailureSource(Throwable error) {
            this.error = error;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return new WrappedFailureStreamer(this);
        }
    }

    static final class WrappedFailureStreamer implements Streamer<Integer> {

        final WrappedFailureSource parent;

        WrappedFailureStreamer(WrappedFailureSource parent) {
            this.parent = parent;
        }

        @Override
        public CompletionStage<Boolean> next() {
            var f = new CompletableFuture<Boolean>();
            f.completeExceptionally(new CompletionException(parent.error));
            return f;
        }

        @Override
        public Integer current() {
            throw new NoSuchElementException();
        }

        @Override
        public CompletionStage<Void> finish() {
            return Streamer.FINISHED;
        }
    }

    static Integer[] rangeArray(int start, int count) {
        var array = new Integer[count];
        for (int i = 0; i < count; i++) {
            array[i] = start + i;
        }
        return array;
    }

    @Test
    public void replayConnectThenConsume() {
        var source = new CountingSource(1, 2, 3);

        var connectable = source.replay();

        connectable.connect();

        assertEquals(0, source.pulls.get(), "The upstream was pulled without downstream demand");

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void replaySharesSingleSubscription() {
        var source = new CountingSource(1, 2, 3);

        var connectable = source.replay();

        connectable.connect();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        assertEquals(1, source.subscriptions.get(), "The source was subscribed multiple times");
    }

    @Test
    public void replayUnboundedRetainsEverything() {
        var connectable = Streamable.range(1, 100).replay();

        connectable.connect();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(rangeArray(1, 100));
    }

    @Test
    public void replayLateSubscriberGetsBufferedItems() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.replay();

        connectable.connect();

        var ts1 = connectable.test();

        ts1.awaitOnSubscribe(1, TimeUnit.SECONDS);

        for (int i = 1; i <= 3; i++) {
            dsp.next(i).toCompletableFuture().join();
        }

        var ts2 = connectable.test();

        dsp.finish(null).toCompletableFuture().join();

        ts1.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        ts2.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void replayBoundedBufferSizeOnlyReplaysLastItems() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.replay(2);

        connectable.connect();

        var ts1 = connectable.test();

        ts1.awaitOnSubscribe(1, TimeUnit.SECONDS);

        for (int i = 1; i <= 4; i++) {
            dsp.next(i).toCompletableFuture().join();
        }

        var ts2 = connectable.test();

        dsp.finish(null).toCompletableFuture().join();

        ts1.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4);

        ts2.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(3, 4);
    }

    @Test
    public void replayBoundedSlowConsumerDoesNotLoseItems() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.replay(1);

        connectable.connect();

        var s1 = connectable.stream(new CompositeDisposable());

        var f1 = s1.next();

        dsp.next(1).toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertTrue(f1.toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get the first item");
        assertEquals(1, s1.current().intValue(), "s1 has the wrong first item");

        // s1 pauses here; the second consumer drives the connection further
        var s2 = connectable.stream(new CompositeDisposable());

        // s2 joins while only item 1 exists and replays it from the cache
        assertTrue(s2.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not replay the first item");
        assertEquals(1, s2.current().intValue(), "s2 has the wrong replayed item");

        for (int i = 2; i <= 4; i++) {
            var fi = s2.next();
            dsp.next(i).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(fi.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not get item " + i);
            assertEquals(i, s2.current().intValue(), "s2 has the wrong item " + i);
        }

        // the terminal is accepted by the connection only when a consumer pulls again
        var finishStage = dsp.finish(null).toCompletableFuture();

        // s1 resumes: it consumed item 1, so it must still see items 2, 3, 4
        // even though they fell out of the size-1 window while it was idle
        assertTrue(s1.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get the second item");
        assertEquals(2, s1.current().intValue(), "s1 lost the second item while idle");

        assertTrue(s1.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get the third item");
        assertEquals(3, s1.current().intValue(), "s1 lost the third item while idle");

        assertTrue(s1.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get the fourth item");
        assertEquals(4, s1.current().intValue(), "s1 lost the fourth item while idle");

        assertFalse(s1.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not complete");

        finishStage.get(5, TimeUnit.SECONDS);

        s1.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        s2.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void replayMulticastOneUpstreamPullServesAllConsumers() throws Throwable {
        var source = new CountingSource(1, 2, 3);

        var connectable = source.replay();

        connectable.connect();

        var s1 = connectable.stream(new CompositeDisposable());
        var s2 = connectable.stream(new CompositeDisposable());

        var f1 = s1.next();
        var f2 = s2.next();

        assertTrue(f1.toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get an item");
        assertTrue(f2.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not get an item");

        assertEquals(1, s1.current().intValue(), "s1 has the wrong item");
        assertEquals(1, s2.current().intValue(), "s2 has the wrong item");

        assertEquals(1, source.pulls.get(), "The upstream was pulled more than once for the same item");

        // the second pull serves both consumers again
        var f1b = s1.next();
        var f2b = s2.next();

        assertTrue(f1b.toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get the second item");
        assertTrue(f2b.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not get the second item");

        assertEquals(2, s1.current().intValue(), "s1 has the wrong second item");
        assertEquals(2, s2.current().intValue(), "s2 has the wrong second item");

        assertEquals(2, source.pulls.get(), "The upstream was pulled more than once per item");

        // the first consumer finishing doesn't disturb the second
        s1.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        var f2c = s2.next();
        assertTrue(f2c.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not get the third item");
        assertEquals(3, s2.current().intValue(), "s2 has the wrong third item");

        var f2d = s2.next();
        assertFalse(f2d.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not complete");

        s2.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(4, source.pulls.get(), "The upstream was pulled a wrong number of times");
    }

    @Test
    public void replayErrorRelayedToEveryPull() {
        var connectable = new OneItemThenErrorSource(new TestException()).replay();

        connectable.connect();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void replayRealizationFailurePropagatesAndRetries() {
        var attempts = new AtomicInteger();

        var source = new Streamable<Integer>() {
            @Override
            public Streamer<Integer> stream(StreamerCancellation cancellation) {
                if (attempts.getAndIncrement() == 0) {
                    throw new TestException();
                }
                return Streamable.just(1, 2).stream(cancellation);
            }
        };

        var connectable = source.replay();

        assertThrows(TestException.class, () -> connectable.connect());

        connectable.connect();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(2, attempts.get());
    }

    @Test
    public void replayEmptyCompletesLateSubscribers() {
        var connectable = Streamable.<Integer>empty().replay();

        connectable.connect();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void replayBeforeConnectParksPull() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.replay();

        var s = connectable.stream(new CompositeDisposable());

        var f = s.next().toCompletableFuture();

        assertThrows(TimeoutException.class, () -> f.get(300, TimeUnit.MILLISECONDS), "The pull completed before connect");

        connectable.connect();

        dsp.next(1).toCompletableFuture().join();

        assertTrue(f.get(5, TimeUnit.SECONDS), "The pull did not complete after connect");
        assertEquals(1, s.current().intValue(), "Wrong item");

        s.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void replayTimedRetainsOnlyRecentItems() throws Throwable {
        var scheduler = new TestScheduler();

        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.replay(2, 1000, TimeUnit.MILLISECONDS, scheduler);

        connectable.connect();

        // manual streamers keep the whole pull chain on the test thread so the
        // buffer timestamps land on the intended virtual-time points
        var s1 = connectable.stream(new CompositeDisposable());

        var f1 = s1.next();

        dsp.next(1).toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertTrue(f1.toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get the first item");
        assertEquals(1, s1.current().intValue(), "s1 has the wrong first item");

        scheduler.advanceTimeBy(2, TimeUnit.SECONDS);

        // item 1 is now outside the 1s window
        var s2 = connectable.stream(new CompositeDisposable());

        var f2 = s2.next();

        dsp.next(2).toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertTrue(f2.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not get the second item");
        assertEquals(2, s2.current().intValue(), "s2 has the wrong second item");

        var f2b = s2.next();

        dsp.finish(null).toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertFalse(f2b.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not complete");

        // s1 still sees item 2 and the completion
        assertTrue(s1.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get the second item");
        assertEquals(2, s1.current().intValue(), "s1 has the wrong second item");

        assertFalse(s1.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not complete");

        s1.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        s2.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void replayTimedDefaultSchedulerUsesComputation() {
        var connectable = Streamable.range(1, 3).replay(10, TimeUnit.SECONDS);

        assertNotSame(connectable, Streamable.range(1, 3).replay(10, TimeUnit.SECONDS));

        connectable.connect();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void replayTimedWithEagerTruncate() {
        var connectable = Streamable.range(1, 5).replay(10, TimeUnit.SECONDS, Schedulers.trampoline(), true);

        connectable.connect();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void replaySizeAndTimeBound() throws Throwable {
        var scheduler = new TestScheduler();

        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.replay(2, 100, TimeUnit.MILLISECONDS, scheduler);

        connectable.connect();

        // manual streamers keep the whole pull chain on the test thread so the
        // buffer timestamps land on the intended virtual-time points
        var s1 = connectable.stream(new CompositeDisposable());

        var f1 = s1.next();
        dsp.next(1).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(f1.toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get the first item");
        assertEquals(1, s1.current().intValue(), "s1 has the wrong first item");

        var f1b = s1.next();
        dsp.next(2).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(f1b.toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get the second item");
        assertEquals(2, s1.current().intValue(), "s1 has the wrong second item");

        scheduler.advanceTimeBy(150, TimeUnit.MILLISECONDS);

        // items 1 and 2 are now outside the 100ms window
        var s2 = connectable.stream(new CompositeDisposable());

        var f2 = s2.next();
        dsp.next(3).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(f2.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not get the third item");
        assertEquals(3, s2.current().intValue(), "s2 has the wrong third item");

        var f2b = s2.next();
        dsp.finish(null).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertFalse(f2b.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not complete");

        // s1 retains the items it already consumed and still sees item 3
        assertTrue(s1.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get the third item");
        assertEquals(3, s1.current().intValue(), "s1 lost the third item");

        assertFalse(s1.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not complete");

        s1.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        s2.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void replayResetAllowsFreshSession() {
        var source = new CountingSource(1, 2);

        var connectable = source.replay();

        connectable.connect();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        connectable.reset();

        connectable.connect();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(2, source.subscriptions.get(), "reset() did not allow a fresh subscription");
    }

    @Test
    public void replayResetFreshOrActiveIsNoOp() {
        var connectable = Streamable.range(1, 2).replay();

        connectable.reset();

        connectable.connect();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);
    }

    @Test
    public void replayConnectConsumerReceivesDisposable() {
        var connectable = Streamable.range(1, 2).replay();

        var disposable = connectable.connect();

        assertNotNull(disposable, "connect() returned a null Disposable");
        assertFalse(disposable.isDisposed(), "The connection was already disposed");

        disposable.dispose();

        assertTrue(disposable.isDisposed(), "The connection was not disposed");
    }

    @Test
    public void replayConnectionDisposableDisposesUpstream() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.replay();

        var disposable = connectable.connect();

        var ts = connectable.test();

        ts.awaitOnSubscribe(1, TimeUnit.SECONDS);

        dsp.next(1).toCompletableFuture().join();

        disposable.dispose();

        assertTrue(disposable.isDisposed(), "The connection was not disposed");

        // the connection's streamer is gone, the push is not delivered anywhere
        assertFalse(dsp.next(2).toCompletableFuture().get(5, TimeUnit.SECONDS), "The disposed connection still received items");

        setUndeliverablesExpected(true);

        dsp.finish(null).toCompletableFuture().join();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertValues(1);
    }

    @Test
    public void replaySelectorReplaysPerSubscription() {
        var connectable = Streamable.range(1, 3).replay(v -> v.map(x -> x * 10));

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);
    }

    @Test
    public void replaySelectorBounded() {
        var connectable = Streamable.range(1, 3).replay(v -> v, 2);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void replaySelectorBoundedEagerTruncate() {
        var connectable = Streamable.range(1, 3).replay(v -> v, 2, true);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void replaySelectorTimed() {
        var connectable = Streamable.range(1, 3).replay(v -> v, 10, TimeUnit.SECONDS);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void replaySelectorTimedCustomScheduler() {
        var connectable = Streamable.range(1, 3).replay(v -> v, 10, TimeUnit.SECONDS, Schedulers.trampoline());

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void replaySelectorSizeAndTimeBound() {
        var connectable = Streamable.range(1, 3).replay(v -> v, 2, 10, TimeUnit.SECONDS);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void replaySelectorSizeAndTimeBoundCustomScheduler() {
        var connectable = Streamable.range(1, 3).replay(v -> v, 2, 10, TimeUnit.SECONDS, Schedulers.trampoline());

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void replaySelectorTimedEagerTruncate() {
        var connectable = Streamable.range(1, 3).replay(v -> v, 10, TimeUnit.SECONDS, Schedulers.trampoline(), true);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void replaySelectorSizeAndTimeBoundEagerTruncate() {
        var connectable = Streamable.range(1, 3).replay(v -> v, 2, 10, TimeUnit.SECONDS, Schedulers.trampoline(), true);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void replayRefCountConnectsAndDisconnects() {
        var source = new CountingSource(1, 2);

        var refCounted = source.replay().refCount();

        refCounted.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(1, source.subscriptions.get(), "The source was not subscribed once");

        refCounted.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(2, source.subscriptions.get(), "The connection was not renewed after all consumers finished");
    }

    @Test
    public void replayAutoConnectOnFirstSubscriber() {
        var source = new CountingSource(1, 2);

        var autoConnected = source.replay().autoConnect();

        assertEquals(0, source.subscriptions.get(), "Connected before the first subscriber");

        autoConnected.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(1, source.subscriptions.get(), "The source was not subscribed");

        autoConnected.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(1, source.subscriptions.get(), "The connection was not shared");
    }

    @Test
    public void replayAutoConnectWaitsForTheGivenSubscriberCount() {
        var source = new CountingSource(1, 2);

        var autoConnected = source.replay().autoConnect(2);

        autoConnected.stream(new CompositeDisposable());

        assertEquals(0, source.subscriptions.get(), "Connected before the second subscriber");

        autoConnected.stream(new CompositeDisposable());

        assertEquals(1, source.subscriptions.get(), "The source was not subscribed after the second subscriber");
    }

    @Test
    public void replayAutoConnectNonPositiveConnectsImmediately() {
        var source = new CountingSource(1, 2);

        var connection = new AtomicReference<Disposable>();

        var autoConnected = source.replay().autoConnect(0, connection::set);

        assertNotNull(connection.get(), "autoConnect(0, ...) did not connect immediately");

        autoConnected.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);
    }

    @Test
    public void replayBufferSizeValidation() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).replay(0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).replay(-1));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).replay(0, true));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).replay(v -> v, 0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).replay(v -> v, 0, true));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).replay(0, 10, TimeUnit.SECONDS));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).replay(0, 10, TimeUnit.SECONDS, Schedulers.trampoline()));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).replay(0, 10, TimeUnit.SECONDS, Schedulers.trampoline(), true));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).replay(v -> v, 0, 10, TimeUnit.SECONDS));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).replay(v -> v, 0, 10, TimeUnit.SECONDS, Schedulers.trampoline()));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).replay(v -> v, 0, 10, TimeUnit.SECONDS, Schedulers.trampoline(), true));
    }

    @Test
    public void replayNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(null));

        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(10, null));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(10, TimeUnit.SECONDS, null));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(10, null, Schedulers.trampoline()));

        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(1, 10, null));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(1, 10, TimeUnit.SECONDS, null));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(1, 10, null, Schedulers.trampoline()));

        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(null, 10));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(null, 10, true));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(null, 10, TimeUnit.SECONDS));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(v -> v, 10, null));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(null, 10, TimeUnit.SECONDS, Schedulers.trampoline()));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(v -> v, 10, TimeUnit.SECONDS, null));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(null, 10, TimeUnit.SECONDS, Schedulers.trampoline(), true));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(v -> v, 10, null, Schedulers.trampoline(), true));

        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(null, 1, 10, TimeUnit.SECONDS));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(v -> v, 1, 10, null));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(null, 1, 10, TimeUnit.SECONDS, Schedulers.trampoline()));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(v -> v, 1, 10, TimeUnit.SECONDS, null));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(null, 1, 10, TimeUnit.SECONDS, Schedulers.trampoline(), true));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).replay(v -> v, 1, 10, null, Schedulers.trampoline(), true));
    }

    @Test
    public void finishedConsumerDoesNotRetainReplayBuffer() throws Exception {
        var holder = finishedReplayConsumer();

        assertReclaimed(holder);
    }

    static StreamerHolder finishedReplayConsumer() throws Exception {
        Object value = new Object();
        var connectable = Streamable.just(value).replay();
        connectable.connect();
        var streamer = connectable.stream(new CompositeDisposable());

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
            assertNull(holder.value.get(), "A finished replay consumer retained its cached value");
        } finally {
            Reference.reachabilityFence(holder);
        }
    }

    @Test
    public void replaySelectorCrashBecomesFailure() {
        var connectable = Streamable.<Integer>just(1).<Integer>replay(_ -> {
            throw new TestException();
        });

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void replaySelectorNullResultBecomesFailure() {
        var connectable = Streamable.<Integer>just(1).<Integer>replay(_ -> null);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void replayHasSource() {
        var source = Streamable.range(1, 5);

        var operator = source.replay();

        assertTrue(operator instanceof HasUpstreamStreamableSource<?> huss && source == huss.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + operator);
    }

    @Test
    public void replayOnAssemblyHook() {
        var original = RxJavaPlugins.getOnConnectableStreamableAssembly();

        try {
            RxJavaPlugins.setOnConnectableStreamableAssembly(_ -> {
                throw new TestException();
            });

            assertThrows(TestException.class, () -> Streamable.range(1, 2).replay());
        } finally {
            RxJavaPlugins.setOnConnectableStreamableAssembly(original);
        }
    }

    @Test
    public void replayUpstreamErrorUnwrappedForConsumers() throws Throwable {
        var connectable = new WrappedFailureSource(new TestException()).replay();

        connectable.connect();

        var s = connectable.stream(new CompositeDisposable());

        var f = s.next().toCompletableFuture();

        var ex = assertThrows(ExecutionException.class, () -> f.get(5, TimeUnit.SECONDS));

        assertTrue(ExceptionHelper.unwrap(ex.getCause()) instanceof TestException, "Wrong exception: " + ex.getCause());

        s.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }
}
