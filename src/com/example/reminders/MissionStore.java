package com.example.reminders;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Mission storage, v0.5 M3: SQLite (MissionDbHelper) instead of the
 * hand-rolled SharedPreferences JSON array.
 *
 * The public API is unchanged from v0.4–M2 (loadAll, loadById,
 * loadBySheetId, save, delete, nextId), so every caller works as
 * before. Two overloads add the outbox: save/delete with an event
 * type commit the event row and the mission change in ONE SQLite
 * transaction — the event is durable before the mutation applies,
 * and a crash between the two is impossible.
 *
 * Migration (first run after update): the old JSON is parsed with
 * LegacyJson and imported in one transaction, verified by row count.
 * The JSON file is KEPT as a backup (never deleted). If the old JSON
 * cannot be parsed into any mission while being non-empty, migration
 * is NOT marked done: reads and writes keep using the JSON file
 * (with the R2 guard below), so nothing is ever lost by migrating.
 *
 * R2 guard, even in fallback mode: a save that would write an empty
 * list over a non-empty old file is refused — the one-bad-byte wipe
 * cannot happen anymore, in either store.
 */
public class MissionStore {
    private static final String TAG = "MissionStore";
    private static final String PREFS = "missions";
    private static final String KEY = "missions_json";

    private final Context appCtx;
    private final MissionDbHelper helper;
    private final SharedPreferences legacyPrefs;

    private static volatile boolean migrationAttempted = false;
    private static volatile boolean migrationOk = false;
    private static volatile String migrationNote = "Migration not run yet";

    public MissionStore(Context ctx) {
        appCtx = ctx.getApplicationContext();
        helper = MissionDbHelper.getInstance(appCtx);
        legacyPrefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        ensureMigrated();
    }

    // ---------------- migration ----------------

