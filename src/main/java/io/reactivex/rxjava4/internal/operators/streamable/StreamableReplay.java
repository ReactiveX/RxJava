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
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import io.reactivex.rxjava4.functions.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.disposables.DisposableStreamerCancellation;
import io.reactivex.rxjava4.disposables.StreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.internal.fuseable.HasUpstreamStreamableSource;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

/**
 * A pull-model replay: shares one streaming of the upstream among any number of consumers,
 * records the upstream events in a replay buffer and delivers them (re)peatedly to
 * consumers that realize themselves later, according to the buffer's eviction policy.
 * <p>
 * The connection is demand-driven, mirroring the upstream request management of
 * {@code FlowableReplay}: consumer pulls are served from the replay buffer when possible,
 * otherwise a single shared upstream pull is issued whose outcome is recorded once and
 * delivered to every waiting consumer. The upstream is never pulled without downstream
 * demand. Before {@link #connect(Consumer)}, consumer pulls park until the connection
 * is established, just like subscribing to a {@code ConnectableFlowable} before connecting.
 * <p>
 * The connection's lifecycle: {@code connect()} realizes the source once per session
 * (a fresh buffer is used for every session), the returned {@link Disposable} ends the
 * session, a terminal event of the upstream leaves the session available for replay until
 * {@link #reset()} or the next {@code connect()} replaces it with a fresh session.
 * @param <T> the value type
 */
public final class StreamableReplay<T> implements ConnectableStreamable<T>, HasUpstreamStreamableSource<T> {

    final Streamable<T> source;

    final Supplier<? extends ReplayBuffer<T>> bufferFactory;

    final AtomicReference<Connection<T>> current;

    /**
     * Creates a replaying {@link ConnectableStreamable} with an unbounded buffer.
     * @param <T> the value type
     * @param source the source {@code Streamable} to use
     * @return the new {@code ConnectableStreamable} instance
     */
    public static <T> ConnectableStreamable<T> createFrom(Streamable<T> source) {
        return RxJavaPlugins.onAssembly(new StreamableReplay<>(source,
                () -> new ReplayBuffer<>(Integer.MAX_VALUE, 0L, null, null, false)));
    }

    /**
     * Creates a replaying {@link ConnectableStreamable} with a size bound buffer.
     * @param <T> the value type
     * @param source the source {@code Streamable} to use
     * @param bufferSize the maximum number of elements to hold
     * @param eagerTruncate if true, the head reference is refreshed to avoid unwanted item retention
     * @return the new {@code ConnectableStreamable} instance
     */
    public static <T> ConnectableStreamable<T> create(Streamable<T> source, int bufferSize, boolean eagerTruncate) {
        if (bufferSize == Integer.MAX_VALUE) {
            return createFrom(source);
        }
        return RxJavaPlugins.onAssembly(new StreamableReplay<>(source,
                () -> new ReplayBuffer<>(bufferSize, 0L, null, null, eagerTruncate)));
    }

    /**
     * Creates a replaying {@link ConnectableStreamable} with a time bound buffer.
     * @param <T> the value type
     * @param source the source {@code Streamable} to use
     * @param maxAge the maximum age of entries
     * @param unit the unit of measure of the age amount
     * @param scheduler the target scheduler providing the current time
     * @param eagerTruncate if true, the head reference is refreshed to avoid unwanted item retention
     * @return the new {@code ConnectableStreamable} instance
     */
    public static <T> ConnectableStreamable<T> create(Streamable<T> source, long maxAge, TimeUnit unit,
            Scheduler scheduler, boolean eagerTruncate) {
        return create(source, Integer.MAX_VALUE, maxAge, unit, scheduler, eagerTruncate);
    }

    /**
     * Creates a replaying {@link ConnectableStreamable} with a size and time bound buffer.
     * @param <T> the value type
     * @param source the source {@code Streamable} to use
     * @param bufferSize the maximum number of elements to hold
     * @param maxAge the maximum age of entries
     * @param unit the unit of measure of the age amount
     * @param scheduler the target scheduler providing the current time
     * @param eagerTruncate if true, the head reference is refreshed to avoid unwanted item retention
     * @return the new {@code ConnectableStreamable} instance
     */
    public static <T> ConnectableStreamable<T> create(Streamable<T> source, int bufferSize, long maxAge,
            TimeUnit unit, Scheduler scheduler, boolean eagerTruncate) {
        Objects.requireNonNull(unit, "unit is null");
        Objects.requireNonNull(scheduler, "scheduler is null");
        if (maxAge < 0) {
            throw new IllegalArgumentException("maxAge >= 0 required but it was " + maxAge);
        }
        return RxJavaPlugins.onAssembly(new StreamableReplay<>(source,
                () -> new ReplayBuffer<>(bufferSize, maxAge, unit, scheduler, eagerTruncate)));
    }

