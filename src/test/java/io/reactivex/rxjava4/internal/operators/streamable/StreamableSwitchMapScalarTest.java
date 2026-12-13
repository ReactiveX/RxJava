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

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Completable;
import io.reactivex.rxjava4.core.CompletableObserver;
import io.reactivex.rxjava4.core.Maybe;
import io.reactivex.rxjava4.core.MaybeObserver;
import io.reactivex.rxjava4.core.Single;
import io.reactivex.rxjava4.core.SingleObserver;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableSwitchMapScalarTest extends StreamableBaseTest {

    /**
     * A Completable whose completion waits on a manually triggered gate; disposing the
     * subscription completes the gate exceptionally so a parked pull settles as a
     * cancellation instead of leaking.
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
            this.disposable = Disposable.fromRunnable(
                    () -> gate.completeExceptionally(new CancellationException()));
            observer.onSubscribe(disposable);
            gate.thenRun(observer::onComplete);
        }
    }

    /**
     * A Maybe whose success waits on a manually triggered gate; disposing the subscription
     * completes the gate exceptionally so a parked pull settles as a cancellation.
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
            this.disposable = Disposable.fromRunnable(
                    () -> gate.completeExceptionally(new CancellationException()));
            observer.onSubscribe(disposable);
            gate.thenRun(() -> observer.onSuccess(value));
        }
    }

    /**
     * A Single whose success waits on a manually triggered gate; disposing the subscription
     * completes the gate exceptionally so a parked pull settles as a cancellation.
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
            this.disposable = Disposable.fromRunnable(
                    () -> gate.completeExceptionally(new CancellationException()));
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
    public void maybeNormal() {
        Streamable.range(1, 3)
        .switchMapMaybe(v -> Maybe.just(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);
    }

    @Test
    public void maybeOuterEmpty() {
        Streamable.<Integer>empty()
        .switchMapMaybe(v -> Maybe.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void maybeEmptyInnerSkipped() {
        Streamable.range(1, 3)
        .switchMapMaybe(v -> v == 2 ? Maybe.empty() : Maybe.just(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 30);
    }

    @Test
    public void maybeMapperCrash() {
        Streamable.just(1)
        .switchMapMaybe(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void maybeNullInner() {
        Streamable.just(1)
        .switchMapMaybe(v -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void maybeInnerErrorImmediateStopsAtFailure() throws Exception {
        var first = new GatedMaybe(10);

        var ts = Streamable.range(1, 2)
        .switchMapMaybe(v -> v == 1 ? first : Maybe.<Integer>error(new TestException()))
        .test();

        assertTrue(await(() -> first.observer != null && first.disposable != null), "The first inner was never subscribed");

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertTrue(await(() -> first.disposable != null && first.disposable.isDisposed()), "The switched-out inner must be disposed");
    }

    @Test
    public void maybeInnerErrorEndRunsRemaining() {
        Streamable.range(1, 3)
        .switchMapMaybeDelayError(v -> v == 2 ? Maybe.<Integer>error(new TestException()) : Maybe.just(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 30);
    }

    @Test
    public void maybeUpstreamErrorImmediateCancelsInner() throws Exception {
        var first = new GatedMaybe(10);

        var ts = Streamable.just(1)
        .concatWith(Streamable.error(new TestException()))
        .switchMapMaybe(_ -> first)
        .test();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertTrue(await(() -> first.disposable != null && first.disposable.isDisposed()), "The running inner must be cancelled on IMMEDIATE");
    }

    @Test
    public void maybeSwitchCancelsPendingInner() throws Exception {
        var first = new GatedMaybe(10);

        var ts = Streamable.fromIterable(List.of(1, 2))
        .switchMapMaybe(v -> v == 1 ? first : Maybe.just(20))
        .test();

        assertTrue(await(() -> first.observer != null && first.disposable != null), "The first inner was never subscribed");

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(20);

        assertTrue(await(() -> first.disposable != null && first.disposable.isDisposed()), "The switched-out inner must be disposed");
    }

    @Test
    public void maybeDisposeDisposesRunningInner() throws Exception {
        var first = new GatedMaybe(10);

        var ts = Streamable.just(1)
        .switchMapMaybe(_ -> first)
        .test();

        assertTrue(await(() -> first.observer != null && first.disposable != null), "The inner was never subscribed");

        ts.cancel();

        assertTrue(await(() -> first.disposable != null && first.disposable.isDisposed()), "The running inner must be disposed on cancellation");
    }

    @Test
    public void singleNormal() {
        Streamable.range(1, 3)
        .switchMapSingle(v -> Single.just(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 20, 30);
    }

    @Test
    public void singleMapperCrash() {
        Streamable.just(1)
        .switchMapSingle(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void singleNullInner() {
        Streamable.just(1)
        .switchMapSingle(v -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void singleInnerErrorEndRunsRemaining() {
        Streamable.range(1, 3)
        .switchMapSingleDelayError(v -> v == 2 ? Single.<Integer>error(new TestException()) : Single.just(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 30);
    }

    @Test
    public void singleUpstreamErrorImmediateCancelsInner() throws Exception {
        var first = new GatedSingle(10);

        var ts = Streamable.just(1)
        .concatWith(Streamable.error(new TestException()))
        .switchMapSingle(_ -> first)
        .test();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertTrue(await(() -> first.disposable != null && first.disposable.isDisposed()), "The running inner must be cancelled on IMMEDIATE");
    }

    @Test
    public void singleDisposeDisposesRunningInner() throws Exception {
        var first = new GatedSingle(10);

        var ts = Streamable.just(1)
        .switchMapSingle(_ -> first)
        .test();

        assertTrue(await(() -> first.observer != null && first.disposable != null), "The inner was never subscribed");

        ts.cancel();
        assertTrue(await(() -> first.disposable != null && first.disposable.isDisposed()), "The running inner must be disposed on cancellation");
    }

    @Test
    public void completableNormal() throws Exception {
        var first = new GatedCompletable();

        var ts = Streamable.just(1)
        .switchMapCompletable(_ -> first)
        .test();

        assertTrue(await(() -> first.observer != null && first.disposable != null), "The inner was never subscribed");

        first.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void completableOuterEmpty() {
        Streamable.<Integer>empty()
        .switchMapCompletable(v -> Completable.complete())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void completableMapperCrash() {
        Streamable.just(1)
        .switchMapCompletable(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void completableNullInner() {
        Streamable.just(1)
        .switchMapCompletable(v -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void completableInnerErrorImmediateDisposesSwitchedOutInner() throws Exception {
        var first = new GatedCompletable();

        var ts = Streamable.range(1, 2)
        .switchMapCompletable(v -> v == 1 ? first : Completable.error(new TestException()))
        .test();

        assertTrue(await(() -> first.observer != null && first.disposable != null), "The first inner was never subscribed");

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertTrue(await(() -> first.disposable != null && first.disposable.isDisposed()), "The switched-out inner must be disposed");
    }

    @Test
    public void completableInnerErrorEndRunsRemaining() throws Exception {
        var first = new GatedCompletable();
        var third = new GatedCompletable();

        var ts = Streamable.range(1, 3)
        .switchMapCompletableDelayError(v -> v == 2 ? Completable.error(new TestException()) : v == 1 ? first : third)
        .test();

        assertTrue(await(() -> first.observer != null && first.disposable != null), "The first inner was never subscribed");
        assertTrue(await(() -> first.disposable.isDisposed()), "The switch must dispose the switched-out inner");

        assertTrue(await(third::isSubscribed), "The END mode must run the remaining inner after the error");

        third.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void completableUpstreamErrorImmediate() throws Exception {
        var first = new GatedCompletable();

        var ts = Streamable.just(1)
        .concatWith(Streamable.error(new TestException()))
        .switchMapCompletable(_ -> first)
        .test();

        assertTrue(await(() -> first.observer != null && first.disposable != null), "The inner was never subscribed");

        first.release();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void completableDisposeDisposesRunningInner() throws Exception {
        var first = new GatedCompletable();

        var ts = Streamable.just(1)
        .switchMapCompletable(_ -> first)
        .test();

        assertTrue(await(() -> first.observer != null && first.disposable != null), "The inner was never subscribed");

        ts.dispose();

        assertTrue(await(() -> first.disposable != null && first.disposable.isDisposed()), "The running inner must be disposed on cancellation");
    }

    @Test
    public void maybeNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).switchMapMaybe(null));
    }

    @Test
    public void singleNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).switchMapSingle(null));
    }

    @Test
    public void completableNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).switchMapCompletable(null));
    }
}
