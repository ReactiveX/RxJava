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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.RxJavaTest;
import io.reactivex.rxjava4.processors.*;
import io.reactivex.rxjava4.schedulers.TestScheduler;
import io.reactivex.rxjava4.subscribers.TestSubscriber;
import io.reactivex.rxjava4.testsupport.TestHelper;

@Isolated
public class FlowableBufferIsolatedTest extends RxJavaTest {

    @Test
    public void boundaryCloseCompleteRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            BehaviorProcessor<Integer> bp = BehaviorProcessor.createDefault(1);
            PublishProcessor<Integer> pp = PublishProcessor.create();

            TestSubscriber<List<Integer>> ts = bp
                    .buffer(BehaviorProcessor.createDefault(0), _ -> pp)
                    .test();

            TestHelper.race(
                    bp::onComplete,
                    pp::onComplete
            );

            ts.assertResult(List.of(1));
        }
    }

    @Test
    public void withTimeAndSizeCapacityRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            final TestScheduler scheduler = new TestScheduler();

            final PublishProcessor<Object> pp = PublishProcessor.create();

            TestSubscriber<List<Object>> ts = pp.buffer(1, TimeUnit.SECONDS, scheduler, 5).test();

            pp.onNext(1);
            pp.onNext(2);
            pp.onNext(3);
            pp.onNext(4);

            Runnable r1 = () -> pp.onNext(5);

            Runnable r2 = () -> scheduler.advanceTimeBy(1, TimeUnit.SECONDS);

            TestHelper.race(r1, r2);

            pp.onComplete();

            int items = 0;
            for (List<Object> o : ts.values()) {
                items += o.size();
            }

            assertEquals(5, items, "Round: " + i);
        }
    }

    @Test
    public void boundaryTriggerConcurrentWithCompleteDoesNotLoseTheBoundaryBuffer() {
        // A completion that wins the monitor between the boundary trigger's
        // buffer handover and its emission used to drain and complete before
        // the trigger's buffer was ever offered, silently dropping its item.
        for (int iteration = 1; iteration <= 48000; iteration++) {
            PublishProcessor<Integer> source = PublishProcessor.create();
            PublishProcessor<Integer> boundary = PublishProcessor.create();

            TestSubscriber<List<Integer>> ts = source.buffer(boundary).test();

            source.onNext(1);

            TestHelper.race(() -> boundary.onNext(2), source::onComplete);

            ts.awaitDone(5, TimeUnit.SECONDS).assertComplete().assertNoErrors();

            int items = 0;
            for (List<Integer> buffer : ts.values()) {
                items += buffer.size();
            }
            assertEquals(1, items, "iteration " + iteration + ": values " + ts.values());
        }
    }

    @Test
    public void timedBoundedTimerConcurrentWithComplete() {
        // Regression test for #8689: the timer taking a buffer concurrently
        // with upstream completion must not lose that buffer.
        for (int iteration = 1; iteration <= 20000; iteration++) {
            TestScheduler scheduler = new TestScheduler();
            PublishProcessor<Integer> source = PublishProcessor.create();

            TestSubscriber<List<Integer>> ts = source.buffer(1, TimeUnit.SECONDS, scheduler, 256).test();

            for (int i = 0; i < 100; i++) {
                source.onNext(i);
            }

            TestHelper.race(() -> scheduler.advanceTimeBy(1, TimeUnit.SECONDS), source::onComplete);

            ts.awaitDone(5, TimeUnit.SECONDS).assertComplete().assertNoErrors();

            int items = 0;
            for (List<Integer> buffer : ts.values()) {
                items += buffer.size();
            }
            assertEquals(100, items, "iteration " + iteration);
        }
    }
}
