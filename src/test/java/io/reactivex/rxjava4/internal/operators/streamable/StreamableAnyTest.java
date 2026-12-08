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

public class StreamableAnyTest extends StreamableBaseTest {

    @Test
    public void anyTrue() {
        Streamable.range(1, 5)
        .any(v -> v > 2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    @Test
    public void anyFalse() {
        Streamable.range(1, 5)
        .any(v -> v > 10)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void anyEmpty() {
        Streamable.<Integer>empty()
        .any(_ -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void anyShortCircuitsBeforeError() {
        Streamable.concat(List.of(Streamable.just(1, 2), Streamable.<Integer>error(new TestException())))
        .any(v -> v == 2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    @Test
    public void anyErrorPassthrough() {
        Streamable.<Integer>error(new TestException())
        .any(_ -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void anyPredicateCrashes() {
        Streamable.just(1, 2)
        .any(_ -> {
            throw new IOException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class);
    }

    @Test
    public void anyNull() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).any(null));
    }
}
