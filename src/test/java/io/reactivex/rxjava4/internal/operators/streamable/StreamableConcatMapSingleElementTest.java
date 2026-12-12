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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.observers.TestObserver;
import io.reactivex.rxjava4.processors.DispatchStreamProcessor;

public class StreamableConcatMapSingleElementTest extends StreamableBaseTest {

    /**
     * A Completable whose completion waits on a manually triggered gate.
     */
    static final class GatedCompletable extends Completable {

        final CompletableFuture<Void> gate = new CompletableFuture<>();

        volatile CompletableObserver observer;

        volatile Disposable disposable;

        boolean isSubscribed() {
            return observer != null;
        }

        void release() {
            gate.complete(null);
        }

        @Override
        protected void subscribeActual(CompletableObserver observer) {
            this.observer = observer;
            this.disposable = Disposable.empty();
            observer.onSubscribe(disposable);
            gate.thenRun(observer::onComplete);
        }
    }

    @Test
    public void concatMapMaybeNormal() {
        Streamable.range(1, 3)
        .concatMapMaybe(v -> Maybe.just(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);
    }

    @Test
    public void concatMapMaybeEmptyInner() {
        Streamable.range(1, 3)
        .concatMapMaybe(v -> v == 2 ? Maybe.empty() : Maybe.just(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 30);
    }

    @Test
    public void concatMapMaybeInnerError() {
        Streamable.range(1, 3)
        .concatMapMaybe(v -> v == 2 ? Maybe.error(new TestException()) : Maybe.just(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10);
    }

    @Test
    public void concatMapMaybeOuterEmpty() {
        Streamable.<Integer>empty()
        .concatMapMaybe(v -> Maybe.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void concatMapMaybeMapperCrash() {
        Streamable.just(1)
        .concatMapMaybe(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void concatMapMaybeNullInner() {
        Streamable.just(1)
        .concatMapMaybe(v -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void concatMapMaybeConfigEndDelaysInnerError() {
        Streamable.range(1, 3)
        .concatMapMaybe(v -> v == 2 ? Maybe.error(new TestException()) : Maybe.just(v * 10),
                StandardBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 30);
    }

    @Test
    public void concatMapMaybeConfigImmediateInnerError() {
        Streamable.range(1, 3)
        .concatMapMaybe(v -> v == 2 ? Maybe.error(new TestException()) : Maybe.just(v * 10),
                new StandardBufferedConfig(ErrorMode.IMMEDIATE, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10);
    }

    @Test
    public void concatMapMaybeConfigNormal() {
        Streamable.range(1, 3)
        .concatMapMaybe(v -> Maybe.just(v * 10), StandardBufferedConfig.MIN_DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);
    }

    @Test
    public void concatMapMaybeNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapMaybe(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapMaybe(null, StandardBufferedConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapMaybe(v -> Maybe.just(v), (StandardBufferedConfig)null));
    }

    @Test
    public void concatMapSingleNormal() {
        Streamable.range(1, 3)
        .concatMapSingle(v -> Single.just(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);
    }

    @Test
    public void concatMapSingleInnerError() {
        Streamable.range(1, 3)
        .concatMapSingle(v -> v == 2 ? Single.error(new TestException()) : Single.just(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10);
    }

    @Test
    public void concatMapSingleOuterEmpty() {
        Streamable.<Integer>empty()
        .concatMapSingle(v -> Single.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void concatMapSingleMapperCrash() {
        Streamable.just(1)
        .concatMapSingle(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void concatMapSingleConfigEndDelaysInnerError() {
        Streamable.range(1, 3)
        .concatMapSingle(v -> v == 2 ? Single.error(new TestException()) : Single.just(v * 10),
                StandardBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 30);
    }

    @Test
    public void concatMapSingleConfigNormal() {
        Streamable.range(1, 3)
        .concatMapSingle(v -> Single.just(v * 10), StandardBufferedConfig.MIN_DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);
    }

    @Test
    public void concatMapSingleNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapSingle(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapSingle(null, StandardBufferedConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapSingle(v -> Single.just(v), (StandardBufferedConfig)null));
    }

    @Test
    public void concatMapStreamNormal() {
        Streamable.range(1, 3)
        .concatMapStream(v -> Stream.of(v * 10, v * 10 + 1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);
    }

    @Test
    public void concatMapStreamEmptyInner() {
        Streamable.range(1, 3)
        .concatMapStream(v -> v == 2 ? Stream.<Integer>empty() : Stream.of(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 30);
    }

    @Test
    public void concatMapStreamMapperCrash() {
        Streamable.just(1)
        .concatMapStream(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void concatMapStreamConfigUpstreamError() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var ts = dsp.concatMapStream(v -> Stream.of(v * 10), StandardBufferedConfig.MIN_DEFAULT)
        .test();

        awaitStreamers(dsp, 1000);

        dsp.next(1).toCompletableFuture().join();

        // The bufferSize of MIN_DEFAULT lets the operator pull the upstream again
        // before the inner source produces anything, and its IMMEDIATE error mode
        // would relay the upstream error the moment it arrives, possibly ahead of
        // the mapped value. Wait for the value first so the error delivery can not
        // race the inner drain, then verify the value is kept and the error follows.
        ts.awaitCount(1);

        dsp.finish(new TestException("outer")).toCompletableFuture().join();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10);
    }

    @Test
    public void concatMapStreamNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapStream(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapStream(null, StandardBufferedConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapStream(v -> Stream.of(v), (StandardBufferedConfig)null));
    }

    @Test
    public void concatMapCompletableNormal() {
        Streamable.range(1, 3)
        .concatMapCompletable(v -> Completable.complete())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertComplete();
    }

    @Test
    public void concatMapCompletableUpstreamEmpty() {
        Streamable.<Integer>empty()
        .concatMapCompletable(v -> Completable.complete())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertComplete();
    }

    @Test
    public void concatMapCompletableInnerError() {
        Streamable.range(1, 3)
        .concatMapCompletable(v -> v == 2 ? Completable.error(new TestException()) : Completable.complete())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void concatMapCompletableUpstreamError() {
        Streamable.<Integer>error(new TestException())
        .concatMapCompletable(v -> Completable.complete())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void concatMapCompletableMapperCrash() {
        Streamable.just(1)
        .concatMapCompletable(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void concatMapCompletableNullInner() {
        Streamable.just(1)
        .concatMapCompletable(v -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void concatMapCompletableRunsInnersSerially() throws Throwable {
        var log = java.util.Collections.synchronizedList(new java.util.ArrayList<Integer>());
        var first = new GatedCompletable();
        var second = new GatedCompletable();

        TestObserver<Void> to = Streamable.range(1, 2)
        .concatMapCompletable(v -> {
            log.add(v);
            return v == 1 ? first : second;
        })
        .test();

        assertTrue(first.isSubscribed(), "The first inner was not subscribed");
        assertFalse(second.isSubscribed(), "The second inner ran concurrently with the first");

        first.release();

        assertTrue(second.isSubscribed() || awaitSecond(second), "The second inner was never subscribed");

        second.release();

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertComplete();

        assertEquals(List.of(1, 2), log, "Inners did not run one after the other");
    }

    private static boolean awaitSecond(GatedCompletable second) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!second.isSubscribed() && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        return second.isSubscribed();
    }

    @Test
    public void concatMapCompletableConfigNormal() {
        Streamable.range(1, 3)
        .concatMapCompletable(v -> Completable.complete(), StandardBufferedConfig.MIN_DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertComplete();
    }

    @Test
    public void concatMapCompletableConfigBoundaryWaitsForInner() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();
        var log = java.util.Collections.synchronizedList(new java.util.ArrayList<Integer>());
        var gated = new GatedCompletable();

        var to = dsp.concatMapCompletable(v -> {
            log.add(v);
            return v == 1 ? gated : Completable.complete();
        }, StandardBufferedConfig.DELAY_ERRORS_BOUNDARY)
        .test();

        awaitStreamers(dsp, 1000);

        dsp.next(1).toCompletableFuture().join();
        dsp.finish(new TestException("outer")).toCompletableFuture().join();

        to.assertNotComplete();
        to.assertNoErrors();

        gated.release();

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertEquals(List.of(1), log, "A second inner must not start after the boundary error");
    }

    @Test
    public void concatMapCompletableConfigImmediateStopsAtUpstreamError() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();
        var log = java.util.Collections.synchronizedList(new java.util.ArrayList<Integer>());
        var gated = new GatedCompletable();

        var to = dsp.concatMapCompletable(v -> {
            log.add(v);
            return v == 1 ? gated : Completable.complete();
        }, new StandardBufferedConfig(ErrorMode.IMMEDIATE, 4))
        .test();

        awaitStreamers(dsp, 1000);

        dsp.next(1).toCompletableFuture().join();
        dsp.finish(new TestException("outer")).toCompletableFuture().join();

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertTrue(gated.disposable.isDisposed(), "The active inner must be disposed on an immediate upstream error");

        assertEquals(List.of(1), log, "A second inner must not start after the immediate error");

        gated.release();
    }

    @Test
    public void concatMapCompletableConfigEndRunsAllInnersAfterUpstreamError() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();
        var log = java.util.Collections.synchronizedList(new java.util.ArrayList<Integer>());
        var gated = new GatedCompletable();

        var to = dsp.concatMapCompletable(v -> {
            log.add(v);
            return v == 1 ? gated : Completable.complete();
        }, StandardBufferedConfig.DELAY_ERRORS)
        .test();

        awaitStreamers(dsp, 1000);

        dsp.next(1).toCompletableFuture().join();
        dsp.next(2).toCompletableFuture().join();
        dsp.finish(new TestException("outer")).toCompletableFuture().join();

        to.assertNotComplete();

        gated.release();

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertEquals(List.of(1, 2), log, "The END mode must run the buffered inner after the upstream error");
    }

    @Test
    public void concatMapCompletableConfigNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapCompletable(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapCompletable(null, StandardBufferedConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapCompletable(v -> Completable.complete(), (StandardBufferedConfig)null));
    }

    @Test
    public void concatMapMaybeConfigHasSource() {
        var source = Streamable.range(1, 5);

        var operator = source.concatMapMaybe(v -> Maybe.just(v), StandardBufferedConfig.DEFAULT);

        assertTrue(operator instanceof io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource<?> huss && source == huss.source(),
                "concatMapMaybe(config) should expose the upstream source");
    }
}
