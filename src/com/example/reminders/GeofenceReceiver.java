package com.example.reminders;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.google.android.gms.location.Geofence;
import com.google.android.gms.location.GeofencingEvent;

/**
 * Home-geofence transitions (v0.8 §3). ENTER records the entry
 * time and schedules the delayed arrival check (entry + the
 * configured 10–15 min delay); EXIT clears the entry time so a
 * drive-by never fires the routine. This receiver never pops a
 * routine itself — the dwell + cooldown decision happens in
 * RoutineReceiver when the delayed alarm fires.
 */
public class GeofenceReceiver extends BroadcastReceiver {
    private static final String TAG = "GeofenceReceiver";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        GeofencingEvent event = GeofencingEvent.fromIntent(intent);
        if (event == null) return;
        if (event.hasError()) {
            Log.w(TAG, "geofencing error: " + event.getErrorCode());
            return;
        }
        int transition = event.getGeofenceTransition();
        long now = System.currentTimeMillis();
        if (transition == Geofence.GEOFENCE_TRANSITION_ENTER) {
            if (!Prefs.arrivalEnabled(ctx)) {
                Log.i(TAG, "arrival routine disabled — entry ignored");
                return;
            }
            Prefs.setHomeEntryMillis(ctx, now);
            long fireAt = now + Prefs.arrivalDelayMin(ctx) * 60_000L;
            AlarmScheduler.scheduleArrivalCheck(ctx, fireAt);
            ActivityLog.log(ctx, "Arrived home — walkthrough check in "
                    + Prefs.arrivalDelayMin(ctx) + " min");
            Log.i(TAG, "home ENTER — arrival check scheduled");
        } else if (transition == Geofence.GEOFENCE_TRANSITION_EXIT) {
            Prefs.setHomeEntryMillis(ctx, 0);
            AlarmScheduler.cancelArrivalCheck(ctx);
            Log.i(TAG, "home EXIT — entry cleared");
        }
    }
}
