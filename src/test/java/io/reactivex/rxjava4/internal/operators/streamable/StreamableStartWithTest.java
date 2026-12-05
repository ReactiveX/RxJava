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

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableStartWithTest extends StreamableBaseTest {

    @Test
    public void streamablePrepended() {
        Streamable.just(2, 3)
        .startWith(Streamable.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void streamableEmptyOther() {
        Streamable.just(2, 3)
        .startWith(Streamable.empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2, 3);
    }

    @Test
    public void streamableEmptyThis() {
        Streamable.<Integer>empty()
        .startWith(Streamable.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void streamableOtherErrorPropagates() {
        Streamable.just(2)
        .startWith(Streamable.concat(List.of(Streamable.just(1), Streamable.<Integer>error(new TestException()))))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);
    }

    @Test
    public void singleSourcePrepended() {
        Streamable.just(2)
        .startWith(Single.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);
    }

    @Test
    public void singleSourceErrorPropagates() {
        Streamable.just(2)
        .startWith(Single.<Integer>error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void maybeSourcePrepended() {
        Streamable.just(2)
        .startWith(Maybe.just(1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);
    }

    @Test
    public void maybeSourceEmptySkipped() {
        Streamable.just(2)
        .startWith(Maybe.<Integer>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2);
    }

    @Test
    public void completableSourcePrepended() {
        Streamable.just(2)
        .startWith(Completable.complete())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2);
    }

    @Test
    public void completableSourceErrorPropagates() {
        Streamable.just(2)
        .startWith(Completable.error(new TestException()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void itemPrepended() {
        Streamable.just(2, 3)
        .startWithItem(1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void iterablePrepended() {
        Streamable.just(3)
        .startWithIterable(List.of(1, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void arrayPrepended() {
        Streamable.just(3)
        .startWithArray(1, 2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3);
    }

    @Test
    public void nullStreamable() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).startWith((Streamable<Integer>)null));
    }

    @Test
    public void nullSingleSource() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).startWith((SingleSource<Integer>)null));
    }

    @Test
    public void nullMaybeSource() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).startWith((MaybeSource<Integer>)null));
    }

    @Test
    public void nullCompletableSource() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).startWith((CompletableSource)null));
    }

    @Test
    public void nullItem() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).startWithItem(null));
    }

    @Test
    public void nullIterable() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).startWithIterable(null));
    }

    @Test
    public void nullArray() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).startWithArray((Integer[])null));
    }
}
