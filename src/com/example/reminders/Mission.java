package com.example.reminders;

/** A single mission (reminder). Plain data holder, no dependencies.
 *
 * v0.8 timing model (§1, §9): four distinct concepts, not one
 * overloaded dueMillis.
 *  - hardDeadlineMillis: the final hard deadline (0 = none — never
 *    invented). Snoozing NEVER moves this; only the owner can.
 *  - firstReminderMillis: when the mission first surfaces (0 = unset).
 *  - nextReminderMillis: the next actual reminder time (0 = none).
 *  - windowStart/WindowEndMillis: optional opportunity window.
 * dueMillis is the LEGACY mirror of nextReminderMillis, kept so the
 * Sheet sync, the Worker read-model and pre-v0.8 readers keep
 * working: every save writes due = nextReminder (or the old due when
 * there is no reminder), and loads treat a pre-v0.8 row (next=0,
 * due>0) as nextReminder=due, firstReminder=due.
 * scheduleMode: "fixed" (never silently move), "flexible" (may move
 * within approved bounds), "context" (triggered, e.g. on arrival).
 * estimatedMinutes / effort / contexts feed SchedulingPolicy and
 * Mission Control picks. lastDoneMillis supports completion-relative
 * recurrence ("when did I last do this?"). revision increments on
 * every save — the revision-wins rule for remote state (§6). */
public class Mission {
    public long id;
    public String title;
    public long dueMillis;
    public boolean done;
    /** How many times this mission has been delayed (snoozed). */
    public int delayCount;
    /** Google Sheet mission id (e.g. "m-test-001"); null for local missions. */
    public String sheetId;
    /** List/category name from the Sheet's "list" column (e.g. "home",
     * "reading"); null for local missions created before v0.3. */
    public String list;
    /** Free-text note/context (Sheet "notes" column). Shown on the popup. */
    public String details;
    /** "Doing" mode (v0.4): epoch millis when the "Did you do it?" check
     * fires. 0 = not in Doing mode. Persisted so it survives the app
     * being killed or the phone restarting. */
    public long doingUntilMillis;
    /** Emergency defer (v0.5 M2): epoch millis when a deferred popup
     * comes back. 0 = not deferred. Persisted so a reboot cannot lose
     * the defer — AlarmRescheduler re-schedules it on open. */
    public long deferredUntilMillis;
    /** Place label for a location mission (v0.5 M3, audit gap 11).
     * Null for now — no mission carries a location yet (location
     * missions land in v1.0); when set, the list row shows a blue
     * location pin. */
    public String location;
    /** Recurrence rule, serialised (Recurrence.serialize) — null =
     * no repeat (v0.7, §4.6). */
    public String recurrence;
    /** Start of the current occurrence (v0.7): the anchor for
     * next-occurrence math and the occurrenceId. 0 = not recurring.
     * This is the occurrence's canonical start — NOT the (possibly
     * snoozed) dueMillis, so a snooze never shifts the series. */
    public long occurrenceStartMillis;
    /** 1-based index of the current occurrence in the series. */
    public int occurrenceIndex;
    /** Consecutive failed occurrences (v0.7): 3 in a row flags the
     * series neglected (Recurrence.NEGLECTED_FAILED_STREAK). */
    public int failedStreak;
    /** Last blocked reason code (BlockedReason.*), or null (v0.7).
     * Shown on the next popup so the reason is visible, not lost. */
    public String blockedReason;

