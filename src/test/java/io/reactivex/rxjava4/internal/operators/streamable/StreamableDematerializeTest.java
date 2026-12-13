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

import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Notification;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableDematerializeTest extends StreamableBaseTest {

    @Test
    public void normal() {
        Streamable.<Notification<Integer>>just(Notification.createOnNext(1), Notification.createOnNext(2), Notification.createOnComplete())
        .dematerialize(n -> n)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);
    }

    @Test
    public void empty() {
        Streamable.<Notification<Integer>>empty()
        .dematerialize(n -> n)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void completesWithTheUpstream() {
        Streamable.<Notification<Integer>>just(Notification.createOnNext(1), Notification.createOnNext(2))
        .dematerialize(n -> n)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);
    }

    @Test
    public void errorNotification() {
        Streamable.<Notification<Integer>>just(Notification.createOnNext(1), Notification.createOnError(new TestException()))
        .dematerialize(n -> n)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void directErrorNotification() {
        Streamable.<Notification<Integer>>just(Notification.createOnError(new TestException()))
        .dematerialize(n -> n)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void upstreamFailure() {
        Streamable.<Notification<Integer>>error(new TestException())
        .dematerialize(n -> n)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void selectorMapsToItemsAndCompletion() {
        Streamable.range(1, 3)
        .dematerialize(v -> v < 3 ? Notification.createOnNext(v) : Notification.createOnComplete())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);
    }

    @Test
    public void selectorMapsToError() {
        Streamable.range(1, 3)
        .dematerialize(v -> v < 2 ? Notification.createOnNext(v) : Notification.createOnError(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void itemsAfterTheTerminalNotificationAreNotPulled() {
        Streamable.<Notification<Integer>>just(Notification.createOnNext(1), Notification.createOnComplete(), Notification.createOnNext(2))
        .dematerialize(n -> n)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void selectorCrash() {
        Streamable.just(1)
        .dematerialize(_ -> {
            throw new TestException("crash");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void selectorReturnsNull() {
        Streamable.just(1)
        .dematerialize(_ -> (Notification<Integer>)null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void asyncItem() {
        Streamable.timer(10, TimeUnit.MILLISECONDS)
        .dematerialize(v -> Notification.createOnNext(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(0L);
    }

    @Test
    public void earlyStop() {
        Streamable.<Notification<Integer>>just(Notification.createOnNext(1), Notification.createOnNext(2), Notification.createOnComplete())
        .dematerialize(n -> n)
        .take(1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void resubscribe() {
        var source = Streamable.<Notification<Integer>>just(Notification.createOnNext(1), Notification.createOnComplete()).dematerialize(n -> n);

        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1);
        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1);
    }

    @Test
    public void completesAfterTheTerminalNotification() {
        var str = Streamable.<Notification<Integer>>just(Notification.createOnNext(1), Notification.createOnComplete())
                .dematerialize(n -> n)
                .stream(new CompositeDisposable());

        assertTrue(str.awaitNext());
        assertEquals(1, (int)str.current());
        assertFalse(str.awaitNext());
        assertFalse(str.awaitNext());
        str.awaitFinish();
    }

    @Test
    public void pullsNoFurtherAfterTheTerminalNotification() {
        var str = Streamable.<Notification<Integer>>just(
                Notification.createOnNext(1), Notification.createOnComplete(), Notification.createOnNext(2))
                .dematerialize(n -> n)
                .stream(new CompositeDisposable());

        assertTrue(str.awaitNext());
        assertEquals(1, (int)str.current());
        assertFalse(str.awaitNext());
        assertFalse(str.awaitNext());
        str.awaitFinish();
    }

    @Test
    public void completesAfterTheErrorNotification() {
        var str = Streamable.<Notification<Integer>>just(Notification.createOnError(new TestException()), Notification.createOnNext(1))
                .dematerialize(n -> n)
                .stream(new CompositeDisposable());

        assertThrows(CompletionException.class, str::awaitNext);
        assertFalse(str.awaitNext());
        str.awaitFinish();
    }

    @Test
    public void nullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).dematerialize(null));
    }
}
