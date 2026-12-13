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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardConcurrentConfig;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableFlatMapSingleElementTest extends StreamableBaseTest {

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

    /**
     * A Maybe whose success waits on a manually triggered gate.
     */
    static final class GatedMaybe extends Maybe<Integer> {

        final CompletableFuture<Void> gate = new CompletableFuture<>();

        final int value;

        volatile MaybeObserver<? super Integer> observer;

        volatile Disposable disposable;

        GatedMaybe(int value) {
            this.value = value;
        }

        boolean isSubscribed() {
            return observer != null;
        }

        void release() {
            gate.complete(null);
        }

        @Override
        protected void subscribeActual(MaybeObserver<? super Integer> observer) {
            this.observer = observer;
            this.disposable = Disposable.empty();
            observer.onSubscribe(disposable);
            gate.thenRun(() -> observer.onSuccess(value));
        }
    }

    /**
     * A Single whose success waits on a manually triggered gate.
     */
    static final class GatedSingle extends Single<Integer> {

        final CompletableFuture<Void> gate = new CompletableFuture<>();

        final int value;

        volatile SingleObserver<? super Integer> observer;

        volatile Disposable disposable;

        GatedSingle(int value) {
            this.value = value;
        }

        boolean isSubscribed() {
            return observer != null;
        }

        void release() {
            gate.complete(null);
        }

        @Override
        protected void subscribeActual(SingleObserver<? super Integer> observer) {
            this.observer = observer;
            this.disposable = Disposable.empty();
            observer.onSubscribe(disposable);
            gate.thenRun(() -> observer.onSuccess(value));
        }
    }

    private static boolean await(BooleanSupplier condition) throws InterruptedException {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(1);
        }
        return condition.getAsBoolean();
    }

    @Test
    public void flatMapMaybeNormal() {
        Streamable.range(1, 3)
        .flatMapMaybe(v -> Maybe.just(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);
    }

    @Test
    public void flatMapMaybeOuterEmpty() {
        Streamable.<Integer>empty()
        .flatMapMaybe(v -> Maybe.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void flatMapMaybeEmptyInner() {
        Streamable.range(1, 3)
        .flatMapMaybe(v -> v == 2 ? Maybe.empty() : Maybe.just(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 30);
    }

    @Test
    public void flatMapMaybeMapperCrash() {
        Streamable.just(1)
        .flatMapMaybe(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapMaybeNullInner() {
        Streamable.just(1)
        .flatMapMaybe(v -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void flatMapMaybeInnerErrorImmediateDropsStagedValues() {
        var first = new GatedMaybe(10);

        Streamable.range(1, 2)
        .flatMapMaybe(v -> v == 1 ? first : Maybe.<Integer>error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapMaybeInnerErrorEndDrainsEverything() {
        Streamable.range(1, 3)
        .flatMapMaybe(v -> v == 2 ? Maybe.<Integer>error(new TestException()) : Maybe.just(v * 10),
                StandardConcurrentConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 30);
    }

    @Test
    public void flatMapMaybeUpstreamErrorEnd() {
        Streamable.just(1)
        .concatWith(Streamable.error(new TestException()))
        .flatMapMaybe(v -> Maybe.just(v * 10), StandardConcurrentConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10);
    }

    @Test
    public void flatMapMaybeConfigNormal() {
        Streamable.range(1, 3)
        .flatMapMaybe(v -> Maybe.just(v * 10), new StandardConcurrentConfig(ErrorMode.IMMEDIATE, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);
    }

    @Test
    public void flatMapMaybeConfigMaxConcurrencyRespected() throws Throwable {
        var first = new GatedMaybe(10);
        var second = new GatedMaybe(20);

        var ts = Streamable.range(1, 2)
        .flatMapMaybe(v -> v == 1 ? first : second, new StandardConcurrentConfig(ErrorMode.IMMEDIATE, 1))
        .test();

        assertTrue(await(first::isSubscribed), "The first inner was not subscribed");
        assertFalse(second.isSubscribed(), "The second inner ran concurrently despite maxConcurrency = 1");

        first.release();

        assertTrue(await(second::isSubscribed), "The second inner was never subscribed");

        second.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20);
    }

    @Test
    public void flatMapMaybeNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapMaybe(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapMaybe(null, StandardConcurrentConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapMaybe(v -> Maybe.just(v), (StandardConcurrentConfig)null));
    }

    @Test
    public void flatMapSingleNormal() {
        Streamable.range(1, 3)
        .flatMapSingle(v -> Single.just(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);
    }

    @Test
    public void flatMapSingleOuterEmpty() {
        Streamable.<Integer>empty()
        .flatMapSingle(v -> Single.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void flatMapSingleMapperCrash() {
        Streamable.just(1)
        .flatMapSingle(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapSingleNullInner() {
        Streamable.just(1)
        .flatMapSingle(v -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void flatMapSingleInnerErrorImmediateDropsStagedValues() {
        var first = new GatedSingle(10);

        Streamable.range(1, 2)
        .flatMapSingle(v -> v == 1 ? first : Single.<Integer>error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapSingleInnerErrorEndDrainsEverything() {
        Streamable.range(1, 3)
        .flatMapSingle(v -> v == 2 ? Single.<Integer>error(new TestException()) : Single.just(v * 10),
                StandardConcurrentConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 30);
    }

    @Test
    public void flatMapSingleConfigNormal() {
        Streamable.range(1, 3)
        .flatMapSingle(v -> Single.just(v * 10), new StandardConcurrentConfig(ErrorMode.IMMEDIATE, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);
    }

    @Test
    public void flatMapSingleNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapSingle(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapSingle(null, StandardConcurrentConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapSingle(v -> Single.just(v), (StandardConcurrentConfig)null));
    }

    @Test
    public void flatMapCompletableNormal() {
        Streamable.range(1, 3)
        .flatMapCompletable(v -> Completable.complete())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertComplete();
    }

    @Test
    public void flatMapCompletableUpstreamEmpty() {
        Streamable.<Integer>empty()
        .flatMapCompletable(v -> Completable.complete())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertComplete();
    }

    @Test
    public void flatMapCompletableUpstreamError() {
        Streamable.<Integer>error(new TestException())
        .flatMapCompletable(v -> Completable.complete())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapCompletableMapperCrash() {
        Streamable.just(1)
        .flatMapCompletable(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapCompletableNullInner() {
        Streamable.just(1)
        .flatMapCompletable(v -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void flatMapCompletableInnerErrorImmediateStopsAtFailure() throws Throwable {
        var first = new GatedCompletable();

        Streamable.range(1, 2)
        .flatMapCompletable(v -> v == 1 ? first : Completable.error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertTrue(gatedDisposed(first), "The running inner must be disposed on an immediate inner error");
    }

    @Test
    public void flatMapCompletableInnerErrorEndRunsRemaining() throws Throwable {
        var first = new GatedCompletable();
        var third = new GatedCompletable();

        var ts = Streamable.range(1, 3)
        .flatMapCompletable(v -> v == 2 ? Completable.error(new TestException()) : v == 1 ? first : third,
                StandardConcurrentConfig.DELAY_ERRORS)
        .test();

        assertTrue(await(first::isSubscribed), "The first inner was never subscribed");
        first.release();

        assertTrue(await(third::isSubscribed), "The END mode must run the remaining inner after the error");

        third.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapCompletableUpstreamErrorEndRunsBuffered() throws Throwable {
        var first = new GatedCompletable();

        var ts = Streamable.just(1)
        .concatWith(Streamable.error(new TestException()))
        .flatMapCompletable(_ -> first, StandardConcurrentConfig.DELAY_ERRORS)
        .test();

        assertTrue(await(first::isSubscribed), "The inner was never subscribed");

        ts.assertNotComplete();
        ts.assertNoErrors();

        first.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapCompletableRunsInnersConcurrently() throws Throwable {
        var first = new GatedCompletable();
        var second = new GatedCompletable();

        var ts = Streamable.range(1, 2)
        .flatMapCompletable(v -> v == 1 ? first : second)
        .test();

        assertTrue(await(first::isSubscribed), "The first inner was not subscribed");
        assertTrue(await(second::isSubscribed), "The second inner never ran concurrently with the first");

        first.release();
        second.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertComplete();
    }

    @Test
    public void flatMapCompletableConfigNormal() {
        Streamable.range(1, 3)
        .flatMapCompletable(v -> Completable.complete(), new StandardConcurrentConfig(ErrorMode.IMMEDIATE, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertComplete();
    }

    @Test
    public void flatMapCompletableConfigMaxConcurrencyRespected() throws Throwable {
        var first = new GatedCompletable();
        var second = new GatedCompletable();

        var ts = Streamable.range(1, 2)
        .flatMapCompletable(v -> v == 1 ? first : second, new StandardConcurrentConfig(ErrorMode.IMMEDIATE, 1))
        .test();

        assertTrue(await(first::isSubscribed), "The first inner was not subscribed");
        assertFalse(second.isSubscribed(), "The second inner ran concurrently despite maxConcurrency = 1");

        first.release();

        assertTrue(await(second::isSubscribed), "The second inner was never subscribed");

        second.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertComplete();
    }

    @Test
    public void flatMapCompletableDisposeDisposesRunningInner() throws Throwable {
        var first = new GatedCompletable();

        var ts = Streamable.just(1)
        .flatMapCompletable(_ -> first)
        .test();

        assertTrue(await(first::isSubscribed), "The inner was never subscribed");

        ts.dispose();

        assertTrue(gatedDisposed(first), "The running inner must be disposed on cancellation");
    }

    @Test
    public void flatMapCompletableNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapCompletable(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapCompletable(null, StandardConcurrentConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapCompletable(v -> Completable.complete(), (StandardConcurrentConfig)null));
    }

    private static boolean gatedDisposed(GatedCompletable gated) throws InterruptedException {
        return await(() -> gated.disposable.isDisposed());
    }
}
