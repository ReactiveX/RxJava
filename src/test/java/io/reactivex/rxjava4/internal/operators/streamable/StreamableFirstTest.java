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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.NoSuchElementException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.processors.DispatchStreamProcessor;
import io.reactivex.rxjava4.schedulers.Schedulers;
import io.reactivex.rxjava4.testsupport.TestHelper;

public class StreamableFirstTest extends StreamableBaseTest {

    @Test
    public void firstElementNormal() throws Throwable {
        Streamable.range(1, 5)
        .firstElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void firstElementJustOne() throws Throwable {
        Streamable.just(1)
        .firstElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void firstElementEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .firstElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void firstElementError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .firstElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void firstElementIntervalRange() throws Throwable {
        Streamable.intervalRange(1, 5, 1, 1, TimeUnit.MILLISECONDS, Schedulers.single())
        .firstElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1L);
    }

    @Test
    public void firstDefaultNormal() throws Throwable {
        Streamable.range(1, 5)
        .first(100)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void firstDefaultEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .first(6)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(6);
    }

    @Test
    public void firstDefaultError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .first(42)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void firstDefaultNullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.range(1, 5).first(null));
    }

    @Test
    public void firstOrErrorNormal() throws Throwable {
        Streamable.range(1, 5)
        .firstOrError()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void firstOrErrorEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .firstOrError()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NoSuchElementException.class);
    }

    @Test
    public void firstOrErrorError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .firstOrError()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void asyncFirstElement() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var to = dsp.firstElement()
        .test();

        to.awaitOnSubscribe(1, TimeUnit.SECONDS);

        awaitStreamers(dsp, 1000);

        dsp.next(1).toCompletableFuture().join();
        dsp.next(2).toCompletableFuture().join();
        dsp.finish(null).toCompletableFuture().join();

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void finallyCrash() throws Throwable {
        StreamableFailingFinish.MAIN_COMPLETES
        .firstOrError()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void cancelled() throws Throwable {
        var dsp = new DispatchStreamProcessor<>();

        var to = dsp.firstElement()
        .test();

        to.awaitOnSubscribe(1, TimeUnit.SECONDS);

        awaitStreamers(dsp, 1000);

        to.dispose();

        awaitNoStreamers(dsp, 1000);
    }

    @Test
    public void hasSource() {
        var source = Streamable.range(1, 5);

        var operator = source.firstElement();

        assertTrue(operator instanceof HasUpstreamStreamableSource<?> huss && source == huss.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + operator);
    }

    @Test
    public void firstStageNormal() throws Throwable {
        assertEquals(1, Streamable.range(1, 5)
        .firstStage(100)
        .toCompletableFuture()
        .get());
    }

    @Test
    public void firstStageEmpty() throws Throwable {
        assertEquals(100, Streamable.<Integer>empty()
        .firstStage(100)
        .toCompletableFuture()
        .get());
    }

    @Test
    public void firstStageError() throws Throwable {
        TestHelper.assertError(Streamable.<Integer>error(new TestException())
        .firstStage(100)
        .toCompletableFuture(), TestException.class);
    }

    @Test
    public void firstOrErrorStageNormal() throws Throwable {
        assertEquals(1, Streamable.just(1)
        .firstOrErrorStage()
        .toCompletableFuture()
        .get());
    }

    @Test
    public void firstOrErrorStageEmpty() throws Throwable {
        TestHelper.assertError(Streamable.<Integer>empty()
        .firstOrErrorStage()
        .toCompletableFuture(), NoSuchElementException.class);
    }

    @Test
    public void firstOrErrorStageError() throws Throwable {
        TestHelper.assertError(Streamable.<Integer>error(new TestException())
        .firstOrErrorStage()
        .toCompletableFuture(), TestException.class);
    }
}
