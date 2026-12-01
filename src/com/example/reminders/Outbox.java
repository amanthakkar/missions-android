package com.example.reminders;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Durable offline outbox (v0.5 M3, first-response §4.3).
 *
 * Every local mutation writes its event here FIRST, then applies
 * locally — the UI confirms only after the local commit. Events are
 * append-only and keyed by a client-generated UUID (the idempotency
 * key the Worker will deduplicate on in v0.5 M4).
 *
 * Retry: flush() runs on app open and whenever connectivity returns.
 * In M3 there is no sync endpoint yet (the Cloudflare Worker lands
 * in M4), so flush() is a no-op that reports the pending count —
 * no event is ever dropped or marked sent without an endpoint.
 * A permanently failing event (5 failed attempts, once M4 exists)
 * is marked failed and surfaced in Diagnostics, never swallowed.
 *
 * Statuses: pending / sent / failed, plus 'acknowledged' (v0.6.1):
 * Anton confirmed he read the event. A voice_note event's local
 * audio file is deleted ONLY when its event is acknowledged —
 * never on send alone (see deleteAcknowledgedVoiceFiles).
 *
 * record() never throws: an outbox failure must never crash a tap.
 */
public final class Outbox {
    private static final String TAG = "Outbox";

    private Outbox() {}

    /** Record an event. Returns the event id, or null if the write
     * failed (logged — the local mutation still applies). When the
     * mission is recurring the event carries its current
     * occurrenceId (§4.6) — loaded from the store, never thrown. */
    public static String record(Context ctx, long missionId, String type,
                                String actor, String payload) {
        try {
            MissionEvent e = new MissionEvent(
                    UUID.randomUUID().toString(), missionId, type, actor,
                    System.currentTimeMillis(), payload);
            try {
                Mission m = new MissionStore(ctx).loadById(missionId);
                if (m != null) e.occurrenceId = m.occurrenceId();
            } catch (Exception ignored) {
                // Occurrence stamping is best-effort; the event
                // itself must still be recorded.
            }
            MissionDbHelper helper = MissionDbHelper.getInstance(ctx);
            SQLiteDatabase db = helper.getWritableDatabase();
            insertEvent(db, e);
            return e.eventId;
        } catch (Exception ex) {
            Log.w(TAG, "record failed for " + type + ": " + ex);
            return null;
        }
    }

    /** Insert an event row. Called with a db already in a transaction
     * by MissionStore.save/delete-with-event (event + mutation commit
     * atomically), or standalone by record(). */
    static void insertEvent(SQLiteDatabase db, MissionEvent e) {
        ContentValues v = new ContentValues();
        v.put("event_id", e.eventId);
        v.put("mission_id", e.missionId);
        v.put("occurrence_id", e.occurrenceId);
        v.put("type", e.type);
        v.put("actor", e.actor);
        v.put("client_time", e.clientTime);
        v.put("payload", e.payload);
        v.put("status", e.status);
        v.put("attempts", e.attempts);
        v.put("next_retry", e.nextRetryMillis);
        v.put("created_at", e.createdAt);
        db.insertOrThrow(MissionDbHelper.T_EVENTS, null, v);
    }

    /** How many events are still waiting to be uploaded. */
    public static int pendingCount(Context ctx) {
        try {
            MissionDbHelper helper = MissionDbHelper.getInstance(ctx);
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.rawQuery("SELECT COUNT(*) FROM "
                    + MissionDbHelper.T_EVENTS + " WHERE status='pending'",
                    null);
            try {
                if (c.moveToFirst()) return c.getInt(0);
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "pendingCount failed: " + e);
        }
        return 0;
    }

    /** Pending events, oldest first (for the M4 sender). */
    public static List<MissionEvent> pendingEvents(Context ctx) {
        List<MissionEvent> out = new ArrayList<MissionEvent>();
        try {
            MissionDbHelper helper = MissionDbHelper.getInstance(ctx);
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.query(MissionDbHelper.T_EVENTS, null,
                    "status='pending'", null, null, null, "created_at ASC");
            try {
                while (c.moveToNext()) out.add(fromCursor(c));
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "pendingEvents failed: " + e);
        }
        return out;
    }

    /** Events due for a retry right now (backoff elapsed). */
    public static List<MissionEvent> dueForRetry(Context ctx, long now) {
        List<MissionEvent> out = new ArrayList<MissionEvent>();
        try {
            MissionDbHelper helper = MissionDbHelper.getInstance(ctx);
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.query(MissionDbHelper.T_EVENTS, null,
                    "status='pending' AND next_retry<=?",
                    new String[]{String.valueOf(now)},
                    null, null, "created_at ASC");
            try {
                while (c.moveToNext()) out.add(fromCursor(c));
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "dueForRetry failed: " + e);
        }
        return out;
    }

