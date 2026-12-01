package com.example.reminders;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * Concrete snooze slots (v0.8, brief §1 + §9). Pure Java — no Android
 * imports, host-testable (test/SnoozeSlotsTest.java).
 *
 * A snooze offers BOTH relative durations and concrete local times:
 * 4 PM, 6 PM, tomorrow 8 AM, 11 AM, plus custom. The owner can
 * configure preferred slots; the defaults below are the brief's.
 * Every slot shows its resulting date/time AND its deadline
 * implication before committing: a slot past the hard deadline is a
 * DEADLINE-CROSSING snooze — it warns and needs explicit
 * confirmation, and is recorded with a flag. A snooze NEVER moves
 * the hard deadline and never silently discards the mission.
 *
 * One-tap §9 options map onto slots too: "This evening" = 6 PM,
 * "In one hour" = now+60m, "Tomorrow morning" = tomorrow 8 AM,
 * "Next free slot" = the SchedulingPolicy's next eligible slot,
 * "Remind me when home" = a context wait (no clock time).
 */
public final class SnoozeSlots {
    private SnoozeSlots() {}

    /** Slot kinds. */
    public static final String KIND_RELATIVE = "relative";
    public static final String KIND_CLOCK = "clock";
    public static final String KIND_TOMORROW = "tomorrow";
    public static final String KIND_NEXT_FREE = "next-free";
    public static final String KIND_WHEN_HOME = "when-home";
    public static final String KIND_CUSTOM = "custom";

    /** One offered slot. */
    public static final class Slot {
        public final String kind;
        public final String label;
        /** Resolved time, or 0 for KIND_WHEN_HOME (no clock time). */
        public final long atMillis;
        /** True when this slot is past the mission's hard deadline. */
        public final boolean crossesDeadline;

        public Slot(String kind, String label, long atMillis,
                    boolean crossesDeadline) {
            this.kind = kind;
            this.label = label;
            this.atMillis = atMillis;
            this.crossesDeadline = crossesDeadline;
        }
    }

    /** Default preferred slots ("HH:MM" local): the brief's concrete
     * times. The owner can replace them in Profile settings. */
    public static final String[] DEFAULT_PREFERRED_SLOTS = {
            "08:00", "11:00", "12:00", "16:00", "18:00"
    };

    /** Default quick rows on the snooze sheet (labels + resolvers). */
    public static List<Slot> defaultSlots(long now, long hardDeadlineMillis) {
        List<Slot> out = new ArrayList<Slot>();
        out.add(new Slot(KIND_RELATIVE, "In 1 hour", minutesFrom(now, 60),
                crosses(hardDeadlineMillis, minutesFrom(now, 60))));
        out.add(new Slot(KIND_RELATIVE, "In 3 hours", minutesFrom(now, 180),
                crosses(hardDeadlineMillis, minutesFrom(now, 180))));
        out.add(new Slot(KIND_CLOCK, "4 PM", todayAt(now, 16, 0),
                crosses(hardDeadlineMillis, todayAt(now, 16, 0))));
        out.add(new Slot(KIND_CLOCK, "6 PM", todayAt(now, 18, 0),
                crosses(hardDeadlineMillis, todayAt(now, 18, 0))));
        out.add(new Slot(KIND_TOMORROW, "Tomorrow 8 AM", tomorrowAt(now, 8, 0),
                crosses(hardDeadlineMillis, tomorrowAt(now, 8, 0))));
        out.add(new Slot(KIND_TOMORROW, "Tomorrow 11 AM", tomorrowAt(now, 11, 0),
                crosses(hardDeadlineMillis, tomorrowAt(now, 11, 0))));
        out.add(new Slot(KIND_NEXT_FREE, "Next free slot", 0, false));
        out.add(new Slot(KIND_WHEN_HOME, "When I get home", 0, false));
        return out;
    }

