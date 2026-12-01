package com.example.reminders;

import java.util.Map;

/**
 * FCM data-message parsing (v0.7). Pure Java — no Android imports,
 * host-testable (test/FcmPayloadTest.java). The Android side
 * (FcmService) hands it RemoteMessage.getData(); this class decides
 * whether the message is a mission upsert or a cancellation, and
 * pulls the fields out. Anything else is ignored (null).
 *
 * Contract (Anton's side sends data-only messages — never a
 * notification payload, so onMessageReceived always runs):
 *   type=mission  mission_id, title, due (epoch millis), list, details
 *   type=cancel   mission_id
 * `due` missing/unparseable means no deadline (0). A message
 * without a title is still accepted — the title falls back to
 * "Mission" on the Android side.
 */
public final class FcmPayload {
    private FcmPayload() {}

    public static final class MissionUpsert {
        /** Sheet-style mission id (e.g. "m-..."), or null. */
        public String missionId;
        public String title;
        public long dueMillis;
        public String list;
        public String details;
        public boolean isCancel;
    }

    /** Parse a data-message map. Null when it is not a mission
     * message (wrong/missing type, or a cancel without a mission
     * id). Never throws. */
    public static MissionUpsert parse(Map<String, String> data) {
        if (data == null) return null;
        String type = data.get("type");
        if (type == null) return null;
        if ("cancel".equals(type)) {
            String id = trimOrNull(data.get("mission_id"));
            if (id == null) return null;
            MissionUpsert up = new MissionUpsert();
            up.missionId = id;
            up.isCancel = true;
            return up;
        }
        if (!"mission".equals(type)) return null;
        MissionUpsert up = new MissionUpsert();
        up.missionId = trimOrNull(data.get("mission_id"));
        up.title = trimOrNull(data.get("title"));
        up.list = trimOrNull(data.get("list"));
        up.details = trimOrNull(data.get("details"));
        up.dueMillis = parseLong(data.get("due"));
        up.isCancel = false;
        return up;
    }

    private static String trimOrNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static long parseLong(String s) {
        if (s == null) return 0;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
