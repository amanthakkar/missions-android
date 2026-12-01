package com.example.reminders;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * v0.2 — read missions from a Google Sheet via its public CSV export.
 *
 * Pure Java (no Android imports) so this exact code can be tested on the
 * build host. Read-only: the app imports rows from the sheet's "Missions"
 * tab; write-back is a later step.
 *
 * The sheet must be shared as "Anyone with the link can view" — otherwise
 * the export URL returns HTTP 403 and fetchCsv throws.
 *
 * Sheet columns: mission_id, title, due_time, status, list, notes.
 * due_time is ISO-8601 with an offset, e.g. 2026-11-28T19:00:00-08:00.
 * Only rows with status "active" are imported.
 * v0.3: an EMPTY due_time means a no-deadline list mission — it IS
 * imported, with dueMillis == 0 and hasDue == false. Only a NON-EMPTY
 * but unparseable due_time is skipped.
 */
public class SheetSync {

    /** The missions workbook (dedicated — NOT the open-items workbook). */
    public static final String DEFAULT_SPREADSHEET_ID =
            "YOUR_SPREADSHEET_ID";

    public static final String SHEET_TAB = "Missions";

    /** v0.5 M4: the Potential tab is the derived read-model for the
     * inbox (§4.5). Columns: potential_id, title, details, list,
     * due, source, source_ref, status. */
    public static final String POTENTIAL_TAB = "Potential";

    /** One row of the sheet's Potential tab. */
    public static class SheetPotential {
        public String potentialId;
        public String title;
        public String details;
        public String list;
        /** Raw due text from the sheet ("2026-12-31", ISO datetime,
         * or "—"/empty = no due date). */
        public String dueRaw;
        public long dueMillis;
        public String source;
        public String sourceRef;
        public String status;
    }

    /** CSV export URL for any tab, selected by tab name. */
    public static String exportUrlForTab(String spreadsheetId, String tab) {
        return "https://docs.google.com/spreadsheets/d/" + spreadsheetId
                + "/gviz/tq?tqx=out:csv&sheet=" + tab;
    }

    /** One row of the sheet's Missions tab. */
    public static class SheetMission {
        public String missionId;
        public String title;
        public long dueMillis;
        /** False when due_time was empty: a no-deadline list mission. */
        public boolean hasDue = true;
        public String status;
        public String list;
        public String notes;
        /** Free-text note/context (the "notes" column). */
        public String details;
    }

    /** CSV export URL for a tab, selected by tab name.
     * NOTE: the path is /gviz/tq (not /gviz/tqx) — the tqx path 404s
     * even on a link-shared sheet; verified live Nov 28. */
    public static String exportUrl(String spreadsheetId) {
        return "https://docs.google.com/spreadsheets/d/" + spreadsheetId
                + "/gviz/tq?tqx=out:csv&sheet=" + SHEET_TAB;
    }

