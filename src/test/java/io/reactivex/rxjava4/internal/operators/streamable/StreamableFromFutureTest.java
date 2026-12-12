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

import java.util.concurrent.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.schedulers.Schedulers;

public class StreamableFromFutureTest {

    @Test
    public void futureCompletesWithItem() {
        Streamable.fromFuture(CompletableFuture.completedFuture(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void futureValueArrivesLater() {
        var future = new CompletableFuture<Integer>();

        Schedulers.single().scheduleDirect(() -> future.complete(2), 100, TimeUnit.MILLISECONDS);

        Streamable.fromFuture(future)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2);
    }

    @Test
    public void failedFuturePropagatesWrappedCause() {
        Streamable.fromFuture(CompletableFuture.failedFuture(new TestException("future")))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertError(e -> e instanceof ExecutionException && e.getCause() instanceof TestException);
    }

    @Test
    public void futureNullResultBecomesNPE() {
        Streamable.fromFuture(CompletableFuture.completedFuture(null))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class)
        .assertError(e -> e.getMessage().startsWith("The future returned a null value."));
    }

    @Test
    public void timedFutureTimesOut() {
        Streamable.fromFuture(new CompletableFuture<Integer>(), 100, TimeUnit.MILLISECONDS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TimeoutException.class);
    }

    @Test
    public void timedFutureCompletesInTime() {
        var future = new CompletableFuture<Integer>();

        Schedulers.single().scheduleDirect(() -> future.complete(3), 50, TimeUnit.MILLISECONDS);

        Streamable.fromFuture(future, 5, TimeUnit.SECONDS)
        .test()
        .awaitDone(10, TimeUnit.SECONDS)
        .assertResult(3);
    }

    @Test
    public void cancelledFutureFails() {
        var future = new CompletableFuture<Integer>();
        future.cancel(true);

        Streamable.fromFuture(future)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(CancellationException.class);
    }

    @Test
    public void nullFuture() {
        assertThrows(NullPointerException.class, () -> Streamable.fromFuture((Future<Integer>)null));
    }

    @Test
    public void timedOverloadNulls() {
        assertThrows(NullPointerException.class, () -> Streamable.fromFuture((Future<Integer>)null, 1, TimeUnit.SECONDS));
        assertThrows(NullPointerException.class, () -> Streamable.fromFuture(new CompletableFuture<Integer>(), 1, null));
    }
}
