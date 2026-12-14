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
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.exceptions.UndeliverableException;

public class StreamableDoOnLifecycleTest extends StreamableBaseTest {

    @Test
    public void passthrough() {
        var events = new ArrayList<String>();

        Streamable.range(1, 5)
        .doOnLifecycle(_ -> events.add("subscribe"), _ -> events.add("request"),
                () -> events.add("cancel"))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);

        assertEquals(List.of("subscribe"), events.subList(0, 1));
        assertFalse(events.contains("cancel"));
    }

    @Test
    public void requestCalledWithOnePerPull() {
        var amounts = new ArrayList<Long>();

        Streamable.range(1, 5)
        .doOnLifecycle(_ -> { }, amounts::add, () -> { })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);

        // 5 item pulls + the pull that observed the end of the sequence
        assertEquals(List.of(1L, 1L, 1L, 1L, 1L, 1L), amounts);
    }

    @Test
    public void onSubscribeReceivesTheDownstreamCancellation() {
        var received = new AtomicReference<StreamerCancellation>();
        var canceller = new CompositeDisposable();

        Streamable.just(1)
        .doOnLifecycle(received::set, _ -> { }, () -> { })
        .forEach(_ -> { }, canceller)
        .await();

        assertSame(canceller, received.get());
    }

    @Test
    public void onSubscribeRunsBeforeTheFirstPull() {
        var events = new ArrayList<String>();
        final class TrackingStreamer implements Streamer<Integer> {

            @Override
            public @NonNull CompletionStage<Boolean> next() {
                events.add("next");
                return NEXT_FALSE;
            }

            @Override
            public @NonNull Integer current() {
                throw new NoSuchElementException();
            }

            @Override
            public @NonNull CompletionStage<Void> finish() {
                return FINISHED;
            }
        }

        Streamable<Integer> source = _ -> new TrackingStreamer();

        source
        .doOnLifecycle(_ -> events.add("subscribe"), _ -> events.add("request"), () -> { })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();

        assertEquals(List.of("subscribe", "request", "next"), events);
    }

    @Test
    public void cancelCalledOnDispose() throws Throwable {
        var count = new AtomicInteger();
        var canceller = new CompositeDisposable();
        var d = Streamable.<Integer>never()
                .doOnLifecycle(_ -> { }, _ -> { }, count::incrementAndGet)
                .forEach(_ -> { }, canceller);

        awaitCondition(true, () -> canceller.size() >= 2, 5_000, "The consumption did not start");

        canceller.dispose();

        assertEquals(1, count.get());
        assertThrows(CancellationException.class, d::await);
    }

    @Test
    public void cancelCalledOnce() {
        var count = new AtomicInteger();
        var canceller = new CompositeDisposable();

        var hook = (Disposable)Streamable.<Integer>never()
                .doOnLifecycle(_ -> { }, _ -> { }, count::incrementAndGet)
                .stream(canceller);

        assertFalse(hook.isDisposed());

        hook.dispose();
        hook.dispose();

        assertTrue(hook.isDisposed());
        assertEquals(1, count.get());
    }

    @Test
    public void cancelCalledWhenAlreadyCancelled() {
        var count = new AtomicInteger();
        var canceller = new CompositeDisposable();
        canceller.dispose();

        Streamable.just(1).doOnLifecycle(_ -> { }, _ -> { }, count::incrementAndGet).stream(canceller);

        assertEquals(1, count.get());
    }

    @Test
    public void cancelNotCalledAfterTerminal() {
        var count = new AtomicInteger();
        var canceller = new CompositeDisposable();

        var str = Streamable.just(1).doOnLifecycle(_ -> { }, _ -> { }, count::incrementAndGet).stream(canceller);

        assertTrue(str.awaitNext());
        assertFalse(str.awaitNext());
        // a cancellation after the terminal signal was relayed is not a cancellation
        canceller.dispose();
        str.awaitFinish();

        assertEquals(0, count.get());
    }

    @Test
    public void cancelNotCalledOnEarlyStop() {
        var count = new AtomicInteger();

        Streamable.range(1, 5)
        .doOnLifecycle(_ -> { }, _ -> { }, count::incrementAndGet)
        .take(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(0, count.get());
    }

    @Test
    public void onSubscribeCrashFailsTheFirstPull() {
        var str = Streamable.just(1)
                .doOnLifecycle(_ -> {
                    throw new TestException("subscribe crash");
                }, _ -> { }, () -> { })
                .stream(new CompositeDisposable());

        var ex = assertThrows(CompletionException.class, str::awaitNext);
        assertInstanceOf(TestException.class, ex.getCause());
    }

    @Test
    public void onRequestCrashFailsThatPull() {
        var str = Streamable.range(1, 5)
                .doOnLifecycle(_ -> { }, _ -> {
                    throw new TestException("request crash");
                }, () -> { })
                .stream(new CompositeDisposable());

        var ex = assertThrows(CompletionException.class, str::awaitNext);
        assertInstanceOf(TestException.class, ex.getCause());
    }

    @Test
    public void cancelCrashIsUndeliverable() throws Throwable {
        withErrorTracking(errors -> {
            var canceller = new CompositeDisposable();
            Streamable.just(1).doOnLifecycle(_ -> { }, _ -> { }, () -> {
                throw new TestException("cancel crash");
            }).stream(canceller);

            canceller.dispose();

            assertEquals(1, errors.size(), "undeliverable expected: " + errors);
            assertInstanceOf(UndeliverableException.class, errors.get(0));
            assertInstanceOf(TestException.class, errors.get(0).getCause());
        });
    }

    @Test
    public void resubscribe() {
        var subscribeCount = new AtomicInteger();
        var requestCount = new AtomicInteger();
        var cancelCount = new AtomicInteger();
        var source = Streamable.<Integer>never()
                .doOnLifecycle(_ -> subscribeCount.incrementAndGet(), _ -> requestCount.incrementAndGet(),
                        cancelCount::incrementAndGet);
        var canceller1 = new CompositeDisposable();
        var canceller2 = new CompositeDisposable();

        source.stream(canceller1);
        source.stream(canceller2);

        assertEquals(2, subscribeCount.get());
        assertEquals(0, requestCount.get());

        canceller1.dispose();
        canceller2.dispose();

        assertEquals(2, cancelCount.get());
        assertEquals(0, requestCount.get());
    }

    @Test
    public void nullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).doOnLifecycle(null, _ -> { }, () -> { }));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).doOnLifecycle(_ -> { }, null, () -> { }));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).doOnLifecycle(_ -> { }, _ -> { }, null));
    }
}
