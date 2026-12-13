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

import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import io.reactivex.rxjava4.annotations.NonNull;
import io.reactivex.rxjava4.core.Streamable;
import io.reactivex.rxjava4.core.Streamer;
import io.reactivex.rxjava4.disposables.CompositeDisposable;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.exceptions.Exceptions;
import io.reactivex.rxjava4.functions.Consumer;
import io.reactivex.rxjava4.internal.util.ExceptionHelper;

/**
 * Converts a {@link Streamable} into an {@link Iterable} whose {@link Iterator} pulls the source
 * one item per {@code hasNext()} call on the calling thread, the pull-model counterpart of
 * {@code BlockingFlowableIterable}.
 * @param <T> the element type of the source
 */
public final class StreamableBlockingIterable<T> implements Iterable<T> {

    final Streamable<T> source;

    public StreamableBlockingIterable(Streamable<T> source) {
        this.source = source;
    }

    @Override
    public Iterator<T> iterator() {
        return new BlockingIterator<>(source);
    }

    /**
     * Consumes the source on the current thread and relays each item to {@code onNext} until the
     * sequence terminates, over the blocking iterator of the source.
     * <p>
     * An upstream error is rethrown to the caller. A crash from the {@code onNext} callback cancels
     * the pull and is rethrown to the caller as well, with a failure of the streamer's finish
     * attached as suppressed when present.
     * @param <T> the element type of the source
     * @param source the source {@code Streamable} to consume
     * @param onNext the callback invoked with each non-null item until the sequence terminates
     * @throws RuntimeException if the source or the callback signals an unchecked exception
     * @throws CompletionException if the source signals a checked exception
     */
    public static <T> void blockingForEach(Streamable<T> source, Consumer<? super T> onNext) {
        var iterator = new BlockingIterator<>(source);
        while (iterator.hasNext()) {
            try {
                onNext.accept(iterator.next());
            } catch (Throwable crash) {
                Exceptions.throwIfFatal(crash);
                var finishCrash = iterator.cancel();
                throw ExceptionHelper.wrapOrThrow(ExceptionHelper.unwrapAndCombine(crash, finishCrash));
            }
        }
    }

    /**
     * Pulls the upstream one item per {@link #hasNext()} call and finishes the streamer when the
     * iteration ends, by exhaustion, a failure or a {@link #dispose()} call.
     * <p>
     * The {@link Streamer} methods must be invoked sequentially and non-overlappingly, therefore the
     * iterator methods are not thread-safe. A {@link #dispose()} call may come from any thread: it
     * disposes the cancellation container handed into the source, which unblocks a pending pull,
     * and the streamer is finished by {@code dispose()} itself when no iterator method is using it,
     * or by that iterator method when it returns.
     */
    static final class BlockingIterator<T> implements Iterator<T>, Disposable {

        final Streamable<T> source;

        final Streamer<T> upstream;

        final CompositeDisposable canceller;

        /** Set while an iterator method or a {@link #finishIfIdle()} call may be using the upstream. */
        final AtomicBoolean accessing = new AtomicBoolean();

        /** Indicates an item was pulled and is available to {@link #next()}. */
        boolean hasItem;

        /** Indicates the iteration ended and the streamer's finish was awaited. */
        boolean done;

        /** The failure that ended the iteration, rethrown by every subsequent iterator call. */
        Throwable error;

        BlockingIterator(Streamable<T> source) {
            this.source = source;
            this.canceller = new CompositeDisposable();
            this.upstream = source.stream(canceller);
        }

        @Override
        public boolean hasNext() {
            if (!accessing.compareAndSet(false, true)) {
                // a dispose() call on another thread is finishing the streamer
                return false;
            }
            try {
                return hasNext0();
            } finally {
                release();
            }
        }

        @Override
        public T next() {
            if (!accessing.compareAndSet(false, true)) {
                throw new NoSuchElementException();
            }
            try {
                if (!hasNext0()) {
                    throw new NoSuchElementException();
                }
                hasItem = false;
                try {
                    return Objects.requireNonNull(upstream.current(),
                            "The upstream Streamable " + source.getClass() + " produced a null element!");
                } catch (Throwable crash) {
                    Exceptions.throwIfFatal(crash);
                    error = ExceptionHelper.unwrapAndCombine(crash, finish());
                    throw ExceptionHelper.wrapOrThrow(error);
                }
            } finally {
                release();
            }
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException("remove");
        }

        boolean hasNext0() {
            if (done) {
                if (error != null) {
                    throw ExceptionHelper.wrapOrThrow(error);
                }
                return false;
            }
            if (hasItem) {
                return true;
            }
            try {
                hasItem = upstream.awaitNext();
            } catch (Throwable crash) {
                Exceptions.throwIfFatal(crash);
                hasItem = false;
                if (canceller.isDisposed()) {
                    // cancelled while the pull was waiting: the failure only unblocked the pull
                    return terminate();
                }
                error = ExceptionHelper.unwrapAndCombine(crash, finish());
                throw ExceptionHelper.wrapOrThrow(error);
            }
            if (!hasItem || canceller.isDisposed()) {
                // the sequence ended or the pull was cancelled while waiting
                return terminate();
            }
            return true;
        }

        /**
         * Ends the iteration, awaits the streamer's finish and reports the end of the iteration,
         * or rethrows a finish failure.
         * @return always {@code false}
         */
        boolean terminate() {
            error = finish();
            if (error != null) {
                throw ExceptionHelper.wrapOrThrow(error);
            }
            return false;
        }

        /**
         * Ends the iteration if not ended yet and awaits the streamer's finish at most once.
         * @return the finish failure, if any
         */
        Throwable finish() {
            if (!done) {
                done = true;
                hasItem = false;
                try {
                    upstream.awaitFinish();
                } catch (Throwable crash) {
                    Exceptions.throwIfFatal(crash);
                    return ExceptionHelper.unwrap(crash);
                }
            }
            return null;
        }

        /**
         * Releases the streamer at the end of an iterator method. A {@link #cancel()} call may have
         * arrived right before the release and found the streamer in use, which defers the finish
         * to this point.
         */
        void release() {
            accessing.set(false);
            if (canceller.isDisposed()) {
                finishIfIdle();
            }
        }

        /**
         * Finishes the streamer unless an iterator method is currently using it, in which case that
         * method finishes the streamer when it returns.
         * @return the finish failure, if any
         */
        Throwable finishIfIdle() {
            if (accessing.compareAndSet(false, true)) {
                try {
                    var finishCrash = finish();
                    if (finishCrash != null && error == null) {
                        error = finishCrash;
                    }
                    return finishCrash;
                } finally {
                    accessing.set(false);
                }
            }
            return null;
        }

        /**
         * Cancels the pull and ends the iteration, see {@link #finishIfIdle()}.
         * @return the finish failure, if any
         */
        Throwable cancel() {
            canceller.dispose();
            return finishIfIdle();
        }

        @Override
        public void dispose() {
            var finishCrash = cancel();
            if (finishCrash != null) {
                throw ExceptionHelper.wrapOrThrow(finishCrash);
            }
        }

        @Override
        public boolean isDisposed() {
            return canceller.isDisposed();
        }
    }
}
