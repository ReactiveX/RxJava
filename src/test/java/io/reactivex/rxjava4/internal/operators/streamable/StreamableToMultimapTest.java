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
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableToMultimapTest extends StreamableBaseTest {

    @Test
    public void keySelectorGroupsItems() {
        Map<Integer, Collection<Integer>> expected = new HashMap<>();
        expected.put(1, new ArrayList<>(List.of(1, 3)));
        expected.put(0, new ArrayList<>(List.of(2)));

        Streamable.range(1, 3)
        .toMultimap(v -> v % 2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(expected);
    }

    @Test
    public void keyAndValueSelector() {
        Map<Integer, Collection<String>> expected = new HashMap<>();
        expected.put(1, List.of("1", "3"));
        expected.put(0, List.of("2"));

        Streamable.range(1, 3)
        .toMultimap(v -> v % 2, Object::toString)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(expected);
    }

    @Test
    public void withMapSupplier() {
        Map<Integer, Collection<Integer>> expected = new TreeMap<>();
        expected.put(1, new ArrayList<>(List.of(1, 3)));
        expected.put(0, new ArrayList<>(List.of(2)));

        Map<Integer, Collection<Integer>> result = Streamable.range(1, 3)
                .toMultimap(v -> v % 2, v -> v, TreeMap::new)
                .blockingGet();

        assertEquals(expected, result);
        assertTrue(result instanceof TreeMap, "The provided map supplier must be used");
    }

    @Test
    public void withMapSupplierAndCollectionFactory() {
        Map<Integer, Collection<Integer>> expected = new HashMap<>();
        expected.put(1, new ArrayList<>(List.of(1, 3)));
        expected.put(0, new ArrayList<>(List.of(2)));

        Streamable.range(1, 3)
        .toMultimap(v -> v % 2, v -> v, HashMap::new, _ -> new ArrayList<>())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(expected);
    }

    @Test
    public void emptySourceYieldsEmptyMap() {
        Streamable.<Integer>empty()
        .toMultimap(v -> v)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(Map.of());
    }

    @Test
    public void sameKeyAccumulatesValues() {
        Map<Integer, Collection<Integer>> expected = new HashMap<>();
        expected.put(1, new ArrayList<>(List.of(1, 1, 1)));

        Streamable.fromArray(1, 1, 1)
        .toMultimap(_ -> 1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(expected);
    }

    @Test
    public void errorPropagated() {
        Streamable.concat(List.of(Streamable.just(1), Streamable.<Integer>error(new TestException())))
        .toMultimap(v -> v)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void keySelectorFailurePropagated() {
        Streamable.just(1)
        .toMultimap(_ -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void nullArgumentsRejectedEagerly() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).toMultimap(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).toMultimap(null, v -> v));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).toMultimap(v -> v, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).toMultimap(v -> v, v -> v, null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).toMultimap(v -> v, v -> v, HashMap::new, null));
    }

    @Test
    public void freshMapPerSubscription() {
        var source = Streamable.range(1, 3).toMultimap(v -> v % 2);

        Map<Integer, Collection<Integer>> first = source.blockingGet();
        Map<Integer, Collection<Integer>> second = source.blockingGet();

        assertEquals(first, second);
        assertTrue(first != second, "Each subscription must get a fresh Map");
    }
}
