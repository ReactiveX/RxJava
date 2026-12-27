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

import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableDebounceTest extends StreamableBaseTest {

    @Test
    public void debounceIndicatorNormal() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .debounce(_ -> Streamable.timer(50, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L, 2L, 3L);
    }

    @Test
    public void debounceIndicatorSuppressed() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .debounce(_ -> Streamable.timer(150, TimeUnit.MILLISECONDS, scheduler))
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
    }

    @Test
    public void debounceIndicatorEmpty() {
        Streamable.range(1, 3)
        .debounce(_ -> Streamable.<Integer>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(3);
    }

    @Test
    public void debounceIndicatorErrors() {
        var to = Streamable.just(1).concatWith(Streamable.never())
        .debounce((Function<Integer, Streamable<Integer>>)_ -> Streamable.error(new TestException()))
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void debounceIndicatorUpstreamErrorDropsPending() {
        var to = Streamable.range(1, 2)
        .concatWith(Streamable.error(new TestException()))
        .debounce(_ -> Streamable.<Integer>never())
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void debounceIndicatorMapperCrash() {
        var to = Streamable.just(1)
        .debounce((Function<Integer, Streamable<Integer>>)_ -> {
            throw new TestException();
        })
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void debounceIndicatorMapperReturnsNull() {
        var to = Streamable.just(1)
        .debounce((Function<Integer, Streamable<Integer>>)_ -> null)
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(NullPointerException.class)
        .assertError(e -> "The debounceIndicator returned a null Streamable.".equals(e.getMessage()));
    }

    @Test
    public void debounceNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).debounce((Function<Integer, Streamable<Integer>>)null));
    }
    /**
     * An upstream whose pulls are answered by completing the stages manually.
     */
    static final class ControlledDebounceSource implements Streamable<Integer>, Streamer<Integer> {

        private final List<Integer> items = List.of(1, 2, 3);

        private final List<CompletableFuture<Boolean>> stages = List.of(
                new CompletableFuture<>(), new CompletableFuture<>(), new CompletableFuture<>(), new CompletableFuture<>());

        private int index;

        private int currentIdx;

        void emit(int i) {
            stages.get(i).complete(true);
        }

        void completeUpstream() {
            stages.get(items.size()).complete(false);
        }

        @Override
        public Streamer<Integer> stream(io.reactivex.rxjava4.disposables.StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public CompletableFuture<Boolean> next() {
            if (index >= stages.size()) {
                return Streamer.NEXT_FALSE;
            }
            return stages.get(index++);
        }

        @Override
        public Integer current() {
            return items.get(currentIdx++);
        }

        @Override
        public CompletableFuture<Void> finish() {
            return Streamer.FINISHED;
        }
    }

    /**
     * An indicator whose window only elapses when the test fires it; records whether it
     * was ever pulled.
     */
    static final class GatedDebounceIndicator implements Streamable<Integer>, Streamer<Integer> {

        final AtomicInteger nextCalled = new AtomicInteger();

        volatile CompletableFuture<Boolean> stage;

        void fire() {
            var s = stage;
            if (s != null) {
                s.complete(true);
            }
        }

        @Override
        public Streamer<Integer> stream(io.reactivex.rxjava4.disposables.StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public CompletableFuture<Boolean> next() {
            nextCalled.incrementAndGet();
            stage = new CompletableFuture<>();
            return stage;
        }

        @Override
        public Integer current() {
            throw new NoSuchElementException();
        }

        @Override
        public CompletableFuture<Void> finish() {
            var s = stage;
            if (s != null) {
                s.completeExceptionally(new CancellationException());
            }
            return Streamer.FINISHED;
        }
    }

    @Test
    public void supersedingItemStartsItsIndicatorWindowWhileThePreviousPullIsInFlight() throws Exception {
        var source = new ControlledDebounceSource();

        var indicators = List.of(new GatedDebounceIndicator(), new GatedDebounceIndicator(), new GatedDebounceIndicator());

        var streamable = new StreamableDebounce<Integer, Integer>(source, value -> indicators.get(value - 1));

        var cancellation = new io.reactivex.rxjava4.disposables.CompositeDisposable();
        var streamer = streamable.stream(cancellation);

        var received = new ArrayList<Integer>();
        var consumerDone = new CountDownLatch(1);

        var consumer = Thread.ofPlatform().daemon().name("consumer").start(() -> {
            try {
                while (streamer.next().toCompletableFuture().get()) {
                    received.add(streamer.current());
                }
            } catch (Throwable ignored) {
                // ends the iteration
            } finally {
                consumerDone.countDown();
            }
        });

        // item 1: its indicator is pulled and parks mid-window
        source.emit(0);

        // item 2 arrives before that window elapsed: the previous indicator is disposed and
        // a new one must take over the debounce window for item 2
        source.emit(1);

        // item 2's window elapses
        indicators.get(1).fire();

        // item 3 arrives and its window elapses as well
        source.emit(2);
        indicators.get(2).fire();

        // the upstream completes
        source.completeUpstream();

        assertTrue(consumerDone.await(5, TimeUnit.SECONDS), "the iteration hung");
        consumer.join(5000);

        // both item 2 and item 3 must have been emitted through their own indicator windows
        assertEquals(List.of(2, 3), received,
                "emitted items; indicator pull counts: " + indicators.get(1).nextCalled + ", " + indicators.get(2).nextCalled);
    }

}
