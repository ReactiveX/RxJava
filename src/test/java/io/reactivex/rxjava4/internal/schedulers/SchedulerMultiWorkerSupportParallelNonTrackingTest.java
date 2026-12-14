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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.*;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.Scheduler.Worker;
import io.reactivex.rxjava4.core.config.ParallelSchedulerConfig;
import io.reactivex.rxjava4.schedulers.Schedulers;

@Isolated
public class SchedulerMultiWorkerSupportParallelNonTrackingTest extends RxJavaTest {

    final int max = 2;

    Scheduler scheduler;

    @BeforeEach
    public void before() {
        scheduler = Schedulers.createParallel(new ParallelSchedulerConfig(2, false));
    }

    @AfterEach
    public void after() {
        scheduler.shutdown();
    }

    @Test
    public void moreThanMaxWorkers() {
        final List<Worker> list = new ArrayList<>();

        SchedulerMultiWorkerSupport mws = (SchedulerMultiWorkerSupport)scheduler;

        mws.createWorkers(max * 2, (_, w) -> list.add(w));

        assertEquals(max * 2, list.size());
    }

    @Test
    public void getShutdownWorkers() {
        final List<Worker> list = new ArrayList<>();

        scheduler.shutdown();
        SchedulerMultiWorkerSupport mws = (SchedulerMultiWorkerSupport)scheduler;

        mws.createWorkers(max * 2, (_, w) -> list.add(w));

        assertEquals(max * 2, list.size());

        for (Worker w : list) {
            assertEquals(ParallelScheduler.SHUTDOWN_NON_TRACKING_WORKER, w);
        }
    }
}
