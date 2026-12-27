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
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

/**
 * A pull-model cache: streams the upstream once, records all of its events and replays them to
 * every consumer, including the consumers that realize themselves after the recording finished.
 * <p>
 * Like {@code StreamableReplay}, the recording is demand-driven: consumer pulls are served from
 * the recorded events when possible, otherwise a single shared upstream pull is issued whose
 * outcome is recorded once and delivered to every waiting consumer. The upstream is never pulled
 * without downstream demand.
 * <p>
 * Unlike a ref-counted replay, the lifetime of the recording does not depend on its consumers:
 * the source is realized when the first consumer arrives and never realized again, a consumer
 * leaving neither cancels the source nor drops the recording and a terminated recording stays
 * available for replay. Once the terminal event is recorded, the streaming of the source is
 * finished and the source is never pulled again.
 * @param <T> the value type
 */
public final class StreamableCache<T> implements Streamable<T>, HasUpstreamStreamableSource<T> {

    final Streamable<T> source;

    final int initialCapacity;

    /// The single recording of the source, set by the first realization.
    final AtomicReference<Recording<T>> current;

    /**
     * @param source the source to record
     * @param initialCapacity hint for the number of items to record
     */
    public StreamableCache(Streamable<T> source, int initialCapacity) {
        this.source = source;
        this.initialCapacity = initialCapacity;
        this.current = new AtomicReference<>();
    }

