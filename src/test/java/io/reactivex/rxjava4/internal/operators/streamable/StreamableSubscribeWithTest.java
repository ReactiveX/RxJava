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

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.subscribers.TestSubscriber;

public class StreamableSubscribeWithTest extends StreamableBaseTest {

    @Test
    public void returnsTheSubscriber() {
        var ts = new TestSubscriber<Integer>();

        var out = Streamable.just(1, 2).subscribeWith(ts);

        assertSame(ts, out, "the subscriber was not returned");
        out.awaitDone(5, TimeUnit.SECONDS).assertResult(1, 2);
    }

    @Test
    public void returnsTheSubscriberType() {
        final class PlainSubscriber extends TestSubscriber<Integer> { }

        var out = Streamable.just(1).subscribeWith(new PlainSubscriber());

        out.awaitDone(5, TimeUnit.SECONDS).assertResult(1);
        assertInstanceOf(PlainSubscriber.class, out);
    }

    @Test
    public void empty() {
        var ts = new TestSubscriber<Integer>();

        Streamable.<Integer>empty().subscribeWith(ts).awaitDone(5, TimeUnit.SECONDS).assertResult();
    }

    @Test
    public void error() {
        var ts = new TestSubscriber<Integer>();

        Streamable.<Integer>error(new TestException())
        .subscribeWith(ts)
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void nullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).subscribeWith(null));
    }
}
