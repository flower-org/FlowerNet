package com.flower.net.ruler.forms.traffic;

import javafx.application.Platform;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Runs a task on the UI thread after it is requested, at most once per interval. Requests from any thread while a
 * run is pending share that run. A request after a quiet period runs right away; under a stream of requests, runs
 * start an interval apart, so a busy feed costs a few UI updates per second instead of one per event.
 * <p>
 * A run always starts after the request that caused it, so it sees everything that happened before the request.
 */
final class UiThrottle {
    static final Logger LOGGER = LoggerFactory.getLogger(UiThrottle.class);

    /** Interval between UI updates of live traffic views; can be overridden for benchmarking */
    static final String INTERVAL_PROPERTY = "flower.ui.updateIntervalMs";
    static final long DEFAULT_INTERVAL_MILLIS = 100;
    static final long INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(intervalMillis());

    /** Waits out the interval off the UI thread; one daemon thread shared by all throttles */
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "ui-throttle");
        thread.setDaemon(true);
        return thread;
    });

    /** Schedules a runnable after a delay in nanoseconds */
    interface Delayer {
        void schedule(Runnable runnable, long delayNanos);
    }

    private final AtomicBoolean runQueued = new AtomicBoolean();
    /** Start of the last run; written on the UI thread, read by requesting threads */
    private volatile long lastRunNanos;
    private final Runnable task;
    private final Consumer<Runnable> uiExecutor;
    private final Delayer delayer;
    private final LongSupplier clock;
    private final long intervalNanos;

    UiThrottle(Runnable task) {
        this(task, Platform::runLater, (runnable, delayNanos) -> TIMER.schedule(runnable, delayNanos, TimeUnit.NANOSECONDS),
                System::nanoTime, INTERVAL_NANOS);
    }

    UiThrottle(Runnable task, Consumer<Runnable> uiExecutor, Delayer delayer, LongSupplier clock, long intervalNanos) {
        this.task = task;
        this.uiExecutor = uiExecutor;
        this.delayer = delayer;
        this.clock = clock;
        this.intervalNanos = intervalNanos;
        this.lastRunNanos = clock.getAsLong() - intervalNanos;
    }

    /** Thread-safe */
    void request() {
        if (runQueued.compareAndSet(false, true)) {
            long waitNanos = lastRunNanos + intervalNanos - clock.getAsLong();
            if (waitNanos <= 0) {
                uiExecutor.accept(this::run);
            } else {
                delayer.schedule(() -> uiExecutor.accept(this::run), waitNanos);
            }
        }
    }

    /**
     * Cleared before the task runs: a request after this point queues another run, and a request that saw the flag
     * still set came before this point, so this run covers it.
     */
    private void run() {
        lastRunNanos = clock.getAsLong();
        runQueued.set(false);
        task.run();
    }

    static long intervalMillis() {
        String value = System.getProperty(INTERVAL_PROPERTY);
        if (value != null) {
            try {
                long millis = Long.parseLong(value.trim());
                if (millis >= 0) {
                    return millis;
                }
            } catch (NumberFormatException e) {
                // fall through to the warning
            }
            LOGGER.warn("Ignoring {}={}: expected a whole number of milliseconds", INTERVAL_PROPERTY, value);
        }
        return DEFAULT_INTERVAL_MILLIS;
    }
}
