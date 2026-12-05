# Missions — native Android reminders app (v0.9)

Package `com.example.reminders`, label "Missions". Plain Java, zero third-party
libraries. Built with the manual headless pipeline (javac → d8 → aapt2 →
zipalign → apksigner), no Gradle, no Maven downloads — the same pattern as
the PhotosBridge builds of Oct 18, 2026.

## What v0.8 adds — timing model, Mission Control, routines, universal API

One ambitious pass per the v0.8 master brief. Full per-item
live / UI-only / blocked status in `CHANGELOG.md`; the API contract
in `docs/API.md`; the KV sequence audit in
`docs/KV-SEQUENCE-AUDIT.md`.

- **Timing model** (DB v4): separate hard deadline / first reminder /
  next reminder / opportunity window + schedule mode, effort,
  contexts. Snoozing never moves the hard deadline and never fails
  a mission — FAILED is deadline-miss only.
- **Snooze**: concrete slots (4 PM, 6 PM, tomorrow 8 AM, 11 AM,
  custom) + relative durations + configurable preferred slots;
  deadline-crossing snooze warns and needs a second tap.
- **Blocker flow**: prompt at the 4th snooze (configurable), with
  free-text / voice reason, recorded as a `blocked` event.
- **Mission Control homepage**: Home is the default tab — next
  mission + active Doing session as large cards, later commitments
  as rows, counts for Anton attention / Watching / Potential.
- **Radar**: 7-day agenda; hard deadlines red, reminders blue;
  overload flagged at 4+/day; tap to inspect/reschedule.
- **Potential parking**: "Remind me later" / "Park until Monday";
  parked items resurface for triage, never as popups.
- **Local search** over titles, notes, history, Potential.
- **Long-form voice**: tap to start, explicit stop, elapsed timer,
  pause/resume, playback, send; bytes via outbox, kept until
  Anton's ack. **Transcription is blocked** (no verified Muse
  audio-ingest route) — the app never fakes a transcript.
- **Arrival routine**: Play Services geofence (150 m), 10–15 min
  delay after arrival, dwell + cooldown, history in Profile.
  **Nightly 9 PM routine**: one popup/day, editable checklist
  (water bottles, dishwasher, sofa, toilet, clothes, washing
  machine, balcony, trash), per-item outcomes, history preserved.
- **Watching/Waiting**: monitors only from the Worker
  (`GET /monitors`); empty state "No monitors confirmed".
- **Scheduling policy engine** (§9–§10): deterministic fixed /
  flexible / context modes; auto-deferral never past a deadline,
  never a user snooze/failure; reason + undo recorded.
- **Widgets**: next-mission + mic-shortcut widgets, Quick Settings
  tile. **Watch: mirrored notifications only** (Done/Snooze
  actions); a full Wear companion is blocked/unverified.
- **Universal API** (§6): `POST /api/v1/events` (capability-scoped
  producer tokens, 60 req/min, idempotent by `event_id`),
  `POST /voice`, `/monitors` — implemented in `worker/`,
  mock-verified 60/60, **not yet deployed** (live Worker is v0.7;
  set `PRODUCER_TOKENS` after deploying).
- **KV sequence audit: NOT safe under concurrency** — `nextSeq()`
  has no atomic primitive. Mitigation (recovered/gaps scan) is in;
  the Durable Object single-writer fix is proposed, not built.

## What v0.5 M4 adds (over v0.6.1) — authenticated sync + Potential tab

- **Potential tab in the app** (4th bottom tab, `Potential`, INBOX glyph,
  pending-count badge in the label): lists all pending potentials —
  title + due info + source + what Anton knows (details). Default sort
  is the triage sort (due date ascending, dated first, then oldest
  first — the stale ones surface first). Filter by list (chips), search
  by title. Dismissed items viewable under "Show dismissed" and
  restorable (`potential_restored`). Potentials never fire, never pop,
  never count as overdue/failed, and have no alarms.
  - **Tap a potential → convert**: opens the composer pre-filled
    (title, list, due shown as a line, details as the note); creating
    the mission marks the potential converted and records a
    `potential_converted` event with the new missionId in the payload.
    Completing that mission later closes the linked tracked item
    Anton-side via the event.
  - **Delete via buttons AND swipe** (Q12): two explicit buttons,
    "✅ Already done" and "❌ Not doing this", plus swipe right =
    Already done, swipe left = Not doing this (reuses `SwipeRowLayout`;
    the emoji + label are visible during a partial swipe). Each writes
    its outbox event (`potential_deleted`, reason `already-done` /
    `not-doing`). Deletion never deletes the underlying fact — it only
    stops surfacing it; the row stays restorable. On already-done Anton
    closes the linked tracked item; on not-doing he suppresses it.
    Failure path: an event that permanently fails to sync restores the
    item to the inbox with a "couldn't sync" note (surfaced in
    Diagnostics as a failed event, never silently dropped).
  - **Manual potentials**: "Add potential" on the tab (source `user`).
  - **Q13–Q15 defaults applied (still unanswered by User):** Q13
    recurrence defaults (min interval 1 hour; default none on converted
    potentials; end conditions offered) do NOT need implementing now —
    the recurrence engine is v0.6, and nothing in M4 blocks them. Q14
    Anton auto-proposes + User manual, never re-propose dismissed. Q15
    Status column Pending/Done/Not doing in the sheet; deleting a row
    counts as "not doing".
  - **R13/R14 mitigations:** bounded sources (132 open-items rows
    first), dedup by `sourceRef` (enforced in code AND by a UNIQUE
    constraint in SQLite), dismissed never re-proposed, two explicit
    outcomes with reason codes, memory never deleted.
- **Local store**: new `potentials` SQLite table (schema v2:
  `MissionDbHelper` DB_VERSION 1→2, `onUpgrade` creates the table for
  existing installs; fresh installs get it in `onCreate`). Fields:
  potential_id, title, details, list, due, source, source_ref
  (UNIQUE), state (pending/converted/dismissed-done/
  dismissed-not-doing), revision, created_at. `PotentialStore.seed()`
  inserts only when the sourceRef is unknown in ANY state — re-seeding
  never re-creates a dismissed potential.
