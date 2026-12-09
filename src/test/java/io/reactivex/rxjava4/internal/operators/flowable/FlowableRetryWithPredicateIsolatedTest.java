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

package io.reactivex.rxjava4.internal.operators.flowable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.RxJavaTest;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.BiPredicate;
import io.reactivex.rxjava4.internal.functions.Functions;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;
import io.reactivex.rxjava4.processors.PublishProcessor;
import io.reactivex.rxjava4.subscribers.TestSubscriber;
import io.reactivex.rxjava4.testsupport.TestHelper;

@Isolated
public class FlowableRetryWithPredicateIsolatedTest extends RxJavaTest {

    @Test
    public void retryDisposeRace() {
        final TestException ex = new TestException();
        RxJavaPlugins.setErrorHandler(Functions.emptyConsumer());
        try {
            for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
                final PublishProcessor<Integer> pp = PublishProcessor.create();

                final TestSubscriber<Integer> ts = pp.retry(Functions.alwaysTrue()).test();

                Runnable r1 = () -> pp.onError(ex);

                Runnable r2 = ts::cancel;

                TestHelper.race(r1, r2);

                ts.assertEmpty();
            }
        } finally {
            RxJavaPlugins.reset();
        }
    }

    @Test
    public void retryBiPredicateDisposeRace() {
        RxJavaPlugins.setErrorHandler(Functions.emptyConsumer());
        try {
            for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
                final PublishProcessor<Integer> pp = PublishProcessor.create();

                final TestSubscriber<Integer> ts = pp.retry((BiPredicate<Object, Object>) (_, _) -> true).test();

                final TestException ex = new TestException();

                Runnable r1 = () -> pp.onError(ex);

                Runnable r2 = ts::cancel;

                TestHelper.race(r1, r2);

                ts.assertEmpty();
            }
        } finally {
            RxJavaPlugins.reset();
        }
    }
}
