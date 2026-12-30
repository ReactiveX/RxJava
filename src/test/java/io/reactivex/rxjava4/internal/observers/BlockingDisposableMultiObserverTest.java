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

import java.util.List;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.exceptions.UndeliverableException;
import io.reactivex.rxjava4.observers.TestObserver;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;
import io.reactivex.rxjava4.testsupport.TestHelper;

public class BlockingDisposableMultiObserverTest extends RxJavaTest {

    @Test
    public void errorAfterDisposeIsReported() {
        List<Throwable> pluginErrors = TestHelper.trackPluginErrors();
        try {
            BlockingDisposableMultiObserver<Integer> bdo = new BlockingDisposableMultiObserver<>();
            bdo.onSubscribe(Disposable.empty());

            bdo.dispose();

            TestException error = new TestException();
            bdo.onError(error);

            assertEquals(1, pluginErrors.size(), "" + pluginErrors);
            assertTrue(pluginErrors.getFirst() instanceof UndeliverableException, "" + pluginErrors);
            assertSame(error, pluginErrors.getFirst().getCause());
        } finally {
            RxJavaPlugins.reset();
        }
    }

    @Test
    public void errorWithoutGiveUpIsStillDelivered() {
        List<Throwable> pluginErrors = TestHelper.trackPluginErrors();
        try {
            BlockingDisposableMultiObserver<Integer> bdo = new BlockingDisposableMultiObserver<>();
            bdo.onSubscribe(Disposable.empty());

            TestException error = new TestException();
            bdo.onError(error);

            TestObserver<Integer> to = new TestObserver<>();
            to.onSubscribe(Disposable.empty());
            bdo.blockingConsume((MaybeObserver<Integer>) to);

            to.assertFailure(TestException.class);

            assertTrue(pluginErrors.isEmpty(), "" + pluginErrors);
        } finally {
            RxJavaPlugins.reset();
        }
    }

    @Test
    public void interruptedBlockingConsumeReportsLaterFailure() {
        List<Throwable> pluginErrors = TestHelper.trackPluginErrors();
        try {
            BlockingDisposableMultiObserver<Integer> bdo = new BlockingDisposableMultiObserver<>();
            bdo.onSubscribe(Disposable.empty());

            TestObserver<Integer> to = new TestObserver<>();
            to.onSubscribe(Disposable.empty());

            Thread.currentThread().interrupt();
            try {
                bdo.blockingConsume((MaybeObserver<Integer>) to);
            } finally {
                Thread.interrupted();
            }

            to.assertFailure(InterruptedException.class);

            TestException error = new TestException();
            bdo.onError(error);

            assertEquals(1, pluginErrors.size(), "" + pluginErrors);
            assertTrue(pluginErrors.getFirst() instanceof UndeliverableException, "" + pluginErrors);
            assertSame(error, pluginErrors.getFirst().getCause());
        } finally {
            RxJavaPlugins.reset();
        }
    }
}
