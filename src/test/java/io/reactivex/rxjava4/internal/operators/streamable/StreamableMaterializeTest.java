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
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Notification;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

public class StreamableMaterializeTest extends StreamableBaseTest {

    @Test
    public void normal() {
        Streamable.range(1, 3)
        .materialize()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(
                Notification.createOnNext(1),
                Notification.createOnNext(2),
                Notification.createOnNext(3),
                Notification.createOnComplete());
    }

    @Test
    public void empty() {
        Streamable.<Integer>empty()
        .materialize()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(Notification.createOnComplete());
    }

    @Test
    public void error() {
        var te = new TestException();

        Streamable.<Integer>error(te)
        .materialize()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(Notification.createOnError(te));
    }

    @Test
    public void errorAfterItems() {
        var te = new TestException();
        var notifications = new ArrayList<Notification<Integer>>();

        Streamable.just(1, 2)
        .concatWith(Streamable.<Integer>error(te))
        .materialize()
        .forEach(notifications::add)
        .await();

        assertEquals(3, notifications.size(), "notification count: " + notifications);
        assertEquals(Notification.createOnNext(1), notifications.get(0));
        assertEquals(Notification.createOnNext(2), notifications.get(1));
        assertTrue(notifications.get(2).isOnError());
        assertFalse(notifications.get(2).isOnNext());
        assertSame(te, ExceptionHelper.unwrap(notifications.get(2).getError()), "the error of the notification differs");
    }

    @Test
    public void asyncItem() {
        Streamable.timer(10, TimeUnit.MILLISECONDS)
        .materialize()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(Notification.createOnNext(0L), Notification.createOnComplete());
    }

    @Test
    public void completesAfterTheTerminalNotification() {
        var str = Streamable.range(1, 2)
                .materialize()
                .stream(new CompositeDisposable());

        assertTrue(str.awaitNext());
        assertEquals(Notification.createOnNext(1), str.current());
        assertTrue(str.awaitNext());
        assertEquals(Notification.createOnNext(2), str.current());
        assertTrue(str.awaitNext());
        assertEquals(Notification.createOnComplete(), str.current());
        assertFalse(str.awaitNext());
        assertFalse(str.awaitNext());
        str.awaitFinish();
    }

    @Test
    public void pullsNoFurtherAfterTheTerminalNotification() {
        final class CountingStreamer implements Streamer<Integer> {

            int nextCalls;

            @Override
            public @NonNull CompletionStage<Boolean> next() {
                nextCalls++;
                return nextCalls == 1 ? NEXT_TRUE : NEXT_FALSE;
            }

            @Override
            public @NonNull Integer current() {
                return 1;
            }

            @Override
            public @NonNull CompletionStage<Void> finish() {
                return FINISHED;
            }
        }

        var source = new CountingStreamer();
        Streamable<Integer> origin = _ -> source;
        var str = origin
                .materialize()
                .stream(new CompositeDisposable());

        assertTrue(str.awaitNext());
        assertEquals(Notification.createOnNext(1), str.current());
        assertTrue(str.awaitNext());
        assertEquals(Notification.createOnComplete(), str.current());
        assertFalse(str.awaitNext());
        assertFalse(str.awaitNext());
        str.awaitFinish();

        assertEquals(2, source.nextCalls, "the upstream was pulled after its terminal signal");
    }

    @Test
    public void earlyStop() {
        Streamable.range(1, 5)
        .materialize()
        .take(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(Notification.createOnNext(1), Notification.createOnNext(2));
    }

    @Test
    public void resubscribe() {
        var source = Streamable.just(1).materialize();

        source.test().awaitDone(5, TimeUnit.SECONDS)
        .assertResult(Notification.createOnNext(1), Notification.createOnComplete());
        source.test().awaitDone(5, TimeUnit.SECONDS)
        .assertResult(Notification.createOnNext(1), Notification.createOnComplete());
    }
}
