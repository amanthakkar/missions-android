package com.example.reminders;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Android HTTP transport for the Cloudflare Worker relay (v0.5 M4).
 * Pure logic lives in WorkerSync (host-testable); this class only
 * does the network + the SharedPreferences state. No secrets in the
 * APK: the only credential is the per-device UUID token, generated
 * on first run and revocable server-side (remove from APP_TOKENS).
 * No Google credential ever lives in the app.
 *
 * MIGRATION-SAFE RETIREMENT of the CSV path (deviation from the
 * doc's "delete the CSV path", with reason: the Worker is not
 * deployed yet, so deleting the CSV path now would brick sync):
 * while no Worker URL is configured, the app keeps the existing
 * SheetSync CSV read exactly as-is and Diagnostics says "Worker not
 * configured — using legacy sheet read". Once a Worker URL is set
 * AND the first Worker sync succeeds, the CSV path is permanently
 * disabled via the worker_live flag and Diagnostics shows Worker
 * sync state. Never silently fall back to CSV after the Worker
 * path is live.
 *
 * Sync flow (Outbox.flush -> syncNow):
 *  1. POST /events with due pending events + device token.
 *     2xx -> markSent each accepted event (uploaded, NOT processed).
 *     Failure -> markFailed (OutboxPolicy backoff), event stays.
 *  2. GET /sync?since=<seq> -> acks + remote events.
 *     For each acked event id: markAcknowledged FIRST, then — once
 *     all acks are marked — deleteAcknowledgedVoiceFiles (v0.6.1
 *     delete-on-ack contract; never on send alone).
 *  3. On first fully successful round-trip, set worker_live.
 */
public final class WorkerSyncClient {
    private static final String TAG = "WorkerSync";
    private static final String PREFS = "worker_sync";
    private static final String KEY_URL = "worker_url";
    private static final String KEY_TOKEN = "device_token";
    private static final String KEY_LIVE = "worker_live";
    private static final String KEY_SEQ = "last_seq";
    private static final String KEY_LAST_OK = "last_ok_millis";
    private static final String KEY_LAST_RESULT = "last_result";

    private WorkerSyncClient() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Configured Worker URL, or "" when not configured. */
    public static String getWorkerUrl(Context ctx) {
        return prefs(ctx).getString(KEY_URL, "");
    }

    public static void setWorkerUrl(Context ctx, String url) {
        prefs(ctx).edit().putString(KEY_URL,
                url == null ? "" : url.trim()).apply();
    }

    public static boolean isConfigured(Context ctx) {
        return WorkerSync.isValidWorkerUrl(getWorkerUrl(ctx));
    }

    /** True once a Worker sync has succeeded — the CSV path is then
     * permanently disabled. Never silently falls back. */
    public static boolean isLive(Context ctx) {
        return prefs(ctx).getBoolean(KEY_LIVE, false) && isConfigured(ctx);
    }

    /** Per-device token: created once, stored, shown in Diagnostics
     * for one-time allow-listing. */
    public static String getOrCreateDeviceToken(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String t = p.getString(KEY_TOKEN, null);
        if (t == null || t.isEmpty()) {
            t = WorkerSync.newDeviceToken();
            p.edit().putString(KEY_TOKEN, t).apply();
        }
        return t;
    }

    public static long lastSeq(Context ctx) {
        return prefs(ctx).getLong(KEY_SEQ, 0);
    }

    /** Human-readable sync state for Diagnostics. */
    public static String syncStateText(Context ctx) {
        if (!isConfigured(ctx)) {
            return "Worker not configured — using legacy sheet read";
        }
        if (isLive(ctx)) {
            String r = prefs(ctx).getString(KEY_LAST_RESULT, "");
            return "Worker live — " + (r.isEmpty() ? "synced" : r);
        }
        return "Worker URL set — first sync not yet succeeded; "
                + "legacy sheet read still active";
    }

