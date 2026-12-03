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

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;

public class StreamableBufferTest extends StreamableBaseTest {

    @Test
    public void bufferExact() throws Throwable {
        Streamable.range(1, 6)
        .buffer(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2), List.of(3, 4), List.of(5, 6));
    }

    @Test
    public void bufferRemainder() throws Throwable {
        Streamable.range(1, 5)
        .buffer(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1, 2), List.of(3, 4), List.of(5));
    }

    @Test
    public void bufferEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .buffer(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void bufferSingleIncomplete() throws Throwable {
        Streamable.just(1)
        .buffer(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1));
    }

    @Test
    public void bufferCountOne() throws Throwable {
        Streamable.range(1, 3)
        .buffer(1)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(List.of(1), List.of(2), List.of(3));
    }

    @Test
    public void bufferError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .buffer(2)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void bufferInvalidCountRejected() {
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).buffer(0));
        assertThrows(IllegalArgumentException.class, () -> Streamable.just(1).buffer(-1));
    }
}
