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

import java.util.concurrent.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.processors.DispatchStreamProcessor;
import io.reactivex.rxjava4.subscribers.TestSubscriber;
import io.reactivex.rxjava4.testsupport.TestHelper;

@Isolated
public class DispatchStreamProcessorIsolatedTest extends StreamableBaseTest {

    @Test
    public void raceToStream() throws Throwable {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
            var dsp = new DispatchStreamProcessor<Integer>();

            assertFalse(dsp.hasStreamers(), "dsp has streamers?");
            assertFalse(dsp.hasComplete(), "dsp has completed?");
            assertFalse(dsp.hasThrowable(), "dsp has throwable?");
            assertNull(dsp.getThrowable(), "dsp has a non-null throwable?");

            var ts = new TestSubscriber<>();
            var ts2 = new TestSubscriber<>();

            // Close the executor after cancellation so the asynchronous subscribe
            // tasks finish before StreamableBaseTest checks their CompletionStages.
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                try {
                    Runnable r1 = () -> dsp.subscribe(ts, executor);
                    Runnable r2 = () -> dsp.subscribe(ts2, executor);

                    TestHelper.race(r1, r2);

                    ts.awaitOnSubscribe(1, TimeUnit.SECONDS);
                    ts2.awaitOnSubscribe(1, TimeUnit.SECONDS);

                    // Both subscribers must be fully attached before cancellation,
                    // otherwise a late stream() can re-add a streamer after the wait.
                    assertHasStreamers(dsp, 1000, 2);

                    ts.cancel();
                    ts2.cancel();

                    assertNoStreamers(dsp, 1000);
                    assertFalse(dsp.hasComplete(), "dsp has completed?");
                    assertFalse(dsp.hasThrowable(), "dsp has throwable?");
                    assertNull(dsp.getThrowable(), "dsp has a non-null throwable?");
                } finally {
                    ts.cancel();
                    ts2.cancel();
                }
            }
        }
    }
}
