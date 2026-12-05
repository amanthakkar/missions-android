package com.example.reminders;

/**
 * Pure JSON codec for PendingQueue entries (v0.9). Host-testable:
 * no Android imports — the app-side PendingQueue keeps the
 * SharedPreferences + JSONArray plumbing, this class owns the
 * per-entry shape so the FIFO queue cannot silently corrupt it.
 *
 * Two entry shapes, both order-independent on decode:
 * - mission: {"id":<long>,"doing":<bool>}
 * - routine: {"routine":"<uuid>","kind":"night"|"arrival"}
 *
 * The mission shape is byte-identical to what v0.5–v0.8 wrote, so
 * entries queued before the upgrade keep working. A routine entry
 * never carries a mission id (id is -1 when read back).
 */
public final class PendingQueueCodec {
    private PendingQueueCodec() {}

    /** One decoded queue entry. */
    public static final class EntryData {
        /** Mission id, or -1 for routine entries. */
        public long missionId = -1;
        public boolean doingCheck;
        /** Routine UUID, or null for mission entries. */
        public String routineId;
        /** Routine kind ("night" / "arrival"), null for missions. */
        public String routineKind;

        public boolean isRoutine() {
            return routineId != null;
        }
    }

    /** Encode a mission entry — byte-identical to the v0.5 format. */
    public static String encodeMission(long missionId, boolean doingCheck) {
        return "{\"id\":" + missionId + ",\"doing\":" + doingCheck + "}";
    }

    /** Encode a routine entry. */
    public static String encodeRoutine(String routineId, String kind) {
        return "{\"routine\":\"" + escape(routineId)
                + "\",\"kind\":\"" + escape(kind) + "\"}";
    }

    /** Decode one entry object; null when the JSON is unparseable
     * or carries neither an id nor a routine. */
    public static EntryData decode(String json) {
        if (json == null) return null;
        EntryData e = new EntryData();
        String routine = stringValue(json, "routine");
        if (routine != null && routine.length() > 0) {
            e.routineId = routine;
            e.routineKind = stringValue(json, "kind");
            return e;
        }
        Long id = longValue(json, "id");
        if (id == null) return null;
        e.missionId = id.longValue();
        Boolean doing = boolValue(json, "doing");
        e.doingCheck = doing != null && doing.booleanValue();
        return e;
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** Value of "key":"..." (unescaped), or null when absent. */
    static String stringValue(String json, String key) {
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return null;
        int colon = json.indexOf(':', k + key.length() + 2);
        if (colon < 0) return null;
        int i = colon + 1;
        while (i < json.length() && json.charAt(i) == ' ') i++;
        if (i >= json.length() || json.charAt(i) != '"') return null;
        StringBuilder out = new StringBuilder();
        i++;
        while (i < json.length()) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                out.append(json.charAt(i + 1));
                i += 2;
                continue;
            }
            if (c == '"') return out.toString();
            out.append(c);
            i++;
        }
        return null;
    }

    /** Value of "key":<digits>, or null when absent/unparseable. */
    static Long longValue(String json, String key) {
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return null;
        int colon = json.indexOf(':', k + key.length() + 2);
        if (colon < 0) return null;
        int i = colon + 1;
        while (i < json.length() && json.charAt(i) == ' ') i++;
        int start = i;
        if (i < json.length() && json.charAt(i) == '-') i++;
        while (i < json.length() && Character.isDigit(json.charAt(i))) i++;
        if (i == start || (i == start + 1 && json.charAt(start) == '-')) {
            return null;
        }
        try {
            return Long.valueOf(json.substring(start, i));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Value of "key":true/false, or null when absent. */
    static Boolean boolValue(String json, String key) {
        int k = json.indexOf("\"" + key + "\"");
        if (k < 0) return null;
        int colon = json.indexOf(':', k + key.length() + 2);
        if (colon < 0) return null;
        String tail = json.substring(colon + 1).trim();
        if (tail.startsWith("true")) return Boolean.TRUE;
        if (tail.startsWith("false")) return Boolean.FALSE;
        return null;
    }
}
