package com.example.reminders;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Missions whose due time passed while the phone was off (or the app
 * was force-stopped) and whose alarm therefore never fired (v0.5 M2).
 * They are NOT re-fired all at once on the next open — they surface
 * in the list as overdue, in a banner, and in Diagnostics, and the
 * user acts on them (Done / Snooze) like any overdue mission.
 *
 * Marked only by AlarmRescheduler after a reboot. Entries are pruned
 * lazily: an entry stops counting the moment its mission is done,
 * deleted, re-scheduled into the future, or fired (its alarm did fire
 * after all — see AlarmReceiver, which clears the flag on fire).
 */
public final class MissedMissions {
    private static final String PREFS = "missed_missions";
    private static final String KEY_IDS = "ids";

    private MissedMissions() {}

    public static void mark(Context ctx, long missionId) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> ids = new HashSet<String>(p.getStringSet(KEY_IDS, new HashSet<String>()));
        if (ids.add(String.valueOf(missionId))) {
            p.edit().putStringSet(KEY_IDS, ids).apply();
        }
    }

    public static void clear(Context ctx, long missionId) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> ids = new HashSet<String>(p.getStringSet(KEY_IDS, new HashSet<String>()));
        if (ids.remove(String.valueOf(missionId))) {
            p.edit().putStringSet(KEY_IDS, ids).apply();
        }
    }

    public static void clearAll(Context ctx) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_IDS).apply();
    }

    /** Missions that are still active and still overdue — the ones
     * the banner and Diagnostics should show. */
    public static List<Mission> activeMissed(Context ctx) {
        MissionStore store = new MissionStore(ctx);
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> ids = p.getStringSet(KEY_IDS, new HashSet<String>());
        List<Mission> out = new ArrayList<Mission>();
        long now = System.currentTimeMillis();
        for (String s : ids) {
            try {
                Mission m = store.loadById(Long.parseLong(s));
                if (m != null && !m.done && m.dueMillis > 0 && m.dueMillis < now) {
                    out.add(m);
                }
            } catch (NumberFormatException e) {
                // A bad id in the set: ignored here, pruned by prune().
            }
        }
        return out;
    }

    /** Drop stored ids whose mission is done, deleted, or no longer
     * overdue — keeps the set from growing stale entries forever. */
    public static void prune(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> ids = new HashSet<String>(p.getStringSet(KEY_IDS, new HashSet<String>()));
        if (ids.isEmpty()) return;
        MissionStore store = new MissionStore(ctx);
        long now = System.currentTimeMillis();
        boolean changed = false;
        Set<String> keep = new HashSet<String>();
        for (String s : ids) {
            try {
                Mission m = store.loadById(Long.parseLong(s));
                if (m != null && !m.done && m.dueMillis > 0 && m.dueMillis < now) {
                    keep.add(s);
                } else {
                    changed = true;
                }
            } catch (NumberFormatException e) {
                changed = true;
            }
        }
        if (changed) p.edit().putStringSet(KEY_IDS, keep).apply();
    }
}
