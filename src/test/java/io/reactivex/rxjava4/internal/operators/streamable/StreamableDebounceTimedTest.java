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

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableDebounceTimedTest extends StreamableBaseTest {

    @Test
    public void debounceNormal() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .debounce(50, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L, 2L, 3L, 4L, 5L);
    }

    @Test
    public void debounceSuppressed() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 30, TimeUnit.MILLISECONDS, scheduler)
        .debounce(100, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(5L);
    }

    @Test
    public void debounceCompletionEmitsPending() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .debounce(200, TimeUnit.MILLISECONDS, scheduler)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
    }

    @Test
    public void debounceDefaultScheduler() {
        Streamable.range(1, 5)
        .debounce(1, TimeUnit.MINUTES)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(5);
    }

    @Test
    public void debounceErrorDropsPending() {
        var to = Streamable.range(1, 2)
        .concatWith(Streamable.error(new TestException()))
        .debounce(1, TimeUnit.MINUTES, Schedulers.newThread())
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void debounceOnDropped() {
        var scheduler = new TestScheduler();
        var dropped = new ArrayList<Long>();

        var to = Streamable.intervalRange(1, 3, 0, 30, TimeUnit.MILLISECONDS, scheduler)
        .debounce(100, TimeUnit.MILLISECONDS, scheduler, dropped::add)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(3L);
        assertEquals(List.of(1L, 2L), dropped);
    }

    @Test
    public void debounceOnDroppedCrash() {
        var scheduler = new TestScheduler();

        var to = Streamable.range(1, 5)
        .debounce(100, TimeUnit.MILLISECONDS, scheduler, _ -> {
            throw new TestException();
        })
        .toObservable()
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        to.assertFailure(TestException.class);
    }

    @Test
    public void debounceOnDroppedCrashParkedConsumer() throws Throwable {
        var scheduler = new TestScheduler();
        var source = new AsyncPullSource();

        var streamer = source
                .debounce(1, TimeUnit.MINUTES, scheduler, _ -> {
                    throw new TestException();
                })
                .stream(new CompositeDisposable());

        var stage = streamer.next();

        // the consumer is parked; two items arrive from another thread and the second drops the first
        var thread = Thread.ofVirtual().start(() -> {
            source.pulls.remove().complete(true);
            source.pulls.remove().complete(true);
        });
        thread.join(5000);
        assertFalse(thread.isAlive(), "The source thread did not finish");

        var ex = assertThrows(ExecutionException.class, () -> stage.toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);

        streamer.awaitFinish();
    }

    @Test
    public void debounceNoDropWithoutSupersede() {
        var scheduler = new TestScheduler();
        var dropped = new ArrayList<Long>();

        var to = Streamable.intervalRange(1, 3, 0, 100, TimeUnit.MILLISECONDS, scheduler)
        .debounce(50, TimeUnit.MILLISECONDS, scheduler, dropped::add)
        .toObservable()
        .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L, 2L, 3L);
        assertTrue(dropped.isEmpty());
    }

    @Test
    public void debounceNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).debounce(1, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).debounce(1, null, Schedulers.trampoline()));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).debounce(1, TimeUnit.SECONDS, (io.reactivex.rxjava4.core.Scheduler)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).debounce(1, TimeUnit.SECONDS, Schedulers.trampoline(), null));
    }

    /**
     * A source whose every pull is parked on its own future until the test completes it.
     */
    static final class AsyncPullSource implements Streamable<Integer>, Streamer<Integer> {

        final Queue<CompletableFuture<Boolean>> pulls = new ConcurrentLinkedQueue<>();

        int index;

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            var pull = new CompletableFuture<Boolean>();
            pulls.add(pull);
            return pull;
        }

        @Override
        public Integer current() {
            return ++index;
        }

        @Override
        public CompletionStage<Void> finish() {
            return Streamer.FINISHED;
        }
    }
}
