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

import static org.junit.jupiter.api.Assertions.*;

import java.lang.management.ManagementFactory;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.RxJavaTest;
import io.reactivex.rxjava4.core.Scheduler.Worker;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.internal.functions.Functions;
import io.reactivex.rxjava4.internal.schedulers.SharedScheduler.SharedWorker.SharedAction;
import io.reactivex.rxjava4.schedulers.Schedulers;
import io.reactivex.rxjava4.testsupport.TestHelper;

@Isolated
public class SharedSchedulerIsolatedTest extends RxJavaTest implements Runnable {

    volatile int calls;

    @Override
    public void run() {
        calls++;
    }

    long memoryUsage() {
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    @Test
    public void noleak() throws Exception {
        var scheduler = Schedulers.cached().share();
        try {
            Worker worker = scheduler.createWorker();

            worker.schedule(Functions.EMPTY_RUNNABLE);

            System.gc();
            Thread.sleep(500);

            long before = memoryUsage();
            System.out.printf("Start: %.1f%n", before / 1024.0 / 1024.0);

            for (int i = 0; i < 500 * 1000; i++) {
                worker.schedule(Functions.EMPTY_RUNNABLE, 1, TimeUnit.DAYS);
            }

            long middle = memoryUsage();

            System.out.printf("Middle: %.1f -> %.1f%n", before / 1024.0 / 1024.0, middle / 1024.0 / 1024.0);

            worker.dispose();

            System.gc();

            Thread.sleep(100);

            int wait = 400;

            long after = memoryUsage();

            while (wait-- > 0) {
                System.out.printf("Usage: %.1f -> %.1f -> %.1f%n", before / 1024.0 / 1024.0, middle / 1024.0 / 1024.0, after / 1024.0 / 1024.0);

                if (middle > after * 2) {
                    return;
                }

                Thread.sleep(100);

                System.gc();

                Thread.sleep(100);

                after = memoryUsage();
            }

            fail(String.format("Looks like there is a memory leak: %.1f -> %.1f -> %.1f", before / 1024.0 / 1024.0, middle / 1024.0 / 1024.0, after / 1024.0 / 1024.0));

        } finally {
            scheduler.shutdown();
        }
    }

    @Test
    public void disposeSetFutureRace() {
        for (int i = 0; i < 1000; i++) {
            var sa = new SharedAction(this, new CompositeDisposable());
            final Disposable d = Disposable.empty();

            Runnable r1 = () -> sa.setFuture(d);

            Runnable r2 = sa::dispose;

            TestHelper.race(r1, r2, Schedulers.single());

            assertTrue(d.isDisposed(), "Future not disposed");
        }
    }

    @Test
    public void runSetFutureRace() {
        for (int i = 0; i < 1000; i++) {
            var sa = new SharedAction(this, new CompositeDisposable());
            final Disposable d = Disposable.empty();

            Runnable r1 = () -> sa.setFuture(d);

            Runnable r2 = sa::run;

            TestHelper.race(r1, r2, Schedulers.single());

            assertFalse(d.isDisposed(), "Future disposed");
            assertEquals(i + 1, calls);
        }
    }
}
