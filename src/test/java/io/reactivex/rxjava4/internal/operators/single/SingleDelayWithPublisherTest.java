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

package io.reactivex.rxjava4.internal.operators.single;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.Serial;
import java.util.concurrent.Flow.Publisher;
import java.util.concurrent.Flow.Subscriber;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import io.reactivex.rxjava4.core.*;
import io.reactivex.rxjava4.disposables.Disposable;
import io.reactivex.rxjava4.observers.TestObserver;

public class SingleDelayWithPublisherTest extends RxJavaTest {

    @Test
    public void disposeDuringTheIndicatorCompletionDoesNotSubscribeTheSource() {
        AtomicBoolean sourceSubscribed = new AtomicBoolean();

        Publisher<Integer> indicator = s -> s.onSubscribe(new CancelSignalsComplete(s));

        SingleSource<Integer> source = o -> {
            sourceSubscribed.set(true);
            o.onSubscribe(Disposable.empty());
            o.onSuccess(1);
        };

        TestObserver<Integer> to = Single.unsafeCreate(source)
            .delaySubscription(indicator)
            .test();

        to.dispose();

        assertFalse(sourceSubscribed.get(), "The source should not have been subscribed");
        to.assertEmpty();
    }

    static final class CancelSignalsComplete extends AtomicLong implements java.util.concurrent.Flow.Subscription {

        @Serial
        private static final long serialVersionUID = 1L;

        final Subscriber<?> downstream;

        CancelSignalsComplete(Subscriber<?> downstream) {
            this.downstream = downstream;
        }

        @Override
        public void request(long n) {
            // no-op
        }

        @Override
        @SuppressWarnings("unchecked")
        public void cancel() {
            if (compareAndSet(0L, 1L)) {
                ((Subscriber<Object>)downstream).onComplete();
            }
        }
    }
}
