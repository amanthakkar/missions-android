package com.example.reminders;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/**
 * Home-routine alarms (v0.8 §3). One receiver for both routines:
 *
 * - Night (daily 9 PM, AlarmScheduler.scheduleNightRoutine): one
 *   popup per calendar day (dedup via RoutineEngine), then
 *   re-schedules itself for the next night. The checklist template
 *   comes from Profile settings.
 * - Arrival (one-shot, scheduled by GeofenceReceiver on ENTER):
 *   the dwell + cooldown decision from RoutineEngine — a drive-by
 *   or a repeat within the cooldown is recorded as suppressed
 *   (visible in Profile history) instead of popping.
 *
 * The popup launches OverlayActivity in routine mode. When the
 * phone is locked or the overlay permission is missing, a
 * notification is posted instead ("Home routine ready — tap to
 * run it") AND the routine is queued in the FIFO PendingQueue
 * (v0.9): unlocking or opening the app reopens it through the
 * same path as a fired mission. Tapping the notification opens
 * the popup once unlocked. Routines never fire while driving —
 * there is no driving inference in this build, so the arrival
 * check only fires after the dwell; the changelog says so plainly.
 */
public class RoutineReceiver extends BroadcastReceiver {
    private static final String TAG = "RoutineReceiver";
    private static final String CHANNEL_ID = "missions-routines";
    private static final int ROUTINE_NOTIF_ID = 800_001;

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String kind = intent.getStringExtra(AlarmScheduler.EXTRA_ROUTINE_KIND);
        if (kind == null) kind = RoutineStore.KIND_NIGHT;
        long now = System.currentTimeMillis();
        if (RoutineStore.KIND_NIGHT.equals(kind)) {
            onNight(ctx, now);
        } else if (RoutineStore.KIND_ARRIVAL.equals(kind)) {
            onArrival(ctx, now);
        }
    }

    private void onNight(Context ctx, long now) {
        // Re-arm for tomorrow first — the run below must never
        // lose tomorrow's alarm even if it throws.
        AlarmScheduler.scheduleNightRoutine(ctx,
                AlarmScheduler.nextNightRunMillis(now));
        if (!Prefs.nightEnabled(ctx)) return;
        RoutineStore store = new RoutineStore(ctx);
        long lastFired = store.lastFiredMillis(RoutineStore.KIND_NIGHT);
        if (RoutineEngine.isDuplicateNightRun(now, lastFired)) {
            Log.i(TAG, "night routine already ran today — deduped");
            return;
        }
        String[] labels = Prefs.nightChecklist(ctx);
        String id = store.create(RoutineStore.KIND_NIGHT,
                "Nightly pass", "9 PM daily", labels);
        if (id == null) return;
        store.markFired(id);
        // v0.9: the log line is written AFTER the show decision,
        // and only claims a popup when one actually showed. When
        // the popup cannot show, the routine is queued in the FIFO
        // PendingQueue (same path as missions) so unlocking / opening
        // the app brings it back — it no longer dies as a drawer
        // notification nobody taps.
        if (showRoutine(ctx, id, RoutineStore.KIND_NIGHT,
                "Nightly pass — tap to run it")) {
            ActivityLog.log(ctx, "Nightly routine — popup shown");
        } else {
            ActivityLog.log(ctx, "Nightly routine — queued, "
                    + "notification posted (locked / overlay not granted)");
        }
    }

    private void onArrival(Context ctx, long now) {
        if (!Prefs.arrivalEnabled(ctx)) return;
        RoutineStore store = new RoutineStore(ctx);
        long entry = Prefs.homeEntryMillis(ctx);
        if (entry <= 0) {
            // The owner left before the delay elapsed (EXIT clears
            // the entry) — a drive-by, not a genuine arrival.
            store.recordSuppressed(RoutineStore.KIND_ARRIVAL,
                    "home geofence enter", "Left before the delay elapsed.");
            return;
        }
        long lastFired = Prefs.lastArrivalFireMillis(ctx);
        RoutineEngine.ArrivalInput in = new RoutineEngine.ArrivalInput();
        in.entryMillis = entry;
        in.lastSeenInsideMillis = 0;
        in.lastFiredMillis = lastFired;
        in.nowMillis = now;
        in.delayMillis = Prefs.arrivalDelayMin(ctx) * 60_000L;
        RoutineEngine.ArrivalDecision d = RoutineEngine.decideArrival(in);
        if (!d.fire) {
            store.recordSuppressed(RoutineStore.KIND_ARRIVAL,
                    "home geofence enter", d.suppressedReason);
            Log.i(TAG, "arrival suppressed: " + d.suppressedReason);
            return;
        }
        String[] labels = Prefs.nightChecklist(ctx);
        String id = store.create(RoutineStore.KIND_ARRIVAL,
                "Arrival walkthrough", "home geofence enter", labels);
        if (id == null) return;
        store.markFired(id);
        Prefs.setLastArrivalFireMillis(ctx, now);
        // v0.9: same honest-log + queue-on-fallback as the nightly
        // pass (see onNight).
        if (showRoutine(ctx, id, RoutineStore.KIND_ARRIVAL,
                "Welcome home — tap to run the walkthrough")) {
            ActivityLog.log(ctx, "Arrival walkthrough — popup shown");
        } else {
            ActivityLog.log(ctx, "Arrival walkthrough — queued, "
                    + "notification posted (locked / overlay not granted)");
        }
    }

    /** Popup when possible, notification + FIFO queue otherwise
     * (locked / no overlay permission). Returns true when the
     * popup actually launched. */
    private boolean showRoutine(Context ctx, String routineId, String kind,
                                String notifText) {
        if (!AlarmReceiver.isDeviceLocked(ctx)
                && android.provider.Settings.canDrawOverlays(ctx)) {
            Intent popup = new Intent(ctx, OverlayActivity.class);
            popup.putExtra(OverlayActivity.EXTRA_ROUTINE_ID, routineId);
            popup.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                ctx.startActivity(popup);
                return true;
            } catch (Exception e) {
                Log.w(TAG, "routine popup failed, falling back: " + e);
            }
        }
        // v0.9: queue the routine the same way a fired mission
        // queues — reopenPendingPopup / UnlockReceiver bring it
        // back on unlock or app-open, oldest first.
        PendingQueue.enqueueRoutine(ctx, routineId, kind);
        NotificationManager nm = (NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Home routines",
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Arrival and nightly home routines");
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(ctx, OverlayActivity.class);
        open.putExtra(OverlayActivity.EXTRA_ROUTINE_ID, routineId);
        PendingIntent pi = PendingIntent.getActivity(ctx, ROUTINE_NOTIF_ID,
                open, PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("Home routine")
                .setContentText(notifText)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        nm.notify(ROUTINE_NOTIF_ID, n);
        return false;
    }
}
