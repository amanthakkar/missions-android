package com.example.reminders;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.google.firebase.messaging.FirebaseMessaging;

import com.google.android.gms.tasks.OnCompleteListener;
import com.google.android.gms.tasks.Task;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * FCM push registration (v0.7, app side only). FirebaseApp is
 * initialised LAZILY by FirebaseInit (v0.7.1 — the auto
 * FirebaseInitProvider at process start is gone; it was the prime
 * suspect in the v0.7 launch crash) from
 * res/values/google-services.xml (generated from google-services.json
 * — project your-firebase-project, package com.example.reminders).
 *
 *  - registerToken(ctx): called on app start (MainActivity.onCreate).
 *    Fetches the token on a background thread and delivers it to the
 *    missions-sync Worker (POST /fcm-token) so Anton's side can push
 *    new/updated missions later. A failed fetch is recorded and
 *    retried on the next start; it never blocks the app.
 *  - registerToken(ctx, token): called from FcmService.onNewToken
 *    when Firebase rotates the token.
 *  - statusText(ctx): Diagnostics row — registered time, or the
 *    last failure.
 *
 * No Firebase console work is needed from User. The Worker endpoint
 * is app-authed (device token) like /events; the token list is
 * readable only with the Anton token (GET /fcm-tokens).
 */
public final class Fcm {
    private static final String TAG = "Fcm";
    private static final String PREFS = "worker_sync";
    private static final String KEY_FCM_TOKEN = "fcm_token";
    private static final String KEY_FCM_REGISTERED_AT = "fcm_registered_at";
    private static final String KEY_FCM_ERROR = "fcm_error";

    private Fcm() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Fetch the current token and deliver it to the Worker.
     * Background thread; never throws, never blocks the UI. */
    public static void registerToken(final Context ctx) {
        new Thread(new Runnable() {
            @Override public void run() {
                // v0.7.1: Firebase is lazy now — initialise it here
                // first. A failure disables push only; the app
                // itself is unaffected and this retries next start.
                if (!FirebaseInit.ensureInitialized(ctx)) {
                    prefs(ctx).edit()
                            .putString(KEY_FCM_ERROR,
                                    "Firebase init failed — push disabled, "
                                    + "retry next start").apply();
                    return;
                }
                try {
                    FirebaseMessaging.getInstance().getToken()
                            .addOnCompleteListener(new OnCompleteListener<String>() {
                                @Override public void onComplete(Task<String> task) {
                                    if (!task.isSuccessful() || task.getResult() == null) {
                                        String msg = task.getException() == null
                                                ? "token fetch failed"
                                                : String.valueOf(task.getException().getMessage());
                                        Log.w(TAG, "FCM token fetch failed: " + msg);
                                        prefs(ctx).edit()
                                                .putString(KEY_FCM_ERROR, msg).apply();
                                        return;
                                    }
                                    deliverToken(ctx, task.getResult());
                                }
                            });
                } catch (Exception e) {
                    Log.w(TAG, "FCM registerToken failed: " + e);
                    prefs(ctx).edit()
                            .putString(KEY_FCM_ERROR, String.valueOf(e.getMessage()))
                            .apply();
                }
            }
        }).start();
    }

    /** Deliver a known token (FcmService.onNewToken). */
    public static void registerToken(final Context ctx, final String token) {
        if (token == null || token.isEmpty()) return;
        new Thread(new Runnable() {
            @Override public void run() {
                deliverToken(ctx, token);
            }
        }).start();
    }

    /** Store the token locally, then POST it to the Worker when a
     * Worker URL is configured. Runs on a background thread. */
    private static void deliverToken(Context ctx, String token) {
        SharedPreferences p = prefs(ctx);
        String previous = p.getString(KEY_FCM_TOKEN, null);
        p.edit().putString(KEY_FCM_TOKEN, token).apply();
        if (!WorkerSyncClient.isConfigured(ctx)) {
            Log.i(TAG, "FCM token stored locally — no Worker URL yet, "
                    + "delivery waits for configuration");
            return;
        }
        if (token.equals(previous)
                && p.getLong(KEY_FCM_REGISTERED_AT, 0) > 0) {
            // Already delivered and unchanged — nothing to do.
            return;
        }
        try {
            boolean ok = WorkerSyncClient.registerFcmToken(ctx, token);
            if (ok) {
                p.edit()
                        .putLong(KEY_FCM_REGISTERED_AT,
                                System.currentTimeMillis())
                        .remove(KEY_FCM_ERROR)
                        .apply();
                Log.i(TAG, "FCM token delivered to the Worker");
            } else {
                p.edit().putString(KEY_FCM_ERROR,
                        "Worker rejected the token (check /health)").apply();
            }
        } catch (Exception e) {
            Log.w(TAG, "FCM token delivery failed: " + e);
            p.edit().putString(KEY_FCM_ERROR,
                    String.valueOf(e.getMessage())).apply();
        }
    }

    /** Human-readable FCM state for Diagnostics. */
    public static String statusText(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String token = p.getString(KEY_FCM_TOKEN, null);
        long at = p.getLong(KEY_FCM_REGISTERED_AT, 0);
        String err = p.getString(KEY_FCM_ERROR, null);
        if (token == null) {
            return err == null
                    ? "Not registered yet — opens with the app"
                    : "Not registered: " + err;
        }
        if (at > 0) {
            String when = new SimpleDateFormat("MMM d, h:mm a",
                    Locale.US).format(new Date(at));
            return "Registered with the Worker — " + when;
        }
        if (!WorkerSyncClient.isConfigured(ctx)) {
            return "Token fetched — Worker URL not set yet, delivery pending";
        }
        return err == null
                ? "Token fetched — delivery pending"
                : "Token fetched — delivery failed: " + err;
    }
}
