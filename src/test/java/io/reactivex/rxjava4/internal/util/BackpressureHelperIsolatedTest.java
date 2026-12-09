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

package io.reactivex.rxjava4.internal.util;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.RxJavaTest;
import io.reactivex.rxjava4.testsupport.TestHelper;

@Isolated
public class BackpressureHelperIsolatedTest extends RxJavaTest {

    @Test
    public void requestProduceRace() {
        final AtomicLong requested = new AtomicLong(1);

        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {

            Runnable r1 = () -> BackpressureHelper.produced(requested, 1);

            Runnable r2 = () -> BackpressureHelper.add(requested, 1);

            TestHelper.race(r1, r2);
        }
    }

    @Test
    public void requestCancelProduceRace() {
        final AtomicLong requested = new AtomicLong(1);

        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {

            Runnable r1 = () -> BackpressureHelper.produced(requested, 1);

            Runnable r2 = () -> BackpressureHelper.addCancel(requested, 1);

            TestHelper.race(r1, r2);
        }
    }
}
