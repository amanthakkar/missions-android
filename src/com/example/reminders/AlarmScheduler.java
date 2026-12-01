package com.example.reminders;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Schedules a mission's popup with exact alarms when the grant
 * allows (v0.5 M2), falling back to inexact set() with a VISIBLE
 * warning (Setup card + Diagnostics row) when it does not.
 *
 * On Android 14+ (targetSdk 34) SCHEDULE_EXACT_ALARM starts DENIED
 * for newly installed apps — the user must grant it in Settings
 * ("Alarms & reminders"). Calling setExactAndAllowWhileIdle without
 * the grant throws SecurityException, so every exact call is guarded
 * by canScheduleExact().
 */
public class AlarmScheduler {
    public static final String EXTRA_MISSION_ID = "mission_id";
    /** Intent extra: this alarm is a "Did you do it?" Doing check (v0.4). */
    public static final String EXTRA_DOING_CHECK = "doing_check";
    /** Intent extra: this alarm is an emergency-defer re-fire (v0.5 M2). */
    public static final String EXTRA_DEFER = "defer";
    /** Intent extra: this alarm fires a home routine (v0.8 §3). */
    public static final String EXTRA_ROUTINE = "routine";
    /** Intent extra: routine kind ("arrival" / "night"). */
    public static final String EXTRA_ROUTINE_KIND = "routine_kind";
    /** Intent extra: routine row id (for night routines; arrival
     * routines create their row on fire). */
    public static final String EXTRA_ROUTINE_ID = "routine_id";

    /** Night-routine daily alarm request code (fixed, one alarm). */
    private static final int NIGHT_ROUTINE_REQUEST = 900_001;

    /** Doing-check alarms use a different PendingIntent request code from
     * due alarms so the two never cancel each other. Mission ids are
     * small; the offset keeps both codes in int range. */
    private static final int DOING_REQUEST_OFFSET = 1_000_000;
    /** Defer alarms get their own request code too, so a defer never
     * clobbers the due or Doing alarm for the same mission. */
    private static final int DEFER_REQUEST_OFFSET = 3_000_000;

    /** True when exact alarms may be used (below API 31 no grant exists). */
    public static boolean canScheduleExact(Context ctx) {
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        return am != null && am.canScheduleExactAlarms();
    }

    /** Exact when the grant allows, inexact otherwise. The grant can
     * be revoked between the check and the call, so the exact call is
     * also wrapped — a SecurityException falls through to inexact. */
    private static void setAlarm(AlarmManager am, long whenMillis, PendingIntent pi) {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMillis, pi);
                    return;
                }
            } catch (SecurityException e) {
                // Grant revoked mid-call — fall through to inexact.
            }
        } else {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMillis, pi);
            return;
        }
        am.set(AlarmManager.RTC_WAKEUP, whenMillis, pi);
    }

    public static void schedule(Context ctx, Mission m) {
        // No-reminder missions (v0.3) never schedule an alarm.
        // v0.8: the alarm fires at the effective reminder (next
        // reminder when set, else the legacy due) — never at the
        // hard deadline unless the reminder is the deadline itself.
        long when = m.effectiveReminderMillis();
        if (when <= 0) return;
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent intent = new Intent(ctx, AlarmReceiver.class);
        intent.putExtra(EXTRA_MISSION_ID, m.id);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, (int) m.id, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        setAlarm(am, when, pi);
    }

    public static void cancel(Context ctx, long missionId) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent intent = new Intent(ctx, AlarmReceiver.class);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, (int) missionId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
        pi.cancel();
    }

    /** Schedule the "Did you do it?" check for a mission in Doing mode. */
    public static void scheduleDoingCheck(Context ctx, Mission m, long whenMillis) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent intent = new Intent(ctx, AlarmReceiver.class);
        intent.putExtra(EXTRA_MISSION_ID, m.id);
        intent.putExtra(EXTRA_DOING_CHECK, true);
        PendingIntent pi = PendingIntent.getBroadcast(ctx,
                (int) m.id + DOING_REQUEST_OFFSET, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        setAlarm(am, whenMillis, pi);
    }

    public static void cancelDoingCheck(Context ctx, long missionId) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent intent = new Intent(ctx, AlarmReceiver.class);
        PendingIntent pi = PendingIntent.getBroadcast(ctx,
                (int) missionId + DOING_REQUEST_OFFSET, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
        pi.cancel();
    }

    /** Schedule the emergency-defer re-fire (v0.5 M2): the popup comes
     * back after the 10-minute hide, with the mission still active. */
    public static void scheduleDefer(Context ctx, Mission m, long whenMillis) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent intent = new Intent(ctx, AlarmReceiver.class);
        intent.putExtra(EXTRA_MISSION_ID, m.id);
        intent.putExtra(EXTRA_DEFER, true);
        PendingIntent pi = PendingIntent.getBroadcast(ctx,
                (int) m.id + DEFER_REQUEST_OFFSET, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        setAlarm(am, whenMillis, pi);
    }

    public static void cancelDefer(Context ctx, long missionId) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent intent = new Intent(ctx, AlarmReceiver.class);
        PendingIntent pi = PendingIntent.getBroadcast(ctx,
                (int) missionId + DEFER_REQUEST_OFFSET, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
        pi.cancel();
    }

    // ---------------- home routines (v0.8 §3) ----------------

    /** Schedule the nightly routine alarm (one daily alarm; the
     * receiver re-schedules itself for the next day, and dedupes
     * by calendar day so a reboot or a late fire never double-pops).
     * WhenMillis is an absolute wall-clock time. */
    public static void scheduleNightRoutine(Context ctx, long whenMillis) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent intent = new Intent(ctx, RoutineReceiver.class);
        intent.putExtra(EXTRA_ROUTINE_KIND, RoutineStore.KIND_NIGHT);
        PendingIntent pi = PendingIntent.getBroadcast(ctx,
                NIGHT_ROUTINE_REQUEST, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        setAlarm(am, whenMillis, pi);
    }

    public static void cancelNightRoutine(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent intent = new Intent(ctx, RoutineReceiver.class);
        PendingIntent pi = PendingIntent.getBroadcast(ctx,
                NIGHT_ROUTINE_REQUEST, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
        pi.cancel();
    }

    /** One-shot arrival check (v0.8 §3): fires entry + delay after
     * a home-geofence ENTER. The receiver re-checks dwell +
     * cooldown before popping anything. */
    private static final int ARRIVAL_CHECK_REQUEST = 900_002;

    public static void scheduleArrivalCheck(Context ctx, long whenMillis) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent intent = new Intent(ctx, RoutineReceiver.class);
        intent.putExtra(EXTRA_ROUTINE_KIND, RoutineStore.KIND_ARRIVAL);
        PendingIntent pi = PendingIntent.getBroadcast(ctx,
                ARRIVAL_CHECK_REQUEST, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        setAlarm(am, whenMillis, pi);
    }

    public static void cancelArrivalCheck(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Intent intent = new Intent(ctx, RoutineReceiver.class);
        PendingIntent pi = PendingIntent.getBroadcast(ctx,
                ARRIVAL_CHECK_REQUEST, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(pi);
        pi.cancel();
    }

    /** Next 9 PM local time (tonight if it has not passed, else
     * tomorrow) — the default nightly routine time. Pure math, no
     * Android state. */
    public static long nextNightRunMillis(long nowMillis) {
        return RoutineEngine.nextNightRun(nowMillis);
    }
}
