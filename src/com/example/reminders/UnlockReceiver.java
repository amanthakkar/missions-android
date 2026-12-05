package com.example.reminders;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.util.Log;

/**
 * Unlock-triggered popup recovery (v0.9, scope 2). Fires on
 * ACTION_USER_PRESENT — the broadcast Android sends when the
 * keyguard goes away — and surfaces the head of the FIFO popup
 * queue, using the same popup mechanism as the alarm and
 * app-open paths (AlarmReceiver.launchHeadPopup).
 *
 * Why this exists: a mission that fires while the phone is
 * locked only posts the title-free "Mission pending"
 * notification; until v0.9 nothing surfaced the popup on
 * unlock — the owner had to open the app (or tap the
 * notification) for MainActivity.onResume to reopen it. Now the
 * unlock itself brings the popup back, when that is possible:
 * the overlay grant must exist (a background activity launch
 * needs SYSTEM_ALERT_WINDOW) and DND must not be suppressing
 * the head mission. When either fails, nothing is lost — the
 * notification stays, and opening the app still reopens the
 * popup from onResume (a foreground launch, no overlay needed).
 *
 * ACTION_USER_PRESENT is on Android's implicit-broadcast
 * exception list, so this manifest-registered receiver still
 * gets it on API 26+. The receiver never launches over a lock
 * screen: launchHeadPopup re-checks the lock itself.
 */
public class UnlockReceiver extends BroadcastReceiver {
    private static final String TAG = "UnlockReceiver";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null
                || !Intent.ACTION_USER_PRESENT.equals(intent.getAction())) {
            return;
        }
        if (AlarmReceiver.isDeviceLocked(ctx)) return;
        PendingQueue.Entry head = PendingQueue.peek(ctx);
        if (head == null) return;
        if (!Settings.canDrawOverlays(ctx)) {
            Log.i(TAG, "unlock: overlay not granted — popup waits "
                    + "for app-open");
            return;
        }
        boolean dnd = dndSuppressesHead(ctx, head);
        if (!UnlockPopupPolicy.shouldLaunchOnUnlock(true, false, true,
                dnd)) {
            return;
        }
        AlarmReceiver.launchHeadPopup(ctx);
    }

    /** DND suppresses a flexible mission head; routines and hard
     * deadlines have no DND rule, so they never suppress here. */
    private boolean dndSuppressesHead(Context ctx, PendingQueue.Entry head) {
        if (head.isRoutine()) return false;
        Mission m = new MissionStore(ctx).loadById(head.missionId);
        return AlarmReceiver.dndSuppressesPopup(ctx, m);
    }
}
