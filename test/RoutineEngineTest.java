import com.example.reminders.RoutineEngine;
import com.example.reminders.RoutineEngine.ArrivalDecision;
import com.example.reminders.RoutineEngine.ArrivalInput;

import java.util.Calendar;

/**
 * Host tests for home-routine trigger logic (v0.8, brief §3).
 * Covers: arrival delay clamps to 10–15 min; cooldown suppresses
 * a repeat; a quick exit is a drive-by; the delay must elapse;
 * nightly runs are 9 PM and dedupe by calendar day; the checklist
 * template round-trips and falls back to the default when empty.
 * Usage: javac -d /tmp/routinetest <src>/RoutineEngine.java
 *        RoutineEngineTest.java && java -cp /tmp/routinetest
 *        RoutineEngineTest
 */
public class RoutineEngineTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    private static final long MIN = 60L * 1000L;
    private static final long HOUR = 60L * MIN;

    private static ArrivalInput input(long entry, long lastSeen,
                                      long lastFired, long now, long delay) {
        ArrivalInput in = new ArrivalInput();
        in.entryMillis = entry;
        in.lastSeenInsideMillis = lastSeen;
        in.lastFiredMillis = lastFired;
        in.nowMillis = now;
        in.delayMillis = delay;
        return in;
    }

    public static void main(String[] args) {
        long entry = 1796119200000L; // 2026-12-01 10:00 UTC

        // 1. Genuine arrival, delay elapsed: fires at entry + delay.
        ArrivalDecision d1 = RoutineEngine.decideArrival(
                input(entry, 0, 0, entry + 13 * MIN, 12 * MIN));
        check("genuine arrival fires", d1.fire);
        check("fireAt is entry + delay",
                d1.fireAtMillis == entry + 12 * MIN);

        // 2. Delay clamped to the 10–15 min band.
        ArrivalDecision d2 = RoutineEngine.decideArrival(
                input(entry, 0, 0, entry + 20 * MIN, 60 * MIN));
        check("delay clamps to 15 min max",
                d2.fireAtMillis == entry + 15 * MIN);
        ArrivalDecision d3 = RoutineEngine.decideArrival(
                input(entry, 0, 0, entry + 20 * MIN, 2 * MIN));
        check("delay clamps to 10 min min",
                d3.fireAtMillis == entry + 10 * MIN);

        // 3. Delay not yet elapsed: waits, does not fire.
        ArrivalDecision d4 = RoutineEngine.decideArrival(
                input(entry, 0, 0, entry + 5 * MIN, 12 * MIN));
        check("too early: waits", !d4.fire);
        check("too early: reason names the wait",
                d4.suppressedReason != null
                        && d4.suppressedReason.contains("Waiting"));

        // 4. Cooldown: a routine fired 1h ago for this arrival
        // window suppresses a repeat.
        ArrivalDecision d5 = RoutineEngine.decideArrival(
                input(entry, 0, entry - 1 * HOUR, entry + 13 * MIN,
                        12 * MIN));
        check("cooldown suppresses repeat", !d5.fire);
        check("cooldown: reason names it",
                d5.suppressedReason != null
                        && d5.suppressedReason.contains("Cooldown"));

        // 5. Drive-by: last seen inside only 2 min after entry,
        // checked after the dwell floor — suppressed.
        ArrivalDecision d6 = RoutineEngine.decideArrival(
                input(entry, entry + 2 * MIN, 0, entry + 13 * MIN,
                        12 * MIN));
        check("drive-by suppressed", !d6.fire);

        // 6. Nightly run is 9 PM local, today when still ahead.
        Calendar c = Calendar.getInstance();
        c.set(2026, Calendar.DECEMBER, 1, 10, 0, 0);
        c.set(Calendar.MILLISECOND, 0);
        long morning = c.getTimeInMillis();
        long night = RoutineEngine.nextNightRun(morning);
        Calendar nc = Calendar.getInstance();
        nc.setTimeInMillis(night);
        check("next night run is 9 PM today",
                nc.get(Calendar.DAY_OF_MONTH) == 1
                        && nc.get(Calendar.HOUR_OF_DAY) == 21
                        && nc.get(Calendar.MINUTE) == 0);
        c.set(2026, Calendar.DECEMBER, 1, 22, 30, 0);
        long late = RoutineEngine.nextNightRun(c.getTimeInMillis());
        Calendar lc = Calendar.getInstance();
        lc.setTimeInMillis(late);
        check("after 9 PM the next run is tomorrow",
                lc.get(Calendar.DAY_OF_MONTH) == 2
                        && lc.get(Calendar.HOUR_OF_DAY) == 21);

        // 7. Nightly dedup is by calendar day.
        check("same-day run is a duplicate",
                RoutineEngine.isDuplicateNightRun(night, night - HOUR));
        check("next-day run is not a duplicate",
                !RoutineEngine.isDuplicateNightRun(night + 24 * HOUR, night));
        check("never ran: not a duplicate",
                !RoutineEngine.isDuplicateNightRun(night, 0));

        // 8. Checklist template round-trips; empty falls back.
        String[] labels = {"Water bottles", "Trash", "Sofa"};
        String ser = RoutineEngine.serializeTemplate(labels);
        String[] back = RoutineEngine.parseTemplate(ser);
        check("template round-trips",
                back.length == 3 && "Trash".equals(back[1]));
        check("empty template falls back to default",
                RoutineEngine.parseTemplate("").length
                        == RoutineEngine.DEFAULT_NIGHT_CHECKLIST.length);
        check("default checklist has 8 items",
                RoutineEngine.DEFAULT_NIGHT_CHECKLIST.length == 8);
        check("outcomes valid",
                RoutineEngine.isValidOutcome("done")
                        && RoutineEngine.isValidOutcome("skip")
                        && RoutineEngine.isValidOutcome("not-needed")
                        && RoutineEngine.isValidOutcome("pending")
                        && !RoutineEngine.isValidOutcome("bogus"));

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURE(S)");
        if (failures > 0) System.exit(1);
    }
}
