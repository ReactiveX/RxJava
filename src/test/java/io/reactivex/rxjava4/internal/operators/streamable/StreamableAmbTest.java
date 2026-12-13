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

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

public class StreamableAmbTest extends StreamableBaseTest {

    /**
     * A single-item source whose first {@code next()} parks on a manually completed gate.
     * Releasing the gate either emits the item or fails with the error. Lets the test freeze
     * a source mid-pull so the amb arbitration is deterministic.
     */
    static final class GatedSource implements Streamable<Integer>, Streamer<Integer> {

        final CompletableFuture<Void> gate = new CompletableFuture<>();

        final AtomicBoolean subscribed = new AtomicBoolean();

        final AtomicBoolean disposed = new AtomicBoolean();

        final AtomicBoolean finished = new AtomicBoolean();

        private final Integer item;

        private final RuntimeException error;

        private boolean firstPull = true;

        GatedSource(Integer item, RuntimeException error) {
            this.item = item;
            this.error = error;
        }

        void release() {
            gate.complete(null);
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            subscribed.set(true);
            cancellation.add(Disposable.fromRunnable(() -> {
                disposed.set(true);
                gate.completeExceptionally(new CancellationException());
            }));
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            if (firstPull) {
                return gate.thenApply(_ -> {
                    firstPull = false;
                    if (error != null) {
                        throw error;
                    }
                    return true;
                });
            }
            return Streamer.NEXT_FALSE;
        }

        @Override
        public Integer current() {
            return item;
        }

        @Override
        public CompletionStage<Void> finish() {
            finished.set(true);
            return Streamer.FINISHED;
        }
    }

