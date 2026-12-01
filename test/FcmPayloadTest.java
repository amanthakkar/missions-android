import com.example.reminders.FcmPayload;
import com.example.reminders.FcmPayload.MissionUpsert;

import java.util.HashMap;
import java.util.Map;

/**
 * Host tests for FCM data-message parsing (v0.7).
 * Covers: mission upserts (all fields, missing/blank fields, bad
 * due), cancellations (needs a mission id), and non-mission messages
 * being ignored. Parsing never throws.
 * Usage: javac -d /tmp/fcmpayloadtest <src>/FcmPayload.java
 *        FcmPayloadTest.java && java -cp /tmp/fcmpayloadtest FcmPayloadTest
 */
public class FcmPayloadTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    private static Map<String, String> mission(String id, String title,
                                               String due, String list, String details) {
        Map<String, String> m = new HashMap<String, String>();
        m.put("type", "mission");
        if (id != null) m.put("mission_id", id);
        if (title != null) m.put("title", title);
        if (due != null) m.put("due", due);
        if (list != null) m.put("list", list);
        if (details != null) m.put("details", details);
        return m;
    }

    public static void main(String[] args) {
        // 1. Full mission upsert.
        MissionUpsert up = FcmPayload.parse(
                mission("m-123", "Buy milk", "1796000000000", "Home", "2% only"));
        check("mission upsert parses", up != null && !up.isCancel);
        check("mission id kept", up != null && "m-123".equals(up.missionId));
        check("title kept", up != null && "Buy milk".equals(up.title));
        check("due kept as millis", up != null && up.dueMillis == 1796000000000L);
        check("list kept", up != null && "Home".equals(up.list));
        check("details kept", up != null && "2% only".equals(up.details));

        // 2. Missing optional fields degrade to null/0, never crash.
        MissionUpsert minimal = FcmPayload.parse(mission(null, "Call dad", null, null, null));
        check("minimal mission parses", minimal != null && !minimal.isCancel);
        check("missing mission id is null", minimal != null && minimal.missionId == null);
        check("missing due is 0 (no deadline)", minimal != null && minimal.dueMillis == 0);
        check("blank title is null", FcmPayload.parse(
                mission("m-1", "   ", null, null, null)).title == null);
        check("bad due is 0, not a crash", FcmPayload.parse(
                mission("m-1", "T", "not-a-number", null, null)).dueMillis == 0);

        // 3. Cancellation.
        Map<String, String> cancel = new HashMap<String, String>();
        cancel.put("type", "cancel");
        cancel.put("mission_id", "m-123");
        MissionUpsert c = FcmPayload.parse(cancel);
        check("cancel parses", c != null && c.isCancel);
        check("cancel keeps the mission id", c != null && "m-123".equals(c.missionId));
        Map<String, String> cancelNoId = new HashMap<String, String>();
        cancelNoId.put("type", "cancel");
        check("cancel without mission id is ignored",
                FcmPayload.parse(cancelNoId) == null);

        // 4. Non-mission messages are ignored.
        check("null map is ignored", FcmPayload.parse(null) == null);
        check("missing type is ignored",
                FcmPayload.parse(new HashMap<String, String>()) == null);
        Map<String, String> other = new HashMap<String, String>();
        other.put("type", "ping");
        check("unknown type is ignored", FcmPayload.parse(other) == null);
        Map<String, String> notif = new HashMap<String, String>();
        notif.put("type", "notification");
        notif.put("title", "Hello");
        check("notification type is ignored", FcmPayload.parse(notif) == null);

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURE(S)");
        if (failures > 0) System.exit(1);
    }
}
