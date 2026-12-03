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

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableSkipWhileTest extends StreamableBaseTest {

    @Test
    public void passthrough() throws Throwable {
        Streamable.range(1, 5)
        .skipWhile(v -> false)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void skipFirstTwo() throws Throwable {
        Streamable.range(1, 5)
        .skipWhile(v -> v < 3)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(3, 4, 5);
    }

    @Test
    public void skipFirstTwoDebug() throws Throwable {
        withCachedExecutor(exec -> {
            Streamable.range(1, 5)
            .skipWhile((Integer v) -> v < 3)
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertResult(3, 4, 5);
        });
    }

    @Test
    public void skipAll() throws Throwable {
        Streamable.range(1, 5)
        .skipWhile(v -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void errorPassthrough() throws Throwable {
        Streamable.<Integer>error(new TestException())
        .skipWhile(v -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void predicateCrashes() throws Throwable {
        Streamable.range(1, 5)
        .skipWhile((Integer v) -> { if (v == 2) { throw new IOException(); } return true; })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class);
    }
}
