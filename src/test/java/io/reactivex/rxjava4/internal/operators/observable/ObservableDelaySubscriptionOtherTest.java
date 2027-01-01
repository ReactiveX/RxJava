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

package io.reactivex.rxjava4.internal.operators.observable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.observers.TestObserver;
import io.reactivex.rxjava4.schedulers.Schedulers;
import io.reactivex.rxjava4.subjects.PublishSubject;
import io.reactivex.rxjava4.testsupport.TestHelper;

public class ObservableDelaySubscriptionOtherTest extends RxJavaTest {
    @Test
    public void noPrematureSubscription() {
        PublishSubject<Object> other = PublishSubject.create();

        TestObserver<Integer> to = new TestObserver<>();

        final AtomicInteger subscribed = new AtomicInteger();

        Observable.just(1)
        .doOnSubscribe(_ -> subscribed.getAndIncrement())
        .delaySubscription(other)
        .subscribe(to);

        to.assertNotComplete();
        to.assertNoErrors();
        to.assertNoValues();

        assertEquals(0, subscribed.get(), "Premature subscription");

        other.onNext(1);

        assertEquals(1, subscribed.get(), "No subscription");

        to.assertValue(1);
        to.assertNoErrors();
        to.assertComplete();
    }

    @Test
    public void noMultipleSubscriptions() {
        PublishSubject<Object> other = PublishSubject.create();

        TestObserver<Integer> to = new TestObserver<>();

        final AtomicInteger subscribed = new AtomicInteger();

        Observable.just(1)
        .doOnSubscribe(_ -> subscribed.getAndIncrement())
        .delaySubscription(other)
        .subscribe(to);

        to.assertNotComplete();
        to.assertNoErrors();
        to.assertNoValues();

        assertEquals(0, subscribed.get(), "Premature subscription");

        other.onNext(1);
        other.onNext(2);

        assertEquals(1, subscribed.get(), "No subscription");

        to.assertValue(1);
        to.assertNoErrors();
        to.assertComplete();
    }

    @Test
    public void completeTriggersSubscription() {
        PublishSubject<Object> other = PublishSubject.create();

        TestObserver<Integer> to = new TestObserver<>();

        final AtomicInteger subscribed = new AtomicInteger();

        Observable.just(1)
        .doOnSubscribe(_ -> subscribed.getAndIncrement())
        .delaySubscription(other)
        .subscribe(to);

        to.assertNotComplete();
        to.assertNoErrors();
        to.assertNoValues();

        assertEquals(0, subscribed.get(), "Premature subscription");

        other.onComplete();

        assertEquals(1, subscribed.get(), "No subscription");

        to.assertValue(1);
        to.assertNoErrors();
        to.assertComplete();
    }

    @Test
    public void noPrematureSubscriptionToError() {
        PublishSubject<Object> other = PublishSubject.create();

        TestObserver<Integer> to = new TestObserver<>();

        final AtomicInteger subscribed = new AtomicInteger();

        Observable.<Integer>error(new TestException())
        .doOnSubscribe(_ -> subscribed.getAndIncrement())
        .delaySubscription(other)
        .subscribe(to);

        to.assertNotComplete();
        to.assertNoErrors();
        to.assertNoValues();

        assertEquals(0, subscribed.get(), "Premature subscription");

        other.onComplete();

        assertEquals(1, subscribed.get(), "No subscription");

        to.assertNoValues();
        to.assertNotComplete();
        to.assertError(TestException.class);
    }

    @Test
    public void noSubscriptionIfOtherErrors() {
        PublishSubject<Object> other = PublishSubject.create();

        TestObserver<Integer> to = new TestObserver<>();

        final AtomicInteger subscribed = new AtomicInteger();

        Observable.<Integer>error(new TestException())
        .doOnSubscribe(_ -> subscribed.getAndIncrement())
        .delaySubscription(other)
        .subscribe(to);

        to.assertNotComplete();
        to.assertNoErrors();
        to.assertNoValues();

        assertEquals(0, subscribed.get(), "Premature subscription");

        other.onError(new TestException());

        assertEquals(0, subscribed.get(), "Premature subscription");

        to.assertNoValues();
        to.assertNotComplete();
        to.assertError(TestException.class);
    }

    @Test
    public void badSourceOther() {
        TestHelper.checkBadSourceObservable(o -> Observable.just(1).delaySubscription(o), false, 1, 1, 1);
    }

    @Test
    public void disposeDuringOtherCompletionDoesNotSubscribeMain() {
        AtomicBoolean mainSubscribed = new AtomicBoolean();

        Observable<Integer> main = Observable.unsafeCreate(o -> mainSubscribed.set(true));
        Observable<Integer> other = Observable.unsafeCreate(o -> o.onSubscribe(Disposable.fromAction(() -> o.onComplete())));

        TestObserver<Integer> to = main.delaySubscription(other).test();

        to.dispose();

        assertFalse(mainSubscribed.get(), "The main source should not have been subscribed");
    }

    @Test
    public void afterDelayNoInterrupt() {
        ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor();
        try {
            for (Scheduler s : new Scheduler[] { Schedulers.single(), Schedulers.computation(), Schedulers.newThread(), Schedulers.cached(), Schedulers.from(exec) }) {
                final TestObserver<Boolean> observer = TestObserver.create();
                observer.withTag(s.getClass().getSimpleName());

                Observable.<Boolean>create(emitter -> {
                  emitter.onNext(Thread.interrupted());
                  emitter.onComplete();
                })
                .delaySubscription(100, TimeUnit.MILLISECONDS, s)
                .subscribe(observer);

                observer.awaitDone(5, TimeUnit.SECONDS);
                observer.assertValue(false);
            }
        } finally {
            exec.shutdown();
        }
    }

}
