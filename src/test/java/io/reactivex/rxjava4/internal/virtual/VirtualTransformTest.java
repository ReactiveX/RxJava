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

package io.reactivex.rxjava4.internal.virtual;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.schedulers.Schedulers;

public class VirtualTransformTest extends RxJavaTest {

    @Test
    public void checkIsInsideVirtualThread() {
        try (var scope = Executors.newVirtualThreadPerTaskExecutor()) {
            var cancelled = new AtomicBoolean();
            Flowable.range(1, 5)
            .doOnCancel(() -> cancelled.set(true))
            .virtualTransform((v, emitter, _) -> emitter.emit(v), scope)
            .take(1)
            .test()
            .awaitDone(5, TimeUnit.SECONDS)
            .assertResult(1);

            assertTrue(cancelled.get());
        }
    }

    @Test
    public void errorUpstream() throws Throwable {
        withVirtual(exec -> Flowable.error(new IOException())
        .virtualTransform((v, e, _) -> e.emit(v), exec)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertError(IOException.class));
    }

    @Test
    public void errorTransform() throws Throwable {
        withVirtual(exec -> Flowable.range(1, 5)
        .virtualTransform((_, _, _) -> { throw new IOException(); }, exec)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertError(IOException.class));
    }

    @Test
    public void take() throws Throwable {
        withVirtual(exec -> Flowable.range(1, 5)
        .virtualTransform((v, e, _) -> e.emit(v), exec)
        .take(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2));
    }

    @Test
    public void observeOn() throws Throwable {
        withVirtual(exec -> Flowable.range(1, 10000)
        .virtualTransform((v, e, _) -> e.emit(v), exec)
        .observeOn(Schedulers.single(), new StandardBufferedConfig(false, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertNoErrors()
        .assertValueCount(10000));
    }

    @Test
    public void empty() throws Throwable {
        withVirtual(exec -> Flowable.empty()
        .virtualTransform((v, e, _) -> e.emit(v), exec)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult());
    }

    @Test
    public void emptyNever() throws Throwable {
        withVirtual(exec -> Flowable.just(1).concatWith(Flowable.never())
        .virtualTransform((v, e, _) -> e.emit(v), exec)
        .test()
        .awaitDone(1, TimeUnit.SECONDS)
        .assertValues(1));
    }

    @Test
    public void cancellationException() throws Throwable {
        var exceptionRef = new AtomicReference<Throwable>();
        var threadRef = new AtomicReference<Thread>();

        withVirtual(exec -> {
            var ts = Flowable.just(1)
            .virtualTransform((_, emitter, _) -> {
                threadRef.set(Thread.currentThread());
                try {
                    emitter.emit(0);
                } catch (Throwable ex) {
                    exceptionRef.set(ex);
                }
            }, exec)
            .test(0L);

            for (;;) {
                var thread = threadRef.get();
                if (thread != null && thread.getState() == Thread.State.WAITING) {
                    break;
                }
                Thread.sleep(1);
            }

            ts.cancel();

            for (;;) {
                var thread = threadRef.get();
                if (thread != null && thread.getState() == Thread.State.TERMINATED) {
                    break;
                }
                Thread.sleep(1);
            }

            var ex = exceptionRef.get();
            assertNotNull(ex, "exceptionRef contains null");
            assertTrue(ex instanceof CancellationException, ex.toString());
            assertEquals("Downstream cancelled", ex.getMessage(), "Message mismatch");

            ts.assertNoErrors()
            .assertNoValues()
            .assertNotComplete();
        });
    }
}
