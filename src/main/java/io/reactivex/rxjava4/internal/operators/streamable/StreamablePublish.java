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
import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.DisposableStreamerCancellation;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.exceptions.MissingBackpressureException;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

/**
 * A pull-model multicast: shares one streaming of the upstream among any number of consumers,
 * without replaying past events: consumers realizing themselves before
 * {@link #connect(Consumer)} receive the events from the start of the session, consumers
 * realizing themselves afterwards receive only the events emitted past their realization.
 * <p>
 * The connection is demand-driven, mirroring the request management of
 * {@code FlowablePublish}: consumer pulls are served through a single shared streaming of
 * the upstream; the upstream is never pulled without downstream demand. Before
 * {@link #connect(Consumer)}, consumer pulls park until the connection is established, just
 * like subscribing to a {@code ConnectableFlowable} before connecting.
 * <p>
 * The {@code bufferSize} of the connection bounds how many items may be in flight for the
 * slowest active consumer: a consumer may run at most {@code bufferSize} items ahead of the
 * slowest one; pulling an item that would exceed this window fails the whole multicast with
 * a {@link MissingBackpressureException}, just like the bounded queue of
 * {@code FlowablePublish} failing on overflow. Items every active consumer has already
 * consumed are dropped immediately.
 * <p>
 * The connection's lifecycle: {@code connect()} realizes the source once per session, the
 * returned {@link Disposable} ends the session, a terminal event of the upstream leaves the
 * session available for later consumers (receiving only the terminal) until {@link #reset()}
 * or the next {@code connect()} replaces it with a fresh session.
 * @param <T> the value type
 */
public final class StreamablePublish<T> implements ConnectableStreamable<T>, HasUpstreamStreamableSource<T> {

    final Streamable<T> source;

    final int bufferSize;

    final AtomicReference<Connection<T>> current;

    /**
     * Creates a multicasting {@link ConnectableStreamable} with the given in-flight window.
     * @param <T> the value type
     * @param source the source {@code Streamable} to use
     * @param bufferSize the maximum number of items that may be pending for the slowest active consumer
     * @return the new {@code ConnectableStreamable} instance
     */
    public static <T> ConnectableStreamable<T> create(Streamable<T> source, int bufferSize) {
        return RxJavaPlugins.onAssembly(new StreamablePublish<>(source, bufferSize));
    }

    StreamablePublish(Streamable<T> source, int bufferSize) {
        this.source = source;
        this.bufferSize = bufferSize;
        this.current = new AtomicReference<>();
    }

    @Override
    public @NonNull Streamable<@NonNull T> source() {
        return source;
    }

    @Override
    public @NonNull Streamer<@NonNull T> stream(@NonNull StreamerCancellation cancellation) {
        for (;;) {
            var conn = current.get();
            if (conn == null) {
                var u = new Connection<>(this);
                if (!current.compareAndSet(null, u)) {
                    continue;
                }
                conn = u;
            }
            return conn.register(cancellation);
        }
    }

    @Override
    public void connect(@NonNull Consumer<? super Disposable> connection) {
        Connection<T> conn;
        boolean doConnect;
        // we loop because concurrent connect/disconnect and termination may change the state
        for (;;) {
            var ps = current.get();
            // if there is none yet or the session has terminated
            if (ps == null || ps.isDead()) {
                Connection<T> u;
                try {
                    u = new Connection<>(this);
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    throw ExceptionHelper.wrapOrThrow(ex);
                }
                if (!current.compareAndSet(ps, u)) {
                    // did not work, perhaps a new consumer arrived
                    // and created a new session as well, retry
                    continue;
                }
                conn = u;
            } else {
                conn = ps;
            }
            // if connect() was called concurrently, only one of them should actually
            // connect to the source
            doConnect = conn.shouldConnect.compareAndSet(false, true);
            break; // NOPMD
        }
        try {
            connection.accept(conn.connectionDisposable);
        } catch (Throwable ex) {
            Exceptions.throwIfFatal(ex);
            if (doConnect) {
                conn.shouldConnect.compareAndSet(true, false);
            }
            throw ExceptionHelper.wrapOrThrow(ex);
        }
        if (doConnect) {
            conn.realize();
        }
    }

    @Override
    public void reset() {
        var conn = current.get();
        if (conn != null && conn.isDead()) {
            current.compareAndSet(conn, null);
        }
    }

    static final class Connection<T> {

        final StreamablePublish<T> parent;

        final DisposableStreamerCancellation canceller;

