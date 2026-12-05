#!/bin/bash
# Full host test suite for Missions (v0.9). Compiles each pure-logic
# class + its test with the JDK 17 toolchain and runs them. All
# suites must pass; any failure exits non-zero.
# SheetSyncTest is parser-only here (a synthetic 2-row CSV) — the
# live-sheet variant needs the test sheet and its 5-row expectation.
set -e
cd "$(dirname "$0")"
export JAVA_HOME=$HOME/java/jdk17
export PATH=$JAVA_HOME/bin:$PATH
S=src/com/aman/reminders
OUT=/tmp/missions-tests
rm -rf "$OUT" && mkdir -p "$OUT"

run() {
    local name="$1"; shift
    echo "=== $name"
    javac -encoding UTF-8 -d "$OUT/$name" "$@"
    java -cp "$OUT/$name" "$name"
}

run DoingTest $S/Doing.java test/DoingTest.java
run OutboxTest $S/OutboxPolicy.java test/OutboxTest.java
run WorkerSyncTest $S/WorkerSync.java $S/OutboxPolicy.java $S/MissionEvent.java test/WorkerSyncTest.java
run MigrationTest $S/Mission.java $S/LegacyJson.java $S/Recurrence.java $S/SchedulingPolicy.java $S/DeadlineCheck.java test/MigrationTest.java
run PotentialTest $S/Potential.java $S/SheetSync.java $S/OutboxPolicy.java test/PotentialTest.java
run VoiceNotesTest $S/VoiceNotes.java test/VoiceNotesTest.java
run RecurrenceTest $S/Recurrence.java test/RecurrenceTest.java
run PostActionTest $S/PostAction.java $S/Recurrence.java test/PostActionTest.java
run BlockedReasonTest $S/BlockedReason.java $S/OutboxPolicy.java test/BlockedReasonTest.java
run FcmPayloadTest $S/FcmPayload.java test/FcmPayloadTest.java
run SchedulingPolicyTest $S/SchedulingPolicy.java test/SchedulingPolicyTest.java
run SnoozeSlotsTest $S/SnoozeSlots.java test/SnoozeSlotsTest.java
run RoutineEngineTest $S/RoutineEngine.java test/RoutineEngineTest.java
run SearchIndexTest $S/SearchIndex.java test/SearchIndexTest.java
run VoiceSessionTest $S/VoiceSession.java test/VoiceSessionTest.java
run ApiContractTest $S/ApiContract.java test/ApiContractTest.java
run DeadlineCheckTest $S/DeadlineCheck.java $S/Mission.java $S/SchedulingPolicy.java $S/Recurrence.java test/DeadlineCheckTest.java
run PendingQueueCodecTest $S/PendingQueueCodec.java test/PendingQueueCodecTest.java
run UnlockPopupPolicyTest $S/UnlockPopupPolicy.java test/UnlockPopupPolicyTest.java
run ExperimentsTest $S/Experiments.java test/ExperimentsTest.java
run AutoChangeLogTest $S/AutoChangeLog.java test/AutoChangeLogTest.java

# SheetSync parser check (synthetic CSV, 2 rows: one timed, one
# no-deadline). Columns are positional: mission_id, title,
# due_time (ISO-8601 with offset), status, list, notes.
cat > /tmp/sheet-sync-test.csv <<'EOF'
mission_id,title,due_time,status,list,notes
m-test-001,Buy milk,2026-11-30T09:00:00-08:00,active,home,2% only
m-test-004,Read book,,active,reading,
EOF
echo "=== SheetSyncTest"
javac -encoding UTF-8 -d "$OUT/SheetSyncTest" $S/SheetSync.java $S/Potential.java test/SheetSyncTest.java
java -cp "$OUT/SheetSyncTest" SheetSyncTest /tmp/sheet-sync-test.csv

# v0.9 launch-crash regression guard: the Firebase auto-init
# provider must stay out of the manifest (lazy manual init in
# FirebaseInit.java instead), the version must be 0.9/17, and
# both FCM entry points must call the lazy init.
echo "=== LaunchSafetyTest"
grep -q 'android:versionCode="17"' AndroidManifest.xml \
  || { echo "FAIL: versionCode is not 17"; exit 1; }
grep -q 'android:versionName="0.9"' AndroidManifest.xml \
  || { echo "FAIL: versionName is not 0.9"; exit 1; }
if grep -q 'android:name="com.google.firebase.provider.FirebaseInitProvider"' AndroidManifest.xml; then
  echo "FAIL: FirebaseInitProvider still declared in manifest"; exit 1
fi
grep -q 'FirebaseInit.ensureInitialized' $S/Fcm.java \
  || { echo "FAIL: Fcm does not lazily init Firebase"; exit 1; }
grep -q 'FirebaseInit.ensureInitialized' $S/FcmService.java \
  || { echo "FAIL: FcmService does not lazily init Firebase"; exit 1; }
grep -q 'new Thread' $S/Outbox.java \
  || { echo "FAIL: Outbox.flush does not run sync on a background thread"; exit 1; }
echo "LaunchSafetyTest PASS"

echo "ALL SUITES PASS"