- **Cloudflare Worker relay** (`worker/`: `worker.js`, `sheets.js`,
  `wrangler.toml`, `README.md`): plain JavaScript, no build step,
  Workers runtime APIs only. Per-device revocable tokens (the app
  generates a UUID device token on first M4 run, stores it in
  SharedPreferences, shows it in Diagnostics for one-time
  allow-listing; the Worker checks it against an `APP_TOKENS` secret
  list; revocation = remove from the list). `POST /events` (dedupe by
  `event_id`, server-assigned seq, durable KV store), `GET /sync?since=`
  (new events + acks), `GET /missions` and `GET /potentials` (derived
  read-models replayed from events), `POST /acks` (Anton token),
  `POST /regenerate-sheet` (Sheets seam). **Sheets seam** (`sheets.js`):
  regenerates the Missions/Potential tabs from events via the Sheets
  API with a service-account JWT (WebCrypto RS256, no external deps),
  activated only when a `GOOGLE_SERVICE_ACCOUNT_JSON` secret exists;
  until then it returns `{skipped:true}` and the Sheet mirror stays
  with Anton (connector) while the Worker is the live sync plane. **NO
  secrets in the APK and NO Google credentials in the app.**
- **App sync client** (`WorkerSync` pure + `WorkerSyncClient` transport):
  `Outbox.flush()` now sends due pending events to `POST /events` with
  the device token, marks sent on 2xx, applies `OutboxPolicy` backoff
  on failure; on app open / on sync it calls `GET /sync` to pull acks +
  remote events, applies remote state only when the incoming revision
  is newer than local (local unacknowledged events always win), and on
  an ack calls `Outbox.markAcknowledged` + `Outbox.deleteAcknowledgedVoiceFiles`
  (delete-on-ack order preserved: mark ALL acks first, then delete
  files once). Sync states in Diagnostics: saved locally → uploaded →
  received → processed; until the ack path is live the app shows
  "uploaded — waiting for Anton", never claims processed on HTTP 200
  alone. Worker URL configurable in Diagnostics ("Set Worker URL",
  default empty = not configured). **Migration-safe CSV retirement**
  (deviation from the doc's "delete the CSV path", with reason: the
  Worker is not deployed yet, so deleting the CSV path now would brick
  sync): while no Worker URL is configured, the app keeps the existing
  SheetSync CSV read exactly as-is and Diagnostics says "Worker not
  configured — using legacy sheet read". Once a Worker URL is set AND
  the first Worker sync succeeds, the CSV path is permanently disabled
  via a SharedPreferences flag and Diagnostics shows Worker sync state.
  The Potential tab reads via Worker when live; until then via the
  sheet's Potential tab CSV export (same legacy label). Never silently
  falls back to CSV after the Worker path is live.
- **Sheet seeding (PREPARED, NOT YET WRITTEN — needs the owner's
  approval on the Sheets write card):** the 132 open-items rows are
  generated into `seed-open-items-2026-11-28.json` (deterministic uuid5
  event ids, unique sourceRefs) and `seed-sheet.py` performs the
  idempotent seed (checks existing Events rows first, creates the
  Potential tab, writes 132 Potential rows, appends 132
  `potential_created` events). The first seed attempt on Nov 29 was
  blocked: the `spreadsheets.batchUpdate` approval card timed out
  (`approval_expired`), nothing was written — the workbook still has
  only Sheet1/Missions/Events. Re-run `python3 seed-sheet.py` from the
  project dir once the approval is granted, then verify the Potential
  tab reads back 132 rows. The 3 CSV status conflicts (Robinhood
  $9,267.13 double-send, Disneyland Disney account, Scarlet
  accessories) are seeded as potentials for triage, not silently
  resolved. Note: the CSV has no literal "Scarlet 3W floor mats" row;
  the closest row, "Scarlet accessories — Owala adapter + open
  checkout", is the seeded one — User should confirm at triage
  whether that is the mats item.
- **Sheet privacy: ready, pending Worker deployment.** Drive
  inspection (Nov 29) confirms the workbook is shared anyone-with-link
  (reader, `anyoneWithLink`) + owner `you@example.com`. Do NOT
  revoke yet — the Worker is not deployed, so revoking now would break
  the app's current sync with no replacement live. Exact revoke command
  (verified, ready to run after the Worker is deployed AND the app has
  synced through it end-to-end):
  `/opt/hatch/bin/hatch_gws_cli drive permissions delete --params
  '{"fileId":"YOUR_SPREADSHEET_ID",
  "permissionId":"anyoneWithLink"}'`
  Verify after: `drive permissions list` shows only the owner, and the
  public CSV export returns 403/404 while the app still syncs.
- **Worker deployment: code-complete, NOT deployed.** The Cloudflare
  connector on this VM is `not_connected` and there is no wrangler
  binary. Exact steps are in `worker/README.md` (connect Cloudflare →
  `npm i -g wrangler` → `wrangler login` → create KV namespace →
  `wrangler secret put APP_TOKENS` (+ `ANTON_TOKEN`, `SPREADSHEET_ID`,
  optionally `GOOGLE_SERVICE_ACCOUNT_JSON`) → `wrangler deploy` →
  paste the URL into Diagnostics → verify → then revoke sheet sharing).
  No Worker URL exists to report.
- **Version**: versionCode 11, versionName "0.5-m4", `version_label`
  "Missions v0.5-m4". No new permissions (8, unchanged). No FCM/Gradle
  (v0.6), no recurrence engine (v0.6), no GitHub work, no location
  missions. All v0.6.1 behaviour kept (SQLite, outbox, exact alarms,
  boot recovery, queue, lock-screen notification, Doing loop, swipes +
  undo, 4 round icon buttons, voice button + feedback, delete-on-ack).
- **Verification**: clean build; `aapt2 dump badging` versionCode 11,
  0.5-m4, 8 permissions; dex inspection (new classes `Potential`,
  `PotentialStore`, `WorkerSync`, `WorkerSyncClient`,
  `WorkerSyncClient$WorkerMission`, `GlyphView` INBOX, no stale
  classes); `apksigner verify` passes, cert matches v0.6.1 (SHA-256
  `9686a179…d523` — in-place update); SQLite v2 schema validated
  against real SQLite (potentials table, source_ref UNIQUE enforced).
  Host tests with `-encoding UTF-8`: DoingTest 29/29, OutboxTest 15/15,
  MigrationTest 12/12, VoiceNotesTest 15/15, SheetSyncTest PASS against
  the live sheet (5 rows), plus new PotentialTest 34/34 (seeding dedup
  by sourceRef, convert/delete/restore flows, dismissed never
  re-proposed on re-seed, swipe reason codes, Potential CSV parse) and
  WorkerSyncTest 33/33 (event serialisation, token header/URL building,
  ack + seq parsing, revision-wins rule, ack mark order). Worker JS
  passes `node --check` (worker.js + sheets.js). **Not tested on a
  device**: the v0.5-m4 on-device checklist (delivered with the APK) is
  the owner's gate, and the M1/M2/M3/M3.1/v0.6/v0.6.1 checklists are
  still open too.

## What v0.6 adds (over v0.5 M3.1) — full UI overhaul, fresh visual version