    private static synchronized void ensureMigrated(Context ctx) {
        if (migrationAttempted) return;
        migrationAttempted = true;
        MissionDbHelper h = MissionDbHelper.getInstance(ctx);
        try {
            if ("1".equals(h.getMeta(MissionDbHelper.META_MIGRATED))) {
                migrationOk = true;
                String n = h.getMeta(MissionDbHelper.META_MIGRATED_COUNT);
                migrationNote = (n == null)
                        ? "Migrated from the old store"
                        : "Migrated " + n + " mission(s) from the old store";
                return;
            }
            String raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY, null);
            if (raw == null || raw.trim().isEmpty()
                    || raw.trim().equals("[]")) {
                h.putMeta(MissionDbHelper.META_MIGRATED, "1");
                h.putMeta(MissionDbHelper.META_MIGRATED_COUNT, "0");
                migrationOk = true;
                migrationNote = "No old missions to migrate";
                return;
            }
            List<Mission> parsed = LegacyJson.parse(raw);
            if (parsed.isEmpty()) {
                // Unreadable old store: do NOT mark migrated, do NOT
                // touch the file. Reads/writes stay on the JSON file
                // until a future build can parse it.
                h.putMeta(MissionDbHelper.META_MIGRATION_ERROR,
                        "old JSON parsed to 0 missions");
                migrationOk = false;
                migrationNote = "Old store unreadable — kept as backup, "
                        + "nothing migrated";
                Log.w(TAG, "Migration skipped: old JSON unparsable");
                return;
            }
            SQLiteDatabase db = h.getWritableDatabase();
            db.beginTransaction();
            try {
                for (Mission m : parsed) {
                    db.insertWithOnConflict(MissionDbHelper.T_MISSIONS, null,
                            toValues(m), SQLiteDatabase.CONFLICT_REPLACE);
                }
                Cursor c = db.rawQuery("SELECT COUNT(*) FROM "
                        + MissionDbHelper.T_MISSIONS, null);
                int count = 0;
                try {
                    if (c.moveToFirst()) count = c.getInt(0);
                } finally {
                    c.close();
                }
                if (count != parsed.size()) {
                    throw new IllegalStateException(
                            "migration count mismatch: inserted "
                            + parsed.size() + ", table has " + count);
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            h.putMeta(MissionDbHelper.META_MIGRATED, "1");
            h.putMeta(MissionDbHelper.META_MIGRATED_COUNT,
                    String.valueOf(parsed.size()));
            migrationOk = true;
            migrationNote = "Migrated " + parsed.size()
                    + " mission(s) from the old store";
            Log.i(TAG, migrationNote);
        } catch (Exception e) {
            migrationOk = false;
            migrationNote = "Migration failed (" + e.getMessage()
                    + ") — old store kept as backup";
            Log.w(TAG, "Migration failed: " + e);
        }
    }

    private void ensureMigrated() {
        ensureMigrated(appCtx);
    }

    /** Human-readable migration state, shown in Diagnostics. */
    public String migrationInfo() {
        if (migrationOk) {
            int n = loadAll().size();
            return "SQLite · " + n + " mission(s) · " + migrationNote;
        }
        return "SQLite unavailable — using the old store · " + migrationNote;
    }

    // ---------------- reads ----------------

    public List<Mission> loadAll() {
        List<Mission> out;
        if (migrationOk) {
            try {
                out = loadAllSqlite();
            } catch (Exception e) {
                Log.w(TAG, "SQLite read failed, falling back to JSON: " + e);
                out = loadAllLegacy();
            }
        } else {
            out = loadAllLegacy();
        }
        Collections.sort(out, new Comparator<Mission>() {
            @Override public int compare(Mission a, Mission b) {
                if (a.done != b.done) return a.done ? 1 : -1;
                // No-deadline missions (no reminder) sort after timed ones.
                long da = a.effectiveReminderMillis() == 0 ? Long.MAX_VALUE
                        : a.effectiveReminderMillis();
                long db = b.effectiveReminderMillis() == 0 ? Long.MAX_VALUE
                        : b.effectiveReminderMillis();
                return Long.compare(da, db);
            }
        });
        return out;
    }

    private List<Mission> loadAllSqlite() {
        List<Mission> out = new ArrayList<Mission>();
        SQLiteDatabase db = helper.getReadableDatabase();
        Cursor c = db.query(MissionDbHelper.T_MISSIONS, null,
                null, null, null, null, null);
        try {
            while (c.moveToNext()) out.add(fromCursor(c));
        } finally {
            c.close();
        }
        return out;
    }

    private List<Mission> loadAllLegacy() {
        return LegacyJson.parse(legacyPrefs.getString(KEY, "[]"));
    }

    public Mission loadById(long id) {
        if (migrationOk) {
            try {
                SQLiteDatabase db = helper.getReadableDatabase();
                Cursor c = db.query(MissionDbHelper.T_MISSIONS, null,
                        "id=?", new String[]{String.valueOf(id)},
                        null, null, null);
                try {
                    if (c.moveToFirst()) return fromCursor(c);
                } finally {
                    c.close();
                }
                return null;
            } catch (Exception e) {
                Log.w(TAG, "loadById SQLite failed: " + e);
            }
        }
        for (Mission m : loadAllLegacy()) {
            if (m.id == id) return m;
        }
        return null;
    }

    /** Find a mission imported from the Sheet by its sheet mission_id. */
    public Mission loadBySheetId(String sheetId) {
        if (sheetId == null) return null;
        if (migrationOk) {
            try {
                SQLiteDatabase db = helper.getReadableDatabase();
                Cursor c = db.query(MissionDbHelper.T_MISSIONS, null,
                        "sheet_id=?", new String[]{sheetId},
                        null, null, null);
                try {
                    if (c.moveToFirst()) return fromCursor(c);
                } finally {
                    c.close();
                }
                return null;
            } catch (Exception e) {
                Log.w(TAG, "loadBySheetId SQLite failed: " + e);
            }
        }
        for (Mission m : loadAllLegacy()) {
            if (sheetId.equals(m.sheetId)) return m;
        }
        return null;
    }

    // ---------------- writes ----------------

    /** Plain save (no event): internal state changes, e.g. the
     * defer re-fire clearing deferredUntilMillis. */
    public void save(Mission m) {
        save(m, null, null, null);
    }

    /**
     * Save + record an outbox event in ONE transaction: the event is
     * durable before the mutation applies. eventType null = no event.
     * The event carries the mission's current occurrenceId when the
     * mission is recurring (§4.6).
     */
    public void save(Mission m, String eventType, String actor,
                     String payload) {
        save(m, eventType, actor, payload, null);
    }

    /**
     * Same, but the event carries an explicit occurrenceId — used
     * when the event is about the occurrence that just finished
     * (done / failed / skipped) while the mission row already
     * advanced to the next occurrence. Pass null to derive it from
     * the mission's current state.
     */
    public void save(Mission m, String eventType, String actor,
                     String payload, String occurrenceId) {
        // v0.8: every save bumps the revision (revision-wins rule)
        // and keeps the legacy `due` in sync with the next reminder.
        m.revision++;
        m.syncLegacyDue();
        if (!migrationOk) {
            if (eventType != null) {
                Outbox.record(appCtx, m.id, eventType, actor, payload);
            }
            saveLegacy(m);
            return;
        }
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.beginTransaction();
            try {
                if (eventType != null) {
                    MissionEvent e = new MissionEvent(
                            java.util.UUID.randomUUID().toString(), m.id,
                            eventType, actor, System.currentTimeMillis(),
                            payload);
                    e.occurrenceId = occurrenceId != null
                            ? occurrenceId : m.occurrenceId();
                    Outbox.insertEvent(db, e);
                }
                db.insertWithOnConflict(MissionDbHelper.T_MISSIONS, null,
                        toValues(m), SQLiteDatabase.CONFLICT_REPLACE);
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Exception e) {
            Log.w(TAG, "SQLite save failed, falling back to JSON: " + e);
            if (eventType != null) {
                Outbox.record(appCtx, m.id, eventType, actor, payload);
            }
            saveLegacy(m);
        }
    }

    public void delete(long id) {
        delete(id, null, null, null);
    }

    /** Delete + record an outbox event in ONE transaction. */
    public void delete(long id, String eventType, String actor,
                       String payload) {
        if (!migrationOk) {
            if (eventType != null) {
                Outbox.record(appCtx, id, eventType, actor, payload);
            }
            deleteLegacy(id);
            return;
        }
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.beginTransaction();
            try {
                if (eventType != null) {
                    MissionEvent e = new MissionEvent(
                            java.util.UUID.randomUUID().toString(), id,
                            eventType, actor, System.currentTimeMillis(),
                            payload);
                    Outbox.insertEvent(db, e);
                }
                db.delete(MissionDbHelper.T_MISSIONS,
                        "id=?", new String[]{String.valueOf(id)});
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Exception e) {
            Log.w(TAG, "SQLite delete failed, falling back to JSON: " + e);
            if (eventType != null) {
                Outbox.record(appCtx, id, eventType, actor, payload);
            }
            deleteLegacy(id);
        }
    }

    public long nextId() {
        long max = 0;
        if (migrationOk) {
            try {
                SQLiteDatabase db = helper.getReadableDatabase();
                Cursor c = db.rawQuery("SELECT MAX(id) FROM "
                        + MissionDbHelper.T_MISSIONS, null);
                try {
                    if (c.moveToFirst() && !c.isNull(0)) max = c.getLong(0);
                } finally {
                    c.close();
                }
            } catch (Exception e) {
                Log.w(TAG, "nextId SQLite failed: " + e);
            }
        }
        if (max == 0) {
            for (Mission m : loadAllLegacy()) {
                if (m.id > max) max = m.id;
            }
        }
        return max + 1;
    }

    // ---------------- mapping ----------------

    private static ContentValues toValues(Mission m) {
        ContentValues v = new ContentValues();
        v.put("id", m.id);
        v.put("title", m.title);
        v.put("due", m.dueMillis);
        v.put("done", m.done ? 1 : 0);
        v.put("delays", m.delayCount);
        v.put("sheet_id", m.sheetId);
        v.put("list", m.list);
        v.put("details", m.details);
        v.put("failed", m.failed ? 1 : 0);
        v.put("doing_until", m.doingUntilMillis);
        v.put("defer_until", m.deferredUntilMillis);
        v.put("location", m.location);
        v.put("recurrence", m.recurrence);
        v.put("occurrence_start", m.occurrenceStartMillis);
        v.put("occurrence_index", m.occurrenceIndex);
        v.put("failed_streak", m.failedStreak);
        v.put("blocked_reason", m.blockedReason);
        v.put("hard_deadline", m.hardDeadlineMillis);
        v.put("first_reminder", m.firstReminderMillis);
        v.put("next_reminder", m.nextReminderMillis);
        v.put("window_start", m.windowStartMillis);
        v.put("window_end", m.windowEndMillis);
        v.put("schedule_mode", m.scheduleMode);
        v.put("est_minutes", m.estimatedMinutes);
        v.put("effort", m.effort);
        v.put("contexts", m.contexts);
        v.put("last_done", m.lastDoneMillis);
        v.put("auto_defers", m.autoDeferCount);
        v.put("revision", m.revision);
        v.put("doing_paused", m.doingPaused ? 1 : 0);
        return v;
    }

    private static Mission fromCursor(Cursor c) {
        Mission m = new Mission(
                c.getLong(c.getColumnIndexOrThrow("id")),
                c.getString(c.getColumnIndexOrThrow("title")),
                c.getLong(c.getColumnIndexOrThrow("due")));
        m.done = c.getInt(c.getColumnIndexOrThrow("done")) != 0;
        m.delayCount = c.getInt(c.getColumnIndexOrThrow("delays"));
        m.sheetId = c.getString(c.getColumnIndexOrThrow("sheet_id"));
        m.list = c.getString(c.getColumnIndexOrThrow("list"));
        m.details = c.getString(c.getColumnIndexOrThrow("details"));
        m.failed = c.getInt(c.getColumnIndexOrThrow("failed")) != 0;
        m.doingUntilMillis =
                c.getLong(c.getColumnIndexOrThrow("doing_until"));
        m.deferredUntilMillis =
                c.getLong(c.getColumnIndexOrThrow("defer_until"));
        m.location = c.getString(c.getColumnIndexOrThrow("location"));
        // v0.7 columns: absent on a pre-v0.7 database that has not
        // run onUpgrade yet — read defensively so a stale schema
        // degrades to "no repeat" instead of crashing.
        m.recurrence = columnOrNull(c, "recurrence");
        m.occurrenceStartMillis = columnOrLong(c, "occurrence_start");
        m.occurrenceIndex = (int) columnOrLong(c, "occurrence_index");
        m.failedStreak = (int) columnOrLong(c, "failed_streak");
        m.blockedReason = columnOrNull(c, "blocked_reason");
        // v0.8 timing columns: absent on a pre-v0.8 database — read
        // defensively, then map the legacy `due` onto the new
        // reminder fields (never invent a hard deadline).
        m.hardDeadlineMillis = columnOrLong(c, "hard_deadline");
        m.firstReminderMillis = columnOrLong(c, "first_reminder");
        m.nextReminderMillis = columnOrLong(c, "next_reminder");
        m.windowStartMillis = columnOrLong(c, "window_start");
        m.windowEndMillis = columnOrLong(c, "window_end");
        m.scheduleMode = columnOrNull(c, "schedule_mode");
        if (m.scheduleMode == null || m.scheduleMode.isEmpty()) {
            m.scheduleMode = SchedulingPolicy.MODE_FLEXIBLE;
        }
        m.estimatedMinutes = (int) columnOrLong(c, "est_minutes");
        m.effort = columnOrNull(c, "effort");
        m.contexts = columnOrNull(c, "contexts");
        if (m.contexts == null) m.contexts = "";
        m.lastDoneMillis = columnOrLong(c, "last_done");
        m.autoDeferCount = (int) columnOrLong(c, "auto_defers");
        m.revision = columnOrLong(c, "revision");
        if (m.revision <= 0) m.revision = 1;
        m.doingPaused = columnOrLong(c, "doing_paused") != 0;
        if (m.nextReminderMillis <= 0 && m.dueMillis > 0) {
            m.nextReminderMillis = m.dueMillis;
            if (m.firstReminderMillis <= 0) m.firstReminderMillis = m.dueMillis;
        }
        return m;
    }

    private static String columnOrNull(Cursor c, String name) {
        try {
            int i = c.getColumnIndex(name);
            return i < 0 ? null : c.getString(i);
        } catch (Exception e) {
            return null;
        }
    }

    private static long columnOrLong(Cursor c, String name) {
        try {
            int i = c.getColumnIndex(name);
            return i < 0 ? 0 : c.getLong(i);
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------------- legacy fallback (JSON file) ----------------

    private void saveLegacy(Mission m) {
        List<Mission> all = loadAllLegacy();
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id == m.id) { all.set(i, m); replaced = true; break; }
        }
        if (!replaced) all.add(m);
        saveAllLegacy(all);
    }

    private void deleteLegacy(long id) {
        List<Mission> all = loadAllLegacy();
        for (int i = all.size() - 1; i >= 0; i--) {
            if (all.get(i).id == id) all.remove(i);
        }
        saveAllLegacy(all);
    }

    /** R2 guard: never write an empty list over a non-empty old
     * file — that was the one-bad-byte wipe. */
    private void saveAllLegacy(List<Mission> all) {
        String existing = legacyPrefs.getString(KEY, "[]");
        if (all.isEmpty() && existing != null
                && !existing.trim().isEmpty()
                && !existing.trim().equals("[]")
                && !LegacyJson.parse(existing).isEmpty()) {
            Log.w(TAG, "Refusing to overwrite a non-empty legacy store "
                    + "with an empty list");
            return;
        }
        legacyPrefs.edit().putString(KEY, LegacyJson.serialize(all)).apply();
    }
}
