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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableSkipUntilTest extends StreamableBaseTest {

    @Test
    public void dropAllWhenOtherEmpty() throws Throwable {
        Streamable.just(1, 2, 3)
        .skipUntil(Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void dropAllWhenOtherNever() throws Throwable {
        Streamable.just(1, 2, 3)
        .skipUntil(Streamable.never())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void unlockRelaysSubsequentItems() throws Throwable {
        Streamable.defer(() -> {
            Thread.sleep(200);
            return Streamable.just(2);
        })
        .concatWith(Streamable.just(3))
        .skipUntil(Streamable.defer(() -> {
            Thread.sleep(100);
            return Streamable.just(0L);
        }))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2, 3);
    }

    @Test
    public void mainEmptyOtherEmits() throws Throwable {
        Streamable.<Integer>empty()
        .skipUntil(Streamable.just(0L))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void otherError() throws Throwable {
        Streamable.just(1)
        .skipUntil(Streamable.error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void mainError() throws Throwable {
        Streamable.error(new TestException())
        .skipUntil(Streamable.never())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void otherDisposedOnUnlock() throws Throwable {
        var cancelled = Disposable.empty();

        Streamable.defer(() -> {
            Thread.sleep(200);
            return Streamable.just(2);
        })
        .skipUntil(Streamable.defer(() -> {
            Thread.sleep(100);
            return Streamable.just(0L);
        })
                .withCancellation(c -> {
                    c.add(cancelled);
                    return c;
                }))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2);

        assertTrue(cancelled.isDisposed());
    }
}
