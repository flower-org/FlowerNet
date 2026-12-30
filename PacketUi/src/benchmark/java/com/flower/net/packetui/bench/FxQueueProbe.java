package com.flower.net.packetui.bench;

import javafx.application.Platform;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * Measures how long work posted to the JavaFX thread waits: every {@link #PERIOD_NANOS} it posts a task that notes
 * how long it waited. That wait is what any UI update, a click's response included, would have waited then.
 */
final class FxQueueProbe {
    static final long PERIOD_NANOS = 10_000_000L;

    /**
     * Waits in nanos, in the order the probes were posted; -1 while a probe hasn't run. Room for 65536 probes:
     * about 11 minutes, longer than any scenario with its recovery cap.
     */
    private final long[] waits = new long[1 << 16];
    private final long[] postedAt = new long[waits.length];
    private volatile int posted;
    private volatile boolean running = true;
    private final Thread thread;

    FxQueueProbe() {
        thread = new Thread(this::loop, "bench-fx-probe");
        thread.setDaemon(true);
    }

    void start() {
        thread.start();
    }

    private void loop() {
        long next = System.nanoTime();
        while (running) {
            int index = posted;
            if (index >= waits.length) {
                return;
            }
            long at = System.nanoTime();
            postedAt[index] = at;
            waits[index] = -1;
            posted = index + 1;
            Platform.runLater(() -> waits[index] = System.nanoTime() - at);
            next += PERIOD_NANOS;
            long sleep = next - System.nanoTime();
            if (sleep > 0) {
                LockSupport.parkNanos(sleep);
            } else {
                next = System.nanoTime();
            }
        }
    }

    long arrayBytes() {
        return 2 * (16L + 8L * waits.length);
    }

    void stop() {
        running = false;
    }

    /**
     * Waits for the JavaFX thread to work through everything posted so far, up to {@code capMillis}.
     * @return how long that took in nanos, or -1 if it didn't finish in time
     */
    static long drain(long capMillis) throws InterruptedException {
        long start = System.nanoTime();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(done::countDown);
        return done.await(capMillis, TimeUnit.MILLISECONDS) ? System.nanoTime() - start : -1;
    }

    /**
     * Waits of the probes posted between the two times, in nanos. A probe still waiting counts as having waited
     * until {@code now}, so a stuck queue shows up instead of being left out.
     */
    long[] waitsBetween(long fromNanos, long toNanos, long now) {
        int count = posted;
        long[] result = new long[count];
        int n = 0;
        for (int i = 0; i < count; i++) {
            long at = postedAt[i];
            if (at >= fromNanos && at <= toNanos) {
                long wait = waits[i];
                result[n++] = wait >= 0 ? wait : now - at;
            }
        }
        return java.util.Arrays.copyOf(result, n);
    }
}
