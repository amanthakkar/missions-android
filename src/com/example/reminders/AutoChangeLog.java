package com.example.reminders;

import java.util.ArrayList;
import java.util.List;

/**
 * Log of automatic changes (v0.9, brief "Experiments and daily-use
 * iteration": record reasons for automatic changes and support
 * undo). Pure Java — host-testable; persistence is one string in
 * Prefs (see Prefs.autoChangeLogRaw), the encoding lives here.
 *
 * An entry records what the app moved on its own (today: the
 * "When I get home" waiting state, which moves the reminder to a
 * 24 h fallback review), why (reason code + plain-words
 * explanation), and the previous time so the panel can undo it.
 * User-chosen snoozes are NOT automatic changes and are not
 * logged here. Capped at 10 entries, newest first.
 *
 * Encoding: one line per entry, fields separated by \u0001
 * (titles have the separator and newlines stripped on encode, so
 * a title can never break the format). Malformed lines are
 * skipped on decode — a corrupt log degrades to a shorter log,
 * never a crash.
 */
public final class AutoChangeLog {
    private AutoChangeLog() {}

    public static final int MAX_ENTRIES = 10;

    /** One automatic change. */
    public static final class Change {
        /** Mission the change applied to. */
        public long missionId;
        public String title;
        /** Previous reminder time (the undo target). */
        public long fromMillis;
        /** New reminder time, or 0 when the change waits for a
         * context trigger instead of a clock time. */
        public long toMillis;
        /** Reason code (SchedulingPolicy.REASON_*). */
        public String reason;
        /** Plain-words explanation, shown in the panel. */
        public String explanation;
        /** When the change was applied. */
        public long atMillis;
        /** True once the owner undid this change. */
        public boolean undone;
    }

    /** Prepend a change, newest first, capped at MAX_ENTRIES. */
    public static List<Change> record(List<Change> log, Change c) {
        List<Change> out = new ArrayList<Change>();
        if (c != null) out.add(c);
        if (log != null) out.addAll(log);
        while (out.size() > MAX_ENTRIES) out.remove(out.size() - 1);
        return out;
    }

    /** Mark one entry undone (by position, newest first). */
    public static List<Change> markUndone(List<Change> log, int index) {
        List<Change> out = new ArrayList<Change>();
        if (log == null) return out;
        for (int i = 0; i < log.size(); i++) {
            Change c = log.get(i);
            if (i == index) {
                Change copy = copyOf(c);
                copy.undone = true;
                out.add(copy);
            } else {
                out.add(c);
            }
        }
        return out;
    }

    private static Change copyOf(Change c) {
        Change n = new Change();
        n.missionId = c.missionId;
        n.title = c.title;
        n.fromMillis = c.fromMillis;
        n.toMillis = c.toMillis;
        n.reason = c.reason;
        n.explanation = c.explanation;
        n.atMillis = c.atMillis;
        n.undone = c.undone;
        return n;
    }

    /** Encode the whole log as one string ("" when empty). */
    public static String encode(List<Change> log) {
        if (log == null || log.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Change c : log) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(c.missionId).append('\u0001')
                    .append(clean(c.title)).append('\u0001')
                    .append(c.fromMillis).append('\u0001')
                    .append(c.toMillis).append('\u0001')
                    .append(clean(c.reason)).append('\u0001')
                    .append(clean(c.explanation)).append('\u0001')
                    .append(c.atMillis).append('\u0001')
                    .append(c.undone ? "1" : "0");
        }
        return sb.toString();
    }

    /** Decode; malformed lines are skipped. Never returns null. */
    public static List<Change> decode(String raw) {
        List<Change> out = new ArrayList<Change>();
        if (raw == null || raw.length() == 0) return out;
        for (String line : raw.split("\n")) {
            Change c = decodeLine(line);
            if (c != null) out.add(c);
        }
        return out;
    }

    private static Change decodeLine(String line) {
        String[] f = line.split("\u0001", -1);
        if (f.length != 8) return null;
        try {
            Change c = new Change();
            c.missionId = Long.parseLong(f[0]);
            c.title = f[1];
            c.fromMillis = Long.parseLong(f[2]);
            c.toMillis = Long.parseLong(f[3]);
            c.reason = f[4];
            c.explanation = f[5];
            c.atMillis = Long.parseLong(f[6]);
            c.undone = "1".equals(f[7]);
            return c;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace('\u0001', ' ').replace('\n', ' ')
                .replace('\r', ' ');
    }
}
