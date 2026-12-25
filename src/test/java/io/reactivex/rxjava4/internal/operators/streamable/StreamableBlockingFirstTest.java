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
import java.util.NoSuchElementException;
import java.util.concurrent.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableBlockingFirstTest extends StreamableBaseTest {

    @Test
    public void blockingFirstNormal() throws Throwable {
        assertEquals(1, Streamable.just(1).blockingFirst());
    }

    @Test
    public void blockingFirstMany() throws Throwable {
        assertEquals(1, Streamable.range(1, 5).blockingFirst());
    }

    @Test
    public void blockingFirstEmpty() throws Throwable {
        assertThrows(NoSuchElementException.class, () -> {
            Streamable.empty().blockingFirst();
        });
    }

    @Test
    public void blockingFirstErrorUnchecked() throws Throwable {
        assertThrows(TestException.class, () -> {
            Streamable.error(new TestException()).blockingFirst();
        });
    }

    @Test
    public void blockingFirstErrorChecked() throws Throwable {
        var ex = assertThrows(CompletionException.class, () -> {
            Streamable.error(new IOException()).blockingFirst();
        });

        assertTrue(ex.getCause() instanceof IOException, "Wrong exception? " + ex.getCause());
    }

    @Test
    public void blockingFirstFinishCrash() throws Throwable {
        assertThrows(TestException.class, () -> {
            StreamableFailingFinish.MAIN_COMPLETES.blockingFirst();
        });
    }

    @Test
    public void blockingFirstNextAndFinishCrash() throws Throwable {
        var ex = assertThrows(TestException.class, () -> {
            StreamableFailingFinish.MAIN_FAILS.blockingFirst();
        });

        assertTrue(ex.getSuppressed()[0] instanceof TestException, "Wrong exception? " + ex.getSuppressed()[0]);
    }

    @Test
    public void blockingFirstDefaultEmpty() throws Throwable {
        assertEquals(1, Streamable.empty().blockingFirst(1));
    }

    @Test
    public void blockingFirstDefaultCancelEmpty() throws Throwable {
        assertEquals(1, Streamable.empty().blockingFirst(1, new CompositeDisposable()));
    }

    @Test
    public void cancelRetiresAParkedPullTheSourceDoesNotSettle() throws Throwable {
        var gate = new ParkedStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };
        var canceller = new CompositeDisposable();

        var blocked = CompletableFuture.supplyAsync(() -> source.blockingFirst(0, canceller));

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The pull did not start");
        canceller.dispose();

        var crash = assertThrows(ExecutionException.class, () -> blocked.get(5, TimeUnit.SECONDS),
                "the blocked consumption must end with the cancellation");
        var cause = crash.getCause();
        if (cause instanceof CompletionException ce) {
            cause = ce.getCause();
        }
        assertInstanceOf(CancellationException.class, cause, "Wrong exception? " + cause);
        assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the parked consumption must be finished by the cancellation");
    }

    @Test
    public void cancelBeforeThePullIsArmedEndsTheConsumption() throws Throwable {
        var gate = new ParkedStreamer();
        gate.holdPull = new CountDownLatch(1);
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };
        var canceller = new CompositeDisposable();

        var blocked = CompletableFuture.supplyAsync(() -> source.blockingFirst(0, canceller));

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The pull did not start");
        canceller.dispose();
        gate.holdPull.countDown();

        var crash = assertThrows(ExecutionException.class, () -> blocked.get(5, TimeUnit.SECONDS),
                "the blocked consumption must end with the cancellation");
        var cause = crash.getCause();
        if (cause instanceof CompletionException ce) {
            cause = ce.getCause();
        }
        assertInstanceOf(CancellationException.class, cause, "Wrong exception? " + cause);
        assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the held consumption must be finished by the cancellation");
        assertEquals(1, gate.pulls.get(), "no further pull may happen after the cancellation");
    }

    @Test
    public void alreadyDisposedCancellerStillConsumesTheSource() {
        var canceller = new CompositeDisposable();
        canceller.dispose();

        assertEquals(1, Streamable.just(1).blockingFirst(0, canceller));
        assertEquals(1, Streamable.just(1).blockingLast(0, canceller));
    }
}
