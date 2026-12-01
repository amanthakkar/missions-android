package com.example.reminders;

import android.content.Context;
import android.util.Log;

/**
 * Occurrence lifecycle wiring (v0.7, §4.6). Android-dependent —
 * the pure decision math lives in Recurrence (host-tested).
 *
 * One rule throughout: the event is about the occurrence that just
 * finished, so it carries THAT occurrence's id, while the mission
 * row already points at the next occurrence. MissionStore.save
 * takes the explicit occurrenceId for exactly this reason.
 *
 *  - completeOccurrence: Done (popup, Doing-check Yes, or list).
 *    Non-recurring -> the mission is done. Recurring -> the next
 *    occurrence is scheduled and the series stays active. When the
 *    series ends (count or date), the mission becomes done with a
 *    "series complete" note.
 *  - skipOccurrence: "Skip this one" — writes occurrence_skipped,
 *    schedules the next, no failure.
 *  - missOccurrence: the current occurrence's start arrived while
 *    it was still uncompleted (deadline-miss sweep, §1 v0.8).
 *    The miss is per-occurrence: the streak grows and the next
 *    occurrence still fires on schedule. The series itself is
 *    never killed by one bad day. Snoozing NEVER misses an
 *    occurrence — only time passing does.
 */
public final class OccurrenceFlow {
    private static final String TAG = "OccurrenceFlow";

    private OccurrenceFlow() {}

    /**
     * Complete the current occurrence. Returns true when a next
     * occurrence was scheduled (the mission stays active); false
     * when the mission is done (not recurring, or the series
     * ended). `via` is an optional payload marker ("doing-check").
     */
    public static boolean completeOccurrence(Context ctx, Mission m,
                                             String actor, String via) {
        MissionStore store = new MissionStore(ctx);
        if (!m.isRecurring()) {
            m.done = true;
            m.failed = false;
            m.delayCount = 0;
            m.doingUntilMillis = 0;
            m.deferredUntilMillis = 0;
            AlarmScheduler.cancel(ctx, m.id);
            AlarmScheduler.cancelDoingCheck(ctx, m.id);
            AlarmScheduler.cancelDefer(ctx, m.id);
            store.save(m, "done", actor,
                    via == null ? null : Outbox.payloadStr("via", via));
            return false;
        }
        String finishedId = m.occurrenceId();
        Recurrence.Rule rule = Recurrence.parse(m.recurrence);
        Recurrence.Next next = Recurrence.nextOccurrence(rule,
                m.occurrenceStartMillis, m.occurrenceIndex,
                System.currentTimeMillis());
        if (next == null) {
            // Series ended: done, with a "series complete" note.
            m.done = true;
            m.failed = false;
            m.delayCount = 0;
            m.doingUntilMillis = 0;
            m.deferredUntilMillis = 0;
            AlarmScheduler.cancel(ctx, m.id);
            AlarmScheduler.cancelDoingCheck(ctx, m.id);
            AlarmScheduler.cancelDefer(ctx, m.id);
            String payload = OutboxPolicy.obj(
                    OutboxPolicy.pair("series", "complete"),
                    OutboxPolicy.pair("occurrence", "done"));
            store.save(m, "done", actor, payload, finishedId);
            Log.i(TAG, "Series complete: '" + m.title + "'");
            return false;
        }
        advanceTo(ctx, m, next);
        String payload = via == null
                ? OutboxPolicy.obj(
                        OutboxPolicy.pair("occurrence", "done"),
                        OutboxPolicy.pairLong("next", next.startMillis))
                : OutboxPolicy.obj(
                        OutboxPolicy.pair("occurrence", "done"),
                        OutboxPolicy.pairLong("next", next.startMillis),
                        OutboxPolicy.pair("via", via));
        store.save(m, "done", actor, payload, finishedId);
        return true;
    }

    /**
     * Skip the current occurrence ("Skip this one", recurring
     * only). Returns true when a next occurrence was scheduled;
     * false when the mission is not recurring or the series ended
     * on the skip.
     */
    public static boolean skipOccurrence(Context ctx, Mission m) {
        if (!m.isRecurring()) return false;
        MissionStore store = new MissionStore(ctx);
        String skippedId = m.occurrenceId();
        Recurrence.Rule rule = Recurrence.parse(m.recurrence);
        Recurrence.Next next = Recurrence.nextOccurrence(rule,
                m.occurrenceStartMillis, m.occurrenceIndex,
                System.currentTimeMillis());
        if (next == null) {
            m.done = true;
            m.failed = false;
            m.delayCount = 0;
            m.doingUntilMillis = 0;
            m.deferredUntilMillis = 0;
            AlarmScheduler.cancel(ctx, m.id);
            AlarmScheduler.cancelDoingCheck(ctx, m.id);
            AlarmScheduler.cancelDefer(ctx, m.id);
            store.save(m, "done", "aman",
                    OutboxPolicy.obj(
                            OutboxPolicy.pair("series", "complete"),
                            OutboxPolicy.pair("occurrence", "skipped")),
                    skippedId);
            return false;
        }
        advanceTo(ctx, m, next);
        store.save(m, "occurrence_skipped", "aman",
                OutboxPolicy.obj(
                        OutboxPolicy.pairLong("next", next.startMillis)),
                skippedId);
        return true;
    }

