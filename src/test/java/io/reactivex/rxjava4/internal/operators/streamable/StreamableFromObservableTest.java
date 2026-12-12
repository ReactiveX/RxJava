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

package io.reactivex.rxjava4.internal.operators.streamable;

import static org.junit.jupiter.api.Assertions.*;

import io.reactivex.rxjava4.exceptions.MissingBackpressureException;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Observable;
import io.reactivex.rxjava4.core.BackpressureStrategy;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableFromObservableTest {

    @Test
    public void bufferStrategyRelaysAllItems() {
        Streamable.fromObservable(Observable.range(1, 5), BackpressureStrategy.BUFFER)
        .test()
        .awaitDone(5, java.util.concurrent.TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void latestStrategyRelaysLatestItem() {
        Streamable.fromObservable(Observable.range(1, 5), BackpressureStrategy.LATEST)
        .test()
        .awaitDone(5, java.util.concurrent.TimeUnit.SECONDS)
        .assertResult(5);
    }

    @Test
    public void dropStrategyDropsUnrequestedItems() {
        Streamable.fromObservable(Observable.range(1, 5), BackpressureStrategy.DROP)
        .test()
        .awaitDone(5, java.util.concurrent.TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void errorStrategyFailsOnOverflow() {
        Streamable.fromObservable(Observable.range(1, 5), BackpressureStrategy.ERROR)
        .test()
        .awaitDone(5, java.util.concurrent.TimeUnit.SECONDS)
        .assertFailure(MissingBackpressureException.class);
    }

    @Test
    public void errorFromObservablePropagates() {
        Streamable.fromObservable(Observable.error(new TestException("observable")), BackpressureStrategy.BUFFER)
        .test()
        .awaitDone(5, java.util.concurrent.TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void emptyObservableCompletes() {
        Streamable.fromObservable(Observable.empty(), BackpressureStrategy.BUFFER)
        .test()
        .awaitDone(5, java.util.concurrent.TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void nullObservable() {
        assertThrows(NullPointerException.class, () -> Streamable.fromObservable(null, BackpressureStrategy.BUFFER));
    }

    @Test
    public void nullStrategy() {
        assertThrows(NullPointerException.class, () -> Streamable.fromObservable(Observable.range(1, 2), null));
    }
}
