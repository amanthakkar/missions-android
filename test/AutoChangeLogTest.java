import com.example.reminders.AutoChangeLog;
import com.example.reminders.AutoChangeLog.Change;

import java.util.ArrayList;
import java.util.List;

/**
 * Host tests for the automatic-change log (v0.9, scope 4).
 * Covers: record prepends newest-first and caps at 10, encode/
 * decode round-trips (including titles with separators and
 * newlines), malformed lines are skipped, markUndone flags one
 * entry without touching the rest.
 * Usage: javac -d /tmp/actest <src>/AutoChangeLog.java
 *        AutoChangeLogTest.java && java -cp /tmp/actest
 *        AutoChangeLogTest
 */
public class AutoChangeLogTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    private static Change change(long id, String title, long from,
                                 long to, String reason) {
        Change c = new Change();
        c.missionId = id;
        c.title = title;
        c.fromMillis = from;
        c.toMillis = to;
        c.reason = reason;
        c.explanation = "Waiting for arrival home";
        c.atMillis = 1796000000000L;
        c.undone = false;
        return c;
    }

    public static void main(String[] args) {
        check("empty log encodes empty",
                "".equals(AutoChangeLog.encode(
                        new ArrayList<Change>())));
        check("empty string decodes empty",
                AutoChangeLog.decode("").isEmpty());
        check("null decodes empty",
                AutoChangeLog.decode(null).isEmpty());

        Change c = change(5, "Buy milk", 1796000100000L, 0L,
                "waiting_arrival");
        List<Change> log = AutoChangeLog.record(
                new ArrayList<Change>(), c);
        check("record keeps one entry", log.size() == 1);
        List<Change> back = AutoChangeLog.decode(
                AutoChangeLog.encode(log));
        check("round-trip keeps one entry", back.size() == 1);
        Change r = back.get(0);
        check("round-trip mission id", r.missionId == 5);
        check("round-trip title", "Buy milk".equals(r.title));
        check("round-trip from", r.fromMillis == 1796000100000L);
        check("round-trip to (waiting = 0)", r.toMillis == 0L);
        check("round-trip reason",
                "waiting_arrival".equals(r.reason));
        check("round-trip not undone", !r.undone);

        // Newest first.
        List<Change> two = AutoChangeLog.record(log,
                change(6, "Second", 1796000200000L, 1796000300000L,
                        "waiting_arrival"));
        check("newest first", two.get(0).missionId == 6);
        check("older kept second", two.get(1).missionId == 5);

        // Cap at 10.
        List<Change> big = new ArrayList<Change>();
        for (int i = 0; i < 12; i++) {
            big = AutoChangeLog.record(big,
                    change(i, "M" + i, 1000L + i, 0L, "r"));
        }
        check("capped at 10", big.size() == 10);
        check("cap keeps newest", big.get(0).missionId == 11);
        check("cap drops oldest", big.get(9).missionId == 2);

        // Titles with separators/newlines survive.
        Change tricky = change(7, "A | B\nC", 100L, 0L, "r");
        List<Change> tlog = AutoChangeLog.decode(AutoChangeLog.encode(
                AutoChangeLog.record(new ArrayList<Change>(), tricky)));
        check("tricky title survives",
                tlog.size() == 1
                        && "A | B C".equals(tlog.get(0).title));

        // Malformed lines are skipped, good lines survive.
        List<Change> mixed = AutoChangeLog.decode(
                "garbage\n"
                + AutoChangeLog.encode(log) + "\n"
                + "1\u0001x\u0001notanumber\n");
        check("malformed lines skipped, good kept",
                mixed.size() == 1 && mixed.get(0).missionId == 5);

        // markUndone flags exactly one entry.
        List<Change> undone = AutoChangeLog.markUndone(two, 1);
        check("markUndone flags the second entry",
                undone.get(1).undone && !undone.get(0).undone);
        check("markUndone keeps size", undone.size() == 2);
        List<Change> outOfRange =
                AutoChangeLog.markUndone(two, 9);
        check("markUndone out of range changes nothing",
                outOfRange.size() == 2 && !outOfRange.get(0).undone
                        && !outOfRange.get(1).undone);

        if (failures > 0) {
            System.out.println(failures + " FAILURES");
            System.exit(1);
        }
        System.out.println("AutoChangeLogTest PASS");
    }
}
