package com.example.reminders;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Pure-Java sync logic for the Cloudflare Worker relay (v0.5 M4).
 * No Android imports — host-testable (test/WorkerSyncTest.java).
 * The Android HTTP transport lives in WorkerSyncClient; this class
 * owns only the parts that must never be wrong: event serialisation,
 * the token header, ack parsing, and the revision-wins rule (§4.4).
 *
 * Sync states (§3 R12, §4.2): saved locally -> uploaded -> received
 * -> processed by Anton. HTTP 200 from the Worker is "uploaded",
 * never "processed": processed means Anton consumed the event
 * through the mailbox and recorded the outcome, which only arrives
 * via an ack on GET /sync. Until the ack path is live the app shows
 * "uploaded — waiting for Anton".
 */
public final class WorkerSync {
    private WorkerSync() {}

    /** Sync state labels shown in Diagnostics / the list. */
    public static final int STATE_LOCAL_ONLY = 0;
    public static final int STATE_UPLOADED = 1;
    public static final int STATE_RECEIVED = 2;
    public static final int STATE_PROCESSED = 3;

    /** Honest label for an event's sync state. processed=true only
     * when an ack for that event arrived from Anton's side. */
    public static String stateLabel(boolean uploaded, boolean acked) {
        if (acked) return "processed by Anton";
        if (uploaded) return "uploaded — waiting for Anton";
        return "saved locally";
    }

    /** A Worker URL is configured only when it looks like an https
     * workers.dev (or custom-domain) URL. Empty = not configured. */
    public static boolean isValidWorkerUrl(String url) {
        if (url == null) return false;
        String u = url.trim();
        return u.startsWith("https://") && u.length() > "https://".length()
                && !u.contains(" ");
    }

    /** Per-device token: generated once on first M4 run, stored in
     * SharedPreferences, shown in Diagnostics for one-time
     * allow-listing. Revocation = removing it from the Worker's
     * APP_TOKENS list. No Google credential ever lives in the app. */
    public static String newDeviceToken() {
        return UUID.randomUUID().toString();
    }

    public static String eventsUrl(String base) {
        return stripTrailingSlash(base) + "/events";
    }

    public static String syncUrl(String base, long sinceSeq) {
        return stripTrailingSlash(base) + "/sync?since=" + sinceSeq;
    }

    public static String missionsUrl(String base) {
        return stripTrailingSlash(base) + "/missions";
    }

    public static String potentialsUrl(String base) {
        return stripTrailingSlash(base) + "/potentials";
    }

    /** v0.7: POST /fcm-token {device_token, fcm_token} (app-authed). */
    public static String fcmTokenUrl(String base) {
        return stripTrailingSlash(base) + "/fcm-token";
    }

    /** v0.7: GET /fcm-tokens (Anton-authed, lists registered tokens). */
    public static String fcmTokensUrl(String base) {
        return stripTrailingSlash(base) + "/fcm-tokens";
    }

    /** v0.8: POST /voice?event_id=…&mission_id=…&duration_sec=…
     * (raw audio/3gp bytes, device-token authed). */
    public static String voiceUrl(String base, String eventId,
                                  long missionId, long durationSec) {
        return stripTrailingSlash(base) + "/voice?event_id=" + eventId
                + "&mission_id=" + missionId
                + "&duration_sec=" + durationSec;
    }

    /** v0.8: GET /voice/:event_id (Anton-authed) — not callable
     * from the app (no Anton token on device); kept for parity
     * with the Worker contract. */
    public static String voiceGetUrl(String base, String eventId) {
        return stripTrailingSlash(base) + "/voice/" + eventId;
    }

    /** v0.8: GET /monitors (device-token authed). */
    public static String monitorsUrl(String base) {
        return stripTrailingSlash(base) + "/monitors";
    }

    private static String stripTrailingSlash(String base) {
        String b = base.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        return b;
    }

