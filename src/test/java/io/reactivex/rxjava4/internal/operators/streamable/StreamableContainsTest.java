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
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableContainsTest extends StreamableBaseTest {

    @Test
    public void itemPresent() {
        Streamable.range(1, 5)
        .contains(3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    @Test
    public void itemAbsent() {
        Streamable.range(1, 5)
        .contains(6)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void emptySource() {
        Streamable.<Integer>empty()
        .contains(1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void errorPropagated() {
        Streamable.concat(List.of(Streamable.just(1, 2), Streamable.<Integer>error(new TestException())))
        .contains(3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void foundItemShortCircuitsBeforeError() {
        // any() succeeds with true and cancels the upstream as soon as the item is found,
        // so the trailing error is dropped - mirroring Flowable.contains.
        Streamable.concat(List.of(Streamable.just(1), Streamable.<Integer>error(new TestException())))
        .contains(1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    @Test
    public void shortCircuitsOnFoundItem() {
        assertTrue(Streamable.concat(List.of(
                Streamable.just(1),
                Streamable.fromPublisher(_ -> {
                    throw new AssertionError("Upstream continued after the item was found");
                })))
                .contains(1)
                .blockingGet());
    }

    @Test
    public void nullItemRejected() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).contains(null));
    }

    @Test
    public void equalsBasedComparison() {
        Streamable.just("aBc")
        .contains("ABC")
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void sameInstanceComparison() {
        String shared = "shared";
        Streamable.just("a", shared, "c")
        .contains(shared)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    @Test
    public void presentAfterManyItems() {
        Streamable.range(1, 1000)
        .contains(1000)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }
}
