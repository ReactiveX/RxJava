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

package io.reactivex.rxjava4.subjects;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.observers.*;
import io.reactivex.rxjava4.schedulers.Schedulers;
import io.reactivex.rxjava4.testsupport.*;

@Isolated
public class ReplaySubjectIsolatedTest extends RxJavaTest {

    @Test
    public void subscribeCancelRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            final TestObserver<Integer> to = new TestObserver<>();

            final ReplaySubject<Integer> rp = ReplaySubject.create();

            Runnable r1 = () -> rp.subscribe(to);

            Runnable r2 = to::dispose;

            TestHelper.race(r1, r2);
        }
    }

    @Test
    public void subscribeRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            final ReplaySubject<Integer> rp = ReplaySubject.create();

            Runnable r1 = rp::test;

            TestHelper.race(r1, r1);
        }
    }

    @Test
    public void cancelRace() {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {

            final ReplaySubject<Integer> rp = ReplaySubject.create();
            final TestObserver<Integer> to1 = rp.test();
            final TestObserver<Integer> to2 = rp.test();

            Runnable r1 = to1::dispose;

            Runnable r2 = to2::dispose;

            TestHelper.race(r1, r2);

            assertFalse(rp.hasObservers());
        }
    }

    @Test
    public void terminationSubscriptionRaceUnbounded() throws Throwable {
        for (int i = 1; i <= 10000; i++) {
            Subject<String> source = ReplaySubject.create();
            Subject<String> sink = PublishSubject.create();
            TestObserver<String> observer = sink.test();
            TestHelper.race(() -> {
                // issue signals to the source in adherence to the reactive streams specification
                source.onSubscribe(Disposable.empty());
                source.onNext("hello");
                source.onNext("world");
                source.onComplete();
            }, () -> {
                // connect the source to the sink in parallel with the signals issued to the source
                // note the cast() operator, which is here to detect non-String escapees
                source.cast(String.class).subscribe(sink);
            });
            observer.await().assertValues("hello", "world").assertComplete();
        }
    }

    @Test
    public void terminationSubscriptionRaceSizeBound() throws Throwable {
        for (int i = 1; i <= 10000; i++) {
            Subject<String> source = ReplaySubject.createWithSize(20);
            Subject<String> sink = PublishSubject.create();
            TestObserver<String> observer = sink.test();
            TestHelper.race(() -> {
                // issue signals to the source in adherence to the reactive streams specification
                source.onSubscribe(Disposable.empty());
                source.onNext("hello");
                source.onNext("world");
                source.onComplete();
            }, () -> {
                // connect the source to the sink in parallel with the signals issued to the source
                // note the cast() operator, which is here to detect non-String escapees
                source.cast(String.class).subscribe(sink);
            });
            observer.await().assertValues("hello", "world").assertComplete();
        }
    }

    @Test
    public void terminationSubscriptionRaceTimeBound() throws Throwable {
        for (int i = 1; i <= 10000; i++) {
            Subject<String> source = ReplaySubject.createWithTime(20, TimeUnit.MINUTES, Schedulers.computation());
            Subject<String> sink = PublishSubject.create();
            TestObserver<String> observer = sink.test();
            TestHelper.race(() -> {
                // issue signals to the source in adherence to the reactive streams specification
                source.onSubscribe(Disposable.empty());
                source.onNext("hello");
                source.onNext("world");
                source.onComplete();
            }, () -> {
                // connect the source to the sink in parallel with the signals issued to the source
                // note the cast() operator, which is here to detect non-String escapees
                source.cast(String.class).subscribe(sink);
            });
            observer.await().assertValues("hello", "world").assertComplete();
        }
    }
}
