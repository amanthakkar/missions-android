package com.example.reminders;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

/**
 * SQLite store (v0.5 M3). Replaces the hand-rolled JSON file that
 * could lose every mission from one bad byte (risk R2).
 *
 * Database: missions.db, version 3 (v0.7 adds recurrence).
 * - missions: one row per mission (all Mission fields; id is the
 *   same long id the JSON store used, so migration is 1:1).
 * - events: the offline outbox (§4.3) — every local mutation writes
 *   its event here first, then applies locally.
 * - potentials: the Potential inbox (§4.5) — one row per candidate
 *   mission, deduped by source_ref.
 * - meta: key/value flags — json_migrated, migrated_count, and any
 *   migration error, so Diagnostics can report the migration state.
 *
 * One helper instance per process (getInstance); SQLiteOpenHelper
 * serializes concurrent access from the UI thread and the sync
 * background thread. No new permissions — SQLite is framework API.
 */
public class MissionDbHelper extends SQLiteOpenHelper {
    private static final String TAG = "MissionDb";
    private static final String DB_NAME = "missions.db";
    private static final int DB_VERSION = 3;

    static final String T_MISSIONS = "missions";
    static final String T_EVENTS = "events";
    static final String T_META = "meta";
    static final String T_POTENTIALS = "potentials";

    static final String META_MIGRATED = "json_migrated";
    static final String META_MIGRATED_COUNT = "migrated_count";
    static final String META_MIGRATION_ERROR = "json_migration_error";

    private static MissionDbHelper instance;

    public static synchronized MissionDbHelper getInstance(Context ctx) {
        if (instance == null) {
            instance = new MissionDbHelper(ctx.getApplicationContext());
        }
        return instance;
    }

