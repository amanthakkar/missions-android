package com.example.reminders;

import java.util.ArrayList;
import java.util.List;

/**
 * Universal API contract (v0.8, brief §6). Pure Java — no Android
 * imports, host-testable (test/ApiContractTest.java).
 *
 * One authenticated event interface for authorized services (Pi,
 * n8n, watch/job watchers, OpenLedger, printer integrations) to
 * propose or create missions, update context, record monitoring
 * state and receive outcomes. Default external suggestions land in
 * Potential unless explicitly authorized to create reminders.
 *
 * This class is the APP-SIDE schema: validation + capability
 * mapping, shared by the Worker implementation (worker/worker.js)
 * and the app's FCM/API ingestion. The server side enforces the
 * same rules; this copy lets the app reject malformed inbound
 * payloads before applying them, and lets host tests pin the
 * contract without a network.
 *
 * Wire format (JSON):
 * {
 *   "schema_version": 1, "event_id": "<uuid>", "source": "pi",
 *   "source_ref": "<stable dedup key>", "type": "mission_created",
 *   "mission_id": 123, "occurrence_id": "123:456", "revision": 2,
 *   "created_at": 1735689600000,
 *   "hard_deadline_at": 0, "first_reminder_at": 0,
 *   "next_reminder_at": 0, "window_start": 0, "window_end": 0,
 *   "timezone": "America/Los_Angeles", "estimated_minutes": 30,
 *   "effort": "low", "escalation": "standard",
 *   "payload": { ... type-specific fields ... }
 * }
 * event_id is the idempotency key: the server dedupes on it, so a
 * retry can never double-apply. The server assigns the ordered
 * sequence transactionally (see docs/KV-SEQUENCE-AUDIT.md — KV
 * alone is NOT atomic under concurrency; Durable Objects are the
 * proposed fix).
 */
public final class ApiContract {
    private ApiContract() {}

    public static final int SCHEMA_VERSION = 1;

    /** Event types (brief §6, reconciled with the existing outbox
     * types — no parallel protocol: the same names flow through the
     * app outbox, the Worker and the API). */
    public static final String[] EVENT_TYPES = {
            "mission_created", "context_updated", "reminder_rescheduled",
            "mission_snoozed", "blocker_reported", "doing_started",
            "doing_extended", "mission_completed", "mission_cancelled",
            "potential_parked", "monitor_updated", "voice_uploaded",
            "anton_processed"
    };

    /** Producer capabilities (scoped tokens, independently revocable). */
    public static final String CAP_PROPOSE = "propose";
    public static final String CAP_CREATE = "create";
    public static final String CAP_MONITOR = "monitor";
    public static final String CAP_CONTEXT = "context";

    /** Which capability a type needs. */
    public static String capabilityFor(String type) {
        if (type == null) return null;
        if ("mission_created".equals(type)) return CAP_CREATE;
        if ("potential_parked".equals(type)) return CAP_PROPOSE;
        if ("monitor_updated".equals(type)) return CAP_MONITOR;
        if ("context_updated".equals(type) || "reminder_rescheduled".equals(type)) {
            return CAP_CONTEXT;
        }
        // Lifecycle types (snoozed, done, doing, blocked, cancelled,
        // voice_uploaded, anton_processed) are produced by the app /
        // Anton, not by external producers.
        return null;
    }

    /** True when the type is one the contract knows. */
    public static boolean isKnownType(String type) {
        if (type == null) return false;
        for (String t : EVENT_TYPES) {
            if (t.equals(type)) return true;
        }
        return false;
    }

    /** Validation outcome. */
    public static final class Validation {
        public boolean ok;
        /** Machine-readable problem, e.g. "bad_schema_version". */
        public String error;
        /** Plain-words explanation for logs/UI. */
        public String message;

        public Validation(boolean ok, String error, String message) {
            this.ok = ok;
            this.error = error;
            this.message = message;
        }
    }

    /** Validate an inbound API event (header-level fields only —
     * the caller validates payload contents per type). */
    public static Validation validate(int schemaVersion, String eventId,
                                      String source, String sourceRef,
                                      String type) {
        if (schemaVersion != SCHEMA_VERSION) {
            return new Validation(false, "bad_schema_version",
                    "schema_version must be " + SCHEMA_VERSION);
        }
        if (eventId == null || eventId.trim().isEmpty()) {
            return new Validation(false, "missing_event_id",
                    "event_id (idempotency key) is required");
        }
        if (source == null || source.trim().isEmpty()) {
            return new Validation(false, "missing_source",
                    "source is required");
        }
        if (sourceRef == null || sourceRef.trim().isEmpty()) {
            return new Validation(false, "missing_source_ref",
                    "source_ref (dedup key) is required");
        }
        if (!isKnownType(type)) {
            return new Validation(false, "unknown_type",
                    "unknown event type: " + type);
        }
        return new Validation(true, null, null);
    }

    /** True when a producer token with these capabilities may emit
     * this type. External producers may never emit app/Anton-only
     * lifecycle types (capabilityFor returns null for those). */
    public static boolean mayEmit(List<String> capabilities, String type) {
        String need = capabilityFor(type);
        if (need == null) return false;
        if (capabilities == null) return false;
        for (String c : capabilities) {
            if (need.equals(c)) return true;
        }
        return false;
    }

    /** External suggestions default to Potential unless the producer
     * is authorized to create reminders (CAP_CREATE) AND the event
     * explicitly asks for a mission. Anything else lands in
     * Potential for the owner's approval. */
    public static boolean defaultsToPotential(List<String> capabilities,
                                              boolean wantsMission) {
        if (!wantsMission) return true;
        if (capabilities == null) return true;
        for (String c : capabilities) {
            if (CAP_CREATE.equals(c)) return false;
        }
        return true;
    }

    /** The fields an external producer may set on a created mission.
     * Anything else is ignored server-side (never trust the wire). */
    public static final String[] CREATABLE_FIELDS = {
            "title", "hard_deadline_at", "first_reminder_at",
            "next_reminder_at", "window_start", "window_end",
            "timezone", "estimated_minutes", "effort", "escalation",
            "list", "notes", "schedule_mode", "contexts"
    };

    public static boolean isCreatableField(String field) {
        if (field == null) return false;
        for (String f : CREATABLE_FIELDS) {
            if (f.equals(field)) return true;
        }
        return false;
    }

    /** Redact a producer token for logs: keep the first 4 chars only. */
    public static String redactToken(String token) {
        if (token == null) return "(none)";
        if (token.length() <= 4) return "****";
        return token.substring(0, 4) + "…";
    }
}