    /** More rows behind "Show more": relative + evening + weekend. */
    public static List<Slot> moreSlots(long now, long hardDeadlineMillis) {
        List<Slot> out = new ArrayList<Slot>();
        out.add(new Slot(KIND_RELATIVE, "15 min", minutesFrom(now, 15),
                crosses(hardDeadlineMillis, minutesFrom(now, 15))));
        out.add(new Slot(KIND_RELATIVE, "30 min", minutesFrom(now, 30),
                crosses(hardDeadlineMillis, minutesFrom(now, 30))));
        out.add(new Slot(KIND_RELATIVE, "45 min", minutesFrom(now, 45),
                crosses(hardDeadlineMillis, minutesFrom(now, 45))));
        out.add(new Slot(KIND_RELATIVE, "2 hours", minutesFrom(now, 120),
                crosses(hardDeadlineMillis, minutesFrom(now, 120))));
        out.add(new Slot(KIND_CLOCK, "Tonight 10:30 PM", todayAt(now, 22, 30),
                crosses(hardDeadlineMillis, todayAt(now, 22, 30))));
        out.add(new Slot(KIND_TOMORROW, "Tomorrow afternoon", tomorrowAt(now, 13, 0),
                crosses(hardDeadlineMillis, tomorrowAt(now, 13, 0))));
        out.add(new Slot(KIND_TOMORROW, "Tomorrow evening", tomorrowAt(now, 18, 0),
                crosses(hardDeadlineMillis, tomorrowAt(now, 18, 0))));
        out.add(new Slot(KIND_TOMORROW, "In 2 days", daysFromAt(now, 2, 9, 0),
                crosses(hardDeadlineMillis, daysFromAt(now, 2, 9, 0))));
        out.add(new Slot(KIND_TOMORROW, "This weekend", nextWeekdayAt(now, Calendar.SATURDAY, 10, 0),
                crosses(hardDeadlineMillis, nextWeekdayAt(now, Calendar.SATURDAY, 10, 0))));
        out.add(new Slot(KIND_TOMORROW, "Next week", nextWeekdayAt(now, Calendar.MONDAY, 9, 0),
                crosses(hardDeadlineMillis, nextWeekdayAt(now, Calendar.MONDAY, 9, 0))));
        return out;
    }

    /** True when a candidate time is past the hard deadline (0 =
     * no deadline — nothing can cross it). */
    public static boolean crosses(long hardDeadlineMillis, long candidate) {
        return hardDeadlineMillis > 0 && candidate > hardDeadlineMillis;
    }

    /** "This evening" (§9 one-tap): 6 PM today, or tomorrow 6 PM
     * when 6 PM already passed. */
    public static long thisEvening(long now) {
        long t = todayAt(now, 18, 0);
        return t > now ? t : tomorrowAt(now, 18, 0);
    }

    /** "Tomorrow morning" (§9 one-tap): tomorrow 8 AM. */
    public static long tomorrowMorning(long now) {
        return tomorrowAt(now, 8, 0);
    }

    public static long minutesFrom(long now, int minutes) {
        return now + minutes * 60L * 1000L;
    }

    /** Today at HH:MM local; if that time already passed, tomorrow
     * at HH:MM (a "4 PM" tap at 5 PM means tomorrow 4 PM — never
     * a time in the past). */
    public static long todayAt(long now, int hour, int minute) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= now) c.add(Calendar.DAY_OF_YEAR, 1);
        return c.getTimeInMillis();
    }

    public static long tomorrowAt(long now, int hour, int minute) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.DAY_OF_YEAR, 1);
        return c.getTimeInMillis();
    }

    public static long daysFromAt(long now, int days, int hour, int minute) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        c.add(Calendar.DAY_OF_YEAR, days);
        return c.getTimeInMillis();
    }

    /** Next occurrence of the given weekday at HH:MM (strictly in
     * the future — today counts only when the time is still ahead). */
    public static long nextWeekdayAt(long now, int weekday, int hour, int minute) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        while (c.get(Calendar.DAY_OF_WEEK) != weekday
                || c.getTimeInMillis() <= now) {
            c.add(Calendar.DAY_OF_YEAR, 1);
        }
        return c.getTimeInMillis();
    }

    /** Parse the owner's preferred-slot setting ("08:00,12:00,18:00").
     * Invalid entries are dropped; empty input returns the defaults. */
    public static List<String> parsePreferredSlots(String raw) {
        List<String> out = new ArrayList<String>();
        if (raw != null) {
            for (String part : raw.split(",")) {
                String t = part.trim();
                if (t.matches("\\d{1,2}:\\d{2}")) {
                    String[] hm = t.split(":");
                    try {
                        int h = Integer.parseInt(hm[0]);
                        int m = Integer.parseInt(hm[1]);
                        if (h >= 0 && h <= 23 && m >= 0 && m <= 59) {
                            out.add(String.format("%02d:%02d", h, m));
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        if (out.isEmpty()) {
            for (String s : DEFAULT_PREFERRED_SLOTS) out.add(s);
        }
        return out;
    }

    /** Serialise preferred slots back to the setting string. */
    public static String serializePreferredSlots(List<String> slots) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < slots.size(); i++) {
            if (i > 0) sb.append(",");
            sb.append(slots.get(i));
        }
        return sb.toString();
    }
}
