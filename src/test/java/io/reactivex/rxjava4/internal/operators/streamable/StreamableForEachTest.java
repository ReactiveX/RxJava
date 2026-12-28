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

import java.util.Queue;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import org.junit.jupiter.api.*;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.processors.DispatchStreamProcessor;

public class StreamableForEachTest extends StreamableBaseTest {

    @Test
    public void forEachCheckedCrash() {
        var ex = assertThrows(CompletionException.class, () -> {
            Streamable.just(1)
            .forEach(_ -> {
                throw new Exception("test");
            })
            .await()
            ;
        });

        assertEquals("test", ex.getCause().getMessage());
    }

    @Test
    public void forEachUncheckedCrash() {
        var ex = assertThrows(TestException.class, () -> {
            Streamable.just(1)
            .forEach(_ -> {
                throw new TestException("test");
            })
            .await()
            ;
        });

        assertEquals("test", ex.getMessage());
    }

    @Test
    public void forEachExecCheckedCrash() throws Throwable {
        withCachedExecutor(exec -> {
            var ex = assertThrows(CompletionException.class, () -> {
                Streamable.just(1)
                .forEach(_ -> {
                    throw new Exception("test");
                }, exec)
                .await()
                ;
            });

            assertEquals("test", ex.getCause().getMessage());
        });
    }

    @Test
    public void forEachExecUncheckedCrash() throws Throwable {
        withCachedExecutor(exec -> {
            var ex = assertThrows(TestException.class, () -> {
                Streamable.just(1)
                .forEach(_ -> {
                    throw new TestException("test");
                }, exec)
                .await()
                ;
            });

            assertEquals("test", ex.getMessage());
        });
    }

    @Test
    public void forEachBiCheckedCrash() throws Throwable {
        withVirtual(exec -> {
            var ex = assertThrows(CompletionException.class, () -> {
                Streamable.just(1)
                .forEach((_, _) -> {
                    throw new Exception("test");
                }, new CompositeDisposable(), exec)
                .await()
                ;
            });

            assertEquals("test", ex.getCause().getMessage());
        });
    }

    @Test
    public void forEachBiUncheckedCrash() throws Throwable {
        withVirtual(exec -> {
            var ex = assertThrows(TestException.class, () -> {
                Streamable.just(1)
                .forEach((_, _) -> {
                    throw new TestException("test");
                }, new CompositeDisposable(), exec)
                .await()
                ;
            });

            assertEquals("test", ex.getMessage());
        });
    }

    @Test
    public void forEachBiUncheckedPropagation() throws Throwable {
        withVirtual(exec -> {
            var ex = assertThrows(TestException.class, () -> {
                Streamable.error(new TestException("test"))
                .forEach((_, _) -> {
                }, new CompositeDisposable(), exec)
                .await()
                ;
            });

            assertEquals("test", ex.getMessage());
        });
    }

    @Test
    public void forEachBiUsesProvidedExecutor() throws Throwable {
        var expectedThread = new AtomicReference<Thread>();
        var actualThread = new AtomicReference<Thread>();
        try (var executor = Executors.newSingleThreadExecutor(run -> {
            var thread = new Thread(run, "RxJava-Test-Executor");
            expectedThread.set(thread);
            return thread;
        })) {
            var canceller = new CompositeDisposable();

            Streamable.just(1)
            .forEach((_, _) -> actualThread.set(Thread.currentThread()), canceller, executor)
            .await();

            assertSame(expectedThread.get(), actualThread.get());
        }
    }

    @Test
    public void forEachOutsideCancel() {
        var cd = new CompositeDisposable();
        var counter = new AtomicInteger();

        assertThrows(CancellationException.class, () -> {
            Streamable.range(1, 5)
            .forEach(_ -> {
                counter.getAndIncrement();
                cd.dispose();
                Thread.sleep(10); // The body may fall off faster than the cancel can propagate out, so sleep
            }, cd)
            .await();
        });

        assertTrue(cd.isDisposed(), "cd was not disposed");
        assertEquals(1, counter.get());
    }

