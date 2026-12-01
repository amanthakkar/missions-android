import com.example.reminders.OutboxPolicy;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Host tests for the pure outbox logic (v0.5 M3): retry backoff and
 * JSON payload building. The Android-side Outbox (SQLite writes) is
 * verified by the on-device checklist; this covers the math that
 * must never be wrong.
 * Usage: javac -d /tmp/outboxtest <src>/OutboxPolicy.java OutboxTest.java
 *        && java -cp /tmp/outboxtest OutboxTest
 */
public class OutboxTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        // 1. Backoff: 30s, 60s, 120s, 240s, 480s ... capped at 1h.
        check("attempt 1 -> 30s",
                OutboxPolicy.nextRetryDelayMillis(1) == 30_000L);
        check("attempt 2 -> 60s",
                OutboxPolicy.nextRetryDelayMillis(2) == 60_000L);
        check("attempt 3 -> 120s",
                OutboxPolicy.nextRetryDelayMillis(3) == 120_000L);
        check("attempt 4 -> 240s",
                OutboxPolicy.nextRetryDelayMillis(4) == 240_000L);
        check("attempt 5 -> 480s",
                OutboxPolicy.nextRetryDelayMillis(5) == 480_000L);
        check("attempt 10 -> capped at 1h",
                OutboxPolicy.nextRetryDelayMillis(10) == 3_600_000L);
        check("attempt 100 -> still capped at 1h",
                OutboxPolicy.nextRetryDelayMillis(100) == 3_600_000L);
        check("attempt 0 -> no delay",
                OutboxPolicy.nextRetryDelayMillis(0) == 0L);
        check("MAX_ATTEMPTS is 5",
                OutboxPolicy.MAX_ATTEMPTS == 5);

        // 2. Payload escaping: quotes, backslashes, newlines survive.
        String p = OutboxPolicy.obj(
                OutboxPolicy.pair("title", "Buy milk \"2%\" \\ now"),
                OutboxPolicy.pairLong("newDue", 1795921200000L));
        check("payload escapes quotes and backslashes",
                p.equals("{\"title\":\"Buy milk \\\"2%\\\" \\\\ now\","
                        + "\"newDue\":1795921200000}"));
        check("payload escapes newline",
                OutboxPolicy.escape("a\nb").equals("a\\nb"));
        check("payload escapes tab",
                OutboxPolicy.escape("a\tb").equals("a\\tb"));
        check("payload bool pair",
                OutboxPolicy.obj(OutboxPolicy.pairBool("doingStopped", true))
                        .equals("{\"doingStopped\":true}"));
        check("empty payload object",
                OutboxPolicy.obj().equals("{}"));

        // 3. Event ids (UUIDs) are unique across 1000 generations.
        Set<String> ids = new HashSet<String>();
        for (int i = 0; i < 1000; i++) {
            ids.add(UUID.randomUUID().toString());
        }
        check("1000 UUID event ids are unique", ids.size() == 1000);

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURES");
        if (failures > 0) System.exit(1);
    }
}
