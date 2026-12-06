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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableToListTest extends StreamableBaseTest {

    @Test
    public void itemsCollected() {
        Streamable.range(1, 5)
        .toList()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2, 3, 4, 5));
    }

    @Test
    public void emptySourceYieldsEmptyList() {
        Streamable.<Integer>empty()
        .toList()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of());
    }

    @Test
    public void errorPropagated() {
        Streamable.concat(List.of(Streamable.just(1), Streamable.<Integer>error(new TestException())))
        .toList()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void capacityHintCollected() {
        Streamable.range(1, 5)
        .toList(16)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2, 3, 4, 5));
    }

    @Test
    public void capacityHintInvalid() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).toList(0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).toList(-1));
    }

    @Test
    public void collectionSupplierUsed() {
        var reference = new AtomicReference<List<Integer>>();
        Streamable.range(1, 5)
        .<List<Integer>>toList(() -> {
            List<Integer> list = new ArrayList<>();
            reference.set(list);
            return list;
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2, 3, 4, 5));
        assertTrue(reference.get().contains(1));
    }

    @Test
    public void customCollectionType() {
        Streamable.range(1, 5)
        .toList(ArrayList::new)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertValue(list -> List.of(1, 2, 3, 4, 5).equals(list));
    }

    @Test
    public void supplierNull() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).toList(null));
    }

    @Test
    public void listIsAccumulatedOnce() {
        Streamable.range(1, 3)
        .toList()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertValue(list -> {
            assertEquals(3, list.size());
            return true;
        });
    }
}
