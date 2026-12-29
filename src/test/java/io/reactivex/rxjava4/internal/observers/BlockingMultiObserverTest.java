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
import io.reactivex.rxjava4.schedulers.Schedulers;
import io.reactivex.rxjava4.testsupport.TestHelper;

public class BlockingMultiObserverTest extends RxJavaTest {

    @Test
    public void dispose() {
        BlockingMultiObserver<Integer> bmo = new BlockingMultiObserver<>();
        bmo.dispose();

        Disposable d = Disposable.empty();

        bmo.onSubscribe(d);
    }

    @Test
    public void blockingGetDefault() {
        final BlockingMultiObserver<Integer> bmo = new BlockingMultiObserver<>();

        Schedulers.single().scheduleDirect(() -> bmo.onSuccess(1), 100, TimeUnit.MILLISECONDS);

        assertEquals(1, bmo.blockingGet(0).intValue());
    }

    @Test
    public void blockingAwait() {
        final BlockingMultiObserver<Integer> bmo = new BlockingMultiObserver<>();

        Schedulers.single().scheduleDirect(() -> bmo.onSuccess(1), 100, TimeUnit.MILLISECONDS);

        assertTrue(bmo.blockingAwait(1, TimeUnit.MINUTES));
    }

    @Test
    public void blockingGetDefaultInterrupt() {
        final BlockingMultiObserver<Integer> bmo = new BlockingMultiObserver<>();

        Thread.currentThread().interrupt();
        try {
            bmo.blockingGet(0);
            fail("Should have thrown");
        } catch (RuntimeException ex) {
            assertTrue(ex.getCause() instanceof InterruptedException);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    public void errorAfterDisposeIsReported() {
        List<Throwable> pluginErrors = TestHelper.trackPluginErrors();
        try {
            BlockingMultiObserver<Integer> bmo = new BlockingMultiObserver<>();
            bmo.onSubscribe(Disposable.empty());

            bmo.dispose();

            TestException error = new TestException();
            bmo.onError(error);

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
            AtomicReference<MaybeObserver<? super Integer>> captured = new AtomicReference<>();
            Maybe<Integer> m = Maybe.unsafeCreate(observer -> {
                captured.set(observer);
                observer.onSubscribe(Disposable.empty());
            });

            Thread.currentThread().interrupt();
            try {
                m.blockingGet();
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

    @Test
    public void errorAfterTimeoutGiveUpIsReported() {
        List<Throwable> pluginErrors = TestHelper.trackPluginErrors();
        try {
            AtomicReference<CompletableObserver> captured = new AtomicReference<>();
            Completable c = Completable.unsafeCreate(observer -> {
                captured.set(observer);
                observer.onSubscribe(Disposable.empty());
            });

            assertFalse(c.blockingAwait(10, TimeUnit.MILLISECONDS));

            TestException error = new TestException();
            captured.get().onError(error);

            assertEquals(1, pluginErrors.size(), "" + pluginErrors);
            assertTrue(pluginErrors.getFirst() instanceof UndeliverableException, "" + pluginErrors);
            assertSame(error, pluginErrors.getFirst().getCause());
        } finally {
            RxJavaPlugins.reset();
        }
    }

    @Test
    public void errorWithoutGiveUpIsStillRethrown() {
        BlockingMultiObserver<Integer> bmo = new BlockingMultiObserver<>();
        bmo.onSubscribe(Disposable.empty());

        TestException error = new TestException();
        bmo.onError(error);

        try {
            bmo.blockingGet();
            fail("Should have thrown");
        } catch (TestException expected) {
            assertSame(error, expected);
        }
    }
}
