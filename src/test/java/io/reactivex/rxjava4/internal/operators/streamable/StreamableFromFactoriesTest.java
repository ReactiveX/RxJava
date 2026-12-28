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

import java.io.IOException;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableFromFactoriesTest extends StreamableBaseTest {

    @Test
    public void fromActionNormal() {
        var count = new AtomicInteger();
        var source = Streamable.<Integer>fromAction(count::incrementAndGet);

        assertEquals(0, count.get());

        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult();
        assertEquals(1, count.get());

        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult();
        assertEquals(2, count.get());
    }

    @Test
    public void fromActionThrows() {
        Streamable.<Integer>fromAction(() -> {
            throw new IOException("action boom");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class);
    }

    @Test
    public void fromRunnableNormal() {
        var count = new AtomicInteger();
        var source = Streamable.<Integer>fromRunnable(count::incrementAndGet);

        assertEquals(0, count.get());

        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult();
        assertEquals(1, count.get());

        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult();
        assertEquals(2, count.get());
    }

    @Test
    public void fromRunnableThrows() {
        Streamable.<Integer>fromRunnable(() -> {
            throw new TestException("runnable boom");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void fromCallableNormal() {
        var count = new AtomicInteger();
        var source = Streamable.fromCallable(count::incrementAndGet);

        assertEquals(0, count.get());

        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1);
        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(2);
    }

    @Test
    public void fromCallableThrows() {
        Streamable.<Integer>fromCallable(() -> {
            throw new IOException("callable boom");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class);
    }

    @Test
    public void fromCallableReturnsNull() {
        Streamable.<Integer>fromCallable(() -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void fromSupplierNormal() {
        var count = new AtomicInteger();
        var source = Streamable.fromSupplier(count::incrementAndGet);

        assertEquals(0, count.get());

        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1);
        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(2);
    }

    @Test
    public void fromSupplierThrows() {
        Streamable.<Integer>fromSupplier(() -> {
            throw new IOException("supplier boom");
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class);
    }

    @Test
    public void fromSupplierReturnsNull() {
        Streamable.<Integer>fromSupplier(() -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void fromOptionalPresent() {
        Streamable.fromOptional(Optional.of(42))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(42);
    }

    @Test
    public void fromOptionalEmpty() {
        Streamable.fromOptional(Optional.<Integer>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void fromCompletionStageSuccess() {
        Streamable.fromCompletionStage(CompletableFuture.completedFuture(42))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(42);
    }

    @Test
    public void fromCompletionStageAsyncSuccess() {
        var cf = new CompletableFuture<Integer>();
        var ts = Streamable.fromCompletionStage(cf).test();

        ts.assertEmpty();
        cf.complete(99);

        ts.awaitDone(5, TimeUnit.SECONDS).assertResult(99);
    }

    @Test
    public void fromCompletionStageNullValue() {
        Streamable.fromCompletionStage(CompletableFuture.<Integer>completedFuture(null))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void fromCompletionStageFailure() {
        var cf = new CompletableFuture<Integer>();
        cf.completeExceptionally(new TestException("stage boom"));

        Streamable.fromCompletionStage(cf)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void fromCompletionStageCancel() {
        var cf = new CompletableFuture<Integer>();
        var ts = Streamable.fromCompletionStage(cf).test();

        ts.assertEmpty();
        ts.cancel();
        cf.complete(1);

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(CancellationException.class);
    }

    @Test
    public void nullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.fromAction(null));
        assertThrows(NullPointerException.class, () -> Streamable.fromCallable(null));
        assertThrows(NullPointerException.class, () -> Streamable.fromCompletionStage(null));
        assertThrows(NullPointerException.class, () -> Streamable.fromOptional(null));
        assertThrows(NullPointerException.class, () -> Streamable.fromRunnable(null));
        assertThrows(NullPointerException.class, () -> Streamable.fromSupplier(null));
    }
}
