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

package io.reactivex.rxjava4.internal.operators.completable;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.*;
import io.reactivex.rxjava4.observers.TestObserver;
import io.reactivex.rxjava4.schedulers.Schedulers;
import io.reactivex.rxjava4.testsupport.TestHelper;

public class CompletableBlockingSubscribeTest extends RxJavaTest {

    @Test
    public void noArgComplete() {
        Completable.complete()
        .blockingSubscribe();
    }

    @Test
    public void noArgCompleteAsync() {
        Completable.complete()
        .delay(100, TimeUnit.MILLISECONDS)
        .blockingSubscribe();
    }

    @Test
    public void noArgError() throws Throwable {
        withErrorTracking(errors -> {
            Completable.error(new TestException())
            .blockingSubscribe();

            TestHelper.assertUndeliverable(errors, 0, TestException.class);
        });
    }

    @Test
    public void noArgErrorAsync() throws Throwable {
        withErrorTracking(errors -> {
            Completable.error(new TestException())
            .delay(100, TimeUnit.MILLISECONDS, Schedulers.computation(), true)
            .blockingSubscribe();

            TestHelper.assertUndeliverable(errors, 0, TestException.class);
        });
    }

    @Test
    public void oneArgComplete() throws Throwable {
        Action action = mock(Action.class);

        Completable.complete()
        .blockingSubscribe(action);

        verify(action).run();
    }

    @Test
    public void oneArgCompleteAsync() throws Throwable {
        Action action = mock(Action.class);

        Completable.complete()
        .delay(50, TimeUnit.MILLISECONDS)
        .blockingSubscribe(action);

        verify(action).run();
    }

    @Test
    public void oneArgCompleteFails() throws Throwable {
        withErrorTracking(errors -> {
            Action action = mock(Action.class);
            doThrow(new TestException()).when(action).run();

            Completable.complete()
            .blockingSubscribe(action);

            TestHelper.assertUndeliverable(errors, 0, TestException.class);

            verify(action).run();
        });
    }

    @Test
    public void oneArgError() throws Throwable {
        withErrorTracking(errors -> {
            Action action = mock(Action.class);

            Completable.error(new TestException())
            .blockingSubscribe(action);

            TestHelper.assertUndeliverable(errors, 0, TestException.class);

            verify(action, never()).run();
        });
    }

    @Test
    public void oneArgErrorAsync() throws Throwable {
        withErrorTracking(errors -> {
            Action action = mock(Action.class);

            Completable.error(new TestException())
            .delay(50, TimeUnit.MILLISECONDS, Schedulers.computation(), true)
            .blockingSubscribe(action);

            TestHelper.assertUndeliverable(errors, 0, TestException.class);

            verify(action, never()).run();
        });
    }

    @Test
    public void twoArgComplete() throws Throwable {
        Action action = mock(Action.class);
        @SuppressWarnings("unchecked")
        Consumer<? super Throwable> consumer = mock(Consumer.class);

        Completable.complete()
        .blockingSubscribe(action, consumer);

        verify(action).run();
        verify(consumer, never()).accept(any());
    }

    @Test
    public void twoArgCompleteAsync() throws Throwable {
        Action action = mock(Action.class);
        @SuppressWarnings("unchecked")
        Consumer<? super Throwable> consumer = mock(Consumer.class);

        Completable.complete()
        .delay(50, TimeUnit.MILLISECONDS)
        .blockingSubscribe(action, consumer);

        verify(action).run();
        verify(consumer, never()).accept(any());
    }

    @Test
    public void twoArgCompleteFails() throws Throwable {
        withErrorTracking(errors -> {
            Action action = mock(Action.class);
            doThrow(new TestException()).when(action).run();
            @SuppressWarnings("unchecked")
            Consumer<? super Throwable> consumer = mock(Consumer.class);

            Completable.complete()
            .blockingSubscribe(action, consumer);

            TestHelper.assertUndeliverable(errors, 0, TestException.class);

            verify(action).run();
            verify(consumer, never()).accept(any());
        });
    }

    @Test
    public void twoArgError() throws Throwable {
        withErrorTracking(errors -> {
            Action action = mock(Action.class);
            @SuppressWarnings("unchecked")
            Consumer<? super Throwable> consumer = mock(Consumer.class);

            Completable.error(new TestException())
            .blockingSubscribe(action, consumer);

            assertTrue(errors.isEmpty(), "" + errors);

            verify(action, never()).run();
            verify(consumer).accept(any(TestException.class));
        });
    }

    @Test
    public void twoArgErrorAsync() throws Throwable {
        withErrorTracking(errors -> {
            Action action = mock(Action.class);
            @SuppressWarnings("unchecked")
            Consumer<? super Throwable> consumer = mock(Consumer.class);

            Completable.error(new TestException())
            .delay(50, TimeUnit.MILLISECONDS, Schedulers.computation(), true)
            .blockingSubscribe(action, consumer);

            assertTrue(errors.isEmpty(), "" + errors);

            verify(action, never()).run();
            verify(consumer).accept(any(TestException.class));
        });
    }

