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

package io.reactivex.rxjava4.core;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

import io.reactivex.rxjava4.annotations.*;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.internal.functions.Functions;
import io.reactivex.rxjava4.internal.operators.streamable.StreamableAutoConnect;
import io.reactivex.rxjava4.internal.operators.streamable.StreamableRefCount;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

/// A {@code Streamable} that does not start streaming the underlying sequence until its
/// [ConnectableStreamable#connect()] method is called, sharing a single streaming of the
/// underlying sequence with all its consumers.
///
/// Consumers realized before the connection is established park their pulls until
/// [connect][ConnectableStreamable#connect()] is called, and consumers realized afterwards
/// receive the events already recorded by the active connection, subject to the buffering
/// policy of the implementing operator.
///
/// The pull model changes where the downstream demand goes: a consumer pull is served from
/// the connection's buffer when possible, otherwise a single shared upstream pull is issued
/// whose result is recorded once and delivered to every waiting consumer (multicast).
///
/// @param <T> the element type of the sequence.
/// @since 4.0.0
public interface ConnectableStreamable<@NonNull T> extends Streamable<T> {

    // oooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooo
    // API
    // oooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooooo

    /**
     * Instructs the {@code ConnectableStreamable} to begin streaming the items from its underlying
     * {@link Streamable} to its consumers.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>The behavior is determined by the implementor of this interface.</dd>
     * </dl>
     *
     * @param connection
     *          the action that receives the connection resource before the streaming of the source happens
     *          allowing the caller to synchronously disconnect a synchronous source
     * @throws NullPointerException if {@code connection} is {@code null}
     * @see <a href="http://reactivex.io/documentation/operators/connect.html">ReactiveX documentation: Connect</a>
     */
    void connect(@NonNull Consumer<? super Disposable> connection);

    /**
     * Resets this {@code ConnectableStreamable} into its fresh state if it has terminated.
     * <p>
     * Calling this method on a fresh or active {@code ConnectableStreamable} has no effect.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>The behavior is determined by the implementor of this interface.</dd>
     * </dl>
     */
    void reset();

    /**
     * Instructs the {@code ConnectableStreamable} to begin streaming the items from its underlying
     * {@link Streamable} to its consumers.
     * <p>
     * To disconnect from a synchronous source, use the {@link #connect(Consumer)} method.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>The behavior is determined by the implementor of this interface.</dd>
     * </dl>
     *
     * @return the connection resource representing the connection
     * @see <a href="http://reactivex.io/documentation/operators/connect.html">ReactiveX documentation: Connect</a>
     */
    @NonNull
    default Disposable connect() {
        var resource = new AtomicReference<Disposable>();
        connect(resource::set);
        return resource.get();
    }

    /**
     * Returns a {@link Streamable} that stays connected to this {@code ConnectableStreamable} as long as there
     * is at least one active consumption of it.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>This {@code refCount} overload does not operate on any particular {@link io.reactivex.rxjava4.schedulers.Scheduler}.</dd>
     * </dl>
     * @return the new {@code Streamable} instance
     * @see <a href="http://reactivex.io/documentation/operators/refcount.html">ReactiveX documentation: RefCount</a>
     * @see #autoConnect()
     */
    @NonNull
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    default Streamable<T> refCount() {
        return RxJavaPlugins.onAssembly(new StreamableRefCount<>(this));
    }

    /**
     * Returns a {@link Streamable} that automatically connects (at most once) to this {@code ConnectableStreamable}
     * when the first consumer realizes it.
     * <p>
     * The connection happens after the first realization and happens at most once
     * during the lifetime of the returned {@code Streamable}. If this {@code ConnectableStreamable}
     * terminates, the connection is never renewed, no matter how consumers come
     * and go. Use {@link #refCount()} to renew a connection or dispose an active
     * connection when all consumers have finished their consumption.
     * <p>
     * This overload does not allow disconnecting the connection established via
     * {@link #connect(Consumer)}. Use the {@link #autoConnect(int, Consumer)} overload
     * to gain access to the {@link Disposable} representing the only connection.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>{@code autoConnect} does not operate by default on a particular {@link io.reactivex.rxjava4.schedulers.Scheduler}.</dd>
     * </dl>
     *
     * @return a new {@code Streamable} instance that automatically connects to this {@code ConnectableStreamable}
     *         when the first consumer realizes it
     * @see #refCount()
     * @see #autoConnect(int, Consumer)
     */
    @NonNull
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    default Streamable<T> autoConnect() {
        return autoConnect(1);
    }

