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

public class StreamableOnErrorCompleteTest extends StreamableBaseTest {

    @Test
    public void errorCompleted() {
        Streamable.error(new TestException())
        .onErrorComplete()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void errorAfterItems() {
        Streamable.concat(List.of(Streamable.just(1, 2), Streamable.error(new TestException())))
        .onErrorComplete()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);
    }

    @Test
    public void normalUntouched() {
        Streamable.range(1, 5)
        .onErrorComplete()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void emptyUntouched() {
        Streamable.empty()
        .onErrorComplete()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void concatErrorCompleted() {
        // concat stops at the first erroring inner source (ErrorMode.IMMEDIATE)
        Streamable.concat(List.of(Streamable.just(1), Streamable.<Integer>error(new TestException()), Streamable.just(9)))
        .onErrorComplete()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void predicateAccepted() {
        Streamable.error(new TestException())
        .onErrorComplete(e -> e instanceof TestException)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void predicateRejected() {
        Streamable.error(new TestException())
        .onErrorComplete(_ -> false)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void predicateSelectsByType() {
        Streamable.error(new TestException())
        .onErrorComplete(e -> !(e instanceof TestException))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void predicateAcceptedKeepsItems() {
        Streamable.concat(List.of(Streamable.just(1, 2), Streamable.error(new TestException())))
        .onErrorComplete(e -> e instanceof TestException)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);
    }

    @Test
    public void predicateRejectedKeepsItems() {
        Streamable.concat(List.of(Streamable.just(1, 2), Streamable.error(new TestException())))
        .onErrorComplete(_ -> false)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1, 2);
    }

    @Test
    public void predicateNormalUntouched() {
        Streamable.range(1, 5)
        .onErrorComplete(_ -> true)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void nullPredicate() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).onErrorComplete(null));
    }
}
