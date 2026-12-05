package com.example.reminders;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Arrays;
import java.util.List;

/**
 * v0.8 settings (brief §3, §5, §9). One SharedPreferences file,
 * plain keys, sane defaults — Profile edits these, the engines
 * read them. Nothing here is a secret: no tokens, no URLs.
 *
 * - blocker_threshold: snooze count that opens the blocked prompt
 *   (default 4; brief §5 supersedes v0.7's 2).
 * - preferred_slots: comma list "HH:MM" the policy engine prefers
 *   when it moves a flexible mission (default 08:00,11:00,12:00,
 *   16:00,18:00).
 * - mode: "home" / "work" / "auto" — the owner's current context
 *   for location-aware rescheduling (manual switch in Profile;
 *   "auto" only when a geofence is actually registered).
 * - home_lat / home_lng: home geofence centre (set once in
 *   Profile from the current location, or typed in).
 * - arrival_delay_min: minutes after arrival before the
 *   walkthrough fires (default 12, range 10–15 per §3).
 * - night_checklist: JSON array of checklist labels for the 9 PM
 *   routine (default RoutineEngine.DEFAULT_NIGHT_CHECKLIST).
 * - night_enabled / arrival_enabled: routine on/off switches.
 * - respect_dnd: flexible popups become notifications under DND
 *   (default true); hard deadlines still pop up.
 */
public final class Prefs {
    private Prefs() {}

    public static final String FILE = "missions_prefs";

    public static final String KEY_BLOCKER_THRESHOLD = "blocker_threshold";
    public static final String KEY_PREFERRED_SLOTS = "preferred_slots";
    public static final String KEY_MODE = "mode";
    public static final String KEY_HOME_LAT = "home_lat";
    public static final String KEY_HOME_LNG = "home_lng";
    public static final String KEY_ARRIVAL_DELAY_MIN = "arrival_delay_min";
    public static final String KEY_NIGHT_CHECKLIST = "night_checklist";
    public static final String KEY_NIGHT_ENABLED = "night_enabled";
    public static final String KEY_ARRIVAL_ENABLED = "arrival_enabled";
    public static final String KEY_RESPECT_DND = "respect_dnd";
    public static final String KEY_ARRIVAL_ENTRY = "arrival_entry_millis";
    public static final String KEY_LAST_ARRIVAL_FIRE = "last_arrival_fire_millis";
    public static final String KEY_AUTO_CHANGE_LOG = "auto_change_log";

    public static final String MODE_HOME = "home";
    public static final String MODE_WORK = "work";
    public static final String MODE_AUTO = "auto";

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static int blockerThreshold(Context ctx) {
        int t = prefs(ctx).getInt(KEY_BLOCKER_THRESHOLD,
                PostAction.DEFAULT_BLOCKER_THRESHOLD);
        return t < 1 ? 1 : t;
    }

    public static void setBlockerThreshold(Context ctx, int threshold) {
        prefs(ctx).edit().putInt(KEY_BLOCKER_THRESHOLD,
                threshold < 1 ? 1 : threshold).apply();
    }

    public static String preferredSlotsRaw(Context ctx) {
        return prefs(ctx).getString(KEY_PREFERRED_SLOTS,
                SnoozeSlots.serializePreferredSlots(
                        Arrays.asList(SnoozeSlots.DEFAULT_PREFERRED_SLOTS)));
    }

    public static List<String> preferredSlots(Context ctx) {
        return SnoozeSlots.parsePreferredSlots(preferredSlotsRaw(ctx));
    }

    public static void setPreferredSlots(Context ctx, String raw) {
        prefs(ctx).edit().putString(KEY_PREFERRED_SLOTS, raw).apply();
    }

    public static String mode(Context ctx) {
        return prefs(ctx).getString(KEY_MODE, MODE_HOME);
    }

    public static void setMode(Context ctx, String mode) {
        prefs(ctx).edit().putString(KEY_MODE, mode).apply();
    }

    public static boolean hasHomeLocation(Context ctx) {
        SharedPreferences p = prefs(ctx);
        return p.contains(KEY_HOME_LAT) && p.contains(KEY_HOME_LNG);
    }

    public static double homeLat(Context ctx) {
        return (double) prefs(ctx).getFloat(KEY_HOME_LAT, 0f);
    }

