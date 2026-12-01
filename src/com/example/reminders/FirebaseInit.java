package com.example.reminders;

import android.content.Context;
import android.util.Log;

import com.google.firebase.FirebaseApp;

/**
 * Lazy Firebase initialisation (v0.7.1).
 *
 * v0.7 let the FirebaseInitProvider auto-initialise Firebase at
 * process start (initOrder 100, before any app code ran). That
 * build crashed on launch on the phone and never opened again;
 * every other launch-path component was verified sound on the
 * shipped APK — manifest complete, all 15 declared components
 * present in the dex, all Firebase init-path classes linkable,
 * DB v2->v3 migration valid and guarded, MainActivity /
 * OverlayActivity launch code exception-guarded, no missing-class
 * warnings from d8 — so the provider is the prime suspect: a
 * throw inside FirebaseApp initialisation at that point kills
 * the process before the first frame, and clearing the cache
 * cannot help (the provider runs on every process start).
 *
 * v0.7.1 removes the provider from the manifest and initialises
 * Firebase lazily, on a background thread, only when push is
 * actually needed:
 *  - Fcm.registerToken (app start) — token fetch.
 *  - FcmService.onCreate — a push woke a dead process.
 * A failure here is recorded and retried next time; it can never
 * block the app from opening again. Push delivery is unchanged:
 * the receiver / services / ComponentDiscoveryService entries
 * stay declared in the manifest.
 */
public final class FirebaseInit {
    private static final String TAG = "FirebaseInit";
    private static volatile boolean ok = false;

    private FirebaseInit() {}

    /** Initialise the default FirebaseApp if needed. Never throws
     * (catches Throwable — an Error here must not kill the caller
     * either). Returns true when Firebase is usable. Retries on
     * every call until it succeeds. */
    public static synchronized boolean ensureInitialized(Context ctx) {
        if (ok) return true;
        try {
            FirebaseApp app = FirebaseApp.initializeApp(
                    ctx.getApplicationContext());
            ok = app != null;
            if (ok) {
                Log.i(TAG, "Firebase initialised lazily");
            } else {
                Log.w(TAG, "FirebaseApp.initializeApp returned null "
                        + "(google-services values missing?)");
            }
        } catch (Throwable t) {
            ok = false;
            Log.w(TAG, "Firebase lazy init failed (push disabled, "
                    + "retry next time): " + t);
        }
        return ok;
    }

    /** True once lazy init has succeeded in this process. */
    public static boolean isInitialized() {
        return ok;
    }
}
