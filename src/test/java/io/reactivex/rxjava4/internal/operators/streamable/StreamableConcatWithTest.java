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

import static org.junit.jupiter.api.Assertions.assertThrows;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableConcatWithTest extends StreamableBaseTest {

    @Test
    public void streamableNormal() {
        Streamable.just(1)
        .concatWith(Streamable.just(2, 3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void streamableEmptyOther() {
        Streamable.just(1)
        .concatWith(Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void streamableEmptyThis() {
        Streamable.<Integer>empty()
        .concatWith(Streamable.just(2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2);
    }

    @Test
    public void streamableThisErrorPropagates() {
        Streamable.concat(java.util.List.of(Streamable.just(1), Streamable.<Integer>error(new TestException())))
        .concatWith(Streamable.just(3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void streamableOtherErrorPropagates() {
        Streamable.just(1)
        .concatWith(Streamable.concat(java.util.List.of(Streamable.just(2), Streamable.<Integer>error(new TestException()))))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1, 2);
    }

    @Test
    public void singleSourceAppended() {
        Streamable.just(1)
        .concatWith(Single.just(2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);
    }

    @Test
    public void singleSourceErrorSkipsRest() {
        Streamable.just(1)
        .concatWith(Single.<Integer>error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void maybeSourceAppended() {
        Streamable.just(1)
        .concatWith(Maybe.just(2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);
    }

    @Test
    public void maybeSourceEmptySkipped() {
        Streamable.just(1)
        .concatWith(Maybe.<Integer>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void completableSourceAppended() {
        Streamable.just(1)
        .concatWith(Completable.complete())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void completableSourceErrorSkipsRest() {
        Streamable.just(1)
        .concatWith(Completable.error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void nullStreamable() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatWith((Streamable<Integer>)null));
    }

    @Test
    public void nullSingleSource() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatWith((SingleSource<Integer>)null));
    }

    @Test
    public void nullMaybeSource() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatWith((MaybeSource<Integer>)null));
    }

    @Test
    public void nullCompletableSource() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).concatWith((CompletableSource)null));
    }
}
