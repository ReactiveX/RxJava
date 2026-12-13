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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.DisposableStreamerCancellation;
import io.reactivex.rxjava4.exceptions.CompositeException;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.disposables.StreamerCancellation;

public class StreamableUsingEagerTest extends StreamableBaseTest {

    /**
     * A single-item source whose first {@code next()} waits on a manually completed
     * gate and counts its own finish calls.
     */
    static final class GatedSource implements Streamable<Integer>, Streamer<Integer> {

        final CompletableFuture<Void> gate = new CompletableFuture<>();

        final AtomicInteger finishCalls = new AtomicInteger();

        private int state;

        void release() {
            gate.complete(null);
        }

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            if (state == 0) {
                return gate.thenApply(_ -> {
                    state = 1;
                    return true;
                });
            }
            return CompletableFuture.completedFuture(false);
        }

        @Override
        public Integer current() {
            return 10;
        }

        @Override
        public CompletionStage<Void> finish() {
            finishCalls.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        }
    }

    static Throwable pullFailure(Streamer<Integer> streamer) throws Exception {
        try {
            streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS);
            fail("Expected the pull to fail");
            return null;
        } catch (ExecutionException ex) {
            return ex.getCause();
        }
    }

    @Test
    public void usingEagerStreamsItemsAndDisposesOnCompletion() throws Throwable {
        var cleanups = new AtomicInteger();
        var canceller = DisposableStreamerCancellation.never();

        var streamer = Streamable.<Integer, String>using(() -> "resource",
                resource -> Streamable.just(1, 2),
                resource -> cleanups.incrementAndGet(), true)
                .stream(canceller);

        assertEquals(Boolean.TRUE, streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(1, streamer.current());
        assertEquals(Boolean.TRUE, streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(2, streamer.current());
        assertEquals(0, cleanups.get(), "Items must not dispose the resource");

        assertEquals(Boolean.FALSE, streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(1, cleanups.get(), "The resource must be disposed before the completion is relayed");

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        assertEquals(1, cleanups.get(), "The cleanup must run exactly once");
        canceller.dispose();
    }

    @Test
    public void usingEagerCleanupFailureReplacesCompletion() throws Throwable {
        var cleanups = new AtomicInteger();
        var canceller = DisposableStreamerCancellation.never();

        var streamer = Streamable.<Integer, String>using(() -> "resource",
                resource -> Streamable.just(1),
                resource -> {
                    cleanups.incrementAndGet();
                    throw new IllegalStateException("cleanup crash");
                }, true)
                .stream(canceller);

        assertEquals(Boolean.TRUE, streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));

        var failure = pullFailure(streamer);
        assertEquals(IllegalStateException.class, failure.getClass());
        assertEquals("cleanup crash", failure.getMessage());
        assertEquals(1, cleanups.get());

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();
    }

    @Test
    public void usingEagerCleanupFailureCombinedWithUpstreamError() throws Throwable {
        var cleanups = new AtomicInteger();
        var canceller = DisposableStreamerCancellation.never();

        var streamer = Streamable.<Integer, String>using(() -> "resource",
                resource -> Streamable.error(new TestException()),
                resource -> {
                    cleanups.incrementAndGet();
                    throw new IllegalStateException("cleanup crash");
                }, true)
                .stream(canceller);

        var failure = pullFailure(streamer);
        assertEquals(CompositeException.class, failure.getClass());
        var composite = (CompositeException) failure;
        assertEquals(2, composite.size());
        assertTrue(composite.getExceptions().get(0) instanceof TestException);
        assertTrue(composite.getExceptions().get(1) instanceof IllegalStateException);
        assertEquals(1, cleanups.get());

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();
    }

    @Test
    public void usingEagerDisposesBeforeRelayingError() throws Throwable {
        var cleanups = new AtomicInteger();
        var canceller = DisposableStreamerCancellation.never();

        var streamer = Streamable.<Integer, String>using(() -> "resource",
                resource -> Streamable.<Integer>error(new TestException()),
                resource -> cleanups.incrementAndGet(), true)
                .stream(canceller);

        var failure = pullFailure(streamer);
        assertTrue(failure instanceof TestException);
        assertEquals(1, cleanups.get(), "The resource must be disposed before the error is relayed");

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();
    }

    @Test
    public void usingEagerDisposesOnEarlyFinish() throws Throwable {
        var cleanups = new AtomicInteger();
        var gated = new GatedSource();
        var canceller = DisposableStreamerCancellation.never();

        var streamer = Streamable.<Integer, String>using(() -> "resource",
                resource -> gated,
                resource -> cleanups.incrementAndGet(), true)
                .stream(canceller);

        var pull = streamer.next();
        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();

        assertEquals(1, cleanups.get(), "An early finish must dispose the resource");
        assertEquals(1, gated.finishCalls.get());
    }

    @Test
    public void usingEagerCleanupRunsExactlyOnce() throws Throwable {
        var cleanups = new AtomicInteger();
        var canceller = DisposableStreamerCancellation.never();

        var streamer = Streamable.<Integer, String>using(() -> "resource",
                resource -> Streamable.just(1),
                resource -> cleanups.incrementAndGet(), true)
                .stream(canceller);

        assertEquals(Boolean.TRUE, streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(Boolean.FALSE, streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();

        assertEquals(1, cleanups.get());
    }

    @Test
    public void usingEagerNullSourceDisposesResource() throws Throwable {
        var cleanups = new AtomicInteger();
        var canceller = DisposableStreamerCancellation.never();

        var streamer = Streamable.<Integer, String>using(() -> "resource",
                resource -> null,
                resource -> cleanups.incrementAndGet(), true)
                .stream(canceller);

        var failure = pullFailure(streamer);
        assertEquals(NullPointerException.class, failure.getClass());
        assertEquals("The sourceSupplier returned a null Streamable", failure.getMessage());
        assertEquals(1, cleanups.get());

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();
    }

    @Test
    public void usingEagerSourceSupplierCrashDisposes() throws Throwable {
        var cleanups = new AtomicInteger();
        var canceller = DisposableStreamerCancellation.never();

        var streamer = Streamable.<Integer, String>using(() -> "resource",
                resource -> {
                    throw new TestException("mapper");
                },
                resource -> cleanups.incrementAndGet(), true)
                .stream(canceller);

        var failure = pullFailure(streamer);
        assertTrue(failure instanceof TestException);
        assertEquals(1, cleanups.get());

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();
    }

    @Test
    public void usingEagerSourceSupplierCrashPlusCleanupCrash() throws Throwable {
        var canceller = DisposableStreamerCancellation.never();

        var streamer = Streamable.<Integer, String>using(() -> "resource",
                resource -> {
                    throw new TestException("mapper");
                },
                resource -> {
                    throw new IllegalStateException("cleanup crash");
                }, true)
                .stream(canceller);

        var failure = pullFailure(streamer);
        assertEquals(CompositeException.class, failure.getClass());
        var composite = (CompositeException) failure;
        assertEquals(2, composite.size());
        assertTrue(composite.getExceptions().get(0) instanceof TestException);
        assertTrue(composite.getExceptions().get(1) instanceof IllegalStateException);

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();
    }

    @Test
    public void usingEagerResourceSupplierCrashSkipsCleanup() throws Throwable {
        var cleanups = new AtomicInteger();
        var canceller = DisposableStreamerCancellation.never();

        var streamer = Streamable.using(() -> {
                    throw new IllegalStateException("resource crash");
                },
                resource -> Streamable.just(1),
                resource -> cleanups.incrementAndGet(), true)
                .stream(canceller);

        var failure = pullFailure(streamer);
        assertEquals(IllegalStateException.class, failure.getClass());
        assertEquals("resource crash", failure.getMessage());
        assertEquals(0, cleanups.get(), "No resource was created so nothing must be cleaned up");

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();
    }

    @Test
    public void usingNonEagerStaysLazyUntilFinish() throws Throwable {
        var cleanups = new AtomicInteger();
        var canceller = DisposableStreamerCancellation.never();

        var streamer = Streamable.<Integer, String>using(() -> "resource",
                resource -> Streamable.just(1),
                resource -> cleanups.incrementAndGet(), false)
                .stream(canceller);

        assertEquals(Boolean.TRUE, streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(Boolean.FALSE, streamer.next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        assertEquals(0, cleanups.get(), "The non-eager mode must clean up only when finishing");

        streamer.finish().toCompletableFuture().get(5, TimeUnit.SECONDS);
        canceller.dispose();
        assertEquals(1, cleanups.get());
    }

    @Test
    public void usingNullAssemblyParameters() {
        assertThrows(NullPointerException.class, () -> Streamable.using(null, resource -> Streamable.just(1), resource -> { }, true));
        assertThrows(NullPointerException.class, () -> Streamable.using(() -> "r", null, resource -> { }, true));
        assertThrows(NullPointerException.class, () -> Streamable.using(() -> "r", resource -> Streamable.just(1), null, true));
        assertThrows(NullPointerException.class, () -> Streamable.using(null, resource -> Streamable.just(1), resource -> { }, false));
        assertThrows(NullPointerException.class, () -> Streamable.using(() -> "r", null, resource -> { }, false));
        assertThrows(NullPointerException.class, () -> Streamable.using(() -> "r", resource -> Streamable.just(1), null, false));
    }
}
