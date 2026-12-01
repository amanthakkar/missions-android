package com.example.reminders;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.format.DateFormat;

import java.util.Calendar;

/**
 * Diagnostics v1 (v0.5 M1): the numbers behind "is the app healthy".
 * Read-only helpers over the existing stores — no new permissions.
 *
 * - Last sheet sync + result: recorded by MainActivity.runSync.
 * - Next scheduled alarm: the earliest due/Doing alarm among active
 *   missions, computed from MissionStore (no AlarmManager API exists
 *   for "what alarms are scheduled").
 * - Pending events: the real outbox count (v0.5 M3).
 * - Local store: SQLite migration state (v0.5 M3). */
public final class Diagnostics {
    private static final String PREFS = "diagnostics";
    private static final String KEY_LAST_SYNC = "last_sync_millis";
    private static final String KEY_LAST_SYNC_RESULT = "last_sync_result";

    private Diagnostics() {}

    /** Record a sheet-sync outcome (called from MainActivity.runSync). */
    public static void recordSync(Context ctx, String result) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_LAST_SYNC, System.currentTimeMillis())
                .putString(KEY_LAST_SYNC_RESULT, result)
                .apply();
    }

    /** "Nov 29, 9:41 AM — 3 new mission(s)" or "Never synced". */
    public static String lastSyncText(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long when = p.getLong(KEY_LAST_SYNC, 0);
        if (when <= 0) return "Never synced";
        String result = p.getString(KEY_LAST_SYNC_RESULT, "");
        String time = DateFormat.format("MMM d, h:mm a", when).toString();
        return result.isEmpty() ? time : time + " — " + result;
    }

    /** The next alarm that will fire, or "None scheduled". */
    public static String nextAlarmText(Context ctx) {
        long now = System.currentTimeMillis();
        long best = Long.MAX_VALUE;
        String bestTitle = null;
        for (Mission m : new MissionStore(ctx).loadAll()) {
            if (m.done) continue;
            if (m.dueMillis > now && m.dueMillis < best) {
                best = m.dueMillis;
                bestTitle = m.title;
            }
            if (m.doingUntilMillis > now && m.doingUntilMillis < best) {
                best = m.doingUntilMillis;
                bestTitle = m.title + " (Doing check)";
            }
        }
        if (best == Long.MAX_VALUE) return "None scheduled";
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(best);
        Calendar today = Calendar.getInstance();
        Calendar tomorrow = Calendar.getInstance();
        tomorrow.add(Calendar.DAY_OF_YEAR, 1);
        String day;
        if (sameDay(c, today)) day = "Today";
        else if (sameDay(c, tomorrow)) day = "Tomorrow";
        else day = DateFormat.format("EEE, MMM d", c).toString();
        return day + " " + DateFormat.format("h:mm a", best) + " — " + bestTitle;
    }

    /** True when exact alarms may be used (v0.5 M2). Below API 31 no
     * grant exists — exact alarms just work. */
    public static boolean exactAlarmsGranted(Context ctx) {
        return AlarmScheduler.canScheduleExact(ctx);
    }

    /** "Granted — reminders fire on time" or the warning text. */
    public static String exactAlarmText(Context ctx) {
        if (exactAlarmsGranted(ctx)) {
            return "Granted — reminders fire on time";
        }
        return "Not granted — reminders may arrive minutes late";
    }

    /** Pending (un-uploaded) events — the real outbox count (M3).
     * Until the Worker lands in M4 nothing uploads, so this is the
     * number of taps waiting to be sent. */
    public static int pendingEventsCount(Context ctx) {
        return Outbox.pendingCount(ctx);
    }

    /** Events that permanently failed to upload (M4; 0 until then). */
    public static int failedEventsCount(Context ctx) {
        return Outbox.failedCount(ctx);
    }

    /** Local store state: SQLite migration result (M3). */
    public static String storeText(Context ctx) {
        return new MissionStore(ctx).migrationInfo();
    }

    private static boolean sameDay(Calendar a, Calendar b) {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
                && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }
}