- **List screen**: section headers are small BLUE caps now (Any.do style —
  `UiKit.sectionHeader` MUTED → ACCENT). Greeting count grammar fixed:
  "1 mission left today" when exactly one is left (new
  `missions_left_today_one` string). The "Synced N new mission(s) from
  the Sheet." line is no longer persistent — it shows as a transient
  Toast on import; the syncStatus line is kept only for sync failures
  (a manual up-to-date sync Toasts instead). Rows stay time + list tag
  only, 23dp circle, pink failed card, FAILED stamp, clock icon for a
  pending Doing check.
- **Swipe gestures** (`SwipeRowLayout`, new): each row sits on a reveal
  layer — swipe right reveals a green background + check glyph + "Done",
  swipe left a blue background + clock glyph + "Snooze". The action
  (icon + label) shows while partially swiped. The gesture is claimed
  only once horizontal displacement exceeds touch slop AND vertical
  displacement, so it never fights the ScrollView. Release past ~40%
  of the row width commits, otherwise the row springs back. Swipe
  right = toggleDone; swipe left opens the popup straight into the
  snooze sheet (new `OverlayActivity.EXTRA_OPEN_SNOOZE` intent extra,
  honoured in `onCreate` and `onNewIntent`, mirroring
  `EXTRA_DOING_CHECK`). Row tap (preview) and circle tap (toggle) keep
  working; long-press delete is untouched.
- **Undo is mandatory**: after a swipe-right Done, a dark pill above
  the tab bar says "Mission done" + UNDO, auto-dismissing after ~5 s.
  UNDO reopens the mission (same path as un-toggling the circle).
- **Popup card** (`OverlayActivity.showMainView`): the 2×2 text-button
  grid is replaced by ONE row of 4 ROUND ICON BUTTONS, 56dp each, equal
  spacing, with an 11sp muted label under each: Done (solid blue,
  white check), Doing (pale blue, target glyph, accent), Snooze (pale
  amber `#FFF3D6`, clock glyph, amber — distinct from Doing), Edit
  (white circle, grey border, pencil glyph, ink). Kicker (pulsing dot
  + "MISSION · \<LIST> LIST"), 24sp bold title, meta line with
  Yesterday/Overdue day-words, details note, red failed badge, "Need a
  moment" link, done-state Close path, PASSED/FAILED banner above the
  card (M3.1 fix — not regressed), and the Doing-check card as PDF
  Screen 10 are all kept.
- **Icons** (`GlyphView`, new): one small Canvas-drawn view — CHECK,
  TARGET, CLOCK, PENCIL, MIC, LIST, CALENDAR, PROFILE — drawn with
  Paint paths/circles/lines at ~2dp stroke, coloured via `setColor()`.
  No emoji, no unicode glyphs anywhere (no tofu risk). Used in the
  round icon buttons, the tab bar, the mic button, and the swipe
  reveal layer.
- **Tab bar**: rebuilt as vertical icon + label per tab (LIST /
  CALENDAR / PROFILE glyphs; selected = blue bold, unselected = muted).
  `showTab` now uses a stored `tabBar` field instead of scanning the
  layout for text Buttons.
- **New-mission composer**: the AlertDialog version is DELETED — it
  rendered dark grey (system theme) with a huge empty gap between the
  LIST chips and "Custom list name". Rebuilt as a LIGHT bottom sheet
  (Dialog with `Theme_Material_Light_Dialog_NoActionBar`, window
  gravity BOTTOM, white `sheet_top_rounded` background, drag handle):
  title, name field, LIST label + chips in a HorizontalScrollView, custom-list
  field, note field, "No due time" checkbox, CANCEL / ADD MISSION.
  Same fields, same creation flow (`pickTimeThenDate` for timed,
  direct create for no-deadline), tight 12–16dp spacing, no big gaps.
  The sheet builder (`newLightSheet`) is shared with the voice
  confirm sheet.
- **Snooze / clock / edit sheets** (audit re-verified, no change
  needed): snooze confirm heading already says "Snoozed to \<time\>"
  (gap 7, fixed in M3); edit-sheet chips already scroll horizontally
  (gap 10, fixed in M3); clock picker already updates in place via
  `refreshClockView()` (gap 9, fixed in M3). All three still hold in
  the new UI. Every sheet keeps its drag handle (the popup's lives at
  the sheet level in `onCreate`).
- **Voice button** (new): a 48dp white circle with the MIC glyph,
  elevation, directly ABOVE the + FAB in the bottom-right column. Tap
  → requests RECORD_AUDIO at runtime if needed (denied → Toast
  explanation, nothing else) → tries `SpeechRecognizer`
  (ACTION_RECOGNIZE_SPEECH, free-form) first: results open a light
  confirm bottom sheet with the transcript in an editable field, list
  chips (default Personal), and "Add (no due time)" / "Add with time"
  (reuses `pickTimeThenDate`; the transcript rides along via
  `pendingVoiceTranscript` and is recorded when the mission is
  created). On save the mission is created via MissionStore AND a
  `voice_note` outbox event is recorded with payload
  `{"transcript": "…", "source": "voice"}` (`Outbox.record`, 5-arg
  signature — the brief's 4-arg form was wrong; verified against
  `Outbox.java`). If recognition is unavailable or errors, the
  fallback records with MediaRecorder to
  `getFilesDir()/voice/<missionId>.3gp` (mission created first, title
  "Voice note", no deadline, list Personal); tapping the mic again
  stops it and queues a `voice_note` event with payload
  `{"audio_file": "<path>", "transcript": ""}` + Toast "Voice note
  saved — Anton will listen when sync lands". No new network code.
- **Permissions**: exactly one new permission — RECORD_AUDIO (voice
  capture only). Total is now 8.
- **Version**: versionCode 9, versionName "0.6", `version_label`
  "Missions v0.6" (the M3.1 strings still said "Missions v0.5 M2").
- **Not in v0.6** (deliberately): M4 work (Cloudflare Worker sync,
  sheet privacy, Potential tab), FCM/Gradle, GitHub, location
  missions, recurrence, inbox. No SQLite schema change, no outbox
  schema change, no change to alarm/boot/queue/Doing/lock-screen
  behaviour or the sheet CSV read. Long-press delete stays as-is.
