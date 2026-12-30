package com.flower.net.ruler.forms.traffic;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

/**
 * Hands items from any thread to the UI thread in batches, in the order they were added. Drains are paced by a
 * UiThrottle: at most one is queued at a time, and under steady traffic they run an interval apart. Nothing is
 * dropped: every item reaches the consumer exactly once.
 */
final class UiBatcher<T> {
    /** Bounds the work of one UI task; anything left over goes to the next one */
    static final int MAX_BATCH = 65_536;

    private final ConcurrentLinkedQueue<T> queue = new ConcurrentLinkedQueue<>();
    private final Consumer<List<T>> consumer;
    private final UiThrottle throttle;

    /** @param consumer called on the UI thread with a non-empty batch */
    UiBatcher(Consumer<List<T>> consumer) {
        this.consumer = consumer;
        this.throttle = new UiThrottle(this::drain);
    }

    UiBatcher(Consumer<List<T>> consumer, UiThrottle.Delayer delayer, Consumer<Runnable> uiExecutor,
              java.util.function.LongSupplier clock, long intervalNanos) {
        this.consumer = consumer;
        this.throttle = new UiThrottle(this::drain, uiExecutor, delayer, clock, intervalNanos);
    }

    /** Thread-safe */
    void add(T item) {
        queue.add(item);
        throttle.request();
    }

    /** UI thread, from the throttle, which clears its queued flag first: an item added during the drain gets another run */
    private void drain() {
        List<T> batch = new ArrayList<>();
        T item;
        while (batch.size() < MAX_BATCH && (item = queue.poll()) != null) {
            batch.add(item);
        }
        try {
            if (!batch.isEmpty()) {
                consumer.accept(batch);
            }
        } finally {
            if (!queue.isEmpty()) {
                throttle.request();
            }
        }
    }
}
