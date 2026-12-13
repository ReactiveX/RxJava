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

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.TestScheduler;

public class StreamableBlockingIterableTest extends StreamableBaseTest {

    @Test
    public void blockingIterableNormal() {
        var list = new ArrayList<Integer>();

        for (var v : Streamable.range(1, 5).blockingIterable()) {
            list.add(v);
        }

        assertEquals(List.of(1, 2, 3, 4, 5), list);
    }

    @Test
    public void blockingIterableNextWithoutHasNext() {
        var iterator = Streamable.range(1, 3).blockingIterable().iterator();

        assertEquals(1, iterator.next());
        assertEquals(2, iterator.next());
        assertEquals(3, iterator.next());
    }

    @Test
    public void blockingIterableEmpty() {
        var iterator = Streamable.<Integer>empty().blockingIterable().iterator();

        assertFalse(iterator.hasNext());
        assertThrows(NoSuchElementException.class, iterator::next);
    }

    @Test
    public void blockingIterableHasNextStagesOnePull() {
        var source = new CountingStreamable<>(Streamable.range(1, 3), null);
        var iterator = source.blockingIterable().iterator();

        assertTrue(iterator.hasNext());
        assertTrue(iterator.hasNext());
        assertTrue(iterator.hasNext());
        assertEquals(1, iterator.next());
        assertTrue(iterator.hasNext());
        assertTrue(iterator.hasNext());
        assertEquals(2, iterator.next());
        assertEquals(3, iterator.next());

        assertEquals(3, source.pulls.get(), "one pull per item expected");
    }

    @Test
    public void blockingIterableExhaustionPullsOnceAndFinishesOnce() {
        var source = new CountingStreamable<>(Streamable.range(1, 3), null);
        var iterator = source.blockingIterable().iterator();

        iterator.next();
        iterator.next();
        iterator.next();
        assertEquals(3, source.pulls.get(), "one pull per item expected");
        assertEquals(0, source.finishes.get(), "finish awaited too early");

        assertFalse(iterator.hasNext());
        assertFalse(iterator.hasNext());
        assertFalse(iterator.hasNext());

        assertEquals(4, source.pulls.get(), "the end of the sequence must be pulled exactly once");
        assertEquals(1, source.finishes.get(), "finish awaited exactly once");
        assertThrows(NoSuchElementException.class, iterator::next);
        assertEquals(1, source.finishes.get(), "finish awaited twice");
    }

    @Test
    public void blockingIterableForEachRemaining() {
        var list = new ArrayList<Integer>();

        Streamable.range(1, 5).blockingIterable().iterator().forEachRemaining(list::add);

        assertEquals(List.of(1, 2, 3, 4, 5), list);
    }

    @Test
    public void blockingIterableErrorUncheckedIsSticky() throws Throwable {
        var iterator = Streamable.<Integer>error(new TestException("test")).blockingIterable().iterator();

        var ex1 = assertThrows(TestException.class, iterator::hasNext);
        var ex2 = assertThrows(TestException.class, iterator::hasNext);
        var ex3 = assertThrows(TestException.class, iterator::next);

        assertEquals("test", ex1.getMessage());
        assertSame(ex1, ex2, "a different exception rethrown by the second hasNext()");
        assertSame(ex1, ex3, "a different exception rethrown by next()");
    }

    @Test
    public void blockingIterableErrorChecked() throws Throwable {
        var iterator = Streamable.<Integer>error(new IOException()).blockingIterable().iterator();

        var ex = assertThrows(CompletionException.class, iterator::hasNext);

        assertTrue(ex.getCause() instanceof IOException, "Wrong exception? " + ex.getCause());
    }

    @Test
    public void blockingIterableErrorFatalIsRethrownAsIs() {
        var iterator = Streamable.<Integer>error(new AssertionError("fatal")).blockingIterable().iterator();

        var ex = assertThrows(AssertionError.class, iterator::hasNext);

        assertEquals("fatal", ex.getMessage());
    }

    @Test
    public void blockingIterableNextAndFinishCrash() throws Throwable {
        var iterator = StreamableFailingFinish.MAIN_FAILS.blockingIterable().iterator();

        var ex = assertThrows(TestException.class, iterator::hasNext);

        assertEquals("StreamableFailingFinish.next()", ex.getMessage());
        assertTrue(ex.getSuppressed()[0] instanceof TestException, "Wrong exception? " + ex.getSuppressed()[0]);
        assertEquals("StreamableFailingFinish.finish()", ex.getSuppressed()[0].getMessage());
    }

