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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.exceptions.UndeliverableException;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;
import io.reactivex.rxjava4.testsupport.TestHelper;

public class BlockingFirstObserverTest extends RxJavaTest {

    @Test
    public void firstValueOnly() {
        BlockingFirstObserver<Integer> bf = new BlockingFirstObserver<>();
        Disposable d = Disposable.empty();
        bf.onSubscribe(d);

        bf.onNext(1);

        assertTrue(d.isDisposed());

        assertEquals(1, bf.value.intValue());
        assertEquals(0, bf.getCount());

        bf.onNext(2);

        assertEquals(1, bf.value.intValue());
        assertEquals(0, bf.getCount());

        bf.onError(new TestException());
        assertEquals(1, bf.value.intValue());
        assertNull(bf.error);
        assertEquals(0, bf.getCount());
    }

    @Test
    public void errorAfterDisposeIsReported() {
        List<Throwable> pluginErrors = TestHelper.trackPluginErrors();
        try {
            BlockingFirstObserver<Integer> bf = new BlockingFirstObserver<>();
            bf.onSubscribe(Disposable.empty());

            bf.dispose();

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
    public void errorAfterInterruptedBlockingGetIsReported() {
        List<Throwable> pluginErrors = TestHelper.trackPluginErrors();
        try {
            AtomicReference<Observer<? super Integer>> captured = new AtomicReference<>();
            Observable<Integer> o = Observable.unsafeCreate(observer -> {
                captured.set(observer);
                observer.onSubscribe(Disposable.empty());
            });

            Thread.currentThread().interrupt();
            try {
                o.blockingFirst();
                fail("Should have thrown");
            } catch (RuntimeException ex) {
                assertTrue(ex.getCause() instanceof InterruptedException);
            } finally {
                Thread.interrupted();
            }

            TestException error = new TestException();
            captured.get().onError(error);

            assertEquals(1, pluginErrors.size(), "" + pluginErrors);
            assertTrue(pluginErrors.getFirst() instanceof UndeliverableException, "" + pluginErrors);
            assertSame(error, pluginErrors.getFirst().getCause());
        } finally {
            RxJavaPlugins.reset();
        }
    }
}
