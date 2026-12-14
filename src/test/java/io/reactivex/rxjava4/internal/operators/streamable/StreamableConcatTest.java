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

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableConcatTest extends StreamableBaseTest {

    /**
     * An inner source whose only pull stays pending until it is cancelled.
     * Cancellation settles the pending pull exceptionally and lets the
     * consuming loop finish, so the test can await complete cleanup.
     */
    static final class CancellableNever implements Streamable<Integer>, Streamer<Integer> {

        final CompletableFuture<Boolean> pending = new CompletableFuture<>();

        final AtomicBoolean subscribed = new AtomicBoolean();

        final AtomicBoolean disposed = new AtomicBoolean();

        final AtomicBoolean finished = new AtomicBoolean();

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            cancellation.add(Disposable.fromRunnable(() -> {
                disposed.set(true);
                pending.completeExceptionally(new CancellationException());
            }));
            subscribed.set(true);
            return this;
        }

        @Override
        public CompletionStage<Boolean> next() {
            return pending;
        }

        @Override
        public Integer current() {
            return null;
        }

        @Override
        public CompletionStage<Void> finish() {
            finished.set(true);
            return CompletableFuture.completedFuture(null);
        }
    }

    @Test
    public void normal() throws Throwable {
        Streamable.concat(Streamable.fromArray(
                Streamable.range(1, 5),
                Streamable.range(6, 5),
                Streamable.range(11, 5)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(
                1, 2, 3, 4, 5,
                6, 7, 8, 9, 10,
                11, 12, 13, 14, 15
                );
    }

    @Test
    public void normalHidden() throws Throwable {
        Streamable.concat(Streamable.fromArray(
                Streamable.range(1, 5).hide(),
                Streamable.range(6, 5).hide(),
                Streamable.range(11, 5).hide()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(
                1, 2, 3, 4, 5,
                6, 7, 8, 9, 10,
                11, 12, 13, 14, 15
                );
    }

    @Test
    public void crash() throws Throwable {
        Streamable.concat(Streamable.fromArray(
                Streamable.range(1, 5),
                Streamable.error(new TestException()),
                Streamable.range(11, 5)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class,
                1, 2, 3, 4, 5);
    }

    @Test
    public void emptyInner() throws Throwable {
        Streamable.concat(Streamable.fromArray(
                Streamable.<Integer>empty(),
                Streamable.range(1, 5),
                Streamable.<Integer>empty(),
                Streamable.range(6, 5)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
    }

    @Test
    public void none() throws Throwable {
        Streamable.concat(Streamable.<Streamable<Integer>>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void solo() throws Throwable {
        Streamable.concat(Streamable.fromArray(Streamable.range(1, 5)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void resubscription() throws Throwable {
        var source = Streamable.concat(Streamable.fromArray(
                Streamable.range(1, 3),
                Streamable.range(4, 3)));

        source.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5, 6);

        source.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5, 6);
    }

    @Test
    public void cancellation() throws Throwable {
        var second = new CancellableNever();

        var ts = Streamable.concat(Streamable.fromArray(
                Streamable.range(1, 5),
                second))
        .test();

        ts.awaitOnSubscribe(1, TimeUnit.SECONDS);
        ts.awaitCount(5);

        awaitCondition(true, second.subscribed::get, 5000);

        ts.cancel();
        ts.assertNotComplete();

        awaitCondition(true, second.disposed::get, 5000);
        awaitCondition(true, second.finished::get, 5000);
    }

    @Test
    public void nullSource() {
        assertThrows(NullPointerException.class,
                () -> Streamable.concat((Streamable<Streamable<Integer>>)null));
    }
}