    @Test
    public void blockingIterableFinishCrash() throws Throwable {
        var iterator = StreamableFailingFinish.MAIN_COMPLETES.blockingIterable().iterator();

        var ex = assertThrows(TestException.class, iterator::hasNext);

        assertEquals("StreamableFailingFinish.finish()", ex.getMessage());
        assertEquals(0, ex.getSuppressed().length, "unexpected suppressed exceptions");
        var ex2 = assertThrows(TestException.class, iterator::hasNext);
        assertSame(ex, ex2, "a different exception rethrown by the second hasNext()");
    }

    @Test
    public void blockingIterableFinishCrashChecked() throws Throwable {
        var source = new CountingStreamable<>(Streamable.just(1), new IOException("finish"));
        var iterator = source.blockingIterable().iterator();

        assertEquals(1, iterator.next());

        var ex = assertThrows(CompletionException.class, iterator::hasNext);

        assertEquals("finish", ex.getCause().getMessage(), "Wrong exception? " + ex.getCause());
        assertEquals(1, source.finishes.get(), "finish awaited more than once");
    }

    @Test
    public void blockingIterableRemoveUnsupported() {
        var iterator = Streamable.range(1, 3).blockingIterable().iterator();

        var ex = assertThrows(UnsupportedOperationException.class, iterator::remove);

        assertEquals("remove", ex.getMessage());
    }

    @Test
    public void blockingIterableFreshIteratorRestreams() {
        var source = new CountingStreamable<>(Streamable.range(1, 3), null);
        var iterable = source.blockingIterable();

        var list1 = new ArrayList<Integer>();
        var list2 = new ArrayList<Integer>();
        iterable.iterator().forEachRemaining(list1::add);
        iterable.iterator().forEachRemaining(list2::add);

        assertEquals(List.of(1, 2, 3), list1);
        assertEquals(List.of(1, 2, 3), list2);
        assertEquals(8, source.pulls.get(), "each iterator must stream the source on its own");
        assertEquals(2, source.finishes.get(), "each iterator must finish its own stream");
    }

    @Test
    public void blockingIterableNullElement() {
        var source = new NullItemStreamable();
        var iterator = source.blockingIterable().iterator();

        var ex = assertThrows(NullPointerException.class, iterator::next);

        assertEquals("The upstream Streamable " + NullItemStreamable.class
                + " produced a null element!", ex.getMessage());
        assertEquals(1, source.finishes.get(), "finish awaited exactly once after a null element");
        assertSame(ex, assertThrows(NullPointerException.class, iterator::hasNext),
                "the null element failure is not sticky");
        assertEquals(1, source.finishes.get(), "finish awaited more than once");
    }

    @Test
    public void blockingIterableWaitsForTheNextItem() throws Throwable {
        var scheduler = new TestScheduler();
        var iterator = Streamable
                .intervalRange(1, 3, 1, 1, TimeUnit.SECONDS, scheduler)
                .blockingIterable().iterator();
        var first = new CompletableFuture<Long>();
        var thread = Thread.ofVirtual().start(() -> first.complete(iterator.next()));

        assertFalse(first.isDone(), "item received without any virtual time passing");

        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

        assertEquals(1L, first.get(5, TimeUnit.SECONDS));
        thread.join(5000);

        ((Disposable)iterator).dispose();
    }

    @Test
    public void blockingIterableDisposeBeforeTheEndFinishes() {
        var source = new CountingStreamable<>(Streamable.range(1, 5), null);
        var iterator = source.blockingIterable().iterator();

        assertEquals(1, iterator.next());
        assertEquals(2, iterator.next());
        assertEquals(0, source.finishes.get(), "finish awaited too early");

        ((Disposable)iterator).dispose();

        assertEquals(2, source.pulls.get(), "items pulled after disposal");
        assertEquals(1, source.finishes.get(), "finish awaited exactly once");
        assertTrue(((Disposable)iterator).isDisposed());
        assertFalse(iterator.hasNext(), "hasNext() reported an item after disposal");
        assertThrows(NoSuchElementException.class, iterator::next);
        assertEquals(1, source.finishes.get(), "finish awaited twice");
    }

