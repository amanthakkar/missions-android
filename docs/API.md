# Universal API — Missions event interface (v0.8, brief §6)

One event log between the Android app, Anton, and any future
producer (Pi, web, another agent). The Worker
(`worker/worker.js`, live at the missions-sync Worker URL) is the
sequencer + durable store; the app is one producer/consumer among
several. Nothing here is a second source of truth — the SQLite
store on the device and the Worker's KV log replay into each
other through `/events` / `/sync`.

**Status: v0.8 code-complete, NOT deployed.** The live Worker is
v0.7; the v0.8 Worker (voice, monitors, universal API, sequence-
audit mitigation) is implemented + mock-verified (60/60) and
awaits deployment (`wrangler deploy` from `worker/`) plus the
`PRODUCER_TOKENS` secret — until that secret is set,
`POST /api/v1/events` 401s every producer. The app-side code
(`ApiContract.java`, `WorkerSyncClient.uploadVoice`,
`pullMonitors`) ships in v0.8 and degrades gracefully: voice
bytes queue in the outbox when the endpoint 404s, monitors show
"No monitors confirmed" when the list is empty.

## Event envelope

Every event — app outbox, Anton, or external producer — carries:

| Field | Meaning |
|---|---|
| `schema_version` | Must be `1`. Anything else is rejected (400). |
| `event_id` | Client UUID. **Idempotency key**: a re-POST with the same id returns the stored event with `duplicate: true` instead of a second row. |
| `type` | One of the 13 types below. |
| `source` | Producer name, e.g. `app`, `pi`, `anton`. |
| `source_ref` | Producer-side reference for the originating record, e.g. `pi:evt:1234`. Lets Anton trace an event back to where it came from. |
| `occurrence_id` | `"<mission_id>:<occurrence_start_millis>"` for recurring-series events; absent for one-offs. |
| `revision` | Mission revision counter; the Worker applies a remote change only when its revision is newer than the local one (see `WorkerSync.applyRemote`). |
| `actor` | Who did it (`user`, `anton`, `system`). |
| `client_time` | Producer's wall-clock millis when the event was created. |
| `seq` | **Server-assigned** on ingest. Ordering authority — see Sequence safety below. Clients never set it. |
| `payload` | Type-specific object (never stringified). |

Timing fields inside payloads use the v0.8 timing model:
`hard_deadline` / `first_reminder` / `next_reminder` /
`window_start` / `window_end` (millis, 0 = unset), `schedule_mode`
(`fixed` / `flexible` / `context`), `estimated_minutes`, `effort`,
`contexts` (comma-separated, e.g. `home`). A snooze moves only
`next_reminder` — never the hard deadline.

## Event types (13) and capabilities

Capabilities are per-producer-token, set in the `PRODUCER_TOKENS`
secret (`{token: {producer, capabilities: [...]}}`). A producer
may emit only the types its capability covers; anything else is
403. The four named types are strict; lifecycle events on an
existing mission accept `context` or `create` (a producer that
can create missions can also report their lifecycle).

| Type | Capability (Worker) | Notes |
|---|---|---|
| `mission_created` | `create` | A real mission. |
| `mission_completed` | `context` or `create` | Lifecycle on an existing mission. |
| `mission_snoozed` | `context` or `create` | Carries `deadline_crossed` when the snooze passed the hard deadline. |
| `mission_cancelled` | `context` or `create` | |
| `doing_started` | `context` or `create` | |
| `doing_extended` | `context` or `create` | |
| `blocker_reported` | `context` or `create` | Blocker prompt answered; payload has `reason`, `free_text`, `has_voice_note`, `smaller_step_requested`. |
| `reminder_rescheduled` | `context` or `create` | Policy/auto-defer move; carries `reason` + `previous` time for undo. |
| `context_updated` | `context` | Home/work/arrival signal for the policy engine. |
| `potential_parked` | `propose` | Suggestion — lands in Potential, never as a mission. |
| `monitor_updated` | `monitor` | Upserts a Watching monitor (`monitor:<id>`). |
| `voice_uploaded` | `context` or `create` | Bytes are at `/voice/:event_id`. |
| `anton_processed` | `context` | Anton consumed the event (also in `/sync` acks). |

The app-side helper `ApiContract.capabilityFor()` is **stricter**
than the Worker: it returns a capability only for the four named
types (`mission_created` → create, `potential_parked` → propose,
`monitor_updated` → monitor, `context_updated` /
`reminder_rescheduled` → context) and null for lifecycle types,
treating them as app/Anton-only. That divergence is a known
inconsistency to reconcile: if a Pi producer should never report
lifecycle events, tighten the Worker's `TYPE_CAPABILITIES` map to
match `ApiContract`; if it should (e.g. the Pi marks a mission
done on a voice command), loosen `ApiContract` instead. Until
that decision is made, do not grant `create`/`context` to a
producer you would not trust with lifecycle reports.

External suggestions **default to Potential** unless the producer
holds `create` AND explicitly asks for a mission
(`ApiContract.defaultsToPotential()`).

## Endpoints (Worker)

