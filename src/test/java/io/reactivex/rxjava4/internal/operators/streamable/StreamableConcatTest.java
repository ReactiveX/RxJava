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

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableConcatTest extends StreamableBaseTest {

    @Test
    public void normal() throws Throwable {
        Streamable.concat(Streamable.fromArray(
                Streamable.range(1, 5),
                Streamable.range(6, 5),
                Streamable.range(11, 5)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(
                1, 2, 3, 4, 5,
                6, 7, 8, 9, 10,
                11, 12, 13, 14, 15
                );
    }

    @Test
    public void normalHidden() throws Throwable {
        Streamable.concat(Streamable.fromArray(
                Streamable.range(1, 5).hide(),
                Streamable.range(6, 5).hide(),
                Streamable.range(11, 5).hide()))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(
                1, 2, 3, 4, 5,
                6, 7, 8, 9, 10,
                11, 12, 13, 14, 15
                );
    }

    @Test
    public void crash() throws Throwable {
        Streamable.concat(Streamable.fromArray(
                Streamable.range(1, 5),
                Streamable.error(new TestException()),
                Streamable.range(11, 5)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class,
                1, 2, 3, 4, 5);
    }

    @Test
    public void emptyInner() throws Throwable {
        Streamable.concat(Streamable.fromArray(
                Streamable.<Integer>empty(),
                Streamable.range(1, 5),
                Streamable.<Integer>empty(),
                Streamable.range(6, 5)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
    }

    @Test
    public void none() throws Throwable {
        Streamable.concat(Streamable.<Streamable<Integer>>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void solo() throws Throwable {
        Streamable.concat(Streamable.fromArray(Streamable.range(1, 5)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void resubscription() throws Throwable {
        var source = Streamable.concat(Streamable.fromArray(
                Streamable.range(1, 3),
                Streamable.range(4, 3)));

        source.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5, 6);

        source.test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5, 6);
    }

    @Test
    public void cancellation() throws Throwable {
        var ts = Streamable.concat(Streamable.fromArray(
                Streamable.range(1, 5),
                Streamable.never()))
        .test();

        ts.awaitOnSubscribe(1, TimeUnit.SECONDS);
        ts.awaitCount(5);
        ts.cancel();
        ts.assertNotComplete();
    }

    @Test
    public void nullSource() {
        assertThrows(NullPointerException.class,
                () -> Streamable.concat((Streamable<Streamable<Integer>>)null));
    }
}
