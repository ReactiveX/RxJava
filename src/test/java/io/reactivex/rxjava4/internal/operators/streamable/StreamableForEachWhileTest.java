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
import java.util.Queue;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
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

    @Test
    public void disposalWithAFailingPullReportsTheCrash() throws Throwable {
        withErrorTracking(errors -> {
            var gate = new DisposeFailingStreamer();
            gate.disposeFailure = new TestException("dispose crash");
            Streamable<Integer> source = cancellation -> {
                cancellation.add(gate);
                return gate;
            };

            withVirtual(exec -> {
                var run = StreamableForEachWhile.forEachWhile(source, v -> true,
                        _ -> { }, () -> { }, new CompositeDisposable(), exec);
                try {
                    awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The pull did not start");
                    run.close();

                    assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the parked consumption must be finished by the cancellation");
                    awaitCondition(true, () -> !errors.isEmpty(), 5_000, "The undeliverable was not reported yet");

                    assertEquals(1, errors.size(), "undeliverable expected: " + errors);
                    assertInstanceOf(TestException.class, errors.get(0).getCause());
                } finally {
                    // Release a still-parked consumption loop (pristine behavior) so the executor can close.
                    gate.finish();
                }
            });
        });
    }

    @Test
    public void disposeAfterAFailingPullReportsTheCrash() throws Throwable {
        withErrorTracking(errors -> {
            var gate = new DisposeFailingStreamer();
            // Park the loop inside awaitFinish() with the source failure already recorded
            // so the disposal lands after the relay delivered the failure to the loop.
            var hold = new CompletableFuture<Void>();
            gate.holdFinish = hold;
            Streamable<Integer> source = cancellation -> {
                cancellation.add(gate);
                return gate;
            };

            withVirtual(exec -> {
                var run = StreamableForEachWhile.forEachWhile(source, v -> true,
                        _ -> { }, () -> { }, new CompositeDisposable(), exec);
                try {
                    awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The pull did not start");

                    // No dispose() yet: the relay hands the failure to the loop itself.
                    gate.fail(new TestException("pull crash"));
                    assertTrue(gate.finishCalled.await(5, TimeUnit.SECONDS), "the loop must reach the finish sequence");

                    run.close();

                    assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the finish hold must be released by the cancellation");
                    awaitCondition(true, () -> !errors.isEmpty(), 5_000, "The undeliverable was not reported yet");

                    assertEquals(1, errors.size(), "undeliverable expected: " + errors);
                    assertInstanceOf(TestException.class, errors.get(0).getCause());
                } finally {
                    hold.complete(null);
                }
            });
        });
    }

    /**
     * A streamer whose pulls park on per-pull gates, mirroring sources that do not retire
     * their pulls on their own. Disposing it settles the pending pulls: exceptionally with
     * {@link #disposeFailure} when set, otherwise normally.
     */
    static final class DisposeFailingStreamer implements Streamer<Integer>, Disposable {

        final AtomicInteger pulls = new AtomicInteger();

        final CountDownLatch finished = new CountDownLatch(1);

        final CountDownLatch finishCalled = new CountDownLatch(1);

        final Queue<CompletableFuture<Boolean>> gates = new ConcurrentLinkedQueue<>();

        /** When set, dispose() completes the pending pull exceptionally with this throwable. */
        volatile Throwable disposeFailure;

        /** When set, finish() parks on this stage until dispose() completes it. */
        volatile CompletableFuture<Void> holdFinish;

        volatile boolean disposed;

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (disposed) {
                return NEXT_FALSE;
            }
            var gate = new CompletableFuture<Boolean>();
            gates.add(gate);
            pulls.incrementAndGet();
            return gate;
        }

        @Override
        public @NonNull Integer current() {
            return 1;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            finishCalled.countDown();
            var hold = holdFinish;
            if (hold != null) {
                return hold;
            }
            finished.countDown();
            return FINISHED;
        }

        @Override
        public void dispose() {
            disposed = true;
            CompletableFuture<Boolean> pending;
            while ((pending = gates.poll()) != null) {
                var failure = disposeFailure;
                if (failure != null) {
                    pending.completeExceptionally(failure);
                } else {
                    pending.complete(false);
                }
            }
            var hold = holdFinish;
            if (hold != null) {
                hold.complete(null);
                finished.countDown();
            }
        }

        @Override
        public boolean isDisposed() {
            return disposed;
        }

        void fail(Throwable ex) {
            assertTrue(gates.poll().completeExceptionally(ex), "a pull must be pending");
        }
    }

    /**
     * A streamer whose first next() parks until released, tolerating interrupts, and whose
     * dispose() only flips a flag. This orders a disposal strictly between the pull being
     * queued and the loop arming its relay: the engine's pre-armed retirement then cancels
     * the relay stage, and a failure settled afterwards is only picked up by the relay-side
     * reporting because its handover into the loop already failed.
     */
    static final class HoldNextStreamer implements Streamer<Integer>, Disposable {

        final AtomicInteger pulls = new AtomicInteger();

        final CountDownLatch finished = new CountDownLatch(1);

        final CountDownLatch hold = new CountDownLatch(1);

        final Queue<CompletableFuture<Boolean>> gates = new ConcurrentLinkedQueue<>();

        volatile boolean disposed;

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var gate = new CompletableFuture<Boolean>();
            gates.add(gate);
            pulls.incrementAndGet();
            while (true) {
                try {
                    hold.await();
                    break;
                } catch (InterruptedException ex) {
                    // tolerate the disposal interrupt; the test releases us afterwards
                }
            }
            return gate;
        }

        @Override
        public @NonNull Integer current() {
            return 1;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            finished.countDown();
            return FINISHED;
        }

        @Override
        public void dispose() {
            disposed = true;
        }

        @Override
        public boolean isDisposed() {
            return disposed;
        }

        void fail(Throwable ex) {
            assertTrue(gates.poll().completeExceptionally(ex), "a pull must be pending");
        }
    }

    @Test
    public void failureAfterTheRetiredPullIsReported() throws Throwable {
        withErrorTracking(errors -> {
            var gate = new HoldNextStreamer();
            Streamable<Integer> source = cancellation -> {
                cancellation.add(gate);
                return gate;
            };

            withVirtual(exec -> {
                var run = StreamableForEachWhile.forEachWhile(source, v -> true,
                        _ -> { }, () -> { }, new CompositeDisposable(), exec);
                try {
                    awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The pull did not start");

                    // Dispose while the loop is parked inside next(): the engine's relay is
                    // not armed yet, so the disposal cannot retire the pull stage directly.
                    run.close();
                    gate.hold.countDown();

                    assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the consumption must be finished by the cancellation");

                    // Now fail the pull: the relay must still pick it up, find its own stage
                    // retired, and report the failure instead of dropping it.
                    gate.fail(new TestException("late pull crash"));
                    awaitCondition(true, () -> !errors.isEmpty(), 5_000, "The undeliverable was not reported yet");

                    assertEquals(1, errors.size(), "undeliverable expected: " + errors);
                    assertInstanceOf(TestException.class, errors.get(0).getCause());
                } finally {
                    // nothing left parked; the loop already ended by itself
                }
            });
        });
    }
}
