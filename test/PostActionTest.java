import com.example.reminders.PostAction;
import com.example.reminders.PostAction.Next;

/**
 * Host tests for the close-after-action flow (v0.7, User's Nov 30
 * instruction) and the blocked-prompt triggers (v0.8: 4th snooze).
 * Covers: after an action the popup loads the next queued mission
 * when one is waiting and closes otherwise; the blocked prompt
 * appears at the 4th snooze only (configurable); a series is
 * neglected at 3 failed occurrences in a row.
 * Usage: javac -d /tmp/postactiontest <src>/PostAction.java
 *        <src>/Recurrence.java PostActionTest.java
 *        && java -cp /tmp/postactiontest PostActionTest
 */
public class PostActionTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        // 1. Close-after-action: queue empty -> close; waiting -> next.
        check("no queued missions -> finish",
                PostAction.afterAction(0) == Next.FINISH);
        check("1 queued mission -> load next",
                PostAction.afterAction(1) == Next.LOAD_NEXT);
        check("3 queued missions -> load next",
                PostAction.afterAction(3) == Next.LOAD_NEXT);

        // 2. Blocked prompt: only at the 4th snooze (v0.8 §5 —
        // the brief supersedes v0.7's 2nd-snooze trigger; snoozing
        // never fails a mission anymore).
        check("1st snooze -> no blocked prompt",
                !PostAction.showBlockedPromptAfterSnooze(1));
        check("2nd snooze -> no blocked prompt",
                !PostAction.showBlockedPromptAfterSnooze(2));
        check("3rd snooze -> no blocked prompt (no FAILED path)",
                !PostAction.showBlockedPromptAfterSnooze(3));
        check("4th snooze -> blocked prompt",
                PostAction.showBlockedPromptAfterSnooze(4));
        check("5th snooze -> no blocked prompt (asked once)",
                !PostAction.showBlockedPromptAfterSnooze(5));
        check("configurable threshold: 2",
                PostAction.showBlockedPromptAfterSnooze(2, 2));
        check("default threshold is 4",
                PostAction.DEFAULT_BLOCKER_THRESHOLD == 4);

        // 3. Neglected series: 3 failed occurrences in a row.
        check("0 failed -> not neglected",
                !PostAction.isNeglectedSeries(0));
        check("1 failed -> not neglected",
                !PostAction.isNeglectedSeries(1));
        check("2 failed -> not neglected",
                !PostAction.isNeglectedSeries(2));
        check("3 failed -> neglected",
                PostAction.isNeglectedSeries(3));
        check("4 failed -> still neglected",
                PostAction.isNeglectedSeries(4));

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURE(S)");
        if (failures > 0) System.exit(1);
    }
}
