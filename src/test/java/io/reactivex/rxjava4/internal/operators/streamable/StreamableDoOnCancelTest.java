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

import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.exceptions.UndeliverableException;

public class StreamableDoOnCancelTest extends StreamableBaseTest {

    @Test
    public void passthrough() {
        var count = new AtomicInteger();

        Streamable.range(1, 5)
        .doOnCancel(count::incrementAndGet)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);

        assertEquals(0, count.get());
    }

    @Test
    public void calledOnDispose() throws Throwable {
        var count = new AtomicInteger();
        var canceller = new CompositeDisposable();
        var d = Streamable.<Integer>never()
                .doOnCancel(count::incrementAndGet)
                .forEach(_ -> { }, canceller);

        awaitCondition(true, () -> canceller.size() >= 2, 5_000, "The consumption did not start");

        canceller.dispose();

        assertEquals(1, count.get());
        assertThrows(CancellationException.class, d::await);
    }

    @Test
    public void calledOnce() {
        var count = new AtomicInteger();
        var canceller = new CompositeDisposable();

        var hook = (Disposable)Streamable.<Integer>never()
                .doOnCancel(count::incrementAndGet)
                .stream(canceller);

        assertFalse(hook.isDisposed());

        hook.dispose();
        hook.dispose();

        assertTrue(hook.isDisposed());
        assertEquals(1, count.get());
    }

    @Test
    public void calledWhenAlreadyCancelled() {
        var count = new AtomicInteger();
        var canceller = new CompositeDisposable();
        canceller.dispose();

        Streamable.just(1).doOnCancel(count::incrementAndGet).stream(canceller);

        assertEquals(1, count.get());
    }

    @Test
    public void deregisteredOnTerminal() {
        var count = new AtomicInteger();
        var canceller = new CompositeDisposable();

        var str = Streamable.just(1).doOnCancel(count::incrementAndGet).stream(canceller);

        assertTrue(str.awaitNext());
        assertFalse(str.awaitNext());
        // a cancellation after the terminal signal was relayed is not a cancellation
        canceller.dispose();
        str.awaitFinish();

        assertEquals(0, count.get());
    }

    @Test
    public void deregisteredOnFinish() {
        var count = new AtomicInteger();
        var canceller = new CompositeDisposable();

        var str = Streamable.just(1).doOnCancel(count::incrementAndGet).stream(canceller);

        assertTrue(str.awaitNext());
        // the downstream stops early without observing the terminal signal
        str.awaitFinish();
        canceller.dispose();

        assertEquals(0, count.get());
    }

    @Test
    public void notCalledAfterCompletion() {
        var count = new AtomicInteger();
        var d = Streamable.just(1).doOnCancel(count::incrementAndGet).forEach(_ -> { });

        d.await();
        d.close();

        assertEquals(0, count.get());
    }

    @Test
    public void notCalledAfterError() {
        var count = new AtomicInteger();
        var d = Streamable.<Integer>error(new TestException()).doOnCancel(count::incrementAndGet).forEach(_ -> { });

        assertThrows(TestException.class, d::await);
        d.close();

        assertEquals(0, count.get());
    }

    @Test
    public void notCalledOnEarlyStop() {
        var count = new AtomicInteger();

        Streamable.range(1, 5)
        .doOnCancel(count::incrementAndGet)
        .take(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);

        assertEquals(0, count.get());
    }

    @Test
    public void actionCrash() throws Throwable {
        withErrorTracking(errors -> {
            var canceller = new CompositeDisposable();
            Streamable.just(1).doOnCancel(() -> {
                throw new TestException("crash");
            }).stream(canceller);

            canceller.dispose();

            assertEquals(1, errors.size(), "undeliverable expected: " + errors);
            assertInstanceOf(UndeliverableException.class, errors.get(0));
            assertInstanceOf(TestException.class, errors.get(0).getCause());
        });
    }

    @Test
    public void resubscribe() {
        var count = new AtomicInteger();
        var source = Streamable.<Integer>never().doOnCancel(count::incrementAndGet);
        var canceller1 = new CompositeDisposable();
        var canceller2 = new CompositeDisposable();

        source.stream(canceller1);
        source.stream(canceller2);

        canceller1.dispose();
        assertEquals(1, count.get());

        canceller2.dispose();
        assertEquals(2, count.get());
    }

    @Test
    public void nullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).doOnCancel(null));
    }
}
