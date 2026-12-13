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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.DisposableStreamerCancellation;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Function;

public class StreamableRepeatWhenTest extends StreamableBaseTest {

    /**
     * A source completing with a distinct run item per run; after the given number of
     * completed runs it fails with a fresh {@code TestException} per run.
     */
    static final class CompletingSource implements Streamable<Integer> {

        final AtomicInteger runs = new AtomicInteger();

        final int goodRuns;

        CompletingSource(int goodRuns) {
            this.goodRuns = goodRuns;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            var run = runs.getAndIncrement();
            if (run < goodRuns) {
                return Streamable.just(run + 1).stream(cancellation);
            }
            return Streamable.<Integer>error(new TestException("run " + run)).stream(cancellation);
        }
    }

    /**
     * A source completing every run with the 1-based run index as its single item.
     */
    static final class RunCountingSource implements Streamable<Integer> {

        final AtomicInteger runs = new AtomicInteger();

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return Streamable.just(runs.getAndIncrement() + 1).stream(cancellation);
        }
    }

    /**
     * A handler sequence whose first {@code next()} waits on a manually completed
     * gate, then yields one trigger value and completes.
     */
    static final class GatedWhen implements Streamable<Object>, Streamer<Object> {

        final CompletableFuture<Void> gate = new CompletableFuture<>();

        private int state;

        void release() {
            gate.complete(null);
        }

        @Override
        public Streamer<Object> stream(StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            if (state == 0) {
                return gate.thenApply(_ -> {
                    state = 1;
                    return true;
                });
            }
            return CompletableFuture.completedFuture(false);
        }

        @Override
        public Object current() {
            return 0L;
        }

        @Override
        public CompletionStage<Void> finish() {
            state = 2;
            return CompletableFuture.completedFuture(null);
        }
    }

    /**
     * A handler sequence counting its own pulls and completing without any trigger.
     */
    static final class PullCountingWhen implements Streamable<Object>, Streamer<Object> {

        final AtomicInteger pulls = new AtomicInteger();

        @Override
        public Streamer<Object> stream(StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            pulls.incrementAndGet();
            return CompletableFuture.completedFuture(false);
        }

        @Override
        public Object current() {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Void> finish() {
            return CompletableFuture.completedFuture(null);
        }
    }

    static <T> Throwable pullFailure(Streamer<T> streamer) throws Exception {
        try {
            streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS);
            fail("Expected the pull to fail");
            return null;
        } catch (ExecutionException ex) {
            return ex.getCause();
        }
    }

    static final Function<Streamable<Object>, Streamable<?>> IDENTITY = n -> n;

    /**
     * A handler result whose {@link #stream(StreamerCancellation)} streams the
     * notification feed twice, the second streaming hitting the unicast guard.
     */
    static final class DoubleStreamOnce implements Streamable<Object>, Streamer<Object> {

        final Streamable<Object> feed;

        DoubleStreamOnce(Streamable<Object> feed) {
            this.feed = feed;
        }

        @Override
        public Streamer<Object> stream(StreamerCancellation cancellation) {
            feed.stream(cancellation);
            return feed.stream(cancellation);
        }

        @Override
        public CompletionStage<Boolean> next() {
            return CompletableFuture.completedFuture(false);
        }

        @Override
        public Object current() {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Void> finish() {
            return CompletableFuture.completedFuture(null);
        }
    }

    @Test
    public void repeatWhenRepeatsWhileTheHandlerSignals() {
        var source = new RunCountingSource();

        source.repeatWhen(notification -> notification.take(2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        assertEquals(3, source.runs.get());
    }

    @Test
    public void repeatWhenDeliversTheExactCompletionCounts() {
        var source = new RunCountingSource();

        var received = new java.util.concurrent.CopyOnWriteArrayList<Object>();

        source.repeatWhen((Function<Streamable<Object>, Streamable<?>>) notification ->
                notification.map(item -> {
                    received.add(item);
                    return item;
                }).take(2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);

        assertEquals(List.of(0L, 1L), received);
        assertEquals(3, source.runs.get());
    }

    @Test
    public void repeatWhenHandlerCompletingImmediatelyStopsAfterTheFirstRun() {
        var source = new RunCountingSource();

        source.repeatWhen(notification -> Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);

        assertEquals(1, source.runs.get());
    }

    @Test
    public void repeatWhenUpstreamErrorBypassesTheHandler() {
        var source = new CompletingSource(1);

        var received = new java.util.concurrent.CopyOnWriteArrayList<Object>();

        source.repeatWhen((Function<Streamable<Object>, Streamable<?>>) notification ->
                notification.map(item -> {
                    received.add(item);
                    return item;
                }).take(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);

        assertEquals(List.of(0L), received);
        assertEquals(2, source.runs.get());
    }

    @Test
    public void repeatWhenHandlerFailureIsRelayed() throws Throwable {
        var canceller = DisposableStreamerCancellation.never();

        var streamer = new RunCountingSource().repeatWhen(
                notification -> Streamable.error(new IllegalStateException("handler crash")))
                .stream(canceller);

        try {
            assertTrue(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals(1, streamer.current());

            var failure = pullFailure(streamer);
            assertEquals(IllegalStateException.class, failure.getClass());
            assertEquals("handler crash", failure.getMessage());
        } finally {
            streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
            canceller.dispose();
        }
    }

    @Test
    public void repeatWhenGatedTriggerSatisfiesParkedPull() throws Throwable {
        var source = new RunCountingSource();
        var gated = new GatedWhen();

        var ts = source.repeatWhen(notification -> gated)
                .test();

        // the first run completes and the trigger pull parks on the gate
        awaitRuns(source.runs, 1);
        gated.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(2, source.runs.get());
    }

    @Test
    public void repeatWhenManualPullOrderAcrossRuns() throws Throwable {
        var counter = new AtomicInteger();

        var canceller = DisposableStreamerCancellation.never();
        var streamer = Streamable.defer(() -> {
            var run = counter.getAndIncrement();
            return Streamable.range(run * 10 + 1, 2);
        })
        .repeatWhen(notification -> notification.take(1))
        .stream(canceller);

        try {
            assertTrue(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals(1, streamer.current());
            assertTrue(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals(2, streamer.current());
            // the first run's completion is offered to the handler and one trigger comes back
            assertTrue(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals(11, streamer.current());
            assertTrue(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals(12, streamer.current());
            // the handler sequence completed, so the whole sequence completes
            assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        } finally {
            streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
            canceller.dispose();
        }

        assertEquals(2, counter.get());
    }

    @Test
    public void repeatWhenFinishSettlesAParkedTrigger() throws Throwable {
        var source = new RunCountingSource();
        var gated = new GatedWhen();
        var canceller = DisposableStreamerCancellation.never();

        var streamer = source.repeatWhen(notification -> gated)
                .stream(canceller);

        assertTrue(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(1, streamer.current());

        // the second pull exhausts the run and parks its trigger pull on the gate
        var parkedPull = streamer.next();

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();

        gated.release();
    }

    @Test
    public void repeatWhenFreshFeedPerSubscription() throws Throwable {
        var feeds = new java.util.concurrent.CopyOnWriteArrayList<Streamable<Object>>();

        Function<Streamable<Object>, Streamable<?>> handler = notification -> {
            feeds.add(notification);
            return Streamable.empty();
        };

        var streamable = new RunCountingSource().repeatWhen(handler);

        var canceller1 = DisposableStreamerCancellation.never();
        var streamer1 = streamable.stream(canceller1);
        streamer1.next().toCompletableFuture().get(5, TimeUnit.SECONDS);
        streamer1.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller1.dispose();

        var canceller2 = DisposableStreamerCancellation.never();
        var streamer2 = streamable.stream(canceller2);
        streamer2.next().toCompletableFuture().get(5, TimeUnit.SECONDS);
        streamer2.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller2.dispose();

        assertEquals(2, feeds.size());
        assertNotSame(feeds.get(0), feeds.get(1));
    }

    @Test
    public void repeatWhenUnicastGuardRejectsSecondStreaming() throws Throwable {
        Function<Streamable<Object>, Streamable<?>> handler = DoubleStreamOnce::new;

        var canceller = DisposableStreamerCancellation.never();
        var streamer = new RunCountingSource().repeatWhen(handler)
                .stream(canceller);

        assertTrue(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));

        var failure = pullFailure(streamer);
        assertTrue(failure instanceof IllegalStateException);
        assertEquals("The repeatWhen notification Streamable allows only one streaming", failure.getMessage());

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();
    }

    @Test
    public void repeatWhenNullHandlerAndResult() throws Throwable {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).repeatWhen((Function<Streamable<Object>, Streamable<?>>) null));

        var canceller = DisposableStreamerCancellation.never();

        var nullResult = new RunCountingSource().repeatWhen(
                notification -> null).stream(canceller);
        var failure1 = pullFailure(nullResult);
        assertTrue(failure1 instanceof NullPointerException);
        assertEquals("The handler returned a null Streamable", failure1.getMessage());
        nullResult.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        var crashResult = new RunCountingSource().repeatWhen(
                notification -> {
                    throw new TestException("handler");
                }).stream(canceller);
        var failure2 = pullFailure(crashResult);
        assertTrue(failure2 instanceof TestException);
        assertEquals("handler", failure2.getMessage());
        crashResult.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        canceller.dispose();
    }

    @Test
    public void repeatWhenHasSource() {
        var source = new RunCountingSource();
        var streamable = source.repeatWhen(IDENTITY);

        assertEquals(source, ((io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource<Integer>) streamable).source());
    }

    private static void awaitRuns(AtomicInteger counter, int expected) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (counter.get() < expected && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
    }
}