    @Test
    public void twoArgErrorFails() throws Throwable {
        withErrorTracking(errors -> {
            Action action = mock(Action.class);
            @SuppressWarnings("unchecked")
            Consumer<? super Throwable> consumer = mock(Consumer.class);
            doThrow(new TestException()).when(consumer).accept(any());

            Completable.error(new TestException())
            .delay(50, TimeUnit.MILLISECONDS, Schedulers.computation(), true)
            .blockingSubscribe(action, consumer);

            TestHelper.assertUndeliverable(errors, 0, TestException.class);

            verify(action, never()).run();
            verify(consumer).accept(any(TestException.class));
        });
    }

    @Test
    public void twoArgInterrupted() throws Throwable {
        withErrorTracking(errors -> {
            Action onDispose = mock(Action.class);

            Action action = mock(Action.class);
            @SuppressWarnings("unchecked")
            Consumer<? super Throwable> consumer = mock(Consumer.class);

            Thread.currentThread().interrupt();

            Completable.never()
            .doOnDispose(onDispose)
            .blockingSubscribe(action, consumer);

            assertTrue(errors.isEmpty(), "" + errors);

            verify(onDispose).run();
            verify(action, never()).run();
            verify(consumer).accept(any(InterruptedException.class));
        });
    }

    @Test
    public void observerComplete() {
        TestObserver<Void> to = new TestObserver<>();

        Completable.complete()
        .blockingSubscribe(to);

        to.assertResult();
    }

    @Test
    public void observerCompleteAsync() {
        TestObserver<Void> to = new TestObserver<>();

        Completable.complete()
        .delay(50, TimeUnit.MILLISECONDS, Schedulers.computation(), true)
        .blockingSubscribe(to);

        to.assertResult();
    }

    @Test
    public void observerError() {
        TestObserver<Void> to = new TestObserver<>();

        Completable.error(new TestException())
        .blockingSubscribe(to);

        to.assertFailure(TestException.class);
    }

    @Test
    public void observerErrorAsync() {
        TestObserver<Void> to = new TestObserver<>();

        Completable.error(new TestException())
        .delay(50, TimeUnit.MILLISECONDS, Schedulers.computation(), true)
        .blockingSubscribe(to);

        to.assertFailure(TestException.class);
    }

    @Test
    public void observerDispose() throws Throwable {
        Action onDispose = mock(Action.class);

        TestObserver<Void> to = new TestObserver<>();
        to.dispose();

        Completable.never()
        .doOnDispose(onDispose)
        .blockingSubscribe(to);

        to.assertEmpty();

        verify(onDispose).run();
    }

    @Test
    public void ovserverInterrupted() throws Throwable {
        withErrorTracking(errors -> {
            Action onDispose = mock(Action.class);

            TestObserver<Void> to = new TestObserver<>();

            Thread.currentThread().interrupt();

            Completable.never()
            .doOnDispose(onDispose)
            .blockingSubscribe(to);

            assertTrue(errors.isEmpty(), "" + errors);

            verify(onDispose).run();
            to.assertFailure(InterruptedException.class);
        });
    }

    @Test
    public void observerErrorAfterDisposedByUserIsReported() throws Throwable {
        withErrorTracking(errors -> {
            TestException error = new TestException();
            AtomicReference<CompletableObserver> captured = new AtomicReference<>();

            Completable c = Completable.unsafeCreate(observer -> {
                captured.set(observer);
                observer.onSubscribe(Disposable.empty());
            });

            DisposingCompletableObserver to = new DisposingCompletableObserver();

            c.blockingSubscribe(to);

            assertTrue(to.received.isEmpty(), "" + to.received);

            captured.get().onError(error);

            TestHelper.assertUndeliverable(errors, 0, TestException.class);
        });
    }

    @Test
    public void observerErrorAfterInterruptedBlockingSubscribeIsReported() throws Throwable {
        withErrorTracking(errors -> {
            TestException error = new TestException();
            AtomicReference<CompletableObserver> captured = new AtomicReference<>();

            Completable c = Completable.unsafeCreate(observer -> {
                captured.set(observer);
                observer.onSubscribe(Disposable.empty());
            });

            TestObserver<Void> to = new TestObserver<>();

            Thread.currentThread().interrupt();
            try {
                c.blockingSubscribe(to);
            } finally {
                Thread.interrupted();
            }

            to.assertFailure(InterruptedException.class);

            captured.get().onError(error);

            TestHelper.assertUndeliverable(errors, 0, TestException.class);
        });
    }

    @Test
    public void observerErrorWithoutGiveUpIsStillDelivered() throws Throwable {
        withErrorTracking(errors -> {
            TestException error = new TestException();

            TestObserver<Void> to = new TestObserver<>();

            Completable.error(error)
            .blockingSubscribe(to);

            to.assertFailure(TestException.class);

            assertTrue(errors.isEmpty(), "" + errors);
        });
    }

    static final class DisposingCompletableObserver implements CompletableObserver {
        final List<Throwable> received = new ArrayList<>();

        @Override
        public void onSubscribe(Disposable d) {
            d.dispose();
        }

        @Override
        public void onError(Throwable e) {
            received.add(e);
        }

        @Override
        public void onComplete() {
        }
    }
}
