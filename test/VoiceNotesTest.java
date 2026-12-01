import com.example.reminders.VoiceNotes;

/**
 * Host tests for the pure voice-note helpers (v0.6.1): duration
 * formatting and audio file naming. The Android-side voice flow
 * (recording sheet, playback, delete-on-ack) is verified by the
 * on-device checklist; this covers the formatting that must never
 * be wrong.
 * Usage: javac -d /tmp/voicetest <src>/VoiceNotes.java VoiceNotesTest.java
 *        && java -cp /tmp/voicetest VoiceNotesTest
 */
public class VoiceNotesTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        // 1. Duration formatting.
        check("0s -> 0:00",
                VoiceNotes.formatDuration(0).equals("0:00"));
        check("7s -> 0:07",
                VoiceNotes.formatDuration(7).equals("0:07"));
        check("45s -> 0:45",
                VoiceNotes.formatDuration(45).equals("0:45"));
        check("65s -> 1:05",
                VoiceNotes.formatDuration(65).equals("1:05"));
        check("600s -> 10:00",
                VoiceNotes.formatDuration(600).equals("10:00"));
        check("754s -> 12:34",
                VoiceNotes.formatDuration(754).equals("12:34"));
        check("negative -> 0:00",
                VoiceNotes.formatDuration(-5).equals("0:00"));

        // 2. Audio file naming: "<missionId>.3gp", stable per mission.
        check("mission 42 -> 42.3gp",
                VoiceNotes.audioFileName(42).equals("42.3gp"));
        check("mission 1 -> 1.3gp",
                VoiceNotes.audioFileName(1).equals("1.3gp"));
        check("same mission -> same file",
                VoiceNotes.audioFileName(42)
                        .equals(VoiceNotes.audioFileName(42)));

        // 3. Payload key names are stable (M4 sync + Anton's ack
        //    reference them by name — a rename here breaks the wire).
        check("audio_file key",
                VoiceNotes.PAYLOAD_AUDIO_FILE.equals("audio_file"));
        check("transcript key",
                VoiceNotes.PAYLOAD_TRANSCRIPT.equals("transcript"));
        check("duration_sec key",
                VoiceNotes.PAYLOAD_DURATION_SEC.equals("duration_sec"));
        check("delete_on_ack key",
                VoiceNotes.PAYLOAD_DELETE_ON_ACK.equals("delete_on_ack"));
        check("voice dir is 'voice'",
                VoiceNotes.VOICE_DIR.equals("voice"));

        if (failures > 0) {
            System.out.println(failures + " FAILURES");
            System.exit(1);
        }
        System.out.println("All VoiceNotes checks passed");
    }
}
