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

package io.reactivex.rxjava4.internal.operators.mixed;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.functions.Functions;
import io.reactivex.rxjava4.processors.PublishProcessor;
import io.reactivex.rxjava4.subjects.MaybeSubject;
import io.reactivex.rxjava4.subscribers.TestSubscriber;
import io.reactivex.rxjava4.testsupport.TestHelper;

public class MaybeFlatMapPublisherTest extends RxJavaTest {

    @Test
    public void cancelMain() {
        MaybeSubject<Integer> ms = MaybeSubject.create();
        PublishProcessor<Integer> pp = PublishProcessor.create();

        TestSubscriber<Integer> ts = ms.flatMapPublisher(Functions.justFunction(pp))
                .test();

        assertTrue(ms.hasObservers());
        assertFalse(pp.hasSubscribers());

        ts.cancel();

        assertFalse(ms.hasObservers());
        assertFalse(pp.hasSubscribers());
    }

    @Test
    public void cancelOther() {
        MaybeSubject<Integer> ms = MaybeSubject.create();
        PublishProcessor<Integer> pp = PublishProcessor.create();

        TestSubscriber<Integer> ts = ms.flatMapPublisher(Functions.justFunction(pp))
                .test();

        assertTrue(ms.hasObservers());
        assertFalse(pp.hasSubscribers());

        ms.onSuccess(1);

        assertFalse(ms.hasObservers());
        assertTrue(pp.hasSubscribers());

        ts.cancel();

        assertFalse(ms.hasObservers());
        assertFalse(pp.hasSubscribers());
    }

    @Test
    public void mapperCrash() {
        Maybe.just(1).flatMapPublisher(_ -> {
            throw new TestException();
        })
        .test()
        .assertFailure(TestException.class);
    }

    @Test
    public void doubleOnSubscribe() {
        TestHelper.checkDoubleOnSubscribeMaybeToFlowable(m -> m.flatMapPublisher(Functions.justFunction(Flowable.never())));
    }

    @Test
    public void successDuringCancelDoesNotSubscribeInner() {
        // the upstream signals onSuccess while it is being disposed by the cancel
        Maybe<Integer> source = Maybe.unsafeCreate(observer -> observer.onSubscribe(Disposable.fromAction(() -> observer.onSuccess(1))));

        TestSubscriber<Integer> ts = source
        .flatMapPublisher(_ -> Flowable.<Integer>error(new TestException()))
        .test();

        ts.cancel();

        ts.assertEmpty();
    }
}
