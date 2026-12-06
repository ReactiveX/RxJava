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

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableIsEmptyTest extends StreamableBaseTest {

    @Test
    public void emptySourceIsEmpty() {
        Streamable.<Integer>empty()
        .isEmpty()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(true);
    }

    @Test
    public void nonEmptySourceIsNotEmpty() {
        Streamable.range(1, 5)
        .isEmpty()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void singleItemSourceIsNotEmpty() {
        Streamable.just(1)
        .isEmpty()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(false);
    }

    @Test
    public void errorPropagated() {
        Streamable.<Integer>error(new TestException())
        .isEmpty()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }
}
