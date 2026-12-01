package com.example.reminders;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import com.google.android.gms.location.Geofence;
import com.google.android.gms.location.GeofencingClient;
import com.google.android.gms.location.GeofencingRequest;
import com.google.android.gms.location.LocationServices;

/**
 * Home geofence (v0.8 §3): the arrival routine's trigger.
 * play-services-location 21.3.0, vendored in libs/ (no Gradle).
 *
 * One circular geofence around the home location the owner sets in
 * Profile (captured once from the current location, or typed in).
 * Radius 150 m. ENTER fires GeofenceReceiver, which records the
 * entry time and schedules the delayed check; EXIT clears the entry
 * time. The dwell + cooldown decision lives in RoutineEngine and
 * is evaluated when the delayed alarm fires — the geofence itself
 * never pops a routine directly.
 *
 * Honest limits: geofences need location permission (fine +
 * background on Android 10+) AND Play services on the device. When
 * either is missing, the arrival routine falls back to the manual
 * "I'm home" button in Profile/Home and the settings say so
 * plainly. Registration is re-attempted on boot (BootReceiver) and
 * when the owner enables the routine.
 */
public final class GeofenceHelper {
    private static final String TAG = "GeofenceHelper";

    public static final String GEOFENCE_ID_HOME = "home";
    /** Home geofence radius (m). */
    public static final float HOME_RADIUS_METERS = 150f;

    private GeofenceHelper() {}

    /** True when the app holds fine location (the minimum the
     * geofence API needs). Background location is checked
     * separately by the caller when enabling the routine. */
    public static boolean hasFineLocation(Context ctx) {
        return ctx.checkSelfPermission(
                android.Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasBackgroundLocation(Context ctx) {
        if (Build.VERSION.SDK_INT < 29) return true;
        return ctx.checkSelfPermission(
                android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** Register (or re-register) the home geofence. No-op with a
     * log when there is no home location or no permission — the
     * caller surfaces that state in settings. */
    public static void registerHomeGeofence(Context ctx) {
        if (!Prefs.hasHomeLocation(ctx)) {
            Log.i(TAG, "no home location set — geofence not registered");
            return;
        }
        if (!hasFineLocation(ctx)) {
            Log.i(TAG, "no fine-location permission — geofence not registered");
            return;
        }
        try {
            GeofencingClient client =
                    LocationServices.getGeofencingClient(ctx);
            Geofence fence = new Geofence.Builder()
                    .setRequestId(GEOFENCE_ID_HOME)
                    .setCircularRegion(Prefs.homeLat(ctx), Prefs.homeLng(ctx),
                            HOME_RADIUS_METERS)
                    .setExpirationDuration(Geofence.NEVER_EXPIRE)
                    .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER
                            | Geofence.GEOFENCE_TRANSITION_EXIT)
                    .build();
            GeofencingRequest request = new GeofencingRequest.Builder()
                    .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER)
                    .addGeofence(fence)
                    .build();
            client.addGeofences(request, geofencePendingIntent(ctx))
                    .addOnSuccessListener(new com.google.android.gms.tasks.OnSuccessListener<Void>() {
                        @Override public void onSuccess(Void v) {
                            Log.i(TAG, "home geofence registered");
                        }
                    })
                    .addOnFailureListener(new com.google.android.gms.tasks.OnFailureListener() {
                        @Override public void onFailure(Exception e) {
                            Log.w(TAG, "home geofence failed: " + e);
                        }
                    });
        } catch (Exception e) {
            Log.w(TAG, "registerHomeGeofence failed: " + e);
        }
    }

    /** Remove the home geofence (routine disabled / location off). */
    public static void removeHomeGeofence(Context ctx) {
        try {
            GeofencingClient client =
                    LocationServices.getGeofencingClient(ctx);
            java.util.List<String> ids = new java.util.ArrayList<String>();
            ids.add(GEOFENCE_ID_HOME);
            client.removeGeofences(ids);
        } catch (Exception e) {
            Log.w(TAG, "removeHomeGeofence failed: " + e);
        }
    }

    /** The geofence PendingIntent. FLAG_MUTABLE on API 31+ — the
     * system fills in the transition extras. */
    public static PendingIntent geofencePendingIntent(Context ctx) {
        Intent intent = new Intent(ctx, GeofenceReceiver.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        return PendingIntent.getBroadcast(ctx, 0, intent, flags);
    }
}
