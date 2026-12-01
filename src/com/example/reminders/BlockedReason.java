package com.example.reminders;

/**
 * Blocked-mission reason picker (v0.7, first-response §4.3/§5).
 * Pure Java — no Android imports, host-testable
 * (test/BlockedReasonTest.java).
 *
 * One plain question, ELI5 wording: "What's getting in the way?"
 * The answer is recorded as a `blocked` outbox event (reason code
 * in the payload, occurrenceId on the event when the mission is
 * recurring) so Anton can help instead of the loop repeating
 * silently. Nothing is ever silently cancelled, completed, or
 * materially changed from this answer.
 */
public final class BlockedReason {
    private BlockedReason() {}

    public static final String NO_TIME = "no-time";
    public static final String NEED_INFO = "need-info";
    public static final String WAITING = "waiting-on-someone";
    public static final String DONT_KNOW = "dont-know-where-to-start";
    public static final String NO_LONGER = "no-longer-relevant";

    public static final String[] ALL = {
            NO_TIME, NEED_INFO, WAITING, DONT_KNOW, NO_LONGER
    };

    public static boolean isValid(String code) {
        if (code == null) return false;
        for (String c : ALL) {
            if (c.equals(code)) return true;
        }
        return false;
    }

    /** Plain-words label shown on the picker button. */
    public static String label(String code) {
        if (NO_TIME.equals(code)) return "No time right now";
        if (NEED_INFO.equals(code)) return "I need some information first";
        if (WAITING.equals(code)) return "Waiting on someone else";
        if (DONT_KNOW.equals(code)) return "I don't know where to start";
        if (NO_LONGER.equals(code)) return "I don't want to do this anymore";
        return code == null ? "" : code;
    }

    /** `blocked` event payload: {"reason":"<code>"} plus the
     * occurrence id when the blocked occurrence is recurring.
     * v0.8: free-text detail ("In your own words") and a voice-note
     * flag ride along — the app never fabricates a smaller step; it
     * records the ask and Anton answers. */
    public static String payloadJson(String reasonCode, String occurrenceId) {
        return payloadJson(reasonCode, occurrenceId, null, false, false);
    }

    /** Full v0.8 payload. `freeText` is the owner's own words
     * (truncated at 500 chars — the rest stays in the mission
     * details); `hasVoiceNote` means a voice message is attached
     * (sent as its own voice event); `smallerStepRequested` means
     * the owner tapped "Suggest a smaller step". */
    public static String payloadJson(String reasonCode, String occurrenceId,
                                     String freeText, boolean hasVoiceNote,
                                     boolean smallerStepRequested) {
        StringBuilder sb = new StringBuilder("{");
        sb.append(OutboxPolicy.pair("reason",
                reasonCode == null ? "" : reasonCode));
        if (occurrenceId != null) {
            sb.append(",").append(OutboxPolicy.pair("occurrence_id", occurrenceId));
        }
        if (freeText != null && !freeText.trim().isEmpty()) {
            String t = freeText.trim();
            if (t.length() > 500) t = t.substring(0, 500);
            sb.append(",").append(OutboxPolicy.pair("detail", t));
        }
        if (hasVoiceNote) {
            sb.append(",\"has_voice_note\":true");
        }
        if (smallerStepRequested) {
            sb.append(",\"smaller_step_requested\":true");
        }
        sb.append("}");
        return sb.toString();
    }
}
