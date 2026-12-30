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

package io.reactivex.rxjava4.internal.operators.completable;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.observers.TestObserver;
import io.reactivex.rxjava4.testsupport.TestHelper;

public class CompletableAndThenTest extends RxJavaTest {
    @Test
    public void andThenMaybeCompleteValue() {
        Completable.complete()
            .andThen(Maybe.just(1))
            .test()
            .assertResult(1);
    }

    @Test
    public void andThenMaybeCompleteError() {
        Completable.complete()
            .andThen(Maybe.error(new RuntimeException("test")))
            .to(TestHelper.testConsumer())
            .assertNotComplete()
            .assertNoValues()
            .assertError(RuntimeException.class)
            .assertErrorMessage("test");
    }

    @Test
    public void andThenMaybeCompleteEmpty() {
        Completable.complete()
            .andThen(Maybe.empty())
            .test()
            .assertNoValues()
            .assertNoErrors()
            .assertComplete();
    }

    @Test
    public void andThenMaybeError() {
        Completable.error(new RuntimeException("bla"))
            .andThen(Maybe.empty())
            .to(TestHelper.testConsumer())
            .assertNotComplete()
            .assertNoValues()
            .assertError(RuntimeException.class)
            .assertErrorMessage("bla");
    }

    @Test
    public void andThenMaybeDisposeDuringTheCompletionDoesNotSubscribe() {
        AtomicBoolean nextSubscribed = new AtomicBoolean();

        Completable source = Completable.unsafeCreate(o -> o.onSubscribe(Disposable.fromAction(() -> o.onComplete())));

        MaybeSource<Integer> next = o -> {
            nextSubscribed.set(true);
            o.onSubscribe(Disposable.empty());
            o.onSuccess(1);
        };

        TestObserver<Integer> to = source.andThen(next).test();

        to.dispose();

        assertFalse(nextSubscribed.get(), "The other source should not have been subscribed");
        to.assertEmpty();
    }

    @Test
    public void andThenSingleDisposeDuringTheCompletionDoesNotSubscribe() {
        AtomicBoolean nextSubscribed = new AtomicBoolean();

        Completable source = Completable.unsafeCreate(o -> o.onSubscribe(Disposable.fromAction(() -> o.onComplete())));

        SingleSource<Integer> next = o -> {
            nextSubscribed.set(true);
            o.onSubscribe(Disposable.empty());
            o.onSuccess(1);
        };

        TestObserver<Integer> to = source.andThen(next).test();

        to.dispose();

        assertFalse(nextSubscribed.get(), "The other source should not have been subscribed");
        to.assertEmpty();
    }
}
