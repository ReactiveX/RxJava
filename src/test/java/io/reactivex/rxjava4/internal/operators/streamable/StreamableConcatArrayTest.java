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

import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.core.config.StandardBufferedConfig;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.processors.DispatchStreamProcessor;

public class StreamableConcatArrayTest extends StreamableBaseTest {

    /**
     * A source that counts how many times it was streamed and then signals a single item.
     */
    static final class CountingSource implements Streamable<Integer> {

        final AtomicInteger started = new AtomicInteger();

        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            started.incrementAndGet();
            return Streamable.just(9).stream(cancellation);
        }
    }

    static Streamable<Integer> errorSource() {
        return Streamable.error(new TestException("inner"));
    }

    // ------------------------------------------------------------------------------------------
    // concatArray(sources)
    // ------------------------------------------------------------------------------------------

    @Test
    public void concatArrayNormal() throws Throwable {
        Streamable.concatArray(Streamable.just(1, 2), Streamable.just(3), Streamable.just(4, 5))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void concatArrayEmpty() throws Throwable {
        Streamable.<Integer>concatArray()
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void concatArraySingleSource() throws Throwable {
        Streamable.concatArray(Streamable.just(1, 2))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2);
    }

    @Test
    public void concatArrayEmptySourcesAmong() throws Throwable {
        Streamable.concatArray(Streamable.<Integer>empty(), Streamable.just(1), Streamable.<Integer>empty())
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1);
    }

    @Test
    public void concatArrayStreamsSourcesOneAfterTheOther() throws Throwable {
        var first = new DispatchStreamProcessor<Integer>();
        var second = new CountingSource();

        var ts = Streamable.concatArray(first, second).test();

        awaitStreamers(first, 1000);
        assertEquals(0, second.started.get(), "The next source must not be streamed while the current one runs");

        first.next(1).toCompletableFuture().join();
        first.finish(null).toCompletableFuture().join();

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 9);

        assertEquals(1, second.started.get());
    }

    @Test
    public void concatArrayErrorStopsAtFailingSource() throws Throwable {
        var third = new CountingSource();

        Streamable.concatArray(Streamable.just(1), errorSource(), third)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);

        assertEquals(0, third.started.get(), "The source after the failure must not start");
    }

    @Test
    public void concatArrayNullSourceFails() throws Throwable {
        Streamable.concatArray(Streamable.just(1), null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class, 1);
    }

    @Test
    public void concatArrayNullSourceFirstFails() throws Throwable {
        Streamable.<Integer>concatArray((Streamable<Integer>) null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class);
    }

    @Test
    public void concatArrayNullArray() {
        assertThrows(NullPointerException.class, () -> Streamable.<Integer>concatArray((Streamable<Integer>[]) null));
    }

    // ------------------------------------------------------------------------------------------
    // concatArray(config, sources)
    // ------------------------------------------------------------------------------------------

    @Test
    public void concatArrayConfigNormal() throws Throwable {
        Streamable.concatArray(new StandardBufferedConfig(ErrorMode.IMMEDIATE, 8),
                Streamable.just(1, 2), Streamable.just(3), Streamable.just(4))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4);
    }

    @Test
    public void concatArrayConfigEmpty() throws Throwable {
        Streamable.<Integer>concatArray(StandardBufferedConfig.DELAY_ERRORS)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult();
    }

    @Test
    public void concatArrayConfigImmediateErrorSkipsBufferedSources() throws Throwable {
        var third = new CountingSource();

        Streamable.concatArray(new StandardBufferedConfig(ErrorMode.IMMEDIATE, 8),
                Streamable.just(1), errorSource(), third)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);

        assertEquals(0, third.started.get(), "The buffered source after the failure must not start");
    }

    @Test
    public void concatArrayConfigEndDelaysError() throws Throwable {
        Streamable.concatArray(StandardBufferedConfig.DELAY_ERRORS,
                Streamable.just(1), errorSource(), Streamable.just(3))
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1, 3);
    }

    @Test
    public void concatArrayConfigBoundaryStopsAtFailingSource() throws Throwable {
        var fourth = new CountingSource();

        Streamable.concatArray(StandardBufferedConfig.DELAY_ERRORS_BOUNDARY,
                Streamable.just(1), errorSource(), Streamable.just(3), fourth)
        .test()
        .awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(TestException.class, 1);

        assertEquals(0, fourth.started.get(), "The source after the failure must not start");
    }

    @Test
    public void concatArrayConfigNullElementFailsAtIndex() throws Throwable {
        var ts = Streamable.concatArray(new StandardBufferedConfig(ErrorMode.IMMEDIATE, 1),
                Streamable.just(1), null)
        .test()
        .awaitDone(5, TimeUnit.SECONDS);

        var errors = ts.errors();
        assertEquals(1, errors.size());
        var npe = (NullPointerException) errors.get(0);
        assertEquals("Item at index 1 is null.", npe.getMessage());
    }

    @Test
    public void concatArrayConfigNullParameters() {
        var config = StandardBufferedConfig.DEFAULT;

        assertThrows(NullPointerException.class, () -> Streamable.concatArray((StandardBufferedConfig) null, Streamable.just(1)));
        assertThrows(NullPointerException.class, () -> Streamable.<Integer>concatArray(config, (Streamable<Integer>[]) null));
    }

    @Test
    public void concatArrayConfigReadsTheSourceArrayAhead() throws Throwable {
        var first = new DispatchStreamProcessor<Integer>();

        var ts = Streamable.concatArray(new StandardBufferedConfig(ErrorMode.IMMEDIATE, 8),
                first, Streamable.just(1), null)
        .test();

        // the buffered source is still waiting for its first item while the source
        // array is read up to the invalid element
        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(NullPointerException.class)
        .assertValueCount(0);

        assertEquals("Item at index 2 is null.", ts.errors().get(0).getMessage());

        assertNoStreamers(first, 1000);
    }
}
