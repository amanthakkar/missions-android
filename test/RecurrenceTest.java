import com.example.reminders.Recurrence;
import com.example.reminders.Recurrence.Next;
import com.example.reminders.Recurrence.Rule;

import java.util.Calendar;

/**
 * Host tests for the recurrence engine (v0.7, §4.6).
 * Covers: serialise/parse round-trip + malformed input, minimum
 * interval (1 h), daily/weekly/monthly/every-N-hours stepping,
 * monthly day-of-month clamping (Jan 31 -> Feb 28 -> Mar 31),
 * end conditions (after N / by date), skipping stale occurrences,
 * occurrenceId format, and the plain-words description.
 * (Calendar months are 0-based: 0 = January, 10 = November.)
 * Usage: javac -d /tmp/recurrencetest <src>/Recurrence.java
 *        RecurrenceTest.java && java -cp /tmp/recurrencetest RecurrenceTest
 */
public class RecurrenceTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    private static long at(int year, int month0, int day, int hour, int minute) {
        Calendar c = Calendar.getInstance();
        c.set(year, month0, day, hour, minute, 0);
        c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    public static void main(String[] args) {
        // Nov 30, 2026 09:00 is the anchor for most cases.
        long nov30 = at(2026, 10, 30, 9, 0);
        long dec1 = at(2026, 11, 1, 9, 0);
        long dec7 = at(2026, 11, 7, 9, 0);
        long dec3 = at(2026, 11, 3, 9, 0);

        // 1. Serialise / parse round-trip.
        Rule r = new Rule(Recurrence.TYPE_DAILY, 1, nov30,
                Recurrence.END_NEVER, 0);
        String s = Recurrence.serialize(r);
        Rule back = Recurrence.parse(s);
        check("round-trip preserves type/interval/anchor/end",
                back != null && Recurrence.TYPE_DAILY.equals(back.type)
                        && back.interval == 1
                        && back.anchorMillis == nov30
                        && Recurrence.END_NEVER.equals(back.end));
        check("none serialises to null",
                Recurrence.serialize(new Rule(Recurrence.TYPE_NONE, 1, 0,
                        Recurrence.END_NEVER, 0)) == null);
        check("null serialises to null", Recurrence.serialize(null) == null);

        // 2. Malformed input never breaks: null rule = no repeat.
        check("parse(null) is null", Recurrence.parse(null) == null);
        check("parse(\"\") is null", Recurrence.parse("") == null);
        check("parse(\"none\") is null", Recurrence.parse("none") == null);
        check("parse(bogus type) is null",
                Recurrence.parse("v1|bogus|1|0|never|0") == null);
        check("parse(short) is null", Recurrence.parse("v1|daily|1") == null);
        check("parse(bad number) is null",
                Recurrence.parse("v1|daily|x|0|never|0") == null);
        check("parse(bad end) is null",
                Recurrence.parse("v1|daily|1|0|whenever|0") == null);

        // 3. Minimum interval: hourly interval 0 clamps to 1; the
        // 1-hour floor is enforced in intervalMillis.
        Rule hourly0 = new Rule(Recurrence.TYPE_HOURLY, 0, 0,
                Recurrence.END_NEVER, 0);
        check("hourly interval clamps to >= 1", hourly0.interval == 1);
        check("hourly interval is at least 1 hour",
                Recurrence.intervalMillis(hourly0) >= Recurrence.MIN_INTERVAL_MILLIS);
        Rule hourly3 = new Rule(Recurrence.TYPE_HOURLY, 3, 0,
                Recurrence.END_NEVER, 0);
        check("every 3 hours = 3h in millis",
                Recurrence.intervalMillis(hourly3) == 3 * 60L * 60L * 1000L);

        // 4. Daily stepping keeps the wall-clock time.
        Rule daily = new Rule(Recurrence.TYPE_DAILY, 1, nov30,
                Recurrence.END_NEVER, 0);
        Next n1 = Recurrence.nextOccurrence(daily, nov30, 1, nov30);
        check("daily next is Dec 1 09:00",
                n1 != null && n1.startMillis == dec1);
        check("daily next takes 1 step", n1 != null && n1.steps == 1);

        // 5. Weekly / every-N-days stepping.
        Rule weekly = new Rule(Recurrence.TYPE_WEEKLY, 1, nov30,
                Recurrence.END_NEVER, 0);
        Next w = Recurrence.nextOccurrence(weekly, nov30, 1, nov30);
        check("weekly next is Dec 7 09:00",
                w != null && w.startMillis == dec7);
        Rule every3days = new Rule(Recurrence.TYPE_DAYS, 3, nov30,
                Recurrence.END_NEVER, 0);
        Next d3 = Recurrence.nextOccurrence(every3days, nov30, 1, nov30);
        check("every 3 days next is Dec 3 09:00",
                d3 != null && d3.startMillis == dec3);

        // 6. Hourly stepping.
        Rule every2h = new Rule(Recurrence.TYPE_HOURLY, 2, nov30,
                Recurrence.END_NEVER, 0);
        Next h2 = Recurrence.nextOccurrence(every2h, nov30, 1, nov30);
        check("every 2 hours next is +2h",
                h2 != null && h2.startMillis == nov30 + 2L * 60 * 60 * 1000);

        // 7. Monthly clamping: Jan 31 09:00 -> Feb 28 -> Mar 31.
        long jan31 = at(2026, 0, 31, 9, 0);
        Rule monthly = new Rule(Recurrence.TYPE_MONTHLY, 1, jan31,
                Recurrence.END_NEVER, 0);
        Next m1 = Recurrence.nextOccurrence(monthly, jan31, 1, jan31);
        check("monthly Jan 31 -> Feb 28 (clamped, never Mar 3)",
                m1 != null && m1.startMillis == at(2026, 1, 28, 9, 0));
        Next m2 = m1 == null ? null : Recurrence.nextOccurrence(
                monthly, m1.startMillis, 2, m1.startMillis);
        check("monthly Feb 28 -> Mar 31 (anchor day restored)",
                m2 != null && m2.startMillis == at(2026, 2, 31, 9, 0));

        // 8. End after N: 10 occurrences, the 10th is the last.
        Rule after10 = new Rule(Recurrence.TYPE_DAILY, 1, nov30,
                Recurrence.END_AFTER, 10);
        Next last = Recurrence.nextOccurrence(after10, nov30, 9, nov30);
        check("after-10: occurrence 9 -> 10 exists",
                last != null && last.startMillis == dec1);
        long occ10 = last == null ? 0 : last.startMillis;
        Next over = Recurrence.nextOccurrence(after10, occ10, 10, occ10);
        check("after-10: occurrence 10 -> none (series ended)",
                over == null);

        // 9. End by date: Dec 1 23:59. Dec 1 09:00 exists, Dec 2 does not.
        long endBy = at(2026, 11, 1, 23, 59);
        Rule byDate = new Rule(Recurrence.TYPE_DAILY, 1, nov30,
                Recurrence.END_BY, endBy);
        Next b1 = Recurrence.nextOccurrence(byDate, nov30, 1, nov30);
        check("by-date: Dec 1 09:00 occurrence exists",
                b1 != null && b1.startMillis == dec1);
        Next b2 = b1 == null ? null : Recurrence.nextOccurrence(
                byDate, b1.startMillis, 2, b1.startMillis);
        check("by-date: Dec 2 occurrence is past the end (null)",
                b2 == null);

        // 10. Stale occurrences are skipped, not fired late.
        // Daily, completed Nov 30 late on Dec 3 at noon: next is Dec 4.
        long dec3noon = at(2026, 11, 3, 12, 0);
        Next stale = Recurrence.nextOccurrence(daily, nov30, 1, dec3noon);
        check("stale daily occurrences skipped to the future",
                stale != null && stale.startMillis == at(2026, 11, 4, 9, 0));
        check("stale skip counts the steps (Dec 1, 2, 3, 4 = 4 steps)",
                stale != null && stale.steps == 4);

        // 11. occurrenceId format.
        check("occurrenceId is missionId + ':' + start",
                "42:1796000000000".equals(Recurrence.occurrenceId(42L, 1796000000000L)));

        // 12. Plain-words description.
        check("describe daily", "Repeats daily".equals(Recurrence.describe(daily)));
        check("describe every 3 days",
                "Repeats every 3 days".equals(Recurrence.describe(every3days)));
        check("describe monthly",
                "Repeats monthly".equals(Recurrence.describe(monthly)));
        check("describe every 2 hours",
                "Repeats every 2 hours".equals(Recurrence.describe(every2h)));
        check("describe null is null", Recurrence.describe(null) == null);

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURE(S)");
        if (failures > 0) System.exit(1);
    }
}
