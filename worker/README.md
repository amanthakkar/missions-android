# Missions sync relay — Cloudflare Worker (v0.9)

Plain JavaScript, no build step, Cloudflare Workers runtime APIs
only (fetch, KV, WebCrypto, Durable Objects). No npm dependencies. The Worker is the
event sequencer + durable store between the Android app and Anton:
the app POSTs outbox events, Anton consumes them and POSTs acks back,
the app polls `GET /sync` for those acks.

**Status: v0.9 deployed Dec 4, 2026** (Worker `/health` reports
0.9; the replay guard ignores title-less creates). `PRODUCER_TOKENS`
is still deliberately unset — `POST /api/v1/events` 401s every
producer until it is set, and Anton publishes through POST /events
with the device token instead (actor `anton`).

## Endpoints

| Method | Path | Auth | Purpose |
|---|---|---|---|
| POST | `/events` | Device token (header `Authorization: Bearer <token>` or `device_token` in body) | Upload event batches; dedupes by `event_id`, assigns server `seq`. 2xx = uploaded, never "processed". |
| GET | `/sync?since=<seq>` | Device token | New events + `acks` (event ids Anton consumed). v0.8 also returns `recovered` (events the order scan missed — see Sequence safety) and `gaps` (order slots with no entry). |
| POST | `/acks` | `X-Anton-Token` | Anton marks events consumed. |
| GET | `/missions` | Device token | Derived read-model (active missions, replayed from events). |
| GET | `/potentials` | Device token | Derived read-model (pending potentials). |
| POST | `/regenerate-sheet` | `X-Anton-Token` | Sheets seam (see below). |
| POST | `/voice` | Device token (Bearer header or `device_token` query param) | Upload raw audio/3gp bytes. Query: `event_id` (required, the voice_note event's client UUID), `mission_id`, `duration_sec`. 5 MB cap. → `{ok:true, event_id, bytes}`. |
| GET | `/voice/:event_id` | `X-Anton-Token` | Download stored audio bytes (`audio/3gp`); 404 when absent. |
| DELETE | `/voice/:event_id` | `X-Anton-Token` | Purge stored bytes + meta — only after Anton downloaded + acked (see Voice flow). |
| GET | `/monitors` | Device token | Monitors Anton published (Watching/Waiting view). The app must never show a monitor from any other source. |
| POST | `/monitors` | `X-Anton-Token` | Upsert one monitor (`id` required). → `{ok:true, monitor}`. |
| DELETE | `/monitors/:id` | `X-Anton-Token` | Remove one monitor. |
| POST | `/api/v1/events` | `X-Producer-Token` | Universal producer API (see below). |
| POST | `/seq-seed` | `X-Anton-Token` | v0.9 one-off migration: seed the DO counter from KV `seq`. |
| GET | `/health` | none | `{ok:true, service:"missions-sync", version:"0.9"}` |

## Storage

KV namespace `EVENTS_KV`:
- `event:<event_id>` — stored event JSON (dedupe by id).
- `seq` — server sequence counter, kept in sync from the DO (v0.9;
  the Durable Object is the ordering authority).
- `order:<seq>` — event_id, so `/sync` can replay new events.
- `ack:<event_id>` — `"1"` once Anton consumed the event.
- `voice:<event_id>` — raw voice-note audio bytes (v0.8).
- `voice-meta:<event_id>` — `{event_id, mission_id, duration_sec, bytes, content_type, received_at}` (v0.8).
- `monitor:<id>` — monitor JSON published by Anton (v0.8).
- `rl:<token>:<minute>` — per-producer rate-limit counter, 120s TTL (v0.8, best effort).

## Sequence safety (v0.9 — the race is fixed)

KV `get` → `put` is **not atomic**: two concurrent writers can
share one `seq`, and the later `order:<seq>` write hides the earlier
event from an order-only replay. v0.9 fixes it with a Durable Object
single-writer (`SequenceAllocator`, binding `SEQ_ALLOCATOR`,
migration tag `v0.9-do`): `nextSeq()` routes through the DO stub,
which increments inside a storage transaction; KV `seq` is kept in
sync best-effort. If the DO is ever unavailable, `nextSeq()` falls
back to the KV path (dupes recovered by the scan below).
`/sync` and the read-model replay ALSO scan `event:` keys and
surface anything the order walk missed (`recovered` in `/sync`) —
belt-and-braces, and it covers pre-migration orphans. `recovered`
should stay empty now; a non-empty value means a pre-migration
orphan or a new bug. Full audit + migration sketch + v0.9 addendum:
`../docs/KV-SEQUENCE-AUDIT.md`.

## Voice flow (v0.8)

1. The app records audio and POSTs the raw bytes to `/voice`
   (`Content-Type: audio/3gp`, `event_id` = the voice_note event's
   client UUID). The Worker stores bytes + meta in KV.
2. The app also uploads the `voice_uploaded` event (via `/events`
   or the universal API) so Anton knows bytes are waiting.
3. Anton downloads via `GET /voice/:event_id` (Anton token), then
   acks the event (`POST /acks`). The app sees the ack in `/sync`
   and deletes its **local** file.
4. Anton purges the KV bytes with `DELETE /voice/:event_id` — only
   after downloading + acking. KV bytes are never deleted before the
   ack; there is no auto-delete in the Worker.

## Monitors (v0.8, Watching/Waiting)

A monitor is `{id, title, expected_outcome, next_check,
external_deadline, last_status, last_verified_at, source}`.
Anton publishes one with `POST /monitors`; the app lists them with
`GET /monitors` (device token). A `monitor_updated` event through
the universal API upserts the same row. Nothing else can put a
monitor in front of the app — if it is not in KV under `monitor:`,
the app must not show it.

## Universal producer API (v0.8, `POST /api/v1/events`)

For trusted producers (e.g. the Pi) to propose/create/update
missions, monitors and context without the app. Auth is a
per-producer token in the `X-Producer-Token` header; tokens and
capabilities live in the `PRODUCER_TOKENS` secret (JSON object):

```json
{"tok123": {"producer": "pi", "capabilities": ["propose", "monitor"]}}
```

Capabilities: `propose` (creates a Potential, never a mission),
`create` (creates a mission), `monitor` (`monitor_updated`),
`context` (`context_updated` + mission lifecycle events).
Request body (JSON): `{schema_version: 1, source, source_ref, type,
event_id, mission_id?, occurrence_id?, revision?, payload?, ...}` —
`schema_version` must be 1, `source` and `source_ref` are required,
`event_id` is a required UUID (idempotency key — a duplicate
returns the original `seq` with `duplicate: true`), and `type` must
be one of: `mission_created, context_updated, reminder_rescheduled,
mission_snoozed, blocker_reported, doing_started, doing_extended,
mission_completed, mission_cancelled, potential_parked,
monitor_updated, voice_uploaded, anton_processed`. A type the
token's capabilities do not cover → 403 with a clear error.
Events are stored in the same log as `/events`, so `/sync` replays
them and `/missions` / `/potentials` / `/monitors` pick them up
(`mission_created` without a `mission_id` gets the server `seq` as
its numeric id; `potential_parked` lands as a pending potential).
Response: `{ok: true, event_id, seq, accepted_as}` where
`accepted_as` is `potential` | `mission` | `monitor` | `event`.

**Rate limit:** 60 requests/min per producer token (KV counter,
best effort — the counter itself is racy, so this is a soft limit).
Over the limit → 429 `{ok:false, error:"rate limit exceeded…",
retry_after_sec}`.

**Setting / rotating / revoking `PRODUCER_TOKENS`:**
```sh
# Set (whole JSON object, one line):
wrangler secret put PRODUCER_TOKENS
# Rotate one token: add the new token to the JSON, re-put, update the
# producer, then remove the old token and re-put again.
# Revoke: remove that token from the JSON and re-put. There is no
# per-token expiry; removal is immediate on the next request.
```
Never commit a real token to the repo; the example values in this
README and in tests are placeholders only.

## Deploy (owner steps)

1. **Connect Cloudflare.** In chat, open the Cloudflare connect link
   and authorise. Verify with `/opt/hatch/bin/cloudflare status`
   (should read `connected`).
2. **Install wrangler** (needs Node/npm on the machine that deploys):
   `npm i -g wrangler` (or `npx wrangler`).
3. **Log in:** `wrangler login` (browser OAuth).
4. **Create the KV namespace** (from `worker/`):
   `wrangler kv namespace create EVENTS_KV`
   Paste the returned `id` into `wrangler.toml` (replace
   `REPLACE_WITH_KV_NAMESPACE_ID`).
5. **Set secrets:**
   - `wrangler secret put APP_TOKENS` — comma-separated device tokens.
     The app's token is in Diagnostics (generated on first M4 run);
     add it after installing the app. Revocation = remove a token
     from this list and re-put it.
   - `wrangler secret put ANTON_TOKEN` — a long random string Anton's
     side sends as `X-Anton-Token` for `/acks` and `/regenerate-sheet`.
   - `wrangler secret put SPREADSHEET_ID` — `YOUR_SPREADSHEET_ID`
     (only needed for the Sheets seam).
   - `wrangler secret put PRODUCER_TOKENS` — (v0.8) the JSON object
     from "Universal producer API" above. Skip if no producer uses
     `/api/v1/events` yet; the endpoint returns 401 for every token
     until this secret exists.
6. **Deploy:** `wrangler deploy` — note the
   `https://missions-sync.<subdomain>.workers.dev` URL.
7. **Point the app at it:** Diagnostics → "Set Worker URL", paste the
   URL. The next app open syncs; once that first sync succeeds the
   CSV path is permanently disabled (Diagnostics shows "Worker live").
8. **Verify:** `curl https://<worker>/health` → `{"ok":true,...}`.
   Then open the app, do one tap (e.g. dismiss a potential), reopen,
   and check Diagnostics: pending events drop and the sync state
   reads "Worker live".
9. **Then lock the sheet down** (see "Sheet privacy" below) and verify
   the app still syncs and the public CSV export now fails.

## Sheets seam (`sheets.js`)

`POST /regenerate-sheet` rewrites the Missions + Potential tabs from
the replayed event read-model (§4.4: Events is the truth, the tabs
are derived). It runs **only** when the `GOOGLE_SERVICE_ACCOUNT_JSON`
secret exists; until then it returns
`{ok:true, skipped:true, reason:"no GOOGLE_SERVICE_ACCOUNT_JSON…"}` and
the Sheet mirror stays maintained by Anton's side (google_sheets
connector) while the Worker is the live sync plane.

