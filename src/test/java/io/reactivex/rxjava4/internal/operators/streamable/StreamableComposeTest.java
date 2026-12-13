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
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.StreamableTransformer;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableComposeTest extends StreamableBaseTest {

    @Test
    public void appliesTheTransformer() {
        StreamableTransformer<Integer, Integer> plusOne = s -> s.map(v -> v + 1);

        Streamable.just(1, 2)
        .compose(plusOne)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2, 3);
    }

    @Test
    public void changesTheElementType() {
        StreamableTransformer<Integer, String> toString = s -> s.map(String::valueOf);

        Streamable.just(1, 2)
        .compose(toString)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult("1", "2");
    }

    @Test
    public void appliedOnceAtAssemblyTime() {
        var calls = new AtomicInteger();
        StreamableTransformer<Integer, Integer> counting = s -> {
            calls.incrementAndGet();
            return s;
        };

        var source = Streamable.just(1).compose(counting);

        assertEquals(1, calls.get(), "the transformer was not applied at assembly time");

        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1);
        source.test().awaitDone(5, TimeUnit.SECONDS).assertResult(1);

        assertEquals(1, calls.get(), "the transformer was applied again for a new stream");
    }

    @Test
    public void errorOfTheTransformedSequence() {
        StreamableTransformer<Integer, Integer> failing = s -> Streamable.<Integer>error(new TestException());

        Streamable.just(1)
        .compose(failing)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void transformerReturningNull() {
        StreamableTransformer<Integer, Integer> returningNull = s -> null;

        assertThrows(NullPointerException.class, () -> Streamable.just(1).compose(returningNull));
    }

    @Test
    public void transformerCrash() {
        StreamableTransformer<Integer, Integer> crashing = s -> {
            throw new TestException("crash");
        };

        var ex = assertThrows(TestException.class, () -> Streamable.just(1).compose(crashing));
        assertEquals("crash", ex.getMessage());
    }

    @Test
    public void nullCheck() {
        var ex = assertThrows(NullPointerException.class, () -> Streamable.just(1).compose(null));
        assertEquals("composer is null", ex.getMessage());
    }
}
