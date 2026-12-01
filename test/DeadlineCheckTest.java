import com.example.reminders.DeadlineCheck;
import com.example.reminders.DeadlineCheck.Result;
import com.example.reminders.Mission;

import java.util.ArrayList;
import java.util.List;

/**
 * Host tests for deadline-miss detection (v0.8, brief §1).
 * Covers: a hard deadline that passed fails the mission; snoozing
 * never fails anything (no deadline, no failure); done/failed
 * missions are skipped (idempotent sweep); a recurring occurrence
 * whose start passed is a miss, not a mission failure; the
 * deadline line is empty when no deadline exists and never
 * invents one.
 * Usage: javac -d /tmp/deadlinetest <src>/DeadlineCheck.java
 *        <src>/Mission.java <src>/SchedulingPolicy.java
 *        <src>/Recurrence.java DeadlineCheckTest.java
 *        && java -cp /tmp/deadlinetest DeadlineCheckTest
 */
public class DeadlineCheckTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    private static final long NOW = 1796119200000L; // 2026-12-01 10:00 UTC
    private static final long HOUR = 60L * 60L * 1000L;

    public static void main(String[] args) {
        // 1. Passed hard deadline → deadlineMissed.
        Mission missed = new Mission(1, "Pay the bill", NOW - HOUR);
        missed.hardDeadlineMillis = NOW - HOUR;
        Mission ok = new Mission(2, "Call mom", NOW + 2 * HOUR);
        ok.hardDeadlineMillis = NOW + 2 * HOUR;
        Mission noDeadline = new Mission(3, "Read", NOW - 5 * HOUR);
        List<Mission> all = new ArrayList<Mission>();
        all.add(missed);
        all.add(ok);
        all.add(noDeadline);
        Result r = DeadlineCheck.sweep(all, NOW);
        check("passed deadline is missed", r.deadlineMissed.size() == 1
                && r.deadlineMissed.get(0).id == 1);
        check("future deadline is not missed",
                !DeadlineCheck.isDeadlineMissed(ok, NOW));
        check("no deadline never misses",
                !DeadlineCheck.isDeadlineMissed(noDeadline, NOW));
        check("snoozed mission without a deadline is not failed",
                r.occurrenceMissed.isEmpty());

        // 2. Done / already-failed missions are skipped (idempotent).
        Mission done = new Mission(4, "Done bill", NOW - HOUR);
        done.done = true;
        done.hardDeadlineMillis = NOW - HOUR;
        Mission failed = new Mission(5, "Old fail", NOW - HOUR);
        failed.failed = true;
        failed.hardDeadlineMillis = NOW - HOUR;
        List<Mission> all2 = new ArrayList<Mission>();
        all2.add(done);
        all2.add(failed);
        Result r2 = DeadlineCheck.sweep(all2, NOW);
        check("done + failed skipped", r2.deadlineMissed.isEmpty());

        // 3. Recurring occurrence whose start passed → occurrence
        // miss, not a mission failure.
        Mission rec = new Mission(6, "Gym", NOW - 2 * HOUR);
        rec.recurrence = "v1|daily|1|" + (NOW - 2 * HOUR) + "|never|0";
        rec.occurrenceStartMillis = NOW - 2 * HOUR;
        rec.nextReminderMillis = NOW - HOUR;
        List<Mission> all3 = new ArrayList<Mission>();
        all3.add(rec);
        Result r3 = DeadlineCheck.sweep(all3, NOW);
        check("recurring miss goes to occurrenceMissed",
                r3.occurrenceMissed.size() == 1
                        && r3.deadlineMissed.isEmpty());

        // 4. Deadline line: empty with no deadline, honest otherwise.
        check("no deadline → empty line",
                "".equals(DeadlineCheck.deadlineLine(noDeadline, NOW)));
        check("missed line names it",
                DeadlineCheck.deadlineLine(missed, NOW)
                        .startsWith("Deadline missed"));
        check("future line names the due",
                DeadlineCheck.deadlineLine(ok, NOW).startsWith("Due today"));
        Mission far = new Mission(7, "Far bill", NOW + 3 * 24 * HOUR);
        far.hardDeadlineMillis = NOW + 3 * 24 * HOUR;
        check("multi-day line says 'Due in N days'",
                DeadlineCheck.deadlineLine(far, NOW).startsWith("Due in 3 days"));

        // 5. millisUntilDeadline.
        check("until deadline is positive before it",
                DeadlineCheck.millisUntilDeadline(ok, NOW) == 2 * HOUR);
        check("no deadline → MAX_VALUE",
                DeadlineCheck.millisUntilDeadline(noDeadline, NOW)
                        == Long.MAX_VALUE);

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURE(S)");
        if (failures > 0) System.exit(1);
    }
}