    private static boolean await(BooleanSupplier condition) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        return condition.getAsBoolean();
    }

    @Test
    public void firstWins() throws Throwable {
        Streamable.amb(List.of(Streamable.range(1, 5), Streamable.range(10, 5)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void firstWinsRestNotSubscribed() throws Throwable {
        var second = new GatedSource(10, null);

        Streamable.amb(List.of(Streamable.range(1, 5), second))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);

        assertFalse(second.disposed.get(), "The second source must not be subscribed at all");
        assertFalse(second.finished.get(), "The second source must not be finished");
    }

    @Test
    public void emptyFirstWins() throws Throwable {
        Streamable.amb(List.of(Streamable.empty(), Streamable.range(10, 5)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void firstItemWinsOverEmptySecond() throws Throwable {
        Streamable.amb(List.of(Streamable.range(1, 5), Streamable.empty()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void errorFirstWins() throws Throwable {
        Streamable.amb(List.of(Streamable.error(new TestException()), Streamable.range(10, 5)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void emptyIterable() throws Throwable {
        Streamable.<Streamable<Integer>>amb(List.of())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void singleSourcePassthrough() throws Throwable {
        Streamable.amb(List.of(Streamable.range(1, 3)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void nullElementFails() throws Throwable {
        List<Streamable<Integer>> sources = Arrays.asList(Streamable.range(1, 2), null);
        Streamable.amb(sources)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void nullIterableThrows() {
        assertThrows(NullPointerException.class, () -> Streamable.amb(null));
    }

    @Test
    public void ambArrayNullArrayThrows() {
        assertThrows(NullPointerException.class, () -> Streamable.<Integer>ambArray((Streamable<Integer>[]) null));
    }

    @Test
    public void ambArrayNullElementFails() throws Throwable {
        Streamable.<Integer>ambArray(Streamable.range(1, 2), null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void ambArrayFirstWins() throws Throwable {
        Streamable.ambArray(Streamable.range(1, 3), Streamable.range(10, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void ambWithFirstWins() throws Throwable {
        Streamable.range(1, 3)
        .ambWith(Streamable.range(10, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void ambWithSecondWinsWhenFirstNeverSignals() throws Throwable {
        var first = new GatedSource(1, null);

        Streamable.defer(() -> first)
        .ambWith(Streamable.range(10, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 12);

        assertTrue(await(first.disposed::get), "The losing source must be disposed on the win");
        first.release();
        assertTrue(await(first.finished::get), "The losing source must be finished on its staged item");
    }

    @Test
    public void loserItemDropped() throws Throwable {
        var first = new GatedSource(1, null);

        Streamable.defer(() -> first)
        .ambWith(Streamable.range(10, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 12);

        first.release();

        assertTrue(await(first.finished::get), "The loser must be finished once its item staged");
    }

    @Test
    public void loserCancelledPullSettlesSilently() throws Throwable {
        var first = new GatedSource(1, new TestException());
        var reported = new java.util.ArrayList<Throwable>();
        var oldHandler = RxJavaPlugins.getErrorHandler();
        RxJavaPlugins.setErrorHandler(reported::add);
        try {
            Streamable.defer(() -> first)
            .ambWith(Streamable.range(10, 3))
            .test()
            .awaitDone(5, TimeUnit.SECONDS)
            .assertResult(10, 11, 12);

            first.release();

            assertTrue(await(first.finished::get), "The losing source must be finished");
            assertTrue(await(first.disposed::get), "The losing source must be disposed");
            assertTrue(reported.isEmpty(),
                    "The cancelled loser pull must not surface the error: " + reported);
        } finally {
            RxJavaPlugins.setErrorHandler(oldHandler);
        }
    }

    @Test
    public void errorSecondNotSubscribedWhenFirstWinsSync() throws Throwable {
        // both sources settle synchronously; the second one fails but loses the
        // subscription-order arbitration, so its error is undeliverable
        var reported = new java.util.ArrayList<Throwable>();
        var oldHandler = RxJavaPlugins.getErrorHandler();
        RxJavaPlugins.setErrorHandler(reported::add);
        try {
            Streamable.ambArray(Streamable.range(1, 3), Streamable.error(new TestException()))
            .test()
            .awaitDone(5, TimeUnit.SECONDS)
            .assertResult(1, 2, 3);

            assertTrue(reported.isEmpty(),
                    "The loser is never subscribed, so no error can surface: " + reported);
        } finally {
            RxJavaPlugins.setErrorHandler(oldHandler);
        }
    }

    @Test
    public void asyncBothGatedSecondReleasedFirst() throws Throwable {
        var first = new GatedSource(1, null);
        var second = new GatedSource(10, null);

        var ts = Streamable.defer(() -> first)
        .ambWith(Streamable.defer(() -> second))
        .test();

        assertTrue(await(() -> first.subscribed.get() && second.subscribed.get()),
                "Both sources must be subscribed for the race");

        second.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10);

        assertTrue(await(first.disposed::get), "The losing source must be disposed on the win");
        first.release();
        assertTrue(await(first.finished::get), "The losing source must be finished on its staged item");
        assertTrue(await(second.finished::get), "The winner must be finished after exhausting");
    }

    @Test
    public void winnerItemsRelayedAcrossPulls() throws Throwable {
        var first = new GatedSource(1, null);

        Streamable.ambArray(Streamable.range(1, 5), first)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5)
        .assertComplete();
    }

    @Test
    public void ambWithResubscribesFresh() throws Throwable {
        var amb = Streamable.range(1, 3).ambWith(Streamable.range(10, 3));

        amb.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2, 3);
        amb.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2, 3);
    }

    @Test
    public void finishCancelsPendingRace() throws Throwable {
        var first = new GatedSource(1, null);
        var second = new GatedSource(10, null);

        var source = Streamable.defer(() -> first)
                .ambWith(Streamable.defer(() -> second));

        var cancellation = new CompositeDisposable();
        var streamer = source.stream(cancellation);

        var stage = streamer.next();
        assertFalse(stage.toCompletableFuture().isDone(), "No winner decided yet");

        cancellation.dispose();

        assertThrows(CancellationException.class, () -> stage.toCompletableFuture().join());

        streamer.awaitFinish();
        assertTrue(first.finished.get() || first.disposed.get(), "The first source must be cleaned up");
        assertTrue(second.finished.get() || second.disposed.get(), "The second source must be cleaned up");
    }
}