To activate the seam:
1. In Google Cloud, create a service account, download its JSON key.
2. Share the "Missions — Anton Reminders" workbook with the service
   account's email as Editor.
3. `wrangler secret put GOOGLE_SERVICE_ACCOUNT_JSON` — paste the whole
   JSON file contents (one line).
4. `curl -X POST https://<worker>/regenerate-sheet -H "X-Anton-Token: <token>"`
   → `{ok:true, skipped:false, missions:N, potentials:M}`.

No Google credential ever lives in the APK — the service-account JSON
is a Worker secret only.

## Sheet privacy

The workbook is currently shared **anyone-with-link (reader)** — that
is what the app's legacy CSV read needs. Do NOT revoke it until the
Worker is deployed AND the app has synced through it end-to-end
(step 9 above). The exact revoke command (verified, ready to run):

```sh
/opt/hatch/bin/hatch_gws_cli drive permissions delete \
  --params '{"fileId":"YOUR_SPREADSHEET_ID","permissionId":"anyoneWithLink"}'
```

Verify after: `drive permissions list` should show only the owner
(`you@example.com`), and the public CSV export URL should
return 403/404 while the app still syncs via the Worker. User's own
access is the owner permission and is untouched by this delete.

## Smoke test (no deploy needed)

```sh
node --check worker.js && node --check sheets.js
node /tmp/worker-v08-test.mjs   # mock harness: 60 checks, in-memory KV
```
