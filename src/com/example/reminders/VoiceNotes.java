package com.example.reminders;

/**
 * Pure helpers for voice notes (v0.6.1). No Android imports —
 * host-testable (see test/VoiceNotesTest.java).
 *
 * Contract (see README "Voice notes — store-and-forward +
 * delete-on-ack"): an audio recording is a file named after its
 * mission id under the app-private "voice" dir. The file is NEVER
 * deleted when the note is sent — only when Anton's acknowledgement
 * lands (Outbox.markAcknowledged + deleteAcknowledgedVoiceFiles,
 * wired in by the M4 sync). Playback keeps working until then.
 */
public final class VoiceNotes {
    private VoiceNotes() {}

    /** App-private subdir under getFilesDir() holding recordings. */
    public static final String VOICE_DIR = "voice";
    public static final String AUDIO_EXT = ".3gp";

    /** Outbox payload keys for a voice_note event. */
    public static final String PAYLOAD_AUDIO_FILE = "audio_file";
    public static final String PAYLOAD_TRANSCRIPT = "transcript";
    public static final String PAYLOAD_DURATION_SEC = "duration_sec";
    public static final String PAYLOAD_DELETE_ON_ACK = "delete_on_ack";
    public static final String PAYLOAD_SOURCE = "source";

    /** File name for a mission's recording: "<missionId>.3gp". */
    public static String audioFileName(long missionId) {
        return missionId + AUDIO_EXT;
    }

    /** "0:07", "0:45", "1:05", "12:34". Negative input -> "0:00". */
    public static String formatDuration(long totalSeconds) {
        if (totalSeconds < 0) totalSeconds = 0;
        long m = totalSeconds / 60;
        long s = totalSeconds % 60;
        return m + ":" + (s < 10 ? "0" + s : String.valueOf(s));
    }
}