    @Test
    public void blockingIterableDisposeStagedItemIsDropped() {
        var source = new CountingStreamable<>(Streamable.range(1, 5), null);
        var iterator = source.blockingIterable().iterator();

        assertTrue(iterator.hasNext());
        assertEquals(1, source.pulls.get());

        ((Disposable)iterator).dispose();

        assertThrows(NoSuchElementException.class, iterator::next);
        assertFalse(iterator.hasNext());
        assertEquals(1, source.pulls.get(), "items pulled after disposal");
        assertEquals(1, source.finishes.get(), "finish awaited exactly once");
    }

    @Test
    public void blockingIterableDisposeWithoutPullFinishes() {
        var source = new CountingStreamable<>(Streamable.range(1, 5), null);
        var iterator = source.blockingIterable().iterator();

        ((Disposable)iterator).dispose();

        assertEquals(0, source.pulls.get(), "items pulled after disposal");
        assertEquals(1, source.finishes.get(), "finish awaited exactly once");
        assertFalse(iterator.hasNext());
        assertThrows(NoSuchElementException.class, iterator::next);
    }

    @Test
    public void blockingIterableDisposeIsIdempotent() {
        var source = new CountingStreamable<>(Streamable.range(1, 5), null);
        var iterator = source.blockingIterable().iterator();

        assertEquals(1, iterator.next());

        ((Disposable)iterator).dispose();
        ((Disposable)iterator).dispose();

        assertEquals(1, source.finishes.get(), "finish awaited more than once");
        assertEquals(1, source.pulls.get(), "items pulled after disposal");
    }

    @Test
    public void blockingIterableDisposeAfterExhaustionDoesNotFinishTwice() {
        var source = new CountingStreamable<>(Streamable.range(1, 3), null);
        var iterator = source.blockingIterable().iterator();

        iterator.forEachRemaining(_ -> { });

        ((Disposable)iterator).dispose();

        assertEquals(1, source.finishes.get(), "finish awaited more than once");
        assertTrue(((Disposable)iterator).isDisposed());
        assertFalse(iterator.hasNext());
    }

    @Test
    public void blockingIterableDisposeWhileWaitingCancelsThePull() throws Throwable {
        var source = new WaitingStreamable(null, false);
        var iterator = source.blockingIterable().iterator();
        var hasNext = new CompletableFuture<Boolean>();
        var thread = Thread.ofVirtual().start(() -> hasNext.complete(iterator.hasNext()));

        assertTrue(source.entered.await(5, TimeUnit.SECONDS), "the pull did not start");

        ((Disposable)iterator).dispose();

        assertFalse(hasNext.get(5, TimeUnit.SECONDS), "hasNext() reported an item after disposal");
        thread.join(5000);
        assertFalse(thread.isAlive(), "the waiting thread did not return");
        assertTrue(((Disposable)iterator).isDisposed());
        assertEquals(1, source.finishes.get(), "the cancelled pull must finish the stream once");
        assertThrows(NoSuchElementException.class, iterator::next);
        assertEquals(1, source.finishes.get(), "finish awaited twice");
    }

    @Test
    public void blockingIterableDisposeFinishCrashPropagates() throws Throwable {
        var source = new CountingStreamable<>(Streamable.range(1, 5), new TestException("finish"));
        var iterator = source.blockingIterable().iterator();

        assertEquals(1, iterator.next());

        var ex = assertThrows(TestException.class, ((Disposable)iterator)::dispose);

        assertEquals("finish", ex.getMessage());
        assertEquals(1, source.finishes.get(), "finish awaited more than once");
        assertTrue(((Disposable)iterator).isDisposed());
        assertSame(ex, assertThrows(TestException.class, iterator::hasNext), "the finish failure is not sticky");
    }

    @Test
    public void blockingIterableDisposeFinishCrashCheckedPropagates() throws Throwable {
        var source = new CountingStreamable<>(Streamable.range(1, 5), new IOException("finish"));
        var iterator = source.blockingIterable().iterator();

        var ex = assertThrows(CompletionException.class, ((Disposable)iterator)::dispose);

        assertEquals("finish", ex.getCause().getMessage(), "Wrong exception? " + ex.getCause());
    }

