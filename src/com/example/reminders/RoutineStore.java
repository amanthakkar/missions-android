package com.example.reminders;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Home-routine store (v0.8, brief §3). SQLite tables "routines"
 * and "routine_items" (MissionDbHelper schema v4).
 *
 * One routine row per occurrence (arrival walkthrough or nightly
 * 9 PM pass): kind, trigger, state and timestamps. One item row per
 * checklist entry with its outcome (done / skip / not-needed /
 * pending) and completion time — the history Anton uses to suggest
 * what is due. Trigger history is queryable so the owner can see
 * why a routine fired, or why it did not (suppressed reason is
 * stored on the routine row when a trigger was evaluated but
 * dropped).
 *
 * Routines are missions' quieter cousin: they never enter the
 * mission list, never count as overdue/failed, and never pop up
 * more than once per occurrence (dedup lives in RoutineEngine;
 * this store is the durable record of it).
 */
public class RoutineStore {
    private static final String TAG = "RoutineStore";

    private final Context appCtx;
    private final MissionDbHelper helper;

    public RoutineStore(Context ctx) {
        appCtx = ctx.getApplicationContext();
        helper = MissionDbHelper.getInstance(appCtx);
    }

    public static final String KIND_ARRIVAL = "arrival";
    public static final String KIND_NIGHT = "night";

    public static final String STATE_PENDING = "pending";
    public static final String STATE_FIRED = "fired";
    public static final String STATE_DONE = "done";
    public static final String STATE_SUPPRESSED = "suppressed";

    /** One routine occurrence. */
    public static final class Routine {
        public String id;
        public String kind;
        public String title;
        public String trigger;
        public String state;
        public long createdAt;
        public long firedAt;
        /** Why a trigger was suppressed (null when it fired). */
        public String suppressedReason;

        public Routine() {}
    }

    /** One checklist item outcome. */
    public static final class Item {
        public long id;
        public String routineId;
        public String label;
        public String outcome;
        public long doneAt;

        public Item() {}
    }

    /** Create a routine occurrence with its checklist items (all
     * pending). Returns the routine id. */
    public String create(String kind, String title, String trigger,
                         String[] labels) {
        String id = UUID.randomUUID().toString();
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.beginTransaction();
            try {
                ContentValues v = new ContentValues();
                v.put("id", id);
                v.put("kind", kind);
                v.put("title", title);
                v.put("trigger", trigger);
                v.put("state", STATE_PENDING);
                v.put("created_at", System.currentTimeMillis());
                v.put("fired_at", 0);
                db.insertOrThrow(MissionDbHelper.T_ROUTINES, null, v);
                if (labels != null) {
                    for (String label : labels) {
                        ContentValues iv = new ContentValues();
                        iv.put("routine_id", id);
                        iv.put("label", label);
                        iv.put("outcome", RoutineEngine.OUTCOME_PENDING);
                        iv.put("done_at", 0);
                        db.insertOrThrow(MissionDbHelper.T_ROUTINE_ITEMS, null, iv);
                    }
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Exception e) {
            Log.w(TAG, "create failed: " + e);
            return null;
        }
        return id;
    }

    /** Record a trigger evaluation that did NOT fire (history). */
    public String recordSuppressed(String kind, String trigger, String reason) {
        String id = UUID.randomUUID().toString();
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            ContentValues v = new ContentValues();
            v.put("id", id);
            v.put("kind", kind);
            v.put("title", kind.equals(KIND_ARRIVAL)
                    ? "Arrival walkthrough" : "Nightly pass");
            v.put("trigger", trigger);
            v.put("state", STATE_SUPPRESSED);
            v.put("created_at", System.currentTimeMillis());
            v.put("fired_at", 0);
            v.put("suppressed_reason", reason);
            db.insertOrThrow(MissionDbHelper.T_ROUTINES, null, v);
        } catch (Exception e) {
            Log.w(TAG, "recordSuppressed failed: " + e);
            return null;
        }
        return id;
    }

