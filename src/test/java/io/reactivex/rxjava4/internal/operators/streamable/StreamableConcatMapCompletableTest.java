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

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.*;

public class StreamableConcatMapCompletableTest extends StreamableBaseTest {

    /**
     * A recording observer that keeps its upstream so the test can perform the
     * hard cancel and assert on the delivered terminal events.
     */
    static final class RecordingObserver implements CompletableObserver {

        final AtomicReference<Disposable> upstream = new AtomicReference<>();

        final AtomicBoolean error = new AtomicBoolean();

        final AtomicBoolean complete = new AtomicBoolean();

        @Override
        public void onSubscribe(@NonNull Disposable d) {
            upstream.set(d);
        }

        @Override
        public void onError(@NonNull Throwable e) {
            error.set(true);
        }

        @Override
        public void onComplete() {
            complete.set(true);
        }

        void dispose() {
            var d = upstream.get();
            if (d != null) {
                d.dispose();
            }
        }
    }

    /**
     * A source whose pulls park on a stage the test completes manually, giving
     * deterministic interleaving of the pump; disposing the streamer settles a
     * parked pull with a {@code CancellationException}, the same way the
     * pull-retire protocol of the real sources does.
     */
    static final class ManualSource<T> implements Streamable<T> {

        final AtomicReference<CompletableFuture<Boolean>> pending = new AtomicReference<>();

        volatile T current;

        @Override
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
            var s = new ManualStreamer<>(this);
            cancellation.add(s);
            return s;
        }

        void emit(T item) {
            current = item;
            settle(true);
        }

        void complete() {
            settle(false);
        }

        void settle(boolean v) {
            var cf = pending.getAndSet(null);
            if (cf != null) {
                cf.complete(v);
            }
        }

        void unblock() {
            var cf = pending.getAndSet(null);
            if (cf != null) {
                cf.completeExceptionally(new CancellationException());
            }
        }

        boolean isParked() {
            return pending.get() != null;
        }

        void awaitParked() throws Exception {
            var end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!isParked()) {
                if (System.nanoTime() >= end) {
                    throw new TimeoutException("source did not park a pull in time");
                }
                Thread.yield();
            }
        }
    }

    static final class ManualStreamer<T> implements Streamer<T>, Disposable {

        final ManualSource<T> parent;

        ManualStreamer(ManualSource<T> parent) {
            this.parent = parent;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            if (!parent.pending.compareAndSet(null, cf)) {
                cf.completeExceptionally(new IllegalStateException("overlapping next()"));
            }
            return cf;
        }

        @Override
        public @NonNull T current() {
            return parent.current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            parent.unblock();
            return Streamer.FINISHED;
        }

        @Override
        public void dispose() {
            parent.unblock();
        }

        @Override
        public boolean isDisposed() {
            return false;
        }
    }

    @Test
    public void disposedObserverReceivesNoTerminalEvent() throws Exception {
        var main = new ManualSource<Integer>();

        var rec = new RecordingObserver();
        main.concatMapCompletable(_ -> Completable.never()).subscribe(rec);

        main.awaitParked();
        main.emit(1);
        main.awaitParked();

        rec.dispose();

        assertFalse(rec.error.get(), "A disposed observer must not receive an error event");
        assertFalse(rec.complete.get(), "A disposed observer must not receive a completion event");
    }

    @Test
    public void normalCompletionStillDelivered() throws Exception {
        var main = new ManualSource<Integer>();

        var rec = new RecordingObserver();
        main.concatMapCompletable(_ -> Completable.complete()).subscribe(rec);

        main.awaitParked();
        main.emit(1);
        main.awaitParked();
        main.complete();

        assertTrue(rec.complete.get(), "The completion must be delivered");
        assertFalse(rec.error.get(), "No error must be delivered");
    }
}