    // ---- v0.8 timing model (§1, §9) ----
    /** Final hard deadline, epoch millis. 0 = none. Never moved by
     * a snooze or by the scheduling policy — only by the owner. */
    public long hardDeadlineMillis;
    /** When the mission first surfaces. 0 = unset (same as next). */
    public long firstReminderMillis;
    /** The next actual reminder time. 0 = no reminder scheduled. */
    public long nextReminderMillis;
    /** Optional opportunity window (flexible tasks). 0 = none. */
    public long windowStartMillis;
    public long windowEndMillis;
    /** Scheduling mode: "fixed" | "flexible" | "context". */
    public String scheduleMode;
    /** Estimated effort in minutes. 0 = unknown. */
    public int estimatedMinutes;
    /** Effort: "low" | "medium" | "high" | null. */
    public String effort;
    /** Allowed contexts, comma-separated ("home,work"). Empty = any. */
    public String contexts;
    /** When the mission was last completed (completion-relative
     * recurrence, §1). 0 = never. */
    public long lastDoneMillis;
    /** Automatic (policy) deferrals on the current occurrence.
     * Never counted as a user snooze/failure (§9). */
    public int autoDeferCount;
    /** Increments on every save — revision-wins for remote state. */
    public long revision;
    /** Doing session paused (v0.8): the check alarm is cancelled
     * but the session can resume. */
    public boolean doingPaused;
    /** MISSION FAILED stamp: set when a hard deadline passes
     * uncompleted (v0.8; the old 3-snooze fail rule is retired —
     * snoozing never fails a mission anymore, §1). The mission is
     * NEVER deleted while failed. */
    public boolean failed;

    public Mission(long id, String title, long dueMillis) {
        this.id = id;
        this.title = title;
        this.dueMillis = dueMillis;
        this.done = false;
        this.delayCount = 0;
        this.sheetId = null;
        this.list = null;
        this.details = null;
        this.failed = false;
        this.doingUntilMillis = 0;
        this.deferredUntilMillis = 0;
        this.location = null;
        this.recurrence = null;
        this.occurrenceStartMillis = 0;
        this.occurrenceIndex = 0;
        this.failedStreak = 0;
        this.blockedReason = null;
        // v0.8 timing model: a legacy constructor call carries the
        // old single due time — it is both the first and the next
        // reminder. No hard deadline is invented (§1).
        this.hardDeadlineMillis = 0;
        this.firstReminderMillis = dueMillis;
        this.nextReminderMillis = dueMillis;
        this.windowStartMillis = 0;
        this.windowEndMillis = 0;
        this.scheduleMode = SchedulingPolicy.MODE_FLEXIBLE;
        this.estimatedMinutes = 0;
        this.effort = null;
        this.contexts = "";
        this.lastDoneMillis = 0;
        this.autoDeferCount = 0;
        this.revision = 1;
        this.doingPaused = false;
    }

    public boolean isFromSheet() {
        return sheetId != null && !sheetId.isEmpty();
    }

    /** True when this mission has no due time: list-only, never pops up. */
    public boolean hasNoDeadline() {
        return effectiveReminderMillis() <= 0;
    }

    /** The reminder time the alarm/sort/list actually use: the v0.8
     * next-reminder field, falling back to the legacy due for
     * pre-v0.8 rows that were never migrated. */
    public long effectiveReminderMillis() {
        if (nextReminderMillis > 0) return nextReminderMillis;
        return dueMillis;
    }

    /** True when a hard deadline exists. */
    public boolean hasHardDeadline() {
        return hardDeadlineMillis > 0;
    }

    /** True when the mission is scheduled in a mode the policy may
     * move (flexible). Fixed and context-triggered missions are
     * never auto-moved (§9). */
    public boolean isFlexible() {
        return SchedulingPolicy.MODE_FLEXIBLE.equals(scheduleMode);
    }

    /** Keep the legacy `due` column in sync with the next reminder:
     * every mutation path should call this before saving, so
     * pre-v0.8 readers (Sheet sync, Worker read-model) keep seeing
     * the current reminder time. */
    public void syncLegacyDue() {
        long next = nextReminderMillis > 0 ? nextReminderMillis : dueMillis;
        dueMillis = next;
    }

    /** True when this mission carries a usable recurrence rule. */
    public boolean isRecurring() {
        if (recurrence == null || recurrence.isEmpty()) return false;
        return Recurrence.parse(recurrence) != null;
    }

    /** The current occurrence's id (missionId + occurrence start),
     * or null when the mission is not recurring (§4.6). */
    public String occurrenceId() {
        if (!isRecurring()) return null;
        return Recurrence.occurrenceId(id, occurrenceStartMillis);
    }
}
