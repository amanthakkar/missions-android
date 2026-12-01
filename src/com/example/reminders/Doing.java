package com.example.reminders;

/**
 * "Doing" mode (v0.4): the user taps Doing on a popup to start the task;
 * the app asks "Did you do it?" after CHECK_DELAY_MILLIS. Answering No
 * re-arms the same delay (the user's explicit decision - never snooze).
 *
 * This class holds ONLY the pure time math, with no Android dependencies,
 * so the exact shipped logic can be unit-tested on a host JVM
 * (test/DoingTest.java). All Android wiring lives in AlarmScheduler /
 * AlarmReceiver / OverlayActivity.
 */
public final class Doing {
    /** Delay between starting a task and the "Did you do it?" check. */
    public static final long CHECK_DELAY_MILLIS = 5 * 60 * 1000L;

    private Doing() {}

    /** When the check should fire for a Doing tap right now. */
    public static long nextCheckTime(long nowMillis) {
        return nowMillis + CHECK_DELAY_MILLIS;
    }

    /** True while a Doing timer is running (check not yet due). */
    public static boolean isDoing(long doingUntilMillis, long nowMillis) {
        return doingUntilMillis > 0 && nowMillis < doingUntilMillis;
    }

    /** True when a Doing check is due (timer ran out, not yet answered). */
    public static boolean isCheckDue(long doingUntilMillis, long nowMillis) {
        return doingUntilMillis > 0 && nowMillis >= doingUntilMillis;
    }

    /** True when a mission has any Doing state at all (running or due). */
    public static boolean isInDoingMode(long doingUntilMillis) {
        return doingUntilMillis > 0;
    }

    /** Whole minutes since a Doing session started (v0.5 M3, audit
     * gap 5): the check fires CHECK_DELAY after the tap, so the
     * session started at doingUntil - CHECK_DELAY. 0 when the check
     * has not fired yet or the clock is skewed. */
    public static long minutesSinceStart(long doingUntilMillis, long nowMillis) {
        if (doingUntilMillis <= 0) return 0;
        long elapsed = nowMillis - (doingUntilMillis - CHECK_DELAY_MILLIS);
        return elapsed <= 0 ? 0 : elapsed / 60000L;
    }

    /** "started 5 min ago" / "started just now" -- the elapsed line
     * on the Doing-check card (PDF Screen 10). */
    public static String startedAgoText(long doingUntilMillis, long nowMillis) {
        long mins = minutesSinceStart(doingUntilMillis, nowMillis);
        if (mins <= 0) return "started just now";
        return "started " + mins + (mins == 1 ? " min ago" : " min ago");
    }
}