| Method | Path | Auth | Purpose |
|---|---|---|---|
| POST | `/events` | Device token (Bearer or body) | App outbox batches; dedupes by `event_id`, assigns `seq`. 2xx = uploaded, never "processed". |
| GET | `/sync?since=<seq>` | Device token | New events + `acks` + `recovered` (events the order scan missed) + `gaps` (order slots with no entry). |
| POST | `/acks` | `X-Anton-Token` | Anton marks events consumed. |
| GET | `/missions`, `/potentials` | Device token | Derived read-models (replayed from the event log). |
| POST | `/fcm-token` | Device token | Register/rotate the device FCM token. |
| POST | `/regenerate-sheet` | `X-Anton-Token` | Sheets seam (skipped while `GOOGLE_SERVICE_ACCOUNT_JSON` is unset). |
| POST | `/voice` | Device token (Bearer or `device_token` query param) | Raw audio bytes. Query: `event_id` (required — the voice_note event's client UUID), `mission_id`, `duration_sec`. 5 MB cap. → `{ok:true, event_id, bytes}`. |
| GET | `/voice/:event_id` | `X-Anton-Token` | Download stored bytes (`audio/3gp`); 404 when absent. |
| DELETE | `/voice/:event_id` | `X-Anton-Token` | Purge bytes + meta — **only after** Anton downloaded + acked. |
| GET | `/monitors` | Device token | Monitors Anton published. The app shows nothing from any other source. |
| POST | `/monitors` | `X-Anton-Token` | Upsert one monitor (`id` required). |
| DELETE | `/monitors/:id` | `X-Anton-Token` | Remove one monitor. |
| POST | `/api/v1/events` | `X-Producer-Token` | Universal producer API (this document). |
| GET | `/health` | none | `{ok:true, service:"missions-sync", version:"0.8"}` |

### `/api/v1/events` behaviour

- **Rate limit:** 60 requests/min per producer token (KV counter,
  120s TTL, best effort). Over the limit → 429 with
  `retry_after_sec`. Back off; do not retry in a tight loop.
- **Validation:** `schema_version` must be 1; `event_id` must be a
  UUID; `source` and `source_ref` required; `type` must be in the
  allowlist. Failures are 400 with a named error.
- **Capability check:** the token's capabilities must include the
  type's capability, else 403 naming the required capability and
  the token's actual set.
- **Idempotency:** a second POST with the same `event_id` returns
  the stored event with `duplicate: true` — no second row, no
  second `seq`.
- **Accepted as:** the response carries `accepted_as` —
  `potential` / `mission` / `monitor` / `event` — so the caller
  knows how the event was filed. All events share the one log, so
  `/sync` replays them to the app.
- **Secrets:** `PRODUCER_TOKENS` is a JSON object in a Worker
  secret (`wrangler secret put PRODUCER_TOKENS`). Revocation =
  remove the token and re-put. Malformed/missing secret = no
  producers at all (everything 401s).

## Sequence safety — KV is NOT safe for atomic counters

**Audit verdict (docs/KV-SEQUENCE-AUDIT.md, v0.8): the Worker's
sequence allocation is NOT safe under concurrency.** `nextSeq()`
is get → parse → +1 → put, with no compare-and-swap or increment
primitive in KV. Two concurrent writers can both read N, both
write N+1, and the later `order:<seq>` write overwrites the
earlier event: the orphaned `event:<id>` row survives but is
invisible to an order-only replay.

v0.8 **mitigates, does not fix**: `/sync` and the read-model
replay also scan `event:` keys and append anything the order walk
missed (`recovered[]` in `/sync`); ties sort by `(seq, event_id)`.
No event is ever invisible anymore, but two events can still share
a `seq` and arrive in an order the server did not intend. The app
must dedupe `/sync` events by `event_id` (it already does for its
own echoed uploads).

**Proper fix (proposed, not built):** a Durable Object
single-writer for sequence allocation — sketch in
`docs/KV-SEQUENCE-AUDIT.md`. Until that lands, do not claim the
race is fixed, and do not build ordering-sensitive logic (e.g.
"first write wins") on `seq` alone.

## Voice flow (delete-on-ack)

1. The app records (MediaRecorder, long-form; never ends on
   speech pauses) and POSTs raw bytes to `/voice` with `event_id`
   = the voice_note event's client UUID. The Worker stores bytes
   (`voice:<event_id>`) + meta (`voice-meta:<event_id>`).
2. The app also uploads a `voice_uploaded` event so Anton knows
   bytes are waiting.
3. Anton downloads via `GET /voice/:event_id` (Anton token), then
   acks (`POST /acks`). The app sees the ack in `/sync` and
   deletes its **local** file.
4. Anton purges the KV bytes with `DELETE /voice/:event_id` —
   only after downloading + acking. **KV bytes are never deleted
   before the ack; there is no auto-delete in the Worker, and the
   app never deletes a local file before the ack either**
   (`VoiceSession.mustKeepFile()` — true in every state before
   ACKED).

Transcription: there is **no verified Muse audio-ingest route**,
so the app ships the queued/upload fallback and never fakes a
transcript (`VoiceSession.TRANSCRIPTION_BLOCKED_NOTE`). See
CHANGELOG.md.

## Monitors (Watching/Waiting)

A monitor is `{id, title, expected_outcome, next_check,
external_deadline, last_status, last_verified_at, source}`.
Anton publishes one with `POST /monitors` (or a
`monitor_updated` event through the universal API); the app lists
them with `GET /monitors` (device token) on Home open. Nothing
else can put a monitor in front of the app — if it is not in KV
under `monitor:`, the app must not show it. The empty state is
"No monitors confirmed", not a guess.