    @Test
    public void blockingIterableDisposeWhileWaitingDropsTheLateItem() throws Throwable {
        var source = new WaitingStreamable(null, true);
        var iterator = source.blockingIterable().iterator();
        var hasNext = new CompletableFuture<Boolean>();
        var thread = Thread.ofVirtual().start(() -> hasNext.complete(iterator.hasNext()));

        assertTrue(source.entered.await(5, TimeUnit.SECONDS), "the pull did not start");

        ((Disposable)iterator).dispose();

        assertFalse(hasNext.get(5, TimeUnit.SECONDS), "hasNext() handed over an item after disposal");
        thread.join(5000);
        assertFalse(thread.isAlive(), "the waiting thread did not return");
        assertThrows(NoSuchElementException.class, iterator::next);
        assertEquals(1, source.finishes.get(), "the cancelled pull must finish the stream once");
    }

    @Test
    public void blockingIterableDisposeWhileWaitingFinishCrashPropagates() throws Throwable {
        var source = new WaitingStreamable(new TestException("finish"), false);
        var iterator = source.blockingIterable().iterator();
        var hasNext = new CompletableFuture<Boolean>();
        var failure = new AtomicReference<RuntimeException>();
        var thread = Thread.ofVirtual().start(() -> {
            try {
                hasNext.complete(iterator.hasNext());
            } catch (RuntimeException ex) {
                failure.set(ex);
            }
        });

        assertTrue(source.entered.await(5, TimeUnit.SECONDS), "the pull did not start");

        ((Disposable)iterator).dispose();

        thread.join(5000);
        assertFalse(thread.isAlive(), "the waiting thread did not return");
        assertFalse(hasNext.isDone(), "hasNext() reported a result despite the finish failure");

        var ex = failure.get();
        assertTrue(ex instanceof TestException, "Wrong exception? " + ex);
        assertEquals("finish", ex.getMessage());
        assertEquals(1, source.finishes.get(), "finish awaited more than once");
    }

    @Test
    public void blockingIterableMethodWhileDisposeFinishesSkipsTheStreamer() {
        var source = new CountingStreamable<>(Streamable.range(1, 5), null);
        var iterator = (StreamableBlockingIterable.BlockingIterator<Integer>)source.blockingIterable().iterator();

        // emulates an iterator method on the iterating thread currently using the streamer
        iterator.accessing.set(true);

        // a dispose() call arriving meanwhile must not touch the streamer
        ((Disposable)iterator).dispose();
        assertFalse(iterator.hasNext(), "hasNext() touched the streamer during a foreign finish()");
        assertThrows(NoSuchElementException.class, iterator::next);

        assertEquals(0, source.pulls.get(), "items pulled during a foreign finish()");
        assertEquals(0, source.finishes.get(), "finish awaited during a foreign finish()");

        // the iterator method returns and picks up the finish the dispose() call deferred to it
        iterator.release();
        assertEquals(0, source.pulls.get(), "items pulled after disposal");
        assertEquals(1, source.finishes.get(), "finish awaited more than once");
        assertFalse(iterator.hasNext());
        assertThrows(NoSuchElementException.class, iterator::next);
        assertEquals(1, source.finishes.get(), "finish awaited more than once");
    }

    @Test
    public void blockingIterableDisposeDuringNextIsFinishedByNext() throws Throwable {
        var source = new BlockingCurrentStreamable();
        var iterator = source.blockingIterable().iterator();

        assertTrue(iterator.hasNext());
        var item = new CompletableFuture<Integer>();
        var thread = Thread.ofVirtual().start(() -> item.complete(iterator.next()));

        assertTrue(source.entered.await(5, TimeUnit.SECONDS), "next() did not reach current()");

        ((Disposable)iterator).dispose();
        assertEquals(0, source.finishes.get(), "finish awaited while next() was using the streamer");

        source.releaseCurrent.countDown();

        assertEquals(1, item.get(5, TimeUnit.SECONDS));
        thread.join(5000);
        assertFalse(thread.isAlive(), "the thread did not return");
        assertEquals(1, source.finishes.get(), "next() must finish the streamer it kept busy during disposal");
        assertFalse(iterator.hasNext());
        assertEquals(1, source.finishes.get(), "finish awaited more than once");
    }

    @Test
    public void blockingForEachNormal() {
        var list = new ArrayList<Integer>();
        var source = new CountingStreamable<>(Streamable.range(1, 5), null);

        source.blockingForEach(list::add);

        assertEquals(List.of(1, 2, 3, 4, 5), list);
        assertEquals(6, source.pulls.get(), "the end of the sequence must be pulled exactly once");
        assertEquals(1, source.finishes.get(), "finish awaited exactly once");
    }

