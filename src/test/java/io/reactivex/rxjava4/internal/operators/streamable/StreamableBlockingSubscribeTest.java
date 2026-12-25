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
import io.reactivex.rxjava4.exceptions.*;
import io.reactivex.rxjava4.functions.Consumer;

public class StreamableBlockingSubscribeTest extends StreamableBaseTest {

    /**
     * A Flow.Subscriber that records every signal it receives, optionally canceling
     * its subscription right from {@link #onSubscribe} or with the first item and/or
     * crashing from {@link #onNext}.
     */
    static final class RelaySubscriber implements Flow.Subscriber<Integer> {
        final AtomicReference<Flow.Subscription> subscription = new AtomicReference<>();
        final List<Integer> items = Collections.synchronizedList(new ArrayList<>());
        final AtomicReference<Throwable> error = new AtomicReference<>();
        final AtomicInteger subscribed = new AtomicInteger();
        final AtomicBoolean completed = new AtomicBoolean();
        final boolean cancelOnSubscribe;
        final boolean cancelOnFirst;
        final Throwable crashFromOnNext;

        RelaySubscriber() {
            this(false, false, null);
        }

        RelaySubscriber(boolean cancelOnFirst, Throwable crashFromOnNext) {
            this(false, cancelOnFirst, crashFromOnNext);
        }

        RelaySubscriber(boolean cancelOnSubscribe, boolean cancelOnFirst, Throwable crashFromOnNext) {
            this.cancelOnSubscribe = cancelOnSubscribe;
            this.cancelOnFirst = cancelOnFirst;
            this.crashFromOnNext = crashFromOnNext;
        }

        @Override
        public void onSubscribe(Flow.Subscription s) {
            subscribed.getAndIncrement();
            subscription.set(s);
            if (cancelOnSubscribe) {
                s.cancel();
            }
        }

        @Override
        public void onNext(Integer item) {
            items.add(item);
            if (crashFromOnNext != null) {
                throw Exceptions.propagate(crashFromOnNext);
            }
            if (cancelOnFirst && items.size() == 1) {
                subscription.get().cancel();
            }
        }

        @Override
        public void onError(Throwable t) {
            error.set(t);
        }

        @Override
        public void onComplete() {
            completed.set(true);
        }
    }

    @Test
    public void blockingSubscribeNoArgRelaysItemsAndCompletes() {
        Streamable.range(1, 5).blockingSubscribe();

        Streamable.<Integer>empty().blockingSubscribe();
    }

    @Test
    public void blockingSubscribeNoArgRethrowsUpstreamError() {
        var ex = assertThrows(TestException.class, () -> {
            Streamable.<Integer>error(new TestException("test")).blockingSubscribe();
        });

        assertEquals("test", ex.getMessage());
    }

    @Test
    public void blockingSubscribeConsumerRelaysAllItems() {
        var list = new ArrayList<Integer>();

        Streamable.range(1, 5).blockingSubscribe(list::add);

        assertEquals(List.of(1, 2, 3, 4, 5), list);
    }

    @Test
    public void blockingSubscribeConsumerMissingOnErrorRoutesToHandler() throws Throwable {
        withErrorTracking(errors -> {
            var list = new ArrayList<Integer>();

            // The error is not swallowed but routed to the global error handler, like on Flowable.
            assertDoesNotThrow(() -> {
                Streamable.<Integer>error(new TestException("test")).blockingSubscribe(list::add);
            });

            assertTrue(list.isEmpty(), "unexpected items: " + list);
            assertEquals(1, errors.size(), "one undeliverable expected: " + errors);
            assertTrue(errors.get(0) instanceof OnErrorNotImplementedException, "" + errors.get(0));
            var cause = errors.get(0).getCause();
            assertTrue(cause instanceof TestException, "" + cause);
            assertEquals("test", cause.getMessage());
        });
    }

    @Test
    public void blockingSubscribeTwoArgsErrorDeliveredToOnError() {
        var list = new ArrayList<Integer>();
        var error = new AtomicReference<Throwable>();

        Streamable.<Integer>error(new TestException("test"))
        .blockingSubscribe(list::add, error::set);

        assertTrue(list.isEmpty(), "unexpected items: " + list);
        assertTrue(error.get() instanceof TestException, "" + error.get());
        assertEquals("test", error.get().getMessage());
    }

