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

package io.reactivex.rxjava4.internal.operators.mixed;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Flow.Subscriber;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.*;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.internal.functions.Functions;
import io.reactivex.rxjava4.internal.operators.mixed.FlowableConcatMapSingle.ConcatMapSingleSubscriber;
import io.reactivex.rxjava4.internal.subscriptions.BooleanSubscription;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;
import io.reactivex.rxjava4.processors.*;
import io.reactivex.rxjava4.subjects.SingleSubject;
import io.reactivex.rxjava4.subscribers.TestSubscriber;
import io.reactivex.rxjava4.testsupport.*;

public class FlowableConcatMapSingleTest extends RxJavaTest {

    @Test
    public void synchronousWindowsWithBlockingSubscriber() {
        List<List<Long>> windows = new ArrayList<>();

        Flowable.rangeLong(0, 12)
        .window(3)
        .concatMapSingle(Flowable::toList)
        .blockingSubscribe(windows::add);

        assertEquals(List.of(
                List.of(0L, 1L, 2L),
                List.of(3L, 4L, 5L),
                List.of(6L, 7L, 8L),
                List.of(9L, 10L, 11L)), windows);
    }

    @Test
    public void simple() {
        Flowable.range(1, 5)
        .concatMapSingle((Function<Integer, SingleSource<Integer>>) Single::just)
        .test()
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void simpleLongPrefetch() {
        Flowable.range(1, 1024)
        .concatMapSingle(Single::just, new StandardBufferedConfig(32))
        .test()
        .assertValueCount(1024)
        .assertNoErrors()
        .assertComplete();
    }

    @Test
    public void simpleLongPrefetchHidden() {
        Flowable.range(1, 1024).hide()
        .concatMapSingle(Single::just, new StandardBufferedConfig(32))
        .test()
        .assertValueCount(1024)
        .assertNoErrors()
        .assertComplete();
    }

    @Test
    public void backpressure() {
        TestSubscriber<Integer> ts = Flowable.range(1, 1024)
        .concatMapSingle((Function<Integer, SingleSource<Integer>>) Single::just, new StandardBufferedConfig(32))
        .test(0);

        for (int i = 1; i <= 1024; i++) {
            ts.assertValueCount(i - 1)
            .assertNoErrors()
            .assertNotComplete()
            .requestMore(1)
            .assertValueCount(i)
            .assertNoErrors();
        }

        ts.assertComplete();
    }

    @Test
    public void mainError() {
        Flowable.error(new TestException())
        .concatMapSingle(Functions.justFunction(Single.just(1)))
        .test()
        .assertFailure(TestException.class);
    }

    @Test
    public void innerError() {
        Flowable.just(1)
        .concatMapSingle(Functions.justFunction(Single.error(new TestException())))
        .test()
        .assertFailure(TestException.class);
    }

    @Test
    public void mainBoundaryErrorInnerSuccess() {
        PublishProcessor<Integer> pp = PublishProcessor.create();
        SingleSubject<Integer> ss = SingleSubject.create();

        TestSubscriber<Integer> ts = pp.concatMapSingle(Functions.justFunction(ss), StandardBufferedConfig.MIN_DELAY_ERRORS_BOUNDARY).test();

        ts.assertEmpty();

        pp.onNext(1);

        assertTrue(ss.hasObservers());

        pp.onError(new TestException());

        assertTrue(ss.hasObservers());

        ts.assertEmpty();

        ss.onSuccess(1);

        ts.assertFailure(TestException.class, 1);
    }

    @Test
    public void doubleOnSubscribe() {
        TestHelper.checkDoubleOnSubscribeFlowable(
                (Function<Flowable<Object>, Flowable<Object>>) f -> f.concatMapSingle(
                        Functions.justFunction(Single.just((Object)1)), StandardBufferedConfig.MIN_DELAY_ERRORS)
        );
    }

    @Test
    public void queueOverflow() {
        List<Throwable> errors = TestHelper.trackPluginErrors();
        try {
            new Flowable<Integer>() /* NFI */ {
                @Override
                protected void subscribeActual(Subscriber<? super Integer> s) {
                    s.onSubscribe(new BooleanSubscription());
                    s.onNext(1);
                    s.onNext(2);
                    s.onNext(3);
                    s.onError(new TestException());
                }
            }
            .concatMapSingle(
                    Functions.justFunction(Single.never()), new StandardBufferedConfig(1)
            )
            .test()
            .assertFailure(QueueOverflowException.class);

            TestHelper.assertUndeliverable(errors, 0, TestException.class);
        } finally {
            RxJavaPlugins.reset();
        }
    }

    @Test
    public void limit() {
        Flowable.range(1, 5)
        .concatMapSingle((Function<Integer, SingleSource<Integer>>) Single::just)
        .take(3)
        .test()
        .assertResult(1, 2, 3);
    }

    @Test
    public void cancel() {
        Flowable.range(1, 5)
        .concatMapSingle((Function<Integer, SingleSource<Integer>>) Single::just)
        .test(3)
        .assertValues(1, 2, 3)
        .assertNoErrors()
        .assertNotComplete()
        .cancel();
    }

    @Test
    public void innerErrorAfterMainError() {
        List<Throwable> errors = TestHelper.trackPluginErrors();
        try {
            final PublishProcessor<Integer> pp = PublishProcessor.create();

            final AtomicReference<SingleObserver<? super Integer>> obs = new AtomicReference<>();

            TestSubscriberEx<Integer> ts = pp.concatMapSingle(
                    (Function<Integer, SingleSource<Integer>>) _ -> new Single<>() /* NFI */ {
                        @Override
                        protected void subscribeActual(
                                SingleObserver<? super Integer> observer) {
                            observer.onSubscribe(Disposable.empty());
                            obs.set(observer);
                        }
                    }
            ).to(TestHelper.<Integer>testConsumer());

            pp.onNext(1);

            pp.onError(new TestException("outer"));
            obs.get().onError(new TestException("inner"));

            ts.assertFailureAndMessage(TestException.class, "outer");

            TestHelper.assertUndeliverable(errors, 0, TestException.class, "inner");
        } finally {
            RxJavaPlugins.reset();
        }
    }

    @Test
    public void delayAllErrors() {
        TestSubscriberEx<Object> ts = Flowable.range(1, 5)
        .concatMapSingle(_ -> Single.error(new TestException()), StandardBufferedConfig.MIN_DELAY_ERRORS)
        .to(TestHelper.<Object>testConsumer())
        .assertFailure(CompositeException.class)
        ;

        CompositeException ce = (CompositeException)ts.errors().getFirst();
        assertEquals(5, ce.getExceptions().size());
    }

    @Test
    public void mapperCrash() {
        final PublishProcessor<Integer> pp = PublishProcessor.create();

        TestSubscriber<Object> ts = pp
        .concatMapSingle(_ -> {
                    throw new TestException();
                })
        .test();

        ts.assertEmpty();

        assertTrue(pp.hasSubscribers());

        pp.onNext(1);

        ts.assertFailure(TestException.class);

        assertFalse(pp.hasSubscribers());
    }

    @Test
    public void cancelNoConcurrentClean() {
        TestSubscriber<Integer> ts = new TestSubscriber<>();
        ConcatMapSingleSubscriber<Integer, Integer> operator =
                new ConcatMapSingleSubscriber<>(
                        ts, Functions.justFunction(Single.<Integer>never()), 16, ErrorMode.IMMEDIATE);

        operator.onSubscribe(new BooleanSubscription());

        operator.queue.offer(1);

        operator.getAndIncrement();

        ts.cancel();

        assertFalse(operator.queue.isEmpty());

        operator.addAndGet(-2);

        operator.cancel();

        assertTrue(operator.queue.isEmpty());
    }

    @Test
    public void innerSuccessDisposeRace() {
        for (int i = 0; i < TestHelper.RACE_LONG_LOOPS; i++) {

            final SingleSubject<Integer> ss = SingleSubject.create();

            final TestSubscriber<Integer> ts = Flowable.just(1)
                    .hide()
                    .concatMapSingle(Functions.justFunction(ss))
                    .test();

            Runnable r1 = () -> ss.onSuccess(1);
            Runnable r2 = ts::cancel;

            TestHelper.race(r1, r2);

            ts.assertNoErrors();
        }
    }

    @Test
    public void undeliverableUponCancel() {
        TestHelper.checkUndeliverableUponCancel((FlowableConverter<Integer, Flowable<Integer>>) upstream ->
            upstream.concatMapSingle((Function<Integer, Single<Integer>>) v -> Single.just(v).hide()));
    }

    @Test
    public void undeliverableUponCancelDelayError() {
        TestHelper.checkUndeliverableUponCancel((FlowableConverter<Integer, Flowable<Integer>>) upstream ->
            upstream.concatMapSingle((Function<Integer, Single<Integer>>) v -> Single.just(v).hide(), new StandardBufferedConfig(ErrorMode.BOUNDARY, 2)));
    }

    @Test
    public void undeliverableUponCancelDelayErrorTillEnd() {
        TestHelper.checkUndeliverableUponCancel((FlowableConverter<Integer, Flowable<Integer>>) upstream ->
            upstream.concatMapSingle((Function<Integer, Single<Integer>>) v -> Single.just(v).hide(), new StandardBufferedConfig(ErrorMode.END, 2)));
    }

    @Test
    public void basicNonFused() {
        Flowable.range(1, 5).hide()
        .concatMapSingle(v -> Single.just(v).hide())
        .test()
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void basicSyncFused() {
        Flowable.range(1, 5)
        .concatMapSingle(v -> Single.just(v).hide())
        .test()
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void basicAsyncFused() {
        UnicastProcessor<Integer> up = UnicastProcessor.create();
        TestHelper.emit(up, 1, 2, 3, 4, 5);

        up
        .concatMapSingle(v -> Single.just(v).hide())
        .test()
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void basicFusionRejected() {
        TestHelper.<Integer>rejectFlowableFusion()
        .concatMapSingle(v -> Single.just(v).hide())
        .test()
        .assertEmpty();
    }

    @Test
    public void fusedPollCrash() {
        Flowable.range(1, 5)
        .map(v -> {
            if (v == 3) {
                throw new TestException();
            }
            return v;
        })
        .compose(TestHelper.flowableStripBoundary())
        .concatMapSingle(v -> Single.just(v).hide())
        .test()
        .assertFailure(TestException.class, 1, 2);
    }
}