    /**
     * Applies the given selector to a fresh {@link ConnectableStreamable} for each consumer
     * and connects it for the lifetime of that consumer's streaming, mirroring the
     * per-subscription behavior of {@code FlowableReplay.multicastSelector}.
     * @param <T> the upstream value type
     * @param <R> the output value type
     * @param connectableFactory the factory creating the connectable per consumer
     * @param selector the function receiving the connectable and returning the sequence to stream
     * @return the new {@code Streamable} instance
     */
    public static <T, R> Streamable<R> multicastSelector(
            Supplier<? extends ConnectableStreamable<T>> connectableFactory,
            Function<? super Streamable<T>, ? extends Streamable<R>> selector) {
        return new StreamableReplayMulticast<>(connectableFactory, selector);
    }

    StreamableReplay(Streamable<T> source, Supplier<? extends ReplayBuffer<T>> bufferFactory) {
        this.source = source;
        this.bufferFactory = bufferFactory;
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
                var u = new Connection<T>(this);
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

        final StreamableReplay<T> parent;

        /// Guards this connection and the state of its consumers. A finished consumer drops its
        /// connection reference but keeps this monitor to coordinate its final cleanup.
        final Object monitor = new Object();

        final ReplayBuffer<T> buffer;

        final DisposableStreamerCancellation canceller;

        final AtomicBoolean shouldConnect;

        /// The realized upstream, set once by [#realize()].
        Streamer<T> upstream;

        /// The consumers of this session, guarded by [this].
        final List<ReplayStreamer<T>> consumers;

        /// The consumers with a parked pull, guarded by [this].
        final List<ReplayStreamer<T>> waiters;

        /// A single upstream pull is outstanding, guarded by [this].
        boolean pulling;

        /// The upstream signalled a terminal event, guarded by [this].
        volatile boolean terminated;

        /// The connection was disposed, guarded by [this].
        boolean disposed;

        final Disposable connectionDisposable;

        Connection(StreamableReplay<T> parent) {
            this.parent = parent;
            this.canceller = new CompositeDisposable();
            this.buffer = parent.bufferFactory.get();
            this.buffer.evictionFloor = this::minConsumerPosition;
            this.shouldConnect = new AtomicBoolean();
            this.consumers = new ArrayList<>();
            this.waiters = new ArrayList<>();
            this.connectionDisposable = new ConnectionDisposable(this);
        }

        boolean isDead() {
            return terminated || disposed;
        }

        /// The earliest position any active consumer still reads at; items below it
        /// are safe to evict.
        long minConsumerPosition() {
            long result = Long.MAX_VALUE;
            for (var s : consumers) {
                result = Math.min(result, s.position);
            }
            return result;
        }

        /// Creates the consumer state positioned at the earliest still relevant event
        /// of the buffer and registers it with this connection.
        ReplayStreamer<T> register(StreamerCancellation cancellation) {
            var s = new ReplayStreamer<T>(this, cancellation);
            synchronized (monitor) {
                s.position = buffer.startPosition();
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
                        conn.buffer.error(ex);
                        conn.terminated = true;
                        conn.serveWaiters(completions);
                    }
                } else
                if (v) {
                    try {
                        var item = Objects.requireNonNull(conn.upstream.current(), "The upstream signalled a null value");
                        conn.buffer.next(item);
                        conn.serveWaiters(completions);
                    } catch (Throwable ex) {
                        Exceptions.throwIfFatal(ex);
                        conn.buffer.error(ex);
                        conn.terminated = true;
                        conn.serveWaiters(completions);
                    }
                } else {
                    conn.buffer.complete();
                    conn.terminated = true;
                    conn.serveWaiters(completions);
                }
                conn.schedulePull();
            }
            Connection.run(completions);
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

        /// Serves the parked consumers from the buffer, completing those that now have
        /// an event at their position. The caller must hold this connection's monitor.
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

