package com.flower.net.ruler.forms.traffic;

import javafx.animation.PauseTransition;
import javafx.util.Duration;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Freezes a view while the user is clicking in it: the first press freezes it, every press restarts the countdown, and
 * it resumes once {@link #FREEZE_MILLIS} pass without a press. At most one timer is pending however often the user
 * clicks. UI thread only; the production timer is a JavaFX animation, so no other thread is involved.
 */
final class ClickFreeze {
    /** How long a press keeps the view frozen */
    static final long FREEZE_MILLIS = 1_000;

    /** Runs a task on the UI thread after a delay in nanoseconds */
    interface Scheduler {
        void schedule(Runnable task, long delayNanos);
    }

    /** The JavaFX timer: an animation, so it runs on the UI thread and needs no other thread */
    static final Scheduler FX_TIMER = (task, delayNanos) -> {
        PauseTransition pause = new PauseTransition(Duration.millis(delayNanos / 1_000_000.0));
        pause.setOnFinished(event -> task.run());
        pause.play();
    };

    private final Runnable onFreeze;
    private final Runnable onResume;
    private final Scheduler scheduler;
    private final LongSupplier clock;
    private final long freezeNanos;

    private boolean frozen;
    private long lastPressNanos;
    /** Tells a pending check whether it still belongs to the current freeze */
    private long freezeNumber;

    ClickFreeze(Runnable onFreeze, Runnable onResume) {
        this(onFreeze, onResume, FX_TIMER, System::nanoTime, TimeUnit.MILLISECONDS.toNanos(FREEZE_MILLIS));
    }

    ClickFreeze(Runnable onFreeze, Runnable onResume, Scheduler scheduler, LongSupplier clock, long freezeNanos) {
        this.onFreeze = onFreeze;
        this.onResume = onResume;
        this.scheduler = scheduler;
        this.clock = clock;
        this.freezeNanos = freezeNanos;
    }

    boolean isFrozen() {
        return frozen;
    }

    /** A press in the view: freezes it now, or keeps it frozen for another full period */
    void press() {
        lastPressNanos = clock.getAsLong();
        if (!frozen) {
            frozen = true;
            long number = ++freezeNumber;
            onFreeze.run();
            scheduler.schedule(() -> check(number), freezeNanos);
        }
    }

    /** Resumes right away, e.g. before an explicit action that changes what's shown. Does nothing if not frozen. */
    void resumeNow() {
        if (frozen) {
            frozen = false;
            freezeNumber++;
            onResume.run();
        }
    }

    /** Resumes if the last press is a full period ago; otherwise checks again when it will be */
    private void check(long number) {
        if (!frozen || number != freezeNumber) {
            return; // resumed early; a later freeze has its own check
        }
        long remaining = lastPressNanos + freezeNanos - clock.getAsLong();
        if (remaining > 0) {
            scheduler.schedule(() -> check(number), remaining);
        } else {
            frozen = false;
            onResume.run();
        }
    }
}
