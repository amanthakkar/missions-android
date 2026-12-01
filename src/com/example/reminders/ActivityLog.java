package com.example.reminders;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * A tiny append-only activity log, kept in SharedPreferences.
 * Visible in the app's Profile tab so the user can see that missions
 * fired and taps were recorded. Capped at 50 entries, newest first.
 *
 * Entries are honest about the backend state: until the tap-back
 * endpoint exists, taps are recorded as saved locally.
 */
public class ActivityLog {
    private static final String PREFS = "activity_log";
    private static final String KEY = "entries_json";
    private static final int MAX = 50;

    public static void log(Context ctx, String entry) {
        List<String> all = load(ctx);
        String when = android.text.format.DateFormat
                .format("h:mm a", System.currentTimeMillis()).toString();
        all.add(0, when + "  " + entry);
        while (all.size() > MAX) all.remove(all.size() - 1);
        JSONArray arr = new JSONArray();
        for (String s : all) arr.put(s);
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, arr.toString()).apply();
    }

    /** The most recent lines (newest first), capped at `limit` —
     * the history side of local search (v0.8 §2). */
    public static List<String> recentLines(Context ctx, int limit) {
        List<String> all = load(ctx);
        if (all.size() <= limit) return all;
        return new ArrayList<String>(all.subList(0, limit));
    }

    public static List<String> load(Context ctx) {
        List<String> out = new ArrayList<String>();
        String raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY, "[]");
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) out.add(arr.getString(i));
        } catch (Exception e) {
            // corrupted log: start fresh
        }
        return out;
    }
}