    public static double homeLng(Context ctx) {
        return (double) prefs(ctx).getFloat(KEY_HOME_LNG, 0f);
    }

    public static void setHomeLocation(Context ctx, double lat, double lng) {
        prefs(ctx).edit()
                .putFloat(KEY_HOME_LAT, (float) lat)
                .putFloat(KEY_HOME_LNG, (float) lng)
                .apply();
    }

    public static int arrivalDelayMin(Context ctx) {
        int d = prefs(ctx).getInt(KEY_ARRIVAL_DELAY_MIN,
                (int) (RoutineEngine.DEFAULT_ARRIVAL_DELAY_MILLIS / 60000L));
        int min = (int) (RoutineEngine.MIN_ARRIVAL_DELAY_MILLIS / 60000L);
        int max = (int) (RoutineEngine.MAX_ARRIVAL_DELAY_MILLIS / 60000L);
        if (d < min) d = min;
        if (d > max) d = max;
        return d;
    }

    public static void setArrivalDelayMin(Context ctx, int minutes) {
        prefs(ctx).edit().putInt(KEY_ARRIVAL_DELAY_MIN, minutes).apply();
    }

    public static String nightChecklistRaw(Context ctx) {
        return prefs(ctx).getString(KEY_NIGHT_CHECKLIST,
                RoutineEngine.serializeTemplate(
                        RoutineEngine.DEFAULT_NIGHT_CHECKLIST));
    }

    public static String[] nightChecklist(Context ctx) {
        return RoutineEngine.parseTemplate(nightChecklistRaw(ctx));
    }

    public static void setNightChecklist(Context ctx, String rawJson) {
        prefs(ctx).edit().putString(KEY_NIGHT_CHECKLIST, rawJson).apply();
    }

    public static boolean nightEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_NIGHT_ENABLED, true);
    }

    public static void setNightEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_NIGHT_ENABLED, enabled).apply();
    }

    public static boolean arrivalEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_ARRIVAL_ENABLED, true);
    }

    public static void setArrivalEnabled(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_ARRIVAL_ENABLED, enabled).apply();
    }

    public static boolean respectDnd(Context ctx) {
        return prefs(ctx).getBoolean(KEY_RESPECT_DND, true);
    }

    public static void setRespectDnd(Context ctx, boolean respect) {
        prefs(ctx).edit().putBoolean(KEY_RESPECT_DND, respect).apply();
    }

    /** Experiments panel (v0.9): per-experiment override. Only
     * stored when the owner flips a switch; absent means the
     * shipped default (Experiments.defaultOn). */
    public static boolean expEnabled(Context ctx, String id,
                                     boolean defaultOn) {
        if (id == null) return defaultOn;
        return prefs(ctx).getBoolean("exp_" + id, defaultOn);
    }

    public static void setExpEnabled(Context ctx, String id, boolean on) {
        if (id == null) return;
        prefs(ctx).edit().putBoolean("exp_" + id, on).apply();
    }

    /** Automatic-change log (v0.9): one encoded string, owned by
     * AutoChangeLog (encode/decode). */
    public static String autoChangeLogRaw(Context ctx) {
        return prefs(ctx).getString(KEY_AUTO_CHANGE_LOG, "");
    }

    public static void setAutoChangeLogRaw(Context ctx, String raw) {
        prefs(ctx).edit().putString(KEY_AUTO_CHANGE_LOG,
                raw == null ? "" : raw).apply();
    }

    /** Home-geofence entry time (0 = not currently home / no
     * entry recorded). Set by GeofenceReceiver on ENTER, cleared
     * on EXIT. */
    public static long homeEntryMillis(Context ctx) {
        return prefs(ctx).getLong(KEY_ARRIVAL_ENTRY, 0);
    }

    public static void setHomeEntryMillis(Context ctx, long millis) {
        prefs(ctx).edit().putLong(KEY_ARRIVAL_ENTRY, millis).apply();
    }

    /** Last time the arrival routine fired (cooldown anchor). */
    public static long lastArrivalFireMillis(Context ctx) {
        return prefs(ctx).getLong(KEY_LAST_ARRIVAL_FIRE, 0);
    }

    public static void setLastArrivalFireMillis(Context ctx, long millis) {
        prefs(ctx).edit().putLong(KEY_LAST_ARRIVAL_FIRE, millis).apply();
    }
}
