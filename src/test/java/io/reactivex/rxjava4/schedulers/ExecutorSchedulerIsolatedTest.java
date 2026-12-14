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

package io.reactivex.rxjava4.schedulers;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.Scheduler.Worker;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.internal.disposables.SequentialDisposable;
import io.reactivex.rxjava4.testsupport.TestHelper;

@Isolated
public class ExecutorSchedulerIsolatedTest extends RxJavaTest {

    @Test
    public void interruptibleRunnableRunDisposeRace() {
        ExecutorService exec = Executors.newSingleThreadExecutor();
        try {
            Scheduler s = Schedulers.from(exec::execute, true);
            for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
                SequentialDisposable sd = new SequentialDisposable();

                TestHelper.race(
                        () -> sd.update(s.scheduleDirect(() -> { })),
                        sd::dispose
                );
            }
        } finally {
            exec.shutdown();
        }
    }

    @Test
    public void interruptibleRunnableRunDispose() {
        try {
            for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
                AtomicReference<Runnable> runRef = new AtomicReference<>();
                Scheduler s = Schedulers.from(runRef::set, true);

                Disposable d = s.scheduleDirect(() -> { });
                TestHelper.race(
                        () -> runRef.get().run(),
                        d::dispose
                );
            }
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    public void disposeRace() {
        ExecutorService exec = Executors.newSingleThreadExecutor();
        final Scheduler s = Schedulers.from(exec);
        try {
            for (int i = 0; i < 500; i++) {
                final Worker w = s.createWorker();

                final AtomicInteger c = new AtomicInteger(2);

                w.schedule(() -> {
                    c.decrementAndGet();
                    while (c.get() != 0) { }
                });

                c.decrementAndGet();
                while (c.get() != 0) { }
                w.dispose();
            }
        } finally {
            exec.shutdownNow();
        }
    }
}
