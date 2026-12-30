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

package io.reactivex.rxjava4.internal.observers;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.RxJavaTest;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.exceptions.UndeliverableException;
import io.reactivex.rxjava4.internal.util.NotificationLite;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;
import io.reactivex.rxjava4.testsupport.TestHelper;

public class BlockingObserverTest extends RxJavaTest {

    @Test
    public void dispose() {
        Queue<Object> q = new ArrayDeque<>();

        BlockingObserver<Object> bo = new BlockingObserver<>(q);

        bo.dispose();

        assertEquals(BlockingObserver.TERMINATED, q.poll());

        bo.dispose();

        assertNull(q.poll());
    }

    @Test
    public void errorParkedBeforeDisposeIsReported() {
        List<Throwable> pluginErrors = TestHelper.trackPluginErrors();
        try {
            BlockingObserver<Integer> bo = new BlockingObserver<>(new ArrayDeque<>());
            bo.onSubscribe(Disposable.empty());

            bo.onNext(1);

            TestException error = new TestException();
            bo.onError(error);

            bo.dispose();

            assertEquals(1, pluginErrors.size(), "" + pluginErrors);
            assertTrue(pluginErrors.getFirst() instanceof UndeliverableException, "" + pluginErrors);
            assertSame(error, pluginErrors.getFirst().getCause());
        } finally {
            RxJavaPlugins.reset();
        }
    }

    @Test
    public void errorOfferedAfterDisposeIsReported() {
        List<Throwable> pluginErrors = TestHelper.trackPluginErrors();
        try {
            BlockingObserver<Integer> bo = new BlockingObserver<>(new ArrayDeque<>());
            bo.onSubscribe(Disposable.empty());

            bo.dispose();

            TestException error = new TestException();
            bo.onError(error);

            assertEquals(1, pluginErrors.size(), "" + pluginErrors);
            assertTrue(pluginErrors.getFirst() instanceof UndeliverableException, "" + pluginErrors);
            assertSame(error, pluginErrors.getFirst().getCause());
        } finally {
            RxJavaPlugins.reset();
        }
    }

    @Test
    public void errorWithoutDisposeIsStillQueued() {
        List<Throwable> pluginErrors = TestHelper.trackPluginErrors();
        try {
            Queue<Object> q = new ArrayDeque<>();

            BlockingObserver<Integer> bo = new BlockingObserver<>(q);
            bo.onSubscribe(Disposable.empty());

            TestException error = new TestException();
            bo.onError(error);

            assertTrue(NotificationLite.isError(q.peek()), "" + q);
            assertTrue(pluginErrors.isEmpty(), "" + pluginErrors);
        } finally {
            RxJavaPlugins.reset();
        }
    }
}