    /** The Worker accepted this event — it leaves the outbox. */
    public static void markSent(Context ctx, String eventId) {
        try {
            MissionDbHelper helper = MissionDbHelper.getInstance(ctx);
            SQLiteDatabase db = helper.getWritableDatabase();
            ContentValues v = new ContentValues();
            v.put("status", "sent");
            db.update(MissionDbHelper.T_EVENTS, v,
                    "event_id=?", new String[]{eventId});
        } catch (Exception e) {
            Log.w(TAG, "markSent failed: " + e);
        }
    }

    /** Anton confirmed he read this event (v0.6.1, delete-on-ack
     * contract for voice notes). The event leaves the pending set
     * but is KEPT as a row (audit trail); its audio file is deleted
     * only by deleteAcknowledgedVoiceFiles, never here, never on
     * send alone. M4 calls this when the ack arrives from Anton. */
    public static void markAcknowledged(Context ctx, String eventId) {
        try {
            MissionDbHelper helper = MissionDbHelper.getInstance(ctx);
            SQLiteDatabase db = helper.getWritableDatabase();
            ContentValues v = new ContentValues();
            v.put("status", "acknowledged");
            db.update(MissionDbHelper.T_EVENTS, v,
                    "event_id=?", new String[]{eventId});
        } catch (Exception e) {
            Log.w(TAG, "markAcknowledged failed: " + e);
        }
    }

    /** True when a voice_note event for this mission is still
     * waiting (pending or sent-but-unacknowledged). The local audio
     * file must be kept while this is true. */
    public static boolean hasUnacknowledgedVoiceNote(Context ctx,
                                                     long missionId) {
        try {
            MissionDbHelper helper = MissionDbHelper.getInstance(ctx);
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.rawQuery("SELECT COUNT(*) FROM "
                    + MissionDbHelper.T_EVENTS
                    + " WHERE mission_id=? AND type='voice_note'"
                    + " AND status IN ('pending','sent')",
                    new String[]{String.valueOf(missionId)});
            try {
                if (c.moveToFirst()) return c.getInt(0) > 0;
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "hasUnacknowledgedVoiceNote failed: " + e);
        }
        return false;
    }

    /** Delete local audio files whose voice_note events are
     * acknowledged (v0.6.1). The audio file is named after its
     * mission id (VoiceNotes.audioFileName), so no JSON parsing is
     * needed. Returns how many files were deleted. M4 calls this
     * after acks arrive; until then files stay safely stored and
     * playback keeps working. Never throws. */
    public static int deleteAcknowledgedVoiceFiles(Context ctx) {
        int deleted = 0;
        try {
            MissionDbHelper helper = MissionDbHelper.getInstance(ctx);
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.query(MissionDbHelper.T_EVENTS,
                    new String[]{"mission_id"},
                    "type='voice_note' AND status='acknowledged'",
                    null, null, null, null);
            try {
                java.io.File dir = new java.io.File(
                        ctx.getFilesDir(), VoiceNotes.VOICE_DIR);
                while (c.moveToNext()) {
                    long missionId = c.getLong(0);
                    java.io.File f = new java.io.File(dir,
                            VoiceNotes.audioFileName(missionId));
                    if (f.exists() && f.delete()) deleted++;
                }
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "deleteAcknowledgedVoiceFiles failed: " + e);
        }
        return deleted;
    }

    /** An upload attempt failed: back off, or mark failed after
     * MAX_ATTEMPTS (surfaced in Diagnostics, never swallowed). */
    public static void markFailed(Context ctx, String eventId, long now) {
        try {
            MissionDbHelper helper = MissionDbHelper.getInstance(ctx);
            SQLiteDatabase db = helper.getWritableDatabase();
            MissionEvent e = loadById(db, eventId);
            if (e == null) return;
            ContentValues v = new ContentValues();
            v.put("attempts", e.attempts + 1);
            if (e.attempts + 1 >= OutboxPolicy.MAX_ATTEMPTS) {
                v.put("status", "failed");
            } else {
                v.put("next_retry", now + OutboxPolicy.nextRetryDelayMillis(
                        e.attempts + 1));
            }
            db.update(MissionDbHelper.T_EVENTS, v,
                    "event_id=?", new String[]{eventId});
        } catch (Exception ex) {
            Log.w(TAG, "markFailed failed: " + ex);
        }
    }

    /** How many events permanently failed (needs attention). */
    public static int failedCount(Context ctx) {
        try {
            MissionDbHelper helper = MissionDbHelper.getInstance(ctx);
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.rawQuery("SELECT COUNT(*) FROM "
                    + MissionDbHelper.T_EVENTS + " WHERE status='failed'",
                    null);
            try {
                if (c.moveToFirst()) return c.getInt(0);
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "failedCount failed: " + e);
        }
        return 0;
    }

