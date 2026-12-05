package com.example.reminders;

import android.app.KeyguardManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;

import android.app.Notification;

/**
 * Fired by AlarmManager when a mission comes due, when a "Did you do
 * it?" Doing check comes due (v0.4), or when an emergency defer runs
 * out (v0.5 M2). If the overlay permission is granted, the half-screen
 * popup opens over whatever app is showing. Otherwise a notification
 * is posted as a fallback so nothing is lost.
 * (SYSTEM_ALERT_WINDOW also exempts this background activity launch.)
 *
 * v0.5 M2: every fired popup is recorded in the FIFO PendingQueue, so
 * a second mission firing while one is unanswered no longer
 * overwrites the first — each gets its own waiting notification and
 * they reopen in order. If a popup is already on screen, the new
 * mission is queued and notified, never forced over the open one.
 */
public class AlarmReceiver extends BroadcastReceiver {
    private static final String CHANNEL_ID = "missions";
    /** Offset so the ongoing "waiting" notification never clobbers the
     * one-shot fallback notification (which uses (int) mission id). */
    private static final int PENDING_NOTIF_ID_OFFSET = 2_000_000;
    /** Offset for the title-free "Mission pending" notification used
     * when the phone is locked (v0.5 M3, Q4 reversed). */
    private static final int LOCKED_NOTIF_ID_OFFSET = 3_000_000;

