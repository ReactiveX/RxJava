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

import java.util.*;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Notification;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.subscriptions.EmptySubscription;
import io.reactivex.rxjava4.subscribers.TestSubscriber;

public class StreamableDoOnEachTest extends StreamableBaseTest {

    @Test
    public void doOnEachAllNotifications() {
        var notifications = new ArrayList<Notification<Integer>>();

        Streamable.range(1, 3)
                .doOnEach(notifications::add)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1, 2, 3);

        assertEquals(4, notifications.size());
        assertEquals(1, notifications.get(0).getValue());
        assertEquals(2, notifications.get(1).getValue());
        assertEquals(3, notifications.get(2).getValue());
        assertTrue(notifications.get(0).isOnNext());
        assertTrue(notifications.get(3).isOnComplete());
        assertFalse(notifications.get(3).isOnNext());
        assertFalse(notifications.get(3).isOnError());
    }

    @Test
    public void doOnEachErrorNotification() {
        var notifications = new ArrayList<Notification<Integer>>();
        var te = new TestException();

        Streamable.range(1, 2)
                .concatWith(Streamable.<Integer>error(te))
                .doOnEach(notifications::add)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class, 1, 2);

        assertEquals(3, notifications.size());
        assertTrue(notifications.get(2).isOnError());
        assertSame(te, notifications.get(2).getError().getCause(), "doOnEach error cause differs");
        assertFalse(notifications.get(2).isOnNext());
    }

    @Test
    public void doOnEachDirectError() {
        var notifications = new ArrayList<Notification<Integer>>();
        var te = new TestException();

        Streamable.<Integer>error(te)
                .doOnEach(notifications::add)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);

        assertEquals(1, notifications.size());
        assertTrue(notifications.get(0).isOnError());
        assertSame(te, notifications.get(0).getError(), "doOnEach differs from TestSubscriber.onError?");
    }

    @Test
    public void doOnEachEmpty() {
        var notifications = new ArrayList<Notification<Integer>>();

        Streamable.<Integer>empty()
                .doOnEach(notifications::add)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();

        assertEquals(1, notifications.size());
        assertTrue(notifications.get(0).isOnComplete());
    }

    @Test
    public void doOnEachConsumerCrash() {
        Streamable.range(1, 3)
                .doOnEach(_ -> {
                    throw new TestException("crash");
                })
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void doOnEachNullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).doOnEach((io.reactivex.rxjava4.functions.Consumer<Notification<Integer>>)null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).doOnEach((java.util.concurrent.Flow.Subscriber<Integer>)null));
    }

    @Test
    public void doOnEachSubscriberEvents() {
        var callback = new TestSubscriber<Integer>();
        callback.onSubscribe(EmptySubscription.INSTANCE);

        Streamable.range(1, 3)
                .doOnEach(callback)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1, 2, 3);

        callback.assertValueCount(3);
        callback.assertComplete();
    }

    @Test
    public void doOnEachSubscriberEmpty() {
        var callback = new TestSubscriber<Integer>();
        callback.onSubscribe(EmptySubscription.INSTANCE);

        Streamable.<Integer>empty()
                .doOnEach(callback)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();

        callback.assertValueCount(0);
        callback.assertComplete();
    }

    @Test
    public void doOnEachSubscriberDirectError() {
        var te = new TestException();
        var callback = new TestSubscriber<Integer>();
        callback.onSubscribe(EmptySubscription.INSTANCE);

        Streamable.<Integer>error(te)
                .doOnEach(callback)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);

        assertEquals(1, callback.errors().size());
        assertSame(te, callback.errors().get(0), "doOnEach differs from TestSubscriber.onError?");
    }

    @Test
    public void doOnEachSubscriberErrorAfterItems() {
        var te = new TestException();
        var callback = new TestSubscriber<Integer>();
        callback.onSubscribe(EmptySubscription.INSTANCE);

        Streamable.range(1, 2)
                .concatWith(Streamable.<Integer>error(te))
                .doOnEach(callback)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class, 1, 2);

        callback.assertValueCount(2);
        assertEquals(1, callback.errors().size());
        assertSame(te, callback.errors().get(0).getCause(), "doOnEach error cause differs");
    }
}
