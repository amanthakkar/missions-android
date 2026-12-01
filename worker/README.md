# Missions sync relay — Cloudflare Worker (v0.5 M4)

Plain JavaScript, no build step, Cloudflare Workers runtime APIs
only (fetch, KV, WebCrypto). No npm dependencies. The Worker is the
event sequencer + durable store between the Android app and Anton:
the app POSTs outbox events, Anton consumes them and POSTs acks back,
the app polls `GET /sync` for those acks.

**Status: code-complete, NOT deployed.** The Cloudflare connector on
this VM is `not_connected`, and there is no wrangler binary here.
Deployment needs the owner (exact steps below). The app keeps its
legacy sheet CSV read until a Worker URL is set AND the first Worker
sync succeeds — so nothing breaks while deployment is pending.

## Endpoints

| Method | Path | Auth | Purpose |
|---|---|---|---|
| POST | `/events` | Device token (header `Authorization: Bearer <token>` or `device_token` in body) | Upload event batches; dedupes by `event_id`, assigns server `seq`. 2xx = uploaded, never "processed". |
| GET | `/sync?since=<seq>` | Device token | New events + `acks` (event ids Anton consumed). |
| POST | `/acks` | `X-Anton-Token` | Anton marks events consumed. |
| GET | `/missions` | Device token | Derived read-model (active missions, replayed from events). |
| GET | `/potentials` | Device token | Derived read-model (pending potentials). |
| POST | `/regenerate-sheet` | `X-Anton-Token` | Sheets seam (see below). |
| GET | `/health` | none | `{ok:true, service:"missions-sync", version:"0.5-m4"}` |

## Storage

KV namespace `EVENTS_KV`:
- `event:<event_id>` — stored event JSON (dedupe by id).
- `seq` — server sequence counter (ordering authority).
- `order:<seq>` — event_id, so `/sync` can replay new events.
- `ack:<event_id>` — `"1"` once Anton consumed the event.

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
```