    @Test
    public void forEachBiOutsideCancel() throws Throwable {
        withVirtual(exec -> {
            var cd = new CompositeDisposable();
            var counter = new AtomicInteger();

            assertThrows(CancellationException.class, () -> {
                Streamable.range(1, 5)
                .forEach((_, _) -> {
                    counter.getAndIncrement();
                    cd.dispose();
                    Thread.sleep(10); // The body may fall off faster than the cancel can propagate out, so sleep
                }, cd, exec)
                .await();
            });

            assertTrue(cd.isDisposed(), "cd was not disposed");
            assertEquals(1, counter.get());
        });
    }

    @Test
    public void forEachBiInsideCancel() throws Throwable {
        withVirtual(exec -> {
            var cd = new CompositeDisposable();
            var counter = new AtomicInteger();

            Streamable.range(1, 5)
            .forEach((_, s) -> {
                counter.getAndIncrement();
                s.dispose();
            }, cd, exec)
            .await();

            assertFalse(cd.isDisposed(), "cd was disposed");
            assertEquals(1, counter.get());
        });
    }

    @Test
    public void forEachInput() throws Throwable {
        var dsp = new DispatchStreamProcessor<>();
        var ts = dsp.test();

        ts.awaitOnSubscribe(1, TimeUnit.SECONDS);

        awaitStreamers(dsp, 1000);

        Streamable.range(1, 5)
        .subscribe(dsp);

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void forEachInputDebug() throws Throwable {
        withCachedExecutor(exec -> {
            var dsp = new DispatchStreamProcessor<>();
            var ts = dsp.test(exec);

            ts.awaitOnSubscribe(1, TimeUnit.SECONDS);

            awaitStreamers(dsp, 1000);

            Streamable.range(1, 5)
            .subscribe(dsp);

            ts.awaitDone(5, TimeUnit.SECONDS)
            .assertResult(1, 2, 3, 4, 5);
        });
    }

    @Test
    public void forEachInputError() throws Throwable {
        var dsp = new DispatchStreamProcessor<>();
        var ts = dsp.test();

        ts.awaitOnSubscribe(1, TimeUnit.SECONDS);

        awaitStreamers(dsp, 1000);

        Streamable.error(new TestException())
        .subscribe(dsp);

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void forEachInputCancelUpfront() throws Throwable {
        var dsp0 = new DispatchStreamProcessor<>();

        var dsp = new DispatchStreamProcessor<>();
        var ts = dsp.test();

        ts.awaitOnSubscribe(1, TimeUnit.SECONDS);

        awaitStreamers(dsp, 1000);

        var cd = new CompositeDisposable();
        cd.dispose();
        dsp0.subscribe(dsp.withCancellation(cd));

        awaitNoStreamers(dsp0, 1000);

        awaitNoStreamers(dsp, 1000);

        assertTrue(dsp.hasComplete(), "dsp completes: error = " + dsp.hasThrowable());
    }

    @Test
    public void forEachInputWithCancellationOverride() throws Throwable {
        var dspMain = new DispatchStreamProcessor<>();

        var dspSecondary = new DispatchStreamProcessor<>();
        var ts = dspSecondary.test();

        ts.awaitOnSubscribe(1, TimeUnit.SECONDS);

        awaitStreamers(dspSecondary, 1000);

        var cd = new CompositeDisposable();
        dspMain.subscribe(dspSecondary.withCancellation(cd));

        awaitStreamers(dspMain, 1000);

        dspMain.next(1).toCompletableFuture().join();
        dspMain.finish(null).toCompletableFuture().join();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);

        assertTrue(dspSecondary.hasComplete(), "dsp completes: error = " + dspSecondary.hasThrowable());
    }

    @Test
    public void forEachInputSendNull() throws Throwable {
        IO.println("forEachInputSendNull");
        var error = new AtomicReference<Throwable>();
        var dsp = new DispatchStreamProcessor<>();
        var si = StreamSink.create(_ -> null, e -> { error.set(e); return Streamer.FINISHED; });
        var f = dsp.subscribe(si);

        IO.println("    hasStreamers()");

        awaitStreamers(dsp, 1000);

        IO.println("    next(1)");

        dsp.next(1).toCompletableFuture().join();

        IO.println("    f.toCompletableFuture.join");

        f.toCompletableFuture().join();

        assertTrue(error.get() instanceof NullPointerException, "" + error.get());

        IO.println("    .");
    }

    @Test
    public void forEachInputSendCrash() throws Throwable {
        IO.println("forEachInputSendCrash");
        var error = new AtomicReference<Throwable>();
        var dsp = new DispatchStreamProcessor<>();
        var si = StreamSink.create(_ -> { throw new TestException(); }, e -> { error.set(e); return Streamer.FINISHED; });
        var f = dsp.subscribe(si);

        IO.println("    hasStreamers()");

        awaitStreamers(dsp, 1000);

        IO.println("    next(1)");
        dsp.next(1).toCompletableFuture().join();

        IO.println("    f.toCompletableFuture.join");

        f.toCompletableFuture().join();

        assertTrue(error.get() instanceof TestException, "" + error.get());

        IO.println("    .");
    }

    @Test
    public void forEachInputTerminateNull() throws Throwable {
        IO.println("forEachInputTerminateNull");
        var dsp = new DispatchStreamProcessor<>();
        var si = StreamSink.create(_ -> Streamer.NEXT_TRUE, _ -> { return null; });
        var f = dsp.subscribe(si);

        IO.println("    hasStreamers()");

        awaitStreamers(dsp, 1000);

        IO.println("    next(1)");
        dsp.next(1).toCompletableFuture().join();

        IO.println("    finish()");
        dsp.finish(null).toCompletableFuture().join();

        IO.println("    f.toCompletableFuture.join");

        var ex = assertThrows(CompletionException.class, () -> {
            f.toCompletableFuture().join();
        });

        assertTrue(ex.getCause() instanceof NullPointerException, ex.getCause().toString());

        IO.println("    .");
    }

    @Test
    public void forEachInputTerminateCrash() throws Throwable {
        IO.println("forEachInputTerminateNull");
        var dsp = new DispatchStreamProcessor<>();
        var si = StreamSink.create(_ -> Streamer.NEXT_TRUE, _ -> { throw new TestException(); });
        var f = dsp.subscribe(si);

        IO.println("    hasStreamers()");

        awaitStreamers(dsp, 1000);

        IO.println("    next(1)");
        dsp.next(1).toCompletableFuture().join();

        IO.println("    finish()");
        dsp.finish(null).toCompletableFuture().join();

        IO.println("    f.toCompletableFuture.join");

        var ex = assertThrows(CompletionException.class, () -> {
            f.toCompletableFuture().join();
        });

        assertTrue(ex.getCause() instanceof TestException, ex.getCause().toString());

        IO.println("    .");
    }

    @Test
    public void forEachInputTerminateBothCrash() throws Throwable {
        IO.println("forEachInputTerminateNull");
        var dsp = new DispatchStreamProcessor<>();
        var si = StreamSink.create(_ -> null, _ -> { throw new TestException(); });
        var f = dsp.subscribe(si);

        IO.println("    hasStreamers()");

        awaitStreamers(dsp, 1000);

        IO.println("    next(1)");
        dsp.next(1).toCompletableFuture().join();

        IO.println("    finish()");
        dsp.finish(null).toCompletableFuture().join();

        IO.println("    f.toCompletableFuture.join");

        var ex = assertThrows(CompletionException.class, () -> {
            f.toCompletableFuture().join();
        });

        assertTrue(ex.getCause() instanceof TestException, ex.getCause().toString());
        assertTrue(ex.getCause().getSuppressed()[0] instanceof NullPointerException,
                ex.getCause().getSuppressed()[0].toString());

        IO.println("    .");
    }

    @Test
    public void forEachUpstreamFinishCrash() throws Throwable {
        var dsp = new DispatchStreamProcessor<>();
        var ts = dsp.test();

        ts.awaitOnSubscribe(1, TimeUnit.SECONDS);
        awaitStreamers(dsp, 1000);

        StreamableFailingFinish.MAIN_COMPLETES
        .subscribe(dsp);

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void forEachBiUpstreamFinishCrash() throws Throwable {
        var fs = StreamableFailingFinish.MAIN_COMPLETES
        .forEach((_, _) -> {
        }, new CompositeDisposable(), Executors.newVirtualThreadPerTaskExecutor());

        assertThrows(TestException.class, () -> {
            fs.await();
        });
    }

    @Test
    public void forEachBiUpstreamFinishCrashDebug() throws Throwable {
        withCachedExecutor(exec -> {
            var fs = StreamableFailingFinish.MAIN_COMPLETES
                    .forEach((_, _) -> {
                    }, new CompositeDisposable(), exec);

                    assertThrows(TestException.class, () -> {
                        fs.await();
                    });
        });
    }

    @Test
    public void cancelRetiresAParkedPullTheSourceDoesNotSettle() throws Throwable {
        var gate = new ParkedStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };
        var consumed = new AtomicInteger();

        withVirtual(exec -> {
            var run = source.forEach(_ -> consumed.getAndIncrement(), new CompositeDisposable(), exec);
            try {
                awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The pull did not start");
                run.close();

                assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the parked consumption must be finished by the cancellation");
                assertEquals(0, consumed.get(), "no items may be relayed after the cancellation");
            } finally {
                // Release a still-parked consumption loop (pristine behavior) so the executor can close.
                gate.finish();
            }
        });
    }

    @Test
    public void cancelBeforeThePullIsArmedEndsTheConsumption() throws Throwable {
        var gate = new ParkedStreamer();
        gate.holdPull = new CountDownLatch(1);
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };
        var consumed = new AtomicInteger();

        withVirtual(exec -> {
            var run = source.forEach(_ -> consumed.getAndIncrement(), new CompositeDisposable(), exec);
            try {
                awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The pull did not start");
                run.close();
                gate.holdPull.countDown();

                assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the held consumption must be finished by the cancellation");
                assertEquals(1, gate.pulls.get(), "no further pull may happen after the cancellation");
                assertEquals(0, consumed.get(), "no items may be relayed after the cancellation");
            } finally {
                // Release a still-parked consumption loop (pristine behavior) so the executor can close.
                gate.finish();
            }
        });
    }

