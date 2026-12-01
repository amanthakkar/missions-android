import com.example.reminders.VoiceSession;

/**
 * Host tests for the long-form voice recorder state machine (v0.8,
 * brief §5). Covers: state labels; pause/resume/stop transitions;
 * the file is kept until ACKED (send alone never deletes it);
 * elapsed time excludes pauses; the 10-minute cap; transcription
 * is honestly blocked (no fake transcript exists).
 * Usage: javac -d /tmp/voicetest <src>/VoiceSession.java
 *        VoiceSessionTest.java && java -cp /tmp/voicetest
 *        VoiceSessionTest
 */
public class VoiceSessionTest {
    private static int failures = 0;

    private static void check(String name, boolean cond) {
        System.out.println((cond ? "PASS" : "FAIL") + ": " + name);
        if (!cond) failures++;
    }

    public static void main(String[] args) {
        // 1. Transitions.
        check("can pause only while recording",
                VoiceSession.canPause(VoiceSession.RECORDING)
                        && !VoiceSession.canPause(VoiceSession.PAUSED)
                        && !VoiceSession.canPause(VoiceSession.IDLE));
        check("can resume only from paused",
                VoiceSession.canResume(VoiceSession.PAUSED)
                        && !VoiceSession.canResume(VoiceSession.RECORDING));
        check("can stop while recording or paused",
                VoiceSession.canStop(VoiceSession.RECORDING)
                        && VoiceSession.canStop(VoiceSession.PAUSED)
                        && !VoiceSession.canStop(VoiceSession.REVIEW));
        check("can send only from review with a file",
                VoiceSession.canSend(VoiceSession.REVIEW, true)
                        && !VoiceSession.canSend(VoiceSession.REVIEW, false)
                        && !VoiceSession.canSend(VoiceSession.RECORDING, true));

        // 2. Delete-on-ack: the file must be kept in every state
        // before ACKED — send alone never deletes it.
        check("keep while recording",
                VoiceSession.mustKeepFile(VoiceSession.RECORDING));
        check("keep while queued",
                VoiceSession.mustKeepFile(VoiceSession.QUEUED));
        check("keep after upload, before ack",
                VoiceSession.mustKeepFile(VoiceSession.SENT));
        check("may delete only after ack",
                !VoiceSession.mustKeepFile(VoiceSession.ACKED)
                        && !VoiceSession.mustKeepFile(VoiceSession.IDLE));

        // 3. Elapsed time excludes pauses.
        // 90s accumulated + a run started 30s ago = 120s.
        check("elapsed adds the current run",
                VoiceSession.elapsedSeconds(90, 100000, 130000) == 120);
        // Paused run (runStart 0) = accumulated only.
        check("paused run counts accumulated only",
                VoiceSession.elapsedSeconds(90, 0, 130000) == 90);
        check("format 0:07", "0:07".equals(VoiceSession.formatElapsed(7)));
        check("format 1:05", "1:05".equals(VoiceSession.formatElapsed(65)));
        check("format 1:02:03",
                "1:02:03".equals(VoiceSession.formatElapsed(3723)));

        // 4. The 10-minute cap.
        check("cap is 10 minutes",
                VoiceSession.MAX_RECORD_SECONDS == 600);
        check("599s under cap", !VoiceSession.hitCap(599));
        check("600s hits cap", VoiceSession.hitCap(600));

        // 5. Transcription is honestly blocked — the note says so
        // and no transcript field exists to fake.
        check("transcription note names the block",
                VoiceSession.TRANSCRIPTION_BLOCKED_NOTE != null
                        && VoiceSession.TRANSCRIPTION_BLOCKED_NOTE
                                .contains("No transcription yet"));

        // 6. State labels never inflate: SENT is "waiting for
        // Anton", not "heard".
        check("sent label is honest",
                VoiceSession.stateLabel(VoiceSession.SENT)
                        .contains("waiting for Anton"));
        check("acked label is honest",
                VoiceSession.stateLabel(VoiceSession.ACKED)
                        .contains("Heard by Anton"));

        System.out.println(failures == 0 ? "ALL PASS" : failures + " FAILURE(S)");
        if (failures > 0) System.exit(1);
    }
}
