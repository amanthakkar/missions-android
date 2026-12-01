package com.example.reminders;

import java.util.ArrayList;
import java.util.List;

/**
 * Deadline-miss detection (v0.8, brief §1). Pure Java — no Android
 * imports, host-testable (test/DeadlineCheckTest.java).
 *
 * v0.8 retires the old "3 snoozes = FAILED" rule: snoozing never
 * fails a mission anymore. A mission fails only when its HARD
 * DEADLINE passes while it is still uncompleted — a missed deadline
 * is distinct from a missed reminder. The sweep runs on app open
 * and when an alarm fires; it returns the missions that just became
 * failed so the caller can record the event and show the FAILED
 * overlay. Failed missions are never deleted; they stay on the list,
 * recoverable by completing or rescheduling them.
 *
 * Recurring occurrences "miss" differently: when the next occurrence
 * start arrives while the current one is still uncompleted, the
 * current occurrence is recorded as missed (occurrence_missed) and
 * the series advances; the failed streak grows. Three missed
 * occurrences in a row flags the series neglected (§4.6) — the
 * blocked-mission path, not a FAILED stamp on the series itself.
 */
public final class DeadlineCheck {
    private DeadlineCheck() {}

    /** One sweep result. */
    public static final class Result {
        /** Non-recurring (or series-level) missions whose hard
         * deadline just passed. Caller marks failed + records the
         * "failed" event with reason "deadline_missed". */
        public final List<Mission> deadlineMissed = new ArrayList<Mission>();
        /** Recurring missions whose current occurrence start has
         * passed uncompleted. Caller records "occurrence_missed"
         * and advances the series (OccurrenceFlow). */
        public final List<Mission> occurrenceMissed = new ArrayList<Mission>();
    }

    /** Sweep active missions at `now`. Already-failed and done
     * missions are skipped (idempotent — a second sweep finds
     * nothing new). */
    public static Result sweep(List<Mission> missions, long now) {
        Result r = new Result();
        if (missions == null) return r;
        for (Mission m : missions) {
            if (m.done || m.failed) continue;
            if (m.isRecurring()) {
                if (m.occurrenceStartMillis > 0
                        && m.occurrenceStartMillis < now
                        && m.nextReminderMillis > 0
                        && m.nextReminderMillis < now) {
                    r.occurrenceMissed.add(m);
                }
            } else if (m.hardDeadlineMillis > 0
                    && m.hardDeadlineMillis < now) {
                r.deadlineMissed.add(m);
            }
        }
        return r;
    }

    /** True when this mission's hard deadline has passed. */
    public static boolean isDeadlineMissed(Mission m, long now) {
        return m != null && !m.done && !m.failed
                && m.hardDeadlineMillis > 0 && m.hardDeadlineMillis < now;
    }

    /** Whole time remaining until the hard deadline (negative when
     * missed). Long.MAX_VALUE when there is no deadline. */
    public static long millisUntilDeadline(Mission m, long now) {
        if (m == null || m.hardDeadlineMillis <= 0) return Long.MAX_VALUE;
        return m.hardDeadlineMillis - now;
    }

    /** Plain-words deadline line for rows/popups, e.g. "Due Dec 10",
     * "Due in 3 days", "Deadline missed Dec 10". Empty when no
     * deadline exists (never invent one). */
    public static String deadlineLine(Mission m, long now) {
        if (m == null || m.hardDeadlineMillis <= 0) return "";
        java.text.SimpleDateFormat f =
                new java.text.SimpleDateFormat("MMM d", java.util.Locale.US);
        String date = f.format(new java.util.Date(m.hardDeadlineMillis));
        long left = m.hardDeadlineMillis - now;
        if (left < 0) return "Deadline missed " + date;
        long days = left / (24L * 60L * 60L * 1000L);
        if (days == 0) return "Due today " + date;
        if (days == 1) return "Due tomorrow";
        return "Due in " + days + " days · " + date;
    }
}