    /** Mark a routine fired (popup shown). */
    public void markFired(String routineId) {
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            ContentValues v = new ContentValues();
            v.put("state", STATE_FIRED);
            v.put("fired_at", System.currentTimeMillis());
            db.update(MissionDbHelper.T_ROUTINES, v,
                    "id=?", new String[]{routineId});
        } catch (Exception e) {
            Log.w(TAG, "markFired failed: " + e);
        }
    }

    /** Mark a routine done (checklist finished / dismissed). */
    public void markDone(String routineId) {
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            ContentValues v = new ContentValues();
            v.put("state", STATE_DONE);
            db.update(MissionDbHelper.T_ROUTINES, v,
                    "id=?", new String[]{routineId});
        } catch (Exception e) {
            Log.w(TAG, "markDone failed: " + e);
        }
    }

    /** Set one item's outcome. */
    public void setItemOutcome(long itemId, String outcome) {
        if (!RoutineEngine.isValidOutcome(outcome)) return;
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            ContentValues v = new ContentValues();
            v.put("outcome", outcome);
            v.put("done_at", System.currentTimeMillis());
            db.update(MissionDbHelper.T_ROUTINE_ITEMS, v,
                    "id=?", new String[]{String.valueOf(itemId)});
        } catch (Exception e) {
            Log.w(TAG, "setItemOutcome failed: " + e);
        }
    }

    /** Items for one routine, in checklist order. */
    public List<Item> loadItems(String routineId) {
        List<Item> out = new ArrayList<Item>();
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.query(MissionDbHelper.T_ROUTINE_ITEMS, null,
                    "routine_id=?", new String[]{routineId},
                    null, null, "id ASC");
            try {
                while (c.moveToNext()) {
                    Item it = new Item();
                    it.id = c.getLong(c.getColumnIndexOrThrow("id"));
                    it.routineId = c.getString(c.getColumnIndexOrThrow("routine_id"));
                    it.label = c.getString(c.getColumnIndexOrThrow("label"));
                    it.outcome = c.getString(c.getColumnIndexOrThrow("outcome"));
                    it.doneAt = c.getLong(c.getColumnIndexOrThrow("done_at"));
                    out.add(it);
                }
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "loadItems failed: " + e);
        }
        return out;
    }

    /** One routine by id, or null. Used by the FIFO popup path
     * (v0.9) to validate a queued routine before showing it. */
    public Routine loadById(String id) {
        if (id == null) return null;
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.query(MissionDbHelper.T_ROUTINES, null,
                    "id=?", new String[]{id},
                    null, null, null, "1");
            try {
                if (c.moveToFirst()) return fromCursor(c);
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "loadById failed: " + e);
        }
        return null;
    }

    /** The latest pending/fired routine of a kind (the one the popup
     * should show), or null. */
    public Routine latestOpen(String kind) {
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.query(MissionDbHelper.T_ROUTINES, null,
                    "kind=? AND state IN ('pending','fired')",
                    new String[]{kind}, null, null, "created_at DESC", "1");
            try {
                if (c.moveToFirst()) return fromCursor(c);
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "latestOpen failed: " + e);
        }
        return null;
    }

    /** Most recent fired run of a kind (for dedup: nightly = one per
     * calendar day; arrival = cooldown). Returns fired_at or 0. */
    public long lastFiredMillis(String kind) {
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.rawQuery("SELECT MAX(fired_at) FROM "
                    + MissionDbHelper.T_ROUTINES
                    + " WHERE kind=? AND state IN ('fired','done')",
                    new String[]{kind});
            try {
                if (c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "lastFiredMillis failed: " + e);
        }
        return 0;
    }

    /** Recent trigger history, newest first (for the Profile view). */
    public List<Routine> recentHistory(int limit) {
        List<Routine> out = new ArrayList<Routine>();
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.query(MissionDbHelper.T_ROUTINES, null,
                    null, null, null, null, "created_at DESC",
                    String.valueOf(limit));
            try {
                while (c.moveToNext()) out.add(fromCursor(c));
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "recentHistory failed: " + e);
        }
        return out;
    }

    private static Routine fromCursor(Cursor c) {
        Routine r = new Routine();
        r.id = c.getString(c.getColumnIndexOrThrow("id"));
        r.kind = c.getString(c.getColumnIndexOrThrow("kind"));
        r.title = c.getString(c.getColumnIndexOrThrow("title"));
        r.trigger = c.getString(c.getColumnIndexOrThrow("trigger"));
        r.state = c.getString(c.getColumnIndexOrThrow("state"));
        r.createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
        r.firedAt = c.getLong(c.getColumnIndexOrThrow("fired_at"));
        r.suppressedReason = c.getString(c.getColumnIndexOrThrow("suppressed_reason"));
        return r;
    }
}
