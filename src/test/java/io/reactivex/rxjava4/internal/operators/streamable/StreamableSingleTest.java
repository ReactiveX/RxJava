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
import static org.junit.jupiter.api.Assertions.assertEquals;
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

public class StreamableSingleTest extends StreamableBaseTest {

    @Test
    public void singleNormal() throws Throwable {
        Streamable.just(1)
        .single(100)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void singleDefaultEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .single(6)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(6);
    }

    @Test
    public void singleDefaultMoreThanOne() throws Throwable {
        Streamable.range(1, 5)
        .single(100)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IllegalArgumentException.class);
    }

    @Test
    public void singleDefaultError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .single(100)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void singleDefaultNullCheck() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).single(null));
    }

    @Test
    public void singleElementNormal() throws Throwable {
        Streamable.just(1)
        .singleElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void singleElementEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .singleElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void singleElementMoreThanOne() throws Throwable {
        Streamable.range(1, 5)
        .singleElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IllegalArgumentException.class);
    }

    @Test
    public void singleElementError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .singleElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void singleElementIntervalRange() throws Throwable {
        Streamable.intervalRange(1, 1, 1, 1, TimeUnit.MILLISECONDS, Schedulers.single())
        .singleElement()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1L);
    }

    @Test
    public void singleOrErrorNormal() throws Throwable {
        Streamable.just(1)
        .singleOrError()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void singleOrErrorEmpty() throws Throwable {
        Streamable.<Integer>empty()
        .singleOrError()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NoSuchElementException.class);
    }

    @Test
    public void singleOrErrorMoreThanOne() throws Throwable {
        Streamable.range(1, 5)
        .singleOrError()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IllegalArgumentException.class);
    }

    @Test
    public void singleOrErrorError() throws Throwable {
        Streamable.<Integer>error(new TestException("error"))
        .singleOrError()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void asyncSingle() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var to = dsp.single(100)
        .test();

        to.awaitOnSubscribe(1, TimeUnit.SECONDS);

        awaitStreamers(dsp, 1000);

        dsp.next(1).toCompletableFuture().join();
        dsp.finish(null).toCompletableFuture().join();

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void asyncSingleMoreThanOne() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var to = dsp.singleElement()
        .test();

        to.awaitOnSubscribe(1, TimeUnit.SECONDS);

        awaitStreamers(dsp, 1000);

        dsp.next(1).toCompletableFuture().join();
        dsp.next(2).toCompletableFuture().join();

        to.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IllegalArgumentException.class);
    }

    @Test
    public void finallyCrash() throws Throwable {
        StreamableFailingFinish.MAIN_COMPLETES
        .single(7)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void cancelled() throws Throwable {
        var dsp = new DispatchStreamProcessor<>();

        var to = dsp.singleOrError()
        .test();

        to.awaitOnSubscribe(1, TimeUnit.SECONDS);

        awaitStreamers(dsp, 1000);

        to.dispose();

        awaitNoStreamers(dsp, 1000);
    }

    @Test
    public void hasSource() {
        var source = Streamable.just(1);

        var operator = source.singleElement();

        assertTrue(operator instanceof HasUpstreamStreamableSource<?> huss && source == huss.source(),
                "HasUpstreamStreamableSource not supported or source() returns something unexpected: " + operator);
    }

    @Test
    public void singleStageNormal() throws Throwable {
        assertEquals(1, Streamable.just(1)
        .singleStage(100)
        .toCompletableFuture()
        .get());
    }

    @Test
    public void singleStageEmpty() throws Throwable {
        assertEquals(100, Streamable.<Integer>empty()
        .singleStage(100)
        .toCompletableFuture()
        .get());
    }

    @Test
    public void singleStageMoreThanOne() throws Throwable {
        TestHelper.assertError(Streamable.range(1, 5)
        .singleStage(100)
        .toCompletableFuture(), IllegalArgumentException.class);
    }

    @Test
    public void singleStageError() throws Throwable {
        TestHelper.assertError(Streamable.<Integer>error(new TestException())
        .singleStage(100)
        .toCompletableFuture(), TestException.class);
    }

    @Test
    public void singleOrErrorStageNormal() throws Throwable {
        assertEquals(1, Streamable.just(1)
        .singleOrErrorStage()
        .toCompletableFuture()
        .get());
    }

    @Test
    public void singleOrErrorStageEmpty() throws Throwable {
        TestHelper.assertError(Streamable.<Integer>empty()
        .singleOrErrorStage()
        .toCompletableFuture(), NoSuchElementException.class);
    }

    @Test
    public void singleOrErrorStageMoreThanOne() throws Throwable {
        TestHelper.assertError(Streamable.range(1, 5)
        .singleOrErrorStage()
        .toCompletableFuture(), IllegalArgumentException.class);
    }

    @Test
    public void singleOrErrorStageError() throws Throwable {
        TestHelper.assertError(Streamable.<Integer>error(new TestException())
        .singleOrErrorStage()
        .toCompletableFuture(), TestException.class);
    }
}