    /** True when the keyguard is showing (locked or secured lock
     * screen up). The full popup NEVER shows over it (Q4 reversed
     * Nov 29) — the mission waits in the FIFO queue and the user
     * gets a title-free notification instead. */
    public static boolean isDeviceLocked(Context ctx) {
        try {
            KeyguardManager km = (KeyguardManager)
                    ctx.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        long missionId = intent.getLongExtra(AlarmScheduler.EXTRA_MISSION_ID, -1);
        if (missionId < 0) return;
        boolean doingCheck = intent.getBooleanExtra(AlarmScheduler.EXTRA_DOING_CHECK, false);
        boolean defer = intent.getBooleanExtra(AlarmScheduler.EXTRA_DEFER, false);
        MissionStore store = new MissionStore(ctx);
        Mission m = store.loadById(missionId);
        if (m == null || m.done) return;

        // v0.8 §1: an alarm firing is a natural sweep point — a hard
        // deadline that passed while the phone was asleep is caught
        // here (and again on app open in MainActivity).
        runDeadlineSweep(ctx);

        if (defer) {
            // Emergency-defer re-fire: the 10 minutes are up. A stale
            // defer alarm (fired early) is ignored.
            if (m.deferredUntilMillis > 0
                    && System.currentTimeMillis() < m.deferredUntilMillis) {
                return;
            }
            m.deferredUntilMillis = 0;
            store.save(m);
            ActivityLog.log(ctx, "Deferred mission back: '" + m.title + "'");
            // Fall through to the normal due path below.
        }

        // The alarm did fire after all — this mission is not missed.
        MissedMissions.clear(ctx, missionId);

        // v0.5 M3 (§4.3): the alarm fired — a system event, recorded
        // in the outbox like every other mission event.
        Outbox.record(ctx, m.id, "fired", "system",
                Outbox.payloadStr("kind",
                        doingCheck ? "doing-check"
                                : (defer ? "defer" : "due")));

        if (doingCheck) {
            onDoingCheck(ctx, m);
            return;
        }

        firePopup(ctx, m, false);
    }

    /** A Doing check fired: the 5 minutes are up, ask "Did you do it?". */
    private void onDoingCheck(Context ctx, Mission m) {
        if (!Doing.isInDoingMode(m.doingUntilMillis)) {
            // Stale alarm (Doing was cleared by Done/Snooze) — ignore.
            return;
        }
        if (!Doing.isCheckDue(m.doingUntilMillis, System.currentTimeMillis())) {
            // Fired early — should not happen with RTC_WAKEUP; ignore.
            return;
        }
        firePopup(ctx, m, true);
    }

    /**
     * Deadline-miss sweep (v0.8 §1): hard deadlines that passed
     * while the app was closed. Non-recurring missions become
     * FAILED (event "failed", reason "deadline_missed") — snoozing
     * never does this. Recurring occurrences are recorded as missed
     * and the series advances. Idempotent: already-failed/done
     * missions are skipped. Returns how many missions changed.
     */
    public static int runDeadlineSweep(Context ctx) {
        MissionStore store = new MissionStore(ctx);
        DeadlineCheck.Result r = DeadlineCheck.sweep(
                store.loadAll(), System.currentTimeMillis());
        int changed = 0;
        for (Mission m : r.deadlineMissed) {
            m.failed = true;
            store.save(m, "failed", "system",
                    OutboxPolicy.obj(
                            OutboxPolicy.pair("reason", "deadline_missed")));
            ActivityLog.log(ctx, "MISSION FAILED (deadline missed): '"
                    + m.title + "' — kept on list");
            changed++;
        }
        for (Mission m : r.occurrenceMissed) {
            OccurrenceFlow.missOccurrence(ctx, m);
            ActivityLog.log(ctx, "Occurrence missed: '" + m.title
                    + "' — failed streak " + m.failedStreak);
            changed++;
        }
        return changed;
    }

    /** v0.8 §7: DND respect. True when Do Not Disturb is fully on
     * (all interruptions suppressed) and the owner kept the default
     * "respect DND" setting. Flexible missions become notifications
     * under DND; hard-deadline missions still pop up. */
    public static boolean dndSuppressesPopup(Context ctx, Mission m) {
        if (m == null || m.hardDeadlineMillis > 0) return false;
        if (!Prefs.respectDnd(ctx)) return false;
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return false;
            return nm.getCurrentInterruptionFilter()
                    == NotificationManager.INTERRUPTION_FILTER_NONE;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Enqueue the fired mission, then show it — unless a popup is
     * already on screen, in which case it waits with its own
     * notification and reopens in FIFO order.
     */
    private void firePopup(Context ctx, Mission m, boolean doingCheck) {
        PendingQueue.enqueue(ctx, m.id, doingCheck);
        // v0.5 M3 (Q4 reversed Nov 29): the phone is locked — no full
        // popup over the lock screen. The mission stays queued; the
        // title-free "Mission pending" notification is its way back.
        // Unlocking (or opening the app) reopens the card via the
        // M2 reopen-on-return path.
        if (isDeviceLocked(ctx)) {
            ActivityLog.log(ctx, "Mission due: '" + m.title
                    + "' — phone locked, pending notification posted");
            postLockedNotification(ctx, m);
            return;
        }
        if (PendingQueue.isPopupVisible(ctx)) {
            ActivityLog.log(ctx, "Mission due: '" + m.title
                    + "' — queued behind the open popup");
            postPendingNotification(ctx, m);
            return;
        }
        // v0.8 §7: DND — flexible missions wait as a notification,
        // hard deadlines still pop up.
        if (dndSuppressesPopup(ctx, m)) {
            ActivityLog.log(ctx, "Mission due: '" + m.title
                    + "' — DND on, notification instead of popup");
            postPendingNotification(ctx, m);
            return;
        }
        if (Settings.canDrawOverlays(ctx)) {
            ActivityLog.log(ctx, "Mission due: '" + m.title + "' — popup shown");
            launchHeadPopup(ctx);
        } else {
            ActivityLog.log(ctx, "Mission due: '" + m.title
                    + "' — notification posted (overlay not granted)");
            postFallbackNotification(ctx, m);
        }
    }

    /**
     * Launch the popup for the oldest queued entry (FIFO). Mission
     * entries whose mission is done or gone are dropped and the
     * next one is tried; routine entries whose routine is done or
     * gone are dropped the same way (v0.9). Called when no popup
     * is on screen. Returns true when a popup actually launched.
     * Never launches over the lock screen — a locked phone keeps
     * its entries queued for the unlock/app-open path.
     */
    public static boolean launchHeadPopup(Context ctx) {
        if (isDeviceLocked(ctx)) return false;
        for (int tries = 0; tries < 5; tries++) {
            PendingQueue.Entry head = PendingQueue.peek(ctx);
            if (head == null) return false;
            if (head.isRoutine()) {
                RoutineStore.Routine r =
                        new RoutineStore(ctx).loadById(head.routineId);
                if (r == null
                        || RoutineStore.STATE_DONE.equals(r.state)) {
                    PendingQueue.removeRoutine(ctx, head.routineId);
                    continue;
                }
                Intent popup = new Intent(ctx, OverlayActivity.class);
                popup.putExtra(OverlayActivity.EXTRA_ROUTINE_ID, r.id);
                popup.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(popup);
                return true;
            }
            Mission m = new MissionStore(ctx).loadById(head.missionId);
            if (m == null || m.done) {
                PendingQueue.remove(ctx, head.missionId);
                continue;
            }
            if (head.doingCheck && !Doing.isInDoingMode(m.doingUntilMillis)) {
                PendingQueue.remove(ctx, head.missionId);
                continue;
            }
            Intent popup = new Intent(ctx, OverlayActivity.class);
            popup.putExtra(AlarmScheduler.EXTRA_MISSION_ID, m.id);
            if (head.doingCheck) {
                popup.putExtra(AlarmScheduler.EXTRA_DOING_CHECK, true);
            }
            popup.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(popup);
            return true;
        }
        return false;
    }

    private void postFallbackNotification(Context ctx, Mission m) {
        NotificationManager nm =
                (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        ensureChannel(nm);
        Intent open = new Intent(ctx, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(ctx, (int) m.id, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Mission due")
                .setContentText(m.title)
                .setContentIntent(pi)
                .setAutoCancel(true)
                // v0.8 §4: actionable from the notification itself —
                // and from a Galaxy Watch mirroring it.
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.checkbox_on_background,
                        "Done", actionIntent(ctx, m.id,
                                NotificationActionReceiver.ACTION_DONE)).build())
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_recent_history,
                        "Snooze 1h", actionIntent(ctx, m.id,
                                NotificationActionReceiver.ACTION_SNOOZE)).build())
                .build();
        nm.notify((int) m.id, n);
    }

    /** PendingIntent for a notification action (Done / Snooze). */
    private static PendingIntent actionIntent(Context ctx, long missionId,
                                              String action) {
        Intent i = new Intent(ctx, NotificationActionReceiver.class);
        i.setAction(action);
        i.putExtra(NotificationActionReceiver.EXTRA_MISSION_ID, missionId);
        int code = (int) missionId
                + (NotificationActionReceiver.ACTION_DONE.equals(action)
                        ? 4_000_000 : 5_000_000);
        return PendingIntent.getBroadcast(ctx, code, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /**
     * Ongoing "Mission waiting" notification (v0.4). Posted when a popup
     * is backgrounded without an answer (e.g. the user swiped Home —
     * the one dismissal no normal app can block), or when a mission
     * fires while another popup is on screen (v0.5 M2). Tapping it
     * re-opens the app, which brings the pending popup straight back.
     * It is ongoing (not swipe-dismissable) until the mission is answered.
     */
    public static void postPendingNotification(Context ctx, Mission m) {
        NotificationManager nm =
                (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        ensureChannel(nm);
        Intent open = new Intent(ctx, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(ctx,
                (int) m.id + PENDING_NOTIF_ID_OFFSET, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Mission waiting")
                .setContentText("Tap to answer: " + m.title)
                .setContentIntent(pi)
                .setOngoing(true)
                .setAutoCancel(false)
                // v0.8 §4: same actions as the fallback notification.
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.checkbox_on_background,
                        "Done", actionIntent(ctx, m.id,
                                NotificationActionReceiver.ACTION_DONE)).build())
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_recent_history,
                        "Snooze 1h", actionIntent(ctx, m.id,
                                NotificationActionReceiver.ACTION_SNOOZE)).build())
                .build();
        nm.notify((int) m.id + PENDING_NOTIF_ID_OFFSET, n);
    }

    /** Cancel the ongoing "Mission waiting" notification for a mission
     * (and the locked "Mission pending" one, if it was posted). */
    public static void cancelPendingNotification(Context ctx, long missionId) {
        NotificationManager nm =
                (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        nm.cancel((int) missionId + PENDING_NOTIF_ID_OFFSET);
        nm.cancel((int) missionId + LOCKED_NOTIF_ID_OFFSET);
    }

    /**
     * "Mission pending" notification (v0.5 M3, Q4 reversed): posted
     * when a mission fires while the phone is locked. Deliberately
     * title-free — nothing about the mission is visible on the lock
     * screen. Tapping it opens the app, which reopens the pending
     * card via the M2 reopen-on-return path. Not ongoing: the FIFO
     * queue owns recovery even if it is swiped away.
     */
    public static void postLockedNotification(Context ctx, Mission m) {
        NotificationManager nm =
                (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        ensureChannel(nm);
        Intent open = new Intent(ctx, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(ctx,
                (int) m.id + LOCKED_NOTIF_ID_OFFSET, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Mission pending")
                .setContentText("Unlock to see it")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        nm.notify((int) m.id + LOCKED_NOTIF_ID_OFFSET, n);
    }

    /** Lock-aware waiting notification: the title-free locked variant
     * on a locked phone, the normal "Mission waiting" one otherwise.
     * Used wherever a popup is backgrounded or re-posted after a
     * reboot (OverlayActivity.onPause, AlarmRescheduler). */
    public static void postWaitingNotification(Context ctx, Mission m) {
        if (isDeviceLocked(ctx)) postLockedNotification(ctx, m);
        else postPendingNotification(ctx, m);
    }

    private static void ensureChannel(NotificationManager nm) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Missions", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Mission reminders");
            nm.createNotificationChannel(ch);
        }
    }
}