    /** One full sync round-trip. Returns a FlushResult for
     * Outbox.flush: sent = events the Worker accepted. */
    public static Outbox.FlushResult syncNow(Context ctx) {
        Outbox.FlushResult r = new Outbox.FlushResult();
        r.pending = Outbox.pendingCount(ctx);
        r.sent = 0;
        String base = getWorkerUrl(ctx);
        if (!WorkerSync.isValidWorkerUrl(base)) {
            r.note = "Worker not configured — using legacy sheet read";
            return r;
        }
        long now = System.currentTimeMillis();
        try {
            // 1. Upload due events.
            List<MissionEvent> due = Outbox.dueForRetry(ctx, now);
            if (!due.isEmpty()) {
                String body = WorkerSync.eventsPayload(
                        getOrCreateDeviceToken(ctx), due);
                String resp = post(base, WorkerSync.eventsUrl(base), body);
                // Any 2xx counts as uploaded (Worker dedupes by
                // event_id, so a retry can never double-apply).
                // This is "uploaded", never "processed" (§3 R12).
                for (MissionEvent e : due) Outbox.markSent(ctx, e.eventId);
                r.sent = due.size();
                Log.i(TAG, "uploaded " + due.size() + " event(s): " + resp);
            }
            // 2. Pull acks + remote events.
            String syncResp = get(ctx, WorkerSync.syncUrl(base, lastSeq(ctx)));
            long seq = WorkerSync.parseSeq(syncResp);
            if (seq >= 0) {
                prefs(ctx).edit().putLong(KEY_SEQ, seq).apply();
            }
            List<String> acks = WorkerSync.parseAcks(syncResp);
            // Ack order (delete-on-ack): mark ALL acks first, then
            // delete acknowledged voice files once.
            for (String id : WorkerSync.ackMarkOrder(acks)) {
                Outbox.markAcknowledged(ctx, id);
            }
            int deletedFiles = 0;
            if (!acks.isEmpty()) {
                deletedFiles = Outbox.deleteAcknowledgedVoiceFiles(ctx);
            }
            // 3. First successful round-trip retires the CSV path.
            prefs(ctx).edit()
                    .putBoolean(KEY_LIVE, true)
                    .putLong(KEY_LAST_OK, now)
                    .putString(KEY_LAST_RESULT,
                            "last sync OK — " + r.sent + " uploaded, "
                            + acks.size() + " acked, "
                            + deletedFiles + " voice file(s) deleted")
                    .apply();
            r.pending = Outbox.pendingCount(ctx);
            r.note = r.sent > 0
                    ? "Uploaded " + r.sent + " event(s) — waiting for Anton"
                    : (acks.isEmpty()
                            ? "Worker sync OK — nothing new"
                            : "Worker sync OK — " + acks.size()
                            + " event(s) processed by Anton");
            return r;
        } catch (Exception e) {
            Log.w(TAG, "Worker sync failed: " + e);
            prefs(ctx).edit()
                    .putString(KEY_LAST_RESULT, "last sync failed: " + e.getMessage())
                    .apply();
            // Back off the events we tried to send; they stay queued.
            for (MissionEvent ev : Outbox.dueForRetry(ctx, now)) {
                Outbox.markFailed(ctx, ev.eventId, now);
            }
            r.pending = Outbox.pendingCount(ctx);
            r.note = "Worker sync failed: " + e.getMessage()
                    + " — " + r.pending + " event(s) stay queued";
            return r;
        }
    }

    /** POST /fcm-token: register this device's FCM token with the
     * Worker so Anton's side can push later. App-authed (the device
     * token rides in the body, like /events). Returns true on a 2xx
     * response. Throws on network/HTTP failure — the caller records
     * it and retries on the next app start. */
    public static boolean registerFcmToken(Context ctx, String fcmToken)
            throws Exception {
        String base = getWorkerUrl(ctx);
        if (!WorkerSync.isValidWorkerUrl(base)) return false;
        String body = OutboxPolicy.obj(
                OutboxPolicy.pair("device_token", getOrCreateDeviceToken(ctx)),
                OutboxPolicy.pair("fcm_token", fcmToken));
        String resp = post(base, WorkerSync.fcmTokenUrl(base), body);
        Log.i(TAG, "FCM token registered: " + resp);
        return true;
    }

