import com.example.reminders.SearchIndex;
import com.example.reminders.SearchIndex.Doc;
import com.example.reminders.SearchIndex.Hit;

import java.util.ArrayList;
import java.util.List;

/**
 * Host tests for local search (v0.8, brief §2). Covers: title
 * matches outrank body matches; tokens are ANDed; a title-start
 * match outranks a mid-title match; no match returns empty; empty
 * query returns empty. Substring tokens only — no semantic search
 * is claimed.
 * Usage: javac -d /tmp/searchtest <src>/SearchIndex.java
 *        SearchIndexTest.java && java -cp /tmp/searchtest
 *        SearchIndexTest
 */
public class SearchIndexTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        List<Doc> docs = new ArrayList<Doc>();
        docs.add(new Doc("mission", "1", "Buy oat milk",
                "from the list at Trader Joe's"));
        docs.add(new Doc("mission", "2", "Call the dentist",
                "book oat milk appointment"));
        docs.add(new Doc("potential", "pot-x", "Oat milk subscription",
                "monthly delivery"));
        docs.add(new Doc("history", "h1", "10:00  Bought oat milk",
                ""));

        // 1. Title match outranks body-only match.
        List<Hit> r1 = SearchIndex.search(docs, "oat milk");
        check("oat milk finds 4 docs", r1.size() == 4);
        check("title-start match first",
                r1.size() > 0 && "Oat milk subscription".equals(r1.get(0).title));
        check("body-only match last",
                r1.size() > 0
                        && "Call the dentist".equals(
                                r1.get(r1.size() - 1).title));

        // 2. Tokens are ANDed (each token may match in title or
        // body, but every token must match somewhere).
        List<Hit> r2 = SearchIndex.search(docs, "oat zebra");
        check("ANDed tokens: no doc has both", r2.isEmpty());
        List<Hit> r3 = SearchIndex.search(docs, "call dentist");
        check("ANDed tokens: one doc has both", r3.size() == 1);

        // 3. Title-start match outranks mid-title match.
        List<Hit> r4 = SearchIndex.search(docs, "oat");
        check("title-start first",
                r4.size() > 0 && "Oat milk subscription".equals(r4.get(0).title));

        // 4. No match / empty query.
        check("no match returns empty",
                SearchIndex.search(docs, "zebra").isEmpty());
        check("empty query returns empty",
                SearchIndex.search(docs, "   ").isEmpty());
        check("null query returns empty",
                SearchIndex.search(docs, null).isEmpty());

        // 5. Case-insensitive.
        check("case-insensitive",
                SearchIndex.search(docs, "OAT MILK").size() == 4);

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURE(S)");
        if (failures > 0) System.exit(1);
    }
}
