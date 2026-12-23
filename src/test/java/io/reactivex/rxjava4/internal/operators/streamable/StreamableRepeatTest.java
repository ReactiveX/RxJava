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

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableRepeatTest extends StreamableBaseTest {

    @Test
    public void normal() throws Throwable {
        Streamable.just(1)
        .repeat(5)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 1, 1, 1, 1);
    }

    @Test
    public void zero() throws Throwable {
        Streamable.just(1)
        .repeat(0)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void one() throws Throwable {
        Streamable.just(1)
        .repeat(1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void empty() throws Throwable {
        Streamable.empty()
        .repeat(5)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void error() throws Throwable {
        Streamable.error(new TestException())
        .repeat(5)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void finishCrash() throws Throwable {
        StreamableFailingFinish.MAIN_COMPLETES
        .repeat(5)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void normalDeferred() throws Throwable {
        var counter = new AtomicInteger();
        Streamable.defer(() -> Streamable.just(counter.incrementAndGet()))
        .repeat(5)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void normalDontRepeat() throws Throwable {
        Streamable.range(1, 5)
        .repeatWhenStage(_ -> CompletableFuture.completedStage(false))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void failDontRepeat() throws Throwable {
        Streamable.range(1, 5)
        .repeatWhenStage(_ -> CompletableFuture.failedStage(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1, 2, 3, 4, 5);
    }

    @Test
    public void timeoutWhen() throws Throwable {
        var ts = Streamable.empty()
        .repeatWhenStage(_ -> new CompletableFuture<>())
        .test();

        ts.awaitOnSubscribe(1, TimeUnit.SECONDS);

        Thread.sleep(100);

        ts.cancel();
    }

    @Test
    public void functionCrashes() throws Throwable {
        Streamable.just(1)
        .repeatWhenStage(_ -> { throw new TestException(); })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void functionCrashesDebug() throws Throwable {
        withCachedExecutor(exec -> {
            Streamable.just(1)
            .repeatWhenStage(_ -> { throw new TestException(); })
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertFailure(TestException.class, 1);
        });
    }

    @Test
    public void functionCrashesEmptyDebug() throws Throwable {
        withCachedExecutor(exec -> {
            Streamable.empty()
            .repeatWhenStage(_ -> { throw new TestException(); })
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertFailure(TestException.class);
        });
    }

    @Test
    public void infiniteNormalBounded() throws Throwable {
        Streamable.just(1)
        .repeat()
        .take(5)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 1, 1, 1, 1);
    }

    @Test
    public void infiniteResubscribes() throws Throwable {
        var counter = new AtomicInteger();
        Streamable.defer(() -> Streamable.just(counter.incrementAndGet()))
        .repeat()
        .take(5)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void infiniteErrorStops() throws Throwable {
        Streamable.error(new TestException())
        .repeat()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void repeatUntilNormal() throws Throwable {
        var counter = new AtomicInteger();
        Streamable.defer(() -> Streamable.just(counter.incrementAndGet()))
        .repeatUntil(() -> counter.get() >= 4)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4);
        assertEquals(4, counter.get());
    }

    @Test
    public void repeatUntilStopsImmediately() throws Throwable {
        var counter = new AtomicInteger();
        Streamable.defer(() -> {
            counter.incrementAndGet();
            return Streamable.range(1, 5);
        })
        .repeatUntil(() -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
        assertEquals(1, counter.get());
    }

    @Test
    public void repeatUntilEmpty() throws Throwable {
        Streamable.empty()
        .repeatUntil(() -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void repeatUntilErrorStops() throws Throwable {
        var counter = new AtomicInteger();
        Streamable.defer(() -> {
            counter.incrementAndGet();
            return Streamable.error(new TestException());
        })
        .repeatUntil(() -> false)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
        assertEquals(1, counter.get());
    }

    @Test
    public void repeatUntilStopCrashes() throws Throwable {
        Streamable.just(1)
        .repeatUntil(() -> { throw new TestException(); })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void repeatUntilNullSupplier() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).repeatUntil(null));
    }

    /**
     * A source that counts how many times it was streamed; its first pull parks on
     * a stage the test resolves manually and its second pull completes the run,
     * driving the repeat decision; disposing or finishing the streamer settles a
     * parked pull with a {@code CancellationException}, the same way the
     * pull-retire protocol of the real sources does.
     */
    static final class RunCountingParkedSource implements Streamable<Integer> {

        final AtomicInteger streamCalls = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> pending = new AtomicReference<>();

        volatile ParkedStreamer last;

        volatile Integer current;

        @Override
        public @NonNull Streamer<Integer> stream(@NonNull StreamerCancellation cancellation) {
            streamCalls.getAndIncrement();
            var s = new ParkedStreamer(this);
            last = s;
            cancellation.add(s);
            return s;
        }

        void holdFinish(CompletionStage<Void> fs) {
            last.finishStage = fs;
        }

        void settle(Boolean v) {
            var cf = pending.getAndSet(null);
            if (cf != null) {
                cf.complete(v);
            }
        }

        void retire() {
            var cf = pending.getAndSet(null);
            if (cf != null) {
                cf.completeExceptionally(new CancellationException());
            }
        }
    }

    static final class ParkedStreamer implements Streamer<Integer>, Disposable {

        final RunCountingParkedSource parent;

        /// When set, [finish] hands out this stage instead of settling at once,
        /// letting the test resolve the finalization after the downstream ended.
        volatile CompletionStage<Void> finishStage;

        ParkedStreamer(RunCountingParkedSource parent) {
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
        public @NonNull Integer current() {
            return parent.current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            parent.settle(false);
            var fs = finishStage;
            return fs != null ? fs : Streamer.FINISHED;
        }

        @Override
        public void dispose() {
            parent.retire();
        }

        @Override
        public boolean isDisposed() {
            return false;
        }
    }

    @Test
    public void finishDuringPendingHandlerDoesNotResubscribe() throws Throwable {
        var source = new RunCountingParkedSource();
        var handlerGate = new CompletableFuture<Boolean>();
        var canceller = new CompositeDisposable();

        var streamer = source.repeatWhenStage(_ -> handlerGate).stream(canceller);

        var pull = streamer.next();
        // the first run parks its pull on the manual source

        source.settle(false);
        // the run completes, the engine parks on the repeat decision

        streamer.finish();
        // graceful end while the decision is pending; resolving it afterwards
        // must not restart the source

        handlerGate.complete(true);

        assertEquals(1, source.streamCalls.get(), "The source must not be resubscribed after finish");
        assertTrue(pull.toCompletableFuture().isDone(), "A pull parked before finish must settle on finish");
    }

    @Test
    public void cancelDuringFinalizationDoesNotConsultHandler() throws Throwable {
        var source = new RunCountingParkedSource();
        var finishStage = new CompletableFuture<Void>();
        AtomicInteger handlerCalls = new AtomicInteger();
        var handlerGate = new CompletableFuture<Boolean>();
        var canceller = new CompositeDisposable();

        var streamer = source.repeatWhenStage(_ -> {
            handlerCalls.getAndIncrement();
            return handlerGate;
        }).stream(canceller);

        var pull = streamer.next();
        source.holdFinish(finishStage);
        // the first run completes, the engine starts finalizing it, but the
        // inner finish stage only settles later
        source.settle(false);

        canceller.dispose();

        finishStage.complete(null);
        // the finalization settles after the cancellation: the pristine engine
        // consults the handler at that point

        assertEquals(1, source.streamCalls.get(), "The source must not be resubscribed after cancellation");
        assertEquals(0, handlerCalls.get(), "The repeat handler must not be consulted after cancellation");
    }

    @Test
    public void finishDuringFinalizationDoesNotConsultHandler() throws Throwable {
        var source = new RunCountingParkedSource();
        var finishStage = new CompletableFuture<Void>();
        AtomicInteger handlerCalls = new AtomicInteger();
        var handlerGate = new CompletableFuture<Boolean>();
        var canceller = new CompositeDisposable();

        var streamer = source.repeatWhenStage(_ -> {
            handlerCalls.getAndIncrement();
            return handlerGate;
        }).stream(canceller);

        var pull = streamer.next();
        source.holdFinish(finishStage);
        source.settle(false);

        streamer.finish();

        finishStage.complete(null);
        // the finalization settles after the downstream finished: the pristine
        // engine consults the handler at that point

        assertEquals(1, source.streamCalls.get(), "The source must not be resubscribed after finish");
        assertEquals(0, handlerCalls.get(), "The repeat handler must not be consulted after finish");
    }
}
