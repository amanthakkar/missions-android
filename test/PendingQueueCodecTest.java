import com.example.reminders.PendingQueueCodec;
import com.example.reminders.PendingQueueCodec.EntryData;

/**
 * Host tests for the PendingQueue entry codec (v0.9). Covers:
 * mission entries round-trip in the exact v0.5 byte format,
 * routine entries round-trip, order-independent decode, and
 * malformed input degrading to null instead of a crash.
 * Usage: javac -d /tmp/pqtest <src>/PendingQueueCodec.java
 *        PendingQueueCodecTest.java && java -cp /tmp/pqtest
 *        PendingQueueCodecTest
 */
public class PendingQueueCodecTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        // Mission entries: byte-identical to the v0.5 format.
        check("mission encode matches v0.5 format",
                "{\"id\":42,\"doing\":false}".equals(
                        PendingQueueCodec.encodeMission(42, false)));
        check("mission encode doing=true",
                "{\"id\":7,\"doing\":true}".equals(
                        PendingQueueCodec.encodeMission(7, true)));
        EntryData m = PendingQueueCodec.decode(
                "{\"id\":42,\"doing\":false}");
        check("mission decodes id", m != null && m.missionId == 42);
        check("mission decodes doing=false",
                m != null && !m.doingCheck);
        check("mission is not a routine",
                m != null && !m.isRoutine() && m.routineId == null);

        EntryData d = PendingQueueCodec.decode(
                "{\"id\":9,\"doing\":true}");
        check("doing-check round-trips",
                d != null && d.missionId == 9 && d.doingCheck);

        // Decode is order-independent.
        EntryData rev = PendingQueueCodec.decode(
                "{\"doing\":true,\"id\":11}");
        check("reversed key order decodes",
                rev != null && rev.missionId == 11 && rev.doingCheck);

        // Routine entries.
        String enc = PendingQueueCodec.encodeRoutine(
                "550e8400-e29b-41d4-a716-446655440000", "night");
        EntryData r = PendingQueueCodec.decode(enc);
        check("routine round-trips id",
                r != null && "550e8400-e29b-41d4-a716-446655440000"
                        .equals(r.routineId));
        check("routine round-trips kind",
                r != null && "night".equals(r.routineKind));
        check("routine isRoutine, missionId -1",
                r != null && r.isRoutine() && r.missionId == -1);

        EntryData a = PendingQueueCodec.decode(
                "{\"routine\":\"abc-123\",\"kind\":\"arrival\"}");
        check("arrival kind decodes",
                a != null && "arrival".equals(a.routineKind));

        // Malformed input degrades to null.
        check("null decodes to null",
                PendingQueueCodec.decode(null) == null);
        check("empty decodes to null",
                PendingQueueCodec.decode("") == null);
        check("garbage decodes to null",
                PendingQueueCodec.decode("not json") == null);
        check("empty object decodes to null",
                PendingQueueCodec.decode("{}") == null);
        check("routine without id still counts as routine",
                PendingQueueCodec.decode("{\"routine\":\"x\"}") != null);
        check("unterminated string decodes to null",
                PendingQueueCodec.decode("{\"id\":") == null);

        if (failures > 0) {
            System.out.println(failures + " FAILURES");
            System.exit(1);
        }
        System.out.println("PendingQueueCodecTest PASS");
    }
}