    /**
     * Returns a {@link Streamable} that automatically connects (at most once) to this {@code ConnectableStreamable}
     * when the specified number of consumers realize it.
     * <p>
     * The connection happens after the given number of realizations and happens at most once
     * during the lifetime of the returned {@code Streamable}. If this {@code ConnectableStreamable}
     * terminates, the connection is never renewed, no matter how consumers come
     * and go. Use {@link #refCount()} to renew a connection or dispose an active
     * connection when all consumers have finished their consumption.
     * <p>
     * This overload does not allow disconnecting the connection established via
     * {@link #connect(Consumer)}. Use the {@link #autoConnect(int, Consumer)} overload
     * to gain access to the {@link Disposable} representing the only connection.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>{@code autoConnect} does not operate by default on a particular {@link io.reactivex.rxjava4.schedulers.Scheduler}.</dd>
     * </dl>
     *
     * @param numberOfSubscribers the number of consumers to await before calling connect
     *                            on the {@code ConnectableStreamable}. A non-positive value indicates
     *                            an immediate connection.
     * @return a new {@code Streamable} instance that automatically connects to this {@code ConnectableStreamable}
     *         when the specified number of consumers realize it
     * @see #refCount()
     * @see #autoConnect(int, Consumer)
     */
    @NonNull
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    default Streamable<T> autoConnect(int numberOfSubscribers) {
        return autoConnect(numberOfSubscribers, Functions.emptyConsumer());
    }

    /**
     * Returns a {@link Streamable} that automatically connects (at most once) to this {@code ConnectableStreamable}
     * when the specified number of consumers realize it and calls the
     * specified callback with the {@link Disposable} associated with the established connection.
     * <p>
     * The connection happens after the given number of realizations and happens at most once
     * during the lifetime of the returned {@code Streamable}. If this {@code ConnectableStreamable}
     * terminates, the connection is never renewed, no matter how consumers come
     * and go. Use {@link #refCount()} to renew a connection or dispose an active
     * connection when all consumers have finished their consumption.
     * <dl>
     *  <dt><b>Scheduler:</b></dt>
     *  <dd>{@code autoConnect} does not operate by default on a particular {@link io.reactivex.rxjava4.schedulers.Scheduler}.</dd>
     * </dl>
     *
     * @param numberOfSubscribers the number of consumers to await before calling connect
     *                            on the {@code ConnectableStreamable}. A non-positive value indicates
     *                            an immediate connection.
     * @param connection the callback {@link Consumer} that will receive the {@code Disposable} representing the
     *                   established connection
     * @return a new {@code Streamable} instance that automatically connects to this {@code ConnectableStreamable}
     *         when the specified number of consumers realize it and calls the
     *         specified callback with the {@code Disposable} associated with the established connection
     * @throws NullPointerException if {@code connection} is {@code null}
     */
    @NonNull
    @CheckReturnValue
    @SchedulerSupport(SchedulerSupport.NONE)
    default Streamable<T> autoConnect(int numberOfSubscribers, @NonNull Consumer<? super Disposable> connection) {
        Objects.requireNonNull(connection, "connection is null");
        if (numberOfSubscribers <= 0) {
            connect(connection);
            return RxJavaPlugins.onAssembly(this);
        }
        return RxJavaPlugins.onAssembly(new StreamableAutoConnect<>(this, numberOfSubscribers, connection));
    }
}