- **Verification**: clean build (build/classes + build/dex wiped
  first, per hygiene); `aapt2 dump badging` shows versionCode 9,
  versionName 0.6, 8 permissions; dex inspection shows the new
  classes (`GlyphView`, `SwipeRowLayout`, `MainActivity$Sheet`,
  `MainActivity$VoiceListener`) and no stale classes (the one
  "PendingPopup" dex hit is the legitimate `reopenPendingPopup`
  method name, not a class); `apksigner verify` passes and the
  signing cert matches M3.1 (SHA-256 `9686a179…d523` — in-place
  update). Host tests re-run with `-encoding UTF-8`: DoingTest 29/29,
  OutboxTest 15/15, MigrationTest 12/12, SheetSyncTest PASS against
  the live sheet (5 rows). **Not tested on a device** (no emulator
  here): the v0.6 on-device checklist (delivered with the APK) is the
  owner's gate, and the M1/M2/M3/M3.1 checklists are still open too.

## What v0.6.1 fixes (patch over v0.6 — owner-reported, on-device)

- **Composer sheet renders as a narrow strip — FIXED**
  (`MainActivity.Sheet.show()` / `newLightSheet`). Root cause: the
  window size was set BEFORE `dialog.show()`, and on this phone that
  pre-show `setLayout(MATCH_PARENT, …)` is silently ignored — the
  window falls back to WRAP_CONTENT and the sheet comes out ~200dp
  wide with every field clipped ("Ne", "Per…", "C…"/"A…"). The size
  is now set AFTER `show()` (the placement Android actually honours),
  the content view gets explicit MATCH_PARENT params, and the LIST
  chips' HorizontalScrollView is explicit MATCH_PARENT too. Every
  sheet caller uses `sheet.show()`, never `sheet.dialog.show()`.
  The composer is full-width, bottom-anchored, all fields usable:
  title, name field, LIST chips, custom-list field, note field,
  "No due time" checkbox, CANCEL / ADD MISSION. The same fix covers
  the voice confirm / recording / error sheets (they share
  `newLightSheet`).
