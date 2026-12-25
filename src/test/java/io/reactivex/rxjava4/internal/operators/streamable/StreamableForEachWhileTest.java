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
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

public class StreamableForEachWhileTest extends StreamableBaseTest {

    @Test
    public void consumesAll() {
        var list = new ArrayList<Integer>();

        Streamable.range(1, 5)
        .forEachWhile(v -> { list.add(v); return true; })
        .await();

        assertEquals(List.of(1, 2, 3, 4, 5), list);
    }

    @Test
    public void stopsWhenPredicateReturnsFalse() {
        var list = new ArrayList<Integer>();

        Streamable.range(1, 5)
        .forEachWhile(v -> { list.add(v); return v < 3; })
        .await();

        assertEquals(List.of(1, 2, 3), list);
    }

    @Test
    public void pullsNoFurtherItemAfterPredicateReturnsFalse() {
        var pulls = new ArrayList<Integer>();

        Streamable.range(1, 5)
        .doOnNext(pulls::add)
        .forEachWhile(_ -> false)
        .await();

        assertEquals(List.of(1), pulls);
    }

    @Test
    public void empty() {
        Streamable.<Integer>empty()
        .forEachWhile(_ -> true)
        .await();
    }

    @Test
    public void errorCompletesStageExceptionally() {
        var ex = assertThrows(TestException.class, () -> Streamable.<Integer>error(new TestException("test"))
                .forEachWhile(_ -> true)
                .await());

        assertEquals("test", ex.getMessage());
    }

    @Test
    public void errorAfterItemsCompletesStageExceptionally() {
        var list = new ArrayList<Integer>();

        assertThrows(TestException.class, () -> Streamable.just(1, 2)
                .concatWith(Streamable.<Integer>error(new TestException()))
                .forEachWhile(v -> { list.add(v); return true; })
                .await());

        assertEquals(List.of(1, 2), list);
    }

    @Test
    public void predicateCrashCompletesStageExceptionally() {
        var ex = assertThrows(TestException.class, () -> Streamable.just(1)
                .forEachWhile(_ -> {
                    throw new TestException("crash");
                })
                .await());

        assertEquals("crash", ex.getMessage());
    }

    @Test
    public void checkedPredicateCrashCompletesStageExceptionally() {
        var ex = assertThrows(CompletionException.class, () -> Streamable.just(1)
                .forEachWhile(_ -> {
                    throw new IOException("crash");
                })
                .await());

        assertEquals("crash", ex.getCause().getMessage());
    }

    @Test
    public void errorDeliveredToOnError() {
        var error = new AtomicReference<Throwable>();
        var te = new TestException();

        Streamable.<Integer>error(te)
        .forEachWhile(_ -> true, error::set)
        .await();

        assertSame(te, error.get(), "the onError error differs");
    }

    @Test
    public void errorAfterItemsDeliveredToOnError() {
        var list = new ArrayList<Integer>();
        var errors = new ArrayList<Throwable>();

        Streamable.just(1, 2)
        .concatWith(Streamable.<Integer>error(new TestException()))
        .forEachWhile(v -> { list.add(v); return true; }, errors::add)
        .await();

        assertEquals(List.of(1, 2), list);
        assertEquals(1, errors.size());
        assertInstanceOf(TestException.class, errors.get(0));
    }

    @Test
    public void predicateCrashDeliveredToOnError() {
        var errors = new ArrayList<Throwable>();

        Streamable.just(1)
        .forEachWhile(_ -> {
            throw new TestException("crash");
        }, errors::add)
        .await();

        assertEquals(1, errors.size());
        assertEquals("crash", errors.get(0).getMessage());
    }

    @Test
    public void onCompleteRunsWhenUpstreamCompletes() {
        var count = new AtomicInteger();

        Streamable.just(1)
        .forEachWhile(_ -> true, _ -> { }, count::incrementAndGet)
        .await();

        assertEquals(1, count.get());
    }

