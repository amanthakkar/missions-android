import com.example.reminders.Potential;
import com.example.reminders.SheetSync;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Host tests for the Potential inbox logic (v0.5 M4, §4.5).
 * Covers the pure parts: slug/sourceRef dedup, triage sort,
 * convert/delete/restore flows, dismissed-never-re-proposed on
 * re-seed (simulated with the same Set rule PotentialStore.seed
 * uses), and swipe reason codes. The SQLite wiring is verified by
 * the on-device checklist; the dedup rule itself is pinned here.
 * Usage: javac -d /tmp/potentialtest <src>/Potential.java
 *        <src>/SheetSync.java <src>/OutboxPolicy.java PotentialTest.java
 *        && java -cp /tmp/potentialtest PotentialTest
 */
public class PotentialTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    private static Potential mk(String title, long due, long createdAt) {
        Potential p = new Potential();
        p.potentialId = "pot-test-" + title.hashCode();
        p.title = title;
        p.details = "details";
        p.list = "Personal";
        p.dueMillis = due;
        p.source = Potential.SOURCE_OPEN_ITEMS;
        p.sourceRef = Potential.sourceRefFor("Test", title);
        p.createdAt = createdAt;
        return p;
    }

    public static void main(String[] args) {
        // 1. Slug / sourceRef: stable, dedupable, ASCII-safe.
        check("slug lowercases + dashes",
                Potential.slugify("Robinhood $9,267.13 double-send!")
                        .equals("robinhood-9-267-13-double-send"));
        check("sourceRef joins category + item",
                Potential.sourceRefFor("Money & Crypto",
                        "Robinhood $9,267.13 double-send — send back?")
                        .equals("money-crypto--robinhood-9-267-13-double-send-send-back"));
        check("same row -> same sourceRef (dedup key stable)",
                Potential.sourceRefFor("Health", "Hep B dose 2 — book")
                        .equals(Potential.sourceRefFor("Health", "Hep B dose 2 — book")));
        check("different rows -> different sourceRef",
                !Potential.sourceRefFor("Health", "Hep B dose 2")
                        .equals(Potential.sourceRefFor("Health", "Hep A dose 2")));
        check("potentialId prefixes sourceRef",
                Potential.potentialIdFor("a--b").equals("pot-a--b"));

        // 2. Triage sort: dated first (due asc), then oldest first.
        List<Potential> in = new ArrayList<Potential>();
        in.add(mk("undated-old", 0, 1000));
        in.add(mk("due-late", 3000, 1000));
        in.add(mk("due-early", 1000, 5000));
        in.add(mk("undated-new", 0, 9000));
        in.add(mk("due-early-older", 1000, 500));
        List<Potential> sorted = Potential.sorted(in);
        check("triage: earliest due first",
                sorted.get(0).title.equals("due-early-older")
                        && sorted.get(1).title.equals("due-early"));
        check("triage: later due next",
                sorted.get(2).title.equals("due-late"));
        check("triage: undated last, oldest first (stale first)",
                sorted.get(3).title.equals("undated-old")
                        && sorted.get(4).title.equals("undated-new"));

        // 3. Convert flow: pending -> converted, event + revision.
        Potential conv = mk("Convert me", 2000, 1000);
        check("starts pending", conv.isPending());
        check("convert returns potential_converted",
                "potential_converted".equals(conv.applyConvert()));
        check("convert sets state + bumps revision",
                Potential.STATE_CONVERTED.equals(conv.state) && conv.revision == 2);

        // 4. Delete flows: two explicit outcomes + reason codes.
        Potential d1 = mk("Done one", 0, 1000);
        check("delete already-done returns potential_deleted",
                "potential_deleted".equals(d1.applyDelete(Potential.REASON_ALREADY_DONE)));
        check("already-done -> dismissed-done",
                Potential.STATE_DISMISSED_DONE.equals(d1.state));
        Potential d2 = mk("Not doing", 0, 1000);
        d2.applyDelete(Potential.REASON_NOT_DOING);
        check("not-doing -> dismissed-not-doing",
                Potential.STATE_DISMISSED_NOT_DOING.equals(d2.state));
        check("dismissed items are dismissed", d1.isDismissed() && d2.isDismissed());
        check("dismissed items are not pending",
                !d1.isPending() && !d2.isPending());

        // 5. Restore flow: dismissed -> pending again.
        check("restore returns potential_restored",
                "potential_restored".equals(d1.applyRestore()));
        check("restored item is pending again", d1.isPending());

        // 6. Dismissed never re-proposed on re-seed: simulate the
        // PotentialStore.seed rule (insert only if sourceRef unseen
        // in ANY state) over two seed passes with a dismissal between.
        Set<String> knownRefs = new HashSet<String>();
        List<Potential> seed = new ArrayList<Potential>();
        seed.add(mk("Seed A", 1000, 1000));
        seed.add(mk("Seed B", 0, 1000));
        int insertedFirst = 0;
        for (Potential p : seed) {
            if (knownRefs.add(p.sourceRef)) insertedFirst++;
        }
        check("first seed inserts both", insertedFirst == 2);
        // Dismiss Seed A (row stays, state dismissed-done).
        seed.get(0).applyDelete(Potential.REASON_ALREADY_DONE);
        int insertedSecond = 0;
        for (Potential p : seed) {
            if (knownRefs.add(p.sourceRef)) insertedSecond++;
        }
        check("re-seed inserts nothing (dismissed never re-proposed)",
                insertedSecond == 0);
        // A brand-new row still seeds.
        Potential fresh = mk("Seed C", 0, 2000);
        check("new sourceRef still seeds",
                knownRefs.add(fresh.sourceRef));

        // 7. Swipe reason codes (Q12): right = already-done,
        // left = not-doing.
        check("swipe right = already-done",
                Potential.REASON_ALREADY_DONE.equals(Potential.reasonForSwipeRight()));
        check("swipe left = not-doing",
                Potential.REASON_NOT_DOING.equals(Potential.reasonForSwipeLeft()));
        check("reason maps to dismissed-done state",
                Potential.STATE_DISMISSED_DONE.equals(
                        Potential.stateForReason(Potential.REASON_ALREADY_DONE)));
        check("reason maps to dismissed-not-doing state",
                Potential.STATE_DISMISSED_NOT_DOING.equals(
                        Potential.stateForReason(Potential.REASON_NOT_DOING)));

        // 8. Sheet Potential CSV parse: header, pending-only,
        // due parsing, malformed rows skipped.
        String csv = "potential_id,title,details,list,due,source,source_ref,status\n"
                + "pot-a--x,Title A,Some details,Health,2026-12-10,open-items-2026-11-28,a--x,pending\n"
                + "pot-b--y,Title B,Details B,Money,,open-items-2026-11-28,b--y,pending\n"
                + "pot-c--z,Title C,Details C,Home,2026-12-01,open-items-2026-11-28,c--z,converted\n"
                + "pot-d--w,Title D,Details D,Home,not-a-date,open-items-2026-11-28,d--w,pending\n"
                + ",No id row,Details,Home,,open-items-2026-11-28,e--w,pending\n";
        List<SheetSync.SheetPotential> pots = SheetSync.parsePotentialCsv(csv);
        check("potential CSV parses 2 pending rows (converted + bad due + no-id skipped)",
                pots.size() == 2);
        check("dated row due parses to 2026-12-10 UTC midnight",
                pots.get(0).dueMillis == 1796860800000L);
        check("empty due parses to 0 (no due date)",
                pots.get(1).dueMillis == 0);
        check("sourceRef preserved",
                "a--x".equals(pots.get(0).sourceRef));
        Potential fromSheet = SheetSync.toPotential(pots.get(0));
        check("sheet row converts to pending Potential",
                fromSheet.isPending()
                        && "pot-a--x".equals(fromSheet.potentialId)
                        && "Title A".equals(fromSheet.title));

        // 9. Potential due parsing edge cases.
        check("dash due -> 0", SheetSync.parsePotentialDue("—") == 0);
        check("empty due -> 0", SheetSync.parsePotentialDue("") == 0);
        check("ISO datetime due parses",
                SheetSync.parsePotentialDue("2026-11-30T09:00:00-08:00") == 1796058000000L);
        check("garbage due -> -1 (row skipped)",
                SheetSync.parsePotentialDue("not-a-date") == -1);

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURES");
        if (failures > 0) System.exit(1);
    }
}
