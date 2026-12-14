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

package io.reactivex.rxjava4.processors;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.RxJavaTest;
import io.reactivex.rxjava4.internal.subscriptions.BooleanSubscription;
import io.reactivex.rxjava4.schedulers.*;
import io.reactivex.rxjava4.subscribers.*;
import io.reactivex.rxjava4.testsupport.*;

@Isolated
public class ReplayProcessorIsolatedTest extends RxJavaTest {

    @Test
    public void subscribeCancelRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            final TestSubscriber<Integer> ts = new TestSubscriber<>();

            final ReplayProcessor<Integer> rp = ReplayProcessor.create();

            Runnable r1 = () -> rp.subscribe(ts);

            Runnable r2 = ts::cancel;

            TestHelper.race(r1, r2);
        }
    }

    @Test
    public void subscribeRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            final ReplayProcessor<Integer> rp = ReplayProcessor.create();

            Runnable r1 = rp::test;

            TestHelper.race(r1, r1);
        }
    }

    @Test
    public void cancelRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {

            final ReplayProcessor<Integer> rp = ReplayProcessor.create();
            final TestSubscriber<Integer> ts1 = rp.test();
            final TestSubscriber<Integer> ts2 = rp.test();

            Runnable r1 = ts1::cancel;

            Runnable r2 = ts2::cancel;

            TestHelper.race(r1, r2);

            assertFalse(rp.hasSubscribers());
        }
    }

    @Test
    public void replayRequestRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {

            final ReplayProcessor<Integer> rp = ReplayProcessor.createWithTimeAndSize(1, TimeUnit.DAYS, Schedulers.single(), 2);
            final TestSubscriber<Integer> ts = rp.test(0L);

            Runnable r1 = () -> ts.request(1);

            Runnable r2 = () -> rp.onNext(1);

            TestHelper.race(r1, r2);
        }
    }

    @Test
    public void unboundedRequestCompleteRace() {
        for (int i = 0; i < TestHelper.RACE_LONG_LOOPS; i++) {
            final ReplayProcessor<Integer> source = ReplayProcessor.create();

            final TestSubscriber<Integer> ts = source.test(0);

            Runnable r1 = source::onComplete;

            Runnable r2 = () -> ts.request(1);

            TestHelper.race(r1, r2);

            ts.assertResult();
        }
    }

    @Test
    public void sizeRequestCompleteRace() {
        for (int i = 0; i < TestHelper.RACE_LONG_LOOPS; i++) {
            final ReplayProcessor<Integer> source = ReplayProcessor.createWithSize(10);

            final TestSubscriber<Integer> ts = source.test(0);

            Runnable r1 = source::onComplete;

            Runnable r2 = () -> ts.request(1);

            TestHelper.race(r1, r2);

            ts.assertResult();
        }
    }

    @Test
    public void timedRequestCompleteRace() {
        for (int i = 0; i < TestHelper.RACE_LONG_LOOPS; i++) {
            final ReplayProcessor<Integer> source = ReplayProcessor.createWithTime(2, TimeUnit.HOURS, Schedulers.single());

            final TestSubscriber<Integer> ts = source.test(0);

            Runnable r1 = source::onComplete;

            Runnable r2 = () -> ts.request(1);

            TestHelper.race(r1, r2);

            ts.assertResult();
        }
    }

    @Test
    public void timeAndSizeRequestCompleteRace() {
        for (int i = 0; i < TestHelper.RACE_LONG_LOOPS; i++) {
            final ReplayProcessor<Integer> source = ReplayProcessor.createWithTimeAndSize(2, TimeUnit.HOURS, Schedulers.single(), 100);

            final TestSubscriber<Integer> ts = source.test(0);

            Runnable r1 = source::onComplete;

            Runnable r2 = () -> ts.request(1);

            TestHelper.race(r1, r2);

            ts.assertResult();
        }
    }

    @Test
    public void terminationSubscriptionRaceUnbounded() throws Throwable {
        for (int i = 1; i <= 10000; i++) {
            ReplayProcessor<String> source = ReplayProcessor.create();
            PublishProcessor<String> sink = PublishProcessor.create();
            TestSubscriber<String> subscriber = sink.test();
            TestHelper.race(() -> {
                // issue signals to the source in adherence to the reactive streams specification
                source.onSubscribe(new BooleanSubscription());
                source.onNext("hello");
                source.onNext("world");
                source.onComplete();
            }, () -> {
                // connect the source to the sink in parallel with the signals issued to the source
                // note the cast() operator, which is here to detect non-String escapees
                source.cast(String.class).subscribe(sink);
            });
            subscriber.await().assertValues("hello", "world").assertComplete();
        }
    }

    @Test
    public void terminationSubscriptionRaceSizeBound() throws Throwable {
        for (int i = 1; i <= 10000; i++) {
            ReplayProcessor<String> source = ReplayProcessor.createWithSize(20);
            PublishProcessor<String> sink = PublishProcessor.create();
            TestSubscriber<String> subscriber = sink.test();
            TestHelper.race(() -> {
                // issue signals to the source in adherence to the reactive streams specification
                source.onSubscribe(new BooleanSubscription());
                source.onNext("hello");
                source.onNext("world");
                source.onComplete();
            }, () -> {
                // connect the source to the sink in parallel with the signals issued to the source
                // note the cast() operator, which is here to detect non-String escapees
                source.cast(String.class).subscribe(sink);
            });
            subscriber.await().assertValues("hello", "world").assertComplete();
        }
    }

    @Test
    public void terminationSubscriptionRaceTimeBound() throws Throwable {
        for (int i = 1; i <= 10000; i++) {
            ReplayProcessor<String> source = ReplayProcessor.createWithTime(20, TimeUnit.MINUTES, Schedulers.computation());
            PublishProcessor<String> sink = PublishProcessor.create();
            TestSubscriber<String> subscriber = sink.test();
            TestHelper.race(() -> {
                // issue signals to the source in adherence to the reactive streams specification
                source.onSubscribe(new BooleanSubscription());
                source.onNext("hello");
                source.onNext("world");
                source.onComplete();
            }, () -> {
                // connect the source to the sink in parallel with the signals issued to the source
                // note the cast() operator, which is here to detect non-String escapees
                source.cast(String.class).subscribe(sink);
            });
            subscriber.await().assertValues("hello", "world").assertComplete();
        }
    }
}