    @Test
    public void cancelRetiresAParkedPullOfTheBiConsumerLoop() throws Throwable {
        var gate = new ParkedStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };
        var consumed = new AtomicInteger();

        withVirtual(exec -> {
            var run = source.forEach((_, _) -> consumed.getAndIncrement(), new CompositeDisposable(), exec);
            try {
                awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The pull did not start");
                run.close();

                assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the parked consumption must be finished by the cancellation");
                assertEquals(0, consumed.get(), "no items may be relayed after the cancellation");
            } finally {
                // Release a still-parked consumption loop (pristine behavior) so the executor can close.
                gate.finish();
            }
        });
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
                var run = source.forEach(_ -> { }, new CompositeDisposable(), exec);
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
                var run = source.forEach(_ -> { }, new CompositeDisposable(), exec);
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

    @Test
    public void disposalWithAFailingPullReportsTheCrashBiConsumerLoop() throws Throwable {
        withErrorTracking(errors -> {
            var gate = new DisposeFailingStreamer();
            gate.disposeFailure = new TestException("dispose crash");
            Streamable<Integer> source = cancellation -> {
                cancellation.add(gate);
                return gate;
            };

            withVirtual(exec -> {
                var run = source.forEach((_, _) -> { }, new CompositeDisposable(), exec);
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
    public void disposeAfterAFailingPullReportsTheCrashBiConsumerLoop() throws Throwable {
        withErrorTracking(errors -> {
            var gate = new DisposeFailingStreamer();
            var hold = new CompletableFuture<Void>();
            gate.holdFinish = hold;
            Streamable<Integer> source = cancellation -> {
                cancellation.add(gate);
                return gate;
            };

            withVirtual(exec -> {
                var run = source.forEach((_, _) -> { }, new CompositeDisposable(), exec);
                try {
                    awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The pull did not start");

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
    public void failureAfterTheRetiredPullIsReportedConsumerLoop() throws Throwable {
        withErrorTracking(errors -> {
            var gate = new HoldNextStreamer();
            Streamable<Integer> source = cancellation -> {
                cancellation.add(gate);
                return gate;
            };

            withVirtual(exec -> {
                var run = source.forEach(_ -> { }, new CompositeDisposable(), exec);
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

    @Test
    public void failureAfterTheRetiredPullIsReportedBiConsumerLoop() throws Throwable {
        withErrorTracking(errors -> {
            var gate = new HoldNextStreamer();
            Streamable<Integer> source = cancellation -> {
                cancellation.add(gate);
                return gate;
            };

            withVirtual(exec -> {
                var run = source.forEach((_, _) -> { }, new CompositeDisposable(), exec);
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
