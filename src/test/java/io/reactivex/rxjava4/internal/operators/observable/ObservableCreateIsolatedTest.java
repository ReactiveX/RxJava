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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.Observable;
import io.reactivex.rxjava4.core.ObservableEmitter;
import io.reactivex.rxjava4.core.RxJavaTest;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;
import io.reactivex.rxjava4.testsupport.TestHelper;
import io.reactivex.rxjava4.testsupport.TestObserverEx;

@Isolated
public class ObservableCreateIsolatedTest extends RxJavaTest {

    @Test
    public void serializedConcurrentOnNext() {
        Observable.create(e -> {
            final ObservableEmitter<Object> f = e.serialize();

            Runnable r1 = () -> {
                for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
                    f.onNext(1);
                }
            };

            TestHelper.race(r1, r1);
        })
        .take(TestHelper.RACE_DEFAULT_LOOPS)
        .to(TestHelper.<Object>testConsumer())
        .assertSubscribed()
        .assertValueCount(TestHelper.RACE_DEFAULT_LOOPS)
        .assertComplete()
        .assertNoErrors();
    }

    @Test
    public void serializedConcurrentOnNextOnError() {
        Observable.create(e -> {
            final ObservableEmitter<Object> f = e.serialize();

            Runnable r1 = () -> {
                for (int i = 0; i < 1000; i++) {
                    f.onNext(1);
                }
            };

            Runnable r2 = () -> {
                for (int i = 0; i < 100; i++) {
                    f.onNext(1);
                }
                f.onError(new TestException());
            };

            TestHelper.race(r1, r2);
        })
        .to(TestHelper.<Object>testConsumer())
        .assertSubscribed()
        .assertNotComplete()
        .assertError(TestException.class);
    }

    @Test
    public void serializedConcurrentOnNextOnComplete() {
        TestObserverEx<Object> to = Observable.create(e -> {
            final ObservableEmitter<Object> f = e.serialize();

            Runnable r1 = () -> {
                for (int i = 0; i < 1000; i++) {
                    f.onNext(1);
                }
            };

            Runnable r2 = () -> {
                for (int i = 0; i < 100; i++) {
                    f.onNext(1);
                }
                f.onComplete();
            };

            TestHelper.race(r1, r2);
        })
        .to(TestHelper.<Object>testConsumer())
        .assertSubscribed()
        .assertComplete()
        .assertNoErrors();

        int c = to.values().size();
        assertTrue(c >= 100, "" + c);
    }

    @Test
    public void onErrorRace() {
        Observable<Object> source = Observable.create(e -> {
            final ObservableEmitter<Object> f = e.serialize();

            final TestException ex = new TestException();

            Runnable r1 = () -> f.onError(null);

            Runnable r2 = () -> f.onError(ex);

            TestHelper.race(r1, r2);
        });

        List<Throwable> errors = TestHelper.trackPluginErrors();

        try {
            for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
                source
                .test()
                .assertFailure(Throwable.class);
            }
        } finally {
            RxJavaPlugins.reset();
        }
        assertFalse(errors.isEmpty());
    }

    @Test
    public void onCompleteRace() {
        Observable<Object> source = Observable.create(e -> {
            final ObservableEmitter<Object> f = e.serialize();

            Runnable r1 = f::onComplete;

            Runnable r2 = f::onComplete;

            TestHelper.race(r1, r2);
        });

        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            source
            .test()
            .assertResult();
        }
    }
}
