# Anton-side Missions loop (v0.8.1)

The half of the sync loop that runs on Anton's side (this VM). The
app is the other half. Together they close the loop the v0.8 brief
§6 specified: app events flow to Anton, Anton's missions flow back
to the phone, and nothing is delivered through the sheet any more
(the sheet is a mirror only — its link-share is revoked and the
app's CSV path is permanently disabled once the Worker is live).

## Files

- `poll.py` — the poller. `GET /sync?since=<cursor>` with the
  device token, processes only new events, acks only what it
  actually processed (`POST /acks`, Anton token). Runs every 15
  minutes from cron (`missions-anton-loop-poll`).
- `publish.py` — Anton → app. Publishes missions / potentials /
  cancellations to `POST /events` (device token, actor `anton`)
  with full payloads, so the app imports them with real titles.
  Idempotent: event ids are deterministic UUIDv5s of the ref.
- `voice/` — archived voice-note audio (`.3gp`) + transcripts.
  Local copies are KEPT after acking (the Worker bytes are purged,
  the app deletes its file on ack) so a transcript can be redone
  with a better model later.

## State (NOT in this repo)

- `~/.missions-sync/anton-loop-state.json` — seq cursor, processed
  event ids, potential dismissals/parks, snooze counts, blockers,
  blocked voice notes.
- `~/.missions-sync/anton-loop-runs.log` — one line per run.
- `~/.missions-sync/anton-loop-attention.json` — blockers + 4+-snooze
  missions with no blocker answer, for the parent to surface to User.
- `~/.missions-sync/{worker-url,device-token,anton-token}` (0600) —
  the only credentials. Nothing secret lives in this directory or
  the repo. The Worker URL defaults to a placeholder that fails
  loudly when the file is absent.

## What the poller does with each event type

- `voice_note` / `voice_uploaded` — download the bytes
  (`GET /voice/:id`), transcribe locally (faster-whisper tiny,
  `~/.missions-sync/venv-transcribe`, model
  `~/workspace/models/whisper-tiny`), propose the result as a
  Potential (`publish.py potential`, source `anton-voice`), then
  ack + purge the Worker bytes. If the bytes are not on the Worker
  yet (404) it waits for the next run; if transcription fails it
  records the voice note as blocked and does NOT ack (the app keeps
  its file). Never fakes a transcript.
- `potential_deleted` — record the dismissal (reason already-done /
  not-doing) in state + mirror the Status to the sheet's Potential
  tab, so a dismissed sourceRef is never re-proposed.
- `potential_parked` / `potential_converted` / `potential_restored`
  — record in state, log.
- `done` / `mission_completed`, `snoozed` / `mission_snoozed`,
  `deferred`, `reopened` — log (mission titles are not in the Worker
  log for app-created missions; only the numeric id is known).
  A snooze count of 4+ with no `blocker_reported` for that mission
  is flagged in the attention file.
- `blocker_reported` — log the reason + free text, flag it in the
  attention file. The poller never messages User directly.
- `created` with actor `sheet-edit` and a null payload — an import
  echo. The poller cancels that mission id from the Worker's read
  model so a later pull cannot import it as a blank mission. (The
  v0.8.1 Worker replay guard + app fix stop echoes at the source;
  this is belt-and-braces for echoes already in the log.)
- `fired` / `displayed` / `context_updated` / `doing_*` /
  `monitor_updated` / `anton_processed` — counted, not logged.
- Events with actor `anton` (own publishes) are skipped, never acked.

## Verified live Dec 1, 2026

- App → Anton: first run processed seq 1–50 (49 app events), acked
  49; `/sync` confirms 49 acks. 5 Potential dismissals recorded +
  mirrored to the sheet; mission 10 flagged at 6 snoozes, no
  blocker. The 4 empty-title echo rows (local missions 12–15) were
  cancelled out of the active read model.
- Anton → app: `m-united-001` published (mission 1000049, event
  `0a26fbb8-…`); `GET /missions` shows it with title, due
  Dec 2 9:00 AM PT, list travel. The app imports it on next open
  (`runSync` on open) and schedules the 9 AM alarm. On-phone import
  still needs User's next app open to confirm.
- FCM: `/fcm-tokens` still `[]`. No code defect found (Firebase
  config is in the shipped APK resources, `/fcm-token` URL correct,
  `registerToken` runs on app start). Most likely the app has not
  been opened since the Worker URL was configured — all recent
  activity came through alarms/notifications. Needs an app open +
  a Diagnostics check.

## Transcription

Local faster-whisper (tiny) — `pip install faster-whisper` into
`~/.missions-sync/venv-transcribe`, model
`Systran/faster-whisper-tiny` at `~/workspace/models/whisper-tiny`.
Tiny was chosen because the VM had ~600 MB free (small needs ~1 GB);
swap `MODEL_DIR` in `poll.py` to `whisper-small` when memory allows.
Verified Dec 1 on the app's exact format (.3gp / AMR-NB 8 kHz
mono): a real AMR-NB speech sample transcribed to coherent English,
and a known-words TTS sample came back with the key facts intact
($483 refund, tomorrow 9 AM). Tiny garbles names, so transcripts
are kept verbatim in the Potential details for correction.

## Running it by hand

```sh
python3 anton-loop/poll.py --once --dry-run   # fetch + print, change nothing
python3 anton-loop/poll.py --once             # real pass
python3 anton-loop/publish.py mission --ref m-foo --mission-id 1000100 \
    --title "Do the thing" --due-ms 1796230800000 --list home \
    --notes "context" --dry-run
```

Transport notes: the Worker sits behind Cloudflare, which rejects
Python-urllib's default User-Agent (error 1010) and once cut a
chunked response mid-read (IncompleteRead). Both scripts use curl
with a browser User-Agent and 3 attempts with backoff.
