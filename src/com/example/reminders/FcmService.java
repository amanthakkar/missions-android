package com.example.reminders;

import android.content.Context;
import android.util.Log;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Map;

/**
 * FCM message receiver (v0.7). Declared in the manifest with the
 * MESSAGING_EVENT filter (default priority, so it wins over the
 * firebase-messaging base service's -500 entry).
 *
 * Data-only messages are delivered to onMessageReceived even when
 * the app is in the background or the process is dead (FCM wakes
 * it) — that is why Anton's side sends data messages, never a
 * notification payload. Handling:
 *  - type=mission: upsert the mission by its mission_id (create
 *    when new, update title/due/list/details when known) and
 *    schedule its local alarm. The local alarm remains the primary
 *    scheduler; FCM never owns exact timing. The upsert is
 *    idempotent by sheetId + due, so a redelivered message is a
 *    harmless re-save.
 *  - type=cancel: cancel the mission's alarms and mark it done
 *    with a `cancelled` event (kept on the list, never deleted).
 *  - anything else: ignored (logged).
 *
 * Token rotation arrives via onNewToken and is delivered to the
 * Worker by Fcm.
 */
public class FcmService extends FirebaseMessagingService {
    private static final String TAG = "FcmService";

    @Override
    public void onCreate() {
        // v0.7.1: Firebase is initialised lazily now (no auto
        // provider), so a push that wakes a dead process must init
        // it first — before the base class touches FirebaseMessaging.
        FirebaseInit.ensureInitialized(this);
        super.onCreate();
    }

    @Override
    public void onMessageReceived(RemoteMessage message) {
        Map<String, String> data = message.getData();
        if (data == null || data.isEmpty()) {
            Log.i(TAG, "FCM message with no data — ignored");
            return;
        }
        FcmPayload.MissionUpsert up = FcmPayload.parse(data);
        if (up == null) {
            Log.i(TAG, "FCM non-mission data message — ignored");
            ActivityLog.log(this, "FCM: ignored a non-mission message");
            return;
        }
        if (up.isCancel) {
            cancelMission(this, up.missionId);
            return;
        }
        upsertMission(this, up);
    }

    @Override
    public void onNewToken(String token) {
        Log.i(TAG, "FCM token rotated — delivering to the Worker");
        Fcm.registerToken(this, token);
    }

    private void upsertMission(Context ctx, FcmPayload.MissionUpsert up) {
        MissionStore store = new MissionStore(ctx);
        Mission m = up.missionId != null
                ? store.loadBySheetId(up.missionId) : null;
        if (m == null) {
            m = new Mission(store.nextId(),
                    up.title != null ? up.title : "Mission",
                    up.dueMillis);
            m.sheetId = up.missionId;
            m.list = up.list;
            m.details = up.details;
            store.save(m, "created", "anton",
                    Outbox.payloadStr("via", "fcm"));
            Log.i(TAG, "FCM: created mission '" + m.title + "'");
        } else {
            if (up.title != null) m.title = up.title;
            if (up.dueMillis > 0) m.dueMillis = up.dueMillis;
            if (up.list != null) m.list = up.list;
            if (up.details != null) m.details = up.details;
            m.done = false;
            m.failed = false;
            store.save(m, "updated", "anton",
                    Outbox.payloadStr("via", "fcm"));
            Log.i(TAG, "FCM: updated mission '" + m.title + "'");
        }
        AlarmScheduler.schedule(ctx, m);
        ActivityLog.log(ctx, "FCM: mission '" + m.title
                + "' received — alarm set");
    }

    private void cancelMission(Context ctx, String missionId) {
        MissionStore store = new MissionStore(ctx);
        Mission m = store.loadBySheetId(missionId);
        if (m == null) {
            Log.i(TAG, "FCM cancel for unknown mission " + missionId);
            return;
        }
        m.done = true;
        m.doingUntilMillis = 0;
        m.deferredUntilMillis = 0;
        AlarmScheduler.cancel(ctx, m.id);
        AlarmScheduler.cancelDoingCheck(ctx, m.id);
        AlarmScheduler.cancelDefer(ctx, m.id);
        store.save(m, "cancelled", "anton",
                Outbox.payloadStr("via", "fcm"));
        ActivityLog.log(ctx, "FCM: mission '" + m.title + "' cancelled");
        Log.i(TAG, "FCM: cancelled mission '" + m.title + "'");
    }
}