    static final class ReplayStreamer<T> implements Streamer<T> {

        /// The connection while streaming; null after {@link #finish()}.
        Connection<T> connection;

        /// The monitor of the connection, retained to guard the cleanup after the connection is released.
        final Object monitor;

        /// The cancellation while streaming; null after {@link #finish()}.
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

        ReplayStreamer(Connection<T> connection, StreamerCancellation cancellation) {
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
                if (position < connection.buffer.headSeq) {
                    // items evicted beyond the consumer's reach are skipped
                    position = connection.buffer.headSeq;
                }
                if (connection.buffer.hasTerminalAt(position)) {
                    var terminal = connection.buffer.terminal;
                    return terminal == ReplayBuffer.COMPLETED
                            ? CompletableFuture.completedFuture(Boolean.FALSE)
                            : CompletableFuture.failedStage(ExceptionHelper.unwrap((Throwable)terminal));
                }
                if (position < connection.buffer.nextSeq) {
                    var item = connection.buffer.itemAt(position);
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

        /// Serves this consumer from the buffer if an event became available at its
        /// position. The caller must hold the connection's monitor.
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
            if (connection.buffer.hasTerminalAt(position)) {
                parked = null;
                var terminal = connection.buffer.terminal;
                if (terminal == ReplayBuffer.COMPLETED) {
                    completions.add(() -> cf.complete(Boolean.FALSE));
                } else {
                    completions.add(() -> cf.completeExceptionally(ExceptionHelper.unwrap((Throwable)terminal)));
                }
                return true;
            }
            if (position < connection.buffer.nextSeq) {
                parked = null;
                var item = connection.buffer.itemAt(position);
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
            Disposable hook;
            StreamerCancellation c;
            synchronized (monitor) {
                if (finished) {
                    return FINISHED;
                }
                finished = true;
                parked = null;
                var conn = connection;
                connection = null;
                current = null;
                conn.consumers.remove(this);
                conn.waiters.remove(this);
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

    /// Records the upstream events with global sequence numbers and evicts them
    /// according to the size and age limits. All state is guarded by the owning
    /// connection's monitor and only touched while it is held.
    static final class ReplayBuffer<T> {

        /// Marker of the completion terminal event.
        static final Object COMPLETED = new Object();

        /// The maximum number of item events retained, [Integer#MAX_VALUE] for unbounded.
        final int limit;

        /// The maximum age of retained item events, 0 for no time bound.
        final long maxAge;

        /// The time unit of [maxAge].
        final TimeUnit unit;

        /// The scheduler providing the current time, null for no time bound.
        final Scheduler scheduler;

        /// Set for API parity with {@code FlowableReplay}: with {@code eagerTruncate == false}
        /// the last evicted item is retained via the head reference until the next eviction
        /// refreshes it, with {@code eagerTruncate == true} it is released right away.
        final boolean eagerTruncate;

        /// The floor below which items no active consumer still needs, provided by the connection.
        LongSupplier evictionFloor;

        /// The retained item events in sequence order.
        final ArrayDeque<Object> items;

        /// The timestamps of [items] in the same order, only used when [scheduler] != null.
        final ArrayDeque<Long> timestamps;

        /// The global sequence number of the first retained item.
        long headSeq;

        /// The global sequence number the next appended event will get.
        long nextSeq;

        /// The terminal event: [COMPLETED] or the error {@code Throwable}, null until the
        /// upstream terminated. Terminals are never evicted.
        Object terminal;

        /// The global sequence number of the terminal event.
        long terminalSeq;

        /// Cached walk position over [items], reset by any structural change.
        Iterator<Object> walkIterator;

        /// The sequence number [walkIterator] is positioned at.
        long walkSeq;

        /// The head-reference retention mirror, see [eagerTruncate].
        Object retainedHead;

        ReplayBuffer(int limit, long maxAge, TimeUnit unit, Scheduler scheduler, boolean eagerTruncate) {
            this.limit = limit;
            this.maxAge = maxAge;
            this.unit = unit;
            this.scheduler = scheduler;
            this.eagerTruncate = eagerTruncate;
            this.items = new ArrayDeque<>();
            this.timestamps = scheduler != null ? new ArrayDeque<>() : null;
            this.evictionFloor = () -> Long.MAX_VALUE;
        }

        /// The position a new consumer starts reading at: the earliest retained item that
        /// is still within the size and age windows.
        long startPosition() {
            var pos = headSeq;
            if (scheduler != null) {
                var timeLimit = scheduler.now(unit) - maxAge;
                for (var stamp : timestamps) {
                    if (stamp <= timeLimit) {
                        pos++;
                    } else {
                        break;
                    }
                }
            }
            // the terminal event does not occupy a slot of the item windows
            var itemEnd = terminal != null ? terminalSeq : nextSeq;
            if (itemEnd - pos > limit) {
                pos = itemEnd - limit;
            }
            return pos;
        }

        boolean hasTerminalAt(long seq) {
            return terminal != null && seq >= terminalSeq;
        }

        @SuppressWarnings("unchecked")
        T itemAt(long seq) {
            if (walkIterator == null || walkSeq > seq) {
                walkIterator = items.iterator();
                walkSeq = headSeq;
            }
            while (walkSeq < seq) {
                walkIterator.next();
                walkSeq++;
            }
            var result = walkIterator.next();
            walkSeq++;
            return (T)result;
        }

        void next(T value) {
            items.addLast(value);
            if (timestamps != null) {
                timestamps.addLast(scheduler.now(unit));
            }
            nextSeq++;
            evict();
        }

        void error(Throwable e) {
            terminal = e;
            terminalSeq = nextSeq++;
        }

        void complete() {
            terminal = COMPLETED;
            terminalSeq = nextSeq++;
        }

        /// Evicts items that fell out of both the size window and the reach of every
        /// active consumer; a lagging consumer never loses items it has not consumed yet.
        void evict() {
            walkIterator = null;
            var floor = evictionFloor.getAsLong();
            // the terminal event does not occupy a slot of the item window
            var windowFloor = (terminal != null ? terminalSeq : nextSeq) - limit;
            var evicted = false;
            while (headSeq < floor && headSeq < windowFloor) {
                retainedHead = items.pollFirst();
                if (timestamps != null) {
                    timestamps.pollFirst();
                }
                headSeq++;
                evicted = true;
            }
            if (scheduler != null) {
                var timeLimit = scheduler.now(unit) - maxAge;
                while (headSeq < floor && !timestamps.isEmpty() && timestamps.peekFirst() <= timeLimit) {
                    retainedHead = items.pollFirst();
                    timestamps.pollFirst();
                    headSeq++;
                    evicted = true;
                }
            }
            if (evicted && eagerTruncate) {
                retainedHead = null;
            }
        }
    }

    static final class StreamableReplayMulticast<T, R> implements Streamable<R> {

        final Supplier<? extends ConnectableStreamable<T>> connectableFactory;

        final Function<? super Streamable<T>, ? extends Streamable<R>> selector;

        StreamableReplayMulticast(Supplier<? extends ConnectableStreamable<T>> connectableFactory,
                Function<? super Streamable<T>, ? extends Streamable<R>> selector) {
            this.connectableFactory = connectableFactory;
            this.selector = selector;
        }

        @Override
        public @NonNull Streamer<@NonNull R> stream(@NonNull StreamerCancellation cancellation) {
            var cf = ExceptionHelper.nullCheck(connectableFactory.get(),
                    "The connectableFactory returned a null ConnectableStreamable.");

            Streamable<R> streamable;
            try {
                streamable = ExceptionHelper.nullCheck(selector.apply(cf),
                        "The selector returned a null Streamable.");
            } catch (Throwable ex) {
                Exceptions.throwIfFatal(ex);
                throw ExceptionHelper.wrapOrThrow(ex);
            }

            var resource = cancellation.derive();
            var inner = streamable.stream(resource);

            // the connection lives as long as the consumer's streaming
            cf.connect(d -> {
                if (!resource.add(d)) {
                    d.dispose();
                }
            });

            return new MulticastStreamer<>(inner, resource);
        }
    }

    record MulticastStreamer<R>(Streamer<R> upstream, DisposableStreamerCancellation resource)
    implements Streamer<R> {

        @Override
        public @NonNull CompletionStage<Boolean> next() {
            return upstream.next();
        }

        @Override
        public @NonNull R current() {
            return upstream.current();
        }

        @Override
        public @NonNull CompletionStage<Void> finish() {
            try {
                return upstream.finish();
            } finally {
                resource.dispose();
            }
        }
    }
}
