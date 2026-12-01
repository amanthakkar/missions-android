package com.example.reminders;

/** A single mission (reminder). Plain data holder, no dependencies.
 *
 * dueMillis == 0 means NO DEADLINE: a list-only mission that never
 * schedules an alarm and never pops up (v0.3). */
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
    /** MISSION FAILED stamp: set on the 3rd delay, cleared on Done.
     * The mission is NEVER deleted while failed. */
    public boolean failed;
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
    }

    public boolean isFromSheet() {
        return sheetId != null && !sheetId.isEmpty();
    }

    /** True when this mission has no due time: list-only, never pops up. */
    public boolean hasNoDeadline() {
        return dueMillis <= 0;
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
