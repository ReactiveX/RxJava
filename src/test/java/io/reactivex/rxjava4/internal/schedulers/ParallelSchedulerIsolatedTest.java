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

import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.Scheduler.Worker;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.internal.functions.Functions;
import io.reactivex.rxjava4.internal.schedulers.ParallelScheduler.TrackingParallelWorker.TrackedAction;
import io.reactivex.rxjava4.schedulers.Schedulers;
import io.reactivex.rxjava4.testsupport.TestHelper;

@Isolated
public class ParallelSchedulerIsolatedTest extends RxJavaTest implements Runnable {

    final AtomicInteger calls = new AtomicInteger();

    @Override
    public void run() {
        calls.getAndIncrement();
    }

    @Test
    public void startRace() {
        for (int i = 0; i < 1000; i++) {
            final Scheduler s = new ParallelScheduler(2, true, ParallelScheduler.DEFAULT_FACTORY);
            s.shutdown();

            Runnable r = s::start;

            TestHelper.race(r, r, Schedulers.single());
        }
    }

    @Test
    public void setFutureRace() {
        final Scheduler s = new ParallelScheduler(2, true, ParallelScheduler.DEFAULT_FACTORY);
        try {
            for (int i = 0; i < 1000; i++) {
                final Worker w = s.createWorker();

                Runnable r1 = () -> w.schedule(this);

                Runnable r2 = w::dispose;
                TestHelper.race(r1, r2, Schedulers.single());
            }
        } finally {
            s.shutdown();
        }
    }

    @Test
    public void setFutureRace2() {
        final Scheduler s = new ParallelScheduler(2, true, ParallelScheduler.DEFAULT_FACTORY);
        try {
            for (int i = 0; i < 1000; i++) {
                final CompositeDisposable cd = new CompositeDisposable();
                var tt = new TrackedAction(this, cd);
                final FutureTask<Object> ft = new FutureTask<>(Functions.EMPTY_RUNNABLE, null);

                Runnable r1 = () -> tt.setFuture(ft);

                Runnable r2 = () -> tt.future.set(TrackedAction.FINISHED);
                TestHelper.race(r1, r2, Schedulers.single());
            }
        } finally {
            s.shutdown();
        }
    }

    @Test
    public void setFutureRace3() {
        final Scheduler s = new ParallelScheduler(2, true, ParallelScheduler.DEFAULT_FACTORY);
        try {
            for (int i = 0; i < 1000; i++) {
                final CompositeDisposable cd = new CompositeDisposable();

                var tt = new TrackedAction(this, cd);
                final FutureTask<Object> ft = new FutureTask<>(Functions.EMPTY_RUNNABLE, null);

                Runnable r1 = () -> tt.setFuture(ft);

                Runnable r2 = () -> tt.future.set(TrackedAction.DISPOSED);
                TestHelper.race(r1, r2, Schedulers.single());
            }
        } finally {
            s.shutdown();
        }
    }
}