    /** Serialise one outbox event for POST /events. The client UUID
     * event_id is the idempotency key the Worker deduplicates on. */
    public static String eventJson(MissionEvent e) {
        StringBuilder sb = new StringBuilder("{");
        sb.append(OutboxPolicy.pair("event_id", e.eventId));
        sb.append(",").append(OutboxPolicy.pairLong("mission_id", e.missionId));
        if (e.occurrenceId != null) {
            sb.append(",").append(OutboxPolicy.pair("occurrence_id", e.occurrenceId));
        }
        sb.append(",").append(OutboxPolicy.pair("type", e.type));
        sb.append(",").append(OutboxPolicy.pair("actor", e.actor));
        sb.append(",").append(OutboxPolicy.pairLong("client_time", e.clientTime));
        sb.append(",").append("\"payload\":");
        sb.append(e.payload == null ? "null" : e.payload);
        sb.append("}");
        return sb.toString();
    }

    /** POST /events body: {"device_token":"…","events":[…]}. */
    public static String eventsPayload(String deviceToken, List<MissionEvent> events) {
        StringBuilder sb = new StringBuilder("{");
        sb.append(OutboxPolicy.pair("device_token", deviceToken));
        sb.append(",\"events\":[");
        for (int i = 0; i < events.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(eventJson(events.get(i)));
        }
        sb.append("]}");
        return sb.toString();
    }

    /**
     * Parse the ack list from a GET /sync response. Accepts
     * {"acks":["id",…]} or {"acknowledged":["id",…]}. Returns the
     * event ids Anton confirmed. Parsing is deliberately tolerant
     * and string-scanning (no JSON library in the manual pipeline);
     * it looks for the acks array only.
     */
    public static List<String> parseAcks(String json) {
        List<String> out = new ArrayList<String>();
        if (json == null) return out;
        int key = json.indexOf("\"acks\"");
        if (key < 0) key = json.indexOf("\"acknowledged\"");
        if (key < 0) return out;
        int open = json.indexOf('[', key);
        int close = open < 0 ? -1 : json.indexOf(']', open);
        if (open < 0 || close < 0) return out;
        String inner = json.substring(open + 1, close);
        for (String part : inner.split(",")) {
            String t = part.trim();
            if (t.startsWith("\"") && t.endsWith("\"") && t.length() >= 2) {
                out.add(t.substring(1, t.length() - 1));
            }
        }
        return out;
    }

    /** Server sequence from a GET /sync response: {"seq":123,…}.
     * Returns -1 when absent/unparseable (caller keeps its seq). */
    public static long parseSeq(String json) {
        if (json == null) return -1;
        int key = json.indexOf("\"seq\"");
        if (key < 0) return -1;
        int colon = json.indexOf(':', key);
        if (colon < 0) return -1;
        int i = colon + 1;
        while (i < json.length() && (json.charAt(i) == ' ' || json.charAt(i) == '\t')) i++;
        int j = i;
        while (j < json.length() && Character.isDigit(json.charAt(j))) j++;
        if (j == i) return -1;
        try {
            return Long.parseLong(json.substring(i, j));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Revision-wins rule (§4.4): the phone applies remote state only
     * when the incoming revision is newer than its own, and local
     * unacknowledged events ALWAYS win over an older remote snapshot.
     * Returns true when the remote change may be applied.
     */
    public static boolean applyRemote(long localRevision, long remoteRevision,
                                      boolean hasUnacknowledgedLocalEvents) {
        if (hasUnacknowledgedLocalEvents) return false;
        return remoteRevision > localRevision;
    }

    /**
     * Ack handling order (delete-on-ack contract, v0.6.1): for each
     * acked event id, markAcknowledged FIRST, then — once all acks
     * are marked — deleteAcknowledgedVoiceFiles. The two calls must
     * never be reordered: deleting before marking would drop files
     * whose events were never recorded as acknowledged.
     * Returns the acked ids in the order they must be marked.
     */
    public static List<String> ackMarkOrder(List<String> ackedEventIds) {
        return new ArrayList<String>(ackedEventIds);
    }
}
