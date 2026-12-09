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

package io.reactivex.rxjava4.subscribers;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.RxJavaTest;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.subscriptions.BooleanSubscription;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;
import io.reactivex.rxjava4.testsupport.TestHelper;
import io.reactivex.rxjava4.testsupport.TestSubscriberEx;

@Isolated
public class SerializedSubscriberIsolatedTest extends RxJavaTest {

    @Test
    public void onCompleteRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            TestSubscriber<Integer> ts = new TestSubscriber<>();

            final SerializedSubscriber<Integer> so = new SerializedSubscriber<>(ts);

            BooleanSubscription bs = new BooleanSubscription();

            so.onSubscribe(bs);

            Runnable r = so::onComplete;

            TestHelper.race(r, r);

            ts.awaitDone(5, TimeUnit.SECONDS)
            .assertResult();
        }

    }

    @Test
    public void onNextOnCompleteRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            TestSubscriber<Integer> ts = new TestSubscriber<>();

            final SerializedSubscriber<Integer> so = new SerializedSubscriber<>(ts);

            BooleanSubscription bs = new BooleanSubscription();

            so.onSubscribe(bs);

            Runnable r1 = so::onComplete;

            Runnable r2 = () -> so.onNext(1);

            TestHelper.race(r1, r2);

            ts.awaitDone(5, TimeUnit.SECONDS)
            .assertNoErrors()
            .assertComplete();

            assertTrue(ts.values().size() <= 1);
        }

    }

    @Test
    public void onNextOnErrorRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            TestSubscriber<Integer> ts = new TestSubscriber<>();

            final SerializedSubscriber<Integer> so = new SerializedSubscriber<>(ts);

            BooleanSubscription bs = new BooleanSubscription();

            so.onSubscribe(bs);

            final Throwable ex = new TestException();

            Runnable r1 = () -> so.onError(ex);

            Runnable r2 = () -> so.onNext(1);

            TestHelper.race(r1, r2);

            ts.awaitDone(5, TimeUnit.SECONDS)
            .assertError(ex)
            .assertNotComplete();

            assertTrue(ts.values().size() <= 1);
        }

    }

    @Test
    public void onNextOnErrorRaceDelayError() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            TestSubscriber<Integer> ts = new TestSubscriber<>();

            final SerializedSubscriber<Integer> so = new SerializedSubscriber<>(ts, true);

            BooleanSubscription bs = new BooleanSubscription();

            so.onSubscribe(bs);

            final Throwable ex = new TestException();

            Runnable r1 = () -> so.onError(ex);

            Runnable r2 = () -> so.onNext(1);

            TestHelper.race(r1, r2);

            ts.awaitDone(5, TimeUnit.SECONDS)
            .assertError(ex)
            .assertNotComplete();

            assertTrue(ts.values().size() <= 1);
        }

    }

    @Test
    public void onCompleteOnErrorRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            List<Throwable> errors = TestHelper.trackPluginErrors();
            try {
                TestSubscriberEx<Integer> ts = new TestSubscriberEx<>();

                final SerializedSubscriber<Integer> so = new SerializedSubscriber<>(ts);

                BooleanSubscription bs = new BooleanSubscription();

                so.onSubscribe(bs);

                final Throwable ex = new TestException();

                Runnable r1 = () -> so.onError(ex);

                Runnable r2 = so::onComplete;

                TestHelper.race(r1, r2);

                ts.awaitDone(5, TimeUnit.SECONDS);

                if (ts.completions() != 0) {
                    ts.assertResult();
                    TestHelper.assertUndeliverable(errors, 0, TestException.class);
                } else {
                    ts.assertFailure(TestException.class).assertError(ex);
                    assertTrue(errors.isEmpty(), "" + errors);
                }
            } finally {
                RxJavaPlugins.reset();
            }
        }

    }
}
