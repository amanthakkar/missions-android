import com.example.reminders.SnoozeSlots;

import java.util.Arrays;
import java.util.Calendar;
import java.util.List;

/**
 * Host tests for concrete snooze slots (v0.8, brief §1 + §9).
 * Covers: default slots carry the brief's concrete times; a slot
 * past the hard deadline is flagged; crosses() is false with no
 * deadline; todayAt rolls a passed time to tomorrow; preferred
 * slot parse/serialise round-trips and drops invalid entries.
 * Usage: javac -d /tmp/snoozetest <src>/SnoozeSlots.java
 *        SnoozeSlotsTest.java && java -cp /tmp/snoozetest
 *        SnoozeSlotsTest
 */
public class SnoozeSlotsTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    private static final long HOUR = 60L * 60L * 1000L;

    public static void main(String[] args) {
        // A fixed "now": 2026-12-01 10:00 local.
        Calendar c = Calendar.getInstance();
        c.set(2026, Calendar.DECEMBER, 1, 10, 0, 0);
        c.set(Calendar.MILLISECOND, 0);
        long now = c.getTimeInMillis();

        // 1. Default slots carry the brief's concrete times.
        List<SnoozeSlots.Slot> def = SnoozeSlots.defaultSlots(now, 0);
        boolean has4pm = false, has6pm = false, hasTom8 = false,
                hasTom11 = false, hasNextFree = false, hasWhenHome = false;
        for (SnoozeSlots.Slot s : def) {
            if ("4 PM".equals(s.label)) has4pm = true;
            if ("6 PM".equals(s.label)) has6pm = true;
            if ("Tomorrow 8 AM".equals(s.label)) hasTom8 = true;
            if ("Tomorrow 11 AM".equals(s.label)) hasTom11 = true;
            if ("Next free slot".equals(s.label)) hasNextFree = true;
            if ("When I get home".equals(s.label)) hasWhenHome = true;
        }
        check("defaults: 4 PM", has4pm);
        check("defaults: 6 PM", has6pm);
        check("defaults: tomorrow 8 AM", hasTom8);
        check("defaults: tomorrow 11 AM", hasTom11);
        check("defaults: next free slot", hasNextFree);
        check("defaults: when I get home", hasWhenHome);
        check("when-home has no clock time",
                def.stream().filter(s -> "When I get home".equals(s.label))
                        .findFirst().get().atMillis == 0);

        // 2. Deadline crossing is flagged per slot.
        long deadline = now + 5 * HOUR; // 15:00
        List<SnoozeSlots.Slot> withDl = SnoozeSlots.defaultSlots(now, deadline);
        boolean fourPmCrosses = false, oneHourCrosses = false;
        for (SnoozeSlots.Slot s : withDl) {
            if ("4 PM".equals(s.label)) fourPmCrosses = s.crossesDeadline;
            if ("In 1 hour".equals(s.label)) oneHourCrosses = s.crossesDeadline;
        }
        check("4 PM crosses a 3 PM deadline", fourPmCrosses);
        check("in 1 hour does not cross", !oneHourCrosses);
        check("crosses(): past deadline", SnoozeSlots.crosses(deadline, deadline + 1));
        check("crosses(): before deadline", !SnoozeSlots.crosses(deadline, deadline - 1));
        check("crosses(): no deadline never crosses",
                !SnoozeSlots.crosses(0, now + 100 * HOUR));

        // 3. todayAt rolls a passed time to tomorrow.
        long fourPm = SnoozeSlots.todayAt(now, 16, 0);
        Calendar fc = Calendar.getInstance();
        fc.setTimeInMillis(fourPm);
        check("todayAt 4 PM is today 16:00",
                fc.get(Calendar.DAY_OF_MONTH) == 1
                        && fc.get(Calendar.HOUR_OF_DAY) == 16);
        long nineAm = SnoozeSlots.todayAt(now, 9, 0); // already passed
        Calendar nc = Calendar.getInstance();
        nc.setTimeInMillis(nineAm);
        check("todayAt 9 AM rolls to tomorrow",
                nc.get(Calendar.DAY_OF_MONTH) == 2
                        && nc.get(Calendar.HOUR_OF_DAY) == 9);

        // 4. Preferred slots parse/serialise.
        List<String> parsed = SnoozeSlots.parsePreferredSlots("08:00, 12:00, xx, 25:00, 18:30");
        check("parse drops invalid entries",
                parsed.size() == 3 && parsed.contains("08:00")
                        && parsed.contains("12:00") && parsed.contains("18:30"));
        check("parse empty returns defaults",
                SnoozeSlots.parsePreferredSlots("").size()
                        == SnoozeSlots.DEFAULT_PREFERRED_SLOTS.length);
        String ser = SnoozeSlots.serializePreferredSlots(
                Arrays.asList("08:00", "18:00"));
        check("serialise round-trips", "08:00,18:00".equals(ser));
        check("parse(serialise) round-trips",
                SnoozeSlots.parsePreferredSlots(ser).size() == 2);

        // 5. More slots behind "Show more".
        List<SnoozeSlots.Slot> more = SnoozeSlots.moreSlots(now, 0);
        boolean has15 = false, hasWeekend = false;
        for (SnoozeSlots.Slot s : more) {
            if ("15 min".equals(s.label)) has15 = true;
            if ("This weekend".equals(s.label)) hasWeekend = true;
        }
        check("more: 15 min", has15);
        check("more: this weekend", hasWeekend);

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURE(S)");
        if (failures > 0) System.exit(1);
    }
}