    /** One row of the Worker's derived /missions read-model.
     * v0.8: the read-model carries the new timing fields; `due`
     * stays the next reminder for backward compatibility. */
    public static final class WorkerMission {
        public String missionId;
        public String title;
        public long dueMillis;
        public String list;
        public String notes;
        public String status;
        public long hardDeadlineMillis;
        public long firstReminderMillis;
        public long nextReminderMillis;
        public long windowStartMillis;
        public long windowEndMillis;
        public String scheduleMode;
        public int estimatedMinutes;
        public String effort;
    }

    /** GET /missions, parsed into WorkerMission rows. Only rows
     * with status "active" are returned. Returns an empty list on
     * failure (never throws). */
    public static List<WorkerMission> pullMissions(Context ctx) {
        List<WorkerMission> out = new java.util.ArrayList<WorkerMission>();
        if (!isLive(ctx)) return out;
        try {
            String json = get(ctx, WorkerSync.missionsUrl(getWorkerUrl(ctx)));
            int arr = json.indexOf("\"missions\"");
            if (arr < 0) return out;
            int open = json.indexOf('[', arr);
            int close = open < 0 ? -1 : json.lastIndexOf(']');
            if (open < 0 || close < 0 || close <= open) return out;
            String body = json.substring(open + 1, close);
            for (String obj : splitObjects(body)) {
                String status = stringField(obj, "status");
                if (status != null && !"active".equalsIgnoreCase(status)) continue;
                WorkerMission wm = new WorkerMission();
                wm.missionId = stringField(obj, "mission_id");
                wm.title = stringField(obj, "title");
                wm.list = stringField(obj, "list");
                wm.notes = stringField(obj, "notes");
                wm.status = status;
                Long due = longField(obj, "due");
                wm.dueMillis = due == null ? 0 : due.longValue();
                Long hd = longField(obj, "hard_deadline_at");
                wm.hardDeadlineMillis = hd == null ? 0 : hd.longValue();
                Long fr = longField(obj, "first_reminder_at");
                wm.firstReminderMillis = fr == null ? 0 : fr.longValue();
                Long nr = longField(obj, "next_reminder_at");
                wm.nextReminderMillis = nr == null ? 0 : nr.longValue();
                Long ws = longField(obj, "window_start");
                wm.windowStartMillis = ws == null ? 0 : ws.longValue();
                Long we = longField(obj, "window_end");
                wm.windowEndMillis = we == null ? 0 : we.longValue();
                wm.scheduleMode = stringField(obj, "schedule_mode");
                Long em = longField(obj, "estimated_minutes");
                wm.estimatedMinutes = em == null ? 0 : em.intValue();
                wm.effort = stringField(obj, "effort");
                if (wm.missionId == null || wm.title == null
                        || wm.title.trim().isEmpty()) continue;
                out.add(wm);
            }
        } catch (Exception e) {
            Log.w(TAG, "pullMissions failed: " + e);
        }
        return out;
    }

    /** GET /monitors — the Watching view's source of truth. Rows
     * arrive only from Anton (the Worker only serves what he
     * published). Returns an empty list when the Worker is not
     * live or the call fails; never throws. */
    public static List<MonitorStore.Monitor> pullMonitors(Context ctx) {
        List<MonitorStore.Monitor> out = new java.util.ArrayList<MonitorStore.Monitor>();
        if (!isLive(ctx)) return out;
        try {
            String json = get(ctx, WorkerSync.monitorsUrl(getWorkerUrl(ctx)));
            int arr = json.indexOf("\"monitors\"");
            if (arr < 0) return out;
            int open = json.indexOf('[', arr);
            int close = open < 0 ? -1 : json.lastIndexOf(']');
            if (open < 0 || close < 0 || close <= open) return out;
            String body = json.substring(open + 1, close);
            for (String obj : splitObjects(body)) {
                MonitorStore.Monitor mon = new MonitorStore.Monitor();
                mon.id = stringField(obj, "id");
                mon.title = stringField(obj, "title");
                mon.expectedOutcome = stringField(obj, "expected_outcome");
                Long nc = longField(obj, "next_check");
                mon.nextCheckMillis = nc == null ? 0 : nc.longValue();
                Long ed = longField(obj, "external_deadline");
                mon.externalDeadlineMillis = ed == null ? 0 : ed.longValue();
                mon.lastStatus = stringField(obj, "last_status");
                Long lv = longField(obj, "last_verified_at");
                mon.lastVerifiedMillis = lv == null ? 0 : lv.longValue();
                mon.source = stringField(obj, "source");
                mon.updatedAtMillis = System.currentTimeMillis();
                if (mon.id == null || mon.title == null) continue;
                out.add(mon);
            }
        } catch (Exception e) {
            Log.w(TAG, "pullMonitors failed: " + e);
        }
        return out;
    }

