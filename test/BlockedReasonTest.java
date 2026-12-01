import com.example.reminders.BlockedReason;

/**
 * Host tests for the blocked-mission reason picker (v0.7, §4.3).
 * Covers: the five reason codes are valid (and nothing else is),
 * every code has a plain-words label, and the event payload carries
 * the reason (+ the occurrence id when the mission is recurring).
 * Usage: javac -d /tmp/blockedreasontest <src>/BlockedReason.java
 *        <src>/OutboxPolicy.java BlockedReasonTest.java
 *        && java -cp /tmp/blockedreasontest BlockedReasonTest
 */
public class BlockedReasonTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        // 1. The five codes from the task are valid.
        check("no-time is valid", BlockedReason.isValid(BlockedReason.NO_TIME));
        check("need-info is valid", BlockedReason.isValid(BlockedReason.NEED_INFO));
        check("waiting-on-someone is valid", BlockedReason.isValid(BlockedReason.WAITING));
        check("dont-know-where-to-start is valid", BlockedReason.isValid(BlockedReason.DONT_KNOW));
        check("no-longer-relevant is valid", BlockedReason.isValid(BlockedReason.NO_LONGER));
        check("exactly five reasons", BlockedReason.ALL.length == 5);
        check("null is not valid", !BlockedReason.isValid(null));
        check("unknown code is not valid", !BlockedReason.isValid("putting-it-off"));

        // 2. Every code has a plain-words label (no jargon).
        for (String code : BlockedReason.ALL) {
            String label = BlockedReason.label(code);
            check("label for " + code + " is plain words",
                    label != null && !label.isEmpty() && !label.equals(code));
        }
        check("no-time label", "No time right now".equals(BlockedReason.label(BlockedReason.NO_TIME)));
        check("dont-know label",
                "I don't know where to start".equals(BlockedReason.label(BlockedReason.DONT_KNOW)));

        // 3. Payload JSON.
        String p1 = BlockedReason.payloadJson(BlockedReason.NEED_INFO, null);
        check("payload carries the reason code",
                p1.contains("\"reason\":\"need-info\""));
        check("payload without occurrence has no occurrence_id",
                !p1.contains("occurrence_id"));
        String p2 = BlockedReason.payloadJson(BlockedReason.WAITING, "42:1796000000000");
        check("payload carries the occurrence id when recurring",
                p2.contains("\"occurrence_id\":\"42:1796000000000\"")
                        && p2.contains("\"reason\":\"waiting-on-someone\""));

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURE(S)");
        if (failures > 0) System.exit(1);
    }
}
