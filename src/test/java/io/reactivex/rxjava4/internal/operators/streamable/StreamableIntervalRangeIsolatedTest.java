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

import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.reactivex.rxjava4.testsupport.TestHelper;

@Isolated
public class StreamableIntervalRangeIsolatedTest extends StreamableBaseTest {
    @ParameterizedTest
    @ValueSource(longs = {2, 6})
    public void timerRunNextRace(long end) {
        for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {

            var streamer = new StreamableIntervalRange.IntervalStreamer(1, end);

            AtomicReference<CompletionStage<Boolean>> result = new AtomicReference<>();
            Runnable r2 = () -> result.lazySet(streamer.next());

            TestHelper.race(streamer, r2);

            result.get().toCompletableFuture().join();

            assertEquals(1, streamer.current());
        }
    }
}