    /**
     * Miss the current occurrence: its start arrived while it was
     * still uncompleted (deadline-miss sweep, §1 v0.8). The streak
     * grows and the next occurrence is scheduled — the series
     * survives. Returns true when a next occurrence was scheduled;
     * false when the series ended (the mission is then done).
     * Callers read m.failedStreak to decide whether the series is
     * neglected (3 in a row → blocked-mission path, not a FAILED
     * stamp). The event is "occurrence_missed", not "failed":
     * snoozing never fails anything anymore.
     */
    public static boolean missOccurrence(Context ctx, Mission m) {
        if (!m.isRecurring()) return false;
        MissionStore store = new MissionStore(ctx);
        String missedId = m.occurrenceId();
        m.failedStreak++;
        Recurrence.Rule rule = Recurrence.parse(m.recurrence);
        Recurrence.Next next = Recurrence.nextOccurrence(rule,
                m.occurrenceStartMillis, m.occurrenceIndex,
                System.currentTimeMillis());
        if (next == null) {
            m.done = true;
            m.failed = false;
            m.delayCount = 0;
            m.doingUntilMillis = 0;
            m.deferredUntilMillis = 0;
            AlarmScheduler.cancel(ctx, m.id);
            AlarmScheduler.cancelDoingCheck(ctx, m.id);
            AlarmScheduler.cancelDefer(ctx, m.id);
            store.save(m, "occurrence_missed", "aman",
                    OutboxPolicy.obj(
                            OutboxPolicy.pair("series", "complete"),
                            OutboxPolicy.pairLong("failed_streak", m.failedStreak)),
                    missedId);
            return false;
        }
        // The miss belongs to the finished occurrence; the new
        // occurrence starts fresh (delayCount 0, not failed).
        m.failed = false;
        advanceTo(ctx, m, next);
        store.save(m, "occurrence_missed", "aman",
                OutboxPolicy.obj(
                        OutboxPolicy.pairLong("failed_streak", m.failedStreak)),
                missedId);
        return true;
    }

    /** Legacy name — delegates to missOccurrence. Kept so older
     * callers keep compiling; new code calls missOccurrence. */
    public static boolean failOccurrence(Context ctx, Mission m) {
        return missOccurrence(ctx, m);
    }

    /**
     * Reopen a series-complete recurring mission (list tap on a
     * done mission): point it at the next future occurrence and
     * re-arm. Returns false when the series has ended (the mission
     * stays done — a finished series cannot be reopened).
     */
    public static boolean reopenSeries(Context ctx, Mission m) {
        if (!m.isRecurring()) return false;
        Recurrence.Rule rule = Recurrence.parse(m.recurrence);
        Recurrence.Next next = Recurrence.nextOccurrence(rule,
                m.occurrenceStartMillis, m.occurrenceIndex,
                System.currentTimeMillis());
        if (next == null) return false;
        MissionStore store = new MissionStore(ctx);
        advanceTo(ctx, m, next);
        m.done = false;
        m.blockedReason = null;
        store.save(m, "reopened", "aman",
                OutboxPolicy.obj(
                        OutboxPolicy.pairLong("next", next.startMillis)),
                null);
        return true;
    }

    /** Point the mission at the next occurrence and re-arm its
     * alarm. Shared by complete/skip/miss. v0.8: the occurrence
     * start is the next (and first) reminder; the legacy `due`
     * follows via syncLegacyDue on save. */
    private static void advanceTo(Context ctx, Mission m, Recurrence.Next next) {
        m.occurrenceStartMillis = next.startMillis;
        m.occurrenceIndex += next.steps;
        m.nextReminderMillis = next.startMillis;
        m.firstReminderMillis = next.startMillis;
        m.dueMillis = next.startMillis;
        m.delayCount = 0;
        m.failed = false;
        m.doingUntilMillis = 0;
        m.deferredUntilMillis = 0;
        AlarmScheduler.cancel(ctx, m.id);
        AlarmScheduler.schedule(ctx, m);
    }
}
