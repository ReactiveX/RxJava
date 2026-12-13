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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.DisposableStreamerCancellation;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

/**
 * Races the given {@code Streamable} sources against each other and relays the items of
 * whichever source wins: the pull-model counterpart of {@code FlowableAmb}.
 * <p>
 * Because sources only produce when pulled, the race is started by subscribing the sources
 * in order and issuing each one's first pull right away. A source whose pull completes
 * synchronously wins the arbitration before the next source is even subscribed, mirroring
 * how the push-model amb lets an earlier synchronous emission beat the later subscriptions.
 * The first source to stage an outcome otherwise wins; outcomes that are already staged
 * when the arbitration runs are resolved by subscription order. The losing sources are
 * disposed on the win; their already in-flight pull, if any, settles asynchronously and is
 * dropped, after which the loser is finished silently - the loser is disposed on its next
 * staged item. Failures surfacing from losing sources are reported via
 * {@link RxJavaPlugins#onError(Throwable)} the same way the push-model amb does.
 * @param <T> the element type of the source and result sequences
 */
public record StreamableAmb<T>(Iterable<? extends Streamable<? extends T>> sources)
implements Streamable<T> {

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        var sourceList = new ArrayList<Streamable<? extends T>>();
        int i = 0;
        for (var source : sources) {
            if (source == null) {
                return StreamableError.createFailed(
                        new NullPointerException("The item at index " + i + " is null"));
            }
            sourceList.add(source);
            i++;
        }

        if (sourceList.isEmpty()) {
            return StreamableEmpty.createEmpty();
        }
        if (sourceList.size() == 1) {
            @SuppressWarnings("unchecked")
            var s = (Streamer<T>) sourceList.get(0).stream(cancellation);
            return s;
        }

        var streamer = new AmbStreamer<T>(sourceList, cancellation);
        cancellation.add(streamer);
        streamer.subscribeSources();
        return streamer;
    }

    static final class AmbStreamer<T> implements Streamer<T>, Disposable {

        final List<Streamable<? extends T>> sources;

        final StreamerCancellation cancellation;

        final List<Streamer<? extends T>> streamers;

        final List<DisposableStreamerCancellation> cancellers;

        /// The winning source index + 1; 0 = the race is undecided, -1 = cancelled.
        final AtomicInteger winner;

        final AtomicInteger wip;

        final AtomicReference<CompletableFuture<Boolean>> ready;

        /// The current outcome of a source before the winner is decided and of the winner
        /// afterwards: `TRUE` an item is staged, `FALSE` the source terminated, `null`
        /// nothing absorbed yet.
        final Boolean[] outcomes;

        /// The current failure of a source, consulted before [outcomes].
        final Throwable[] failures;

        /// A finish stage has been issued for the source at this index.
        final boolean[] finishIssued;

        /// A pull is outstanding on the winner source.
        boolean winnerPending;

        /// The terminal state has been decided.
        boolean done;

        /// The failure the terminal state was decided with; `null` when the sequence
        /// terminated normally.
        Throwable terminalFailure;

        /// [finish()] has been called by the downstream.
        volatile boolean finished;

        final AtomicBoolean cancelled;

        volatile T current;

        AmbStreamer(List<Streamable<? extends T>> sources, StreamerCancellation cancellation) {
            int n = sources.size();
            this.sources = sources;
            this.cancellation = cancellation;
            this.streamers = new ArrayList<>(n);
            this.cancellers = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                this.streamers.add(null);
                this.cancellers.add(null);
            }
            this.winner = new AtomicInteger();
            this.wip = new AtomicInteger();
            this.ready = new AtomicReference<>();
            this.outcomes = new Boolean[n];
            this.failures = new Throwable[n];
            this.finishIssued = new boolean[n];
            this.cancelled = new AtomicBoolean();
        }

        /// Subscribes the sources in order and starts their first pulls, stopping as soon
        /// as a synchronous outcome has decided the race.
        void subscribeSources() {
            int n = sources.size();
            for (int i = 0; i < n; i++) {
                if (winner.get() != 0 || cancelled.get()) {
                    return;
                }
                var c = cancellation.derive();
                Streamer<? extends T> s;
                try {
                    s = sources.get(i).stream(c);
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    cancellers.set(i, c);
                    absorb(i, null, ex);
                    continue;
                }
                streamers.set(i, s);
                cancellers.set(i, c);
                absorbPull(i, s.next());
            }
        }

        void absorbPull(int index, CompletionStage<Boolean> stage) {
            stage.whenComplete((v, e) -> absorb(index, v, e));
        }

        /// Handles the outcome of a pull of source [index]: before the race is decided it
        /// is a race signal, for the winner it is the next item or termination, for a loser
        /// it settles the disposed in-flight pull.
        void absorb(int index, Boolean v, Throwable e) {
            if (cancelled.get()) {
                return;
            }
            int w = winner.get();
            if (w != 0) {
                if (index == w - 1) {
                    winnerPending = false;
                    outcomes[index] = v;
                    failures[index] = e == null ? null : ExceptionHelper.unwrap(e);
                    loop();
                } else {
                    loserSettled(index, e);
                }
                return;
            }
            outcomes[index] = v;
            failures[index] = e == null ? null : ExceptionHelper.unwrap(e);
            loop();
        }

        /// A losing source's in-flight pull settled after the win: its outcome is dropped
        /// and the source is finished silently; a failure is reported as undeliverable.
        void loserSettled(int index, Throwable e) {
            if (e != null && !StreamableHelper.isCancellation(e)) {
                RxJavaPlugins.onError(ExceptionHelper.unwrap(e));
            }
            finishDetached(index);
        }

        void finishDetached(int index) {
            if (finishIssued[index] || cancelled.get()) {
                return;
            }
            finishIssued[index] = true;
            var s = streamers.get(index);
            if (s == null) {
                return;
            }
            s.finish().whenComplete((_, fe) -> {
                if (fe != null && !StreamableHelper.isCancellation(fe)) {
                    RxJavaPlugins.onError(ExceptionHelper.unwrap(fe));
                }
            });
        }

        void loop() {
            if (wip.getAndIncrement() != 0) {
                return;
            }

            var missed = 1;
            for (;;) {
                if (finished) {
                    ready.lazySet(null);
                    missed = wip.addAndGet(-missed);
                    if (missed == 0) {
                        break;
                    }
                    continue;
                }

                int w = winner.get();

                // Arbitrate the race: the first source with an absorbed outcome wins,
                // ties between already staged outcomes are broken by subscription order.
                if (w == 0) {
                    int n = sources.size();
                    for (int i = 0; i < n; i++) {
                        if (failures[i] != null || outcomes[i] != null) {
                            if (winner.compareAndSet(0, i + 1)) {
                                w = i + 1;
                                // Dispose the losing sources; their in-flight pulls, if
                                // any, settle into [loserSettled] and get finished there.
                                for (int j = 0; j < n; j++) {
                                    if (j != i) {
                                        var lc = cancellers.get(j);
                                        if (lc != null) {
                                            lc.dispose();
                                        }
                                        if (failures[j] != null) {
                                            RxJavaPlugins.onError(failures[j]);
                                            failures[j] = null;
                                        }
                                    }
                                }
                            }
                            break;
                        }
                    }
                }

                if (w >= 1) {
                    int idx = w - 1;

                    var f = failures[idx];
                    if (f != null) {
                        failures[idx] = null;
                        terminalFailure = f;
                        done = true;
                        finishDetached(idx);
                    } else {
                        var o = outcomes[idx];
                        if (Boolean.TRUE.equals(o)) {
                            var cf = ready.get();
                            if (cf != null) {
                                ready.lazySet(null);
                                current = streamers.get(idx).current();
                                outcomes[idx] = null;
                                cf.complete(true);
                            }
                            // otherwise the staged item waits for the next pull
                        } else
                        if (o != null) {
                            outcomes[idx] = null;
                            done = true;
                            finishDetached(idx);
                        }

                        if (!done && !winnerPending
                                && outcomes[idx] == null && failures[idx] == null) {
                            winnerPending = true;
                            absorbPull(idx, streamers.get(idx).next());
                        }
                    }
                }

                // Terminal delivery: re-runs for every pull that arrives afterwards.
                if (done) {
                    var cf = ready.get();
                    if (cf != null) {
                        ready.lazySet(null);
                        current = null;
                        var err = terminalFailure;
                        if (err != null) {
                            cf.completeExceptionally(err);
                        } else {
                            cf.complete(false);
                        }
                    }
                }

                missed = wip.decrementAndGet();
                if (missed == 0) {
                    break;
                }
                missed = 1;
            }
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            var cf = new CompletableFuture<Boolean>();
            ready.lazySet(cf);
            loop();
            return cf;
        }

        @Override
        public T current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            finished = true;
            current = null;
            cancellation.delete(this);
            var stages = new ArrayList<CompletionStage<Void>>(sources.size());
            if (cancelled.compareAndSet(false, true)) {
                issueAllFinishes(stages);
                var cf = ready.get();
                if (cf != null) {
                    ready.lazySet(null);
                    cf.completeExceptionally(new CancellationException());
                }
            } else {
                issueAllFinishes(stages);
            }
            return StreamableHelper.awaitAllVoid(stages);
        }

        void issueAllFinishes(List<CompletionStage<Void>> stages) {
            for (int i = 0; i < sources.size(); i++) {
                if (!finishIssued[i]) {
                    finishIssued[i] = true;
                    var s = streamers.get(i);
                    if (s != null) {
                        stages.add(s.finish());
                    }
                }
            }
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
                winner.lazySet(-1);
                for (var c : cancellers) {
                    if (c != null) {
                        c.dispose();
                    }
                }
                var stages = new ArrayList<CompletionStage<Void>>(sources.size());
                issueAllFinishes(stages);
                StreamableHelper.whenComplete(StreamableHelper.awaitAllVoid(stages), (_, e) -> {
                    if (e != null && !StreamableHelper.isCancellation(e)) {
                        RxJavaPlugins.onError(ExceptionHelper.unwrap(e));
                    }
                });
                var cf = ready.get();
                if (cf != null) {
                    ready.lazySet(null);
                    current = null;
                    cf.completeExceptionally(new CancellationException());
                }
            }
        }

        @Override
        public boolean isDisposed() {
            return cancelled.get();
        }
    }
}
