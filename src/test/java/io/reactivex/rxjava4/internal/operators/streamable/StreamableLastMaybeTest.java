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
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.processors.DispatchStreamProcessor;
import io.reactivex.rxjava4.schedulers.Schedulers;

public class StreamableLastMaybeTest extends StreamableBaseTest {

    @Test
    public void lastElementNormal() throws Throwable {
        Streamable.range(1, 5)
        .lastElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(5);
    }

    @Test
    public void lastElementJustOne() throws Throwable {
        Streamable.just(1)
        .lastElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void lastElementEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .lastElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void lastElementError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .lastElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void lastElementIntervalRange() throws Throwable {
        Streamable.intervalRange(1, 5, 1, 1, TimeUnit.MILLISECONDS, Schedulers.single())
        .lastElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(5L);
    }

    @Test
    public void asyncLastElement() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var to = dsp.lastElement()
        .test();

        to.awaitOnSubscribe(1, TimeUnit.SECONDS);

        awaitStreamers(dsp, 1000);

        dsp.next(1).toCompletableFuture().join();
        dsp.next(2).toCompletableFuture().join();
        dsp.finish(null).toCompletableFuture().join();

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(2);
    }

    @Test
    public void finallyCrash() throws Throwable {
        StreamableFailingFinish.MAIN_COMPLETES
        .lastElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void cancelled() throws Throwable {
        var dsp = new DispatchStreamProcessor<>();

        var to = dsp.lastElement()
        .test();

        to.awaitOnSubscribe(1, TimeUnit.SECONDS);

        awaitStreamers(dsp, 1000);

        to.dispose();

        awaitNoStreamers(dsp, 1000);
    }

    @Test
    public void hasSource() {
        var source = Streamable.range(1, 5);

        var operator = source.lastElement();

        assertTrue(operator instanceof HasUpstreamStreamableSource<?> huss && source == huss.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + operator);
    }
}
