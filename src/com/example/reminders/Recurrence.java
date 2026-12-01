package com.example.reminders;

import java.util.Calendar;

/**
 * Recurrence engine (v0.7, first-response §4.6). Pure Java — no
 * Android imports, host-testable (test/RecurrenceTest.java).
 *
 * A rule lives on the mission as one serialised string
 * ("v1|type|interval|anchorMillis|end|endValue"). Occurrences are
 * generated one ahead, never the whole series. Each occurrence is
 * identified by missionId + occurrence start
 * (occurrenceId = "<missionId>:<occurrenceStartMillis>").
 *
 * Semantics (§4.6):
 *  - Done completes the occurrence and schedules the next; the
 *    series stays active. Snooze moves only that occurrence
 *    (delayCount is per-occurrence and resets for each new one).
 *  - Failure is per-occurrence: 3 snoozes fail the current
 *    occurrence only; the next still fires on schedule.
 *  - 3 failed occurrences in a row flags the series neglected
 *    (NEGLECTED_FAILED_STREAK) — the blocked-mission path.
 *  - Minimum interval 1 hour (MIN_INTERVAL_MILLIS): finer than
 *    that is a timer, not a mission.
 *  - Occurrences anchor to wall-clock local time (Calendar math,
 *    so DST shifts keep the same time of day). Monthly anchors to
 *    the anchor's day-of-month, clamped to the target month's last
 *    day (Jan 31 -> Feb 28 -> Mar 31, never Mar 3).
 *  - When a series ends (count or date reached) the mission becomes
 *    done with a "series complete" note; no further occurrences
 *    are generated.
 */
public final class Recurrence {
    private Recurrence() {}

    // Types (stored in the serialised rule).
    public static final String TYPE_NONE = "none";
    public static final String TYPE_DAILY = "daily";
    public static final String TYPE_HOURLY = "hours";   // every N hours
    public static final String TYPE_WEEKLY = "weekly";
    public static final String TYPE_MONTHLY = "monthly";
    public static final String TYPE_DAYS = "days";       // custom: every N days
    public static final String TYPE_WEEKS = "weeks";     // custom: every N weeks

    // End conditions.
    public static final String END_NEVER = "never";
    public static final String END_AFTER = "after";      // after N occurrences
    public static final String END_BY = "by";            // by date (millis)

    /** Minimum interval between occurrences: 1 hour (§4.6). */
    public static final long MIN_INTERVAL_MILLIS = 60L * 60L * 1000L;
    /** Neglected-series flag: this many failed occurrences in a row. */
    public static final int NEGLECTED_FAILED_STREAK = 3;

    /** One recurrence rule. anchorMillis is the first occurrence
     * start — the wall-clock anchor for the whole series. */
    public static final class Rule {
        public String type;
        public int interval;      // N (>= 1; hours for TYPE_HOURLY)
        public long anchorMillis; // first occurrence start
        public String end;        // END_*
        public long endValue;     // count for END_AFTER, millis for END_BY

        public Rule(String type, int interval, long anchorMillis,
                    String end, long endValue) {
            this.type = type == null ? TYPE_NONE : type;
            this.interval = Math.max(1, interval);
            this.anchorMillis = anchorMillis;
            this.end = end == null ? END_NEVER : end;
            this.endValue = endValue;
        }
    }

    /** The next occurrence after `fromStart`, or null when the
     * series has ended. `fromIndex` is the 1-based index of the
     * occurrence starting at `fromStart`. `now` is the current
     * time: occurrences that already lie in the past are skipped
     * (a phone that was off for a week must not fire a week of
     * stale popups); skipped occurrences still count toward an
     * END_AFTER limit. */
    public static final class Next {
        public final long startMillis;
        /** How many occurrence steps were taken to reach it. */
        public final int steps;

        public Next(long startMillis, int steps) {
            this.startMillis = startMillis;
            this.steps = steps;
        }
    }

    /** "v1|type|interval|anchorMillis|end|endValue". Null/empty
     * rule serialises to null (no repeat). */
    public static String serialize(Rule rule) {
        if (rule == null || TYPE_NONE.equals(rule.type)) return null;
        return "v1|" + rule.type + "|" + rule.interval + "|"
                + rule.anchorMillis + "|" + rule.end + "|" + rule.endValue;
    }

