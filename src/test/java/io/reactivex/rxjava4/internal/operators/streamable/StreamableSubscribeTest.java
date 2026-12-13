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

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import org.junit.jupiter.api.*;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.TestException;
import io.reactivex.rxjava4.functions.Consumer;

public class StreamableSubscribeTest extends StreamableBaseTest {

    @Test
    public void subscribeThreeArgsConsumesAllItems() throws Throwable {
        var list = new ArrayList<Integer>();
        var completed = new AtomicBoolean();

        Streamable.range(1, 5)
        .subscribe(list::add, _ -> { }, () -> completed.set(true))
        .await();

        assertEquals(List.of(1, 2, 3, 4, 5), list);
        assertTrue(completed.get(), "onComplete not invoked");
    }

    @Test
    public void subscribeThreeArgsEmptyCompletes() throws Throwable {
        var completed = new AtomicBoolean();

        Streamable.<Integer>empty()
        .subscribe(_ -> { }, _ -> { }, () -> completed.set(true))
        .await();

        assertTrue(completed.get(), "onComplete not invoked");
    }

    @Test
    public void subscribeThreeArgsErrorDeliveredToOnError() throws Throwable {
        var error = new AtomicReference<Throwable>();
        var completed = new AtomicBoolean();

        // The error is handled by the callback, so the stage completes normally.
        Streamable.<Integer>error(new TestException("test"))
        .subscribe(_ -> { }, error::set, () -> completed.set(true))
        .await();

        assertTrue(error.get() instanceof TestException);
        assertEquals("test", error.get().getMessage());
        assertFalse(completed.get(), "onComplete invoked after onError");
    }

    @Test
    public void subscribeTwoArgsErrorDeliveredToOnError() throws Throwable {
        var error = new AtomicReference<Throwable>();

        Streamable.<Integer>error(new TestException("test"))
        .subscribe(_ -> { }, error::set)
        .await();

        assertEquals("test", error.get().getMessage());
    }

    @Test
    public void subscribeTwoArgsConsumesAllItems() throws Throwable {
        var list = new ArrayList<Integer>();

        Streamable.range(1, 5)
        .subscribe(list::add)
        .await();

        assertEquals(List.of(1, 2, 3, 4, 5), list);
    }

    @Test
    public void subscribeNoArgConsumesAllItems() throws Throwable {
        Streamable.range(1, 5)
        .subscribe()
        .await();
    }

    @Test
    public void subscribeNoArgErrorFailsTheStage() {
        var ex = assertThrows(TestException.class, () -> {
            Streamable.<Integer>error(new TestException("test"))
            .subscribe()
            .await();
        });

        assertEquals("test", ex.getMessage());
    }

    @Test
    public void subscribeSingleArgErrorFailsTheStage() {
        var ex = assertThrows(TestException.class, () -> {
            Streamable.<Integer>error(new TestException("test"))
            .subscribe(_ -> { })
            .await();
        });

        assertEquals("test", ex.getMessage());
    }

    @Test
    public void subscribeCheckedErrorDeliveredToOnError() throws Throwable {
        var error = new AtomicReference<Throwable>();

        Streamable.<Integer>error(new Exception("checked"))
        .subscribe(_ -> { }, error::set, () -> { })
        .await();

        assertEquals("checked", error.get().getMessage());
    }

    @Test
    public void subscribeOnNextCrashRoutedToOnError() throws Throwable {
        var error = new AtomicReference<Throwable>();
        var completed = new AtomicBoolean();

        Streamable.range(1, 5)
        .subscribe(v -> {
            throw new TestException("crash" + v);
        }, error::set, () -> completed.set(true))
        .await();

        assertTrue(error.get() instanceof TestException);
        assertEquals("crash1", error.get().getMessage());
        assertFalse(completed.get(), "onComplete invoked after onError");
    }

