package com.example.reminders;

/**
 * One event in the offline outbox (v0.5 M3, first-response §4.3).
 * Append-only: every local mutation writes its event to the outbox
 * first, then applies locally. The Worker (v0.5 M4) deduplicates by
 * eventId, so a retry can never double-apply.
 *
 * No Android imports — host-testable.
 */
public class MissionEvent {
    /** Stable client-generated UUID — the idempotency key. */
    public String eventId;
    public long missionId;
    /** Null until recurrence (v0.6). */
    public String occurrenceId;
    /** created, updated, done, reopened, snoozed, failed, cancelled,
     * doing_started, doing_extended, doing_stopped, deferred, fired,
     * displayed. */
    public String type;
    /** aman / anton / system / sheet-edit. */
    public String actor;
    /** Client wall-clock time of the tap. */
    public long clientTime;
    /** Small JSON object (or null): old/new values, reason codes. */
    public String payload;
    /** pending / sent / failed / acknowledged (v0.6.1: Anton read it —
     *  only then may a voice_note audio file be deleted). */
    public String status;
    public int attempts;
    public long nextRetryMillis;
    public long createdAt;

    public MissionEvent(String eventId, long missionId, String type,
                        String actor, long clientTime, String payload) {
        this.eventId = eventId;
        this.missionId = missionId;
        this.occurrenceId = null;
        this.type = type;
        this.actor = actor;
        this.clientTime = clientTime;
        this.payload = payload;
        this.status = "pending";
        this.attempts = 0;
        this.nextRetryMillis = 0;
        this.createdAt = clientTime;
    }
}