    @Test
    public void blockingForEachEmpty() {
        var list = new ArrayList<Integer>();

        Streamable.<Integer>empty().blockingForEach(list::add);

        assertTrue(list.isEmpty(), "unexpected items: " + list);
    }

    @Test
    public void blockingForEachErrorUnchecked() {
        var list = new ArrayList<Integer>();

        var ex = assertThrows(TestException.class, () -> {
            Streamable.just(1).concatWith(Streamable.<Integer>error(new TestException("test")))
            .blockingForEach(list::add);
        });

        assertEquals("test", ex.getMessage());
        assertEquals(List.of(1), list, "unexpected items: " + list);
    }

    @Test
    public void blockingForEachErrorChecked() {
        var list = new ArrayList<Integer>();

        var ex = assertThrows(CompletionException.class, () -> {
            Streamable.<Integer>error(new IOException()).blockingForEach(list::add);
        });

        assertTrue(ex.getCause() instanceof IOException, "Wrong exception? " + ex.getCause());
        assertTrue(list.isEmpty(), "unexpected items: " + list);
    }

    @Test
    public void blockingForEachNullOnNext() {
        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).blockingForEach(null);
        });
    }

    @Test
    public void blockingForEachConsumerCrashCancelsThePull() {
        var source = new CountingStreamable<>(Streamable.range(1, 5), null);
        var list = new ArrayList<Integer>();

        var ex = assertThrows(TestException.class, () -> {
            source.blockingForEach(v -> {
                list.add(v);
                if (v == 2) {
                    throw new TestException("crash" + v);
                }
            });
        });

        assertEquals("crash2", ex.getMessage());
        assertEquals(0, ex.getSuppressed().length, "unexpected suppressed exceptions");
        assertEquals(List.of(1, 2), list, "unexpected items: " + list);
        assertEquals(2, source.pulls.get(), "items pulled after the consumer crashed");
        assertEquals(1, source.finishes.get(), "the cancelled pull must finish the stream once");
    }

    @Test
    public void blockingForEachConsumerCrashChecked() {
        var ex = assertThrows(CompletionException.class, () -> {
            Streamable.just(1).blockingForEach(_ -> {
                throw new IOException("crash");
            });
        });

        assertEquals("crash", ex.getCause().getMessage(), "Wrong exception? " + ex.getCause());
    }

    @Test
    public void blockingForEachConsumerCrashWithFinishCrash() {
        var source = new CountingStreamable<>(Streamable.range(1, 5), new TestException("finish"));

        var ex = assertThrows(TestException.class, () -> {
            source.blockingForEach(_ -> {
                throw new TestException("crash");
            });
        });

        assertEquals("crash", ex.getMessage());
        assertTrue(ex.getSuppressed()[0] instanceof TestException, "Wrong exception? " + ex.getSuppressed()[0]);
        assertEquals("finish", ex.getSuppressed()[0].getMessage());
        assertEquals(1, source.finishes.get(), "finish awaited more than once");
    }

    @Test
    public void blockingForEachNullElement() {
        var source = new NullItemStreamable();

        var ex = assertThrows(NullPointerException.class, () -> source.blockingForEach(_ -> { }));

        assertEquals("The upstream Streamable " + NullItemStreamable.class
                + " produced a null element!", ex.getMessage());
        assertEquals(1, source.finishes.get(), "finish awaited exactly once");
    }

    /** Counts the {@code next()} and {@code finish()} invocations of the wrapped streamer. */
    static final class CountingStreamable<T> implements Streamable<T> {

        final Streamable<T> source;

        final Throwable finishFailure;

        final AtomicInteger pulls = new AtomicInteger();

        final AtomicInteger finishes = new AtomicInteger();

        CountingStreamable(Streamable<T> source, Throwable finishFailure) {
            this.source = source;
            this.finishFailure = finishFailure;
        }

        @Override
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
            return new CountingStreamer<>(source.stream(cancellation), this);
        }
    }

    static final class CountingStreamer<T> implements Streamer<T> {

        final Streamer<T> upstream;

        final CountingStreamable<T> parent;

        CountingStreamer(Streamer<T> upstream, CountingStreamable<T> parent) {
            this.upstream = upstream;
            this.parent = parent;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            parent.pulls.incrementAndGet();
            return upstream.next();
        }

        @Override
        public @NonNull T current() {
            return upstream.current();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            parent.finishes.incrementAndGet();
            if (parent.finishFailure != null) {
                return CompletableFuture.failedFuture(parent.finishFailure);
            }
            return upstream.finish();
        }
    }

    /** Signals one item whose {@code current()} is {@code null}. */
    static final class NullItemStreamable implements Streamable<Integer> {

        final AtomicInteger finishes = new AtomicInteger();

        @Override
        public @NonNull Streamer<@NonNull Integer> stream(@NonNull StreamerCancellation cancellation) {
            return new NullItemStreamer(this);
        }
    }

    static final class NullItemStreamer implements Streamer<Integer> {

        final NullItemStreamable parent;

        NullItemStreamer(NullItemStreamable parent) {
            this.parent = parent;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            return NEXT_TRUE;
        }

        @Override
        public @NonNull Integer current() {
            return null;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            parent.finishes.incrementAndGet();
            return FINISHED;
        }
    }

    /**
     * A source whose single pull waits until the stream is cancelled, like {@code StreamableNever};
     * with {@code completeOnCancel} set, the cancelled pull still resolves with one item.
     */
    static final class WaitingStreamable implements Streamable<Integer> {

        final CountDownLatch entered = new CountDownLatch(1);

        final AtomicInteger finishes = new AtomicInteger();

        final Throwable finishFailure;

        final boolean completeOnCancel;

        WaitingStreamable(Throwable finishFailure, boolean completeOnCancel) {
            this.finishFailure = finishFailure;
            this.completeOnCancel = completeOnCancel;
        }

        @Override
        public @NonNull Streamer<@NonNull Integer> stream(@NonNull StreamerCancellation cancellation) {
            return new WaitingStreamer(cancellation, this);
        }
    }

    static final class WaitingStreamer implements Streamer<Integer> {

        final StreamerCancellation cancellation;

        final WaitingStreamable parent;

        WaitingStreamer(StreamerCancellation cancellation, WaitingStreamable parent) {
            this.cancellation = cancellation;
            this.parent = parent;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            // disposing the stream resolves the stage, unblocking the waiting pull
            cancellation.add(new CancelResolver(cf, parent.completeOnCancel));
            parent.entered.countDown();
            return cf;
        }

        @Override
        public @NonNull Integer current() {
            throw new NoSuchElementException("This Streamable/Streamer never has elements");
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            parent.finishes.incrementAndGet();
            if (parent.finishFailure != null) {
                return CompletableFuture.failedFuture(parent.finishFailure);
            }
            return FINISHED;
        }
    }

    /** Signals one item whose {@code current()} waits until the latch {@code releaseCurrent} opens. */
    static final class BlockingCurrentStreamable implements Streamable<Integer> {

        final CountDownLatch entered = new CountDownLatch(1);

        final CountDownLatch releaseCurrent = new CountDownLatch(1);

        final AtomicInteger finishes = new AtomicInteger();

        @Override
        public @NonNull Streamer<@NonNull Integer> stream(@NonNull StreamerCancellation cancellation) {
            return new BlockingCurrentStreamer(this);
        }
    }

    static final class BlockingCurrentStreamer implements Streamer<Integer> {

        final BlockingCurrentStreamable parent;

        BlockingCurrentStreamer(BlockingCurrentStreamable parent) {
            this.parent = parent;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            return NEXT_TRUE;
        }

        @Override
        public @NonNull Integer current() {
            parent.entered.countDown();
            try {
                if (!parent.releaseCurrent.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("current() was not released");
                }
            } catch (InterruptedException ex) {
                throw new IllegalStateException(ex);
            }
            return 1;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            parent.finishes.incrementAndGet();
            return FINISHED;
        }
    }

    /** Resolves the pull of a {@link WaitingStreamer} the way the cancellation of its stream would. */
    static final class CancelResolver implements Disposable {

        final CompletableFuture<Boolean> stage;

        final boolean completeOnCancel;

        CancelResolver(CompletableFuture<Boolean> stage, boolean completeOnCancel) {
            this.stage = stage;
            this.completeOnCancel = completeOnCancel;
        }

        @Override
        public void dispose() {
            if (completeOnCancel) {
                stage.complete(true);
            } else {
                stage.cancel(false);
            }
        }

        @Override
        public boolean isDisposed() {
            return stage.isDone();
        }
    }
}
