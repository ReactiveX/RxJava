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

import java.util.concurrent.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.Streamable;

public class StreamableTestSubscriberTest extends StreamableBaseTest {

    @Test
    public void initialRequestLimitsValues() throws Throwable {
        Streamable.range(1, 5)
        .test(3)
        .awaitDone(5, TimeUnit.SECONDS)
        .assertValueCount(3)
        .assertNotComplete();
    }

    @Test
    public void initialRequestUnboundedCompletes() throws Throwable {
        Streamable.range(1, 5)
        .test(Long.MAX_VALUE)
        .awaitDone(5, TimeUnit.SECONDS)
        .assertResult(1, 2, 3, 4, 5);
    }

    @Test
    public void initialRequestCancelImmediately() {
        var ts = Streamable.range(1, 5)
        .test(1, true);

        assertTrue(ts.isCancelled());

        ts.awaitDone(5, TimeUnit.SECONDS)
        .assertFailure(CancellationException.class);
    }
}
