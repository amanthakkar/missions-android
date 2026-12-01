import com.example.reminders.MissionEvent;
import com.example.reminders.WorkerSync;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Host tests for the Worker sync pure logic (v0.5 M4).
 * Covers: event serialisation (idempotency key present), token
 * header/URL building, ack parsing, seq parsing, the revision-wins
 * rule, and the ack handling order (markAcknowledged BEFORE
 * deleteAcknowledgedVoiceFiles — the delete-on-ack contract).
 * Usage: javac -d /tmp/workersynctest <src>/WorkerSync.java
 *        <src>/OutboxPolicy.java <src>/MissionEvent.java WorkerSyncTest.java
 *        && java -cp /tmp/workersynctest WorkerSyncTest
 */
public class WorkerSyncTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        // 1. Event serialisation: idempotency key + all fields.
        MissionEvent e = new MissionEvent(
                "evt-uuid-123", 42L, "done", "user", 1796000000000L,
                "{\"reason\":\"test\"}");
        String json = WorkerSync.eventJson(e);
        check("event JSON carries the client UUID idempotency key",
                json.contains("\"event_id\":\"evt-uuid-123\""));
        check("event JSON carries type/actor/mission/client_time",
                json.contains("\"type\":\"done\"")
                        && json.contains("\"actor\":\"user\"")
                        && json.contains("\"mission_id\":42")
                        && json.contains("\"client_time\":1796000000000"));
        check("event JSON keeps the payload object (not stringified)",
                json.contains("\"payload\":{\"reason\":\"test\"}"));

        // 2. Batch payload: device token + events array.
        MissionEvent e2 = new MissionEvent(
                "evt-uuid-456", 43L, "snoozed", "user", 1796000001000L, null);
        String batch = WorkerSync.eventsPayload("tok-abc",
                Arrays.asList(e, e2));
        check("batch carries the device token",
                batch.contains("\"device_token\":\"tok-abc\""));
        check("batch carries both events",
                batch.contains("evt-uuid-123") && batch.contains("evt-uuid-456"));
        check("null payload serialises as null",
                batch.contains("\"payload\":null"));

        // 3. URL building + validation.
        check("events URL",
                WorkerSync.eventsUrl("https://w.example.workers.dev/")
                        .equals("https://w.example.workers.dev/events"));
        check("sync URL carries since=",
                WorkerSync.syncUrl("https://w.example.workers.dev", 41)
                        .equals("https://w.example.workers.dev/sync?since=41"));
        check("missions + potentials URLs",
                WorkerSync.missionsUrl("https://w.example.workers.dev")
                        .endsWith("/missions")
                        && WorkerSync.potentialsUrl("https://w.example.workers.dev")
                        .endsWith("/potentials"));
        check("valid https URL accepted",
                WorkerSync.isValidWorkerUrl("https://missions-sync.foo.workers.dev"));
        check("empty URL rejected", !WorkerSync.isValidWorkerUrl(""));
        check("null URL rejected", !WorkerSync.isValidWorkerUrl(null));
        check("http URL rejected", !WorkerSync.isValidWorkerUrl("http://x.dev"));
        check("URL with space rejected",
                !WorkerSync.isValidWorkerUrl("https://a b.dev"));

        // 4. Device tokens are unique UUIDs.
        String t1 = WorkerSync.newDeviceToken();
        String t2 = WorkerSync.newDeviceToken();
        check("device tokens are unique", !t1.equals(t2));
        check("device token looks like a UUID",
                t1.length() == 36 && t1.charAt(8) == '-');

        // 5. Ack parsing: both key spellings, empty, absent.
        check("acks array parsed",
                WorkerSync.parseAcks("{\"seq\":7,\"acks\":[\"a\",\"b\"]}")
                        .equals(Arrays.asList("a", "b")));
        check("acknowledged spelling parsed",
                WorkerSync.parseAcks("{\"acknowledged\":[\"c\"]}")
                        .equals(Arrays.asList("c")));
        check("empty acks -> empty list",
                WorkerSync.parseAcks("{\"seq\":7,\"acks\":[]}").isEmpty());
        check("no acks key -> empty list",
                WorkerSync.parseAcks("{\"seq\":7}").isEmpty());
        check("null body -> empty list",
                WorkerSync.parseAcks(null).isEmpty());

        // 6. Seq parsing.
        check("seq parsed", WorkerSync.parseSeq("{\"seq\":123}") == 123L);
        check("seq absent -> -1", WorkerSync.parseSeq("{\"acks\":[]}") == -1);
        check("seq null -> -1", WorkerSync.parseSeq(null) == -1);

        // 7. Revision-wins rule (§4.4): remote applies only when
        // newer AND no unacknowledged local events exist.
        check("newer remote applies",
                WorkerSync.applyRemote(5, 6, false));
        check("same revision does not apply",
                !WorkerSync.applyRemote(5, 5, false));
        check("older remote never applies",
                !WorkerSync.applyRemote(6, 5, false));
        check("unacknowledged local events always win",
                !WorkerSync.applyRemote(5, 99, true));

        // 8. Sync-state honesty (R12): HTTP 200 is "uploaded",
        // never "processed".
        check("not uploaded -> saved locally",
                "saved locally".equals(WorkerSync.stateLabel(false, false)));
        check("uploaded, no ack -> uploaded — waiting for Anton",
                "uploaded — waiting for Anton".equals(WorkerSync.stateLabel(true, false)));
        check("acked -> processed by Anton",
                "processed by Anton".equals(WorkerSync.stateLabel(true, true)));

        // 9. Ack mark order: markAcknowledged for every acked id
        // BEFORE deleteAcknowledgedVoiceFiles runs. The order list
        // preserves the server's ack order.
        List<String> acks = Arrays.asList("e1", "e2", "e3");
        List<String> order = WorkerSync.ackMarkOrder(acks);
        check("ack mark order preserves server order",
                order.equals(acks));
        check("ack mark order is a copy (caller cannot mutate input)",
                order != acks);

        // 10. v0.7: FCM token endpoints (trailing slash stripped).
        check("fcm-token URL",
                "https://w.example.workers.dev/fcm-token".equals(
                        WorkerSync.fcmTokenUrl("https://w.example.workers.dev/")));
        check("fcm-tokens URL",
                "https://w.example.workers.dev/fcm-tokens".equals(
                        WorkerSync.fcmTokensUrl("https://w.example.workers.dev")));

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURES");
        if (failures > 0) System.exit(1);
    }
}
