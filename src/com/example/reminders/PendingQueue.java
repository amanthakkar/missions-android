package com.example.reminders;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * FIFO queue of fired-but-unanswered popups (v0.5 M2). Replaces the
 * single-slot PendingPopup (v0.4): if two missions fire while one is
 * unanswered, the second no longer overwrites the first — each gets
 * its own waiting notification and they reopen in order.
 *
 * Stored in SharedPreferences as a JSON array of {"id":..,"doing":..}
 * entries, oldest first. Survives the app being killed and the phone
 * restarting (alarms are re-scheduled by AlarmRescheduler; the queue
 * itself never needs re-arming). A mission is removed from the queue
 * the moment the user answers it (Done / Doing / Snooze / defer).
 */
public final class PendingQueue {
    private static final String PREFS = "pending_queue";
    private static final String KEY_QUEUE = "queue_json";
    /** True while an alarm-fired popup is on screen (set by
     * OverlayActivity onResume/onPause). AlarmReceiver uses it to
     * decide whether to launch a popup or just post a waiting
     * notification. Previews count as visible too — a fired mission
     * never interrupts a preview the user is already looking at. */
    private static final String KEY_POPUP_VISIBLE = "popup_visible";

    private PendingQueue() {}

    /** One queued popup: the mission, and whether it is a "Did you
     * do it?" Doing check rather than a due popup. */
    public static final class Entry {
        public final long missionId;
        public final boolean doingCheck;

        public Entry(long missionId, boolean doingCheck) {
            this.missionId = missionId;
            this.doingCheck = doingCheck;
        }
    }

    private static List<Entry> load(Context ctx) {
        List<Entry> out = new ArrayList<Entry>();
        String raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_QUEUE, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                long id = o.optLong("id", -1);
                if (id >= 0) out.add(new Entry(id, o.optBoolean("doing", false)));
            }
        } catch (Exception e) {
            // Corrupted queue: start empty rather than crash. The
            // missions themselves are safe in MissionStore; their
            // alarms are re-scheduled by AlarmRescheduler.
        }
        return out;
    }

    private static void save(Context ctx, List<Entry> queue) {
        JSONArray arr = new JSONArray();
        try {
            for (Entry e : queue) {
                JSONObject o = new JSONObject();
                o.put("id", e.missionId);
                o.put("doing", e.doingCheck);
                arr.put(o);
            }
        } catch (Exception e) {
            return;
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_QUEUE, arr.toString()).apply();
    }

    /** Append a mission to the queue, unless it is already queued. */
    public static void enqueue(Context ctx, long missionId, boolean doingCheck) {
        List<Entry> q = load(ctx);
        for (Entry e : q) {
            if (e.missionId == missionId) return;
        }
        q.add(new Entry(missionId, doingCheck));
        save(ctx, q);
    }

    /** The oldest unanswered popup, or null when the queue is empty. */
    public static Entry peek(Context ctx) {
        List<Entry> q = load(ctx);
        return q.isEmpty() ? null : q.get(0);
    }

    /** Remove a mission from the queue (answered, done, or invalid). */
    public static void remove(Context ctx, long missionId) {
        List<Entry> q = load(ctx);
        boolean changed = false;
        for (int i = q.size() - 1; i >= 0; i--) {
            if (q.get(i).missionId == missionId) {
                q.remove(i);
                changed = true;
            }
        }
        if (changed) save(ctx, q);
    }

    public static boolean contains(Context ctx, long missionId) {
        for (Entry e : load(ctx)) {
            if (e.missionId == missionId) return true;
        }
        return false;
    }

    public static int size(Context ctx) {
        return load(ctx).size();
    }

    /** All queued entries, oldest first (for re-posting notifications). */
    public static List<Entry> all(Context ctx) {
        return load(ctx);
    }

    public static void setPopupVisible(Context ctx, boolean visible) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_POPUP_VISIBLE, visible).apply();
    }

    public static boolean isPopupVisible(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_POPUP_VISIBLE, false);
    }
}
