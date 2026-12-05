# Missions — changelog

## v0.9 (versionCode 17) — Dec 4, 2026

Refine pass: routine popup recovery, unlock popup recovery,
Durable Object sequence allocator, Experiments panel. No new
permissions. The Anton-side loop (`anton-loop/`) is unchanged.

- **Nightly-pass popup fix (live).** When `RoutineReceiver.showRoutine`
  cannot show the half-screen popup (locked phone or no overlay
  grant), the routine now enqueues in the same `PendingQueue` FIFO
  as regular missions (`enqueueRoutine`, deduped by routine id, one
  queued routine per kind) and reopens on app-open via the same
  `onResume` → `reopenPendingPopup` → `AlarmReceiver.launchHeadPopup`
  path. The queue entry is removed when the routine popup finishes,
  is dismissed ("Not now"), or the activity is destroyed. The
  ActivityLog line is now written AFTER the show decision, so it
  only claims "popup shown" when one actually showed (fallback
  logs "queued, notification posted"). Routines shown directly are
  never enqueued. A routine popup shown directly is still a
  foreground launch; the unlock path still needs the overlay grant
  (the phone's setting, not something to bypass).
- **Popup-after-unlock verification for regular missions (live,
  fixed).** User's Dec 4 report — missions arrive as notifications
  only, no popup even after unlocking — traced to two gaps: (1)
  `AlarmReceiver.launchHeadPopup` had no locked guard and no
  routine handling; (2) nothing listened for the unlock event
  itself. Fixed: `launchHeadPopup` now returns boolean, refuses
  when locked, and handles routine entries (drops done/missing
  routines, launches `OverlayActivity` with `EXTRA_ROUTINE_ID`);
  new manifest-registered `UnlockReceiver` fires on
  `ACTION_USER_PRESENT` (on Android's implicit-broadcast exception
  list, so it fires on API 26+), returns early when locked, queue
  empty, or overlay not granted, respects DND for mission heads,
  and otherwise calls `launchHeadPopup`. `MainActivity.reopenPendingPopup`
  now delegates to the same `launchHeadPopup`. No new popup
  mechanism was invented. DND: unlock-triggered launch respects
  DND for flexible mission heads; app-open reopen ignores DND
  (user-initiated). Routines have no DND rule.
- **KV sequence race → Durable Object migration (live, verified).**
  `SequenceAllocator` DO in `worker.js` (same module, no new file),
  binding `SEQ_ALLOCATOR` + migration tag `v0.9-do` in
  `wrangler.toml` (free-plan note: the deploy API rejects
  `new_classes` with error 10097 — the migration uses
  `new_sqlite_classes`, same class, same tag). Increments run
  inside `state.storage.transaction()` — the audit sketch's plain
  get→put inside a DO handler can still interleave at an await
  point, so the transaction is what makes this a fix rather than
  a narrowing. `nextSeq()` routes through the DO stub
  (`idFromName('missions-sync-seq')`), then best-effort writes
  the seq back to KV `seq`; on DO error or a missing binding it
  falls back to the old KV get→put. One-off seed via
  `POST /seq-seed` (Anton-authed; the DO seed handler sets the
  counter only when empty, never overwrites; re-seed is safe).
  `persistEvent`'s KV event writes and the v0.8 fallback scan are
  unchanged. Live verification Dec 4: seeded KV seq 122 → DO
  seeded at 122; 20 concurrent POST /events returned 20 distinct
  sequential seqs 124–143 (probe event took 123), 0 duplicates,
  `gaps: []`; GET /sync shows all 21 with **zero recovered
  entries in the walked window (seq > 122)**. The 123 `recovered`
  entries in that response are all pre-migration orphans
  (seq ≤ 122, from the old KV race era) — expected: the fallback
  scan returns events at/below `since` by design, and the order
  walk only covers seqs above `since`. `/health` now reports
  `0.9`. Local node harness (stub env, in-memory KV + fake DO
  binding wrapping the real `SequenceAllocator`) also passes:
  seed idempotent, 20/20 distinct sequential seqs, `recovered:
  []`, no junk mission, KV fallback allocates correctly.
- **Experiments panel (live).** New panel in the Profile tab
  (after Routines & Scheduling): EXPERIMENTS — four reversible
  toggles, every default = current behaviour, core reliability
  (alarms, queue, sync, deadline sweep) never gated:
  `popup_vibrate` (default ON), `snooze_show_more` (default OFF),
  `home_picks` (default ON — hides the "What should I do now?"
  lanes), `success_animation` (default ON — GTA "Mission Passed"
  overlay; off closes straight after Done / Doing Yes).
  AUTOMATION RULES — the rules in force, visible: blocker
  question at N snoozes (current `Prefs.blockerThreshold`,
  changeable in Routines & Scheduling above); snoozing never
  fails a mission (FAILED is deadline-miss only); automatic
  moves never past a hard deadline (1 h buffer), max 3 auto-moves
  then a human call; "when I get home" reviews after 24 h.
  RECENT AUTOMATIC CHANGES — every automatic change the app
  makes, with its reason and an Undo button. The one automatic
  change today is "when I get home" (`onSnoozedUntilHome`):
  recorded with the previous reminder time and reason
  `waiting-arrival`; Undo restores the previous time + flexible
  mode, clears the home context, re-schedules the alarm, marks
  the entry undone, and logs to ActivityLog. User-chosen snoozes
  are never logged here.
- **Tests.** Host suite: 23 suites, 431 checks, all pass
  (19 existing + 4 new: `PendingQueueCodecTest` 17,
  `UnlockPopupPolicyTest` 6, `ExperimentsTest` 25,
  `AutoChangeLogTest` 22). `LaunchSafetyTest` updated to 17/0.9.
  APK verified: `dist/missions-v0.9.apk`, aapt2 reads
  versionCode 17 / versionName 0.9, sha256
  `5ea6fa63070ee5b8021759c670943e58c7f0afbf184d9d47c278b060e0b7472e`.
- **Still needs User.** Install the v0.9 APK (the v0.8.2 install
  was never confirmed — the phone was last verified on v0.7.1)
  and confirm the "Draw over other apps" (overlay) grant: without
  it, popups can only appear while the app is open, never on
  unlock or from the background.
- **Known limitations.** (1) `OverlayActivity` is `singleTop`
  and `loadFromIntent` returns false for routine intents, so a
  second routine intent arriving while a routine popup is open
  finishes the activity and that routine is lost from view (it
  stays in the DB as fired) — pre-existing v0.8 edge, out of
  this pass's scope. (2) The 21 live DO-verification events
  (`probe-1`, `seq-test-0..19-v09-do-verify`, seqs 123–143) stay
  in the KV event log; they are actor `anton`, type `seq-test`,
  mission_id 0 — the poll loop acks them silently and the app
  ignores the unknown type, so nothing user-visible. (3) A
  one-off Python-urllib POST /events during live verification
  got a transient HTTP 403 from the edge while the identical
  curl request succeeded seconds later (nothing was stored by
  the failed calls — the probe took seq 123); cause not fully
  established, likely a UA-based edge challenge; not a Worker
  defect.
- **Still open (unchanged).** Producer tokens (deliberately
  unset), full Galaxy Watch companion, Doing-interval
  configurability, AI window times, Tesla arrival signal.

## v0.8.2 (versionCode 16) — Dec 2, 2026

Re-release of v0.8.1 with no code changes — version bump only, so
the file installs cleanly as a new download (the v0.8.1 file had
already been downloaded twice on the phone and the file manager
kept refusing to open it as an installer).

## v0.8.1 (versionCode 15) — Dec 1, 2026

Anton-side loop + the import-echo fix. No new user-facing features;
this is the release that makes the Worker the real sync plane.

- **Import echo fixed (app + Worker).** Every mission the app imported
  (sheet CSV or Worker pull) used to record a null-payload `created`
  outbox event (actor `sheet-edit`); the Worker replayed those into
  empty-title rows in GET /missions, which the next pull imported as
  blank missions — one more per open. Fixed at both ends: the app now
  saves imports with no outbox event (an import is not a new fact),
  `pullMissions` skips blank-title rows, and the Worker's replay
  ignores title-less creates for missions it does not already know.
  The four empty rows (local missions 12–15) that were already in the
  live log are gone from the read model; the phone's real missions
  are untouched.
- **Anton-side loop live.** `anton-loop/poll.py` polls GET /sync every
  15 min (device token), acks only events it actually processed,
  records Potential dismissals (never re-proposes a dismissed
  sourceRef) and mirrors them to the sheet, flags 4+-snooze missions
  with no blocker answer, and handles voice notes end-to-end:
  download → local faster-whisper (tiny) transcription → propose as
  Potential → ack → purge Worker bytes (audio archived locally).
  `anton-loop/publish.py` publishes missions/potentials to the Worker
  via POST /events (device token, actor `anton`) with full payloads,
  so the app imports them with real titles. Verified live both ways:
  49 app events acked; m-united-001 published and visible in
  GET /missions with title + due Dec 2 9:00 AM PT.
- **FCM diagnosis.** `/fcm-tokens` is still empty. No code defect
  found: the Firebase config is in the shipped APK resources, the
  `/fcm-token` URL is correct, and `registerToken` runs on app start.
  Most likely the app simply has not been opened (MainActivity
  onCreate) since the Worker URL was configured — all recent activity
  came through alarms/notifications, which never run that path.
  Needs: open the app once and check Diagnostics; if it still shows
  no token, the failure is in the on-device Firebase token fetch.
- Transcription route established: faster-whisper (tiny) in
  `~/.missions-sync/venv-transcribe`, model
  `~/workspace/models/whisper-tiny`. Verified on the app's exact
  format (.3gp / AMR-NB 8 kHz mono) — a real AMR-NB speech sample
  transcribed to coherent English, and a known-words TTS sample came
  back with the key facts intact. Tiny garbles names; transcripts are
  kept verbatim for correction and audio is archived for re-transcribe
  with a bigger model later.
- Worker `/health` now reports `0.8.1`.

## v0.8 (versionCode 14) — Dec 1, 2026

One ambitious pass per the v0.8 master brief (§1–§6, §9–§10).
Each item is marked **live** (implemented in the app and, for pure
logic, host-tested), **UI-only** (surface exists, backend missing),
or **blocked** (cannot work yet, with the reason). Nothing is
claimed live when only UI exists.

### Timing model — live
- Four separate fields, DB v3→v4 (non-destructive, idempotent):
  `hard_deadline`, `first_reminder`, `next_reminder`,
  `window_start`, `window_end`, plus `schedule_mode`,
  `estimated_minutes`, `effort`, `contexts`, `last_done`,
  `auto_defers`, `revision`, `doing_paused`.
- Legacy `due` mirrors `next_reminder` on every save; pre-v0.8 rows
  load with due → next/first reminder and **no hard deadline
  invented** (a deadline is only ever set explicitly).
- **FAILED rule change (brief supersedes v0.7): snoozing NEVER
  fails a mission.** FAILED is deadline-miss only — a sweep on app
  open / alarm fire marks it with reason `deadline_missed`.
  Recurring occurrence miss → `occurrence_missed`, series advances,
  3 in a row → neglected → blocked prompt.
- Deadline-crossing snooze warns and needs a second tap; the
  crossing is recorded (`deadline_crossed` flag on the event).
- Sheet `due_time` flows to next/first reminder; hard deadline
  stays unset.

### Snooze — live
- Concrete slots (4 PM, 6 PM, tomorrow 8 AM, 11 AM, custom clock)
  plus relative durations; every row shows the resulting date/time
  AND the deadline implication. Preferred slots are configurable
  in Profile. §9 one-taps: Next free slot (policy), When I get
  home (waiting state + 24h fallback), At work→noon (only when
  mode=work).

### Blocker flow — live
- The blocker question moved to the **fourth** snooze (configurable,
  default 4; brief supersedes v0.7's 2nd-snooze trigger). Free-text
  reason (500-char cap), voice-note flag, smaller-step request —
  recorded as a `blocked` outbox event. The app never fabricates a
  smaller step.

### Mission Control homepage — live
- Home is now the default tab (Home / Lists / Radar / Potential /
  Profile). Next immediate mission + active Doing session as large
  cards, later commitments as smaller rows, compact counts: Anton
  attention (blocked + pending outbox), Watching, Potential.
  "On-device picks" lanes (Quick wins / Low effort / Deep focus /
  30 min) are labelled honestly — no backend ranking exists.

### Radar — live
- 7-day agenda replacing the Calendar tab. Hard deadlines red,
  reminder times blue; overload flagged at 4+ items/day; tap a row
  to inspect/reschedule (opens the mission preview).

### Potential parking — live
- "Remind me later" (+7d) / "Park until Monday" (next Mon 9 AM)
  alongside Already done / Not doing / Convert. Parked items show
  "Parked until…" + "Bring back now" and resurface for triage on
  open — never as mandatory popups.

### Local search — live
- Substring search over mission titles/notes, Potential, and
  history (title matches outrank body matches, tokens ANDed). No
  semantic search is claimed.

### Long-form voice recorder — live in app; upload leg blocked on deploy
- Tap to start, explicit stop, elapsed timer, pause/resume
  (MediaRecorder, API 24+), playback, discard/re-record/send.
  Never ends on speech pauses. Bytes upload to `POST /voice` with
  the outbox eventId as idempotency key; **the local file is kept
  until Anton's ack** (`VoiceSession.mustKeepFile()`) and is never
  deleted on send. Short dictation kept as "Dictate" (on-device
  speech recognition, labelled as such).
- **Transcription: BLOCKED.** There is no verified Muse
  audio-ingest route, so the app ships the truthful queued/upload
  fallback and never fakes a transcript. Next step: verify a real
  transcription route (Muse audio ingest or a backend service)
  before claiming any transcript feature.

### Arrival + nightly routines — live in app; not verified on device
- Arrival: real Play Services geofence (150 m, ENTER/EXIT),
  10–15 min delay after arrival (default 12, configurable),
  dwell check + 4h cooldown, one routine per genuine arrival,
  trigger history in Profile, manual "I'm home" fallback when
  location is denied. Reboot re-arms the geofence + nightly alarm.
- Nightly 9 PM: one popup/day (deduped by calendar day), editable
  reusable checklist (default: water bottles, dishwasher, sofa,
  toilet, clothes, washing machine, balcony, trash), per-item
  done/skip/not-needed, history preserved in Profile.
- **Tesla arrival is an optional backend signal only — not
  implemented.** Next step: a backend producer emitting
  `context_updated` when Scarlet arrives home.
- On-device verification (geofence firing, 9 PM popup, dedup)
  still pending — see the on-device checklist below.

### Watching/Waiting — live in app; content blocked on deploy
- Home shows monitors with expected outcome, next check, external
  deadline, last verified status. Monitors arrive ONLY from the
  Worker (`GET /monitors`, Anton-published) — never invented
  locally. Empty state is "No monitors confirmed".
- **Blocked:** the Worker v0.8 `/monitors` endpoint is
  code-complete but not deployed (see below), so no monitor can
  reach the app yet.

### Scheduling policy engine (§9–§10) — live
- Pure deterministic `SchedulingPolicy` (fixed / flexible /
  context-triggered). Automatic deferral only within bounds, never
  past the deadline (clamped to deadline − 1h buffer), never
  counted as a user snooze/failure; every auto-move records reason
  + previous time for undo. Wrong-context (e.g. home-only mission
  while at work) moves to the next eligible preferred slot;
  deadline-soon keeps + warns; max auto-defers (3) surfaces for a
  human call. Context-triggered missions wait with a 24h fallback.
- Wired into the snooze sheet ("Next free slot", "When I get
  home") and Home's on-device picks. Location-aware rescheduling
  explanation + undo are in the event payload/history.

### Widgets + tile + Watch — live in app; not verified on device
- Next-mission widget, mic-shortcut widget, Quick Settings tile
  (all open the app or long-form recording). **Not verified on a
  device yet** — add/remove the widgets and tap through on the
  phone.
- Galaxy Watch: **full Wear companion BLOCKED/unverified — not
  claimed.** What ships is actionable mirrored notifications
  (Done / Snooze 1h actions on notifications via
  `NotificationActionReceiver`). Next step: decide whether a Wear
  companion is worth building, or keep mirrored notifications.

### Universal API (§6) — Worker code-complete, NOT deployed
- Event interface documented in `docs/API.md`: `schema_version`
  1, 13 event types, `source`/`source_ref`/`occurrence_id`/
  `revision`/timestamps, idempotency by `event_id` (UUID,
  `duplicate: true` on re-POST), server-ordered `seq`.
- `POST /api/v1/events`: `X-Producer-Token`, capability-scoped
  (propose/create/monitor/context), 60 req/min per token (429 +
  `retry_after_sec`). External suggestions default to Potential.
- `POST /voice`, `GET/DELETE /voice/:event_id`,
  `GET/POST/DELETE /monitors` implemented in `worker/worker.js`
  (1003 lines, `node --check` clean; mock-harness 60/60).
- **Blocked on deploy:** the live Worker is still v0.7
  (`/health` 0.7). Deploy with `wrangler deploy` from `worker/`,
  then set the `PRODUCER_TOKENS` secret — until it is set,
  `/api/v1/events` 401s every producer.
- **Known inconsistency:** the Worker's `TYPE_CAPABILITIES`
  accepts `context` or `create` for lifecycle events, while the
  app-side `ApiContract.capabilityFor()` treats lifecycle types as
  app/Anton-only. Reconcile before granting `create`/`context` to
  a producer you would not trust with lifecycle reports.

### KV sequence safety — mitigation live; race NOT fixed
- **Audit verdict (`docs/KV-SEQUENCE-AUDIT.md`): KV sequence
  allocation is NOT safe under concurrency.** `nextSeq()` is
  get→parse→+1→put with no atomic primitive; two concurrent
  writers can share a `seq` and the later `order:<seq>` write
  hides the earlier event from an order-only replay.
- Mitigation implemented: `/sync` and replay also scan `event:`
  keys and surface anything missed (`recovered[]`/`gaps[]` in
  `/sync`); ties sort by `(seq, event_id)`. No event is ever
  invisible anymore, but two events can still share a `seq`.
  The app must dedupe `/sync` events by `event_id` (it does).
- **Proper fix proposed, not built:** a Durable Object
  single-writer (sketch in the audit doc). Do not claim the race
  is fixed.

### Visual/haptic identity — live (partial)
- `UiKit` dark-palette helpers; new v0.8 views use them.
  **Legacy views still use the light constants** — theme
  unification is partial, not complete. Bottom half-screen popup,
  Done/Doing/Snooze/Edit, 5-min Doing loop with elapsed timer +
  finish early / extend +5 min / pause (resumable, never a
  snooze/failure) / blocked, GTA Passed/Failed identity,
  lock-screen privacy all preserved. DND respected (flexible
  popups become notifications; hard deadlines still pop up).
  Short sound/vibration patterns preserved.

### Weekly review (§2) — UI-only
- The in-app handoff prompt exists (Saturday 10 AM). **The
  recurring job itself is BLOCKED from this build** — it needs a
  cron, which this session cannot create. Next step: User asks
  for it in main chat.

### Not regressed
- Lazy Firebase init: NO `FirebaseInitProvider` at process start;
  `LaunchSafetyTest` passes (versionCode 14 / versionName 0.8).
- No network on the UI thread (`Outbox.flush` on a background
  thread). DB migration v3→v4 non-destructive; existing missions
  preserved. No secrets in the repo or bundle.

## Tests (v0.8)
- Full host suite `run-tests.sh`: **19 suites, 363 checks, all
  pass** (was 222 checks in v0.7.1). New: SchedulingPolicyTest,
  SnoozeSlotsTest, RoutineEngineTest, SearchIndexTest,
  VoiceSessionTest, ApiContractTest, DeadlineCheckTest, plus a v0.8
  timing-migration section in MigrationTest; PostActionTest updated
  (blocker at 4th snooze, not 2nd); LaunchSafetyTest updated to
  14/0.8.
- Regression checks per brief §7 covered by the host suite where
  they are pure logic (deadline-vs-snooze, recurring dedup, parked
  Potential resurfacing, arrival/night dedup, voice retained until
  ack, no network on UI thread). The rest need a device: fresh
  install + upgrade from v0.7.1, offline cold launch, local alarm +
  popup, Doing loop, stale FCM cannot reopen completion — see the
  on-device checklist.

## On-device checklist (User)
1. Install `dist/missions-v0.8.apk` over v0.7.1 (same signer —
   no uninstall needed). Confirm it opens, existing missions
   intact (DB v4 migration), Home tab is the default.
2. **First sync: open the main list, wait ~10s, open Diagnostics
   — confirm it says "Worker live".** (v0.7.1 moved sync off the
   UI thread; this is the first verification that the queued
   events actually land.) Only after "Worker live" is confirmed:
   revoke the Missions sheet's anyone-with-link access.
3. Home: next mission + Doing session as large cards; counts
   (Anton attention / Watching / Potential) sensible; search box
   finds a mission by title and by a word in its notes.
4. Radar: 7-day agenda, a hard deadline shows red, a reminder
   blue; tap a row → preview opens; reschedule from the preview.
5. Snooze a mission: concrete slots shown with resulting times;
   snooze past a hard deadline → warning + second tap required;
   snooze 4 times → blocked prompt appears (free-text + voice
   options); mission never shows FAILED from snoozing.
6. Potential: park one ("Remind me later"), reopen the app → it
   resurfaces in Potential (never as a popup); "Park until Monday"
   shows "Parked until…".
7. Voice: record a long note (talk, pause 10s, keep going — it
   must not stop), pause/resume, play back, send. The file must
   stay on the phone until Anton acks it. (No transcript is
   expected — transcription is blocked, see above.)
8. Routines: grant location (or use "I'm home"); arrive home →
   routine fires ~12 min after arrival, once; check trigger
   history in Profile. Tonight 9 PM → one checklist popup; mark
   items done/skip/not-needed; history shows in Profile.
9. Widgets + tile: add both widgets; tap mic widget → long-form
   recording opens; tap the Quick Settings tile → same.
   Notifications: Done/Snooze actions work from the shade.
10. DND on: a flexible mission shows a notification, not a
    popup; a hard-deadline mission still pops up.
11. Offline cold launch: airplane mode → app opens, no crash,
    missions load, actions queue in the outbox.

## v0.7.1 (versionCode 13) — Dec 1, 2026
- Fix launch crash (lazy Firebase init, background sync). User-
  confirmed Dec 1, 2026: the app opens.

## v0.7 (versionCode 12) — Nov 30, 2026
- Firebase Messaging, DB v2→v3 (recurrence), FCM token
  registration, popup after-action rework. Crashed on launch
  (fixed in v0.7.1).
