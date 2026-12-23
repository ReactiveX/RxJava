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

import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.CompletionStageDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.testsupport.TestHelper;

public class CompletionStageDisposableTest extends StreamableBaseTest {

    @Test
    public void tagCorrectlySet() {
        assertEquals("class io.reactivex.rxjava4.internal.operators.streamable.CompletionStageDisposableTest.tagCorrectlySet()",
                CompletionStageDisposable.getTag());
    }

    @Test
    public void clearAllocationTraceRace() {
        var callback = CompletionStageDisposable.getAllocationTrace();
        var tag = CompletionStageDisposable.getTag();
        var stage = CompletableFuture.completedFuture(1);

        try {
            for (int i = 0; i < TestHelper.RACE_DEFAULT_LOOPS; i++) {
                CompletionStageDisposable.setAllocationTrace(callback, tag);

                TestHelper.race(() -> {
                    try (var d = new CompletionStageDisposable<>(stage, Disposable.empty())) {
                        d.await();
                    }
                }, () -> CompletionStageDisposable.setAllocationTrace(null, null));
            }
        } finally {
            CompletionStageDisposable.setAllocationTrace(callback, tag);
        }
    }
}