        /// The monitor guarding this session's state; kept separate from this instance so a
        /// finished consumer can drop its connection reference yet still lock correctly.
        final Object monitor = new Object();

        final AtomicBoolean shouldConnect;

        /// The realized upstream, set once by [#realize()].
        Streamer<T> upstream;

        /// The consumers of this session, guarded by [monitor].
        final List<PublishStreamer<T>> consumers;

        /// The consumers with a parked pull, guarded by [monitor].
        final List<PublishStreamer<T>> waiters;

        /// The items not yet consumed by every active consumer, in sequence order,
        /// guarded by [monitor]; headSeq is the sequence number of the first retained item.
        final ArrayDeque<T> items;

        /// The global sequence number of the first retained item, guarded by [monitor].
        long headSeq;

        /// The global sequence number the next event will get, guarded by [monitor].
        long nextSeq;

        /// The natural terminal event: [COMPLETED] or the upstream error {@code Throwable},
        /// null until the upstream terminated, guarded by [monitor]. Natural terminals are
        /// delivered positionally: items recorded before the terminal are delivered first.
        Object terminal;

        /// The global sequence number of the natural terminal event, guarded by [monitor].
        long terminalSeq;

        /// A single upstream pull is outstanding, guarded by [monitor].
        boolean pulling;

        /// The upstream signalled a terminal event or the session failed, guarded by [monitor].
        volatile boolean terminated;

        /// The connection was disposed, guarded by [monitor].
        boolean disposed;

        final Disposable connectionDisposable;

        /// Marker of the completion terminal event.
        static final Object COMPLETED = new Object();

        Connection(StreamablePublish<T> parent) {
            this.parent = parent;
            this.canceller = new CompositeDisposable();
            this.shouldConnect = new AtomicBoolean();
            this.consumers = new ArrayList<>();
            this.waiters = new ArrayList<>();
            this.items = new ArrayDeque<>();
            this.connectionDisposable = new ConnectionDisposable(this);
        }

        boolean isDead() {
            return terminated || disposed;
        }

        /// The earliest position any active consumer still reads at; items below it
        /// are safe to drop.
        long minConsumerPosition() {
            long result = Long.MAX_VALUE;
            for (var s : consumers) {
                result = Math.min(result, s.position);
            }
            return result;
        }

        /// True if appending the next pulled item would exceed the in-flight window of
        /// the slowest active consumer. The caller must hold this connection's monitor.
        boolean hasWindowOverflow() {
            return nextSeq - minConsumerPosition() >= parent.bufferSize;
        }

        /// Returns the item at the given global sequence number. The caller must hold
        /// this connection's monitor.
        T itemAt(long seq) {
            var it = items.iterator();
            long walk = headSeq;
            while (walk < seq) {
                it.next();
                walk++;
            }
            return it.next();
        }

        /// Creates the consumer state positioned at the current end of the session:
        /// publish delivers only the events emitted past the consumer's realization.
        PublishStreamer<T> register(StreamerCancellation cancellation) {
            var s = new PublishStreamer<>(this, cancellation);
            synchronized (monitor) {
                s.position = nextSeq;
                consumers.add(s);
            }
            return s;
        }

        /// Realizes the upstream once per session and releases the consumers parked
        /// before the connection was established.
        void realize() {
            Streamer<T> s;
            try {
                s = parent.source.stream(canceller);
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                List<Runnable> completions = new ArrayList<>();
                synchronized (monitor) {
                    disposed = true;
                    parent.current.compareAndSet(this, null);
                    failWaiters(completions, ex);
                }
                Connection.run(completions);
                throw ex;
            }
            synchronized (monitor) {
                if (disposed) {
                    return;
                }
                upstream = s;
                schedulePull();
            }
        }

        /// Disposes the session: cancels the upstream and releases the parked consumers
        /// without any further events, just like disconnecting a {@code ConnectableFlowable}
        /// may leave its subscribers without a terminal event.
        void dispose() {
            List<Runnable> completions = new ArrayList<>();
            Streamer<T> s;
            synchronized (monitor) {
                if (disposed) {
                    return;
                }
                disposed = true;
                parent.current.compareAndSet(this, null);
                failWaiters(completions, new CancellationException("The connection was disposed"));
                s = upstream;
            }
            Connection.run(completions);
            canceller.dispose();
            if (s != null) {
                s.finish().whenComplete((_, fe) -> {
                    if (fe != null) {
                        var ex = ExceptionHelper.unwrap(fe);
                        if (!StreamableHelper.isCancellation(ex)) {
                            RxJavaPlugins.onError(ex);
                        }
                    }
                });
            }
        }