    @Test
    public void blockingSubscribeTwoArgsRelaysAllItems() {
        var list = new ArrayList<Integer>();
        var error = new AtomicReference<Throwable>();

        Streamable.range(1, 5)
        .blockingSubscribe(list::add, error::set);

        assertEquals(List.of(1, 2, 3, 4, 5), list);
        assertNull(error.get(), "unexpected error: " + error.get());
    }

    @Test
    public void blockingSubscribeThreeArgsRelaysAllItemsAndCompletes() {
        var list = new ArrayList<Integer>();
        var error = new AtomicReference<Throwable>();
        var completed = new AtomicBoolean();

        Streamable.range(1, 5)
        .blockingSubscribe(list::add, error::set, () -> completed.set(true));

        assertEquals(List.of(1, 2, 3, 4, 5), list);
        assertNull(error.get(), "unexpected error: " + error.get());
        assertTrue(completed.get(), "onComplete not invoked");
    }

    @Test
    public void blockingSubscribeThreeArgsErrorDeliveredNoCompletion() {
        var error = new AtomicReference<Throwable>();
        var completed = new AtomicBoolean();

        Streamable.<Integer>error(new TestException("test"))
        .blockingSubscribe(_ -> { }, error::set, () -> completed.set(true));

        assertTrue(error.get() instanceof TestException, "" + error.get());
        assertEquals("test", error.get().getMessage());
        assertFalse(completed.get(), "onComplete invoked after onError");
    }

    @Test
    public void blockingSubscribeOnNextCrashRoutedToOnError() {
        var error = new AtomicReference<Throwable>();
        var completed = new AtomicBoolean();

        Streamable.range(1, 5)
        .blockingSubscribe(v -> {
            throw new TestException("crash" + v);
        }, error::set, () -> completed.set(true));

        assertTrue(error.get() instanceof TestException, "" + error.get());
        assertEquals("crash1", error.get().getMessage());
        assertFalse(completed.get(), "onComplete invoked after onError");
    }

    @Test
    public void blockingSubscribeOnErrorCrashPropagates() {
        var ex = assertThrows(RuntimeException.class, () -> {
            Streamable.<Integer>error(new TestException("test"))
            .blockingSubscribe(_ -> { }, e -> {
                throw new RuntimeException("boom");
            }, () -> { });
        });

        assertEquals("boom", ex.getMessage());
    }

    @Test
    public void blockingSubscribeOnCompleteCrashPropagates() {
        var ex = assertThrows(TestException.class, () -> {
            Streamable.just(1)
            .blockingSubscribe(_ -> { }, _ -> { }, () -> {
                throw new TestException("boom");
            });
        });

        assertEquals("boom", ex.getMessage());
    }

    @Test
    public void blockingSubscribeSubscriberRelaysAllItems() {
        var sub = new RelaySubscriber();

        Streamable.range(1, 5).blockingSubscribe(sub);

        assertEquals(1, sub.subscribed.get(), "onSubscribe not invoked exactly once");
        assertTrue(sub.subscription.get() != null, "no subscription delivered");
        assertEquals(List.of(1, 2, 3, 4, 5), sub.items);
        assertNull(sub.error.get(), "unexpected error: " + sub.error.get());
        assertTrue(sub.completed.get(), "onComplete not invoked");
    }

    @Test
    public void blockingSubscribeSubscriberReceivesError() {
        var sub = new RelaySubscriber();

        Streamable.<Integer>error(new TestException("test")).blockingSubscribe(sub);

        assertTrue(sub.items.isEmpty(), "unexpected items: " + sub.items);
        assertTrue(sub.error.get() instanceof TestException, "" + sub.error.get());
        assertEquals("test", sub.error.get().getMessage());
        assertFalse(sub.completed.get(), "onComplete invoked after onError");
    }

    @Test
    public void blockingSubscribeSubscriberCancelStopsTheSequence() {
        var sub = new RelaySubscriber(true, null);

        Streamable.range(1, 5).blockingSubscribe(sub);

        assertEquals(List.of(1), sub.items, "items relayed after cancellation: " + sub.items);
        assertNull(sub.error.get(), "unexpected error: " + sub.error.get());
        assertFalse(sub.completed.get(), "onComplete invoked after cancellation");
    }

