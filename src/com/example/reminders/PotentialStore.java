package com.example.reminders;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * Potential-missions store (v0.5 M4, §4.5). SQLite table
 * "potentials" (MissionDbHelper schema v2). One row per potential,
 * deduped by sourceRef.
 *
 * Seeding is idempotent: seed() inserts only when no row with the
 * same sourceRef exists IN ANY STATE — a dismissed potential is
 * never re-created on re-seed (R13), and a converted one is never
 * re-proposed. Dismissal never deletes the underlying fact; the row
 * stays, restorable via potential_restored.
 *
 * Potentials never fire, never pop, never count as overdue/failed,
 * and have no alarms — this store is read only by the Potential tab.
 */
public class PotentialStore {
    private static final String TAG = "PotentialStore";

    private final Context appCtx;
    private final MissionDbHelper helper;

    public PotentialStore(Context ctx) {
        appCtx = ctx.getApplicationContext();
        helper = MissionDbHelper.getInstance(appCtx);
    }

    /**
     * Insert a potential unless its sourceRef already exists (any
     * state). Returns true when a new row was inserted, false when
     * the sourceRef was already known (seed dedup — re-seeding is a
     * no-op for that row).
     */
    public boolean seed(Potential p) {
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            Cursor c = db.query(MissionDbHelper.T_POTENTIALS, null,
                    "source_ref=?", new String[]{p.sourceRef},
                    null, null, null);
            boolean exists;
            try {
                exists = c.moveToFirst();
            } finally {
                c.close();
            }
            if (exists) return false;
            db.insertOrThrow(MissionDbHelper.T_POTENTIALS, null, toValues(p));
            return true;
        } catch (Exception e) {
            Log.w(TAG, "seed failed for " + p.sourceRef + ": " + e);
            return false;
        }
    }

    /** Seed many; returns how many were newly inserted. */
    public int seedAll(List<Potential> potentials) {
        int n = 0;
        for (Potential p : potentials) if (seed(p)) n++;
        return n;
    }

    /** All potentials, triage-sorted (due asc, then oldest first). */
    public List<Potential> loadAll() {
        return Potential.sorted(loadAllUnsorted());
    }

    public List<Potential> loadPending() {
        return filterByState(Potential.STATE_PENDING);
    }

    public List<Potential> loadByState(String state) {
        return filterByState(state);
    }

    /** Resurface parked potentials whose park time has passed
     * (v0.8 §2): parked → pending, recorded as
     * "potential_resurfaced". Runs on app open; never a popup.
     * Returns how many resurfaced. */
    public int resurfaceDue() {
        int n = 0;
        long now = System.currentTimeMillis();
        for (Potential p : loadByState(Potential.STATE_PARKED)) {
            if (!p.isParkDue(now)) continue;
            p.applyResurface();
            save(p);
            Outbox.record(appCtx, 0, "potential_resurfaced", "aman",
                    OutboxPolicy.pair("potential_id", p.potentialId));
            n++;
        }
        if (n > 0) {
            Log.i(TAG, "resurfaced " + n + " parked potential(s)");
        }
        return n;
    }

    public int countPending() {
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.rawQuery("SELECT COUNT(*) FROM "
                    + MissionDbHelper.T_POTENTIALS + " WHERE state=?",
                    new String[]{Potential.STATE_PENDING});
            try {
                if (c.moveToFirst()) return c.getInt(0);
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "countPending failed: " + e);
        }
        return 0;
    }

    public Potential loadById(String potentialId) {
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.query(MissionDbHelper.T_POTENTIALS, null,
                    "potential_id=?", new String[]{potentialId},
                    null, null, null);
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

    public Potential loadBySourceRef(String sourceRef) {
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.query(MissionDbHelper.T_POTENTIALS, null,
                    "source_ref=?", new String[]{sourceRef},
                    null, null, null);
            try {
                if (c.moveToFirst()) return fromCursor(c);
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "loadBySourceRef failed: " + e);
        }
        return null;
    }

    /** Persist a state change (convert / delete / restore). */
    public void save(Potential p) {
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            ContentValues v = toValues(p);
            db.update(MissionDbHelper.T_POTENTIALS, v,
                    "potential_id=?", new String[]{p.potentialId});
        } catch (Exception e) {
            Log.w(TAG, "save failed for " + p.potentialId + ": " + e);
        }
    }

    /** Insert a user-added potential (source "user"). */
    public void addManual(Potential p) {
        try {
            SQLiteDatabase db = helper.getWritableDatabase();
            db.insertOrThrow(MissionDbHelper.T_POTENTIALS, null, toValues(p));
        } catch (Exception e) {
            Log.w(TAG, "addManual failed: " + e);
        }
    }

    private List<Potential> filterByState(String state) {
        List<Potential> out = new ArrayList<Potential>();
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.query(MissionDbHelper.T_POTENTIALS, null,
                    "state=?", new String[]{state}, null, null, null);
            try {
                while (c.moveToNext()) out.add(fromCursor(c));
            } finally {
                c.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "filterByState failed: " + e);
        }
        return Potential.sorted(out);
    }

    private List<Potential> loadAllUnsorted() {
        List<Potential> out = new ArrayList<Potential>();
        try {
            SQLiteDatabase db = helper.getReadableDatabase();
            Cursor c = db.query(MissionDbHelper.T_POTENTIALS, null,
                    null, null, null, null, null);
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

    private static ContentValues toValues(Potential p) {
        ContentValues v = new ContentValues();
        v.put("potential_id", p.potentialId);
        v.put("title", p.title);
        v.put("details", p.details);
        v.put("list", p.list);
        v.put("due", p.dueMillis);
        v.put("source", p.source);
        v.put("source_ref", p.sourceRef);
        v.put("state", p.state);
        v.put("revision", p.revision);
        v.put("created_at", p.createdAt);
        v.put("parked_until", p.parkedUntilMillis);
        return v;
    }

    private static Potential fromCursor(Cursor c) {
        Potential p = new Potential();
        p.id = c.getLong(c.getColumnIndexOrThrow("id"));
        p.potentialId = c.getString(c.getColumnIndexOrThrow("potential_id"));
        p.title = c.getString(c.getColumnIndexOrThrow("title"));
        p.details = c.getString(c.getColumnIndexOrThrow("details"));
        p.list = c.getString(c.getColumnIndexOrThrow("list"));
        p.dueMillis = c.getLong(c.getColumnIndexOrThrow("due"));
        p.source = c.getString(c.getColumnIndexOrThrow("source"));
        p.sourceRef = c.getString(c.getColumnIndexOrThrow("source_ref"));
        p.state = c.getString(c.getColumnIndexOrThrow("state"));
        p.revision = c.getLong(c.getColumnIndexOrThrow("revision"));
        p.createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
        // v0.8 column: absent on a pre-v0.8 database — read
        // defensively (0 = not parked).
        int parkedIdx = c.getColumnIndex("parked_until");
        p.parkedUntilMillis = parkedIdx < 0 ? 0 : c.getLong(parkedIdx);
        return p;
    }
}