- **Audio feedback overhaul** (`MainActivity` voice section,
  `GlyphView` PLAY/STOP, `VoiceNotes` pure helper): v0.6 gave the
  user only a vague Toast ("Voice note saved — Anton will listen
  when sync lands") and no way to tell the app was listening.
  - Recording sheet while capturing: pulsing mic circle (red while
    recording audio, blue while listening), live elapsed timer
    (mm:ss), partial transcript while listening, big "Tap to stop"
    button + Cancel. Stop while listening finalises the recogniser
    (`stopListening()` → results); stop while recording stops the
    recorder and opens the confirm sheet.
  - Confirm sheet on stop: duration + transcript (if any) + actions
    — Play back (in-app MediaPlayer, glyph flips PLAY → STOP and
    label to "Playing…"), Re-record, Delete, Save. Nothing is queued
    until Save is tapped.
  - Voice-note rows: a mic icon + duration ("0:23") at the row's
    right end; tapping it plays the audio back in-app (one note at a
    time; tapping again stops). Row tap still opens the card, circle
    still toggles done.
  - Error paths in plain words: mic denied → a sheet saying what is
    missing + "Open Settings" (deep link to the app's Settings page);
    speech heard nothing / timed out → "Didn't catch that — try
    again" sheet with a Retry button; other speech errors → plain
    status line ("Speech didn't work — recording audio instead") and
    the audio-recording sheet; audio recording itself failing →
    "Couldn't record audio on this phone" + Try again.
  - The vague "saved" toast is deleted (string removed).
- **Voice notes — store-and-forward + delete-on-ack contract**
  (the owner's rule, Nov 29): store-and-forward is fine IF the note
  can be safely sent and later deleted once read and acknowledged.
  - An audio recording is a file named after its mission id:
    `getFilesDir()/voice/<missionId>.3gp` (`VoiceNotes`).
  - The `voice_note` outbox event carries `audio_file` (path),
    `transcript`, `duration_sec`, and `delete_on_ack: true`. Its
    durable id is the event's UUID `event_id` (the idempotency key
    M4 deduplicates on).
  - The file is deleted ONLY when Anton's acknowledgement lands:
    M4 calls `Outbox.markAcknowledged(ctx, eventId)` (new status
    `'acknowledged'` — the event leaves the pending set but the row
    is kept as an audit trail), then
    `Outbox.deleteAcknowledgedVoiceFiles(ctx)` deletes the files
    whose events are acknowledged. **Never on send alone.**
  - Deleting a voice-note mission in the app (`confirmDelete`) also
    respects the contract: the file goes away only if no
    unacknowledged `voice_note` event references it
    (`Outbox.hasUnacknowledgedVoiceNote`); otherwise it stays until
    the ack lands. Re-record / discard paths delete the file
    immediately (no event was ever queued for that take).
  - Playback keeps working until deletion.
- **Version**: versionCode 10, versionName "0.6.1", `version_label`
  "Missions v0.6.1". No new permissions (RECORD_AUDIO, from v0.6,
  is the only audio permission; total stays 8). No SQLite schema
  change (the `'acknowledged'` status is a value, not a column).
  No M4 work, no FCM/Gradle, no GitHub work.
- **Verification**: clean build; `aapt2 dump badging` versionCode 10,
  0.6.1, 8 permissions; dex inspection (new classes
  `VoiceNotes`, `GlyphView` PLAY/STOP, no stale classes);
  `apksigner verify` passes, cert matches v0.6. Host tests:
  DoingTest, OutboxTest, MigrationTest, SheetSyncTest re-run, plus
  new VoiceNotesTest (duration format, file naming, payload keys).
  **Not tested on a device**: the v0.6.1 on-device checklist
  (delivered with the APK) is the owner's gate.

## What v0.5 M3.1 fixes (patch over M3 — verification-audit defects)

- **List rows are time + list tag only** (`MainActivity.metaLine`): the
  overdue ("Overdue · delayed 0 times") and Doing ("· Doing — check
  4:57 PM") word-segments are gone. Overdue is still signalled by the
  already-red meta colour; a pending Doing check is a small clock icon
  on the meta line. The `overdue_once` / `overdue_delayed` strings are
  now unused (kept — they document the mockup wording).
- **Passed/Failed banner no longer covers the card** (`OverlayActivity`
  `showPassedOverlay` / `showFailedOverlay`): the overlay text was
  centred on the full screen, so the second line ("+ Respect") landed
  on the sheet's kicker. The text box now carries a bottom margin of
  sheet-height + 16dp, so both lines sit in the dimmed area above the
  sheet. `MainActivity.flashPassed()` needed no fix (no sheet beneath).
- **Card meta reads "Yesterday" / "Overdue"** (`OverlayActivity.metaLine`):
  past-due missions fell through to a bare past date ("Sat, Nov 28").
  A mission due yesterday now reads "Yesterday · 5:38 PM · set by
  Anton"; anything older reads "Overdue · 5:38 PM · set by Anton".

- **Verification**: host tests re-run (DoingTest 29/29; OutboxTest 15/15;
  MigrationTest 12/12; SheetSyncTest PASS against the live sheet, 5 rows).
  Build + `aapt2 dump badging` + `apksigner verify` + dex inspection
  confirm v0.5 M3.1 (versionCode 8), seven permissions (unchanged), the
  same debug signing cert as v0.1–M3 (in-place update), no stale classes
  (`PendingPopup` still absent). **Not tested on a device** (no emulator
  here): the M3.1 on-device checklist (delivered with the APK) is the
  owner's gate, and the M1/M2/M3 checklists are still open too.

## What v0.5 M3 adds (over v0.5 M2) — durable local state + UI polish

- **SQLite migration** (`MissionDbHelper` + `MissionStore` rewrite, same
  public API so every caller works unchanged): missions live in a
  `missions` table, not one SharedPreferences JSON string. The `}`-in-a-
  title parser bug and the one-bad-byte total wipe (risk R2) die with
  the parser. First run after update imports the old JSON in one
  transaction, verified by row count; the JSON file is KEPT as a
  backup, never deleted. If the old JSON cannot be parsed into any
  mission, migration is NOT marked done — reads/writes keep using the
  JSON file (with a new guard: an empty list is never written over a
  non-empty old file), so nothing is ever lost by migrating.
- **Offline event outbox** (`Outbox` + `MissionEvent` + `OutboxPolicy`):
  every Done / snooze / Doing / edit / create / delete / defer tap
  writes its event to the outbox FIRST, then applies locally — event
  and mutation commit in one SQLite transaction, so a crash between
  the two is impossible. Alarm fires (`fired`) and popup displays
  (`displayed`) are recorded as system events too. Events carry a
  client UUID (the idempotency key the Worker will dedupe on in M4).
  Diagnostics "Pending events" now shows the real count. Retry uses
  exponential backoff (30 s, doubling, 1 h cap, 5 attempts then
  "failed" — surfaced, never swallowed). `flush()` runs on app open;
  with no sync endpoint yet (Worker = M4) it is a no-op that reports
  the pending count — the call site stays the same when M4 plugs the
  sender in.
- **Lock-screen reversal** (Q4 reversed Nov 29): the full popup NEVER
  shows over the lock screen. `showOnLockScreen` is gone from the
  manifest and `setShowWhenLocked`/`setTurnScreenOn` are gone from
  the popup. When a mission fires while the phone is locked, the
  alarm path posts a title-free "Mission pending — Unlock to see it"
  notification; the mission stays in the FIFO queue and the card
  reopens on unlock / app open (the M2 reopen-on-return path).
  `OverlayActivity` also finishes at once if ever launched while
  locked (safety net for a race). Waiting notifications re-posted
  after a reboot are lock-aware too.
- **UI polish pass** (audit `UI-CARDS-AUDIT.md`, all 13 gaps):
  Anton display font (SIL OFL, Google Fonts) bundled as an asset
  (`assets/fonts/Anton-Regular.ttf`, loaded via
  `Typeface.createFromAsset` with a bold-system fallback) + a hard
  black stroke (`StrokeTextView`) on the Passed/Failed overlays and
  the list flash; Doing button pale blue like Snooze (was pale
  green); list rows trimmed to time + list tag (TODAY time-only,
  TOMORROW/LATER carry the date; "· Sheet", details line, and the
  duplicated "MISSION FAILED · " prefix dropped; stamp chip kept);
  chips slimmed (`setMinHeight(0)` — filter, edit, minute, AM/PM);
  "+" FAB rebuilt as a real ImageButton with a plus drawable and
  elevation; Doing-check card as PDF Screen 10 ("DOING CHECK · …"
  kicker, "<title> · started 5 min ago" elapsed line); snooze
  confirm heading "Snoozed to <time>"; clock picker updates in
  place (no more full rebuild / scroll reset per tap); edit-sheet
  chips scroll horizontally; blue location pin on rows whose mission
  carries a location (`Mission.location`, null today — the pin
  appears when location missions land in v1.0); exact mockup tokens
  (BG `#EEF0F3`, ink `#171A20`); setup cards compact (whole card is
  the tap target, status line only). Mockup-undefined choices: sheet
  radius stays 26dp; a subtle 36×4dp drag handle was added to every
  sheet; failed badge stays full-width between note and buttons;
  details stay sheet-only (not editable); tab bar stays text-only.
- **Not in M3** (deliberately): Worker sync, sheet-privacy change,
  Potential tab seeding (M4), Inbox tab, swipe gestures, recurrence
  engine, FCM/Gradle (v0.6), any git/GitHub work. Cards-UI polish
  is done here; the remaining "cards not polished" note from Nov 29
  refers to this pass.
- **Verification**: host tests — DoingTest 29/29 (incl. 6 new elapsed
  checks), OutboxTest 15/15 (backoff + payload escaping + UUID
  uniqueness), MigrationTest 12/12 (round-trip, `}` flaw pinned,
  torn-write behaviour); SheetSyncTest PASS against the live sheet
  (5 rows). Schema SQL validated against real SQLite (tables,
  indexes, upsert, pending counts, transaction atomicity on a
  duplicate-key rollback). Build + `aapt2 dump badging` +
  `apksigner verify` + dex inspection confirm v0.5 M3 (versionCode
  7), seven permissions (unchanged), the same debug signing cert as
  v0.1–M2 (in-place update), the new classes
  (`MissionDbHelper`, `MissionStore`, `LegacyJson`, `MissionEvent`,
  `Outbox`, `OutboxPolicy`, `StrokeTextView`) in the shipped dex,
  the Anton font asset in the APK, and no `showOnLockScreen` in the
  manifest. **Not tested on a device** (no emulator here): the M3
  on-device checklist (delivered with the APK) is the owner's gate,
  and the M1/M2 checklists are still open too.

## What v0.5 M2 adds (over v0.5 M1) — reliable delivery

- **Exact alarms** (`AlarmScheduler` + `SCHEDULE_EXACT_ALARM`): due and
  Doing-check alarms now use `setExactAndAllowWhileIdle` when the grant
  is held, so popups fire at the exact minute even in Doze. Without the
  grant they fall back to inexact `set()` — and the app says so loudly:
  a Setup card, a Diagnostics row, and a warning on the test-popup note.
  On Android 14+ the grant starts DENIED for newly installed apps, so
  the "All set" line is gated on it (API 31+ only; below 31 no grant
  exists and the card is hidden).
- **Boot recovery** (`BootReceiver` + `AlarmRescheduler`): on
  BOOT_COMPLETED, package-replaced, time-set and timezone-changed, and
  on every app open, every alarm is re-derived from the store
  (idempotent). Done missions get all alarms cancelled; future due /
  Doing / defer alarms are re-scheduled; overdue Doing checks re-fire
  ~1 s from now. Missions whose due time passed while the phone was off
  are NOT all fired at once — they are recorded as missed and surface
  as a banner at the top of the list ("N mission(s) missed while the
  phone was off"), with a Clear button.
- **FIFO pending queue** (`PendingQueue`, replaces `PendingPopup`):
  the single-slot pending record is gone. Every unanswered mission
  keeps its own place in a queue; each gets its own "Mission waiting"
  notification; the app reopens the oldest one first, and the popup's
  confirm/info views offer a "Next mission (N waiting)" button to walk
  through them in order. No mission is ever silently overwritten again.
- **Emergency defer** (`OverlayActivity`, Q3): a quiet "Need a moment"
  text link on the popup opens one confirm step ("This only hides the
  popup for 10 minutes. The mission stays active and will come back."),
  then hides the popup for 10 minutes. Two deliberate taps, no
  completion, no loss. The defer time is persisted on the mission, so
  a reboot cannot lose it — `AlarmRescheduler` re-schedules it.
- **Lock-screen popup** (`OverlayActivity`, Q4): the popup now shows
  over the lock screen (`showOnLockScreen=true`,
  `setShowWhenLocked`/`setTurnScreenOn` on API 27+). User accepts that
  mission text is visible to anyone holding the phone.
  **REVERSED Nov 29 in M3** — the popup never shows over the lock
  screen now; a title-free "Mission pending" notification is posted
  instead and the card reopens after unlock.
- **Overlay decision implemented** (Q1): the translucent Activity popup
  stays; Diagnostics continuously verifies the overlay permission and
  the test-fire proves the path end to end.
- **Force-stop recovery**: the reschedule-all check on open re-arms
  alarms after a force-stop (Android cancels all alarms on force-stop
  until the app is manually opened again).
- **Not in M2** (deliberately): SQLite migration, offline outbox (M3),
  Worker sync, sheet-privacy change, Potential tab seeding (M4), Inbox
  tab, swipe gestures, recurrence engine, FCM/Gradle (v0.6), any
  git/GitHub work.
- **Verification**: host tests re-run (DoingTest 23/23; SheetSyncTest
  against the live sheet, 5 rows). Build + `aapt2 dump badging` +
  `apksigner verify` + dex inspection confirm v0.5 M2 (versionCode 6),
  seven permissions (the M1 five + `SCHEDULE_EXACT_ALARM` +
  `RECEIVE_BOOT_COMPLETED`), the same debug signing cert as v0.1–M1
  (in-place update), the four new classes (`PendingQueue`,
  `MissedMissions`, `AlarmRescheduler`, `BootReceiver`) in the shipped
  dex, and `PendingPopup` gone. **Not tested on a device** (no emulator
  here): the M2 on-device checklist (delivered with the APK) is the
  owner's gate, and the M1 checklist is still open too.

## What v0.5 M1 adds (over v0.4) — verify + harden

- **Honesty copy**: the confirm sheet now says "Saved on this phone —
  Anton hasn't received it yet" (was: "Anton marked the mission
  complete" / "Anton has the new time"); the edit and snooze sheets say
  the same. The setup "All set" line no longer claims taps report back.
  The "Shared with Partner" chip is now just "Shared" (a category, not a
  claim Partner received anything); missions stored under the old name are
  normalised on edit. The failed-rule note now states the decided rule:
  Mission Failed after 3 snoozes (Nov 28, 2026).
- **Back-block, targetSdk-36-proof** (`OverlayActivity`): back is now
  consumed via a no-op `OnBackInvokedCallback` on API 33+; the legacy
  `onBackPressed()` override remains as the fallback below 33.
- **Edit cancels the Doing timer**: editing a mission in the popup now
  clears `doingUntilMillis` and cancels its Doing-check alarm (v0.4 left
  the check armed for a mission the user had just changed).
- **Tap-to-skip + reduced motion**: the MISSION PASSED / MISSION FAILED
  overlays (popup and list flash) dismiss on tap, and skip their
  pop/shake/fade animations when the animator duration scale is 0.
- **Samsung "Never sleeping apps"** (`SetupActivity` + diagnostics):
  a setup card deep-links straight to Samsung's Never sleeping apps
  list (Samsung's documented `ACTION_OPEN_CHECKABLE_LISTACTIVITY`,
  `activity_type` 2), with Device Care battery and app-details fallbacks.
  No API exists to verify the list, so the status is the user's own
  "I've added it" confirmation — labelled as such — and it gates the
  "All set" line on Samsung phones.
- **Diagnostics screen v1** (`DiagnosticsActivity`, from Profile →
  "Open diagnostics"): overlay / notification / battery / Samsung
  sleeping-list status, next scheduled alarm (computed from the store),
  last sheet sync + result (recorded by `MainActivity.runSync`), app
  version from the package, pending events (0 — the outbox lands in
  M3), and a test-mission button that fires a popup in ~1 minute.
  The screen states its honest limits: with exact alarms off (M2), the
  test popup may arrive a few minutes late — grant them in Setup.
- **Not in M1** (deliberately): exact alarms, boot receiver, pending
  queue, emergency defer, lock-screen change, SQLite, Worker sync,
  sheet-privacy change, Gradle, Firebase/FCM, any git/GitHub work.
- **Verification**: host tests re-run (DoingTest 23/23; SheetSyncTest
  against the live sheet). Build + `aapt2 dump badging` + `apksigner
  verify` + dex inspection confirm v0.5 M1 (versionCode 5), the same
  five permissions, the same debug signing cert as v0.1–v0.4 (in-place
  update), and the new classes in the shipped dex. **Not tested on a
  device** (no emulator here): the M1 checklist below is the owner's
  on-device gate.

## What v0.4 adds (over v0.3) — non-dismissible popup + Doing mode

- **Non-dismissible popup** (`OverlayActivity` + `PendingPopup`):
  back button and back gesture are consumed (OnBackPressed override),
  `setFinishOnTouchOutside(false)`, and taps outside the sheet do
  nothing. The only exits are the action buttons (Done / Doing / Snooze
  / Edit) and Close once the mission is done. List previews stay
  dismissible (back works, tap-outside closes) — only alarm-fired
  popups are locked down.
- **Home-gesture limit, stated honestly**: no normal Android app can
  block the Home button/gesture — only screen pinning can, and that is
  a manual user step each time. v0.4 does not pretend otherwise. The
  mitigation: every fired popup is recorded as pending (`PendingPopup`,
  SharedPreferences), and backgrounding it without an answer posts an
  ongoing (non-swipe-dismissable) "Mission waiting" notification;
  reopening the app with a pending popup brings it straight back
  (`MainActivity.onResume` → `reopenPendingPopup()`). A mission can
  never be lost by accident — only answered. If a second popup fires
  while one is showing (singleTop `onNewIntent`), the unanswered one
  keeps its waiting notification.
- **"Doing" mode** (`Doing.java`, `AlarmScheduler.scheduleDoingCheck`,
  `AlarmReceiver` doing-check path): the popup's button row is now
  Done + Doing on row 1, Snooze + Edit on row 2. Tap Doing → the popup
  closes, a 5-minute timer starts (AlarmManager, its own PendingIntent
  request code so it never clobbers the due alarm), and after 5 minutes
  the popup reappears asking "Did you do it?" (Yes, did it / Not yet).
  Yes → done + MISSION PASSED. No → re-arms exactly +5 min and asks
  again — looping until Yes or Snooze (the user's explicit decision;
  never the snooze sheet). No answer at all keeps the mission pending —
  never auto-completes, never auto-snoozes. Snooze or Done cancels the
  Doing timer. Doing works on sheet missions too (local copy only —
  the sheet is still read-only; write-back is a later increment).
- **Persistence**: the doing-until timestamp is stored on the mission
  (`"doing"` in the MissionStore JSON) and survives the app being
  killed. After a phone restart the alarm itself is gone (Android
  clears alarms on reboot), so `MainActivity` re-arms Doing timers on
  open: overdue checks fire immediately (earliest first), future ones
  are re-scheduled. Same honest limit applies to due alarms (unchanged
  behaviour). No `RECEIVE_BOOT_COMPLETED` permission was added — the
  brief allows no new permissions.
- **List visibility**: a mission in Doing mode shows "Doing — check
  5:32 PM" (or "Doing — check overdue") in its list row meta.
- **Activity log**: Doing start / check / Yes / No / overdue-restart
  events are logged like all other taps.
- **Verification**: `Doing.java` is dependency-free; `test/DoingTest.java`
  runs the exact shipped logic on a host JVM — 23/23 checks pass
  (5-minute delay, due boundaries, 3-round No loop re-arming exactly
  +5 min each time, restart overdue + restart-early cases). Build +
  `aapt2 dump badging` + `apksigner verify` + dex inspection confirm
  v0.4 (versionCode 4), the same five permissions, the same debug
  signing cert as v0.1–v0.3 (in-place update), and the new classes /
  methods in the shipped dex. SheetSync regression re-run against the
  live sheet: 5 rows parse, PASS. **Not tested on a device** (no
  emulator here): the popup dismissal behaviour, the Home-swipe
  mitigation, and the real 5-minute check loop need User's on-device
  test.

## What v0.3 adds (over v0.2) — the mockup UI pass

- **Mockup-faithful light UI** (`UiKit`): phone screens use the mockups'
  palette — bg #f4f5f8, ink #191c22, muted #5b6370, accent blue #2f6bff,
  green #17995a, failed red #e2483a, GTA gold #ffc21f. The old dark
  GTA theme is gone from the UI (colours remain in res for reference).
- **Popup rebuilt to the mockup** (`OverlayActivity`): white bottom sheet
  with 26dp rounded top corners over a 0.48 scrim; kicker
  "MISSION · <LIST> LIST" in blue with a pulsing dot; title, meta
  ("Today · 9:07 PM · set by Anton"), note line (sheet "notes" column);
  red "Mission Failed — delayed too long · still on your list" badge when
  failed; buttons Done (solid blue, flex 1.25) / Snooze (pale blue) /
  Edit (transparent, grey border). A done mission shows "✓ Completed"
  + Close instead of the buttons.
- **Snooze sheet per mockup**: presets with computed clock times
  (15/30 min, 1/3 hours, Tomorrow morning/evening), "Show more" ↔
  "Show less" (5/45 min, 2 hours, Tonight 10:30 PM, Tomorrow afternoon,
  This weekend, Next week, In 2 days), black "Pick a specific time…"
  button, "‹ Back" link.
- **Clock picker per mockup**: live readout ("7:30 AM", minutes in blue),
  196dp clock face with hour buttons 1–12 positioned by angle, minute
  chips :00/:15/:30/:45, AM/PM toggle, day line ("Tomorrow · Wednesday,
  Nov 25" — a time earlier than now means tomorrow), Cancel + a confirm
  button whose label updates live ("Snooze to 7:30 AM").
- **Edit sheet per mockup**: "MISSION TEXT" multi-line field pre-filled,
  "LIST" chips (Personal / Home / Travel / Shared with Partner, plus the
  mission's current list if it is something else), Cancel + "Save changes".
- **Confirm sheet per mockup**: green check in a pale-green circle,
  dynamic heading/sub ("Mission Passed!" / "Snoozed — it'll pop back up
  <when>"), full-width blue "Replay the mission" button.
- **GTA overlays with animations**: MISSION PASSED! (gold #ffc21f, black
  shadow, pop-in scale animation, ~2.15 s, "+ Respect") and MISSION
  FAILED (red #e2483a, shake animation, ~2.3 s). The Anton GTA display
  font is NOT bundled (no font asset in the manual pipeline) — the
  overlays use bold system type with a black shadow instead.
- **Mission list per mockup** (`MainActivity`): greeting ("Good evening,
  User" + "Tuesday, Nov 24 · 3 missions left today", live counts),
  working filter chips (All / Personal / Home / Travel / Shared + any
  other distinct list values, e.g. Test, Reading), sections TODAY /
  NO DEADLINE / TOMORROW / LATER, rows with a circle toggle (tap → green
  fill + white check + strike-through + Passed flash ~1.9 s; tap again
  un-does it), overdue rows in red ("Overdue · delayed N times"), failed
  rows on a pink card (#fff8f7) with a rotated red MISSION FAILED stamp,
  blue + FAB, bottom tab bar Lists / Calendar / Profile.
- **Categories**: a mission's list IS its category (Sheet "list" column
  for sheet missions; list chips in the composer/edit sheet for local
  ones). Filtering/grouping by category works in Lists and Calendar.
- **No-deadline missions**: due_time empty in the sheet (or "No due time"
  in the composer) → dueMillis 0: the mission shows in the list under
  NO DEADLINE, schedules no alarm, never pops up. The parser treats an
  EMPTY due_time as no-deadline (imports it); a non-empty but malformed
  due_time is still skipped.
- **Heavy vibration on popup**: VIBRATE permission (normal, no prompt)
  + a strong waveform pattern (250 ms on, 120 off, 250 on, 120 off,
  500 on, full amplitude) when an alarm-fired popup opens. Preview taps
  from the list do not vibrate.
- **One-time setup screen** (`SetupActivity`, mockup Screen 8): four
  cards — Display over other apps, Notifications, Location, Battery ·
  Unrestricted. The Location card is NOT actionable in v0.3 (location
  missions/geofences are a later version; no location permission is
  declared) — tapping it explains that. "All set" appears when overlay
  + notifications + battery are granted.
- **Activity log** (`ActivityLog`): timestamped entries (popup fired,
  taps, sync results) in a dark panel on the Profile tab. Entries are
  honest: taps are "saved locally" until the tap-back endpoint exists.
- **Calendar tab**: missions grouped by day. **Profile tab**: permission
  status, sheet id, the failed-threshold note, activity log, version.
- **Failed rule unchanged**: 3rd delay shows MISSION FAILED and the
  mission is kept (never deleted); completing a failed mission clears
  the stamp and plays Passed. The 3-delay rule is the mockup's
  placeholder — the user has not decided count vs time-based. It is the
  single constant `MISSION_FAILED_DELAY_COUNT` in OverlayActivity.

## What v0.2 adds (over v0.1)

- **Google Sheet sync, read-only** (`SheetSync`): the app fetches the
  "Missions" tab of a specific spreadsheet via its public CSV export and
  imports rows with status `active`. Sheet missions appear in the list
  marked "Sheet" (with their list name) and are scheduled through the
  existing AlarmManager → AlarmReceiver popup path, exactly like local
  missions.
  - Default sheet: **"Missions — Anton Reminders"**,
    id `YOUR_SPREADSHEET_ID` (dedicated
    workbook — deliberately NOT the open-items workbook, whose contents
    must never be link-viewable). "Sheet settings" on the list screen
    accepts a different spreadsheet id or a full Sheets URL.
  - Sync runs on app open and via the "Sync from Sheet" button. A failed
    fetch shows a short note and never crashes or wipes local missions.
  - Dedup by `mission_id`: rows already imported are skipped, and a sheet
    mission deleted locally is remembered and not re-imported.
  - Columns: `mission_id, title, due_time, status, list, notes`.
    `due_time` is ISO-8601 with offset (e.g. `2026-11-28T19:00:00-08:00`).
    Non-`active` rows and rows with a non-empty but unparseable due time
    are skipped; an empty due_time imports as a no-deadline mission (v0.3).
- **Sheet sharing required**: the workbook must be shared as "Anyone with
  the link can view". Before that, the export returns HTTP 404 and the app
  shows "Sheet sync failed: HTTP 404 — is the sheet shared as Anyone with
  the link?". Verified live Nov 28: sharing ON → the export returns
  HTTP 200 with both seeded rows, and the shipped parse code reads them.
- **Gotcha found by live verification**: the gviz path is `/gviz/tq`, NOT
  `/gviz/tqx` — the tqx path 404s even on a link-shared sheet. The app
  uses `.../gviz/tq?tqx=out:csv&sheet=Missions`.
- **Not in v0.2**: write-back (Done/Snooze/Edit act on the local copy
  only; nothing is written to the sheet), OAuth on-device, Pi proxy.
  Those are a later increment.

## What v0.1 does

- **Mission list screen** (`MainActivity`): add missions (title + date/time),
  tap one to preview its popup, long-press to delete.
- **Half-screen popup** (`OverlayActivity`): a translucent activity — the app
  underneath stays visible behind the bottom-half sheet. Shows the mission
  with Done / Snooze / Edit.
  - Done → gold "MISSION PASSED!" banner, mission marked done.
  - Snooze → snooze sheet: 15 min / 1 hr / 3 hr / tomorrow morning,
    "Show more" (tonight, tomorrow evening, next Monday, in 2 days),
    custom time via clock picker. 3rd delay of the same mission shows the
    red "MISSION FAILED" banner; the mission is kept.
  - Edit → change the title and/or time inline.
- **Scheduling**: `AlarmManager` (inexact `set`, no extra permission) fires
  `AlarmReceiver` at due time. If the overlay permission is granted, the
  popup opens over the foreground app (SYSTEM_ALERT_WINDOW also exempts
  the background activity launch); otherwise a high-priority notification
  is posted as a fallback.
- **Storage**: missions persist in SharedPreferences as a hand-rolled JSON
  array (`MissionStore`). No backend in v0.1 — no FCM, no Firebase, no
  Cloudflare. (The Sheets/Pi mailbox backend is a later step.)

## Permissions (v0.3)

- INTERNET, ACCESS_NETWORK_STATE
- POST_NOTIFICATIONS (fallback notification, Android 13+)
- SYSTEM_ALERT_WINDOW — the overlay permission; the entire point of the app.
  Granted by the user in Settings ("Display over other apps"); the setup
  screen deep-links to it on first launch.
- VIBRATE (v0.3, normal permission) — heavy vibration when a popup fires.

No location, no background service, no FCM in v0.3.

## Not in v0.3 (mockup items deliberately left out)

- **Location missions / geofences** (mockup Screen 7): needs location
  permissions, which v0.3 does not declare. The setup screen's Location
  card says so. Later version.
- **The blue "hand" on the clock face**: decorative in the mockup; the
  hour buttons + readout carry the function. Skipped.
- **The Anton GTA display font**: no font asset is bundled; overlays use
  bold system type with a black shadow.
- **Tap-back / write-back to the sheet**: still read-only (later increment).
- **FCM / Firebase**: still not wired (google-services.json not provided).

## Build

```sh
./build.sh   # produces dist/missions-v0.6.1.apk (debug-signed)
```

Requires JDK 17 at `~/java/jdk17` and the Android SDK at `~/android-sdk`
(build-tools 34.0.0, platforms android-34). `debug.keystore` is generated
on first build and must never be committed or shared.

## Verify

```sh
sha256sum dist/missions-v0.6.apk
~/android-sdk/build-tools/34.0.0/aapt2 dump badging dist/missions-v0.6.apk
~/android-sdk/build-tools/34.0.0/aapt2 dump xmltree --file AndroidManifest.xml dist/missions-v0.5-m1.apk
```

Parse test (uses the exact shipped SheetSync code against a live CSV):

```sh
curl -s "https://docs.google.com/spreadsheets/d/YOUR_SPREADSHEET_ID/gviz/tq?tqx=out:csv&sheet=Missions" -o /tmp/live-missions.csv
export PATH=$HOME/java/jdk17/bin:$PATH
javac -cp build/classes -d /tmp/sheettest test/SheetSyncTest.java
java -cp /tmp/sheettest:build/classes SheetSyncTest /tmp/live-missions.csv
```
