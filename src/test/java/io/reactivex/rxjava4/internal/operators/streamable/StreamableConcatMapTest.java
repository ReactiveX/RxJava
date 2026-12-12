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

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableConcatMapTest extends StreamableBaseTest {

    @Test
    public void concatMapNormal() {
        Streamable.range(1, 3)
        .concatMap(v -> Streamable.range(v * 10, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);
    }

    @Test
    public void concatMapInnerEmpty() {
        Streamable.range(1, 3)
        .concatMap(v -> v == 2 ? Streamable.empty() : Streamable.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 3);
    }

    @Test
    public void concatMapOuterEmpty() {
        Streamable.<Integer>empty()
        .concatMap(v -> Streamable.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void concatMapMapperCrash() {
        Streamable.just(1)
        .concatMap(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void concatMapInnerError() {
        Streamable.range(1, 3)
        .concatMap(v -> v == 2 ? Streamable.error(new TestException()) : Streamable.just(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void concatMapNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMap(null));
    }

    @Test
    public void concatMapIterableNormal() {
        Streamable.range(1, 3)
        .concatMapIterable(v -> List.of(v, v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 10, 2, 20, 3, 30);
    }

    @Test
    public void concatMapIterableInnerEmpty() {
        Streamable.range(1, 3)
        .concatMapIterable(v -> v == 2 ? List.<Integer>of() : List.<Integer>of(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 3);
    }

    @Test
    public void concatMapIterableMapperCrash() {
        Streamable.just(1)
        .concatMapIterable(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void concatMapIterableNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatMapIterable(null));
    }
}
