import com.example.reminders.UnlockPopupPolicy;

/**
 * Host tests for the unlock popup decision (v0.9, scope 2).
 * Truth table: launch only when the queue is non-empty, the
 * phone is unlocked, the overlay grant exists, and DND is not
 * suppressing the head entry.
 * Usage: javac -d /tmp/uptest <src>/UnlockPopupPolicy.java
 *        UnlockPopupPolicyTest.java && java -cp /tmp/uptest
 *        UnlockPopupPolicyTest
 */
public class UnlockPopupPolicyTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        check("all clear launches",
                UnlockPopupPolicy.shouldLaunchOnUnlock(
                        true, false, true, false));
        check("empty queue never launches",
                !UnlockPopupPolicy.shouldLaunchOnUnlock(
                        false, false, true, false));
        check("locked phone never launches",
                !UnlockPopupPolicy.shouldLaunchOnUnlock(
                        true, true, true, false));
        check("no overlay grant never launches",
                !UnlockPopupPolicy.shouldLaunchOnUnlock(
                        true, false, false, false));
        check("DND suppressing head never launches",
                !UnlockPopupPolicy.shouldLaunchOnUnlock(
                        true, false, true, true));
        check("everything wrong never launches",
                !UnlockPopupPolicy.shouldLaunchOnUnlock(
                        false, true, false, true));

        if (failures > 0) {
            System.out.println(failures + " FAILURES");
            System.exit(1);
        }
        System.out.println("UnlockPopupPolicyTest PASS");
    }
}
