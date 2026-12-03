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
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableDistinctTest extends StreamableBaseTest {

    @Test
    public void distinctNormal() throws Throwable {
        Streamable.just(1, 2, 1, 3, 2, 1)
        .distinct()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void distinctNormalDebug() throws Throwable {
        withCachedExecutor(exec -> {
            Streamable.just(1, 2, 1, 3, 2, 1)
            .distinct()
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertResult(1, 2, 3);
        });
    }

    @Test
    public void distinctEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .distinct()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void distinctKeySelector() throws Throwable {
        Streamable.just("aB", "Ac", "aC")
        .distinct(v -> v.substring(0, 1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult("aB", "Ac");
    }

    @Test
    public void distinctCustomCollection() throws Throwable {
        Set<Integer> preset = new HashSet<>();
        preset.add(1);

        Streamable.just(1, 2, 1, 3)
        .distinct(v -> v, () -> preset)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2, 3);
    }

    @Test
    public void distinctKeySelectorCrashes() throws Throwable {
        Streamable.just(1, 2)
        .distinct(v -> { throw new IOException(); })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class);
    }

    @Test
    public void distinctErrorPassthrough() throws Throwable {
        Streamable.<Integer>error(new TestException())
        .distinct()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }
}
