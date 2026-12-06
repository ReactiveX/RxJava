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

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.BiPredicate;

public class StreamableDistinctUntilChangedTest extends StreamableBaseTest {

    @Test
    public void distinctUntilChangedNormal() throws Throwable {
        Streamable.just(1, 1, 2, 2, 2, 1, 3, 3)
        .distinctUntilChanged()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 1, 3);
    }

    @Test
    public void distinctUntilChangedNormalDebug() throws Throwable {
        withCachedExecutor(exec -> {
            Streamable.just(1, 1, 2, 2, 2, 1, 3, 3)
            .distinctUntilChanged()
            .test(exec)
            .awaitDone(5, TimeUnit.SECONDS)
            .assertResult(1, 2, 1, 3);
        });
    }

    @Test
    public void distinctUntilChangedEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .distinctUntilChanged()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void distinctUntilChangedKeySelector() throws Throwable {
        Streamable.just("aB", "bA", "bC", "aC")
        .distinctUntilChanged(v -> v.substring(0, 1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult("aB", "bA", "aC");
    }

    @Test
    public void distinctUntilChangedKeySelectorCrashes() throws Throwable {
        Streamable.just(1, 2)
        .distinctUntilChanged(v -> { throw new IOException(); })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class);
    }

    @Test
    public void distinctUntilChangedErrorPassthrough() throws Throwable {
        Streamable.<Integer>error(new TestException())
        .distinctUntilChanged()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void distinctUntilChangedComparer() throws Throwable {
        Streamable.just(1, 1, 2, 2, 2, 1, 3, 3)
        .distinctUntilChanged((a, b) -> a.equals(b))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 1, 3);
    }

    @Test
    public void distinctUntilChangedComparerCustom() throws Throwable {
        Streamable.just("aa", "b", "cc", "dd")
        .distinctUntilChanged((a, b) -> a.length() == b.length())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult("aa", "b", "cc");
    }

    @Test
    public void distinctUntilChangedComparerEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .distinctUntilChanged((a, b) -> a.equals(b))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void distinctUntilChangedComparerCrashes() throws Throwable {
        Streamable.just(1, 2)
        .distinctUntilChanged((a, b) -> { throw new IOException(); })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IOException.class, 1);
    }

    @Test
    public void distinctUntilChangedComparerNull() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).distinctUntilChanged((BiPredicate<Integer, Integer>)null));
    }
}