    @Test
    public void blockingSubscribeSubscriberOnNextCrashPropagates() {
        var sub = new RelaySubscriber(false, new TestException("crash1"));

        var ex = assertThrows(TestException.class, () -> {
            Streamable.range(1, 5).blockingSubscribe(sub);
        });

        assertEquals("crash1", ex.getMessage());
        assertNull(sub.error.get(), "onError invoked after an onNext crash: " + sub.error.get());
        assertFalse(sub.completed.get(), "onComplete invoked after an onNext crash");
    }

    @Test
    public void blockingSubscribeNullArguments() {
        var next = new ArrayList<Integer>();

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).blockingSubscribe((Consumer<Integer>)null);
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).blockingSubscribe((Flow.Subscriber<Integer>)null);
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).blockingSubscribe((Consumer<Integer>)null, _ -> { });
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).blockingSubscribe(next::add, (Consumer<Throwable>)null);
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).blockingSubscribe((Consumer<Integer>)null, _ -> { }, () -> { });
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).blockingSubscribe(next::add, (Consumer<Throwable>)null, () -> { });
        });

        assertThrows(NullPointerException.class, () -> {
            Streamable.just(1).blockingSubscribe(next::add, _ -> { }, null);
        });
    }

    @Test
    public void cancelRetiresAParkedPullTheSourceDoesNotSettle() throws Throwable {
        var gate = new ParkedStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };
        var subscriber = new RelaySubscriber();

        var run = CompletableFuture.runAsync(() -> source.blockingSubscribe(subscriber));

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The pull did not start");
        subscriber.subscription.get().cancel();

        assertDoesNotThrow(() -> run.get(5, TimeUnit.SECONDS), "the blocked consumption must end with the cancellation");
        assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the parked consumption must be finished by the cancellation");
        assertTrue(subscriber.items.isEmpty(), "no items may be relayed after the cancellation");
        assertFalse(subscriber.completed.get(), "a cancelled consumption relays no completion");
        assertNull(subscriber.error.get(), "a cancelled consumption relays no error");
    }

    @Test
    public void cancelBeforeThePullIsArmedEndsTheConsumption() throws Throwable {
        var gate = new ParkedStreamer();
        gate.holdPull = new CountDownLatch(1);
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };
        var subscriber = new RelaySubscriber();

        var run = CompletableFuture.runAsync(() -> source.blockingSubscribe(subscriber));

        awaitCondition(true, () -> gate.pulls.get() == 1, 5_000, "The pull did not start");
        subscriber.subscription.get().cancel();
        gate.holdPull.countDown();

        assertDoesNotThrow(() -> run.get(5, TimeUnit.SECONDS), "the blocked consumption must end with the cancellation");
        assertTrue(gate.finished.await(5, TimeUnit.SECONDS), "the held consumption must be finished by the cancellation");
        assertEquals(1, gate.pulls.get(), "no further pull may happen after the cancellation");
        assertTrue(subscriber.items.isEmpty(), "no items may be relayed after the cancellation");
        assertFalse(subscriber.completed.get(), "a cancelled consumption relays no completion");
        assertNull(subscriber.error.get(), "a cancelled consumption relays no error");
    }

    @Test
    public void cancelOnSubscribeStopsBeforeAnyPull() throws Throwable {
        var gate = new ParkedStreamer();
        Streamable<Integer> source = cancellation -> {
            cancellation.add(gate);
            return gate;
        };
        var subscriber = new RelaySubscriber(true, false, null);

        var run = CompletableFuture.runAsync(() -> source.blockingSubscribe(subscriber));

        assertDoesNotThrow(() -> run.get(5, TimeUnit.SECONDS), "the consumption must end with the cancellation");
        assertTrue(subscriber.items.isEmpty(), "no items may be relayed after the cancellation");
        assertFalse(subscriber.completed.get(), "a cancelled consumption relays no completion");
        assertNull(subscriber.error.get(), "a cancelled consumption relays no error");
    }
}
