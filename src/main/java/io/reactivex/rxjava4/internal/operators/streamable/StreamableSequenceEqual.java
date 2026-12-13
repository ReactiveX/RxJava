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

import java.io.Serial;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.DisposableStreamerCancellation;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.BiPredicate;
import io.reactivex.rxjava4.internal.disposables.DisposableOnly;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Compares the items of two {@code Streamable} sequences pairwise and signals {@code true} as
 * the success value of a {@code Single} when the sequences are the same, {@code false}
 * otherwise; a failing source or comparer fails the {@code Single}.
 * <p>
 * This is the pull-model counterpart of {@code FlowableSequenceEqual}: the two sources are
 * pulled in lockstep, one item from each source per comparison. A comparison needs one item
 * from each source at hand, so no items are buffered beyond the pair being compared: a
 * differing pair or one source completing while the other still has an item decides
 * {@code false}, both sources completing at the same time decides {@code true}. A pull of a
 * source resolves to an item, a completion or a failure, and the pair is looked at as soon
 * as both pulls resolved: a failure is relayed as is, and the sources are not pulled past
 * the pair that decided the outcome.
 * <p>
 * Once the outcome is decided, both sources are finished; a source whose pull is still
 * outstanding is cancelled first and finished when that pull settles. A failing
 * {@code finish()} replaces the outcome with that error or is added as suppressed exception
 * to an error. After a disposal nothing is signalled and the sources are finished the same way.
 * @param <T> the element type of the sequences being compared
 */