    @Override
    public @NonNull Streamable<@NonNull T> source() {
        return source;
    }

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        for (;;) {
            var recording = current.get();
            if (recording != null) {
                return recording.register(cancellation);
            }
            var u = new Recording<>(this);
            if (current.compareAndSet(null, u)) {
                // the first consumer realizes the sequence and streams the source
                var streamer = u.register(cancellation);
                u.realize();
                return streamer;
            }
        }
    }

    /// The single streaming of the source. All state is guarded by this recording's monitor.
    static final class Recording<T> {

        /// Marker of the completion terminal event.
        static final Object COMPLETED = new Object();

        final StreamableCache<T> parent;

        /// Guards this recording and the state of its consumers. A finished consumer drops its
        /// recording reference but keeps this monitor to coordinate its final cleanup.
        final Object monitor = new Object();

        /// The cancellation of the source's streaming; the cache itself never disposes it.
        final CompositeDisposable canceller;

        /// The recorded items in arrival order.
        final List<T> items;

        /// The consumers with a parked pull.
        final List<CacheStreamer<T>> waiters;

        /// The realized upstream, null until realized and again once the terminal event was recorded.
        Streamer<T> upstream;

        /// A single upstream pull is outstanding.
        boolean pulling;

        /// The terminal event: [COMPLETED] or the error {@code Throwable}, null until the source terminated.
        Object terminal;

        Recording(StreamableCache<T> parent) {
            this.parent = parent;
            this.canceller = new CompositeDisposable();
            this.items = new ArrayList<>(parent.initialCapacity);
            this.waiters = new ArrayList<>();
        }

        /// Creates the consumer state positioned at the first recorded event.
        CacheStreamer<T> register(StreamerCancellation cancellation) {
            return new CacheStreamer<>(this, cancellation);
        }

        /// Realizes the source once; the consumers that parked meanwhile are served by its pulls.
        void realize() {
            Streamer<T> s;
            try {
                s = parent.source.stream(canceller);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                List<Runnable> completions = new ArrayList<>();
                synchronized (monitor) {
                    // let the next realization retry the source
                    parent.current.compareAndSet(this, null);
                    failWaiters(completions, ex);
                }
                run(completions);
                throw ex;
            }
            synchronized (monitor) {
                upstream = s;
                schedulePull();
            }
        }

        /// Schedules a single shared upstream pull if the source was realized and did not
        /// terminate yet, no pull is outstanding and a consumer waits for more events. The caller
        /// must hold this recording's monitor.
        void schedulePull() {
            if (terminal != null || upstream == null || pulling || waiters.isEmpty()) {
                return;
            }
            pulling = true;
            var u = upstream;
            u.next().whenComplete((v, e) -> Recording.onUpstreamResult(this, v, e));
        }

        static <T> void onUpstreamResult(Recording<T> recording, Boolean v, Throwable e) {
            List<Runnable> completions = new ArrayList<>();
            Streamer<T> toFinish = null;
            synchronized (recording.monitor) {
                recording.pulling = false;
                if (e != null) {
                    recording.terminal = ExceptionHelper.unwrap(e);
                } else
                if (v) {
                    try {
                        var item = Objects.requireNonNull(recording.upstream.current(), "The upstream signalled a null value");
                        recording.items.add(item);
                    } catch (Throwable ex) {
                        Exceptions.throwIfFatal(ex);
                        recording.terminal = ExceptionHelper.unwrap(ex);
                    }
                } else {
                    recording.terminal = COMPLETED;
                }
                recording.serveWaiters(completions);
                if (recording.terminal != null) {
                    // the source terminated: its streaming ends here and it is never pulled again
                    toFinish = recording.upstream;
                    recording.upstream = null;
                }
                recording.schedulePull();
            }
            run(completions);
            if (toFinish != null) {
                // a failure of the source's finish does not belong to any consumer, report it globally
                toFinish.finish().whenComplete((_, fe) -> {
                    if (fe != null) {
                        var ex = ExceptionHelper.unwrap(fe);
                        if (!StreamableHelper.isCancellation(ex)) {
                            RxJavaPlugins.onError(ex);
                        }
                    }
                });
            }
        }

        /// Fails every parked pull with the given exception. The caller must hold this
        /// recording's monitor.
        void failWaiters(List<Runnable> completions, Throwable error) {
            for (var s : waiters) {
                var cf = s.parked;
                s.parked = null;
                completions.add(() -> cf.completeExceptionally(error));
            }
            waiters.clear();
        }

        /// Serves the parked consumers with the event their upstream pull produced: a recorded
        /// item or the terminal event, so every parked consumer stops waiting. The caller must
        /// hold this recording's monitor.
        void serveWaiters(List<Runnable> completions) {
            for (var s : waiters) {
                s.serve(completions);
            }
            waiters.clear();
        }

        static void run(List<Runnable> completions) {
            for (var r : completions) {
                r.run();
            }
        }
    }

    /// The per-consumer view of the recording. All state is guarded by the recording's monitor.
    static final class CacheStreamer<T> implements Streamer<T> {

        /// The recording while streaming; null after {@link #finish()}.
        Recording<T> recording;

        /// The monitor of the recording, retained to guard the cleanup after the recording is released.
        final Object monitor;

        /// The cancellation while streaming; null after {@link #finish()}.
        StreamerCancellation cancellation;

        /// The position of the next event to deliver.
        int position;

        /// The current item.
        T current;

        /// The consumer finished its streaming.
        boolean finished;

        /// The parked stage of an outstanding pull.
        CompletableFuture<Boolean> parked;

        /// Unhooks the parked pull when the consumer's cancellation is disposed.
        Disposable cancelHook;

        CacheStreamer(Recording<T> recording, StreamerCancellation cancellation) {
            this.recording = recording;
            this.monitor = recording.monitor;
            this.cancellation = cancellation;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            CompletableFuture<Boolean> cf;
            synchronized (monitor) {
                if (finished) {
                    return NEXT_FALSE;
                }
                var r = recording;
                var terminal = r.terminal;
                if (terminal != null && position >= r.items.size()) {
                    return terminal == Recording.COMPLETED
                            ? CompletableFuture.completedFuture(Boolean.FALSE)
                            : CompletableFuture.failedStage(ExceptionHelper.unwrap((Throwable)terminal));
                }
                if (position < r.items.size()) {
                    var item = r.items.get(position);
                    position++;
                    current = item;
                    return CompletableFuture.completedFuture(Boolean.TRUE);
                }
                cf = new CompletableFuture<>();
                parked = cf;
                r.waiters.add(this);
                if (cancelHook == null) {
                    cancelHook = Disposable.fromRunnable(this::onCancelled);
                    cancellation.add(cancelHook);
                }
                r.schedulePull();
            }
            return cf;
        }

        /// Releases the parked pull of this consumer when its cancellation was disposed so the
        /// blocked consumer loop ends with a {@link CancellationException}; a consumer that is
        /// not parked has nothing to release.
        void onCancelled() {
            CompletableFuture<Boolean> cf;
            synchronized (monitor) {
                var r = recording;
                if (r != null) {
                    r.waiters.remove(this);
                }
                cf = parked;
                parked = null;
            }
            if (cf != null) {
                cf.completeExceptionally(new CancellationException("The consumer was cancelled"));
            }
        }

        /// Serves this parked consumer: a consumer parks only at the end of the recording, so
        /// the event its upstream pull produced is the next one of this consumer. The caller
        /// must hold the recording's monitor.
        void serve(List<Runnable> completions) {
            var cf = parked;
            parked = null;
            var r = recording;
            var terminal = r.terminal;
            if (terminal != null) {
                if (terminal == Recording.COMPLETED) {
                    completions.add(() -> cf.complete(Boolean.FALSE));
                } else {
                    completions.add(() -> cf.completeExceptionally(ExceptionHelper.unwrap((Throwable)terminal)));
                }
            } else {
                var item = r.items.get(position);
                position++;
                current = item;
                completions.add(() -> cf.complete(Boolean.TRUE));
            }
        }

        @Override
        public @NonNull T current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            Disposable hook;
            StreamerCancellation c;
            synchronized (monitor) {
                if (finished) {
                    return FINISHED;
                }
                finished = true;
                parked = null;
                recording.waiters.remove(this);
                recording = null;
                current = null;
                hook = cancelHook;
                cancelHook = null;
                c = cancellation;
                cancellation = null;
            }
            if (hook != null) {
                c.delete(hook);
            }
            return FINISHED;
        }
    }
}
