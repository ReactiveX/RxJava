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

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableAllTest extends StreamableBaseTest {

    @Test
    public void allTrue() {
        Streamable.range(1, 5)
        .all(v -> v > 0)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    @Test
    public void allFalse() {
        Streamable.range(1, 5)
        .all(v -> v < 3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void allEmpty() {
        Streamable.<Integer>empty()
        .all(v -> false)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    @Test
    public void allShortCircuitsBeforeError() {
        Streamable.concat(List.of(Streamable.just(1, 2), Streamable.<Integer>error(new TestException())))
        .all(v -> v < 1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void allErrorPassthrough() {
        Streamable.<Integer>error(new TestException())
        .all(v -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void allPredicateCrashes() {
        Streamable.just(1, 2)
        .all(v -> {
            throw new IOException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class);
    }

    @Test
    public void allNull() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).all(null));
    }
}
