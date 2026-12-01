import com.example.reminders.SheetSync;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;

/** Standalone test for the EXACT SheetSync code that ships in the APK.
 * Usage: java SheetSyncTest <csv-file> [live-url-check]
 * Prints each parsed mission and a summary. Exit 1 on unexpected results. */
public class SheetSyncTest {
    public static void main(String[] args) throws Exception {
        String path = args[0];
        String csv = new String(Files.readAllBytes(Paths.get(path)), "UTF-8");
        List<SheetSync.SheetMission> rows = SheetSync.parseCsv(csv);
        for (SheetSync.SheetMission m : rows) {
            System.out.println(m.missionId + " | " + m.title + " | due="
                    + m.dueMillis + " | hasDue=" + m.hasDue + " | list=" + m.list
                    + " | details=" + m.details + " | status=" + m.status);
        }
        System.out.println("parsed=" + rows.size());
        // Live-sheet expectations (v0.3): 5 active rows, incl. the
        // no-deadline row (m-test-004, empty due_time) and the
        // categorized row (m-test-005, list "home").
        if (path.contains("live")) {
            if (rows.size() != 5) {
                System.out.println("FAIL: expected 5 rows, got " + rows.size());
                System.exit(1);
            }
            SheetSync.SheetMission nd = null;
            SheetSync.SheetMission cat = null;
            for (SheetSync.SheetMission m : rows) {
                if ("m-test-004".equals(m.missionId)) nd = m;
                if ("m-test-005".equals(m.missionId)) cat = m;
            }
            if (nd == null || nd.hasDue || nd.dueMillis != 0
                    || !"reading".equals(nd.list)) {
                System.out.println("FAIL: m-test-004 should be a no-deadline "
                        + "mission (hasDue=false, due=0, list=reading)");
                System.exit(1);
            }
            if (cat == null || !cat.hasDue || !"home".equals(cat.list)
                    || cat.dueMillis <= 0) {
                System.out.println("FAIL: m-test-005 should be timed, list=home");
                System.exit(1);
            }
            System.out.println("PASS: live parse OK (5 rows, no-deadline + "
                    + "categorized rows handled)");
        }
        // Expectations for the seeded test file.
        if (path.contains("seeded")) {
            if (rows.size() != 3) {
                System.out.println("FAIL: expected 3 active parseable rows, got " + rows.size());
                System.exit(1);
            }
            if (!"m-test-001".equals(rows.get(0).missionId)
                    || !"m-test-002".equals(rows.get(1).missionId)
                    || !"Quoted, title with comma".equals(rows.get(2).title)) {
                System.out.println("FAIL: unexpected row contents");
                System.exit(1);
            }
            // 2026-11-28T19:00:00-08:00 -> 2026-11-29T03:00:00Z
            if (rows.get(0).dueMillis != 1795921200000L) {
                System.out.println("FAIL: m-test-001 dueMillis=" + rows.get(0).dueMillis
                        + " expected 1795902000000");
                System.exit(1);
            }
            System.out.println("PASS: seeded parse OK (active-only, quoted fields, bad rows skipped)");
        }
    }
}