    @Test
    public void subscribeOnErrorCrashFailsTheStage() {
        var ex = assertThrows(RuntimeException.class, () -> {
            Streamable.<Integer>error(new TestException("test"))
            .subscribe(_ -> { }, e -> {
                throw new RuntimeException("boom");
            }, () -> { })
            .await();
        });

        assertEquals("boom", ex.getMessage());
    }

    @Test
    public void subscribeOnCompleteCrashFailsTheStage() {
        var ex = assertThrows(TestException.class, () -> {
            Streamable.just(1)
            .subscribe(_ -> { }, _ -> { }, () -> {
                throw new TestException("boom");
            })
            .await();
        });

        assertEquals("boom", ex.getMessage());
    }

    @Test
    public void subscribeContainerAddedAndAutoReleased() throws Throwable {
        var container = new CompositeDisposable();
        var list = new ArrayList<Integer>();
        var completed = new AtomicBoolean();

        var csd = Streamable.range(1, 5)
        .subscribe(list::add, _ -> { }, () -> completed.set(true), container);
        csd.await();

        assertEquals(List.of(1, 2, 3, 4, 5), list);
        assertTrue(completed.get(), "onComplete not invoked");
        awaitCondition(true, () -> container.size() == 0, 5000, "the subscription was not removed after the terminal");
    }

    static final class ParkedIterable implements Iterable<Integer> {
        final CountDownLatch latch;

        ParkedIterable(CountDownLatch latch) {
            this.latch = latch;
        }

        @Override
        public Iterator<Integer> iterator() {
            return new ParkedIterator(latch);
        }
    }

