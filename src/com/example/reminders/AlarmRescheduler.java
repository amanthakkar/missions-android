package com.example.reminders;

import android.content.Context;

import java.util.List;

/**
 * Re-schedules every alarm from the store (v0.5 M2). Called on every
 * app open (MainActivity.onResume) and after a reboot / app update /
 * clock change (BootReceiver). Idempotent — re-scheduling an
 * already-scheduled alarm with the same PendingIntent is a no-op.
 *
 * Rules:
 * - Done missions: any stale due / Doing / defer alarm is cancelled.
 * - Future due time: the due alarm is (re-)scheduled, exact when the
 *   grant allows.
 * - Past due time, not done, not in the pending queue, not deferred,
 *   not in Doing mode: the alarm never fired. After a reboot it is
 *   marked "missed while the phone was off" (MissedMissions) and NOT
 *   fired — the user sees it as overdue instead of getting every
 *   missed popup at once. On a plain app open it is left alone: the
 *   inexact fallback may still fire it late, and marking it missed
 *   would be a false alarm.
 * - Doing checks: future ones are re-scheduled; overdue ones are
 *   scheduled to fire ~1 s from now through the normal alarm path
 *   (AlarmReceiver → popup), unless the mission is already in the
 *   pending queue — then the queue + reopen path owns it.
 * - Deferred missions: the defer alarm is re-scheduled (or fired
 *   ~1 s from now if its time already passed).
 * - Waiting notifications for queued missions are re-posted
 *   (notifications are cleared on reboot).
 */
public final class AlarmRescheduler {
    private AlarmRescheduler() {}

    /** Result counts, for logging by the caller. */
    public static final class Result {
        public int dueScheduled;
        public int doingScheduled;
        public int deferScheduled;
        public int missedMarked;
        public int cancelled;
    }

    public static Result rescheduleAll(Context ctx, boolean afterReboot) {
        Result r = new Result();
        MissionStore store = new MissionStore(ctx);
        long now = System.currentTimeMillis();
        List<Mission> all = store.loadAll();
        for (Mission m : all) {
            if (m.done) {
                AlarmScheduler.cancel(ctx, m.id);
                AlarmScheduler.cancelDoingCheck(ctx, m.id);
                AlarmScheduler.cancelDefer(ctx, m.id);
                r.cancelled++;
                continue;
            }
            boolean inQueue = PendingQueue.contains(ctx, m.id);

            // Doing check.
            if (m.doingUntilMillis > 0) {
                if (inQueue) {
                    // The queue owns it — reopening the app brings it back.
                } else if (m.doingUntilMillis <= now) {
                    AlarmScheduler.scheduleDoingCheck(ctx, m, now + 1000);
                    r.doingScheduled++;
                } else {
                    AlarmScheduler.scheduleDoingCheck(ctx, m, m.doingUntilMillis);
                    r.doingScheduled++;
                }
            }

            // Emergency defer: the defer alarm is the pending trigger.
            if (m.deferredUntilMillis > 0) {
                long when = m.deferredUntilMillis <= now
                        ? now + 1000 : m.deferredUntilMillis;
                AlarmScheduler.scheduleDefer(ctx, m, when);
                r.deferScheduled++;
                continue;
            }

            // Due alarm.
            if (m.dueMillis <= 0) continue; // no-deadline: never an alarm
            if (m.dueMillis > now) {
                AlarmScheduler.schedule(ctx, m);
                r.dueScheduled++;
            } else if (afterReboot && !inQueue && m.doingUntilMillis <= 0) {
                // The alarm never fired — the phone was off. Surface it
                // as missed instead of firing it now.
                MissedMissions.mark(ctx, m.id);
                r.missedMarked++;
            }
        }

        // Re-post waiting notifications for queued missions
        // (notifications are cleared on reboot). Lock-aware (M3):
        // on a locked phone the title-free variant is posted.
        for (PendingQueue.Entry e : PendingQueue.all(ctx)) {
            Mission m = store.loadById(e.missionId);
            if (m != null && !m.done) {
                AlarmReceiver.postWaitingNotification(ctx, m);
            }
        }

        MissedMissions.prune(ctx);
        return r;
    }
}
