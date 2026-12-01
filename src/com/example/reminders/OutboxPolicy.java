package com.example.reminders;

/**
 * Pure logic for the offline outbox (v0.5 M3): retry backoff and
 * tiny JSON payload building. No Android imports — host-testable
 * (see test/OutboxTest.java).
 */
public final class OutboxPolicy {
    private OutboxPolicy() {}

    /** After this many failed upload attempts an event is marked
     * failed (surfaced in Diagnostics, never silently dropped). */
    public static final int MAX_ATTEMPTS = 5;
    /** First retry after 30 s, doubling each time, capped at 1 h. */
    public static final long BASE_DELAY_MILLIS = 30 * 1000L;
    public static final long MAX_DELAY_MILLIS = 60 * 60 * 1000L;

    /** Delay before the next retry, given how many attempts failed. */
    public static long nextRetryDelayMillis(int failedAttempts) {
        if (failedAttempts <= 0) return 0;
        long d = BASE_DELAY_MILLIS;
        for (int i = 1; i < failedAttempts; i++) {
            d *= 2;
            if (d >= MAX_DELAY_MILLIS) return MAX_DELAY_MILLIS;
        }
        return Math.min(d, MAX_DELAY_MILLIS);
    }

    /** Escape a string for inclusion in a JSON string value. */
    public static String escape(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        return sb.toString();
    }

    /** "\"key\":\"value\"" (already quoted, ready for obj()). */
    public static String pair(String key, String value) {
        return "\"" + escape(key) + "\":\"" + escape(value) + "\"";
    }

    /** "\"key\":123" (already quoted, ready for obj()). */
    public static String pairLong(String key, long value) {
        return "\"" + escape(key) + "\":" + value;
    }

    /** "\"key\":true" (already quoted, ready for obj()). */
    public static String pairBool(String key, boolean value) {
        return "\"" + escape(key) + "\":" + (value ? "true" : "false");
    }

    /** "{...}" from already-built pair strings. */
    public static String obj(String... pairs) {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < pairs.length; i++) {
            if (i > 0) sb.append(",");
            sb.append(pairs[i]);
        }
        sb.append("}");
        return sb.toString();
    }
}