        /// Records the completion terminal and serves the parked consumers. The caller
        /// must hold this connection's monitor.
        void complete(List<Runnable> completions) {
            terminal = COMPLETED;
            terminalSeq = nextSeq++;
            terminated = true;
            serveWaiters(completions);
        }

        /// Records the upstream failure as a positional terminal: items recorded before
        /// the failure are delivered first. The caller must hold this connection's monitor.
        void fail(List<Runnable> completions, Throwable error) {
            terminal = error;
            terminalSeq = nextSeq++;
            terminated = true;
            serveWaiters(completions);
        }

        /// Fails the whole multicast with the given error regardless of any consumer's
        /// position, mirroring the multicast-wide failure of {@code FlowablePublish} when
        /// its bounded queue overflows. The caller must hold this connection's monitor.
        void failAll(List<Runnable> completions, Throwable error) {
            terminal = error;
            terminalSeq = 0L;
            terminated = true;
            serveWaiters(completions);
        }

        /// Appends the pulled item, drops the items every active consumer has already
        /// consumed and serves the parked consumers. The caller must hold this
        /// connection's monitor.
        void deliver(T item, List<Runnable> completions) {
            items.addLast(item);
            nextSeq++;
            evict();
            serveWaiters(completions);
        }

        /// Drops the items below the position of the slowest active consumer; a lagging
        /// consumer never loses items it has not consumed yet. The caller must hold
        /// this connection's monitor.
        void evict() {
            var floor = minConsumerPosition();
            while (headSeq < floor && !items.isEmpty()) {
                items.pollFirst();
                headSeq++;
            }
        }

        /// Schedules a single shared upstream pull if consumers wait for more events,
        /// the connection is established and no pull is outstanding. The caller must
        /// hold this connection's monitor.
        void schedulePull() {
            if (upstream == null || pulling || terminated || disposed
                    || canceller.isDisposed() || waiters.isEmpty()) {
                return;
            }
            pulling = true;
            var u = upstream;
            u.next().whenComplete((v, e) -> Connection.onUpstreamResult(this, v, e));
        }

