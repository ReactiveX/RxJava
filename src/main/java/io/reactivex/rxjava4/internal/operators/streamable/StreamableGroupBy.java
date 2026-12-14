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

import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BiConsumer;

import io.reactivex.rxjava4.annotations.*;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.*;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Function;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;

/// Groups the upstream items by key into {@link GroupedStreamable}s, one item at a time: an
/// item is handed over to its group only when that group's consumer pulls it, so the upstream
/// runs no ahead of the groups.
/// <p>
/// When the main sequence finishes, groups nobody streamed are abandoned the way
/// {@code FlowableGroupBy} abandons groups without a subscriber: they leave the group map (a
/// later item of their key would start a new group), the item parked in their hand-off is
/// dropped and a late {@code stream()} on them completes right away.
/// @param <K> the key type
/// @param <T> the upstream value type
public record StreamableGroupBy<K, T>(Streamable<T> source, Function<? super T, ? extends K> keySelector)
implements Streamable<GroupedStreamable<K, T>>, HasUpstreamStreamableSource<T> {

    @Override
    public @NonNull Streamer<GroupedStreamable<K, T>> stream(@NonNull StreamerCancellation cancellation) {
        var streamer = new GroupByStreamer<K, T>(source.stream(cancellation), keySelector);
        streamer.drain();
        return streamer;
    }

    static final class GroupByStreamer<K, T>
    implements Streamer<GroupedStreamable<K, T>>,
    BiConsumer<Object, Throwable>, java.util.function.Function<Boolean, Boolean> {

        static final Object NULL_KEY = new Object();

        final Streamer<T> upstream;

        final Function<? super T, ? extends K> keySelector;

        final AtomicInteger wip;

        final Map<Object, BasicGroupedStreamable<K, T>> groups;

        final CompletableFuture<Void> onFinish;

        volatile boolean done;

        volatile GroupedStreamable<K, T> currentGroup;

        volatile GroupedStreamable<K, T> currentNext;

        final StageResumable<Boolean> mainNext;

        GroupByStreamer(Streamer<T> upstream, Function<? super T, ? extends K> keySelector) {
            this.upstream = upstream;
            this.keySelector = keySelector;
            this.wip = new AtomicInteger();
            this.groups = new ConcurrentHashMap<>();
            this.mainNext = new StageResumable<>();
            this.onFinish = new CompletableFuture<>();
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cs = mainNext.await().thenApply(this);
            return cs;
        }

        @Override
        public Boolean apply(Boolean v) {
            if (v) {
                currentNext = currentGroup;
            } else {
                currentNext = null;
            }
            currentGroup = null;
            return v;
        }

        @Override
        public @NonNull GroupedStreamable<K, T> current() {
            return currentNext;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            done = true;
            abandonUnstreamed();
            drain();
            return onFinish;
        }

        /// Abandons the groups nobody streamed so none of their hand-offs stays pending.
        void abandonUnstreamed() {
            for (var g : groups.values()) {
                if (g instanceof AsyncGroup<K, T> a) {
                    a.abandon();
                }
            }
        }

        void drain() {
            if (wip.getAndIncrement() != 0) {
                return;
            }

            do {
                if (done) {
                    upstream.finish().whenComplete(this);
                    break;
                } else {
                    upstream.next().whenComplete(this);
                }
            } while (wip.decrementAndGet() != 0);
        }

        @Override
        public void accept(Object t, Throwable u) {
            if (done) {
                upstream.finish().whenComplete((v, e) -> {
                    currentNext = null;
                    currentGroup = null;
                    if (e != null) {
                        onFinish.completeExceptionally(e);
                    } else {
                        onFinish.complete(v);
                    }
                });
            } else {
                if (u != null) {
                    done = true;
                    for (var g : groups.values()) {
                        g.finish(u); // TODO whenComplete
                    }
                    groups.clear();
                    mainNext.ready().completeExceptionally(u);
                } else
                if ((Boolean)t) {
                    try {
                        var c = upstream.current();
                        var key = keySelector.apply(c);

                        var mapKey = key != null ? key : NULL_KEY;
                        var g = groups.get(mapKey);
                        if (g == null) {
                            g = new AsyncGroup<>(key, this);
                            groups.put(mapKey, g);
                            currentGroup = g;
                            mainNext.ready().complete(true);
                        }
                        g.next(c).whenComplete((_, _) -> drain());
                    } catch (Throwable ex) {
                        Exceptions.throwIfFatal(ex);
                        done = true;
                        for (var g : groups.values()) {
                            g.finish(ex);
                        }
                        groups.clear();
                        mainNext.ready().completeExceptionally(ex);
                    }
                } else {
                    done = true;
                    for (var g : groups.values()) {
                        g.finish(null);
                    }
                    groups.clear();
                    mainNext.ready().complete(false);
                }
            }
        }

        @SuppressWarnings("unchecked")
        void delete(K key) {
            groups.replace(key != null ? key : NULL_KEY, (BasicGroupedStreamable<K, T>)TombstoneGroup.INSTANCE);
        }

        /// Removes the group from the map unless it was already replaced by a tombstone.
        void remove(K key, BasicGroupedStreamable<K, T> group) {
            groups.remove(key != null ? key : NULL_KEY, group);
        }

        boolean isDeleted(K key) {
            var e = groups.get(key != null ? key : NULL_KEY);
            return e == null || e == TombstoneGroup.INSTANCE;
        }
    }

    static abstract class BasicGroupedStreamable<K, T> extends GroupedStreamable<K, T>
    implements StreamSink<T> {
        BasicGroupedStreamable(K key) {
            super(key);
        }

        public abstract CompletionStage<Boolean> next(@NonNull T value);

        public abstract CompletionStage<Void> finish(@Nullable Throwable throwable);
    }

    static final class AsyncGroup<K, T> extends BasicGroupedStreamable<K, T>
    implements Streamer<T>, Disposable, java.util.function.Function<Boolean, Boolean> {

        final AtomicBoolean once;

        final GroupByStreamer<K, T> parent;

        final StageResumable<Boolean> sendCanProgress;

        final StageResumable<Boolean> nextCanProgress;

        volatile T item;

        volatile T current;

        /// Set once the group was abandoned by the parent: it delivers nothing and completes.
        volatile boolean abandoned;

        StreamerCancellation cancellation;

        AsyncGroup(K key, GroupByStreamer<K, T> parent) {
            super(key);
            this.once = new AtomicBoolean();
            this.parent = parent;
            this.sendCanProgress = new StageResumable<>();
            this.nextCanProgress = new StageResumable<>();
        }

        @Override
        public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
            if (once.compareAndSet(false, true)) {
                this.cancellation = cancellation;
                cancellation.add(this);
                return this;
            }
            return StreamableError.createFailed(new IllegalStateException("Only one streamer is allowed!"));
        }

        /// Abandons the group nobody streamed, the way {@code FlowableGroupBy} abandons groups
        /// without a subscriber: the item parked in its hand-off is dropped, the group leaves
        /// the map so a later item of the key may start a new group, and a late {@link Streamer}
        /// completes right away. Returns false if the group was streamed and stays alive.
        boolean abandon() {
            if (once.get()) {
                return false;
            }
            abandoned = true;
            // releases the parent-side hand-off so the item does not stay parked in it
            sendCanProgress.ready().complete(true);
            parent.remove(getKey(), this);
            return true;
        }

        @Override
        public CompletionStage<Boolean> next(T value) {
            return sendCanProgress.await().thenApply(_ -> {
                item = value;
                nextCanProgress.ready().complete(true);
                return true;
            });
        }

        @Override
        public CompletionStage<Void> finish(@Nullable Throwable throwable) {
            return sendCanProgress.await().thenAccept(_ -> {
                if (throwable == null) {
                    nextCanProgress.ready().complete(false);
                } else {
                    nextCanProgress.ready().completeExceptionally(throwable);
                }
            });
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            if (abandoned) {
                return NEXT_FALSE;
            }
            sendCanProgress.ready().complete(true);
            return nextCanProgress.await().thenApply(this);
        }

        @Override
        public @NonNull Boolean apply(@NonNull Boolean b) {
            current = item;
            item = null;
            return b;
        }

        @Override
        public @NonNull T current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            this.cancellation.remove(this);
            return FINISHED;
        }

        @Override
        public void dispose() {
            parent.delete(getKey());
        }

        @Override
        public boolean isDisposed() {
            return parent.isDeleted(getKey());
        }
    }

    static final class TombstoneGroup extends BasicGroupedStreamable<Object, Object> {

        static final Object TOMBSTONE_KEY = new Object();

        static final TombstoneGroup INSTANCE = new TombstoneGroup();

        TombstoneGroup() {
            super(TOMBSTONE_KEY);
        }

        @Override
        public @NonNull Streamer<@NonNull Object> stream(@NonNull StreamerCancellation cancellation) {
            return StreamableError.createFailed(new CancellationException("TOMBSTONE"));
        }

        @Override
        public CompletionStage<Boolean> next(Object value) {
            return Streamer.NEXT_TRUE;
        }

        @Override
        public CompletionStage<Void> finish(@Nullable Throwable throwable) {
            return Streamer.FINISHED;
        }
    }
}
