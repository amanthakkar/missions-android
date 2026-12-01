package com.example.reminders;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * Watching / Waiting store (v0.8, brief §2). SQLite table
 * "monitors" (MissionDbHelper schema v4).
 *
 * A monitor is something Muse is actually watching: an expected
 * outcome, a next check, an external deadline and a last verified
 * status. Monitors are NEVER invented locally — rows arrive only
 * from Anton via the Worker GET /monitors read-model (WorkerSyncClient
 * .pullMonitors) or from an authorized /api/v1 monitor_updated event.
 * An empty table honestly means "no monitors confirmed", and the UI
 * says exactly that. Monitors are not failed personal tasks: when
 * owner action becomes necessary, Anton promotes one to a real
 * mission instead of duplicating it here.
 */
public class MonitorStore {
    private static final String TAG = "MonitorStore";

    private final Context appCtx;
    private final MissionDbHelper helper;

    public MonitorStore(Context ctx) {
        appCtx = ctx.getApplicationContext();
        helper = MissionDbHelper.getInstance(appCtx);
    }

    /** One monitored item. */
    public static final class Monitor {
        public String id;
        public String title;
        public String expectedOutcome;
        public long nextCheckMillis;
        public long externalDeadlineMillis;
        public String lastStatus;
        public long lastVerifiedMillis;
        public String source;
        public long updatedAtMillis;

        public Monitor() {}
    }

    /** Insert or replace one monitor (upsert by id). */
    public void upsert(Monitor mon) {
        if (mon == null || mon.id == null) return;
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.insertWithOnConflict(MissionDbHelper.T_MONITORS, null,
                    toValues(mon), SQLiteDatabase.CONFLICT_REPLACE);
        } catch (Exception e) {
            Log.w(TAG, "upsert failed for " + mon.id + ": " + e);
        }
    }

    /** Upsert many; returns how many were written. */
    public int upsertAll(List<Monitor> monitors) {
        int n = 0;
        for (Monitor m : monitors) {
            upsert(m);
            n++;
        }
        return n;
    }

    /** All monitors, soonest next-check first. */
    public List<Monitor> loadAll() {
        List<Monitor> out = new ArrayList<Monitor>();
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.query(MissionDbHelper.T_MONITORS, null,
                    null, null, null, null, "next_check ASC");
            try {
                while (c.moveToNext()) out.add(fromCursor(c));
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "loadAll failed: " + e);
        }
        return out;
    }

    public int count() {
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.rawQuery("SELECT COUNT(*) FROM "
                    + MissionDbHelper.T_MONITORS, null);
            try {
                if (c.moveToFirst()) return c.getInt(0);
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "count failed: " + e);
        }
        return 0;
    }

    /** Remove a monitor (Anton deleted it server-side). */
    public void delete(String id) {
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.delete(MissionDbHelper.T_MONITORS,
                    "id=?", new String[]{id});
        } catch (Exception e) {
            Log.w(TAG, "delete failed for " + id + ": " + e);
        }
    }

    private static ContentValues toValues(Monitor m) {
        ContentValues v = new ContentValues();
        v.put("id", m.id);
        v.put("title", m.title);
        v.put("expected_outcome", m.expectedOutcome);
        v.put("next_check", m.nextCheckMillis);
        v.put("external_deadline", m.externalDeadlineMillis);
        v.put("last_status", m.lastStatus);
        v.put("last_verified", m.lastVerifiedMillis);
        v.put("source", m.source);
        v.put("updated_at", m.updatedAtMillis);
        return v;
    }

    private static Monitor fromCursor(Cursor c) {
        Monitor m = new Monitor();
        m.id = c.getString(c.getColumnIndexOrThrow("id"));
        m.title = c.getString(c.getColumnIndexOrThrow("title"));
        m.expectedOutcome = c.getString(c.getColumnIndexOrThrow("expected_outcome"));
        m.nextCheckMillis = c.getLong(c.getColumnIndexOrThrow("next_check"));
        m.externalDeadlineMillis = c.getLong(c.getColumnIndexOrThrow("external_deadline"));
        m.lastStatus = c.getString(c.getColumnIndexOrThrow("last_status"));
        m.lastVerifiedMillis = c.getLong(c.getColumnIndexOrThrow("last_verified"));
        m.source = c.getString(c.getColumnIndexOrThrow("source"));
        m.updatedAtMillis = c.getLong(c.getColumnIndexOrThrow("updated_at"));
        return m;
    }
}
