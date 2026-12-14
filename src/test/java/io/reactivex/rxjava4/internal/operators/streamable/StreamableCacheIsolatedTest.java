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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import io.reactivex.rxjava4.disposables.CompositeDisposable;

@Isolated
public class StreamableCacheIsolatedTest extends StreamableBaseTest {

    @Test
    public void cacheConcurrentRealizationStreamsSourceOnce() throws Exception {
        var source = new StreamableCacheTest.CountingSource(1, 2, 3, 4, 5);

        var cached = source.cache();
        var barrier = new CyclicBarrier(4);

        try (var executor = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<Future<List<Integer>>>();
            for (int i = 0; i < 4; i++) {
                futures.add(executor.submit(() -> {
                    barrier.await(5, TimeUnit.SECONDS);
                    return StreamableCacheTest.pullAll(cached.stream(new CompositeDisposable()));
                }));
            }
            for (var f : futures) {
                assertEquals(List.of(1, 2, 3, 4, 5), f.get(5, TimeUnit.SECONDS));
            }
        }

        assertEquals(1, source.realizations.get(), "The source was streamed more than once");
    }
}
