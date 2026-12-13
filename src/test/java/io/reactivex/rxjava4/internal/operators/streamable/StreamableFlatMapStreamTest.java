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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.processors.DispatchStreamProcessor;

public class StreamableFlatMapStreamTest extends StreamableBaseTest {

    @Test
    public void flatMapStreamNormal() {
        Streamable.range(1, 3)
        .flatMapStream(v -> Stream.of(v * 10, v * 10 + 1))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);
    }

    @Test
    public void flatMapStreamEmptyInner() {
        Streamable.range(1, 3)
        .flatMapStream(v -> v == 2 ? Stream.<Integer>empty() : Stream.of(v * 10))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 30);
    }

    @Test
    public void flatMapStreamUpstreamEmpty() {
        Streamable.<Integer>empty()
        .flatMapStream(v -> Stream.of(v))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void flatMapStreamMapperCrash() {
        Streamable.just(1)
        .flatMapStream(_ -> {
            throw new TestException();
        })
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);
    }

    @Test
    public void flatMapStreamNullInner() {
        Streamable.just(1)
        .flatMapStream(_ -> null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void flatMapStreamClosesOnTerminal() {
        var hasClosed = new AtomicBoolean();

        Streamable.range(1, 3)
        .flatMapStream(v -> Stream.of(v * 10, v * 10 + 1).onClose(() -> hasClosed.set(true)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);

        assertTrue(hasClosed.get(), "Close not called");
    }

    @Test
    public void flatMapStreamConfigClosesOnTerminal() {
        var hasClosed = new AtomicBoolean();

        Streamable.range(1, 3)
        .flatMapStream(v -> Stream.of(v * 10, v * 10 + 1).onClose(() -> hasClosed.set(true)), StandardBufferedConfig.MIN_DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);

        assertTrue(hasClosed.get(), "Close not called");
    }

    @Test
    public void flatMapStreamCloseCrashSurfaces() {
        var hasClosed = new AtomicBoolean();

        Streamable.range(1, 3)
        .flatMapStream(v -> Stream.of(v * 10, v * 10 + 1).onClose(() -> {
            hasClosed.set(true);
            throw new TestException();
        }))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10, 11);

        assertTrue(hasClosed.get(), "Close not called");
    }

    @Test
    public void flatMapStreamClosesOnInnerError() {
        var hasClosed = new AtomicBoolean();

        Streamable.just(1)
        .flatMapStream(_ -> Stream.<Integer>iterate(1, i -> i + 1).limit(3)
                .<Integer>map(_ -> {
                    throw new TestException();
                })
                .onClose(() -> hasClosed.set(true)))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class);

        assertTrue(hasClosed.get(), "Close not called");
    }

    @Test
    public void flatMapStreamSingleUseStream() {
        var stream = Stream.of(1, 2, 3);
        stream.forEach(_ -> { });

        Streamable.just(1)
        .flatMapStream(_ -> stream)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(IllegalStateException.class);
    }

    @Test
    public void flatMapStreamConfigNormal() {
        Streamable.range(1, 3)
        .flatMapStream(v -> Stream.of(v * 10, v * 10 + 1), StandardBufferedConfig.MIN_DEFAULT)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(10, 11, 20, 21, 30, 31);
    }

    @Test
    public void flatMapStreamConfigUpstreamError() throws Throwable {
        var dsp = new DispatchStreamProcessor<Integer>();

        var ts = dsp.flatMapStream(v -> Stream.of(v * 10), StandardBufferedConfig.MIN_DEFAULT)
        .test();

        awaitStreamers(dsp, 1000);

        dsp.next(1).toCompletableFuture().join();

        // The bufferSize of MIN_DEFAULT lets the operator pull the upstream again
        // before the inner source produces anything, and its IMMEDIATE error mode
        // would relay the upstream error the moment it arrives, possibly ahead of
        // the mapped value. Wait for the value first so the error delivery can not
        // race the inner drain, then verify the value is kept and the error follows.
        ts.awaitCount(1);

        dsp.finish(new TestException("outer")).toCompletableFuture().join();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 10);
    }

    @Test
    public void flatMapStreamNullChecks() {
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapStream(null));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapStream(null, StandardBufferedConfig.DEFAULT));
        assertThrows(NullPointerException.class, () -> Streamable.just(1).flatMapStream(v -> Stream.of(v), (StandardBufferedConfig)null));
    }
}
