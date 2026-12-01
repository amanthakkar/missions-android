import com.example.reminders.Doing;

/**
 * Standalone test for the EXACT Doing code that ships in the APK.
 * Usage: javac -d /tmp/doingtest <src>/Doing.java DoingTest.java
 *        && java -cp /tmp/doingtest DoingTest
 * Exit 0 on all checks passing, 1 otherwise.
 *
 * Covers: the 5-minute delay, isDoing / isCheckDue boundaries,
 * the No-answer loop (re-arm exactly +5 min, never auto-complete),
 * and the restart case (a persisted doing-until in the past is due
 * the next time the app opens).
 */
public class DoingTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        long t0 = 1_700_000_000_000L; // fixed "now" for determinism

        // 1. The delay is exactly 5 minutes.
        check("CHECK_DELAY_MILLIS is 5 min",
                Doing.CHECK_DELAY_MILLIS == 5 * 60 * 1000L);
        check("nextCheckTime is now + 5 min",
                Doing.nextCheckTime(t0) == t0 + 300_000L);

        // 2. State boundaries around the check time.
        long until = Doing.nextCheckTime(t0);
        check("isDoing: running just before the check",
                Doing.isDoing(until, t0 + 299_999L));
        check("isDoing: false at the check time",
                !Doing.isDoing(until, until));
        check("isCheckDue: false 1 ms before",
                !Doing.isCheckDue(until, until - 1));
        check("isCheckDue: true exactly at the check time",
                Doing.isCheckDue(until, until));
        check("isCheckDue: true after the check time",
                Doing.isCheckDue(until, until + 60_000L));
        check("isInDoingMode: false when 0 (not doing)",
                !Doing.isInDoingMode(0));
        check("isCheckDue: false when 0 (not doing)",
                !Doing.isCheckDue(0, t0));
        check("isDoing: false when 0 (not doing)",
                !Doing.isDoing(0, t0));

        // 3. The No-answer loop: No re-arms exactly +5 min, repeatedly,
        // and the mission is never auto-completed by the loop itself.
        long now = t0;
        long checkAt = Doing.nextCheckTime(now);
        for (int round = 1; round <= 3; round++) {
            // fast-forward to the check
            now = checkAt;
            check("round " + round + ": check is due at the re-armed time",
                    Doing.isCheckDue(checkAt, now));
            // user answers No -> re-arm from the answer time
            checkAt = Doing.nextCheckTime(now);
            check("round " + round + ": No re-arms exactly +5 min",
                    checkAt == now + 300_000L);
            check("round " + round + ": still in Doing mode after No",
                    Doing.isInDoingMode(checkAt));
        }
        check("No loop: 3 No answers put the next check 20 min after "
                + "the start (initial check + 3 re-arms)",
                checkAt == t0 + 4 * 300_000L);

        // 4. Restart case: doing-until persisted, phone restarts, app
        // opens 20 min later - the check is due immediately.
        long persistedUntil = t0 + 300_000L;
        long reopenAt = t0 + 20 * 60 * 1000L;
        check("restart: persisted doing-until is due on next open",
                Doing.isCheckDue(persistedUntil, reopenAt));
        check("restart: still in Doing mode (not auto-completed)",
                Doing.isInDoingMode(persistedUntil));

        // 5. Restart case, app reopens BEFORE the check is due:
        // timer is still running, not due.
        long reopenEarly = t0 + 2 * 60 * 1000L;
        check("restart early: still doing, check not due",
                Doing.isDoing(persistedUntil, reopenEarly)
                        && !Doing.isCheckDue(persistedUntil, reopenEarly));

        // 6. Elapsed-since-start (v0.5 M3, audit gap 5): the check
        // fires 5 min after the tap, so at the check the session is
        // 5 minutes old; a late popup shows more.
        check("elapsed at the check time is 5 min",
                Doing.minutesSinceStart(persistedUntil, persistedUntil) == 5);
        check("elapsed 3 min after the check is 8 min",
                Doing.minutesSinceStart(persistedUntil,
                        persistedUntil + 3 * 60 * 1000L) == 8);
        check("elapsed before the check is 0 min (not negative)",
                Doing.minutesSinceStart(persistedUntil, t0) == 0);
        check("elapsed text at the check",
                "started 5 min ago".equals(
                        Doing.startedAgoText(persistedUntil, persistedUntil)));
        check("elapsed text before the check",
                "started just now".equals(
                        Doing.startedAgoText(persistedUntil, t0)));
        check("elapsed text for a 1-minute session",
                "started 1 min ago".equals(
                        Doing.startedAgoText(t0 + 4 * 60 * 1000L, t0)));

        System.out.println(failures == 0
                ? "ALL DOING CHECKS PASSED"
                : failures + " CHECK(S) FAILED");
        if (failures > 0) System.exit(1);
    }
}
