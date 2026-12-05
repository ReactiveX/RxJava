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

public class StreamableOfTypeTest extends StreamableBaseTest {

    @Test
    public void normal() {
        Streamable.just((Number)1)
        .ofType(Integer.class)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void normalMany() {
        Streamable.range(1, 5)
        .ofType(Integer.class)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void filtersOutNonMatching() {
        Streamable.just((Object)1, (Object)"a", (Object)2, (Object)"b", (Object)3)
        .ofType(Integer.class)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void filtersAllOut() {
        Streamable.just((Object)"a", (Object)"b")
        .ofType(Integer.class)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void subclassMatches() {
        Streamable.just((Number)1.0)
        .ofType(Number.class)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1.0);
    }

    @Test
    public void empty() {
        Streamable.empty()
        .ofType(Integer.class)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void error() {
        Streamable.error(new TestException())
        .ofType(Integer.class)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void errorAfterItems() {
        Streamable.concat(List.of(Streamable.just(1), Streamable.just(2), Streamable.<Integer>error(new TestException())))
        .ofType(Integer.class)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1, 2);
    }

    @Test
    public void nullClass() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).ofType(null));
    }
}
