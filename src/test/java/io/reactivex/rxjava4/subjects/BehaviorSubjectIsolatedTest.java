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

package io.reactivex.rxjava4.subjects;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.observers.*;
import io.reactivex.rxjava4.subjects.BehaviorSubject.BehaviorDisposable;
import io.reactivex.rxjava4.testsupport.TestHelper;

@Isolated
public class BehaviorSubjectIsolatedTest extends RxJavaTest {

    @Test
    public void addRemoveRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            final BehaviorSubject<Object> p = BehaviorSubject.create();

            final TestObserver<Object> to = p.test();

            Runnable r1 = p::test;

            Runnable r2 = to::dispose;

            TestHelper.race(r1, r2);
        }
    }

    @SuppressWarnings({ "rawtypes", "unchecked" })
    @Test
    public void subscribeOnNextRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            final BehaviorSubject<Object> p = BehaviorSubject.createDefault(1);

            final TestObserver[] to = { null };

            Runnable r1 = () -> to[0] = p.test();

            Runnable r2 = () -> p.onNext(2);

            TestHelper.race(r1, r2);

            if (to[0].values().size() == 1) {
                to[0].assertValue(2).assertNoErrors().assertNotComplete();
            } else {
                to[0].assertValues(1, 2).assertNoErrors().assertNotComplete();
            }
        }
    }

    @Test
    public void completeSubscribeRace() throws Exception {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            final BehaviorSubject<Object> p = BehaviorSubject.create();

            final TestObserver<Object> to = new TestObserver<>();

            Runnable r1 = () -> p.subscribe(to);

            Runnable r2 = p::onComplete;

            TestHelper.race(r1, r2);

            to.assertResult();
        }
    }

    @Test
    public void errorSubscribeRace() throws Exception {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            final BehaviorSubject<Object> p = BehaviorSubject.create();

            final TestObserver<Object> to = new TestObserver<>();

            final TestException ex = new TestException();

            Runnable r1 = () -> p.subscribe(to);

            Runnable r2 = () -> p.onError(ex);

            TestHelper.race(r1, r2);

            to.assertFailure(TestException.class);
        }
    }

    @Test
    public void emitFirstDisposeRace() {
        for (int i = 0; i < TestHelper.RACE_LONG_LOOPS; i++) {

            BehaviorSubject<Integer> bs = BehaviorSubject.create();
            bs.onNext(1);

            TestObserver<Integer> to = new TestObserver<>();

            final BehaviorDisposable<Integer> bd = new BehaviorDisposable<>(to, bs);
            to.onSubscribe(bd);

            Runnable r1 = bd::emitFirst;
            Runnable r2 = bd::dispose;

            TestHelper.race(r1, r2);
        }
    }

    @Test
    public void emitNextDisposeRace() {
        for (int i = 0; i < TestHelper.RACE_LONG_LOOPS; i++) {

            BehaviorSubject<Integer> bs = BehaviorSubject.create();
            bs.onNext(1);

            TestObserver<Integer> to = new TestObserver<>();

            final BehaviorDisposable<Integer> bd = new BehaviorDisposable<>(to, bs);
            to.onSubscribe(bd);

            Runnable r1 = () -> bd.emitNext(2, 0);
            Runnable r2 = bd::dispose;

            TestHelper.race(r1, r2);
        }
    }
}
