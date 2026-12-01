package com.example.reminders;

import java.util.ArrayList;
import java.util.List;

/**
 * The v0.4–M2 hand-rolled JSON store format, kept for exactly one job:
 * migrating the old SharedPreferences store into SQLite (v0.5 M3),
 * plus a last-resort fallback if SQLite ever fails to open.
 *
 * Known flaw (risk R2): a '}' inside a title ends the object early,
 * so that mission is dropped by the parser; any parse exception in
 * the old store made loadAll() return an empty list, and the next
 * save overwrote the file with that empty list — total data loss
 * from one bad byte. The migration preserves everything this parser
 * can see (nothing the app could previously load is lost), and the
 * flaw dies with the parser: SQLite never parses titles.
 *
 * No Android imports — host-testable (see test/MigrationTest.java).
 */
public final class LegacyJson {
    private LegacyJson() {}

    /** Parse the old missions_json string. Never throws: a bad object
     * is skipped, a bad string yields an empty list. */
    public static List<Mission> parse(String json) {
        List<Mission> out = new ArrayList<Mission>();
        if (json == null) return out;
        try {
            int i = 0;
            int n = json.length();
            while (i < n) {
                int objStart = json.indexOf('{', i);
                if (objStart < 0) break;
                int objEnd = json.indexOf('}', objStart);
                if (objEnd < 0) break;
                String obj = json.substring(objStart + 1, objEnd);
                Mission m = parseObject(obj);
                if (m != null) out.add(m);
                i = objEnd + 1;
            }
        } catch (Exception e) {
            // Keep what was parsed so far; never throw.
        }
        return out;
    }

    /** Serialize a mission list in the old format (fallback writes). */
    public static String serialize(List<Mission> all) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < all.size(); i++) {
            Mission m = all.get(i);
            if (i > 0) sb.append(",");
            sb.append("{\"id\":").append(m.id)
              .append(",\"title\":\"").append(escape(m.title)).append("\"")
              .append(",\"due\":").append(m.dueMillis)
              .append(",\"done\":").append(m.done)
              .append(",\"delays\":").append(m.delayCount);
            if (m.sheetId != null) {
                sb.append(",\"sheet\":\"").append(escape(m.sheetId)).append("\"");
            }
            if (m.list != null) {
                sb.append(",\"list\":\"").append(escape(m.list)).append("\"");
            }
            if (m.details != null) {
                sb.append(",\"details\":\"").append(escape(m.details)).append("\"");
            }
            if (m.failed) {
                sb.append(",\"failed\":true");
            }
            if (m.doingUntilMillis > 0) {
                sb.append(",\"doing\":").append(m.doingUntilMillis);
            }
            if (m.deferredUntilMillis > 0) {
                sb.append(",\"defer\":").append(m.deferredUntilMillis);
            }
            if (m.location != null) {
                sb.append(",\"loc\":\"").append(escape(m.location)).append("\"");
            }
            // v0.7: recurrence fields, so the legacy fallback never
            // silently drops a series.
            if (m.recurrence != null) {
                sb.append(",\"rec\":\"").append(escape(m.recurrence)).append("\"");
            }
            if (m.occurrenceStartMillis > 0) {
                sb.append(",\"occ\":").append(m.occurrenceStartMillis);
            }
            if (m.occurrenceIndex > 0) {
                sb.append(",\"occi\":").append(m.occurrenceIndex);
            }
            if (m.failedStreak > 0) {
                sb.append(",\"fstreak\":").append(m.failedStreak);
            }
            if (m.blockedReason != null) {
                sb.append(",\"blocked\":\"").append(escape(m.blockedReason)).append("\"");
            }
            sb.append("}");
        }
        sb.append("]");
        return sb.toString();
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }

    private static Mission parseObject(String obj) {
        long id = longField(obj, "id", -1);
        long due = longField(obj, "due", 0);
        boolean done = boolField(obj, "done");
        int delays = (int) longField(obj, "delays", 0);
        String title = stringField(obj, "title");
        if (id < 0 || title == null) return null;
        Mission m = new Mission(id, title, due);
        m.done = done;
        m.delayCount = delays;
        m.sheetId = stringField(obj, "sheet");
        m.list = stringField(obj, "list");
        m.details = stringField(obj, "details");
        m.failed = boolField(obj, "failed");
        m.doingUntilMillis = longField(obj, "doing", 0);
        m.deferredUntilMillis = longField(obj, "defer", 0);
        m.location = stringField(obj, "loc");
        m.recurrence = stringField(obj, "rec");
        m.occurrenceStartMillis = longField(obj, "occ", 0);
        m.occurrenceIndex = (int) longField(obj, "occi", 0);
        m.failedStreak = (int) longField(obj, "fstreak", 0);
        m.blockedReason = stringField(obj, "blocked");
        return m;
    }

    private static long longField(String obj, String key, long def) {
        String needle = "\"" + key + "\":";
        int p = obj.indexOf(needle);
        if (p < 0) return def;
        int s = p + needle.length();
        int e = s;
        while (e < obj.length() && (Character.isDigit(obj.charAt(e)) || obj.charAt(e) == '-')) e++;
        try { return Long.parseLong(obj.substring(s, e)); } catch (NumberFormatException ex) { return def; }
    }

    private static boolean boolField(String obj, String key) {
        String needle = "\"" + key + "\":";
        int p = obj.indexOf(needle);
        if (p < 0) return false;
        return obj.startsWith("true", p + needle.length());
    }

    private static String stringField(String obj, String key) {
        String needle = "\"" + key + "\":\"";
        int p = obj.indexOf(needle);
        if (p < 0) return null;
        int s = p + needle.length();
        StringBuilder sb = new StringBuilder();
        for (int i = s; i < obj.length(); i++) {
            char c = obj.charAt(i);
            if (c == '\\' && i + 1 < obj.length()) {
                char nx = obj.charAt(i + 1);
                if (nx == 'n') { sb.append('\n'); i++; }
                else if (nx == 'r') { sb.append('\r'); i++; }
                else if (nx == 't') { sb.append('\t'); i++; }
                else if (nx == '"' || nx == '\\') { sb.append(nx); i++; }
                else sb.append(c);
            } else if (c == '"') {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        return null;
    }
}
