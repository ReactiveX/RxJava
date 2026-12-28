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

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.MissingBackpressureException;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;
import io.reactivex.rxjava4.processors.DispatchStreamProcessor;

public class StreamablePublishTest extends StreamableBaseTest {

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

        int state;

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

    @Test
    public void publishConnectThenConsume() {
        var source = new CountingSource(1, 2, 3);

        var connectable = source.publish();

        connectable.connect();

        assertEquals(0, source.pulls.get(), "The upstream was pulled without downstream demand");

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void publishSharesSingleSubscription() {
        var source = new CountingSource(1, 2, 3);

        var connectable = source.publish();

        connectable.connect();

        // the first consumer consumes the whole session
        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        // the session terminated; the next consumer still runs on the same
        // (shared) subscription and receives only the completion
        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();

        assertEquals(1, source.subscriptions.get(), "The source was subscribed multiple times");
    }

    @Test
    public void publishMulticastOneUpstreamPullServesAllConsumers() throws Throwable {
        var source = new CountingSource(1, 2, 3);

        var connectable = source.publish();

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
    public void finishedConsumerDoesNotRetainPublishedValue() throws Exception {
        var holder = finishedPublishConsumer();

        assertReclaimed(holder);
    }

    @Test
    public void repeatedFinishIsIdempotent() throws Exception {
        var connectable = Streamable.just(1).publish();
        connectable.connect();
        var cancellation = new CompositeDisposable();
        var streamer = connectable.stream(cancellation);

        assertTrue(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(1, streamer.current());
        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        cancellation.dispose();
        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void finishWithParkedPullRemovesCancelHook() throws Exception {
        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.publish();
        connectable.connect();

        var cancellation = new CompositeDisposable();
        var streamer = connectable.stream(cancellation);

        // park a pull with no items available, which registers the cancel hook
        streamer.next();
        assertEquals(1, cancellation.size());

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertEquals(0, cancellation.size(), "finish did not remove the cancel hook");
        cancellation.dispose();
        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void publishRealizationFailurePropagatesAndRetries() {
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

        var connectable = source.publish();

        assertThrows(TestException.class, () -> connectable.connect());

        connectable.connect();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(2, attempts.get());
    }

    @Test
    public void cancelWithParkedPullCompletesExceptionally() throws Exception {
        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.publish();
        connectable.connect();

        var cancellation = new CompositeDisposable();
        var streamer = connectable.stream(cancellation);

        var pull = streamer.next().toCompletableFuture();
        assertEquals(1, cancellation.size(), "The parked pull did not register a cancel hook");

        cancellation.dispose();

        Throwable failure;
        try {
            pull.get(5, TimeUnit.SECONDS);
            fail("Expected the parked pull to complete exceptionally");
            failure = null;
        } catch (ExecutionException ex) {
            failure = ex.getCause();
        } catch (CancellationException ex) {
            failure = ex;
        }
        assertTrue(failure instanceof CancellationException, "Expected CancellationException but got " + failure);

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void finishBeforeFirstPull() throws Exception {
        var connectable = Streamable.just(1).publish();
        connectable.connect();

        var streamer = connectable.stream(new CompositeDisposable());

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
    }

    static StreamerHolder finishedPublishConsumer() throws Exception {
        Object value = new Object();
        var connectable = Streamable.just(value).publish();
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
            assertNull(holder.value.get(), "A finished publish consumer retained its published value");
        } finally {
            Reference.reachabilityFence(holder);
        }
    }

    @Test
    public void publishLateConsumerDoesNotReplayItems() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.publish();

        connectable.connect();

        var s1 = connectable.stream(new CompositeDisposable());

        // s1 consumes items 1 and 2
        for (int i = 1; i <= 2; i++) {
            var f = s1.next();
            dsp.next(i).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(f.toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get item " + i);
            assertEquals(i, s1.current().intValue(), "s1 has the wrong item " + i);
        }

        // s2 joins mid-stream: publish does not replay the past items
        var s2 = connectable.stream(new CompositeDisposable());

        var f2 = s2.next();
        dsp.next(3).toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertTrue(f2.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not get the new item");
        assertEquals(3, s2.current().intValue(), "s2 did not start at the current position");

        var f2b = s2.next();
        dsp.finish(null).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertFalse(f2b.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not complete");

        // s1 still sees item 3 and the completion
        var f1 = s1.next();
        assertTrue(f1.toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get the third item");
        assertEquals(3, s1.current().intValue(), "s1 lost the third item");

        assertFalse(s1.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not complete");

        s1.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        s2.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void publishConsumerRegisteredBeforeConnectGetsEverything() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.publish();

        var s = connectable.stream(new CompositeDisposable());

        connectable.connect();

        for (int i = 1; i <= 3; i++) {
            var f = s.next();
            dsp.next(i).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(f.toCompletableFuture().get(5, TimeUnit.SECONDS), "s did not get item " + i);
            assertEquals(i, s.current().intValue(), "s has the wrong item " + i);
        }

        var f = s.next();
        dsp.finish(null).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertFalse(f.toCompletableFuture().get(5, TimeUnit.SECONDS), "s did not complete");

        s.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void publishBeforeConnectParksPull() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.publish();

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
    public void publishLateConsumerAfterTerminalGetsTerminalOnly() {
        var connectable = Streamable.range(1, 3).publish();

        connectable.connect();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        // the session has terminated: a late consumer receives only the
        // completion, none of the past items
        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void publishErrorRelayedToEveryPull() {
        var connectable = Streamable.<Integer>error(new TestException()).publish();

        connectable.connect();

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void publishUpstreamErrorUnwrappedForConsumers() throws Throwable {
        var connectable = new WrappedFailureSource(new TestException()).publish();

        connectable.connect();

        var s = connectable.stream(new CompositeDisposable());

        var f = s.next().toCompletableFuture();

        var ex = assertThrows(ExecutionException.class, () -> f.get(5, TimeUnit.SECONDS));

        assertTrue(ExceptionHelper.unwrap(ex.getCause()) instanceof TestException, "Wrong exception: " + ex.getCause());

        s.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void publishWindowOverflowsWithLaggingConsumer() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.publish(2);

        connectable.connect();

        // s1 consumes item 1 then stalls
        var s1 = connectable.stream(new CompositeDisposable());

        var f1 = s1.next();
        dsp.next(1).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(f1.toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get the first item");
        assertEquals(1, s1.current().intValue(), "s1 has the wrong first item");

        // s2 runs ahead; items 2 and 3 fill the size-2 window pending for s1,
        // then pulling item 4 overflows it and fails the whole multicast,
        // mirroring FlowablePublish's bounded queue behavior
        var s2 = connectable.stream(new CompositeDisposable());

        for (int i = 2; i <= 3; i++) {
            var f = s2.next();
            dsp.next(i).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(f.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not get item " + i);
            assertEquals(i, s2.current().intValue(), "s2 has the wrong item " + i);
        }

        var f2b = s2.next();
        dsp.next(4).toCompletableFuture().get(5, TimeUnit.SECONDS);

        var ex2 = assertThrows(ExecutionException.class, () -> f2b.toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ExceptionHelper.unwrap(ex2.getCause()) instanceof MissingBackpressureException,
                "s2 got the wrong overflow failure: " + ex2.getCause());

        // the stalled s1 receives the multicast-wide failure too
        var ex1 = assertThrows(ExecutionException.class, () -> s1.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ExceptionHelper.unwrap(ex1.getCause()) instanceof MissingBackpressureException,
                "s1 got the wrong overflow failure: " + ex1.getCause());

        s1.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        s2.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        setUndeliverablesExpected(true);
    }

    @Test
    public void publishWindowToleratesConsumersInRange() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.publish(2);

        connectable.connect();

        // both consumers stay in lockstep: no overflow is triggered
        var s1 = connectable.stream(new CompositeDisposable());
        var s2 = connectable.stream(new CompositeDisposable());

        for (int i = 1; i <= 3; i++) {
            var f1 = s1.next();
            var f2 = s2.next();
            dsp.next(i).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(f1.toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get item " + i);
            assertTrue(f2.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not get item " + i);
            assertEquals(i, s1.current().intValue(), "s1 has the wrong item " + i);
            assertEquals(i, s2.current().intValue(), "s2 has the wrong item " + i);
        }

        var f1 = s1.next();
        dsp.finish(null).toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertFalse(f1.toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not complete");

        assertFalse(s2.next().toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not complete");

        s1.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        s2.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void publishConnectionDisposableDisposesUpstream() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var connectable = dsp.publish();

        var disposable = connectable.connect();

        var s = connectable.stream(new CompositeDisposable());

        var f = s.next();
        dsp.next(1).toCompletableFuture().join();

        assertTrue(f.toCompletableFuture().get(5, TimeUnit.SECONDS), "s did not get the first item");

        disposable.dispose();

        assertTrue(disposable.isDisposed(), "The connection was not disposed");

        // the connection's streamer is gone, the push is not delivered anywhere
        assertFalse(dsp.next(2).toCompletableFuture().get(5, TimeUnit.SECONDS), "The disposed connection still received items");

        setUndeliverablesExpected(true);

        dsp.finish(null).toCompletableFuture().join();

        s.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void publishResetAllowsFreshSession() {
        var source = new CountingSource(1, 2);

        var connectable = source.publish();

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
    public void publishSelectorRunsPerSubscription() {
        var connectable = Streamable.range(1, 3).publish(v -> v.map(x -> x * 10));

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);
    }

    @Test
    public void publishSelectorWithPrefetch() {
        var connectable = Streamable.range(1, 3).publish(v -> v, 4);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void publishSelectorCrashBecomesFailure() {
        var connectable = Streamable.<Integer>just(1).<Integer>publish(_ -> {
            throw new TestException();
        });

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void publishSelectorNullResultBecomesFailure() {
        var connectable = Streamable.<Integer>just(1).<Integer>publish(_ -> null);

        connectable.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void shareSharesSingleSubscriptionAndRenews() {
        var source = new CountingSource(1, 2);

        var shared = source.share();

        shared.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(1, source.subscriptions.get(), "The source was not subscribed once");

        shared.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(2, source.subscriptions.get(), "The connection was not renewed after all consumers finished");
    }

    @Test
    public void shareMulticastsConcurrentConsumers() throws Throwable {
        var source = new CountingSource(1, 2, 3);

        var shared = source.share();

        var s1 = shared.stream(new CompositeDisposable());
        var s2 = shared.stream(new CompositeDisposable());

        var f1 = s1.next();
        var f2 = s2.next();

        assertTrue(f1.toCompletableFuture().get(5, TimeUnit.SECONDS), "s1 did not get an item");
        assertTrue(f2.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not get an item");
        assertEquals(1, s1.current().intValue(), "s1 has the wrong item");
        assertEquals(1, s2.current().intValue(), "s2 has the wrong item");

        assertEquals(1, source.subscriptions.get(), "The source was subscribed multiple times");
        assertEquals(1, source.pulls.get(), "The upstream was pulled more than once for the same item");

        s1.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        var f2b = s2.next();
        assertTrue(f2b.toCompletableFuture().get(5, TimeUnit.SECONDS), "s2 did not get the second item");
        assertEquals(2, s2.current().intValue(), "s2 has the wrong second item");

        s2.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test
    public void publishBufferSizeValidation() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).publish(0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).publish(-1));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).publish(v -> v, 0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 2).publish(v -> v, -1));
    }

    @Test
    public void publishNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).publish(null));
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 2).publish(null, 1));
    }

    @Test
    public void publishHasSource() {
        var source = Streamable.range(1, 5);

        var operator = source.publish();

        assertTrue(operator instanceof HasUpstreamStreamableSource<?> huss && source == huss.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + operator);
    }

    @Test
    public void publishOnAssemblyHook() {
        var original = RxJavaPlugins.getOnConnectableStreamableAssembly();

        try {
            RxJavaPlugins.setOnConnectableStreamableAssembly(_ -> {
                throw new TestException();
            });

            assertThrows(TestException.class, () -> Streamable.range(1, 2).publish());
        } finally {
            RxJavaPlugins.setOnConnectableStreamableAssembly(original);
        }
    }
}
