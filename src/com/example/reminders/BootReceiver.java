package com.example.reminders;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Re-arms alarms after the phone restarts, the app updates, or the
 * clock changes (v0.5 M2). Android clears all alarms on reboot, so
 * without this every due alarm would silently vanish. Missions whose
 * due time passed while the phone was off are marked missed
 * (MissedMissions) instead of all firing at once.
 *
 * This receiver never launches an activity — after a reboot the app
 * cannot start activities from the background. It only re-schedules
 * alarms; popups fire through the normal AlarmReceiver path.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        boolean afterReboot = Intent.ACTION_BOOT_COMPLETED.equals(action);
        AlarmRescheduler.Result r = AlarmRescheduler.rescheduleAll(ctx, afterReboot);
        // v0.8 §3: routines survive a reboot too — re-arm the nightly
        // alarm and re-register the home geofence (Android clears
        // both on reboot).
        if (Prefs.nightEnabled(ctx)) {
            AlarmScheduler.scheduleNightRoutine(ctx,
                    AlarmScheduler.nextNightRunMillis(
                            System.currentTimeMillis()));
        }
        if (Prefs.arrivalEnabled(ctx)) {
            GeofenceHelper.registerHomeGeofence(ctx);
        }
        if (afterReboot) {
            ActivityLog.log(ctx, "Phone restarted — alarms rescheduled: "
                    + r.dueScheduled + " due, " + r.doingScheduled
                    + " Doing checks, " + r.deferScheduled + " deferred, "
                    + r.missedMarked + " missed while off");
        }
    }
}
