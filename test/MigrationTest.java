import com.example.reminders.DeadlineCheck;
import com.example.reminders.LegacyJson;
import com.example.reminders.Mission;

import java.util.List;

/**
 * Host tests for the legacy JSON parser (v0.5 M3): the parser is the
 * migration's input — it must read everything the old store could
 * load, and the R2 '}'-in-title flaw must be understood, not hidden.
 * Usage: javac -d /tmp/migrationtest <src>/Mission.java
 *        <src>/LegacyJson.java <src>/Recurrence.java MigrationTest.java
 *        && java -cp /tmp/migrationtest MigrationTest
 */
public class MigrationTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        // 1. Normal round-trip through the old serializer.
        Mission a = new Mission(1, "Water the plants", 1795921200000L);
        a.list = "home";
        a.details = "2 cups";
        Mission b = new Mission(2, "Read 10 pages", 0);
        b.list = "reading";
        b.done = true;
        List<Mission> back = LegacyJson.parse(
                LegacyJson.serialize(java.util.Arrays.asList(a, b)));
        check("round-trip keeps both missions", back.size() == 2);
        check("round-trip keeps title + list + details",
                back.size() == 2
                && "Water the plants".equals(back.get(0).title)
                && "home".equals(back.get(0).list)
                && "2 cups".equals(back.get(0).details));
        check("round-trip keeps done + no-deadline",
                back.size() == 2 && back.get(1).done
                && back.get(1).dueMillis == 0);

        // 2. Escaped quotes and backslashes in titles survive.
        Mission q = new Mission(3, "Call \"Mom\" \\ ask", 0);
        List<Mission> qback = LegacyJson.parse(
                LegacyJson.serialize(java.util.Collections.singletonList(q)));
        check("escaped quotes survive",
                qback.size() == 1
                && "Call \"Mom\" \\ ask".equals(qback.get(0).title));

        // 3. The R2 flaw, documented: a '}' in a title truncates the
        // object, so that mission is dropped by the parser. The
        // migration preserves everything the parser can see — the
        // mission was already invisible in M2 — and SQLite kills the
        // flaw. This test pins the behaviour so nobody is surprised.
        String tricky = "[{\"id\":1,\"title\":\"Fix } brace\",\"due\":0,"
                + "\"done\":false,\"delays\":0},"
                + "{\"id\":2,\"title\":\"Normal\",\"due\":0,"
                + "\"done\":false,\"delays\":0}]";
        List<Mission> tback = LegacyJson.parse(tricky);
        check("'}' in title: that mission is dropped (known R2 flaw)",
                tback.size() == 1 && tback.get(0).id == 2);

        // 4. Corrupt input never throws and never invents missions.
        check("empty array parses to empty",
                LegacyJson.parse("[]").isEmpty());
        check("null parses to empty", LegacyJson.parse(null).isEmpty());
        check("garbage parses to empty",
                LegacyJson.parse("not json at all").isEmpty());
        check("truncated object is skipped, good one kept",
                LegacyJson.parse("[{\"id\":1,\"title\":\"Half")
                        .isEmpty());
        // Realistic torn write: a complete first object plus a
        // truncated tail — the whole object survives, the torn one
        // is skipped, nothing is invented.
        List<Mission> torn = LegacyJson.parse(
                "[{\"id\":1,\"title\":\"Whole\",\"due\":0,"
                + "\"done\":false,\"delays\":0},{\"id\":2,\"title\":\"Half");
        check("torn tail: whole object kept, torn one skipped",
                torn.size() == 1 && torn.get(0).id == 1
                && "Whole".equals(torn.get(0).title));

        // 5. Missing optional fields load as nulls/zeroes.
        List<Mission> minimal = LegacyJson.parse(
                "[{\"id\":7,\"title\":\"Bare\",\"due\":123,"
                + "\"done\":false,\"delays\":0}]");
        check("minimal object loads with nulls",
                minimal.size() == 1 && minimal.get(0).sheetId == null
                && minimal.get(0).list == null
                && minimal.get(0).details == null
                && !minimal.get(0).failed
                && minimal.get(0).doingUntilMillis == 0
                && minimal.get(0).deferredUntilMillis == 0);

        // 6. All M2 fields survive, including defer + location.
        Mission c = new Mission(9, "Test", 1795921200000L);
        c.delayCount = 2;
        c.failed = true;
        c.doingUntilMillis = 1795921500000L;
        c.deferredUntilMillis = 1795921800000L;
        c.location = "Walgreens";
        List<Mission> cback = LegacyJson.parse(
                LegacyJson.serialize(java.util.Collections.singletonList(c)));
        check("all fields survive incl. defer + location",
                cback.size() == 1 && cback.get(0).delayCount == 2
                && cback.get(0).failed
                && cback.get(0).doingUntilMillis == 1795921500000L
                && cback.get(0).deferredUntilMillis == 1795921800000L
                && "Walgreens".equals(cback.get(0).location));

        // 7. v0.7 recurrence fields survive the legacy round-trip
        // (the fallback store must never silently drop a series).
        Mission r = new Mission(10, "Gym", 1795921200000L);
        r.recurrence = "v1|daily|1|1795921200000|never|0";
        r.occurrenceStartMillis = 1795921200000L;
        r.occurrenceIndex = 3;
        r.failedStreak = 1;
        r.blockedReason = "no-time";
        List<Mission> rback = LegacyJson.parse(
                LegacyJson.serialize(java.util.Collections.singletonList(r)));
        check("recurrence fields survive incl. streak + blocked reason",
                rback.size() == 1
                && "v1|daily|1|1795921200000|never|0".equals(rback.get(0).recurrence)
                && rback.get(0).occurrenceStartMillis == 1795921200000L
                && rback.get(0).occurrenceIndex == 3
                && rback.get(0).failedStreak == 1
                && "no-time".equals(rback.get(0).blockedReason));
        check("recurring mission reports its occurrence id",
                rback.size() == 1
                && "10:1795921200000".equals(rback.get(0).occurrenceId()));

        // 8. v0.8 timing model: the legacy constructor maps due ->
        // next/first reminder and NEVER invents a hard deadline
        // (brief §1: a deadline is only ever set explicitly).
        Mission legacy = new Mission(11, "Old mission", 1795921200000L);
        check("legacy due maps to next reminder",
                legacy.nextReminderMillis == 1795921200000L);
        check("legacy due maps to first reminder",
                legacy.firstReminderMillis == 1795921200000L);
        check("no hard deadline invented for legacy rows",
                legacy.hardDeadlineMillis == 0);
        check("legacy row has no deadline to miss",
                !legacy.hasHardDeadline());
        check("legacy row is flexible by default",
                legacy.isFlexible());
        check("effective reminder falls back to legacy due",
                legacy.effectiveReminderMillis() == 1795921200000L);

        // 9. syncLegacyDue keeps `due` mirroring nextReminder on
        // every save (the sheet + legacy readers see one time).
        Mission m2 = new Mission(12, "Timed", 1795921200000L);
        m2.nextReminderMillis = 1795924800000L; // moved later
        m2.syncLegacyDue();
        check("syncLegacyDue mirrors nextReminder into due",
                m2.dueMillis == 1795924800000L);
        check("effective reminder follows the moved nextReminder",
                m2.effectiveReminderMillis() == 1795924800000L);
        // Hard deadline never moves with a snooze.
        m2.hardDeadlineMillis = 1795928400000L;
        m2.nextReminderMillis = 1795932000000L; // snoozed past it
        m2.syncLegacyDue();
        check("snoozing never moves the hard deadline",
                m2.hardDeadlineMillis == 1795928400000L);
        check("deadline crossing is detectable, not hidden",
                DeadlineCheck.isDeadlineMissed(m2, 1795932000000L));

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURES");
        if (failures > 0) System.exit(1);
    }
}
