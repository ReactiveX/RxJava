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

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableDoAfterNextTest extends StreamableBaseTest {

    @Test
    public void passthrough() {
        Streamable.range(1, 5)
        .doAfterNext(_ -> { })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void normal() {
        var count = new AtomicInteger();

        Streamable.range(1, 5)
        .doAfterNext(_ -> count.incrementAndGet())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);

        assertEquals(5, count.get());
    }

    @Test
    public void empty() {
        var count = new AtomicInteger();

        Streamable.<Integer>empty()
        .doAfterNext(_ -> count.incrementAndGet())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();

        assertEquals(0, count.get());
    }

    @Test
    public void error() {
        var items = new ArrayList<Integer>();

        Streamable.<Integer>error(new TestException())
        .doAfterNext(items::add)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertTrue(items.isEmpty(), "unexpected items: " + items);
    }

    @Test
    public void errorAfterItems() {
        var items = new ArrayList<Integer>();

        Streamable.just(1, 2)
        .concatWith(Streamable.<Integer>error(new TestException()))
        .doAfterNext(items::add)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1, 2);

        assertEquals(List.of(1, 2), items);
    }

    @Test
    public void runsAfterDownstreamTookItem() {
        var events = new ArrayList<String>();

        Streamable.just(1, 2)
        .doAfterNext(v -> events.add("afterNext:" + v))
        .forEach(v -> events.add("next:" + v))
        .await();

        assertEquals(List.of("next:1", "afterNext:1", "next:2", "afterNext:2"), events);
    }

    @Test
    public void runsBeforeTheNextPullReachesTheUpstream() {
        var events = new ArrayList<String>();

        Streamable.just(1, 2)
        .doAfterNext(v -> events.add("afterNext:" + v))
        .doOnNext(v -> events.add("onNext:" + v))
        .forEach(_ -> { })
        .await();

        assertEquals(List.of("onNext:1", "afterNext:1", "onNext:2", "afterNext:2"), events);
    }

    @Test
    public void lastItemRunsAtFinish() {
        var items = new ArrayList<Integer>();

        var result = Streamable.just(1, 2, 3)
        .doAfterNext(items::add)
        .blockingFirst();

        assertEquals(1, result);
        assertEquals(List.of(1), items);
    }

    @Test
    public void earlyStop() {
        var items = new ArrayList<Integer>();

        Streamable.range(1, 5)
        .doAfterNext(items::add)
        .take(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(List.of(1, 2), items);
    }

    @Test
    public void consumerCrash() {
        Streamable.range(1, 3)
        .doAfterNext(_ -> {
            throw new TestException("crash");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void consumerCrashAtFinish() {
        var ex = assertThrows(TestException.class, () -> Streamable.just(1)
                .doAfterNext(_ -> {
                    throw new TestException("crash");
                })
                .blockingFirst());

        assertEquals("crash", ex.getMessage());
    }

    @Test
    public void consumerCrashAtFinishCombinedWithUpstreamFinishCrash() {
        final class FailingFinishStreamer implements Streamer<Integer> {

            @Override
            public @NonNull CompletionStage<Boolean> next() {
                return NEXT_TRUE;
            }

            @Override
            public @NonNull Integer current() {
                return 1;
            }

            @Override
            public @NonNull CompletionStage<Void> finish() {
                return CompletableFuture.failedFuture(new TestException("finish"));
            }
        }

        Streamable<Integer> source = _ -> new FailingFinishStreamer();

        var ex = assertThrows(TestException.class, () -> source
                .doAfterNext(_ -> {
                    throw new IOException("crash");
                })
                .blockingFirst());

        assertEquals("finish", ex.getMessage());
        var suppressed = ex.getSuppressed();
        assertEquals(1, suppressed.length);
        assertInstanceOf(IOException.class, suppressed[0]);
    }

    @Test
    public void resubscribe() {
        var count = new AtomicInteger();
        var source = Streamable.just(1, 2).doAfterNext(_ -> count.incrementAndGet());

        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2);
        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2);

        assertEquals(4, count.get());
    }

    @Test
    public void nullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).doAfterNext(null));
    }
}
