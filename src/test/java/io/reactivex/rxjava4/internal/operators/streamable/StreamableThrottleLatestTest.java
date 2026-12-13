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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.core.config.SampleConfig;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.*;

public class StreamableThrottleLatestTest extends StreamableBaseTest {

    @Test
    public void throttleLatestInterval() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleLatest(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // 1 opens the window, 2 is replaced by 3 which closes the window,
        // 4 is replaced by 5 which is still held back when the upstream completes
        to.assertResult(1L, 3L);
    }

    @Test
    public void throttleLatestEveryItemStartsItsOwnWindow() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleLatest(50, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // every item arrives after its predecessor's window closed empty, none is held back
        to.assertResult(1L, 2L, 3L);
    }

    @Test
    public void throttleLatestCompletionDropsPending() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleLatest(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // the window of 1 is still open when the upstream completes: the held 3 is dropped
        to.assertResult(1L);
    }

    @Test
    public void throttleLatestEmitLast() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 3, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleLatest(250, TimeUnit.MILLISECONDS, scheduler, SampleConfig.EMIT_LAST)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L, 3L);
    }

    @Test
    public void throttleLatestConfigOnDropped() {
        var scheduler = new TestScheduler();
        var dropped = new ArrayList<Long>();

        var to = Streamable.intervalRange(1, 3, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleLatest(250, TimeUnit.MILLISECONDS, scheduler, new SampleConfig<>(dropped::add))
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L);
        // 2 is replaced by 3 within the window, 3 is dropped on completion
        assertEquals(List.of(2L, 3L), dropped);
    }

    @Test
    public void throttleLatestOnDropped() {
        var scheduler = new TestScheduler();
        var dropped = new ArrayList<Long>();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleLatest(250, TimeUnit.MILLISECONDS, scheduler, new SampleConfig<>(false, dropped::add))
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L, 3L);
        assertEquals(List.of(2L, 4L, 5L), dropped);
    }

    @Test
    public void throttleLatestOnDroppedNotInvokedWithoutDrops() {
        var scheduler = new TestScheduler();
        var dropped = new ArrayList<Long>();

        var to = Streamable.intervalRange(1, 3, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleLatest(50, TimeUnit.MILLISECONDS, scheduler, new SampleConfig<>(dropped::add))
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L, 2L, 3L);
        assertEquals(List.of(), dropped);
    }

    @Test
    public void throttleLatestOnDroppedCrash() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleLatest(250, TimeUnit.MILLISECONDS, scheduler, new SampleConfig<>(false, _ -> {
                    throw new TestException("drop crash");
                }))
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        // 2 is replaced by 3 at 200ms and the callback for the drop crashes
        to.assertFailure(TestException.class, 1L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLatestOnDroppedCrashOnCompletion() {
        var scheduler = new TestScheduler();

        var to = Streamable.range(1, 2)
                .throttleLatest(1, TimeUnit.MINUTES, scheduler, new SampleConfig<>(false, _ -> {
                    throw new TestException("drop crash");
                }))
                .toObservable()
                .test();

        // 2 is still held back when the upstream completes and the callback for the drop crashes
        to.awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLatestEmpty() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>empty()
                .throttleLatest(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();

        Streamable.<Integer>empty()
                .throttleLatest(1, TimeUnit.MINUTES, scheduler, SampleConfig.EMIT_LAST)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void throttleLatestErrorDropsPending() {
        var scheduler = new TestScheduler();
        var source = new ManualSource<Integer>();

        var to = source
                .throttleLatest(1, TimeUnit.MINUTES, scheduler)
                .toObservable()
                .test();

        // 1 is relayed at once, 2 is held back for the open window
        source.emit(1);
        source.emit(2);
        source.failSource(new TestException());

        to.awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class, 1);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLatestError() {
        var scheduler = new TestScheduler();

        Streamable.<Integer>error(new TestException())
                .throttleLatest(1, TimeUnit.MINUTES, scheduler)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void throttleLatestDefaultScheduler() {
        Streamable.<Integer>empty()
                .throttleLatest(1, TimeUnit.MINUTES)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void throttleLatestTakeEarlyCancel() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 10, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .throttleLatest(250, TimeUnit.MILLISECONDS, scheduler)
                .take(1)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertResult(1L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLatestAsyncError() {
        var scheduler = new TestScheduler();

        var to = Streamable.intervalRange(1, 5, 0, 100, TimeUnit.MILLISECONDS, scheduler)
                .map(v -> {
                    if (v == 4L) {
                        throw new TestException("boom");
                    }
                    return v;
                })
                .throttleLatest(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        to.assertFailure(TestException.class, 1L, 3L);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLatestDisposedWhileWaiting() {
        var scheduler = new TestScheduler();

        var to = Streamable.<Integer>never()
                .throttleLatest(250, TimeUnit.MILLISECONDS, scheduler)
                .toObservable()
                .test();

        scheduler.advanceTimeBy(500, TimeUnit.MILLISECONDS);
        to.assertEmpty();

        to.dispose();
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLatestPullsUpstreamWithoutConsumerDemand() throws Exception {
        var scheduler = new TestScheduler();
        var source = new ManualSource<Long>();

        var streamer = source
                .throttleLatest(1, TimeUnit.MINUTES, scheduler)
                .stream(new CompositeDisposable());

        // the upstream is pulled as soon as the sequence is realized, before any consumer pull
        source.awaitParked();
        source.emit(1L);
        source.awaitParked();
        source.emit(2L);
        source.emit(3L);
        source.awaitParked();

        // the window of 1 closes: the held 2 was replaced by 3
        scheduler.advanceTimeBy(1, TimeUnit.MINUTES);

        source.completeSource();

        // every selected item was queued for the consumer that never pulled so far
        assertTrue(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(1L, streamer.current());
        assertTrue(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(3L, streamer.current());
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLatestFinishWhileUpstreamPullPending() throws Exception {
        var scheduler = new TestScheduler();
        var source = new ManualSource<Integer>();

        var streamer = source
                .throttleLatest(1, TimeUnit.MINUTES, scheduler)
                .stream(new CompositeDisposable());
        source.awaitParked();

        var finishStage = streamer.finish().toCompletableFuture();
        assertFalse(finishStage.isDone(), "the finish must wait for the outstanding upstream pull");
        // a repeated finish returns the same pending stage
        assertSame(finishStage, streamer.finish().toCompletableFuture());

        // the item arriving after the finish request is ignored
        source.emit(1);
        finishStage.get(5, TimeUnit.SECONDS);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLatestTimerIgnoredAfterFinish() throws Exception {
        var scheduler = new TestScheduler();
        var source = new ManualSource<Long>();

        var streamer = source
                .throttleLatest(1, TimeUnit.MINUTES, scheduler)
                .stream(new CompositeDisposable());
        source.awaitParked();
        source.emit(1L);
        source.awaitParked();

        var finishStage = streamer.finish().toCompletableFuture();
        assertFalse(finishStage.isDone());

        // the window closes while the finish waits for the outstanding pull
        scheduler.advanceTimeBy(2, TimeUnit.MINUTES);
        assertFalse(finishStage.isDone());
        assertEquals(0, scheduler.runnableCount());

        source.completeSource();
        finishStage.get(5, TimeUnit.SECONDS);
    }

    @Test
    public void throttleLatestUpstreamFinishError() throws Exception {
        var scheduler = new TestScheduler();
        var source = new ManualSource<Integer>();
        source.failFinish = true;

        var streamer = source
                .throttleLatest(1, TimeUnit.MINUTES, scheduler)
                .stream(new CompositeDisposable());
        source.awaitParked();

        var finishStage = streamer.finish().toCompletableFuture();
        source.completeSource();

        // the failure of the outstanding pull's finish is relayed to the consumer
        var ex = assertThrows(ExecutionException.class, () -> finishStage.get(5, TimeUnit.SECONDS));
        assertInstanceOf(TestException.class, ex.getCause());
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLatestFinishReentrantInSyncPull() throws Exception {
        assertReentrantFinishStopsSyncPull(0);
        assertReentrantFinishStopsSyncPull(1);
        assertReentrantFinishStopsSyncPull(2);
    }

    @Test
    public void throttleLatestRealizedDisposed() throws Exception {
        var scheduler = new TestScheduler();
        var source = new ManualSource<Integer>();
        var cs = new CompositeDisposable();
        cs.dispose();

        var streamer = source
                .throttleLatest(1, TimeUnit.MINUTES, scheduler)
                .stream(cs);

        // the cancellation was disposed before the realization: the upstream is never pulled
        assertFalse(source.isParked());
        assertEquals(0, scheduler.runnableCount());
        assertThrows(CancellationException.class, () -> streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLatestFinishWhileIdle() throws Exception {
        var scheduler = new TestScheduler();

        // the synchronous source is consumed during the realization
        var streamer = Streamable.just(1)
                .throttleLatest(1, TimeUnit.MINUTES, scheduler)
                .stream(new CompositeDisposable());

        assertTrue(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(1, streamer.current());
        assertFalse(streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLatestCancellationFailsParkedConsumer() throws Exception {
        var scheduler = new TestScheduler();
        var cs = new CompositeDisposable();
        var source = new ManualSource<Integer>();

        var streamer = source
                .throttleLatest(1, TimeUnit.MINUTES, scheduler)
                .stream(cs);
        source.awaitParked();

        var stage = streamer.next().toCompletableFuture();
        // the engine is registered with the consumer's cancellation as a Disposable
        var engine = assertInstanceOf(Disposable.class, streamer);
        assertFalse(engine.isDisposed());

        cs.dispose();

        // the parked pull fails with a cancellation
        assertThrows(CancellationException.class, () -> stage.get(5, TimeUnit.SECONDS));
        assertTrue(engine.isDisposed());
        // the second disposal is a no-op
        cs.dispose();
    }

    @Test
    public void throttleLatestCancellationWithCancellingSource() {
        var scheduler = new TestScheduler();
        var cs = new CompositeDisposable();

        var streamer = Streamable.<Integer>never()
                .throttleLatest(1, TimeUnit.MINUTES, scheduler)
                .stream(cs);
        var stage = streamer.next().toCompletableFuture();

        // the source cancels its outstanding pull, the CancellationException is not relayed
        cs.dispose();

        assertThrows(CancellationException.class, () -> stage.get(5, TimeUnit.SECONDS));
        assertEquals(0, scheduler.runnableCount());
    }

    @Test
    public void throttleLatestUpstreamStageCancelled() {
        var scheduler = new TestScheduler();

        var to = new CancelledSource()
                .throttleLatest(1, TimeUnit.MINUTES, scheduler)
                .toObservable()
                .test();

        to.awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(CancellationException.class);
    }

    @Test
    public void throttleLatestNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleLatest(1, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleLatest(1, null, Schedulers.trampoline()));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleLatest(1, TimeUnit.SECONDS, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleLatest(1, null, Schedulers.trampoline(), SampleConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleLatest(1, TimeUnit.SECONDS, null, SampleConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).throttleLatest(1, TimeUnit.SECONDS, Schedulers.trampoline(), null));
    }

    /**
     * The {@code Observable} bridge finishes the streamer from within the completion of the pull
     * it observed: a synchronous upstream terminal arriving while the consumer is pulling must
     * still finish the engine exactly once.
     * @param terminal 0 for a completion, 1 for a failure, 2 for a cancelled stage
     */
    static void assertReentrantFinishStopsSyncPull(int terminal) throws Exception {
        var scheduler = new TestScheduler();
        var source = new ManualSource<Integer>();

        var streamer = source
                .throttleLatest(1, TimeUnit.MINUTES, scheduler)
                .stream(new CompositeDisposable());
        source.awaitParked();

        var done = new CompletableFuture<Void>();
        pullUntilDone(streamer, done);

        // 1 arrives asynchronously, the held 2 and the terminal arrive synchronously afterwards
        source.stageItem(2);
        switch (terminal) {
        case 0 -> source.stageCompletion();
        case 1 -> source.stageFailure(new TestException());
        default -> source.stageCancelled();
        }
        source.emit(1);

        done.get(5, TimeUnit.SECONDS);
        assertTrue(streamer.finish().toCompletableFuture().isDone());
        assertEquals(0, scheduler.runnableCount());
    }

    static void pullUntilDone(Streamer<Integer> streamer, CompletableFuture<Void> done) {
        streamer.next().whenComplete((hasNext, ex) -> {
            if (ex == null && hasNext) {
                pullUntilDone(streamer, done);
            } else {
                streamer.finish().whenComplete((_, _) -> done.complete(null));
            }
        });
    }

    static final class ManualSource<T> implements Streamable<T> {

        final AtomicReference<CompletableFuture<Boolean>> pending = new AtomicReference<>();

        /// Results the next pulls return without parking, consumed in order.
        final ArrayDeque<Staged<T>> staged = new ArrayDeque<>();

        volatile T current;

        volatile boolean failFinish;

        record Staged<U>(U item, CompletableFuture<Boolean> stage) { }

        @Override
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
            return new ManualStreamer<>(this);
        }

        @NonNull CompletionStage<Boolean> next() {
            var entry = staged.poll();
            if (entry != null) {
                if (entry.item() != null) {
                    current = entry.item();
                }
                return entry.stage();
            }
            var cf = new CompletableFuture<Boolean>();
            if (!pending.compareAndSet(null, cf)) {
                cf.completeExceptionally(new IllegalStateException("overlapping next()"));
            }
            return cf;
        }

        void stageItem(T item) {
            staged.add(new Staged<>(item, CompletableFuture.completedFuture(true)));
        }

        void stageCompletion() {
            staged.add(new Staged<>(null, CompletableFuture.completedFuture(false)));
        }

        void stageFailure(Throwable ex) {
            staged.add(new Staged<>(null, CompletableFuture.failedFuture(ex)));
        }

        void stageCancelled() {
            var cf = new CompletableFuture<Boolean>();
            cf.cancel(false);
            staged.add(new Staged<>(null, cf));
        }

        void emit(T item) {
            current = item;
            var cf = pending.getAndSet(null);
            if (cf != null) {
                cf.complete(true);
            }
        }

        void completeSource() {
            var cf = pending.getAndSet(null);
            if (cf != null) {
                cf.complete(false);
            }
        }

        void failSource(Throwable ex) {
            var cf = pending.getAndSet(null);
            if (cf != null) {
                cf.completeExceptionally(ex);
            }
        }

        boolean isParked() {
            return pending.get() != null;
        }

        void awaitParked() throws Exception {
            // the engine re-pulls synchronously when its outstanding pull settles
            var end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!isParked()) {
                if (System.nanoTime() >= end) {
                    throw new TimeoutException("source did not park a pull in time");
                }
                Thread.yield();
            }
        }
    }

    static final class ManualStreamer<T> implements Streamer<T> {

        final ManualSource<T> parent;

        ManualStreamer(ManualSource<T> parent) {
            this.parent = parent;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            return parent.next();
        }

        @Override
        public @NonNull T current() {
            return parent.current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            return parent.failFinish ? CompletableFuture.failedFuture(new TestException("finish crash")) : FINISHED;
        }
    }

    static final class CancelledSource implements Streamable<Integer> {

        @Override
        public @NonNull Streamer<@NonNull Integer> stream(@NonNull StreamerCancellation cancellation) {
            return new CancelledStreamer();
        }
    }

    static final class CancelledStreamer implements Streamer<Integer> {

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            cf.cancel(false);
            return cf;
        }

        @Override
        public @NonNull Integer current() {
            return 0;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            return FINISHED;
        }
    }
}