public final class StreamableSequenceEqual<T>
extends Single<Boolean> {

    final Streamable<? extends T> source1;

    final Streamable<? extends T> source2;

    final BiPredicate<? super T, ? super T> comparer;

    public StreamableSequenceEqual(
            Streamable<? extends T> source1,
            Streamable<? extends T> source2,
            BiPredicate<? super T, ? super T> comparer) {
        this.source1 = source1;
        this.source2 = source2;
        this.comparer = comparer;
    }

    @Override
    protected void subscribeActual(@NonNull SingleObserver<? super @NonNull Boolean> observer) {
        var cancellation = new CompositeDisposable();
        var drainer = new EqualStreamer<>(observer, comparer, cancellation);
        observer.onSubscribe(drainer);
        drainer.start(source1, source2);
    }

    static final class EqualStreamer<T>
    extends AtomicInteger
    implements DisposableOnly {

        @Serial
        private static final long serialVersionUID = 4572669132205964719L;

        final SingleObserver<? super Boolean> downstream;

        final BiPredicate<? super T, ? super T> comparer;

        final CompositeDisposable cancellation;

        final EqualSource<T> first = new EqualSource<>(this);

        final EqualSource<T> second = new EqualSource<>(this);

        final AtomicBoolean cancelled = new AtomicBoolean();

        /// The failure to relay; {@code null} when the outcome is a success value.
        Throwable failure;

        /// The decided success value, used when [#failure] is {@code null}.
        boolean value;

        /// The outcome has been decided.
        volatile boolean done;

        /// The terminal event was delivered to the downstream.
        boolean delivered;

        EqualStreamer(
                SingleObserver<? super Boolean> downstream,
                BiPredicate<? super T, ? super T> comparer,
                CompositeDisposable cancellation) {
            this.downstream = downstream;
            this.comparer = comparer;
            this.cancellation = cancellation;
        }

        void start(Streamable<? extends T> source1, Streamable<? extends T> source2) {
            first.stream(source1);
            second.stream(source2);
            drain();
        }

        @Override
        public void dispose() {
            if (cancelled.compareAndSet(false, true)) {
                cancellation.dispose();
                drain();
            }
        }

        // ----------------------------------------------------------------------------------
        // comparison loop, serialized by this AtomicInteger
        // ----------------------------------------------------------------------------------

        void drain() {
            if (getAndIncrement() != 0) {
                return;
            }

            var missed = 1;
            for (;;) {
                // Absorb the pull outcomes (ignored once the outcome is decided or the
                // downstream disposed; the pending pull still counts as settled)
                absorb(first);
                absorb(second);

                if (done || cancelled.get()) {
                    if (terminate()) {
                        return;
                    }
                } else {
                    decide();

                    // a decided outcome goes to the termination pass right away: no
                    // callback may be left that could trigger it
                    if (done) {
                        continue;
                    }

                    // Pull the sources that have neither an item at hand nor completed
                    if (!first.pending && !first.hasItem && !first.completed) {
                        pull(first);
                    }
                    if (!second.pending && !second.hasItem && !second.completed) {
                        pull(second);
                    }
                }

                missed = addAndGet(-missed);
                if (missed == 0) {
                    break;
                }
            }
        }

        void absorb(EqualSource<T> source) {
            var outcome = source.outcome;
            var error = source.outcomeFailure;
            if (outcome == null && error == null) {
                return;
            }
            source.outcome = null;
            source.outcomeFailure = null;
            source.pending = false;
            if (done || cancelled.get()) {
                return;
            }
            if (error != null) {
                source.failure = ExceptionHelper.unwrap(error);
            } else
            if (outcome) {
                try {
                    source.item = Objects.requireNonNull(source.streamer.current(), "The upstream signalled a null value");
                    source.hasItem = true;
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    source.failure = ex;
                }
            } else {
                source.completed = true;
            }
        }

        /// A failure at hand is relayed; it is checked before the pair is looked at.
        void decide() {
            if (first.failure != null || second.failure != null) {
                failure = ExceptionHelper.unwrapAndCombine(first.failure, second.failure);
                done = true;
                return;
            }

            if (first.pending || second.pending) {
                return;
            }

            if (first.hasItem && second.hasItem) {
                T a = first.item;
                T b = second.item;
                first.item = null;
                first.hasItem = false;
                second.item = null;
                second.hasItem = false;
                boolean equal;
                try {
                    equal = comparer.test(a, b);
                } catch (Throwable ex) {
                    Exceptions.throwIfFatal(ex);
                    failure = ex;
                    done = true;
                    return;
                }
                if (!equal) {
                    value = false;
                    done = true;
                }
            } else
            if (first.completed && second.completed) {
                value = true;
                done = true;
            } else
            if ((first.completed && second.hasItem) || (second.completed && first.hasItem)) {
                value = false;
                done = true;
            }
        }

        /// The stage is consumed directly; a cancelled {@code next()} must arrive here as a cancellation,
        /// the same signal {@link StreamableHelper#whenComplete} hands over for a cancelled stage.
        void pull(EqualSource<T> source) {
            source.pending = true;
            source.streamer.next().whenComplete((v, e) -> onPull(source, v, e));
        }

        void onPull(EqualSource<T> source, Boolean outcome, Throwable error) {
            source.outcome = outcome;
            source.outcomeFailure = error;
            drain();
        }

        // ----------------------------------------------------------------------------------
        // termination: both sources are finished, then the outcome is delivered
        // ----------------------------------------------------------------------------------

        /// Returns true when the terminal event was delivered and no work remains.
        boolean terminate() {
            settle(first);
            settle(second);

            if (!first.finished || !second.finished) {
                return false;
            }

            if (!delivered) {
                delivered = true;
                if (!cancelled.get()) {
                    var error = ExceptionHelper.unwrapAndCombine(first.finishFailure, second.finishFailure);
                    error = ExceptionHelper.unwrapAndCombine(failure, error);
                    if (error != null) {
                        downstream.onError(error);
                    } else {
                        downstream.onSuccess(value);
                    }
                }
            }
            return true;
        }

        /// Cancels the pending pull of the source, or finishes the source once no pull is
        /// outstanding. A source that was not streamed yet is left to the start sequence,
        /// which streams it and then comes back here.
        void settle(EqualSource<T> source) {
            if (source.streamer == null || source.finished) {
                return;
            }
            if (source.pending) {
                source.cancellation.dispose();
            } else
            if (!source.finishing) {
                finish(source);
            }
        }

        void finish(EqualSource<T> source) {
            source.finishing = true;
            source.streamer.finish().whenComplete((_, e) -> onFinish(source, e));
        }

        void onFinish(EqualSource<T> source, Throwable error) {
            source.finishFailure = StreamableHelper.isCancellation(error) ? null : ExceptionHelper.unwrap(error);
            source.finished = true;
            drain();
        }
    }

    /// The state of one compared source.
    static final class EqualSource<T> {

        final EqualStreamer<T> parent;

        Streamer<? extends T> streamer;

        DisposableStreamerCancellation cancellation;

        /// A pull is outstanding.
        boolean pending;

        /// The outcome of the outstanding pull that has not been absorbed yet.
        Boolean outcome;

        Throwable outcomeFailure;

        /// An item is at hand, waiting to be compared.
        boolean hasItem;

        T item;

        /// The source completed.
        boolean completed;

        /// The source failed.
        Throwable failure;

        /// The source's [Streamer#finish()] has been initiated.
        boolean finishing;

        /// The finish stage settled.
        boolean finished;

        /// The failure of the finish stage; {@code null} if it completed normally.
        Throwable finishFailure;

        EqualSource(EqualStreamer<T> parent) {
            this.parent = parent;
        }

        void stream(Streamable<? extends T> source) {
            cancellation = parent.cancellation.derive();
            streamer = source.stream(cancellation);
        }
    }
}
