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

package io.reactivex.rxjava4.internal.schedulers;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.RxJavaTest;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.functions.Functions;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;
import io.reactivex.rxjava4.testsupport.TestHelper;

@Isolated
public class InstantPeriodicTaskIsolatedTest extends RxJavaTest {

    @Test
    public void firstCancelRace() throws Exception {
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            for (int i = 0; i < TestHelper.RACE_LONG_LOOPS; i++) {
                final InstantPeriodicTask task = new InstantPeriodicTask(() -> {
                    throw new TestException();
                }, exec);

                final FutureTask<Void> f1 = new FutureTask<>(Functions.EMPTY_RUNNABLE, null);
                Runnable r1 = () -> task.setFirst(f1);
                Runnable r2 = task::dispose;

                TestHelper.race(r1, r2);

                assertTrue(f1.isCancelled());
                assertTrue(task.isDisposed());
            }
        } finally {
            exec.shutdownNow();
            RxJavaPlugins.reset();
        }
    }

    @Test
    public void restCancelRace() throws Exception {
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            for (int i = 0; i < TestHelper.RACE_LONG_LOOPS; i++) {
                final InstantPeriodicTask task = new InstantPeriodicTask(() -> {
                    throw new TestException();
                }, exec);

                final FutureTask<Void> f1 = new FutureTask<>(Functions.EMPTY_RUNNABLE, null);
                Runnable r1 = () -> task.setRest(f1);
                Runnable r2 = task::dispose;

                TestHelper.race(r1, r2);

                assertTrue(f1.isCancelled());
                assertTrue(task.isDisposed());
            }
        } finally {
            exec.shutdownNow();
            RxJavaPlugins.reset();
        }
    }
}
