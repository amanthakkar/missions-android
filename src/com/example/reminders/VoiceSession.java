package com.example.reminders;

/**
 * Long-form voice recorder state machine (v0.8, brief §5). Pure Java
 * — no Android imports, host-testable (test/VoiceSessionTest.java).
 *
 * A deliberate voice-message recorder, not short dictation: tap to
 * start, explicit stop, elapsed time, pause/resume, playback,
 * discard / re-record / send. It NEVER ends on a speech pause —
 * only the owner (or an interruption the owner confirms) stops it.
 *
 * Delivery states are honest: saved → uploaded (Worker accepted the
 * bytes) → acknowledged (Anton confirmed) → processed. Transcription
 * is BLOCKED — there is no verified Muse audio-ingest route and no
 * supported backend transcription in this build — so the transcript
 * field stays empty and the UI says so plainly instead of faking
 * one. A short on-device dictation (SpeechRecognizer) remains
 * available as a separate "Dictate" path, labelled as on-device.
 *
 * The audio file is kept until verified acknowledgement (the
 * delete-on-ack contract): send alone never deletes it.
 */
public final class VoiceSession {
    private VoiceSession() {}

    /** Recorder states. */
    public static final int IDLE = 0;
    public static final int RECORDING = 1;
    public static final int PAUSED = 2;
    public static final int REVIEW = 3;      // stopped, awaiting send/discard
    public static final int SENDING = 4;
    public static final int QUEUED = 5;      // offline / Worker not configured
    public static final int SENT = 6;        // uploaded, awaiting Anton ack
    public static final int ACKED = 7;       // Anton confirmed — file may be deleted

    /** Delivery state labels (shown in the UI, never inflated). */
    public static String stateLabel(int state) {
        switch (state) {
            case IDLE: return "Not recording";
            case RECORDING: return "Recording";
            case PAUSED: return "Paused";
            case REVIEW: return "Review your recording";
            case SENDING: return "Sending…";
            case QUEUED: return "Queued — will send when sync lands";
            case SENT: return "Uploaded — waiting for Anton";
            case ACKED: return "Heard by Anton";
            default: return "";
        }
    }

    /** True when the recorder is actively capturing audio. */
    public static boolean isCapturing(int state) {
        return state == RECORDING;
    }

    /** True when the session may be paused (only while recording). */
    public static boolean canPause(int state) {
        return state == RECORDING;
    }

    /** True when the session may resume (only from paused). */
    public static boolean canResume(int state) {
        return state == PAUSED;
    }

    /** True when the session may be stopped (recording or paused). */
    public static boolean canStop(int state) {
        return state == RECORDING || state == PAUSED;
    }

    /** True when the session may be sent (review with a file). */
    public static boolean canSend(int state, boolean hasFile) {
        return state == REVIEW && hasFile;
    }

    /** True when the local file must be kept: any state before ACKED
     * that holds audio. Send alone never deletes it. */
    public static boolean mustKeepFile(int state) {
        return state == RECORDING || state == PAUSED || state == REVIEW
                || state == SENDING || state == QUEUED || state == SENT;
    }

    /** Elapsed recording time: accumulated seconds before the current
     * run + seconds since the current run started. Pauses do not
     * count (the pause interval is excluded). */
    public static long elapsedSeconds(long accumulatedSec,
                                      long runStartMillis, long nowMillis) {
        if (runStartMillis <= 0) return accumulatedSec;
        long runSec = (nowMillis - runStartMillis) / 1000L;
        if (runSec < 0) runSec = 0;
        return accumulatedSec + runSec;
    }

    /** "0:07", "1:05", "12:34", "1:02:03" for long recordings. */
    public static String formatElapsed(long totalSeconds) {
        if (totalSeconds < 0) totalSeconds = 0;
        long h = totalSeconds / 3600;
        long m = (totalSeconds % 3600) / 60;
        long s = totalSeconds % 60;
        if (h > 0) {
            return h + ":" + (m < 10 ? "0" + m : String.valueOf(m))
                    + ":" + (s < 10 ? "0" + s : String.valueOf(s));
        }
        return m + ":" + (s < 10 ? "0" + s : String.valueOf(s));
    }

    /** Maximum single recording: 10 minutes. Longer recordings are
     * stopped with a clear message (the Worker /voice endpoint caps
     * at 5 MB anyway — see the API doc). */
    public static final long MAX_RECORD_SECONDS = 10L * 60L;

    /** True when the recording has hit the length cap. */
    public static boolean hitCap(long elapsedSeconds) {
        return elapsedSeconds >= MAX_RECORD_SECONDS;
    }

    /** Honest transcription status for the UI. There is no backend
     * transcription in v0.8: the string is shown verbatim so the app
     * never implies a transcript exists. */
    public static final String TRANSCRIPTION_BLOCKED_NOTE =
            "No transcription yet — Anton will listen to the audio. "
            + "Transcription needs a verified backend route.";
}
