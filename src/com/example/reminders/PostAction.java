package com.example.reminders;

/**
 * After-action flow decisions (v0.7, User's Nov 30 instruction).
 * Pure Java — no Android imports, host-testable
 * (test/PostActionTest.java).
 *
 * After Done, Doing-check Yes, or Snooze (non-failed) the confirm
 * sheet is gone: the popup either loads the next queued mission or
 * closes. Once an action has been taken, back / outside-tap /
 * swipe-down dismiss the popup (OverlayActivity honours
 * actionTaken). The 3rd-snooze FAILED path is unchanged: FAILED
 * overlay, then the main view — unless the series is neglected,
 * in which case the blocked-mission prompt appears instead.
 */
public final class PostAction {
    private PostAction() {}

    public enum Next { FINISH, LOAD_NEXT }

    /** After an action: load the next queued mission when one is
     * waiting, otherwise close the popup. */
    public static Next afterAction(int queuedCount) {
        return queuedCount > 0 ? Next.LOAD_NEXT : Next.FINISH;
    }

    /** The blocked-mission prompt appears at the 2nd snooze (§5
     * v0.6): repeated postponement is the signal to ask what's in
     * the way instead of just asking again. The 1st snooze closes
     * the popup; the 3rd is the FAILED path. */
    public static boolean showBlockedPromptAfterSnooze(int delayCount) {
        return delayCount == 2;
    }

    /** A series is neglected when this many occurrences in a row
     * failed (§4.6) — the blocked-mission path, not another popup. */
    public static boolean isNeglectedSeries(int failedStreak) {
        return failedStreak >= Recurrence.NEGLECTED_FAILED_STREAK;
    }
}
