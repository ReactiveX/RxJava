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

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.ErrorMode;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Function;

public class StreamableSwitchMapTest extends StreamableBaseTest {

    /**
     * An inner source whose first {@code next()} parks on a manually completed gate.
     * Releasing the gate emits one item; the next pull terminates the source.
     */
    static final class GatedInner implements Streamable<Integer>, Streamer<Integer> {

        final CompletableFuture<Void> gate = new CompletableFuture<>();

        final AtomicBoolean subscribed = new AtomicBoolean();

        final AtomicBoolean nextCalled = new AtomicBoolean();

        final AtomicBoolean settleOnCancel = new AtomicBoolean(true);

        final AtomicBoolean disposed = new AtomicBoolean();

        final AtomicBoolean finished = new AtomicBoolean();

        private final int item;

        private int state;

        GatedInner(int item) {
            this.item = item;
        }

        void release() {
            gate.complete(null);
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            subscribed.set(true);
            cancellation.add(Disposable.fromRunnable(() -> {
                disposed.set(true);
                if (settleOnCancel.get()) {
                    gate.completeExceptionally(new CancellationException());
                }
            }));
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            if (state == 0) {
                nextCalled.set(true);
                return gate.thenApply(_ -> {
                    state = 1;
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

    /**
     * An outer source that emits the given item indices one by one, each emission and the
     * final completion gated separately. An optional terminal error replaces the completion.
     */
    static final class GatedOuter implements Streamable<Integer>, Streamer<Integer> {

        final List<Streamable<Integer>> inners;

        final List<CompletableFuture<Void>> gates = new java.util.ArrayList<>();

        final RuntimeException terminalError;

        private int index;

        GatedOuter(RuntimeException terminalError, Streamable<Integer>... inners) {
            this.inners = List.of(inners);
            this.terminalError = terminalError;
            for (int i = 0; i <= this.inners.size(); i++) {
                gates.add(new CompletableFuture<>());
            }
        }

        void release(int i) {
            gates.get(i).complete(null);
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            var gate = gates.get(index);
            return gate.thenApply(_ -> {
                index++;
                if (index == inners.size() + 1 && terminalError != null) {
                    throw terminalError;
                }
                return index <= inners.size();
            });
        }

        @Override
        public Integer current() {
            return index;
        }

        @Override
        public CompletionStage<Void> finish() {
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
    public void syncOuterAndInnersRelayInOrder() throws Throwable {
        Streamable.range(1, 2)
        .switchMap(v -> v == 1 ? Streamable.range(1, 3) : Streamable.range(10, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 10, 11, 12);
    }

    @Test
    public void allInnersRelayedUnderOuterLookAhead() throws Throwable {
        // more emissions arrive than the downstream pulls during the look-ahead: none of
        // them may be dropped
        Streamable.range(1, 4)
        .switchMap(v -> Streamable.range(v * 10, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31, 40, 41);
    }

    @Test
    public void emptyOuter() throws Throwable {
        Streamable.<Integer>empty()
        .switchMap(v -> Streamable.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void emptyInnerSkipped() throws Throwable {
        Streamable.range(1, 2)
        .switchMap(v -> v == 1 ? Streamable.empty() : Streamable.range(10, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11);
    }

    @Test
    public void outerCompletesWhileInnerActive() throws Throwable {
        Streamable.just(1)
        .switchMap(v -> Streamable.range(1, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void mapperReturnsNullFails() throws Throwable {
        Streamable.range(1, 2)
        .switchMap(v -> (Streamable<Integer>) null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void mapperCrashFails() throws Throwable {
        Streamable.range(1, 2)
        .switchMap((Function<Integer, Streamable<Integer>>) v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void nullMapperThrows() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).switchMap(null));
    }

    @Test
    public void nullConfigThrows() {
        assertThrows(NullPointerException.class,
                () -> Streamable.just(1).switchMap(v -> Streamable.just(v), (StandardBufferedConfig) null));
    }

    @Test
    public void switchCancelsPendingInner() throws Throwable {
        var first = new GatedInner(1);
        var outer = new GatedOuter(null, first, Streamable.range(10, 3));

        var ts = Streamable.defer(() -> outer)
        .switchMap(v -> v == 1 ? first : Streamable.range(10, 3))
        .test();

        outer.release(0);
        assertTrue(await(first.subscribed::get), "The first inner must be started");

        outer.release(1);

        assertTrue(await(first.disposed::get), "The switched-away inner must be disposed");
        assertTrue(await(first.finished::get), "The switched-away inner must be finished");

        outer.release(2);

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 12);
    }

    @Test
    public void gatedOuterRelaysInOrderDespiteEarlySecondEmission() throws Throwable {
        // the second inner's emission is consumed while the first inner is still being
        // drained; the first inner still drains fully because its items were emitted
        // (their pulls completed) before the switch applies - emission order decides
        var outer = new GatedOuter(null, Streamable.range(1, 3), Streamable.range(10, 3));

        var ts = Streamable.defer(() -> outer)
        .switchMap(v -> outer.inners.get(v - 1))
        .test();

        outer.release(0);
        outer.release(1);
        outer.release(2);

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 10, 11, 12);
    }

    @Test
    public void bufferSizeOneMakesItSequential() throws Throwable {
        var first = new GatedInner(1);
        var outer = new GatedOuter(null, first, Streamable.range(10, 3));

        var ts = Streamable.defer(() -> outer)
        .switchMap(v -> v == 1 ? first : Streamable.range(10, 3), new StandardBufferedConfig(1))
        .test();

        outer.release(0);
        assertTrue(await(first.subscribed::get), "The first inner must be started");

        first.release();

        outer.release(1);
        outer.release(2);

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 10, 11, 12);

        assertFalse(first.disposed.get(), "The first inner must not be cancelled with bufferSize 1");
        assertTrue(first.finished.get(), "The first inner must be finished after exhausting");
    }

    @Test
    public void outerErrorImmediateCancelsActiveInner() throws Throwable {
        var first = new GatedInner(1);
        var outer = new GatedOuter(new TestException(), first);

        var ts = Streamable.defer(() -> outer)
        .switchMap(v -> first)
        .test();

        outer.release(0);
        assertTrue(await(first.subscribed::get), "The first inner must be started");

        outer.release(1);

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertTrue(await(first.disposed::get), "The active inner must be cancelled on IMMEDIATE");
    }

    @Test
    public void outerErrorImmediateDropsStagedInner() throws Throwable {
        Streamable.concat(List.of(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.error(new TestException())))
        .switchMap(v -> v == 1 ? Streamable.range(1, 3) : Streamable.range(10, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void outerErrorBoundaryKeepsCurrentInner() throws Throwable {
        Streamable.concat(List.of(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.error(new TestException())))
        .switchMap(v -> v == 1 ? Streamable.range(1, 3) : Streamable.range(10, 3),
                new StandardBufferedConfig(ErrorMode.BOUNDARY))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1, 2, 3);
    }

    @Test
    public void outerErrorEndKeepsStagedInner() throws Throwable {
        Streamable.concat(List.of(
                Streamable.fromIterable(List.of(1, 2)),
                Streamable.error(new TestException())))
        .switchMap(v -> v == 1 ? Streamable.range(1, 3) : Streamable.range(10, 3),
                new StandardBufferedConfig(ErrorMode.END))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1, 2, 3, 10, 11, 12);
    }

    @Test
    public void innerErrorImmediate() throws Throwable {
        Streamable.range(1, 2)
        .switchMap(v -> v == 1 ? Streamable.error(new TestException()) : Streamable.range(10, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void innerErrorBoundaryFailsAtBoundary() throws Throwable {
        Streamable.range(1, 2)
        .switchMap(v -> v == 1 ? Streamable.error(new TestException()) : Streamable.range(10, 3),
                new StandardBufferedConfig(ErrorMode.BOUNDARY))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void innerErrorEndContinuesWithNextInner() throws Throwable {
        Streamable.range(1, 2)
        .switchMap(v -> v == 1 ? Streamable.<Integer>error(new TestException()) : Streamable.range(10, 3),
                new StandardBufferedConfig(ErrorMode.END))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 11, 12);
    }

    @Test
    public void disposeDisposesActiveInner() throws Throwable {
        var first = new GatedInner(1);
        var outer = new GatedOuter(null, first);

        var ts = Streamable.defer(() -> outer)
        .switchMap(v -> first)
        .test();

        outer.release(0);
        assertTrue(await(first.subscribed::get), "The inner must be started first");

        ts.cancel();

        assertTrue(await(first.disposed::get), "The active inner must be disposed on cancellation");
        assertTrue(await(first.finished::get), "The active inner must be finished on cancellation");
    }

    @Test
    public void finishFinishesActiveInner() throws Throwable {
        var first = new GatedInner(1);
        var outer = new GatedOuter(null, first);

        var streamer = Streamable.defer(() -> outer)
        .switchMap(v -> first)
        .stream(new CompositeDisposable());

        outer.release(0);
        assertTrue(await(first.nextCalled::get), "The inner must be started first");

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertTrue(first.disposed.get(), "The active inner must be disposed on finish");
        assertTrue(first.finished.get(), "The active inner must be finished on finish");
    }

    @Test
    public void cancelUnblocksPendingInner() throws Throwable {
        var first = new GatedInner(1);
        first.settleOnCancel.set(false);
        var outer = new GatedOuter(null, first);

        var ts = Streamable.defer(() -> outer)
        .switchMap(v -> first)
        .test();

        outer.release(0);
        assertTrue(await(first.nextCalled::get), "The inner must be started first");

        ts.cancel();
        ts.assertNotComplete();

        assertTrue(await(first.disposed::get), "The active inner must be disposed on cancellation");
        assertTrue(await(first.finished::get), "The active inner must be finished on cancellation");
    }
}
