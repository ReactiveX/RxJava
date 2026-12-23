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

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.NoSuchElementException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.processors.DispatchStreamProcessor;
import io.reactivex.rxjava4.schedulers.Schedulers;

public class StreamableElementAtTest extends StreamableBaseTest {

    @Test
    public void elementAtNormal() throws Throwable {
        Streamable.range(1, 5)
        .elementAt(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(3);
    }

    @Test
    public void elementAtFirstItem() throws Throwable {
        Streamable.range(1, 5)
        .elementAt(0)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void elementAtEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .elementAt(0)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void elementAtOutOfRange() throws Throwable {
        Streamable.range(1, 5)
        .elementAt(7)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void elementAtError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .elementAt(0)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void elementAtNegative() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).elementAt(-1));
    }

    @Test
    public void elementAtIntervalRange() throws Throwable {
        Streamable.intervalRange(1, 5, 1, 1, TimeUnit.MILLISECONDS, Schedulers.single())
        .elementAt(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(3L);
    }

    @Test
    public void elementAtDefaultNormal() throws Throwable {
        Streamable.range(1, 5)
        .elementAt(2, 100)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(3);
    }

    @Test
    public void elementAtDefaultFirstItem() throws Throwable {
        Streamable.range(1, 5)
        .elementAt(0, 100)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void elementAtDefaultEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .elementAt(0, 6)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(6);
    }

    @Test
    public void elementAtDefaultOutOfRange() throws Throwable {
        Streamable.range(1, 5)
        .elementAt(10, 99)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(99);
    }

    @Test
    public void elementAtDefaultError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .elementAt(0, 42)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void elementAtDefaultNullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).elementAt(0, null));
    }

    @Test
    public void elementAtDefaultNegative() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).elementAt(-1, 0));
    }

    @Test
    public void elementAtOrErrorNormal() throws Throwable {
        Streamable.range(1, 5)
        .elementAtOrError(1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2);
    }

    @Test
    public void elementAtOrErrorEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .elementAtOrError(0)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NoSuchElementException.class);
    }

    @Test
    public void elementAtOrErrorOutOfRange() throws Throwable {
        Streamable.range(1, 5)
        .elementAtOrError(7)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NoSuchElementException.class);
    }

    @Test
    public void elementAtOrErrorError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .elementAtOrError(0)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void elementAtOrErrorNegative() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.range(1, 5).elementAtOrError(-1));
    }

    @Test
    public void asyncElementAt() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var to = dsp.elementAt(1)
        .test();

        to.awaitOnSubscribe(1, TimeUnit.SECONDS);

        awaitStreamers(dsp, 1000);

        dsp.next(1).toCompletableFuture().join();
        dsp.next(2).toCompletableFuture().join();
        dsp.finish(null).toCompletableFuture().join();

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2);
    }

    @Test
    public void finallyCrash() throws Throwable {
        StreamableFailingFinish.MAIN_COMPLETES
        .elementAt(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void cancelled() throws Throwable {
        var dsp = new DispatchStreamProcessor<>();

        var to = dsp.elementAtOrError(0)
        .test();

        to.awaitOnSubscribe(1, TimeUnit.SECONDS);

        awaitStreamers(dsp, 1000);

        to.dispose();

        awaitNoStreamers(dsp, 1000);
    }

    @Test
    public void hasSource() {
        var source = Streamable.range(1, 5);

        var operator = source.elementAt(2);

        assertTrue(operator instanceof HasUpstreamStreamableSource<?> huss && source == huss.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + operator);
    }

    /**
     * A source whose pulls park on a stage the test completes manually, giving
     * deterministic interleaving of the pump; disposing the streamer settles a
     * parked pull with a {@code CancellationException}, the same way the
     * pull-retire protocol of the real sources does.
     */
    static final class ManualSource<T> implements Streamable<T> {

        final AtomicReference<CompletableFuture<Boolean>> pending = new AtomicReference<>();

        volatile T current;

        @Override
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
            var s = new ManualStreamer<>(this);
            cancellation.add(s);
            return s;
        }

        void settle(boolean v) {
            var cf = pending.getAndSet(null);
            if (cf != null) {
                cf.complete(v);
            }
        }

        void unblock() {
            var cf = pending.getAndSet(null);
            if (cf != null) {
                cf.completeExceptionally(new CancellationException());
            }
        }

        boolean isParked() {
            return pending.get() != null;
        }

        void awaitParked() throws Exception {
            var end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!isParked()) {
                if (System.nanoTime() >= end) {
                    throw new TimeoutException("source did not park a pull in time");
                }
                Thread.yield();
            }
        }
    }

    static final class ManualStreamer<T> implements Streamer<T>, Disposable {

        final ManualSource<T> parent;

        ManualStreamer(ManualSource<T> parent) {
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
        public @NonNull T current() {
            return parent.current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            parent.unblock();
            return Streamer.FINISHED;
        }

        @Override
        public void dispose() {
            parent.unblock();
        }

        @Override
        public boolean isDisposed() {
            return false;
        }
    }

    @Test
    public void disposedElementAtMaybeObserverReceivesNoTerminalEvent() throws Exception {
        var main = new ManualSource<Integer>();

        var to = main.elementAt(0).test();

        main.awaitParked();

        to.dispose();

        to.assertNotComplete();
        to.assertNoErrors();
    }

    @Test
    public void disposedElementAtSingleObserverReceivesNoTerminalEvent() throws Exception {
        var main = new ManualSource<Integer>();

        var to = main.elementAt(0, 99).test();

        main.awaitParked();

        to.dispose();

        to.assertNotComplete();
        to.assertNoErrors();
    }
}