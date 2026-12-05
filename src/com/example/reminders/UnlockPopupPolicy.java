package com.example.reminders;

/**
 * Unlock-triggered popup decision (v0.9, scope 2). Pure Java —
 * host-testable. Decides whether unlocking the phone should
 * surface the head of the FIFO popup queue right now.
 *
 * The rule: launch only when there is something queued, the phone
 * is actually unlocked, the overlay grant exists (background
 * activity launch needs SYSTEM_ALERT_WINDOW), and Do Not Disturb
 * is not suppressing the head entry. When any of those fails the
 * notification stays the way back in — and opening the app still
 * reopens the popup from MainActivity.onResume, which is a
 * foreground launch and needs no overlay grant.
 */
public final class UnlockPopupPolicy {
    private UnlockPopupPolicy() {}

    public static boolean shouldLaunchOnUnlock(boolean queueNonEmpty,
                                               boolean locked,
                                               boolean overlayGranted,
                                               boolean dndSuppressesHead) {
        return queueNonEmpty && !locked && overlayGranted
                && !dndSuppressesHead;
    }
}