        static <T> void onUpstreamResult(Connection<T> conn, Boolean v, Throwable e) {
            List<Runnable> completions = new ArrayList<>();
            Streamer<T> toFinish = null;
            synchronized (conn.monitor) {
                conn.pulling = false;
                if (conn.disposed) {
                    conn.failWaiters(completions, new CancellationException("The connection was disposed"));
                } else
                if (e != null) {
                    var ex = ExceptionHelper.unwrap(e);
                    if (StreamableHelper.isCancellation(ex)) {
                        conn.failWaiters(completions, ex);
                    } else {
                        conn.fail(completions, ex);
                    }
                } else
                if (v) {
                    try {
                        var item = Objects.requireNonNull(conn.upstream.current(), "The upstream signalled a null value");
                        if (conn.hasWindowOverflow()) {
                            // the multicast-wide failure also kills the rest of the session
                            conn.failAll(completions, new MissingBackpressureException(
                                    "The publish(" + conn.parent.bufferSize + ") window overflowed: "
                                    + "an item arrived while the slowest consumer lagged behind by "
                                    + (conn.nextSeq - conn.minConsumerPosition()) + " items"));
                            conn.disposed = true;
                            conn.parent.current.compareAndSet(conn, null);
                            conn.canceller.dispose();
                            toFinish = conn.upstream;
                        } else {
                            conn.deliver(item, completions);
                        }
                    } catch (Throwable ex) {
                        Exceptions.throwIfFatal(ex);
                        conn.fail(completions, ex);
                    }
                } else {
                    conn.complete(completions);
                }
                conn.schedulePull();
            }
            Connection.run(completions);
            if (toFinish != null) {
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

        /// Fails every parked pull with the given exception. The caller must hold
        /// this connection's monitor.
        void failWaiters(List<Runnable> completions, Throwable error) {
            for (var s : waiters) {
                var cf = s.parked;
                s.parked = null;
                if (cf != null) {
                    completions.add(() -> cf.completeExceptionally(error));
                }
            }
            waiters.clear();
        }

        /// Serves the parked consumers once an event became available at their position.
        /// The caller must hold this connection's monitor.
        void serveWaiters(List<Runnable> completions) {
            var it = waiters.iterator();
            while (it.hasNext()) {
                var s = it.next();
                if (s.serve(completions)) {
                    it.remove();
                }
            }
        }

        static void run(List<Runnable> completions) {
            for (var r : completions) {
                r.run();
            }
        }

        static final class ConnectionDisposable implements Disposable {

            final Connection<?> connection;

            volatile boolean disposed;

            ConnectionDisposable(Connection<?> connection) {
                this.connection = connection;
            }

            @Override
            public void dispose() {
                disposed = true;
                connection.dispose();
            }

            @Override
            public boolean isDisposed() {
                return disposed;
            }
        }
    }

    static final class PublishStreamer<T> implements Streamer<T> {

        Connection<T> connection;

        final Object monitor;

        StreamerCancellation cancellation;

        /// The position of the next event to deliver, guarded by the connection's monitor.
        long position;

        /// The current item, guarded by the connection's monitor.
        T current;

        /// The consumer finished its streaming, guarded by the connection's monitor.
        boolean finished;

        /// The parked stage of an outstanding pull, guarded by the connection's monitor.
        CompletableFuture<Boolean> parked;

        /// Unhooks the parked pull when the consumer's cancellation is disposed.
        Disposable cancelHook;

        PublishStreamer(Connection<T> connection, StreamerCancellation cancellation) {
            this.connection = connection;
            this.monitor = connection.monitor;
            this.cancellation = cancellation;
        }

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            CompletableFuture<Boolean> cf;
            synchronized (monitor) {
                if (finished) {
                    return NEXT_FALSE;
                }
                if (position < connection.headSeq) {
                    // items dropped beyond the consumer's reach are skipped
                    position = connection.headSeq;
                }
                if (connection.terminal != null && position >= connection.terminalSeq) {
                    var terminal = connection.terminal;
                    return terminal == Connection.COMPLETED
                            ? CompletableFuture.completedFuture(Boolean.FALSE)
                            : CompletableFuture.failedStage(ExceptionHelper.unwrap((Throwable)terminal));
                }
                if (position < connection.nextSeq) {
                    var item = connection.itemAt(position);
                    position++;
                    current = item;
                    return CompletableFuture.completedFuture(Boolean.TRUE);
                }
                cf = new CompletableFuture<>();
                parked = cf;
                connection.waiters.add(this);
                if (cancelHook == null) {
                    cancelHook = Disposable.fromRunnable(this::onCancelled);
                    cancellation.add(cancelHook);
                }
                connection.schedulePull();
            }
            return cf;
        }

        /// Unhooks the parked pull when the consumer's cancellation was disposed so the
        /// blocked consumer loop is released via a {@link CancellationException}.
        void onCancelled() {
            List<Runnable> completions = new ArrayList<>();
            synchronized (monitor) {
                if (finished) {
                    return;
                }
                connection.consumers.remove(this);
                connection.waiters.remove(this);
                var cf = parked;
                parked = null;
                if (cf != null) {
                    completions.add(() -> cf.completeExceptionally(
                            new CancellationException("The consumer was cancelled")));
                }
            }
            Connection.run(completions);
        }

        /// Serves this consumer if an event became available at its position. The caller
        /// must hold the connection's monitor.
        /// @return true if this consumer was served and no longer waits
        boolean serve(List<Runnable> completions) {
            var cf = parked;
            if (cf == null) {
                return true;
            }
            if (finished) {
                parked = null;
                return true;
            }
            if (connection.terminal != null && position >= connection.terminalSeq) {
                parked = null;
                var terminal = connection.terminal;
                if (terminal == Connection.COMPLETED) {
                    completions.add(() -> cf.complete(Boolean.FALSE));
                } else {
                    completions.add(() -> cf.completeExceptionally(ExceptionHelper.unwrap((Throwable)terminal)));
                }
                return true;
            }
            if (position < connection.nextSeq) {
                parked = null;
                var item = connection.itemAt(position);
                position++;
                current = item;
                completions.add(() -> cf.complete(Boolean.TRUE));
                return true;
            }
            return false;
        }

        @Override
        public @NonNull T current() {
            return current;
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            StreamerCancellation c;
            Disposable hook;
            synchronized (monitor) {
                if (finished) {
                    return FINISHED;
                }
                finished = true;
                parked = null;
                var conn = connection;
                connection = null;
                current = null;
                if (conn != null) {
                    conn.consumers.remove(this);
                    conn.waiters.remove(this);
                }
                hook = cancelHook;
                cancelHook = null;
                c = cancellation;
                cancellation = null;
            }
            if (hook != null && c != null) {
                c.delete(hook);
            }
            return FINISHED;
        }
    }
}
