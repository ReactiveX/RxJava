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

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Function;

public class StreamableOnErrorReturnTest extends StreamableBaseTest {

    @Test
    public void errorReplacedByItem() {
        Streamable.error(new TestException())
        .onErrorReturn(e -> 5)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(5);
    }

    @Test
    public void errorAfterItems() {
        Streamable.concat(List.of(Streamable.just(1, 2), Streamable.error(new TestException())))
        .onErrorReturn(e -> 3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void normalUntouched() {
        Streamable.range(1, 5)
        .onErrorReturn(e -> 10)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void emptyUntouched() {
        Streamable.empty()
        .onErrorReturn(e -> 10)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void fallbackOnlyOnError() {
        var counter = new AtomicInteger();
        Streamable.concat(List.of(Streamable.just(1), Streamable.<Integer>error(new TestException())))
        .onErrorReturn(e -> counter.incrementAndGet())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 1);
        assertEquals(1, counter.get());
    }

    @Test
    public void functionSeesOriginalError() {
        Streamable.error(new TestException("boom"))
        .onErrorReturn(e -> {
            if (e instanceof TestException) {
                return 42;
            }
            return 0;
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(42);
    }

    @Test
    public void functionThrows() {
        Streamable.error(new TestException())
        .onErrorReturn(e -> { throw new IllegalArgumentException("thrown"); })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IllegalArgumentException.class);
    }

    @Test
    public void functionReturnsNull() {
        Streamable.<Integer>error(new TestException())
        .onErrorReturn(e -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void concatErrorReplaced() {
        // concat stops at the first erroring inner source (ErrorMode.IMMEDIATE), the
        // returned item of onErrorReturn ends the outer sequence
        Streamable.concat(List.of(Streamable.<Integer>error(new TestException()), Streamable.just(9)))
        .onErrorReturn(e -> 7)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(7);
    }

    @Test
    public void nullSupplier() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).onErrorReturn(null));
    }
}
