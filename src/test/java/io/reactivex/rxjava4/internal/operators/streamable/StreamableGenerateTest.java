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

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Emitter;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Consumer;

public class StreamableGenerateTest extends StreamableBaseTest {

    @Test
    public void generateConsumerNormal() {
        var counter = new AtomicInteger();

        Streamable.generate((Consumer<Emitter<Integer>>)emitter -> {
            int v = counter.incrementAndGet();
            if (v <= 3) {
                emitter.onNext(v);
            } else {
                emitter.onComplete();
            }
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void generateStatefulBiFunction() {
        Streamable.generate(() -> 0, (state, emitter) -> {
            if (state < 3) {
                emitter.onNext(state + 1);
            } else {
                emitter.onComplete();
            }
            return state + 1;
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void generateStatefulBiConsumer() {
        Streamable.generate(() -> new int[] { 0 }, (state, emitter) -> {
            if (state[0] < 3) {
                emitter.onNext(++state[0]);
            } else {
                emitter.onComplete();
            }
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void generateDisposeStateOnComplete() {
        var disposed = new AtomicBoolean();

        Streamable.generate(() -> new int[] { 0 }, (state, emitter) -> {
            emitter.onNext(++state[0]);
            emitter.onComplete();
        }, state -> disposed.set(true))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);

        assertTrue(disposed.get());
    }

    @Test
    public void generateDisposeStateOnCancel() {
        var disposed = new AtomicBoolean();

        Streamable.generate(() -> new int[] { 0 }, (state, emitter) -> {
            emitter.onNext(++state[0]);
        }, state -> disposed.set(true))
        .take(1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);

        assertTrue(disposed.get());
    }

    @Test
    public void generateCrash() {
        Streamable.<Integer>generate(emitter -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void generateInitialStateCrash() {
        Streamable.generate(() -> {
            throw new TestException();
        }, (state, emitter) -> {
            emitter.onNext(1);
            return state;
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void generateOnNextTwice() {
        Streamable.<Integer>generate(emitter -> {
            emitter.onNext(1);
            emitter.onNext(2);
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertValues(1)
        .assertError(IllegalStateException.class)
        .assertError(e -> "onNext already called in this generate turn".equals(e.getMessage()));
    }

    @Test
    public void generateOnNextNull() {
        Streamable.<Integer>generate(emitter -> emitter.onNext(null))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class)
        .assertError(e -> e.getMessage() != null && e.getMessage().startsWith("onNext called with a null value."));
    }

    @Test
    public void generateOnErrorNull() {
        Streamable.<Integer>generate(emitter -> emitter.onError(null))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class)
        .assertError(e -> e.getMessage() != null && e.getMessage().startsWith("onError called with a null Throwable."));
    }

    @Test
    public void generateDisposeStateCrashReported() {
        var reported = new AtomicInteger();
        var oldHandler = io.reactivex.rxjava4.plugins.RxJavaPlugins.getErrorHandler();
        io.reactivex.rxjava4.plugins.RxJavaPlugins.setErrorHandler(e -> reported.incrementAndGet());
        try {
            Streamable.generate(() -> new int[] { 0 }, (state, emitter) -> {
                emitter.onNext(1);
                emitter.onComplete();
            }, state -> {
                throw new TestException();
            })
            .test()
            .awaitDone(5, TimeUnit.SECONDS)
            .assertResult(1);
        } finally {
            io.reactivex.rxjava4.plugins.RxJavaPlugins.setErrorHandler(oldHandler);
        }

        assertEquals(1, reported.get());
    }

    @Test
    public void generateNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.generate((Consumer<Emitter<Integer>>)null));
        assertThrows(NullPointerException.class, () -> Streamable.generate(null,
                (io.reactivex.rxjava4.functions.BiFunction<int[], Emitter<Integer>, int[]>)null));
        assertThrows(NullPointerException.class, () -> Streamable.generate(() -> new int[] { 0 },
                (io.reactivex.rxjava4.functions.BiConsumer<int[], Emitter<Integer>>)null));
        assertThrows(NullPointerException.class, () -> Streamable.generate(() -> new int[] { 0 },
                (io.reactivex.rxjava4.functions.BiConsumer<int[], Emitter<Integer>>)null, null));
        assertThrows(NullPointerException.class, () -> Streamable.generate(() -> new int[] { 0 },
                (io.reactivex.rxjava4.functions.BiFunction<int[], Emitter<Integer>, int[]>)null));
        assertThrows(NullPointerException.class, () -> Streamable.generate(() -> new int[] { 0 },
                (io.reactivex.rxjava4.functions.BiFunction<int[], Emitter<Integer>, int[]>)null, null));
        assertThrows(NullPointerException.class, () -> Streamable.generate(() -> new int[] { 0 },
                (state, emitter) -> {}, (Consumer<int[]>)null));
        assertThrows(NullPointerException.class, () -> Streamable.generate(() -> new int[] { 0 },
                (state, emitter) -> state, (Consumer<int[]>)null));
    }
}
