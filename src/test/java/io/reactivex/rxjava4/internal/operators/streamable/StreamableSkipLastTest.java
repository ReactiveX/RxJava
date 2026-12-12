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

public class StreamableSkipLastTest extends StreamableBaseTest {

    @Test
    public void skipLastSome() {
        Streamable.range(1, 10)
                .skipLast(3)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1, 2, 3, 4, 5, 6, 7);
    }

    @Test
    public void skipLastMoreThanAvailable() {
        Streamable.range(1, 3)
                .skipLast(5)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void skipLastZero() {
        Streamable.range(1, 5)
                .skipLast(0)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void skipLastOne() {
        Streamable.range(1, 5)
                .skipLast(1)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult(1, 2, 3, 4);
    }

    @Test
    public void skipLastEmpty() {
        Streamable.<Integer>empty()
                .skipLast(2)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertResult();
    }

    @Test
    public void skipLastError() {
        Streamable.<Integer>error(new TestException())
                .skipLast(2)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class);
    }

    @Test
    public void skipLastWithUpstreamErrorAfterItems() {
        Streamable.range(1, 3)
                .concatWith(Streamable.<Integer>error(new TestException()))
                .skipLast(2)
                .test()
                .awaitDone(5, TimeUnit.SECONDS)
                .assertFailure(TestException.class, 1);
    }

    @Test
    public void skipLastNegative() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).skipLast(-1));
    }
}
