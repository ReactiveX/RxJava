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

package io.reactivex.rxjava4.parallel;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.RxJavaTest;
import io.reactivex.rxjava4.internal.functions.Functions;
import io.reactivex.rxjava4.processors.ReplayProcessor;
import io.reactivex.rxjava4.subscribers.TestSubscriber;
import io.reactivex.rxjava4.testsupport.TestHelper;

@Isolated
public class ParallelSortedJoinIsolatedTest extends RxJavaTest {

    @Test
    public void sortCancelRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            final ReplayProcessor<Integer> pp = ReplayProcessor.create();
            pp.onNext(1);
            pp.onNext(2);

            final TestSubscriber<Integer> ts = pp.parallel(2)
            .sorted(Functions.naturalComparator())
            .test();

            Runnable r1 = pp::onComplete;

            Runnable r2 = ts::cancel;

            TestHelper.race(r1, r2);
        }
    }

    @Test
    public void sortCancelRace2() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            final ReplayProcessor<Integer> pp = ReplayProcessor.create();
            pp.onNext(1);
            pp.onNext(2);

            final TestSubscriber<Integer> ts = pp.parallel(2)
            .sorted(Functions.naturalComparator())
            .test(0);

            Runnable r1 = pp::onComplete;

            Runnable r2 = ts::cancel;

            TestHelper.race(r1, r2);
        }
    }
}
