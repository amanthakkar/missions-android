package com.example.reminders;

/**
 * After-action flow decisions (v0.7, User's Nov 30 instruction).
 * Pure Java — no Android imports, host-testable
 * (test/PostActionTest.java).
 *
 * After Done, Doing-check Yes, or Snooze the confirm sheet is
 * gone: the popup either loads the next queued mission or closes.
 * Once an action has been taken, back / outside-tap / swipe-down
 * dismiss the popup (OverlayActivity honours actionTaken).
 *
 * v0.8 retires the old "3rd snooze = FAILED" rule: snoozing NEVER
 * fails a mission anymore — FAILED is deadline-miss only
 * (DeadlineCheck). The blocked-mission prompt now appears at the
 * FOURTH snooze (brief §5, supersedes v0.7's 2nd-snooze trigger;
 * the threshold is a setting, default 4). The 1st–3rd snoozes just
 * close the popup. A neglected series (3 missed occurrences in a
 * row) goes to the blocked-mission path instead of a FAILED stamp.
 */
public final class PostAction {
    private PostAction() {}

    /** Default snooze count at which the blocked-mission prompt
     * appears. Configurable in Profile settings. */
    public static final int DEFAULT_BLOCKER_THRESHOLD = 4;

    public enum Next { FINISH, LOAD_NEXT }

    /** After an action: load the next queued mission when one is
     * waiting, otherwise close the popup. */
    public static Next afterAction(int queuedCount) {
        return queuedCount > 0 ? Next.LOAD_NEXT : Next.FINISH;
    }

    /** The blocked-mission prompt appears at the threshold-th
     * snooze (§5 v0.8): repeated postponement is the signal to ask
     * what's in the way instead of just asking again. */
    public static boolean showBlockedPromptAfterSnooze(int delayCount) {
        return showBlockedPromptAfterSnooze(delayCount, DEFAULT_BLOCKER_THRESHOLD);
    }

    /** Configurable-threshold form (Profile setting). */
    public static boolean showBlockedPromptAfterSnooze(int delayCount, int threshold) {
        if (threshold < 1) threshold = 1;
        return delayCount == threshold;
    }

    /** A series is neglected when this many occurrences in a row
     * failed (§4.6) — the blocked-mission path, not another popup. */
    public static boolean isNeglectedSeries(int failedStreak) {
        return failedStreak >= Recurrence.NEGLECTED_FAILED_STREAK;
    }
}