    /** Upload a recorded voice note as raw bytes to POST /voice
     * (v0.8 §5). The event_id is the idempotency key: a retry with
     * the same event_id never creates a second voice row. Returns
     * true when the Worker accepted the bytes (HTTP 2xx). The
     * local file is NOT deleted here — VoiceNotes deletes it only
     * after Anton's ack arrives via /sync (delete-on-ack). */
    public static boolean uploadVoice(Context ctx, String eventId,
                                      long missionId, long durationSec,
                                      byte[] audioBytes) {
        if (!isLive(ctx) || eventId == null || audioBytes == null
                || audioBytes.length == 0) return false;
        try {
            String url = WorkerSync.voiceUrl(getWorkerUrl(ctx), eventId,
                    missionId, durationSec);
            HttpURLConnection conn = (HttpURLConnection)
                    new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(30000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "audio/3gp");
            conn.setRequestProperty("Authorization",
                    "Bearer " + getOrCreateDeviceToken(ctx));
            conn.setFixedLengthStreamingMode(audioBytes.length);
            OutputStream os = conn.getOutputStream();
            try {
                os.write(audioBytes);
            } finally {
                os.close();
            }
            int code = conn.getResponseCode();
            String resp = readBody(conn);
            if (code < 200 || code >= 300) {
                Log.w(TAG, "uploadVoice HTTP " + code + ": " + resp);
                return false;
            }
            Log.i(TAG, "uploadVoice ok: " + eventId + " (" + audioBytes.length
                    + " bytes, " + durationSec + "s)");
            return true;
        } catch (Exception e) {
            Log.w(TAG, "uploadVoice failed: " + e);
            return false;
        }
    }

    /** Pull the Worker's derived Potential read-model and seed the
     * local store (dedup by sourceRef — re-seeding never re-creates
     * a dismissed potential). Returns newly inserted count, or -1
     * on failure. Until the Worker is live the app seeds from the
     * sheet's Potential tab CSV instead (same dedup). */
    public static int pullPotentials(Context ctx) {
        if (!isLive(ctx)) return -1;
        try {
            String json = get(ctx,
                    WorkerSync.potentialsUrl(getWorkerUrl(ctx)));
            List<Potential> potentials = parsePotentialsJson(json);
            return new PotentialStore(ctx).seedAll(potentials);
        } catch (Exception e) {
            Log.w(TAG, "pullPotentials failed: " + e);
            return -1;
        }
    }

