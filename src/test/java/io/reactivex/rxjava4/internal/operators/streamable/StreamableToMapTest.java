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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Function;

public class StreamableToMapTest extends StreamableBaseTest {

    @Test
    public void keySelector() {
        Map<Integer, Integer> expected = new HashMap<>();
        expected.put(1, 1);
        expected.put(2, 2);
        expected.put(3, 3);

        Streamable.range(1, 3)
        .toMap(v -> v)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(expected);
    }

    @Test
    public void keyAndValueSelector() {
        Map<String, Integer> expected = new HashMap<>();
        expected.put("1", 2);
        expected.put("2", 4);
        expected.put("3", 6);

        Streamable.range(1, 3)
        .toMap(Object::toString, v -> v * 2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(expected);
    }

    @Test
    public void keyAndValueSelectorWithMapSupplier() {
        Map<String, Integer> expected = new HashMap<>();
        expected.put("1", 2);
        expected.put("2", 4);

        Map<String, Integer> result = Streamable.range(1, 2)
                .toMap(Object::toString, v -> v * 2, HashMap::new)
                .blockingGet();

        assertEquals(expected, result);
        assertTrue(result instanceof HashMap);
    }

    @Test
    public void emptySourceYieldsEmptyMap() {
        Streamable.<Integer>empty()
        .toMap(v -> v)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(Map.of());
    }

    @Test
    public void lastValueWinsOnDuplicateKeys() {
        Map<Integer, Integer> expected = new HashMap<>();
        expected.put(1, 3);

        Streamable.range(1, 3)
        .toMap(v -> 1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(expected);
    }

    @Test
    public void errorPropagated() {
        Streamable.concat(List.of(Streamable.just(1), Streamable.<Integer>error(new TestException())))
        .toMap(v -> v)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void keySelectorFailurePropagated() {
        Streamable.just(1)
        .toMap(v -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void nullKeySelectorRejected() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).toMap(null));
    }

    @Test
    public void mapSupplierInstanceIsUsed() {
        Map<String, Integer> supplied = new HashMap<>();

        Map<String, Integer> result = Streamable.range(1, 2)
                .toMap(Object::toString, v -> v, () -> supplied)
                .blockingGet();

        assertTrue(result == supplied, "The provided Map supplier instance must be used");
    }

    @Test
    public void freshMapPerSubscription() {
        var source = Streamable.range(1, 3).toMap(v -> v);

        Map<Integer, Integer> first = source.blockingGet();
        Map<Integer, Integer> second = source.blockingGet();

        assertEquals(first, second);
        assertTrue(first != second, "Each subscription must get a fresh Map");
    }

    @Test
    public void mapSupplierMustNotBeNull() {
        Function<? super Integer, ? extends String> keySel = Object::toString;
        assertThrows(NullPointerException.class, () -> Streamable.just(1).toMap(keySel, v -> v, null));
    }
}