    private MissionDbHelper(Context ctx) {
        super(ctx, DB_NAME, null, DB_VERSION);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + T_MISSIONS + " ("
                + "id INTEGER PRIMARY KEY, "
                + "title TEXT NOT NULL, "
                + "due INTEGER NOT NULL DEFAULT 0, "
                + "done INTEGER NOT NULL DEFAULT 0, "
                + "delays INTEGER NOT NULL DEFAULT 0, "
                + "sheet_id TEXT, "
                + "list TEXT, "
                + "details TEXT, "
                + "failed INTEGER NOT NULL DEFAULT 0, "
                + "doing_until INTEGER NOT NULL DEFAULT 0, "
                + "defer_until INTEGER NOT NULL DEFAULT 0, "
                + "location TEXT, "
                + "recurrence TEXT, "
                + "occurrence_start INTEGER NOT NULL DEFAULT 0, "
                + "occurrence_index INTEGER NOT NULL DEFAULT 0, "
                + "failed_streak INTEGER NOT NULL DEFAULT 0, "
                + "blocked_reason TEXT)");
        db.execSQL("CREATE INDEX idx_missions_sheet ON "
                + T_MISSIONS + "(sheet_id)");
        db.execSQL("CREATE TABLE " + T_EVENTS + " ("
                + "event_id TEXT PRIMARY KEY, "
                + "mission_id INTEGER NOT NULL, "
                + "occurrence_id TEXT, "
                + "type TEXT NOT NULL, "
                + "actor TEXT NOT NULL, "
                + "client_time INTEGER NOT NULL, "
                + "payload TEXT, "
                + "status TEXT NOT NULL DEFAULT 'pending', "
                + "attempts INTEGER NOT NULL DEFAULT 0, "
                + "next_retry INTEGER NOT NULL DEFAULT 0, "
                + "created_at INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX idx_events_status ON "
                + T_EVENTS + "(status, next_retry)");
        db.execSQL("CREATE TABLE " + T_META + " ("
                + "key TEXT PRIMARY KEY, "
                + "value TEXT)");
        db.execSQL("CREATE TABLE " + T_POTENTIALS + " ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                + "potential_id TEXT NOT NULL UNIQUE, "
                + "title TEXT NOT NULL, "
                + "details TEXT, "
                + "list TEXT, "
                + "due INTEGER NOT NULL DEFAULT 0, "
                + "source TEXT, "
                + "source_ref TEXT NOT NULL UNIQUE, "
                + "state TEXT NOT NULL DEFAULT 'pending', "
                + "revision INTEGER NOT NULL DEFAULT 1, "
                + "created_at INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX idx_potentials_state ON "
                + T_POTENTIALS + "(state)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // v1 -> v2 (v0.5 M4): add the potentials table. Existing
        // missions/events rows are untouched.
        if (oldVersion < 2) {
            db.execSQL("CREATE TABLE IF NOT EXISTS " + T_POTENTIALS + " ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "potential_id TEXT NOT NULL UNIQUE, "
                    + "title TEXT NOT NULL, "
                    + "details TEXT, "
                    + "list TEXT, "
                    + "due INTEGER NOT NULL DEFAULT 0, "
                    + "source TEXT, "
                    + "source_ref TEXT NOT NULL UNIQUE, "
                    + "state TEXT NOT NULL DEFAULT 'pending', "
                    + "revision INTEGER NOT NULL DEFAULT 1, "
                    + "created_at INTEGER NOT NULL)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_potentials_state ON "
                    + T_POTENTIALS + "(state)");
            Log.i(TAG, "onUpgrade 1 -> 2: potentials table created");
        }
        // v2 -> v3 (v0.7): recurrence columns on missions. Existing
        // rows get the defaults (no repeat, occurrence 0, streak 0)
        // — every pre-v0.7 mission behaves exactly as before.
        // v0.7.1: each ALTER is idempotent (checks PRAGMA first) —
        // a database that already has a column (e.g. a previous
        // upgrade attempt got partway) must never fail the whole
        // upgrade and leave the app unable to open its store.
        if (oldVersion < 3) {
            addColumnIfMissing(db, T_MISSIONS, "recurrence", "TEXT");
            addColumnIfMissing(db, T_MISSIONS, "occurrence_start",
                    "INTEGER NOT NULL DEFAULT 0");
            addColumnIfMissing(db, T_MISSIONS, "occurrence_index",
                    "INTEGER NOT NULL DEFAULT 0");
            addColumnIfMissing(db, T_MISSIONS, "failed_streak",
                    "INTEGER NOT NULL DEFAULT 0");
            addColumnIfMissing(db, T_MISSIONS, "blocked_reason", "TEXT");
            Log.i(TAG, "onUpgrade 2 -> 3: recurrence columns added");
        }
    }

    /** ALTER TABLE ... ADD COLUMN, only when the column is absent.
     * SQLite has no IF NOT EXISTS for ADD COLUMN, so check PRAGMA
     * table_info first. Never throws (a failed ALTER is logged and
     * the upgrade continues — the readers degrade gracefully). */
    private static void addColumnIfMissing(SQLiteDatabase db, String table,
                                           String column, String definition) {
        try {
            Cursor c = db.rawQuery("PRAGMA table_info(" + table + ")",
                    null);
            try {
                while (c.moveToNext()) {
                    if (column.equals(c.getString(1))) return;
                }
            } finally {
                c.close();
            }
            db.execSQL("ALTER TABLE " + table + " ADD COLUMN "
                    + column + " " + definition);
        } catch (Exception e) {
            Log.w(TAG, "addColumnIfMissing " + table + "." + column
                    + " failed: " + e);
        }
    }

    /** Read a meta flag (null when absent). Never throws. */
    public String getMeta(String key) {
        try {
            SQLiteDatabase db = getReadableDatabase();
            Cursor c = db.query(T_META, new String[]{"value"},
                    "key=?", new String[]{key}, null, null, null);
            try {
                if (c.moveToFirst()) return c.getString(0);
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "getMeta failed: " + e);
        }
        return null;
    }

    /** Write a meta flag. Never throws. */
    public void putMeta(String key, String value) {
        try {
            SQLiteDatabase db = getWritableDatabase();
            db.execSQL("INSERT OR REPLACE INTO " + T_META
                    + "(key, value) VALUES (?, ?)",
                    new Object[]{key, value});
        } catch (Exception e) {
            Log.w(TAG, "putMeta failed: " + e);
        }
    }
}
