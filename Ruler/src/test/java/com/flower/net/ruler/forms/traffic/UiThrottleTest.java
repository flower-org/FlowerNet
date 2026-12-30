package com.flower.net.ruler.forms.traffic;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UiThrottleTest {
    static final long INTERVAL = TimeUnit.MILLISECONDS.toNanos(100);

    final AtomicLong now = new AtomicLong(1_000_000_000L);
    final List<Runnable> uiTasks = new ArrayList<>();
    final List<Runnable> delayed = new ArrayList<>();
    final List<Long> delays = new ArrayList<>();
    final AtomicInteger runs = new AtomicInteger();

    UiThrottle throttle(Runnable task) {
        return new UiThrottle(task, uiTasks::add, (runnable, delayNanos) -> {
            delayed.add(runnable);
            delays.add(delayNanos);
        }, now::get, INTERVAL);
    }

    void runUiTasks() {
        while (!uiTasks.isEmpty()) {
            uiTasks.remove(0).run();
        }
    }

    @Test
    void firstRequestRunsRightAwayAndPendingRequestsShareOneRun() {
        UiThrottle throttle = throttle(runs::incrementAndGet);
        throttle.request();
        throttle.request();
        throttle.request();
        assertEquals(1, uiTasks.size());
        assertTrue(delayed.isEmpty());
        runUiTasks();
        assertEquals(1, runs.get());
    }

    @Test
    void requestsWithinTheIntervalWaitForItsEnd() {
        UiThrottle throttle = throttle(runs::incrementAndGet);
        throttle.request();
        runUiTasks();

        now.addAndGet(TimeUnit.MILLISECONDS.toNanos(30));
        throttle.request();
        throttle.request();
        assertTrue(uiTasks.isEmpty());
        assertEquals(List.of(TimeUnit.MILLISECONDS.toNanos(70)), delays);

        now.addAndGet(TimeUnit.MILLISECONDS.toNanos(70));
        delayed.remove(0).run();
        runUiTasks();
        assertEquals(2, runs.get());

        // A full interval later: no wait
        now.addAndGet(INTERVAL);
        throttle.request();
        assertEquals(1, uiTasks.size());
        assertEquals(1, delays.size());
    }

    /** A request made while the task runs may come after the task read its state, so it gets a run of its own */
    @Test
    void requestDuringARunGetsAnotherRun() {
        UiThrottle[] holder = new UiThrottle[1];
        holder[0] = throttle(() -> {
            if (runs.incrementAndGet() == 1) {
                holder[0].request();
            }
        });
        holder[0].request();
        runUiTasks();
        assertEquals(1, runs.get());
        assertEquals(1, delayed.size());

        now.addAndGet(INTERVAL);
        delayed.remove(0).run();
        runUiTasks();
        assertEquals(2, runs.get());
    }
}
