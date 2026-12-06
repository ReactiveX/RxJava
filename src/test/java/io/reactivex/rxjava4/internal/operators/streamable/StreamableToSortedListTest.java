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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableToSortedListTest extends StreamableBaseTest {

    @Test
    public void itemsSortedNaturally() {
        Streamable.just(5, 3, 1, 4, 2)
        .toSortedList()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2, 3, 4, 5));
    }

    @Test
    public void emptySourceYieldsEmptyList() {
        Streamable.<Integer>empty()
        .toSortedList()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of());
    }

    @Test
    public void itemsSortedWithComparator() {
        Streamable.just(5, 3, 1, 4, 2)
        .toSortedList((a, b) -> b - a)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(5, 4, 3, 2, 1));
    }

    @Test
    public void capacityHintSortedNaturally() {
        Streamable.just(5, 3, 1, 4, 2)
        .toSortedList(16)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2, 3, 4, 5));
    }

    @Test
    public void capacityHintInvalid() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).toSortedList(0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).toSortedList(-1));
    }

    @Test
    public void capacityHintWithComparator() {
        Streamable.just(5, 3, 1, 4, 2)
        .toSortedList((a, b) -> b - a, 16)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(5, 4, 3, 2, 1));
    }

    @Test
    public void capacityHintWithComparatorInvalid() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).toSortedList((a, b) -> b - a, -2));
    }

    @Test
    public void errorPropagated() {
        Streamable.concat(List.of(Streamable.just(1), Streamable.<Integer>error(new TestException())))
        .toSortedList()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void comparatorNull() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).toSortedList(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).toSortedList(null, 1));
    }
}
