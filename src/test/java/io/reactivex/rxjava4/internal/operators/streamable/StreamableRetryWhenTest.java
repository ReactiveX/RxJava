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

public class StreamableRetryWhenTest extends StreamableBaseTest {

    /**
     * A source failing with a distinct {@code TestException} per run; after the
     * given number of failed runs it serves one item per run index and completes.
     */
    static final class FlakySource implements Streamable<Integer> {

        final AtomicInteger runs = new AtomicInteger();

        final int failures;

        final List<TestException> failuresSeen = new java.util.concurrent.CopyOnWriteArrayList<>();

        FlakySource(int failures) {
            this.failures = failures;
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            var run = runs.getAndIncrement();
            if (run < failures) {
                var ex = new TestException("run " + run);
                failuresSeen.add(ex);
                return Streamable.<Integer>error(ex).stream(cancellation);
            }
            return Streamable.just(run).stream(cancellation);
        }
    }

    /**
     * A handler sequence whose first {@code next()} waits on a manually completed
     * gate, then yields one trigger value and completes.
     */
    static final class GatedWhen implements Streamable<Throwable>, Streamer<Throwable> {

        final CompletableFuture<Void> gate = new CompletableFuture<>();

        private int state;

        void release() {
            gate.complete(null);
        }

        @Override
        public Streamer<Throwable> stream(StreamerCancellation cancellation) {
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
        public Throwable current() {
            return new TestException("trigger");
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
    static final class PullCountingWhen implements Streamable<Throwable>, Streamer<Throwable> {

        final AtomicInteger pulls = new AtomicInteger();

        @Override
        public Streamer<Throwable> stream(StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            pulls.incrementAndGet();
            return CompletableFuture.completedFuture(false);
        }

        @Override
        public Throwable current() {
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

    static final Function<Streamable<Throwable>, Streamable<?>> IDENTITY = n -> n;

    /**
     * A handler result whose {@link #stream(StreamerCancellation)} streams the
     * notification feed twice, the second streaming hitting the unicast guard.
     */
    static final class DoubleStreamOnce implements Streamable<Throwable>, Streamer<Throwable> {

        final Streamable<Throwable> feed;

        DoubleStreamOnce(Streamable<Throwable> feed) {
            this.feed = feed;
        }

        @Override
        public Streamer<Throwable> stream(StreamerCancellation cancellation) {
            feed.stream(cancellation);
            return feed.stream(cancellation);
        }

        @Override
        public CompletionStage<Boolean> next() {
            return CompletableFuture.completedFuture(false);
        }

        @Override
        public Throwable current() {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Void> finish() {
            return CompletableFuture.completedFuture(null);
        }
    }

    @Test
    public void retryWhenRetriesUntilSourceSucceeds() {
        var source = new FlakySource(2);

        source.retryWhen(IDENTITY)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2);

        assertEquals(3, source.runs.get());
    }

    @Test
    public void retryWhenDeliversTheExactFailureInstances() {
        var source = new FlakySource(2);

        var received = new java.util.concurrent.CopyOnWriteArrayList<Throwable>();

        source.retryWhen((Function<Streamable<Throwable>, Streamable<?>>) notification ->
                notification.map(item -> {
                    received.add(item);
                    return item;
                }))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2);

        assertEquals(source.failuresSeen, received);
    }

    @Test
    public void retryWhenHandlerCompletingSwallowsTheError() {
        Streamable.<Integer>error(new TestException()).retryWhen(
                notification -> Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void retryWhenHandlerFailureIsRelayed() throws Throwable {
        var canceller = DisposableStreamerCancellation.never();

        var streamer = Streamable.<Integer>error(new TestException()).retryWhen(
                notification -> Streamable.error(new IllegalStateException("handler crash")))
                .stream(canceller);

        try {
            var failure = pullFailure(streamer);
            assertEquals(IllegalStateException.class, failure.getClass());
            assertEquals("handler crash", failure.getMessage());
        } finally {
            streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
            canceller.dispose();
        }
    }

    @Test
    public void retryWhenGatedTriggerSatisfiesParkedPull() throws Throwable {
        var source = new FlakySource(1);
        var gated = new GatedWhen();

        var ts = source.retryWhen(notification -> gated)
                .test();

        // the first run fails and the trigger pull parks on the gate
        awaitRuns(source.runs, 1);
        gated.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);

        assertEquals(2, source.runs.get());
    }

    @Test
    public void retryWhenSuccessfulSourceNeverConsultsTheHandler() {
        var when = new PullCountingWhen();

        Streamable.just(1)
        .retryWhen(notification -> when)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);

        assertEquals(0, when.pulls.get(), "A successful run must not pull the handler sequence");
    }

    @Test
    public void retryWhenFreshFeedPerSubscription() throws Throwable {
        var feeds = new java.util.concurrent.CopyOnWriteArrayList<Streamable<Throwable>>();

        Function<Streamable<Throwable>, Streamable<?>> handler = notification -> {
            feeds.add(notification);
            return Streamable.empty();
        };

        var source = Streamable.<Integer>error(new TestException());
        var streamable = source.retryWhen(handler);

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
    public void retryWhenUnicastGuardRejectsSecondStreaming() throws Throwable {
        Function<Streamable<Throwable>, Streamable<?>> handler = DoubleStreamOnce::new;

        var canceller = DisposableStreamerCancellation.never();
        var streamer = Streamable.<Integer>error(new TestException()).retryWhen(handler)
                .stream(canceller);

        var failure = pullFailure(streamer);
        assertTrue(failure instanceof IllegalStateException);
        assertEquals("The retryWhen notification Streamable allows only one streaming", failure.getMessage());

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();
    }

    @Test
    public void retryWhenFinishSettlesAParkedTrigger() throws Throwable {
        var source = new FlakySource(1);
        var gated = new GatedWhen();
        var canceller = DisposableStreamerCancellation.never();

        var streamer = source.retryWhen(notification -> gated)
                .stream(canceller);

        var pull = streamer.next();
        awaitRuns(source.runs, 1);

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();

        gated.release();
    }

    @Test
    public void retryWhenNullHandlerAndResult() throws Throwable {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).retryWhen((Function<Streamable<Throwable>, Streamable<?>>) null));

        var canceller = DisposableStreamerCancellation.never();

        var nullResult = Streamable.<Integer>error(new TestException()).retryWhen(
                notification -> null).stream(canceller);
        var failure1 = pullFailure(nullResult);
        assertTrue(failure1 instanceof NullPointerException);
        assertEquals("The handler returned a null Streamable", failure1.getMessage());
        nullResult.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        var crashResult = Streamable.<Integer>error(new TestException()).retryWhen(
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
    public void retryWhenHasSource() {
        var source = Streamable.<Integer>error(new TestException());
        var streamable = source.retryWhen(IDENTITY);

        assertEquals(source, ((io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource<Integer>) streamable).source());
    }

    private static void awaitRuns(AtomicInteger counter, int expected) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (counter.get() < expected && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
    }
}