    /**
     * A source whose streamer hands over a null {@link Streamer#current()} value
     * to exercise the consumer-side null rejection.
     */
    static final class NullItemStreamable implements Streamable<Integer> {
        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return new NullItemStreamer();
        }
    }

    static final class NullItemStreamer implements Streamer<Integer> {
        int index;

        @Override
        public CompletionStage<Boolean> next() {
            return index++ == 0 ? Streamer.NEXT_TRUE : Streamer.NEXT_FALSE;
        }

        @Override
        public Integer current() {
            return null;
        }

        @Override
        public CompletionStage<Void> finish() {
            return Streamer.FINISHED;
        }
    }

    /**
     * A source whose {@link Streamer#next()} and {@link Streamer#finish()} both fail
     * so the engine has to combine the two errors.
     */
    static final class BrokenStreamable implements Streamable<Integer> {
        @Override
        public Streamer<Integer> stream(StreamerCancellation cancellation) {
            return new BrokenStreamer();
        }
    }

    static final class BrokenStreamer implements Streamer<Integer> {
        @Override
        public CompletionStage<Boolean> next() {
            return CompletableFuture.failedStage(new TestException("next"));
        }

        @Override
        public Integer current() {
            return null;
        }

        @Override
        public CompletionStage<Void> finish() {
            return CompletableFuture.failedFuture(new TestException("finish"));
        }
    }

    static final class ParkedIterator implements Iterator<Integer> {
        final CountDownLatch latch;

        ParkedIterator(CountDownLatch latch) {
            this.latch = latch;
        }

        @Override
        public boolean hasNext() {
            return true;
        }

        @Override
        public Integer next() {
            try {
                latch.await();
            } catch (InterruptedException ex) {
                throw new RuntimeException(ex);
            }
            return 1;
        }
    }

    @Test
    public void subscribeContainerDisposeStopsTheConsumption() throws Exception {
        var container = new CompositeDisposable();
        var latch = new CountDownLatch(1);
        var seen = new AtomicInteger();
        var terminal = new CountDownLatch(1);

        var csd = Streamable.fromIterable(new ParkedIterable(latch))
        .subscribe(v -> seen.getAndIncrement(), _ -> terminal.countDown(), () -> {
            terminal.countDown();
        }, container);

        assertEquals(1, container.size(), "the subscription was not added to the container");

        csd.disposable().dispose();
        latch.countDown();

        assertThrows(CancellationException.class, csd::await);
        assertTrue(seen.get() <= 1, "seen more items after cancellation: " + seen.get());
        assertFalse(terminal.await(1, TimeUnit.SECONDS), "terminal delivered after cancellation");
        assertEquals(0, container.size(), "the disposed subscription was not removed from the container");
    }

    @Test
    public void subscribeOutsideCancel() throws Exception {
        var latch = new CountDownLatch(1);
        var seen = new AtomicInteger();
        var terminal = new CountDownLatch(1);

        var csd = Streamable.fromIterable(new ParkedIterable(latch))
        .subscribe(v -> seen.getAndIncrement(), _ -> terminal.countDown(), () -> terminal.countDown());

        csd.disposable().dispose();
        latch.countDown();

        assertThrows(CancellationException.class, csd::await);
        assertTrue(seen.get() <= 1, "seen more items after cancellation: " + seen.get());
        assertFalse(terminal.await(1, TimeUnit.SECONDS), "terminal delivered after cancellation");
    }

    @Test
    public void subscribeNullElementRoutedToOnError() throws Throwable {
        var error = new AtomicReference<Throwable>();
        var completed = new AtomicBoolean();

        new NullItemStreamable()
        .subscribe(_ -> { }, error::set, () -> completed.set(true))
        .await();

        assertTrue(error.get() instanceof NullPointerException, "" + error.get());
        assertTrue(error.get().getMessage().contains(NullItemStreamable.class.getSimpleName()),
                error.get().getMessage());
        assertFalse(completed.get(), "onComplete invoked after onError");
    }

    @Test
    public void subscribeUpstreamErrorCombinedWithFinishCrash() throws Throwable {
        var error = new AtomicReference<Throwable>();

        new BrokenStreamable()
        .subscribe(_ -> { }, error::set, () -> { })
        .await();

        assertTrue(error.get() instanceof TestException, "" + error.get());
        assertEquals("next", error.get().getMessage());
        assertEquals(1, error.get().getSuppressed().length, "the finish crash was not attached");
        assertEquals("finish", error.get().getSuppressed()[0].getMessage());
    }

    @Test
    public void subscribeCheckedOnCompleteCrashWrapped() {
        var ex = assertThrows(RuntimeException.class, () -> {
            Streamable.just(1)
            .subscribe(_ -> { }, _ -> { }, () -> {
                throw new Exception("checked");
            })
            .await();
        });

        assertTrue(ex.getCause() instanceof Exception, "" + ex.getCause());
        assertEquals("checked", ex.getCause().getMessage());
    }

    @Test
    public void subscribeContainerDoubleDispose() throws Exception {
        var container = new CompositeDisposable();
        var latch = new CountDownLatch(1);
        var list = new ArrayList<Integer>();

        var csd = Streamable.fromIterable(new ParkedIterable(latch))
        .subscribe(list::add, _ -> { }, () -> { }, container);

        csd.disposable().dispose();
        csd.disposable().dispose();

        assertTrue(csd.disposable().isDisposed(), "the wrapper was not disposed");
        assertEquals(0, container.size(), "the disposed subscription was not removed from the container");
        assertThrows(CancellationException.class, csd::await);
        latch.countDown();
        assertTrue(list.size() <= 1, "items relayed after disposal: " + list);
    }

    @Test
    public void subscribeNullArguments() {
        var next = new ArrayList<Integer>();

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).subscribe((Consumer<Integer>)null);
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).subscribe((Consumer<Integer>)null, _ -> { });
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).subscribe(next::add, (Consumer<Throwable>)null);
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).subscribe((Consumer<Integer>)null, _ -> { }, () -> { });
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).subscribe(next::add, (Consumer<Throwable>)null, () -> { });
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).subscribe(next::add, _ -> { }, null);
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).subscribe((Consumer<Integer>)null, _ -> { }, () -> { }, new CompositeDisposable());
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).subscribe(next::add, (Consumer<Throwable>)null, () -> { }, new CompositeDisposable());
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).subscribe(next::add, _ -> { }, null, new CompositeDisposable());
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).subscribe(next::add, _ -> { }, () -> { }, null);
        });
    }
}
