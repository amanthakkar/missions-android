package com.example.reminders;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Universal local search (v0.8, brief §4). Pure Java — no Android
 * imports, host-testable (test/SearchIndexTest.java).
 *
 * Searches mission titles + notes, Potential titles + details, and
 * the activity-log history — all on-device, no network, no backend.
 * Semantic search is NOT claimed: this is tokenised substring
 * matching, ranked by where the match lands (title > note > history).
 * An empty query returns nothing (the caller shows recents/empty
 * state instead of the whole database).
 */
public final class SearchIndex {
    private SearchIndex() {}

    /** One searchable row, whatever it came from. */
    public static final class Hit {
        /** "mission" | "potential" | "history". */
        public String kind;
        /** Stable id (mission id, potential id, or -1 for history). */
        public String refId;
        public String title;
        public String snippet;
        /** 0–100: title match 100, note 70, history 40 (plus a small
         * bonus for a match at the start of the title). */
        public int score;

        public Hit(String kind, String refId, String title, String snippet, int score) {
            this.kind = kind;
            this.refId = refId;
            this.title = title;
            this.snippet = snippet;
            this.score = score;
        }
    }

    /** One searchable document. */
    public static final class Doc {
        public final String kind;
        public final String refId;
        public final String title;
        public final String body;

        public Doc(String kind, String refId, String title, String body) {
            this.kind = kind;
            this.refId = refId;
            this.title = title == null ? "" : title;
            this.body = body == null ? "" : body;
        }
    }

    /** Search docs for the query. Tokens are ANDed (every word must
     * match somewhere in title+body). Results are ranked by score,
     * then by title. */
    public static List<Hit> search(List<Doc> docs, String query) {
        List<Hit> out = new ArrayList<Hit>();
        if (docs == null || query == null) return out;
        String[] tokens = tokenize(query);
        if (tokens.length == 0) return out;
        for (Doc d : docs) {
            String titleLow = d.title.toLowerCase(Locale.US);
            String bodyLow = d.body.toLowerCase(Locale.US);
            boolean allMatch = true;
            int score = 0;
            for (String t : tokens) {
                boolean inTitle = titleLow.contains(t);
                boolean inBody = bodyLow.contains(t);
                if (!inTitle && !inBody) { allMatch = false; break; }
                if (inTitle) score += 100;
                else score += 70;
            }
            if (!allMatch) continue;
            if (titleLow.startsWith(tokens[0])) score += 10;
            String snippet = d.body.length() > 80
                    ? d.body.substring(0, 80) + "…" : d.body;
            out.add(new Hit(d.kind, d.refId, d.title, snippet, score));
        }
        java.util.Collections.sort(out, new java.util.Comparator<Hit>() {
            @Override public int compare(Hit a, Hit b) {
                int c = Integer.compare(b.score, a.score);
                if (c != 0) return c;
                return a.title.compareToIgnoreCase(b.title);
            }
        });
        return out;
    }

    /** Lower-cased word tokens (splits on anything not a letter or
     * digit; drops empties and 1-letter tokens). */
    static String[] tokenize(String query) {
        if (query == null) return new String[0];
        String[] raw = query.toLowerCase(Locale.US).split("[^a-z0-9]+");
        List<String> out = new ArrayList<String>();
        for (String t : raw) {
            if (t.length() >= 2) out.add(t);
        }
        return out.toArray(new String[0]);
    }
}
