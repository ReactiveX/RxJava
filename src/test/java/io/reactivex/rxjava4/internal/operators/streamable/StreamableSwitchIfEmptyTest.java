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
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableSwitchIfEmptyTest extends StreamableBaseTest {

    /**
     * A main source whose first pull parks on a stage the test completes manually; its
     * finish() is inert and does not end that pull, like a source parked on an external gate.
     */
    static final class ManualMain implements Streamable<Integer> {

        final CompletableFuture<Boolean> gate = new CompletableFuture<>();

        final AtomicInteger finishes = new AtomicInteger();

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return new MainStreamer();
        }

        void settleEmpty() {
            gate.complete(false);
        }

        final class MainStreamer implements Streamer<Integer> {

            @Override
            public CompletionStage<Boolean> next() {
                return gate;
            }

            @Override
            public Integer current() {
                return 1;
            }

            @Override
            public CompletionStage<Void> finish() {
                finishes.incrementAndGet();
                return Streamer.FINISHED;
            }
        }
    }

    /**
     * A fallback that counts its subscriptions and parks its pull forever, like a
     * source waiting on an external gate.
     */
    static final class GatedFallback implements Streamable<Integer> {

        final AtomicInteger subscriptions = new AtomicInteger();

        final AtomicBoolean finished = new AtomicBoolean();

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            subscriptions.incrementAndGet();
            return new FallbackStreamer();
        }

        final class FallbackStreamer implements Streamer<Integer> {

            @Override
            public CompletionStage<Boolean> next() {
                return new CompletableFuture<>();
            }

            @Override
            public Integer current() {
                return 10;
            }

            @Override
            public CompletionStage<Void> finish() {
                finished.set(true);
                return Streamer.FINISHED;
            }
        }
    }

    /// The failure of a completed stage.
    static Throwable failureOf(CompletionStage<?> stage) throws Exception {
        try {
            stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException ex) {
            return ex.getCause();
        } catch (CancellationException ex) {
            return ex;
        }
        throw new AssertionError("expected the stage to fail");
    }

    @Test
    public void emptySettleAfterFinishDoesNotSubscribeFallback() throws Exception {
        var main = new ManualMain();
        var fallback = new GatedFallback();

        var streamer = main.switchIfEmpty(fallback).stream(new CompositeDisposable());

        var pull = streamer.next().toCompletableFuture();

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        main.settleEmpty();

        assertEquals(0, fallback.subscriptions.get(), "The fallback must not be subscribed after the sequence ended");
        assertTrue(pull.isCompletedExceptionally(), "The pull parked at the end must be released exceptionally");
        assertInstanceOf(CancellationException.class, failureOf(pull));
    }

    @Test
    public void emptySettleAfterDisposeDoesNotSubscribeFallback() throws Exception {
        var main = new ManualMain();
        var fallback = new GatedFallback();

        var canceller = new CompositeDisposable();
        var streamer = main.switchIfEmpty(fallback).stream(canceller);

        var pull = streamer.next().toCompletableFuture();

        canceller.dispose();

        main.settleEmpty();

        assertEquals(0, fallback.subscriptions.get(), "The fallback must not be subscribed after cancellation");
        assertTrue(pull.isCompletedExceptionally(), "The pull parked at cancellation must be released exceptionally");
        assertInstanceOf(CancellationException.class, failureOf(pull));

        // a pull arriving after the cancellation alone also fails fast
        assertInstanceOf(CancellationException.class, failureOf(streamer.next()));
        assertEquals(0, fallback.subscriptions.get());
    }

    @Test
    public void finishThenDisposeCornersAreAbsorbed() throws Exception {
        var main = new ManualMain();
        var fallback = new GatedFallback();

        var canceller = new CompositeDisposable();
        var streamer = main.switchIfEmpty(fallback).stream(canceller);

        var pull = streamer.next().toCompletableFuture();

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();

        main.settleEmpty();

        assertEquals(0, fallback.subscriptions.get(), "The fallback must not be subscribed after the end and cancellation");
        assertTrue(pull.isCompletedExceptionally(), "The pull parked at the end must be released exceptionally");
        assertInstanceOf(CancellationException.class, failureOf(pull));

        // a pull arriving after both the end and the cancellation also fails fast
        assertInstanceOf(CancellationException.class, failureOf(streamer.next()));
        assertEquals(0, fallback.subscriptions.get());
    }

    @Test
    public void pullAfterFinishFailsImmediately() throws Exception {
        var main = new ManualMain();
        var fallback = new GatedFallback();

        var streamer = main.switchIfEmpty(fallback).stream(new CompositeDisposable());

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        var pull = streamer.next();

        assertInstanceOf(CancellationException.class, failureOf(pull));
        assertEquals(0, fallback.subscriptions.get());
    }

    @Test
    public void passthrough() throws Throwable {
        Streamable.range(1, 5)
        .switchIfEmpty(Streamable.just(0))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void passthroughNoOtherPull() throws Throwable {
        var pulls = new AtomicInteger();

        Streamable.range(1, 5)
        .switchIfEmpty(Streamable.defer(() -> {
            pulls.incrementAndGet();
            return Streamable.just(0);
        }))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);

        assertEquals(0, pulls.get());
    }

    @Test
    public void passthroughError() throws Throwable {
        Streamable.error(new TestException())
        .switchIfEmpty(Streamable.just(0))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void mainEmptyOtherSingle() throws Throwable {
        Streamable.empty()
        .switchIfEmpty(Streamable.just(10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10);
    }

    @Test
    public void mainEmptyOtherRange() throws Throwable {
        Streamable.empty()
        .switchIfEmpty(Streamable.range(1, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void mainEmptyOtherError() throws Throwable {
        Streamable.empty()
        .switchIfEmpty(Streamable.error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void mainEmptyOtherEmpty() throws Throwable {
        Streamable.empty()
        .switchIfEmpty(Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void mainEmptyOtherPartialError() throws Throwable {
        Streamable.empty()
        .switchIfEmpty(Streamable.just(1).concatWith(Streamable.error(new TestException())))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void mainErrorOtherNotPulled() throws Throwable {
        var pulls = new AtomicInteger();

        Streamable.error(new TestException())
        .switchIfEmpty(Streamable.defer(() -> {
            pulls.incrementAndGet();
            return Streamable.just(0);
        }))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertEquals(0, pulls.get());
    }

    @Test
    public void defaultIfEmptyPassthrough() throws Throwable {
        Streamable.range(1, 5)
        .defaultIfEmpty(0)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void defaultIfEmptyOnEmpty() throws Throwable {
        Streamable.empty()
        .defaultIfEmpty(42)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(42);
    }

    @Test
    public void defaultIfEmptyError() throws Throwable {
        Streamable.error(new TestException())
        .defaultIfEmpty(42)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }
}