    /** Parse a serialised rule. Returns null when the string is
     * null, empty, "none", or malformed (callers treat null as no
     * repeat — a corrupt rule never breaks the mission). */
    public static Rule parse(String s) {
        if (s == null || s.trim().isEmpty()) return null;
        String[] parts = s.split("\\|");
        if (parts.length != 6 || !"v1".equals(parts[0])) return null;
        String type = parts[1];
        if (!isType(type) || TYPE_NONE.equals(type)) return null;
        try {
            int interval = Integer.parseInt(parts[2]);
            long anchor = Long.parseLong(parts[3]);
            String end = parts[4];
            long endValue = Long.parseLong(parts[5]);
            if (!END_NEVER.equals(end) && !END_AFTER.equals(end)
                    && !END_BY.equals(end)) return null;
            Rule r = new Rule(type, interval, anchor, end, endValue);
            return validate(r) ? r : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static boolean isType(String type) {
        return TYPE_DAILY.equals(type) || TYPE_HOURLY.equals(type)
                || TYPE_WEEKLY.equals(type) || TYPE_MONTHLY.equals(type)
                || TYPE_DAYS.equals(type) || TYPE_WEEKS.equals(type)
                || TYPE_NONE.equals(type);
    }

    /** A rule is usable only when its interval is at least the
     * 1-hour minimum (hourly rules: N hours; day-based rules are
     * >= 24 h by construction, so they always pass). */
    public static boolean validate(Rule rule) {
        if (rule == null || TYPE_NONE.equals(rule.type)) return false;
        if (TYPE_HOURLY.equals(rule.type)) {
            return rule.interval >= 1; // hours; 1 h is the floor
        }
        return rule.interval >= 1;
    }

    /** Interval in millis for the given rule (hourly only; day
     * types use Calendar math so DST keeps wall-clock time). */
    public static long intervalMillis(Rule rule) {
        if (TYPE_HOURLY.equals(rule.type)) {
            return Math.max(MIN_INTERVAL_MILLIS,
                    rule.interval * 60L * 60L * 1000L);
        }
        return 0; // day-based types step by Calendar, not millis
    }

    /** One step forward from `fromStart` along the rule. */
    public static long stepForward(Rule rule, long fromStart) {
        if (TYPE_HOURLY.equals(rule.type)) {
            return fromStart + intervalMillis(rule);
        }
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(fromStart);
        if (TYPE_DAILY.equals(rule.type)) {
            c.add(Calendar.DAY_OF_YEAR, rule.interval);
            return c.getTimeInMillis();
        }
        if (TYPE_WEEKLY.equals(rule.type)) {
            c.add(Calendar.DAY_OF_YEAR, 7 * rule.interval);
            return c.getTimeInMillis();
        }
        if (TYPE_DAYS.equals(rule.type)) {
            c.add(Calendar.DAY_OF_YEAR, rule.interval);
            return c.getTimeInMillis();
        }
        if (TYPE_WEEKS.equals(rule.type)) {
            c.add(Calendar.DAY_OF_YEAR, 7 * rule.interval);
            return c.getTimeInMillis();
        }
        if (TYPE_MONTHLY.equals(rule.type)) {
            // Anchor to the rule's day-of-month, clamped to the
            // target month's last day.
            Calendar anchor = Calendar.getInstance();
            anchor.setTimeInMillis(rule.anchorMillis);
            int anchorDay = anchor.get(Calendar.DAY_OF_MONTH);
            int hour = anchor.get(Calendar.HOUR_OF_DAY);
            int minute = anchor.get(Calendar.MINUTE);
            int second = anchor.get(Calendar.SECOND);
            c.add(Calendar.MONTH, rule.interval);
            int maxDay = c.getActualMaximum(Calendar.DAY_OF_MONTH);
            c.set(Calendar.DAY_OF_MONTH, Math.min(anchorDay, maxDay));
            c.set(Calendar.HOUR_OF_DAY, hour);
            c.set(Calendar.MINUTE, minute);
            c.set(Calendar.SECOND, second);
            c.set(Calendar.MILLISECOND, 0);
            return c.getTimeInMillis();
        }
        return fromStart;
    }

    /** The next occurrence after the occurrence at `fromStart`
     * (index `fromIndex`), skipping any that already lie in the
     * past. Null when the series has ended (count or date). */
    public static Next nextOccurrence(Rule rule, long fromStart,
                                      int fromIndex, long now) {
        if (rule == null || TYPE_NONE.equals(rule.type)) return null;
        long next = stepForward(rule, fromStart);
        int steps = 1;
        // Skip stale occurrences (phone off / overdue completion).
        while (next <= now) {
            if (isEnded(rule, fromIndex + steps, next)) return null;
            next = stepForward(rule, next);
            steps++;
            // Safety valve: never loop forever on a broken rule.
            if (steps > 366 * 10) return null;
        }
        if (isEnded(rule, fromIndex + steps, next)) return null;
        return new Next(next, steps);
    }

    /** True when the occurrence at `nextIndex` / `nextStart` would
     * be past the series end. */
    public static boolean isEnded(Rule rule, int nextIndex, long nextStart) {
        if (rule == null) return true;
        if (END_AFTER.equals(rule.end)) {
            return nextIndex > rule.endValue;
        }
        if (END_BY.equals(rule.end)) {
            return nextStart > rule.endValue;
        }
        return false;
    }

    /** occurrenceId = missionId + occurrence start (§4.6). */
    public static String occurrenceId(long missionId, long occurrenceStart) {
        return missionId + ":" + occurrenceStart;
    }

    /** Plain-words description for the popup/list, e.g.
     * "Repeats daily", "Repeats every 3 days", "Repeats monthly". */
    public static String describe(Rule rule) {
        if (rule == null || TYPE_NONE.equals(rule.type)) return null;
        if (TYPE_DAILY.equals(rule.type)) {
            return rule.interval <= 1 ? "Repeats daily"
                    : "Repeats every " + rule.interval + " days";
        }
        if (TYPE_WEEKLY.equals(rule.type)) {
            return rule.interval <= 1 ? "Repeats weekly"
                    : "Repeats every " + rule.interval + " weeks";
        }
        if (TYPE_MONTHLY.equals(rule.type)) {
            return rule.interval <= 1 ? "Repeats monthly"
                    : "Repeats every " + rule.interval + " months";
        }
        if (TYPE_HOURLY.equals(rule.type)) {
            return rule.interval == 1 ? "Repeats every hour"
                    : "Repeats every " + rule.interval + " hours";
        }
        if (TYPE_DAYS.equals(rule.type)) {
            return "Repeats every " + rule.interval + " days";
        }
        if (TYPE_WEEKS.equals(rule.type)) {
            return "Repeats every " + rule.interval + " weeks";
        }
        return null;
    }
}
