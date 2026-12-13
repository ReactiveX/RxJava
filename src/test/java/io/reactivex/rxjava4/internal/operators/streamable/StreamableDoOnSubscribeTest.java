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
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableDoOnSubscribeTest extends StreamableBaseTest {

    @Test
    public void passthrough() {
        var count = new AtomicInteger();

        Streamable.range(1, 5)
        .doOnSubscribe(_ -> count.incrementAndGet())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);

        assertEquals(1, count.get());
    }

    @Test
    public void receivesTheDownstreamCancellation() {
        var received = new AtomicReference<StreamerCancellation>();
        var canceller = new CompositeDisposable();

        Streamable.just(1)
        .doOnSubscribe(received::set)
        .forEach(_ -> { }, canceller)
        .await();

        assertSame(canceller, received.get());
    }

    @Test
    public void runsBeforeTheFirstPull() {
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
        .doOnSubscribe(_ -> events.add("subscribe"))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();

        assertEquals(List.of("subscribe", "next"), events);
    }

    @Test
    public void empty() {
        var count = new AtomicInteger();

        Streamable.<Integer>empty()
        .doOnSubscribe(_ -> count.incrementAndGet())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();

        assertEquals(1, count.get());
    }

    @Test
    public void error() {
        var count = new AtomicInteger();

        Streamable.<Integer>error(new TestException())
        .doOnSubscribe(_ -> count.incrementAndGet())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertEquals(1, count.get());
    }

    @Test
    public void earlyStop() {
        var count = new AtomicInteger();

        Streamable.range(1, 5)
        .doOnSubscribe(_ -> count.incrementAndGet())
        .take(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(1, count.get());
    }

    @Test
    public void resubscribe() {
        var count = new AtomicInteger();
        var source = Streamable.just(1, 2).doOnSubscribe(_ -> count.incrementAndGet());

        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2);
        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2);

        assertEquals(2, count.get());
    }

    @Test
    public void consumerCrash() {
        Streamable.range(1, 3)
        .doOnSubscribe(_ -> {
            throw new TestException("crash");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void nullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).doOnSubscribe(null));
    }
}
