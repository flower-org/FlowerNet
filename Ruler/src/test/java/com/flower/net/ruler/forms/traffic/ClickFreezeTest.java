package com.flower.net.ruler.forms.traffic;

import com.flower.net.config.access.Access;
import com.flower.net.conntrack.TrafficDirection;
import javafx.collections.FXCollections;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

import static com.flower.net.ruler.forms.traffic.CaptureStatsBatchTest.describe;
import static com.flower.net.ruler.forms.traffic.CaptureStatsBatchTest.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClickFreezeTest {
    static final long MS = TimeUnit.MILLISECONDS.toNanos(1);
    static final long PERIOD = ClickFreeze.FREEZE_MILLIS * MS;

    /** A fake clock and a timer queue, run by advancing the clock: both on the test thread, as on the UI thread */
    static final class FakeTime implements ClickFreeze.Scheduler {
        record Timer(long due, Runnable task) {}

        long now = 1_000 * MS;
        final List<Timer> timers = new ArrayList<>();
        int maxPending;

        @Override
        public void schedule(Runnable task, long delayNanos) {
            timers.add(new Timer(now + delayNanos, task));
            maxPending = Math.max(maxPending, timers.size());
        }

        void advance(long nanos) {
            long target = now + nanos;
            while (true) {
                Timer next = timers.stream().filter(timer -> timer.due() <= target)
                        .min((x, y) -> Long.compare(x.due(), y.due())).orElse(null);
                if (next == null) {
                    break;
                }
                timers.remove(next);
                now = next.due();
                next.task().run();
            }
            now = target;
        }
    }

    final FakeTime time = new FakeTime();
    int freezes;
    int resumes;
    final ClickFreeze freeze = new ClickFreeze(() -> freezes++, () -> resumes++, time, () -> time.now, PERIOD);

    @Test
    void theDurationIsOneSecond() {
        assertEquals(1_000, ClickFreeze.FREEZE_MILLIS);
    }

    @Test
    void aPressFreezesAtOnceAndResumesAfterTheFullPeriod() {
        freeze.press();
        assertTrue(freeze.isFrozen());
        assertEquals(1, freezes);

        time.advance(PERIOD - 1);
        assertTrue(freeze.isFrozen());
        assertEquals(0, resumes);
        time.advance(1);
        assertFalse(freeze.isFrozen());
        assertEquals(1, resumes);
        assertTrue(time.timers.isEmpty());
    }

    @Test
    void everyPressRestartsTheCountdownWithOneTimerAtATime() {
        freeze.press();
        time.advance(600 * MS);
        freeze.press();
        time.advance(600 * MS);
        freeze.press();
        time.advance(999 * MS);
        assertTrue(freeze.isFrozen());
        assertEquals(1, freezes);
        assertEquals(0, resumes);

        time.advance(1 * MS);
        assertFalse(freeze.isFrozen());
        assertEquals(1, resumes);
        // However many presses, only one check is ever pending
        assertEquals(1, time.maxPending);
    }

    @Test
    void rapidPressesDontAddTimers() {
        freeze.press();
        for (int i = 0; i < 1_000; i++) {
            time.advance(MS);
            freeze.press();
        }
        assertEquals(1, time.timers.size());
        time.advance(PERIOD);
        assertFalse(freeze.isFrozen());
        assertEquals(1, freezes);
        assertEquals(1, resumes);
    }

    @Test
    void resumeNowEndsTheFreezeAndItsPendingCheckIsIgnored() {
        freeze.press();
        time.advance(300 * MS);
        freeze.resumeNow();
        assertFalse(freeze.isFrozen());
        assertEquals(1, resumes);
        freeze.resumeNow();
        assertEquals(1, resumes);

        // A new freeze before the old check is due: the old check must not end it early
        time.advance(500 * MS);
        freeze.press();
        time.advance(300 * MS); // the first freeze's check fires here
        assertTrue(freeze.isFrozen());
        time.advance(PERIOD - 300 * MS);
        assertFalse(freeze.isFrozen());
        assertEquals(2, freezes);
        assertEquals(2, resumes);
    }

    /**
     * Sustained traffic every 10 ms with bursts of clicks, through the real model: whenever the table is live it
     * shows exactly what a never-frozen table shows, and the frozen copies stay within the entry limit.
     */
    @Test
    void sustainedTrafficWithRepeatedClickBurstsEndsUpExactlyAsLive() {
        CaptureStatsModel model = new CaptureStatsModel(FXCollections.observableArrayList());
        CaptureStatsModel reference = new CaptureStatsModel(FXCollections.observableArrayList());
        ClickFreeze tableFreeze = new ClickFreeze(model::freeze, model::resume, time, () -> time.now, PERIOD);
        Random random = new Random(7);
        int max = 20;
        long timestamp = 0;
        int frozenSteps = 0;
        for (int step = 0; step < 3_000; step++) {
            List<CapturedRequest> batch = new ArrayList<>();
            for (int i = 0; i < 25; i++) {
                batch.add(request("h" + random.nextInt(60), 443, ++timestamp, Access.ALLOW, false,
                        TrafficDirection.OUT, 40000));
            }
            model.add(batch, max);
            reference.add(batch, max);
            // Click bursts: a few presses close together, then quiet
            if (step % 250 < 40 && random.nextInt(4) == 0) {
                tableFreeze.press();
            }
            time.advance(10 * MS);
            assertEquals(tableFreeze.isFrozen(), model.isFrozen());
            assertTrue(model.counted().size() <= max);
            if (model.isFrozen()) {
                frozenSteps++;
            } else {
                assertEquals(describe(reference.shown), describe(model.shown), "step " + step);
            }
        }
        time.advance(PERIOD);
        assertFalse(model.isFrozen());
        assertEquals(describe(reference.shown), describe(model.shown));
        assertTrue(frozenSteps > 0);
        assertEquals(1, time.maxPending);
    }
}