    /** Record a potential event (potential_created / converted /
     * deleted / restored). Potential events carry potentialId in
     * place of missionId (§4.3); the events table's mission_id is
     * INTEGER, so potential events are stored with mission_id 0
     * and the potential id inside the payload
     * ({"potential_id":"pot-…", …}). Returns the event id. */
    public static String recordPotential(Context ctx, String potentialId,
                                         String type, String payload) {
        String withId;
        if (payload == null || payload.isEmpty()) {
            withId = OutboxPolicy.obj(
                    OutboxPolicy.pair("potential_id", potentialId));
        } else if (payload.startsWith("{") && payload.length() > 1) {
            withId = "{" + OutboxPolicy.pair("potential_id", potentialId)
                    + "," + payload.substring(1);
        } else {
            withId = payload;
        }
        return record(ctx, 0, type, "user", withId);
    }

    /** Retry pass. M4: when a Worker URL is configured the sender
     * runs here (POST /events + GET /sync for acks); otherwise the
     * legacy no-op reports the pending count and the app keeps the
     * sheet CSV read. Runs on app open (MainActivity.onResume).
     *
     * v0.7.1: syncNow does network, so it must NEVER run on the UI
     * thread — flush() is called from onResume. It now runs on a
     * background thread; the outcome lands in Diagnostics via
     * WorkerSyncClient's last_result, and flush() returns the
     * pending count immediately. A second call while a sync is in
     * flight is a no-op. (The v0.7 launch crash was never pinned
     * to this — syncNow catches its own exceptions — but main-
     * thread network on every launch was a real hazard and the
     * reason the first sync never succeeded.) */
    private static volatile boolean syncRunning = false;

    public static FlushResult flush(final Context ctx) {
        if (WorkerSyncClient.isConfigured(ctx)) {
            FlushResult r = new FlushResult();
            r.pending = pendingCount(ctx);
            r.sent = 0;
            synchronized (Outbox.class) {
                if (syncRunning) {
                    r.note = "Worker sync already running";
                    return r;
                }
                syncRunning = true;
            }
            new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        WorkerSyncClient.syncNow(ctx);
                    } finally {
                        synchronized (Outbox.class) {
                            syncRunning = false;
                        }
                    }
                }
            }).start();
            r.note = "Worker sync running in background";
            return r;
        }
        FlushResult r = new FlushResult();
        r.pending = pendingCount(ctx);
        r.sent = 0;
        if (r.pending == 0) {
            r.note = "Outbox empty";
            return r;
        }
        if (!isOnline(ctx)) {
            r.note = "Offline — " + r.pending + " event(s) stay queued";
            return r;
        }
        r.note = "Worker not configured — " + r.pending
                + " event(s) stay queued (legacy sheet read)";
        return r;
    }

    private static boolean isOnline(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) {
            return false;
        }
    }

    private static MissionEvent loadById(SQLiteDatabase db, String eventId) {
        Cursor c = db.query(MissionDbHelper.T_EVENTS, null,
                "event_id=?", new String[]{eventId}, null, null, null);
        try {
            if (c.moveToFirst()) return fromCursor(c);
        } finally {
            c.close();
        }
        return null;
    }

    private static MissionEvent fromCursor(Cursor c) {
        MissionEvent e = new MissionEvent(
                c.getString(c.getColumnIndexOrThrow("event_id")),
                c.getLong(c.getColumnIndexOrThrow("mission_id")),
                c.getString(c.getColumnIndexOrThrow("type")),
                c.getString(c.getColumnIndexOrThrow("actor")),
                c.getLong(c.getColumnIndexOrThrow("client_time")),
                c.getString(c.getColumnIndexOrThrow("payload")));
        e.occurrenceId = c.getString(c.getColumnIndexOrThrow("occurrence_id"));
        e.status = c.getString(c.getColumnIndexOrThrow("status"));
        e.attempts = c.getInt(c.getColumnIndexOrThrow("attempts"));
        e.nextRetryMillis = c.getLong(c.getColumnIndexOrThrow("next_retry"));
        e.createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
        return e;
    }

    /** Small payload builders (delegate to the host-testable policy). */
    public static String payloadStr(String key, String value) {
        return OutboxPolicy.obj(OutboxPolicy.pair(key, value));
    }

    public static String payloadLong(String key, long value) {
        return OutboxPolicy.obj(OutboxPolicy.pairLong(key, value));
    }

    public static String payloadBool(String key, boolean value) {
        return OutboxPolicy.obj(OutboxPolicy.pairBool(key, value));
    }

    public static final class FlushResult {
        public int pending;
        public int sent;
        public String note;
    }
}