    /** Fetch any tab as CSV. Throws IOException (message carries
     * the HTTP status) on any non-200 response. */
    public static String fetchCsvTab(String spreadsheetId, String tab)
            throws IOException {
        URL url = new URL(exportUrlForTab(spreadsheetId, tab));
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setInstanceFollowRedirects(true);
        int code = conn.getResponseCode();
        if (code != HttpURLConnection.HTTP_OK) {
            throw new IOException("Sheet fetch failed: HTTP " + code);
        }
        InputStream in = conn.getInputStream();
        try {
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) != -1) sb.append(buf, 0, n);
            return sb.toString();
        } finally {
            in.close();
        }
    }

    /** Fetch the Missions tab as CSV. Throws IOException (message carries
     * the HTTP status) on any non-200 response. */
    public static String fetchCsv(String spreadsheetId) throws IOException {
        URL url = new URL(exportUrl(spreadsheetId));
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setInstanceFollowRedirects(true);
        int code = conn.getResponseCode();
        if (code != HttpURLConnection.HTTP_OK) {
            throw new IOException("Sheet fetch failed: HTTP " + code);
        }
        InputStream in = conn.getInputStream();
        try {
            BufferedReader r = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) != -1) sb.append(buf, 0, n);
            return sb.toString();
        } finally {
            in.close();
        }
    }

    /** Parse the exported CSV into sheet missions. Skips the header row,
     * blank rows, rows with a NON-EMPTY but unparseable due_time, and rows
     * whose status is not "active" (case-insensitive). An empty due_time
     * imports as a no-deadline mission (dueMillis == 0, hasDue == false). */
    public static List<SheetMission> parseCsv(String csv) {
        List<SheetMission> out = new ArrayList<SheetMission>();
        if (csv == null) return out;
        List<String[]> rows = parseRows(csv);
        boolean first = true;
        for (String[] row : rows) {
            if (first) { first = false; continue; } // header
            if (row.length < 4) continue;
            String missionId = cell(row, 0);
            String title = cell(row, 1);
            String due = cell(row, 2);
            String status = cell(row, 3);
            if (missionId.isEmpty() || title.isEmpty()) continue;
            if (!"active".equalsIgnoreCase(status.trim())) continue;
            long dueMillis;
            boolean hasDue;
            if (due.trim().isEmpty()) {
                // No-deadline list mission (v0.3): import, never schedule.
                dueMillis = 0;
                hasDue = false;
            } else {
                dueMillis = parseDue(due);
                if (dueMillis < 0) continue; // genuinely malformed: skip
                hasDue = true;
            }
            SheetMission m = new SheetMission();
            m.missionId = missionId.trim();
            m.title = title;
            m.dueMillis = dueMillis;
            m.hasDue = hasDue;
            m.status = status.trim();
            m.list = cell(row, 4);
            m.notes = cell(row, 5);
            m.details = cell(row, 5);
            out.add(m);
        }
        return out;
    }

    /** ISO-8601 with offset -> epoch millis, or -1 if unparseable. */
    public static long parseDue(String s) {
        if (s == null) return -1;
        try {
            return OffsetDateTime.parse(s.trim()).toInstant().toEpochMilli();
        } catch (Exception e) {
            return -1;
        }
    }

    /** Potential due value: an ISO date ("2026-12-31"), an ISO
     * datetime with offset, or "—"/empty = no due date (0). A
     * bare date means end of that day in the user's timezone is NOT
     * assumed — it parses as midnight UTC, i.e. "due that day";
     * the app displays the date, never a fake time. Returns -1
     * only for a non-empty, non-dash, unparseable value. */
    public static long parsePotentialDue(String s) {
        if (s == null) return 0;
        String t = s.trim();
        if (t.isEmpty() || "—".equals(t) || "-".equals(t)) return 0;
        long dt = parseDue(t);
        if (dt >= 0) return dt;
        try {
            return java.time.LocalDate.parse(t)
                    .atStartOfDay(java.time.ZoneOffset.UTC)
                    .toInstant().toEpochMilli();
        } catch (Exception e) {
            return -1;
        }
    }

    /** Parse the Potential tab CSV into sheet potentials. Skips the
     * header, blank rows, rows without a potential_id/title/
     * source_ref, and rows with a genuinely malformed due value.
     * Only rows whose status is "pending" (or empty, treated as
     * pending) are returned — converted/dismissed rows are history,
     * not inbox items; the local store already knows their state
     * and re-seeding must never resurrect them. */
    public static List<SheetPotential> parsePotentialCsv(String csv) {
        List<SheetPotential> out = new ArrayList<SheetPotential>();
        if (csv == null) return out;
        List<String[]> rows = parseRows(csv);
        boolean first = true;
        for (String[] row : rows) {
            if (first) { first = false; continue; } // header
            if (row.length < 8) continue;
            String potentialId = cell(row, 0);
            String title = cell(row, 1);
            String sourceRef = cell(row, 6);
            String status = cell(row, 7);
            if (potentialId.isEmpty() || title.isEmpty()
                    || sourceRef.isEmpty()) continue;
            if (!status.trim().isEmpty()
                    && !"pending".equalsIgnoreCase(status.trim())) continue;
            String dueRaw = cell(row, 4);
            long dueMillis = parsePotentialDue(dueRaw);
            if (dueMillis < 0) continue;
            SheetPotential p = new SheetPotential();
            p.potentialId = potentialId.trim();
            p.title = title;
            p.details = cell(row, 2);
            p.list = cell(row, 3);
            p.dueRaw = dueRaw;
            p.dueMillis = dueMillis;
            p.source = cell(row, 5);
            p.sourceRef = sourceRef.trim();
            p.status = status.trim().isEmpty() ? "pending" : status.trim();
            out.add(p);
        }
        return out;
    }

    /** Convert a parsed sheet potential into a local Potential.
     * The createdAt is "now" on first seed; the triage sort uses
     * due first, so seed order does not decide the display order. */
    public static Potential toPotential(SheetPotential sp) {
        Potential p = new Potential();
        p.potentialId = sp.potentialId;
        p.title = sp.title;
        p.details = sp.details;
        p.list = sp.list;
        p.dueMillis = sp.dueMillis;
        p.source = sp.source.isEmpty()
                ? Potential.SOURCE_OPEN_ITEMS : sp.source;
        p.sourceRef = sp.sourceRef;
        p.state = Potential.STATE_PENDING;
        p.revision = 1;
        p.createdAt = System.currentTimeMillis();
        return p;
    }

    private static String cell(String[] row, int i) {
        if (i >= row.length || row[i] == null) return "";
        return row[i];
    }

    // ---- minimal CSV parser (quoted fields, doubled quotes, embedded
    // commas and newlines inside quotes) ----

    private static List<String[]> parseRows(String csv) {
        List<String[]> rows = new ArrayList<String[]>();
        List<String> cur = new ArrayList<String>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        int n = csv.length();
        for (int i = 0; i < n; i++) {
            char c = csv.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < n && csv.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(c);
                }
            } else if (c == '"') {
                inQuotes = true;
            } else if (c == ',') {
                cur.add(field.toString());
                field.setLength(0);
            } else if (c == '\r') {
                // ignore; \n ends the row
            } else if (c == '\n') {
                cur.add(field.toString());
                field.setLength(0);
                rows.add(cur.toArray(new String[0]));
                cur = new ArrayList<String>();
            } else {
                field.append(c);
            }
        }
        if (field.length() > 0 || !cur.isEmpty()) {
            cur.add(field.toString());
            rows.add(cur.toArray(new String[0]));
        }
        return rows;
    }
}
