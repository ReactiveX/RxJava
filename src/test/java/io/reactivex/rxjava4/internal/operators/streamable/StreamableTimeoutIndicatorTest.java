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

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableTimeoutIndicatorTest extends StreamableBaseTest {

    @Test
    public void timeoutItemIndicatorNormal() {
        var scheduler = new TestScheduler();

        Streamable.range(1, 5)
        .timeout(_ -> Streamable.timer(1, TimeUnit.MINUTES, scheduler))
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void timeoutItemIndicatorTimesOut() {
        var scheduler = new TestScheduler();

        var to = Streamable.just(1).concatWith(Streamable.never())
        .timeout(_ -> Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        to.awaitCount(1);

        scheduler.advanceTimeBy(100, TimeUnit.MILLISECONDS);

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertValues(1)
        .assertError(TimeoutException.class);
    }

    @Test
    public void timeoutItemIndicatorFallback() {
        var scheduler = new TestScheduler();

        var to = Streamable.just(1).concatWith(Streamable.never())
        .timeout(_ -> Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler), Streamable.just(99))
        .toObservable()
        .test();

        to.awaitCount(1);

        scheduler.advanceTimeBy(100, TimeUnit.MILLISECONDS);

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 99);
    }

    @Test
    public void timeoutItemIndicatorEmptyNeverTimesOut() {
        Streamable.range(1, 5)
        .timeout(_ -> Streamable.<Integer>empty())
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void timeoutItemIndicatorErrors() {
        var to = Streamable.just(1).concatWith(Streamable.never())
        .timeout((Function<Integer, Streamable<Integer>>)_ -> Streamable.error(new TestException()))
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertValues(1)
        .assertError(TestException.class);
    }

    @Test
    public void timeoutFirstIndicatorErrors() {
        var to = Streamable.<Integer>never()
        .timeout(Streamable.error(new TestException()), _ -> Streamable.<Integer>never())
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void timeoutItemIndicatorMapperCrash() {
        var to = Streamable.just(1)
        .timeout((Function<Integer, Streamable<Integer>>)_ -> {
            throw new TestException();
        })
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void timeoutItemIndicatorMapperReturnsNull() {
        var to = Streamable.just(1)
        .timeout((Function<Integer, Streamable<Integer>>)_ -> null)
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(NullPointerException.class)
        .assertError(e -> "The itemTimeoutIndicator returned a null Streamable.".equals(e.getMessage()));
    }

    @Test
    public void timeoutFirstIndicatorNormal() {
        var scheduler = new TestScheduler();

        Streamable.range(1, 5)
        .timeout(Streamable.timer(1, TimeUnit.MINUTES, scheduler), _ -> Streamable.timer(1, TimeUnit.MINUTES, scheduler))
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void timeoutFirstIndicatorTimesOut() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
        .timeout(Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.timer(1, TimeUnit.MINUTES, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(100, TimeUnit.MILLISECONDS);

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TimeoutException.class);
    }

    @Test
    public void timeoutFirstIndicatorFallback() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
        .timeout(Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler),
                _ -> Streamable.timer(1, TimeUnit.MINUTES, scheduler),
                Streamable.range(6, 5))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(100, TimeUnit.MILLISECONDS);

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(6, 7, 8, 9, 10);
    }

    @Test
    public void timeoutItemIndicatorFallbackTimesOutInFallback() {
        var scheduler = new TestScheduler();

        var to = Streamable.just(1).concatWith(Streamable.never())
        .timeout(_ -> Streamable.timer(100, TimeUnit.MILLISECONDS, scheduler),
                Streamable.just(99).concatWith(Streamable.never())
                .timeout(_ -> Streamable.timer(200, TimeUnit.MILLISECONDS, scheduler)))
        .toObservable()
        .test();

        to.awaitCount(1);

        scheduler.advanceTimeBy(100, TimeUnit.MILLISECONDS);

        to.awaitCount(2);

        scheduler.advanceTimeBy(200, TimeUnit.MILLISECONDS);

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertValues(1, 99)
        .assertError(TimeoutException.class);
    }

    @Test
    public void timeoutNullChecks() {
        Function<Integer, Streamable<Integer>> f = v -> Streamable.just(v);

        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout((Function<Integer, Streamable<Integer>>)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout((Function<Integer, Streamable<Integer>>)null, Streamable.just(2)));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout(f, (Streamable<Integer>)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout((Streamable<Integer>)null, f));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout((Streamable<Integer>)null, f, Streamable.just(2)));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout(Streamable.just(1), (Function<Integer, Streamable<Integer>>)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).timeout(Streamable.just(1), f, (Streamable<Integer>)null));
    }

    /**
     * A duration indicator whose first pull parks on the gate indefinitely; finishing the
     * source is the only way that pending pull ever settles.
     */
    static final class GatedIndicator implements Streamable<Integer> {

        final CompletableFuture<Void> gate;

        final AtomicBoolean nextCalled = new AtomicBoolean();

        final AtomicBoolean disposed = new AtomicBoolean();

        final AtomicBoolean finished = new AtomicBoolean();

        GatedIndicator(CompletableFuture<Void> gate) {
            this.gate = gate;
        }

        @Override
        public @NonNull Streamer<@NonNull Integer> stream(@NonNull StreamerCancellation cancellation) {
            cancellation.add(Disposable.fromRunnable(() -> disposed.set(true)));
            return new Indicator();
        }

        final class Indicator implements Streamer<Integer> {

            @Override
            public @NonNull CompletionStage<Boolean> next() {
                nextCalled.set(true);
                return gate.thenApply(_ -> true);
            }

            @Override
            public @NonNull Integer current() {
                return 1;
            }

            @Override
            public @NonNull CompletionStage<Void> finish() {
                finished.set(true);
                return CompletableFuture.completedFuture(null);
            }
        }
    }

    /**
     * A source whose pulls park on a stage the test completes manually, giving
     * deterministic interleaving of the pump.
     */
    static final class ManualSource<T> implements Streamable<T> {

        final AtomicReference<CompletableFuture<Boolean>> pending = new AtomicReference<>();

        volatile T current;

        @Override
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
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
            return false;
        }
    }

    @Test
    public void finishFinishesInFlightIndicator() throws Throwable {
        var main = new ManualSource<Integer>();
        var indicator = new GatedIndicator(new CompletableFuture<>());

        var streamer = new StreamableTimeoutIndicator<Integer, Integer, Integer>(
                main, null, _ -> indicator, null)
                .stream(new CompositeDisposable());

        var first = streamer.next().toCompletableFuture();

        main.awaitParked();
        main.emit(1);
        assertTrue(first.get(5, TimeUnit.SECONDS), "the first item must be delivered");

        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!indicator.nextCalled.get() && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);

        assertTrue(indicator.disposed.get(), "The in-flight indicator must be disposed on finish");
        assertTrue(indicator.finished.get(), "The in-flight indicator must be finished on finish");
    }

    @Test
    public void disposeDoesNotFinishIndicator() throws Throwable {
        var main = new ManualSource<Integer>();
        var indicator = new GatedIndicator(new CompletableFuture<>());

        var cd = new CompositeDisposable();
        var streamer = new StreamableTimeoutIndicator<Integer, Integer, Integer>(
                main, null, _ -> indicator, null)
                .stream(cd);

        var first = streamer.next().toCompletableFuture();

        main.awaitParked();
        main.emit(1);
        assertTrue(first.get(5, TimeUnit.SECONDS), "the first item must be delivered");

        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!indicator.nextCalled.get() && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }

        cd.dispose();

        assertTrue(indicator.disposed.get(), "The indicator must be disposed on hard cancel");
        assertFalse(indicator.finished.get(), "Hard cancel must not finish the indicator");
    }
}