    /** Minimal parser for GET /potentials:
     * {"potentials":[{"potential_id":"…","title":"…","details":"…",
     * "list":"…","due":0,"source":"…","source_ref":"…",
     * "state":"pending","revision":1,"created_at":0},…]}.
     * Only pending rows are seeded. */
    static List<Potential> parsePotentialsJson(String json) {
        List<Potential> out = new java.util.ArrayList<Potential>();
        if (json == null) return out;
        int arr = json.indexOf("\"potentials\"");
        if (arr < 0) return out;
        int open = json.indexOf('[', arr);
        int close = open < 0 ? -1 : json.lastIndexOf(']');
        if (open < 0 || close < 0 || close <= open) return out;
        String body = json.substring(open + 1, close);
        for (String obj : splitObjects(body)) {
            String state = stringField(obj, "state");
            if (state != null && !"pending".equals(state)) continue;
            Potential p = new Potential();
            p.potentialId = stringField(obj, "potential_id");
            p.title = stringField(obj, "title");
            p.details = stringField(obj, "details");
            p.list = stringField(obj, "list");
            p.source = stringField(obj, "source");
            p.sourceRef = stringField(obj, "source_ref");
            Long due = longField(obj, "due");
            p.dueMillis = due == null ? 0 : due.longValue();
            Long rev = longField(obj, "revision");
            p.revision = rev == null ? 1 : rev.longValue();
            Long created = longField(obj, "created_at");
            p.createdAt = created == null ? System.currentTimeMillis()
                    : created.longValue();
            if (p.potentialId == null || p.title == null
                    || p.sourceRef == null) continue;
            p.state = Potential.STATE_PENDING;
            out.add(p);
        }
        return out;
    }

    private static List<String> splitObjects(String body) {
        List<String> out = new java.util.ArrayList<String>();
        int depth = 0;
        int start = -1;
        boolean inStr = false;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '"' && (i == 0 || body.charAt(i - 1) != '\\')) inStr = !inStr;
            if (inStr) continue;
            if (c == '{') { if (depth == 0) start = i; depth++; }
            else if (c == '}') {
                depth--;
                if (depth == 0 && start >= 0) {
                    out.add(body.substring(start, i + 1));
                    start = -1;
                }
            }
        }
        return out;
    }

    private static String stringField(String obj, String key) {
        String k = "\"" + key + "\"";
        int i = obj.indexOf(k);
        if (i < 0) return null;
        int colon = obj.indexOf(':', i + k.length());
        if (colon < 0) return null;
        int j = colon + 1;
        while (j < obj.length() && obj.charAt(j) == ' ') j++;
        if (j >= obj.length() || obj.charAt(j) != '"') return null;
        StringBuilder sb = new StringBuilder();
        for (int n = j + 1; n < obj.length(); n++) {
            char c = obj.charAt(n);
            if (c == '\\' && n + 1 < obj.length()) {
                char e = obj.charAt(n + 1);
                if (e == 'n') sb.append('\n');
                else if (e == 't') sb.append('\t');
                else if (e == 'r') sb.append('\r');
                else sb.append(e);
                n++;
            } else if (c == '"') {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static Long longField(String obj, String key) {
        String k = "\"" + key + "\"";
        int i = obj.indexOf(k);
        if (i < 0) return null;
        int colon = obj.indexOf(':', i + k.length());
        if (colon < 0) return null;
        int j = colon + 1;
        while (j < obj.length() && obj.charAt(j) == ' ') j++;
        int n = j;
        if (n < obj.length() && obj.charAt(n) == '-') n++;
        while (n < obj.length() && Character.isDigit(obj.charAt(n))) n++;
        if (n == j) return null;
        try {
            return Long.parseLong(obj.substring(j, n));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String post(String base, String url, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(bytes.length);
        OutputStream os = conn.getOutputStream();
        try {
            os.write(bytes);
        } finally {
            os.close();
        }
        int code = conn.getResponseCode();
        String resp = readBody(conn);
        if (code < 200 || code >= 300) {
            throw new java.io.IOException("POST " + url + " HTTP " + code + ": " + resp);
        }
        return resp;
    }

    private static String get(Context ctx, String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("Authorization",
                "Bearer " + getOrCreateDeviceToken(ctx));
        return readBody(conn);
    }

    private static String readBody(HttpURLConnection conn) throws Exception {
        int code = conn.getResponseCode();
        InputStream in = code >= 200 && code < 300
                ? conn.getInputStream() : conn.getErrorStream();
        if (in == null) {
            if (code < 200 || code >= 300) {
                throw new java.io.IOException("HTTP " + code);
            }
            return "";
        }
        try {
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) != -1) sb.append(buf, 0, n);
            if (code < 200 || code >= 300) {
                throw new java.io.IOException("HTTP " + code + ": " + sb);
            }
            return sb.toString();
        } finally {
            in.close();
        }
    }
}