    @Test
    public void onCompleteRunsWhenPredicateReturnsFalse() {
        var events = new ArrayList<String>();

        Streamable.range(1, 5)
        .forEachWhile(v -> v < 3, _ -> events.add("error"), () -> events.add("complete"))
        .await();

        assertEquals(List.of("complete"), events);
    }

    @Test
    public void onErrorCrashCompletesStageExceptionally() {
        var ex = assertThrows(CompletionException.class, () -> Streamable.<Integer>error(new TestException())
                .forEachWhile(_ -> true, _ -> {
                    throw new IOException("crash");
                })
                .await());

        assertEquals("crash", ex.getCause().getMessage());
    }

    @Test
    public void onCompleteCrashCompletesStageExceptionally() {
        var ex = assertThrows(CompletionException.class, () -> Streamable.<Integer>empty()
                .forEachWhile(_ -> true, _ -> { }, () -> {
                    throw new IOException("crash");
                })
                .await());

        assertEquals("crash", ex.getCause().getMessage());
    }

    @Test
    public void finishCrashCompletesStageExceptionally() {
        var ex = assertThrows(TestException.class, () -> Streamable.just(1)
                .doFinally(() -> {
                    throw new TestException("finish");
                })
                .forEachWhile(_ -> true)
                .await());

        assertEquals("finish", ex.getMessage());
    }

    @Test
    public void finishCrashDeliveredToOnError() {
        var errors = new ArrayList<Throwable>();

        Streamable.just(1)
        .doFinally(() -> {
            throw new TestException("finish");
        })
        .forEachWhile(_ -> true, errors::add)
        .await();

        assertEquals(1, errors.size());
        assertEquals("finish", ExceptionHelper.unwrap(errors.get(0)).getMessage());
    }

    @Test
    public void errorCombinedWithFinishCrash() {
        var te = new TestException("error");
        var errors = new ArrayList<Throwable>();

        Streamable.<Integer>error(te)
        .doFinally(() -> {
            throw new TestException("finish");
        })
        .forEachWhile(_ -> true, errors::add)
        .await();

        assertEquals(1, errors.size());
        assertSame(te, errors.get(0), "the onError error differs");
        var suppressed = te.getSuppressed();
        assertEquals(1, suppressed.length);
        assertEquals("finish", suppressed[0].getMessage());
    }

    @Test
    public void cancelRunsNoTerminalCallback() throws Throwable {
        var events = new ArrayList<String>();
        var started = new CountDownLatch(1);
        var thread = new AtomicReference<Thread>();
        Streamable<Integer> source = cancellation -> {
            thread.set(Thread.currentThread());
            started.countDown();
            return Streamable.<Integer>never().stream(cancellation);
        };

        var d = source.forEachWhile(_ -> true, _ -> events.add("error"), () -> events.add("complete"));

        assertTrue(started.await(5, TimeUnit.SECONDS), "The consumption did not start");

        d.close();

        assertThrows(CancellationException.class, d::await);
        thread.get().join(5_000);
        assertFalse(thread.get().isAlive(), "The consumption did not end");
        assertTrue(events.isEmpty(), "unexpected callbacks: " + events);
    }

    @Test
    public void cancelRetiresAParkedPullTheSourceDoesNotSettle() throws Throwable {
        var gate = new ParkedStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };
        var tested = new AtomicInteger();

        withVirtual(exec -> {
            var run = StreamableForEachWhile.forEachWhile(source, v -> { tested.getAndIncrement(); return true; },
                    _ -> { }, () -> { }, new CompositeDisposable(), exec);
            try {
                awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The pull did not start");
                run.close();

                assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the parked consumption must be finished by the cancellation");
                assertEquals(0, tested.get(), "no items may be tested after the cancellation");
            } finally {
                // Release a still-parked consumption loop (pristine behavior) so the executor can close.
                gate.finish();
            }
        });
    }

    @Test
    public void nullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).forEachWhile(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).forEachWhile(null, _ -> { }));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).forEachWhile(_ -> true, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).forEachWhile(_ -> true, _ -> { }, null));
    }
}
