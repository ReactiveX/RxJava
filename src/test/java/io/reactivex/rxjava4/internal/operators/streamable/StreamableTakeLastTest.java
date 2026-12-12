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

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableTakeLastTest extends StreamableBaseTest {

    @Test
    public void takeLastBufferSome() {
        Streamable.range(1, 10)
                .takeLast(3)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(8, 9, 10);
    }

    @Test
    public void takeLastMoreThanAvailable() {
        Streamable.range(1, 3)
                .takeLast(5)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1, 2, 3);
    }

    @Test
    public void takeLastZero() {
        Streamable.range(1, 5)
                .takeLast(0)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void takeLastOne() {
        Streamable.range(1, 5)
                .takeLast(1)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(5);
    }

    @Test
    public void takeLastEmpty() {
        Streamable.<Integer>empty()
                .takeLast(2)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void takeLastError() {
        Streamable.<Integer>error(new TestException())
                .takeLast(2)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void takeLastWithUpstreamErrorAfterItems() {
        Streamable.range(1, 3)
                .concatWith(Streamable.<Integer>error(new TestException()))
                .takeLast(2)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void takeLastTakeFirstBuffered() {
        Streamable.range(1, 10)
                .takeLast(3)
                .take(1)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(8);
    }

    @Test
    public void takeLastNegative() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).takeLast(-1));
    }
}
