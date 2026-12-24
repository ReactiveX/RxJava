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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.concurrent.*;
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
import io.reactivex.rxjava4.functions.Predicate;

import static org.junit.jupiter.api.Assertions.assertTrue;

public class StreamableRetryTest extends StreamableBaseTest {

    @Test
    public void normal() throws Throwable {
        Streamable.range(1, 5)
        .retry(5)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void errorDebug() throws Throwable {
        withCachedExecutor(exec -> {
            Streamable.error(new TestException())
            .retry(5)
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertFailure(TestException.class);
        });
    }

    @Test
    public void error() throws Throwable {
        Streamable.error(new TestException())
        .retry(5)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void firstErrors() throws Throwable {
        AtomicInteger counter = new AtomicInteger();
        Streamable.defer(() -> {
            if (counter.getAndIncrement() == 0) {
                return Streamable.error(new TestException());
            }
            return Streamable.range(1, 5);
        })
        .retry(5)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void firstErrorsDebug() throws Throwable {
        withCachedExecutor(exec -> {
            AtomicInteger counter = new AtomicInteger();
            Streamable.defer(() -> {
                if (counter.getAndIncrement() == 0) {
                    return Streamable.error(new TestException());
                }
                return Streamable.range(1, 5);
            })
            .retry(5)
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertResult(1, 2, 3, 4, 5);
        });
    }

    @Test
    public void functionCrashes() throws Throwable {
        Streamable.error(new TestException())
        .retry(_ -> { throw new IOException(); })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class)
        .assertError(e -> e.getSuppressed()[0] instanceof TestException);
    }

    @Test
    public void errorComplete() throws Throwable {
        Streamable.error(new TestException())
        .retryWhen((_, _) -> CompletableFuture.completedStage(false))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void errorAndFinishCrash() throws Throwable {
        StreamableFailingFinish.MAIN_FAILS
        .retryWhen((_, _) -> CompletableFuture.completedStage(false))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void timeoutWhen() throws Throwable {
        var ts = Streamable.error(new TestException())
        .retryWhen((_, _) -> new CompletableFuture<>())
        .test();

        ts.awaitOnSubscribe(1, TimeUnit.SECONDS);

        Thread.sleep(100);

        ts.cancel();
    }

    @Test
    public void retryPredicateFalse() {
        Streamable.error(new TestException())
        .retry(_ -> false)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void retryBiPredicateFalse() {
        Streamable.error(new TestException())
        .retry((_, _) -> false)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void retryBiPredicateTrueOnce() {
        AtomicInteger counter = new AtomicInteger();
        Streamable.defer(() -> {
            if (counter.getAndIncrement() == 0) {
                return Streamable.error(new TestException());
            }
            return Streamable.range(1, 5);
        })
        .retry((c, _) -> c < 1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void retryPredicateTrueOnce() {
        AtomicInteger counter = new AtomicInteger();
        Streamable.defer(() -> {
            if (counter.getAndIncrement() == 0) {
                return Streamable.error(new TestException());
            }
            return Streamable.range(1, 5);
        })
        .retry(_ -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void retryTimesPredicateTrueOnce() {
        AtomicInteger counter = new AtomicInteger();
        Streamable.defer(() -> {
            if (counter.getAndIncrement() == 0) {
                return Streamable.error(new TestException());
            }
            return Streamable.range(1, 5);
        })
        .retry(1, _ -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void retryTimesPredicateRetriesExhausted() {
        AtomicInteger counter = new AtomicInteger();
        Streamable.defer(() -> {
            counter.getAndIncrement();
            return Streamable.error(new TestException());
        })
        .retry(2, _ -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
        assertEquals(3, counter.get());
    }

    @Test
    public void retryTimesPredicateFalseImmediately() {
        AtomicInteger counter = new AtomicInteger();
        Streamable.defer(() -> {
            counter.getAndIncrement();
            return Streamable.error(new TestException());
        })
        .retry(5, _ -> false)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
        assertEquals(1, counter.get());
    }

    @Test
    public void retryTimesZeroPredicate() {
        AtomicInteger counter = new AtomicInteger();
        Streamable.defer(() -> {
            counter.getAndIncrement();
            return Streamable.error(new TestException());
        })
        .retry(0, _ -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
        assertEquals(1, counter.get());
    }

    @Test
    public void retryTimesPredicateNormal() throws Throwable {
        Streamable.range(1, 5)
        .retry(2, _ -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void retryNegativeTimesPredicate() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).retry(-1, _ -> true));
    }

    @Test
    public void retryTimesNullPredicate() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).retry(1, (Predicate<Throwable>)null));
    }

    @Test
    public void retryInfiniteNormal() throws Throwable {
        Streamable.just(1)
        .retry()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void retryInfiniteRetriesUntilSuccess() throws Throwable {
        AtomicInteger counter = new AtomicInteger();
        Streamable.defer(() -> {
            if (counter.incrementAndGet() < 4) {
                return Streamable.error(new TestException());
            }
            return Streamable.just(counter.get());
        })
        .retry()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(4);
    }

    /**
     * A source that counts how many times it was streamed and whose pulls park on
     * a stage the test resolves manually; disposing or finishing the streamer
     * settles a parked pull with a {@code CancellationException}, the same way the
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

        void fail(Throwable e) {
            var cf = pending.getAndSet(null);
            if (cf != null) {
                cf.completeExceptionally(e);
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
            parent.fail(new CancellationException());
            var fs = finishStage;
            return fs != null ? fs : Streamer.FINISHED;
        }

        @Override
        public void dispose() {
            parent.fail(new CancellationException());
        }

        @Override
        public boolean isDisposed() {
            return false;
        }
    }

    @Test
    public void cancelDuringRunDoesNotConsultHandlerOrResubscribe() throws Throwable {
        var source = new RunCountingParkedSource();
        AtomicInteger handlerCalls = new AtomicInteger();
        var handlerGate = new CompletableFuture<Boolean>();
        var canceller = new CompositeDisposable();

        var streamer = source.retryWhen((_, _) -> {
            handlerCalls.getAndIncrement();
            return handlerGate;
        }).stream(canceller);

        var pull = streamer.next();
        // the first run parks its pull on the manual source

        canceller.dispose();
        // disposing retires the parked pull; the pristine engine absorbs it as a
        // failure, consults the handler again and, once the decision resolves,
        // resubscribes the source

        handlerGate.complete(true);

        assertEquals(1, source.streamCalls.get(), "The source must not be resubscribed after cancellation");
        assertEquals(0, handlerCalls.get(), "The retry handler must not be consulted after cancellation");
        assertTrue(pull.toCompletableFuture().isDone(), "A pull parked before cancellation must settle on cancellation");
    }

    @Test
    public void finishDuringPendingHandlerDoesNotResubscribe() throws Throwable {
        var source = new RunCountingParkedSource();
        var handlerGate = new CompletableFuture<Boolean>();
        var canceller = new CompositeDisposable();

        var streamer = source.retryWhen((_, _) -> handlerGate).stream(canceller);

        var pull = streamer.next();
        // the run fails, the engine parks on the retry decision

        source.fail(new TestException());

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

        var streamer = source.retryWhen((_, _) -> {
            handlerCalls.getAndIncrement();
            return handlerGate;
        }).stream(canceller);

        var pull = streamer.next();
        source.holdFinish(finishStage);
        // the run fails, the engine starts finalizing it, but the inner
        // finish stage only settles later
        source.fail(new TestException());

        canceller.dispose();

        finishStage.complete(null);
        // the finalization settles after the cancellation: the pristine engine
        // consults the handler at that point

        assertEquals(1, source.streamCalls.get(), "The source must not be resubscribed after cancellation");
        assertEquals(0, handlerCalls.get(), "The retry handler must not be consulted after cancellation");
    }

    @Test
    public void failingFinalizationAfterCancelReleasesThePull() throws Throwable {
        var source = new RunCountingParkedSource();
        var finishStage = new CompletableFuture<Void>();
        AtomicInteger handlerCalls = new AtomicInteger();
        var handlerGate = new CompletableFuture<Boolean>();
        var canceller = new CompositeDisposable();

        var streamer = source.retryWhen((_, _) -> {
            handlerCalls.getAndIncrement();
            return handlerGate;
        }).stream(canceller);

        var pull = streamer.next();
        source.holdFinish(finishStage);
        source.fail(new TestException());

        canceller.dispose();

        finishStage.completeExceptionally(new IOException("finish crash"));
        // the finalization itself fails after the cancellation: the failure
        // releases the consumer's pull and the handler stays out

        assertEquals(1, source.streamCalls.get(), "The source must not be resubscribed after cancellation");
        assertEquals(0, handlerCalls.get(), "The retry handler must not be consulted after cancellation");
        assertTrue(pull.toCompletableFuture().isDone(), "The pull must settle when the finalization settles");
    }

    @Test
    public void finishDuringFinalizationDoesNotConsultHandler() throws Throwable {
        var source = new RunCountingParkedSource();
        var finishStage = new CompletableFuture<Void>();
        AtomicInteger handlerCalls = new AtomicInteger();
        var handlerGate = new CompletableFuture<Boolean>();
        var canceller = new CompositeDisposable();

        var streamer = source.retryWhen((_, _) -> {
            handlerCalls.getAndIncrement();
            return handlerGate;
        }).stream(canceller);

        var pull = streamer.next();
        source.holdFinish(finishStage);
        source.fail(new TestException());

        streamer.finish();

        finishStage.complete(null);
        // the finalization settles after the downstream finished: the pristine
        // engine consults the handler at that point

        assertEquals(1, source.streamCalls.get(), "The source must not be resubscribed after finish");
        assertEquals(0, handlerCalls.get(), "The retry handler must not be consulted after finish");
    }

    @Test
    public void retryInfiniteRetriesUntilSuccessDebug() throws Throwable {
        withCachedExecutor(exec -> {
            AtomicInteger counter = new AtomicInteger();
            Streamable.defer(() -> {
                if (counter.incrementAndGet() < 4) {
                    return Streamable.error(new TestException());
                }
                return Streamable.just(counter.get());
            })
            .retry()
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertResult(4);
        });
    }

    @Test
    public void retryUntilNormal() throws Throwable {
        AtomicInteger counter = new AtomicInteger();
        Streamable.defer(() -> {
            if (counter.incrementAndGet() < 3) {
                return Streamable.error(new TestException());
            }
            return Streamable.just(counter.get());
        })
        .retryUntil(() -> false)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(3);
    }

    @Test
    public void retryUntilStopsRetrying() throws Throwable {
        AtomicInteger counter = new AtomicInteger();
        Streamable.defer(() -> {
            counter.incrementAndGet();
            return Streamable.error(new TestException());
        })
        .retryUntil(() -> counter.get() >= 3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
        assertEquals(3, counter.get());
    }

    @Test
    public void retryUntilStopsImmediately() throws Throwable {
        AtomicInteger counter = new AtomicInteger();
        Streamable.defer(() -> {
            counter.incrementAndGet();
            return Streamable.error(new TestException());
        })
        .retryUntil(() -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
        assertEquals(1, counter.get());
    }

    @Test
    public void retryUntilSuccessDoesntCallStop() throws Throwable {
        Streamable.range(1, 5)
        .retryUntil(() -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void retryUntilStopCrashes() throws Throwable {
        Streamable.error(new TestException())
        .retryUntil(() -> { throw new IOException(); })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class);
    }

    @Test
    public void retryUntilNullSupplier() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).retryUntil(null));
    }
}
