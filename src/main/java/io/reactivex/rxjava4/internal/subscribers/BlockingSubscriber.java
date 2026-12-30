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

package io.reactivex.rxjava4.internal.subscribers;

import java.io.Serial;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicReference;

import static java.util.concurrent.Flow.*;

import io.reactivex.rxjava4.core.FlowableSubscriber;
import io.reactivex.rxjava4.internal.subscriptions.SubscriptionHelper;
import io.reactivex.rxjava4.internal.util.NotificationLite;
import io.reactivex.rxjava4.plugins.RxJavaPlugins;

public final class BlockingSubscriber<T> extends AtomicReference<Subscription> implements FlowableSubscriber<T>, Subscription {

    @Serial
    private static final long serialVersionUID = -4875965440900746268L;

    public static final Object TERMINATED = new Object();

    final Queue<Object> queue;

    final long initialRequest;

    public BlockingSubscriber(Queue<Object> queue) {
        this(queue, 0L);
    }

    public BlockingSubscriber(Queue<Object> queue, long initialRequest) {
        this.queue = queue;
        this.initialRequest = initialRequest;
    }

    @Override
    public void onSubscribe(Subscription s) {
        if (SubscriptionHelper.setOnce(this, s)) {
            queue.offer(NotificationLite.subscription(this));
            if (initialRequest != 0L) {
                s.request(initialRequest);
            }
        }
    }

    @Override
    public void onNext(T t) {
        queue.offer(NotificationLite.next(t));
    }

    @Override
    public void onError(Throwable t) {
        Object n = NotificationLite.error(t);
        if (queue.offer(n) && isCancelled() && queue.remove(n)) {
            // the blocking consumer already gave up on the queue: this failure
            // will never be delivered to it, report it once
            RxJavaPlugins.onError(t);
        }
    }

    @Override
    public void onComplete() {
        queue.offer(NotificationLite.complete());
    }

    @Override
    public void request(long n) {
        get().request(n);
    }

    @Override
    public void cancel() {
        if (SubscriptionHelper.cancel(this)) {
            // the consumer gave up: sweep the failures parked in the queue so
            // they are not silently lost
            Object o;
            while ((o = queue.poll()) != null) {
                if (NotificationLite.isError(o)) {
                    RxJavaPlugins.onError(NotificationLite.getError(o));
                }
            }
            queue.offer(TERMINATED);
        }
    }

    public boolean isCancelled() {
        return get() == SubscriptionHelper.CANCELLED;
    }
}
