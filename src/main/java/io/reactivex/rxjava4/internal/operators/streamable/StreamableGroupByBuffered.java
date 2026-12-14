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

import java.util.ArrayDeque;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.annotations.Nullable;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Groups the upstream items by key into {@link GroupedStreamable}s, each group holding up to the
 * {@code bufferSize} items ahead of its consumer: the upstream is handed over to a group right
 * away while that group has room and is pulled no further while the group is full.
 * <p>
 * The optional {@code mapFactory} creates the map holding the groups; when the map evicts an
 * entry, the group of that entry completes after its queued items were handed over.
 * <p>
 * When the main sequence finishes, groups nobody streamed are abandoned the way
 * {@code FlowableGroupBy} abandons groups without a subscriber: they no longer hold the
 * upstream and a late {@code stream()} on them delivers their queued items and completes.
 * @param <T> the upstream value type
 * @param <K> the key type
 * @param <V> the value type of the groups
 */
public record StreamableGroupByBuffered<T, K, V>(
        Streamable<T> source,
        Function<? super T, ? extends K> keySelector,
        Function<? super T, ? extends V> valueSelector,
        int bufferSize,
        boolean delayError,
        Function<? super Consumer<Object>, ? extends Map<K, Object>> mapFactory)
implements Streamable<GroupedStreamable<K, V>>, HasUpstreamStreamableSource<T> {

    @Override
    @SuppressWarnings("unchecked")
    public @NonNull Streamer<@NonNull GroupedStreamable<K, V>> stream(@NonNull StreamerCancellation cancellation) {
        // the map is built first so a failing factory does not start the source
        final Map<Object, BufferedGroup<K, V>> groups;
        final Queue<BufferedGroup<?, ?>> evictedGroups;
        if (mapFactory == null) {
            groups = new ConcurrentHashMap<>();
            evictedGroups = null;
        } else {
            evictedGroups = new ConcurrentLinkedQueue<>();
            Consumer<Object> evictionAction = group -> {
                if (group instanceof BufferedGroup<?, ?> evicted) {
                    evicted.evictionNotice();
                }
            };
            try {
                groups = (Map<Object, BufferedGroup<K, V>>)(Map<?, ?>) Objects.requireNonNull(
                        mapFactory.apply(evictionAction), "The evictingMapFactory returned a null map.");
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                return StreamableError.createFailed(ex);
            }
        }
        var streamer = new GroupByBufferedStreamer<>(source.stream(cancellation), keySelector, valueSelector,
                bufferSize, delayError, groups, evictedGroups);
        streamer.drain();
        return streamer;
    }

    static final class GroupByBufferedStreamer<T, K, V>
    implements Streamer<GroupedStreamable<K, V>>, BiConsumer<Boolean, Throwable> {

        static final Object NULL_KEY = new Object();

        final Streamer<T> upstream;

        final Function<? super T, ? extends K> keySelector;

        final Function<? super T, ? extends V> valueSelector;

        final int bufferSize;

        final boolean delayError;

        /// The attached groups by map key; a disposed group stays in it as a tombstone.
        final Map<Object, BufferedGroup<K, V>> groups;

        /// The groups the map reported evicted; {@code null} without a map factory.
        final @Nullable Queue<BufferedGroup<?, ?>> evictedGroups;

        /// The main consumer holds one count, each attached group one more.
        final AtomicInteger groupCount = new AtomicInteger(1);

        final AtomicInteger wip = new AtomicInteger();

        final AtomicReference<CompletableFuture<Boolean>> ready = new AtomicReference<>();

        final CompletableFuture<Void> onFinish = new CompletableFuture<>();

        /// The groups created but not handed to the main consumer yet.
        final ArrayDeque<GroupedStreamable<K, V>> newGroups = new ArrayDeque<>();

        /// The main consumer called [#finish()].
        volatile boolean finished;

        /// An upstream pull is outstanding.
        volatile boolean upstreamPending;

        /// A hand-off to a group is outstanding.
        volatile boolean handoffPending;

        /// The outcome of the last upstream pull: {@code Boolean} or {@link Throwable}.
        volatile Object upstreamOutcome;

        /// The upstream signalled its terminal event.
        boolean upstreamDone;

        /// The terminal failure of the main sequence.
        @Nullable Throwable failure;

        /// The upstream is being finished.
        boolean finishing;

        volatile @Nullable GroupedStreamable<K, V> current;

        GroupByBufferedStreamer(Streamer<T> upstream,
                Function<? super T, ? extends K> keySelector,
                Function<? super T, ? extends V> valueSelector,
                int bufferSize, boolean delayError,
                Map<Object, BufferedGroup<K, V>> groups,
                Queue<BufferedGroup<?, ?>> evictedGroups) {
            this.upstream = upstream;
            this.keySelector = keySelector;
            this.valueSelector = valueSelector;
            this.bufferSize = bufferSize;
            this.delayError = delayError;
            this.groups = groups;
            this.evictedGroups = evictedGroups;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            ready.lazySet(cf);
            drain();
            return cf;
        }

        @Override
        public @NonNull GroupedStreamable<K, V> current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            finished = true;
            groupCount.decrementAndGet();
            abandonUnstreamed();
            drain();
            return onFinish;
        }

        /// The main sequence ended: groups nobody streamed no longer hold the upstream, the way
        /// {@code FlowableGroupBy} abandons groups without a subscriber.
        void abandonUnstreamed() {
            int count = 0;
            for (var group : groups.values()) {
                if (group.abandon()) {
                    count++;
                }
            }
            if (count != 0) {
                groupCount.addAndGet(-count);
            }
        }

        @Override
        public void accept(Boolean v, Throwable e) {
            upstreamOutcome = e != null ? ExceptionHelper.unwrap(e) : v;
            drain();
        }

        /// The serialized loop: absorbs the upstream outcome, hands each item to the group of its
        /// key, completes the evicted groups, relays the new groups to the main consumer and pulls
        /// the upstream.
        void drain() {
            if (wip.getAndIncrement() != 0) {
                return;
            }
            do {
                // Absorb the outcome of the upstream pull
                var outcome = upstreamOutcome;
                if (outcome != null) {
                    upstreamOutcome = null;
                    // only now may the loop issue the next pull: clearing this in the callback would
                    // let a concurrently running loop pull again and lose the not-yet-absorbed outcome
                    upstreamPending = false;
                    if (!finishing) {
                        if (outcome instanceof Throwable ex) {
                            fail(ex);
                        } else if ((Boolean)outcome) {
                            route(upstream.current());
                        } else {
                            complete();
                        }
                    }
                }

                completeEvictions();

                // The main consumer is done and no group needs the upstream anymore
                if (finished && !finishing && (upstreamDone || groupCount.get() == 0)) {
                    finishUpstream();
                }

                // Relay the next new group or the terminal event
                var cf = ready.get();
                if (cf != null) {
                    var group = newGroups.poll();
                    if (group != null) {
                        ready.lazySet(null);
                        current = group;
                        cf.complete(true);
                    } else if (upstreamDone) {
                        ready.lazySet(null);
                        current = null;
                        var ex = failure;
                        if (ex != null) {
                            cf.completeExceptionally(ex);
                        } else {
                            cf.complete(false);
                        }
                    }
                }

                // Pull the upstream
                if (!finishing && !upstreamDone && !upstreamPending && !handoffPending) {
                    upstreamPending = true;
                    upstream.next().whenComplete(this);
                }
            } while (wip.decrementAndGet() != 0);
        }

        /// Offers the item to the group of its key. The hand-off completes at once while the group
        /// has room; on a full group it parks the loop until the group's consumer takes an item.
        void route(T item) {
            K key;
            V value;
            try {
                key = keySelector.apply(item);
                value = Objects.requireNonNull(valueSelector.apply(item), "The valueSelector returned a null value.");
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                fail(ex);
                return;
            }

            var mapKey = key != null ? key : NULL_KEY;
            BufferedGroup<K, V> group;
            try {
                group = groups.get(mapKey);
                if (group == null) {
                    // the main consumer is done: only the existing groups are fed
                    if (finished) {
                        return;
                    }
                    group = new BufferedGroup<>(key, this);
                    groups.put(mapKey, group);
                    groupCount.getAndIncrement();
                    newGroups.add(group);
                }
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                fail(ex);
                return;
            }
            handoffPending = true;
            group.next(value).whenComplete((_, _) -> handoffDone());
        }

        void handoffDone() {
            handoffPending = false;
            drain();
        }

        void fail(Throwable ex) {
            upstreamDone = true;
            failure = ex;
            terminateGroups(ex);
        }

        void complete() {
            upstreamDone = true;
            terminateGroups(null);
        }

        /// Ends every attached group and empties the map.
        void terminateGroups(@Nullable Throwable ex) {
            for (var group : groups.values()) {
                group.finish(ex);
            }
            groups.clear();
            completeEvictions();
        }

        /// Completes the groups the map evicted; each one leaves the active count once.
        void completeEvictions() {
            var evictedQueue = evictedGroups;
            if (evictedQueue != null) {
                int count = 0;
                BufferedGroup<?, ?> evicted;
                while ((evicted = evictedQueue.poll()) != null) {
                    if (evicted.evict()) {
                        count++;
                    }
                }
                if (count != 0) {
                    groupCount.addAndGet(-count);
                }
            }
        }

        void evictionNotice(BufferedGroup<?, ?> evicted) {
            evictedGroups.add(evicted);
            drain();
        }

        /// A group left the map: it was evicted or disposed by its consumer.
        void detached() {
            groupCount.decrementAndGet();
            drain();
        }

        void finishUpstream() {
            finishing = true;
            current = null;
            upstream.finish().whenComplete((_, e) -> {
                if (e != null) {
                    onFinish.completeExceptionally(e);
                } else {
                    onFinish.complete(null);
                }
            });
        }
    }

    /// A group with a bounded queue: the main pump offers the items, the group's consumer drains them.
    static final class BufferedGroup<K, V> extends GroupedStreamable<K, V>
    implements Streamer<V>, Disposable {

        final GroupByBufferedStreamer<?, K, V> parent;

        /// Set once the group is streamed.
        final AtomicBoolean once = new AtomicBoolean();

        /// Set once the group left the map: it was evicted or disposed by its consumer.
        final AtomicBoolean detached = new AtomicBoolean();

        final Object gate = new Object();

        /// The queued items, guarded by {@code gate}.
        final ArrayDeque<V> queue = new ArrayDeque<>();

        /// The main pump parked on the full queue, with its item; guarded by {@code gate}.
        @Nullable CompletableFuture<Boolean> parked;

        @Nullable V parkedItem;

        /// The pending [#next()] of the consumer, guarded by {@code gate}.
        @Nullable CompletableFuture<Boolean> waiter;

        /// The group completed or failed; guarded by {@code gate}.
        boolean done;

        /// The consumer disposed the group; guarded by {@code gate}.
        volatile boolean disposed;

        /// The failure of the group; guarded by {@code gate}.
        @Nullable Throwable error;

        volatile @Nullable V current;

        StreamerCancellation cancellation;

        BufferedGroup(K key, GroupByBufferedStreamer<?, K, V> parent) {
            super(key);
            this.parent = parent;
        }

        @Override
        public @NonNull Streamer<@NonNull V> stream(@NonNull StreamerCancellation cancellation) {
            if (once.compareAndSet(false, true)) {
                this.cancellation = cancellation;
                cancellation.add(this);
                return this;
            }
            return StreamableError.createFailed(new IllegalStateException("Only one streamer is allowed!"));
        }

        // ------------------------------------------------------------------------------------------
        // main pump side

        /// Offers an item to the group.
        public @NonNull CompletionStage<Boolean> next(V value) {
            CompletableFuture<Boolean> signal;
            synchronized (gate) {
                // a completed, evicted or disposed group takes no more items
                if (done) {
                    return Streamer.NEXT_FALSE;
                }
                if (queue.size() >= parent.bufferSize) {
                    // the queue is full: park the main pump until the consumer takes an item
                    parkedItem = value;
                    parked = new CompletableFuture<>();
                    return parked;
                }
                signal = offer(value);
            }
            if (signal != null) {
                signal.complete(true);
            }
            return Streamer.NEXT_TRUE;
        }

        /// Queues the item and hands it to a waiting consumer right away. Returns the stage of that
        /// consumer to complete, or {@code null} if nobody waits.
        @Nullable
        CompletableFuture<Boolean> offer(V value) {
            queue.offer(value);
            var w = waiter;
            if (w == null) {
                return null;
            }
            waiter = null;
            current = queue.poll();
            return w;
        }

        /// Queues the item the main pump parked on the full queue. Returns the stage of the pump to
        /// complete, or {@code null} if nothing is parked.
        @Nullable
        CompletableFuture<Boolean> unpark() {
            var p = parked;
            if (p == null) {
                return null;
            }
            parked = null;
            queue.offer(parkedItem);
            parkedItem = null;
            return p;
        }

        /// Ends the group when the upstream completed or failed: the consumer drains the queued items
        /// before the terminal signal, except for a failure that is not delayed.
        void finish(@Nullable Throwable ex) {
            CompletableFuture<Boolean> signal;
            synchronized (gate) {
                if (done) {
                    return;
                }
                done = true;
                error = ex;
                // a failure that is not delayed drops the queued items
                if (ex != null && !parent.delayError) {
                    queue.clear();
                }
                signal = waiter;
                waiter = null;
            }
            if (signal != null) {
                if (ex != null) {
                    signal.completeExceptionally(ex);
                } else {
                    signal.complete(false);
                }
            }
        }

        /// The map evicted the group: it completes after its queued items. Returns true the first
        /// time the group is detached.
        boolean evict() {
            var detachedNow = detached.compareAndSet(false, true);
            CompletableFuture<Boolean> pump;
            synchronized (gate) {
                // the item parked on the full queue is handed over before the group completes
                pump = unpark();
            }
            if (pump != null) {
                pump.complete(true);
            }
            finish(null);
            return detachedNow;
        }

        /// The map reported this group as evicted.
        void evictionNotice() {
            parent.evictionNotice(this);
        }

        /// The main sequence ended without this group ever being streamed: it stops holding the
        /// upstream and completes after its queued items, like an evicted group. Returns false
        /// if the group was streamed and stays with its consumer.
        boolean abandon() {
            if (once.get()) {
                return false;
            }
            CompletableFuture<Boolean> pump;
            synchronized (gate) {
                pump = unpark();
            }
            if (pump != null) {
                pump.complete(true);
            }
            finish(null);
            return detached.compareAndSet(false, true);
        }

        // ------------------------------------------------------------------------------------------
        // consumer side

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            CompletableFuture<Boolean> pump;
            synchronized (gate) {
                if (queue.isEmpty()) {
                    if (done) {
                        var ex = error;
                        if (ex != null) {
                            return CompletableFuture.failedFuture(ex);
                        }
                        return Streamer.NEXT_FALSE;
                    }
                    var w = new CompletableFuture<Boolean>();
                    waiter = w;
                    return w;
                }
                current = queue.poll();
                // room was made for the item the main pump parked on the full queue
                pump = unpark();
            }
            if (pump != null) {
                pump.complete(true);
            }
            return Streamer.NEXT_TRUE;
        }

        @Override
        public @NonNull V current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            cancellation.remove(this);
            return Streamer.FINISHED;
        }

        @Override
        public void dispose() {
            CompletableFuture<Boolean> signal;
            CompletableFuture<Boolean> pump;
            synchronized (gate) {
                disposed = true;
                done = true;
                queue.clear();
                parkedItem = null;
                pump = parked;
                parked = null;
                signal = waiter;
                waiter = null;
            }
            if (signal != null) {
                signal.complete(false);
            }
            if (pump != null) {
                pump.complete(false);
            }
            if (detached.compareAndSet(false, true)) {
                parent.detached();
            }
        }

        @Override
        public boolean isDisposed() {
            return disposed;
        }
    }
}
