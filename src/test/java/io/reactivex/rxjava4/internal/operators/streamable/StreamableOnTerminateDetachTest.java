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

import java.util.NoSuchElementException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableOnTerminateDetachTest extends StreamableBaseTest {

    /// A pull source whose streamer throws if pulled after its cleanup ran, so a test can tell
    /// a detached wrapper (no pull) from one still routing to the upstream (throw).
    static final class ProbeSource implements Streamable<Integer> {

        final int[] items;

        int index;

        volatile boolean finished;

        final AtomicInteger finishes = new AtomicInteger();

        ProbeSource(int... items) {
            this.items = items;
        }

        @Override
        public @NonNull Streamer<@NonNull Integer> stream(@NonNull StreamerCancellation cancellation) {
            return new ProbeStreamer(this);
        }
    }

    static final class ProbeStreamer implements Streamer<Integer> {

        final ProbeSource parent;

        Integer current;

        ProbeStreamer(ProbeSource parent) {
            this.parent = parent;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (parent.finished) {
                throw new IllegalStateException("pulled after finish");
            }
            if (parent.index < parent.items.length) {
                current = parent.items[parent.index++];
                return NEXT_TRUE;
            }
            return NEXT_FALSE;
        }

        @Override
        public @NonNull Integer current() {
            if (current == null) {
                throw new NoSuchElementException();
            }
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            parent.finishes.incrementAndGet();
            parent.finished = true;
            return FINISHED;
        }
    }

    /// A pull source that fails on the first pull and throws on any later one.
    static final class FailingSource implements Streamable<Integer> {

        volatile boolean failed;

        @Override
        public @NonNull Streamer<@NonNull Integer> stream(@NonNull StreamerCancellation cancellation) {
            return new FailingStreamer(this);
        }
    }

    static final class FailingStreamer implements Streamer<Integer> {

        final FailingSource parent;

        int pulls;

        FailingStreamer(FailingSource parent) {
            this.parent = parent;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (pulls++ == 0) {
                parent.failed = true;
                return CompletableFuture.failedFuture(new TestException());
            }
            throw new IllegalStateException("pulled after failure");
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

    static Integer pull(Streamer<Integer> streamer) throws Exception {
        var b = streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertTrue(b, "expected an item but got completion");
        return streamer.current();
    }

    static Boolean awaitResult(CompletableFuture<?> cf) throws Exception {
        return (Boolean)cf.get(5, TimeUnit.SECONDS);
    }

    static void awaitDone(CompletableFuture<?> cf) throws Exception {
        awaitResult(cf);
    }

    @Test
    public void itemsPassThroughAndTheCleanupRunsOnce() throws Exception {
        var source = new ProbeSource(1, 2, 3);
        var s = source.onTerminateDetach().stream(new CompositeDisposable());

        assertEquals(1, pull(s));
        assertEquals(2, pull(s));
        assertEquals(3, pull(s));

        // the terminal pull runs the cleanup and drops the upstream reference
        assertFalse(awaitResult(s.next().toCompletableFuture()));
        assertEquals(1, source.finishes.get(), "cleanup ran more than once");
        assertTrue(source.finished);

        // a detached wrapper answers further pulls itself and reports no current item
        assertNull(s.current());
        assertFalse(awaitResult(s.next().toCompletableFuture()));
        assertFalse(awaitResult(s.next().toCompletableFuture()));

        // the late finish() awaits the cached cleanup stage
        awaitDone(s.finish().toCompletableFuture());
        assertEquals(1, source.finishes.get(), "cleanup ran more than once");
    }

    @Test
    public void errorTerminalDropsTheUpstreamReference() throws Exception {
        var source = new FailingSource();
        var s = source.onTerminateDetach().stream(new CompositeDisposable());

        var cf = s.next().toCompletableFuture();
        var ex = assertThrows(ExecutionException.class, () -> cf.get(5, TimeUnit.SECONDS));
        assertTrue(ex.getCause() instanceof TestException);

        // the exceptional terminal detached the wrapper
        assertFalse(awaitResult(s.next().toCompletableFuture()));
        awaitDone(s.finish().toCompletableFuture());
    }

    @Test
    public void earlyFinishDropsTheUpstreamReference() throws Exception {
        var source = new ProbeSource(1, 2);
        var s = source.onTerminateDetach().stream(new CompositeDisposable());

        assertEquals(1, pull(s));

        awaitDone(s.finish().toCompletableFuture());
        assertEquals(1, source.finishes.get(), "cleanup ran more than once");

        // detached: further pulls do not reach the upstream
        assertFalse(awaitResult(s.next().toCompletableFuture()));
        assertEquals(1, source.finishes.get(), "cleanup ran more than once");
    }

    @Test
    public void normalConsumptionThroughTheDefaultMethod() throws Throwable {
        Streamable.range(1, 5)
        .onTerminateDetach()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }
}
