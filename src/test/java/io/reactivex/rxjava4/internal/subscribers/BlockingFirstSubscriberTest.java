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

package io.reactivex.rxjava4.internal.subscribers;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.RxJavaTest;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.exceptions.UndeliverableException;
import io.reactivex.rxjava4.internal.subscriptions.BooleanSubscription;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;
import io.reactivex.rxjava4.testsupport.TestHelper;

public class BlockingFirstSubscriberTest extends RxJavaTest {

    @Test
    public void errorAfterInterruptedBlockingGetIsReported() {
        List<Throwable> pluginErrors = TestHelper.trackPluginErrors();
        try {
            BlockingFirstSubscriber<Integer> bf = new BlockingFirstSubscriber<>();
            bf.onSubscribe(new BooleanSubscription());

            Thread.currentThread().interrupt();
            try {
                bf.blockingGet();
                fail("Should have thrown");
            } catch (RuntimeException ex) {
                assertTrue(ex.getCause() instanceof InterruptedException);
            } finally {
                Thread.interrupted();
            }

            TestException error = new TestException();
            bf.onError(error);

            assertEquals(1, pluginErrors.size(), "" + pluginErrors);
            assertTrue(pluginErrors.getFirst() instanceof UndeliverableException, "" + pluginErrors);
            assertSame(error, pluginErrors.getFirst().getCause());
        } finally {
            RxJavaPlugins.reset();
        }
    }

    @Test
    public void errorIsRethrownNormally() {
        BlockingFirstSubscriber<Integer> bf = new BlockingFirstSubscriber<>();
        bf.onSubscribe(new BooleanSubscription());

        TestException error = new TestException();
        bf.onError(error);

        try {
            bf.blockingGet();
            fail("Should have thrown");
        } catch (TestException expected) {
            assertSame(error, expected);
        }
    }

    @Test
    public void secondErrorAfterValueGoesToThePluginHandler() {
        List<Throwable> pluginErrors = TestHelper.trackPluginErrors();
        try {
            BlockingFirstSubscriber<Integer> bf = new BlockingFirstSubscriber<>();
            bf.onSubscribe(new BooleanSubscription());

            bf.onNext(1);

            TestException error = new TestException();
            bf.onError(error);

            assertEquals(1, pluginErrors.size(), "" + pluginErrors);
            assertTrue(pluginErrors.getFirst() instanceof UndeliverableException, "" + pluginErrors);
            assertSame(error, pluginErrors.getFirst().getCause());
        } finally {
            RxJavaPlugins.reset();
        }
    }
}
