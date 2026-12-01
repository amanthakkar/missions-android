package com.example.reminders;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Notification actions (v0.8 §4): Done / Snooze on mission
 * notifications. This is what makes the Galaxy Watch mirroring
 * actionable — Wear shows the same actions on the mirrored
 * notification, and tapping one lands here. No Wear companion app
 * exists in v0.8 (blocked/unverified — see the changelog); the
 * mirrored-notification path is the shipped Watch story.
 *
 * Done: completes the current occurrence (recurring → next
 * occurrence scheduled) and cancels the waiting notification.
 * Snooze 1h: moves the next reminder +1 hour (never the hard
 * deadline) and cancels the waiting notification. Both record
 * their outbox event like the popup does. A stale action (mission
 * already done/gone) is a silent no-op.
 */
public class NotificationActionReceiver extends BroadcastReceiver {
    private static final String TAG = "NotifAction";

    public static final String ACTION_DONE = "com.example.reminders.ACTION_DONE";
    public static final String ACTION_SNOOZE = "com.example.reminders.ACTION_SNOOZE";
    public static final String EXTRA_MISSION_ID = "mission_id";

    /** 1-hour snooze from a notification action. */
    public static final long SNOOZE_MILLIS = 60L * 60L * 1000L;

    @Override
    public void onReceive(Context ctx, Intent intent) {
        long missionId = intent.getLongExtra(EXTRA_MISSION_ID, -1);
        if (missionId < 0) return;
        String action = intent.getAction();
        MissionStore store = new MissionStore(ctx);
        Mission m = store.loadById(missionId);
        if (m == null || m.done) {
            AlarmReceiver.cancelPendingNotification(ctx, missionId);
            return;
        }
        if (ACTION_DONE.equals(action)) {
            OccurrenceFlow.completeOccurrence(ctx, m, "aman",
                    "notification");
            ActivityLog.log(ctx, "Done from notification: '"
                    + m.title + "'");
        } else if (ACTION_SNOOZE.equals(action)) {
            long next = System.currentTimeMillis() + SNOOZE_MILLIS;
            m.delayCount++;
            m.nextReminderMillis = next;
            m.doingUntilMillis = 0;
            m.deferredUntilMillis = 0;
            store.save(m, "snoozed", "aman",
                    OutboxPolicy.obj(
                            OutboxPolicy.pairLong("newDue", next),
                            OutboxPolicy.pair("via", "notification"),
                            OutboxPolicy.pair("deadline_crossed",
                                    SnoozeSlots.crosses(m.hardDeadlineMillis,
                                            next) ? "true" : "false")));
            AlarmScheduler.schedule(ctx, m);
            ActivityLog.log(ctx, "Snoozed 1h from notification: '"
                    + m.title + "'");
        } else {
            Log.w(TAG, "unknown action: " + action);
            return;
        }
        AlarmReceiver.cancelPendingNotification(ctx, missionId);
        PendingQueue.remove(ctx, missionId);
    }
}
