/**
 * Missions sync relay — Cloudflare Worker (v0.9).
 *
 * Plain JavaScript, no build step, Cloudflare Workers runtime APIs
 * only (fetch, KV, WebCrypto, Durable Objects). No npm dependencies.
 *
 * What it is: the event sequencer + durable store between the
 * Android app and Anton. The app POSTs outbox events; Anton's side
 * consumes them through the mailbox and POSTs acks back; the app
 * polls GET /sync for those acks. The Worker never holds a Google
 * credential for the app — the app carries only its per-device UUID
 * token. The Google service-account credential (for the Sheets
 * regeneration seam) lives only as a Worker secret, never in the APK.
 *
 * Auth:
 *  - App calls: `Authorization: Bearer <device-token>` header AND/OR
 *    `device_token` in the POST body. The token must be in the
 *    APP_TOKENS secret (comma-separated list). Revocation = remove
 *    the token from that list (`wrangler secret put APP_TOKENS`).
 *    Raw-body calls (POST /voice) and GETs accept the token as a
 *    `device_token` query param instead of a body field.
 *  - Anton calls (POST /acks, POST /regenerate-sheet, POST /monitors,
 *    DELETE /monitors/:id, GET /voice/:event_id, DELETE /voice/:id):
 *    the ANTON_TOKEN secret in the `X-Anton-Token` header.
 *  - Producer calls (POST /api/v1/events): a per-producer token in
 *    the `X-Producer-Token` header; tokens + capabilities live in
 *    the PRODUCER_TOKENS secret (JSON object, see README).
 *
 * Storage (KV namespace EVENTS_KV):
 *  - `event:<event_id>` -> the stored event JSON (dedupe by id).
 *  - `seq`             -> the server sequence counter (ordering authority).
 *  - `ack:<event_id>`  -> "1" once Anton has consumed the event.
 *  - `order:<seq>`     -> event_id, so /sync can replay new events.
 *  - `fcm:<device_token>` -> {"fcm_token": "...", "updated_at": ...}
 *    (v0.7, POST /fcm-token; read by GET /fcm-tokens, Anton only).
 *  - `voice:<event_id>` -> raw audio bytes (v0.8, POST /voice).
 *  - `voice-meta:<event_id>` -> {event_id, mission_id, duration_sec,
 *    bytes, content_type, received_at} (v0.8).
 *  - `monitor:<id>` -> monitor JSON published by Anton (v0.8).
 *  - `rl:<token>:<minute>` -> per-producer rate-limit counter (v0.8,
 *    best effort, 120s TTL; see docs/KV-SEQUENCE-AUDIT.md).
 *
 * Endpoints:
 *  - POST /events  {device_token, events:[{event_id, mission_id,
 *    type, actor, client_time, payload}]} -> {ok, seq, accepted:[...],
 *    duplicates:[...]}. 2xx = uploaded, never "processed" (§3 R12).
 *  - GET  /sync?since=<seq> -> {seq, events:[...], acks:[...]}.
 *  - POST /acks    {event_ids:[...]} (Anton token) -> marks events acked.
 *  - GET  /missions   -> derived read-model replayed from events.
 *  - GET  /potentials -> derived read-model replayed from potential events.
 *  - POST /fcm-token {device_token, fcm_token} (app-authed) -> stores
 *    the device's FCM token for later pushes (v0.7).
 *  - GET  /fcm-tokens (Anton token) -> all registered tokens (v0.7).
 *  - POST /regenerate-sheet (Anton token) -> Sheets seam (sheets.js);
 *    no-op with {skipped:true} until GOOGLE_SERVICE_ACCOUNT_JSON exists.
 *  - POST /voice (v0.8, device token) -> store raw audio/3gp bytes
 *    under voice:<event_id> + meta; query params event_id (required),
 *    mission_id, duration_sec. 5 MB cap.
 *  - GET  /voice/:event_id (v0.8, Anton token) -> stored audio bytes.
 *  - DELETE /voice/:event_id (v0.8, Anton token) -> purge stored
 *    bytes + meta (only after Anton has downloaded + acked).
 *  - GET  /monitors (v0.8, device token) -> monitors Anton published.
 *  - POST /monitors (v0.8, Anton token) -> upsert one monitor.
 *  - DELETE /monitors/:id (v0.8, Anton token) -> remove one monitor.
 *  - POST /api/v1/events (v0.8, X-Producer-Token) -> universal
 *    producer API: capability-gated, idempotent by event_id (UUID),
 *    60 req/min per token, stored in the same event log so /sync
 *    replays it. See README + docs/KV-SEQUENCE-AUDIT.md.
 *  - POST /seq-seed (v0.9, Anton token) -> one-off migration:
 *    seeds the Durable Object counter from the KV `seq` value.
 *
 * Sequence safety (v0.9): the counter moved to a Durable Object
 * single-writer (SequenceAllocator, below; binding + migration
 * tag v0.9-do in wrangler.toml). nextSeq() routes through the DO
 * stub; the KV `seq` key is kept in sync (best effort) so /sync's
 * order walk stays current. The v0.8 fallback scan (event: keys,
 * `recovered` in /sync) stays as belt-and-braces — it also covers
 * pre-migration orphans. See docs/KV-SEQUENCE-AUDIT.md.
 *
 * Sheets seam: until the service-account secret exists, the Sheet
 * mirror is maintained by Anton's side (the google_sheets connector)
 * and the Worker remains the live sync plane. See sheets.js.
 */

import { regenerateSheet } from './sheets.js';

function jsonResponse(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { 'Content-Type': 'application/json; charset=utf-8' },
  });
}

function appTokens(env) {
  return (env.APP_TOKENS || '')
    .split(',')
    .map((t) => t.trim())
    .filter((t) => t.length > 0);
}

function bearerToken(request) {
  const h = request.headers.get('Authorization') || '';
  if (h.toLowerCase().startsWith('bearer ')) return h.slice(7).trim();
  return null;
}

function isAppAuthed(request, body, env) {
  const tokens = appTokens(env);
  if (tokens.length === 0) return false;
  const header = bearerToken(request);
  if (header && tokens.includes(header)) return true;
  if (body && body.device_token && tokens.includes(body.device_token)) return true;
  return false;
}

function isAntonAuthed(request, env) {
  if (!env.ANTON_TOKEN) return false;
  return request.headers.get('X-Anton-Token') === env.ANTON_TOKEN;
}

// --- v0.8: voice / monitors / universal API ------------------------------

/** Raw voice-note cap: 5 MiB. KV values allow up to 25 MiB. */
const MAX_VOICE_BYTES = 5 * 1024 * 1024;

/** App auth for calls with no JSON body (raw upload, GETs): Bearer
 *  header OR `device_token` query param. */
function appAuthedFromQuery(request, env) {
  const tokens = appTokens(env);
  if (tokens.length === 0) return false;
  const header = bearerToken(request);
  if (header && tokens.includes(header)) return true;
  const q = new URL(request.url).searchParams.get('device_token');
  if (q && tokens.includes(q)) return true;
  return false;
}

const UUID_RE =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Universal API (POST /api/v1/events) event types. */
const API_EVENT_TYPES = [
  'mission_created', 'context_updated', 'reminder_rescheduled',
  'mission_snoozed', 'blocker_reported', 'doing_started',
  'doing_extended', 'mission_completed', 'mission_cancelled',
  'potential_parked', 'monitor_updated', 'voice_uploaded',
  'anton_processed',
];

/**
 * Capability each API event type requires. Lifecycle events on an
 * existing mission accept "context" or "create" (a producer that can
 * create missions can also report their lifecycle); the four
 * named types are strict.
 */
const TYPE_CAPABILITIES = {
  mission_created: ['create'],
  potential_parked: ['propose'],
  monitor_updated: ['monitor'],
  context_updated: ['context'],
  reminder_rescheduled: ['context', 'create'],
  mission_snoozed: ['context', 'create'],
  blocker_reported: ['context', 'create'],
  doing_started: ['context', 'create'],
  doing_extended: ['context', 'create'],
  mission_completed: ['context', 'create'],
  mission_cancelled: ['context', 'create'],
  voice_uploaded: ['context', 'create'],
  anton_processed: ['context'],
};

function acceptedAs(type) {
  if (type === 'potential_parked') return 'potential';
  if (type === 'mission_created') return 'mission';
  if (type === 'monitor_updated') return 'monitor';
  return 'event';
}

/** PRODUCER_TOKENS env secret: JSON object mapping token ->
 *  {producer, capabilities[]}. Malformed/missing secret = no producers. */
function producerTokens(env) {
  try {
    const o = JSON.parse(env.PRODUCER_TOKENS || '{}');
    return o && typeof o === 'object' && !Array.isArray(o) ? o : {};
  } catch {
    return {};
  }
}

function producerAuth(request, env) {
  const token = request.headers.get('X-Producer-Token');
  if (!token) return null;
  const entry = producerTokens(env)[token];
  if (!entry || typeof entry !== 'object') return null;
  return {
    token,
    producer: typeof entry.producer === 'string' ? entry.producer : 'unknown',
    capabilities: Array.isArray(entry.capabilities) ? entry.capabilities : [],
  };
}

/**
 * Best-effort 60 req/min per producer token, KV counter
 * `rl:<token>:<minute>` with a 120s TTL. Best effort because the
 * counter itself is a racy KV get->put (see docs/KV-SEQUENCE-AUDIT.md):
 * under concurrency it can under-count, so this is a soft limit, not
 * a guarantee. Returns the new count.
 */
async function checkRateLimit(env, token) {
  const minute = Math.floor(Date.now() / 60000);
  const key = 'rl:' + token + ':' + minute;
  const raw = await env.EVENTS_KV.get(key);
  const n = (raw ? parseInt(raw, 10) : 0) + 1;
  await env.EVENTS_KV.put(key, String(n), { expirationTtl: 120 });
  return n;
}

/**
 * Sequence allocator — Durable Object single-writer (v0.9).
 *
 * The audit (docs/KV-SEQUENCE-AUDIT.md) prescribes a Durable
 * Object with transactional storage as the real fix for the KV
 * get→put race. One DO instance (idFromName('missions-sync-seq'))
 * owns the counter; every increment runs inside a storage
 * transaction, which is the actual atomic primitive — a plain
 * get→put pair inside a DO handler can still interleave at an
 * await point, so the transaction is what makes this a fix rather
 * than a narrowing of the race window.
 *
 * Routes:
 *  - POST /seed {seq} — one-off migration: sets the counter to
 *    `seq` only when the counter is currently empty (0 / unset);
 *    never overwrites a live counter. Idempotent: a re-seed
 *    returns the current value with seeded:false.
 *  - any other fetch — allocates the next sequence number.
 */
export class SequenceAllocator {
  constructor(state) {
    this.state = state;
  }

  async fetch(request) {
    const url = new URL(request.url);
    if (url.pathname === '/seed' && request.method === 'POST') {
      let body = {};
      try { body = await request.json(); } catch { /* ignore */ }
      const seed = parseInt(body.seq, 10);
      if (!Number.isFinite(seed) || seed < 0) {
        return jsonResponse(
          { ok: false, error: 'seq must be a non-negative integer' }, 400);
      }
      const result = await this.state.storage.transaction(async (txn) => {
        const cur = (await txn.get('seq')) || 0;
        if (cur > 0) return { ok: true, seq: cur, seeded: false };
        await txn.put('seq', seed);
        return { ok: true, seq: seed, seeded: true };
      });
      return jsonResponse(result);
    }
    // Default: allocate the next sequence number, atomically.
    const seq = await this.state.storage.transaction(async (txn) => {
      const n = ((await txn.get('seq')) || 0) + 1;
      await txn.put('seq', n);
      return n;
    });
    return jsonResponse({ seq });
  }
}

/**
 * Allocate the next server sequence number (v0.9: Durable Object
 * single-writer; see docs/KV-SEQUENCE-AUDIT.md).
 *
 * The DO owns the counter. The KV `seq` key is kept in sync
 * (best effort) so /sync's order walk and the pre-DO fallback
 * stay near-current. If the DO binding is absent (local dev
 * without the binding) or the stub call fails, fall back to the
 * old KV get→put — events still flow, and the v0.8 fallback scan
 * in handleSync/replay recovers any duplicate.
 */
async function nextSeq(env) {
  if (env.SEQ_ALLOCATOR) {
    try {
      const id = env.SEQ_ALLOCATOR.idFromName('missions-sync-seq');
      const stub = env.SEQ_ALLOCATOR.get(id);
      const res = await stub.fetch('https://do/next');
      if (res.ok) {
        const { seq } = await res.json();
        try {
          await env.EVENTS_KV.put('seq', String(seq));
        } catch {
          // KV sync is best effort; the DO is the authority.
        }
        return seq;
      }
    } catch (e) {
      // Fall through to the KV path below.
    }
  }
  const raw = await env.EVENTS_KV.get('seq');
  const n = (raw ? parseInt(raw, 10) : 0) + 1;
  await env.EVENTS_KV.put('seq', String(n));
  return n;
}

/**
 * Shared event store for /events and /api/v1/events: dedupe by
 * event_id, assign a server seq, write event:<id> + order:<seq>.
 * `preSeq` lets the API handler pre-allocate a seq (used as the
 * mission_id for a producer-created mission that supplied none).
 * The dedupe check-then-put is itself racy under exact-duplicate
 * concurrency (last write wins, same content) — acceptable for
 * idempotency, documented in docs/KV-SEQUENCE-AUDIT.md.
 */
async function persistEvent(env, fields, preSeq = null) {
  const key = 'event:' + fields.event_id;
  const existing = await env.EVENTS_KV.get(key);
  if (existing) {
    const prev = JSON.parse(existing);
    return { duplicate: true, seq: prev.seq, stored: prev };
  }
  const seq = preSeq === null ? await nextSeq(env) : preSeq;
  const stored = {
    event_id: fields.event_id,
    mission_id: fields.mission_id === undefined ? 0 : fields.mission_id,
    occurrence_id: fields.occurrence_id || null,
    type: fields.type || 'unknown',
    actor: fields.actor || 'aman',
    client_time: fields.client_time || Date.now(),
    server_time: Date.now(),
    seq,
    payload: fields.payload === undefined ? null : fields.payload,
  };
  if (fields.source) stored.source = fields.source;
  if (fields.source_ref) stored.source_ref = fields.source_ref;
  if (fields.producer) stored.producer = fields.producer;
  if (fields.revision !== undefined) stored.revision = fields.revision;
  await env.EVENTS_KV.put(key, JSON.stringify(stored));
  await env.EVENTS_KV.put('order:' + seq, fields.event_id);
  return { duplicate: false, seq, stored };
}

/**
 * All stored events, sorted by (seq, event_id). Used as the fallback
 * scan when the order:<seq> walk misses events (duplicate-seq race).
 * KV list() is paginated (1000 keys/page by default); at this scale
 * one page suffices — revisit if the event log grows past ~1000.
 */
async function listStoredEvents(env) {
  const listed = await env.EVENTS_KV.list({ prefix: 'event:' });
  const out = [];
  for (const k of listed.keys) {
    const raw = await env.EVENTS_KV.get(k.name);
    if (!raw) continue;
    try {
      out.push(JSON.parse(raw));
    } catch {
      // Corrupt row: skip, never fail the scan.
    }
  }
  out.sort((a, b) => (a.seq - b.seq) || (a.event_id < b.event_id ? -1 : 1));
  return out;
}

async function handleEvents(request, env) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ ok: false, error: 'invalid JSON' }, 400);
  }
  if (!isAppAuthed(request, body, env)) {
    return jsonResponse({ ok: false, error: 'unauthorized device token' }, 401);
  }
  if (!Array.isArray(body.events)) {
    return jsonResponse({ ok: false, error: 'events must be an array' }, 400);
  }
  const accepted = [];
  const duplicates = [];
  let seq = parseInt((await env.EVENTS_KV.get('seq')) || '0', 10);
  for (const ev of body.events) {
    if (!ev || typeof ev.event_id !== 'string' || !ev.event_id) {
      continue; // malformed event: skipped, never stored half-way
    }
    const res = await persistEvent(env, {
      event_id: ev.event_id,
      mission_id: typeof ev.mission_id === 'number' ? ev.mission_id : 0,
      occurrence_id: ev.occurrence_id || null,
      type: ev.type || 'unknown',
      actor: ev.actor || 'aman',
      client_time: ev.client_time || Date.now(),
      payload: ev.payload || null,
    });
    if (res.duplicate) {
      duplicates.push(ev.event_id);
      continue;
    }
    seq = res.seq;
    accepted.push(ev.event_id);
  }
  return jsonResponse({ ok: true, seq, accepted, duplicates });
}

async function handleSync(request, env) {
  if (!isAppAuthed(request, null, env)) {
    return jsonResponse({ ok: false, error: 'unauthorized device token' }, 401);
  }
  const url = new URL(request.url);
  const since = parseInt(url.searchParams.get('since') || '0', 10) || 0;
  const seqRaw = await env.EVENTS_KV.get('seq');
  const seq = seqRaw ? parseInt(seqRaw, 10) : 0;
  // Events new since the caller's seq (remote events for the app,
  // e.g. missions Anton created — currently only Anton-side events
  // land here; app-originated events are echoed back only if the
  // caller missed its own upload ack).
  const events = [];
  const seen = new Set();
  const gaps = [];
  for (let s = since + 1; s <= seq; s++) {
    const id = await env.EVENTS_KV.get('order:' + s);
    if (!id) {
      gaps.push(s);
      continue;
    }
    const raw = await env.EVENTS_KV.get('event:' + id);
    if (raw) {
      events.push(JSON.parse(raw));
      seen.add(id);
    }
  }
  // Fallback (v0.8, see docs/KV-SEQUENCE-AUDIT.md): the order scan
  // above misses any event whose seq was shared with another event
  // by the duplicate-seq race — its event:<id> row still exists.
  // Recover those rows so no event is ever invisible to replay.
  // Recovered events are returned even when their seq is at/below
  // `since` (the caller may never have seen them); the app dedupes
  // by event_id, as it already does for its own echoed uploads.
  const recovered = [];
  for (const ev of await listStoredEvents(env)) {
    if (ev.seq <= seq && !seen.has(ev.event_id)) {
      events.push(ev);
      seen.add(ev.event_id);
      recovered.push(ev.event_id);
    }
  }
  events.sort((a, b) => (a.seq - b.seq) || (a.event_id < b.event_id ? -1 : 1));
  // Acks: every acked event id the app has ever sent. The app marks
  // each acknowledged locally, then deletes acknowledged voice files.
  // (KV list() is paginated; acks are few — one prefix scan suffices
  // at this scale; revisit if the ack set grows past ~1000.)
  const acks = [];
  const listed = await env.EVENTS_KV.list({ prefix: 'ack:' });
  for (const k of listed.keys) acks.push(k.name.slice(4));
  return jsonResponse({ ok: true, seq, events, acks, recovered, gaps });
}

/**
 * v0.7: register a device's FCM token. App-authed (device token in
 * the body, like /events). One KV row per device, overwritten on
 * rotation — the latest token always wins. The token itself is
 * only ever listed to Anton (GET /fcm-tokens).
 */
async function handleFcmToken(request, env) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ ok: false, error: 'invalid JSON' }, 400);
  }
  if (!isAppAuthed(request, body, env)) {
    return jsonResponse({ ok: false, error: 'unauthorized device token' }, 401);
  }
  if (!body.device_token || typeof body.fcm_token !== 'string'
      || !body.fcm_token) {
    return jsonResponse({ ok: false, error: 'device_token + fcm_token required' }, 400);
  }
  await env.EVENTS_KV.put(
    'fcm:' + body.device_token,
    JSON.stringify({ fcm_token: body.fcm_token, updated_at: Date.now() }),
  );
  return jsonResponse({ ok: true, registered: true });
}

async function handleFcmTokens(request, env) {
  if (!isAntonAuthed(request, env)) {
    return jsonResponse({ ok: false, error: 'unauthorized' }, 401);
  }
  const tokens = [];
  const listed = await env.EVENTS_KV.list({ prefix: 'fcm:' });
  for (const k of listed.keys) {
    const raw = await env.EVENTS_KV.get(k.name);
    if (!raw) continue;
    try {
      const row = JSON.parse(raw);
      tokens.push({
        device_token: k.name.slice(4),
        fcm_token: row.fcm_token,
        updated_at: row.updated_at || 0,
      });
    } catch {
      // Corrupt row: skip, never fail the list.
    }
  }
  return jsonResponse({ ok: true, tokens });
}

async function handleAcks(request, env) {
  if (!isAntonAuthed(request, env)) {
    return jsonResponse({ ok: false, error: 'unauthorized' }, 401);
  }
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ ok: false, error: 'invalid JSON' }, 400);
  }
  if (!Array.isArray(body.event_ids)) {
    return jsonResponse({ ok: false, error: 'event_ids must be an array' }, 400);
  }
  for (const id of body.event_ids) {
    if (typeof id === 'string' && id) {
      await env.EVENTS_KV.put('ack:' + id, '1');
    }
  }
  return jsonResponse({ ok: true, acked: body.event_ids.length });
}

/**
 * Replay events into a read-model. Missions: created/updated/done/
 * reopened/snoozed/cancelled keyed by mission_id; the latest event
 * wins by server seq (events are replayed in seq order). Potentials:
 * potential_created/converted/deleted/restored keyed by the
 * potential_id inside the payload.
 */
/**
 * Copy the known mission fields out of an event payload into a
 * read-model mission. Only fields present in the payload are
 * touched, so partial updates (e.g. context_updated) never blank
 * fields they did not carry.
 */
function applyMissionPayload(m, payload) {
  if (!payload || typeof payload !== 'object') return;
  if (typeof payload.title === 'string') m.title = payload.title;
  if (typeof payload.due === 'number') m.due = payload.due;
  if (typeof payload.list === 'string') m.list = payload.list;
  if (typeof payload.details === 'string') m.notes = payload.details;
  if (typeof payload.notes === 'string') m.notes = payload.notes;
  if (typeof payload.due !== 'number'
      && typeof payload.hard_deadline_at === 'string') {
    const parsed = Date.parse(payload.hard_deadline_at);
    if (!Number.isNaN(parsed)) m.due = parsed;
  }
  for (const f of ['hard_deadline_at', 'first_reminder_at',
    'next_reminder_at', 'window_start', 'window_end', 'timezone',
    'estimated_minutes', 'effort', 'escalation']) {
    if (payload[f] !== undefined) m[f] = payload[f];
  }
}

async function replay(env) {
  const missions = new Map();
  const potentials = new Map();
  const seqRaw = await env.EVENTS_KV.get('seq');
  const seq = seqRaw ? parseInt(seqRaw, 10) : 0;
  const events = [];
  const seen = new Set();
  for (let s = 1; s <= seq; s++) {
    const id = await env.EVENTS_KV.get('order:' + s);
    if (!id) continue;
    const raw = await env.EVENTS_KV.get('event:' + id);
    if (!raw) continue;
    try {
      const ev = JSON.parse(raw);
      events.push(ev);
      seen.add(ev.event_id);
    } catch {
      // Corrupt row: skip, never fail the replay.
    }
  }
  // Fallback (v0.8, see docs/KV-SEQUENCE-AUDIT.md): recover any
  // stored event the order scan missed (duplicate-seq race).
  for (const ev of await listStoredEvents(env)) {
    if (ev.seq <= seq && !seen.has(ev.event_id)) {
      events.push(ev);
      seen.add(ev.event_id);
    }
  }
  events.sort((a, b) => (a.seq - b.seq) || (a.event_id < b.event_id ? -1 : 1));
  for (const ev of events) {
    const payload = ev.payload || {};
    const potentialId =
      typeof payload === 'object'
        ? (payload.potential_id || (ev.type === 'potential_parked' ? ev.event_id : null))
        : null;
    if ((ev.type === 'potential_created' || ev.type === 'potential_parked')
        && potentialId) {
      potentials.set(potentialId, {
        potential_id: potentialId,
        title: payload.title || '',
        details: payload.details || '',
        list: payload.list || '',
        due: typeof payload.due === 'number' ? payload.due : 0,
        source: payload.source || ev.source || '',
        source_ref: payload.source_ref || ev.source_ref || '',
        state: 'pending',
        revision: 1,
        created_at: ev.server_time,
      });
    } else if (ev.type === 'potential_converted' && potentialId) {
      const p = potentials.get(potentialId);
      if (p) {
        p.state = 'converted';
        p.revision += 1;
      }
    } else if (ev.type === 'potential_deleted' && potentialId) {
      const p = potentials.get(potentialId);
      if (p) {
        p.state =
          payload.reason === 'already-done' ? 'dismissed-done' : 'dismissed-not-doing';
        p.revision += 1;
      }
    } else if (ev.type === 'potential_restored' && potentialId) {
      const p = potentials.get(potentialId);
      if (p) {
        p.state = 'pending';
        p.revision += 1;
      }
    } else if (ev.type === 'potential_updated' && potentialId) {
      const p = potentials.get(potentialId);
      if (p) {
        if (typeof payload.title === 'string') p.title = payload.title;
        if (typeof payload.details === 'string') p.details = payload.details;
        if (typeof payload.due === 'number') p.due = payload.due;
        p.revision += 1;
      }
    } else if (ev.type === 'monitor_updated' || ev.type === 'anton_processed') {
      // Not part of the mission/potential read-models: monitors live
      // in monitor:<id> rows; anton_processed is a processing marker.
      continue;
    } else if (ev.mission_id) {
      const mid = String(ev.mission_id);
      if (ev.type === 'created' || ev.type === 'updated'
          || ev.type === 'mission_created') {
        // v0.8.1: a create with no title must not create a read-model
        // row. The app's own `created` events carry null payloads,
        // and every mission it imports re-uploads a null-payload
        // `created` echo (actor "sheet-edit") — before this guard
        // those echoes landed in GET /missions as empty-title rows,
        // which the app then imported as blank missions (one more
        // per open). A title-less event for a mission that already
        // exists still applies as a partial update; only the
        // create-a-row-from-nothing case is skipped.
        const hasTitle = payload && typeof payload.title === 'string'
            && payload.title.trim() !== '';
        if (!missions.has(mid) && !hasTitle) continue;
        const m = missions.get(mid) || {
          mission_id: mid,
          title: '',
          due: 0,
          list: '',
          notes: '',
          status: 'active',
          revision: 0,
        };
        applyMissionPayload(m, payload);
        m.status = 'active';
        m.revision += 1;
        missions.set(mid, m);
      } else if (ev.type === 'done' || ev.type === 'cancelled'
          || ev.type === 'mission_completed'
          || ev.type === 'mission_cancelled') {
        const m = missions.get(mid);
        if (m) {
          m.status = (ev.type === 'done' || ev.type === 'mission_completed')
            ? 'done' : 'cancelled';
          m.revision += 1;
        }
      } else if (ev.type === 'reopened') {
        const m = missions.get(mid);
        if (m) {
          m.status = 'active';
          m.revision += 1;
        }
      } else if (ev.type === 'context_updated'
          || ev.type === 'reminder_rescheduled'
          || ev.type === 'mission_snoozed'
          || ev.type === 'blocker_reported'
          || ev.type === 'doing_started'
          || ev.type === 'doing_extended'
          || ev.type === 'voice_uploaded') {
        // Lifecycle/context updates on an existing mission: apply
        // any fields carried, keep status, bump revision. A context
        // event for a mission that does not exist yet creates nothing.
        const m = missions.get(mid);
        if (m) {
          applyMissionPayload(m, payload);
          m.revision += 1;
        }
      }
    }
  }
  return { missions, potentials, seq };
}

// --- v0.8: voice notes ----------------------------------------------------

/**
 * POST /voice — app uploads raw audio bytes (Content-Type audio/3gp).
 * Auth: device token, Bearer header OR `device_token` query param
 * (the body is raw bytes, so there is no body field to carry it).
 * Query: event_id (required — the voice_note event's client UUID),
 * mission_id + duration_sec (optional). Bytes go to voice:<event_id>,
 * meta JSON to voice-meta:<event_id>. 5 MB cap.
 */
async function handleVoiceUpload(request, env) {
  if (!appAuthedFromQuery(request, env)) {
    return jsonResponse({ ok: false, error: 'unauthorized device token' }, 401);
  }
  const url = new URL(request.url);
  const eventId = url.searchParams.get('event_id');
  if (!eventId) {
    return jsonResponse({ ok: false, error: 'event_id query param is required' }, 400);
  }
  const declared = request.headers.get('Content-Length');
  if (declared && parseInt(declared, 10) > MAX_VOICE_BYTES) {
    return jsonResponse({ ok: false, error: 'voice note exceeds 5 MB limit' }, 413);
  }
  const buf = await request.arrayBuffer();
  if (buf.byteLength > MAX_VOICE_BYTES) {
    return jsonResponse({ ok: false, error: 'voice note exceeds 5 MB limit' }, 413);
  }
  if (buf.byteLength === 0) {
    return jsonResponse({ ok: false, error: 'empty voice note' }, 400);
  }
  const durationRaw = url.searchParams.get('duration_sec');
  const durationSec = durationRaw === null ? null : parseInt(durationRaw, 10);
  const meta = {
    event_id: eventId,
    mission_id: url.searchParams.get('mission_id'),
    duration_sec: Number.isNaN(durationSec) ? null : durationSec,
    bytes: buf.byteLength,
    content_type: request.headers.get('Content-Type') || 'audio/3gp',
    received_at: Date.now(),
  };
  await env.EVENTS_KV.put('voice:' + eventId, buf);
  await env.EVENTS_KV.put('voice-meta:' + eventId, JSON.stringify(meta));
  return jsonResponse({ ok: true, event_id: eventId, bytes: buf.byteLength });
}

/** GET /voice/:event_id — Anton downloads the stored bytes. */
async function handleVoiceDownload(request, env, eventId) {
  if (!isAntonAuthed(request, env)) {
    return jsonResponse({ ok: false, error: 'unauthorized' }, 401);
  }
  const buf = await env.EVENTS_KV.get('voice:' + eventId, 'arrayBuffer');
  if (!buf) {
    return jsonResponse({ ok: false, error: 'voice note not found' }, 404);
  }
  return new Response(buf, {
    status: 200,
    headers: { 'Content-Type': 'audio/3gp' },
  });
}

/**
 * DELETE /voice/:event_id — Anton purges stored bytes + meta.
 * Only ever called after Anton has downloaded the bytes AND acked
 * the voice_uploaded event; the app keeps its local file until it
 * sees that ack in /sync. (v0.8 extra, not in the app contract —
 * it is the operable end of the documented voice-bytes lifecycle.)
 */
async function handleVoiceDelete(request, env, eventId) {
  if (!isAntonAuthed(request, env)) {
    return jsonResponse({ ok: false, error: 'unauthorized' }, 401);
  }
  await env.EVENTS_KV.delete('voice:' + eventId);
  await env.EVENTS_KV.delete('voice-meta:' + eventId);
  return jsonResponse({ ok: true, deleted: eventId });
}

// --- v0.8: monitors (Watching/Waiting) -------------------------------------

const MONITOR_FIELDS = [
  'id', 'title', 'expected_outcome', 'next_check', 'external_deadline',
  'last_status', 'last_verified_at', 'source',
];

function normalizeMonitor(body) {
  const m = { id: String(body.id) };
  for (const f of MONITOR_FIELDS.slice(1)) {
    m[f] = body[f] === undefined || body[f] === null ? null : body[f];
  }
  return m;
}

/**
 * GET /monitors — device-token authed. Returns ONLY monitors Anton
 * published here (POST /monitors or a monitor_updated API event).
 * The app must never show a monitor from any other source.
 */
async function handleMonitorsList(request, env) {
  if (!appAuthedFromQuery(request, env)) {
    return jsonResponse({ ok: false, error: 'unauthorized device token' }, 401);
  }
  const listed = await env.EVENTS_KV.list({ prefix: 'monitor:' });
  const monitors = [];
  for (const k of listed.keys) {
    const raw = await env.EVENTS_KV.get(k.name);
    if (!raw) continue;
    try {
      monitors.push(JSON.parse(raw));
    } catch {
      // Corrupt row: skip, never fail the list.
    }
  }
  monitors.sort((a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
  return jsonResponse({ ok: true, monitors });
}

/** POST /monitors — Anton upserts one monitor (id required). */
async function handleMonitorsPublish(request, env) {
  if (!isAntonAuthed(request, env)) {
    return jsonResponse({ ok: false, error: 'unauthorized' }, 401);
  }
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ ok: false, error: 'invalid JSON' }, 400);
  }
  if (!body || typeof body.id !== 'string' || !body.id) {
    return jsonResponse({ ok: false, error: 'id is required' }, 400);
  }
  const monitor = normalizeMonitor(body);
  await env.EVENTS_KV.put('monitor:' + monitor.id, JSON.stringify(monitor));
  return jsonResponse({ ok: true, monitor });
}

/** DELETE /monitors/:id — Anton removes one monitor. */
async function handleMonitorsDelete(request, env, id) {
  if (!isAntonAuthed(request, env)) {
    return jsonResponse({ ok: false, error: 'unauthorized' }, 401);
  }
  await env.EVENTS_KV.delete('monitor:' + id);
  return jsonResponse({ ok: true, deleted: id });
}

// --- v0.8: universal producer API ------------------------------------------

const RATE_LIMIT_PER_MINUTE = 60;

/**
 * POST /api/v1/events — producer-token authed universal API.
 * Body: {schema_version:1, source, source_ref, type, event_id (UUID),
 * mission_id?, occurrence_id?, revision?, payload?, ...mission fields}.
 * - "propose" creates a Potential, never a mission (potential_parked).
 * - "create" creates a mission (mission_created; a missing mission_id
 *   is assigned the server seq, so it stays numeric for the app).
 * - "monitor" upserts a monitor row from the payload (monitor_updated).
 * - "context" updates an existing mission (context_updated + lifecycle).
 * Stored in the same event log as /events, so /sync replays it and
 * the read-models pick it up. Idempotent by event_id: a duplicate
 * returns the original seq with duplicate:true.
 */
async function handleApiV1Events(request, env) {
  const auth = producerAuth(request, env);
  if (!auth) {
    return jsonResponse({ ok: false, error: 'unknown or missing producer token' }, 401);
  }
  const count = await checkRateLimit(env, auth.token);
  if (count > RATE_LIMIT_PER_MINUTE) {
    const retryAfter = 60 - Math.floor((Date.now() / 1000) % 60);
    return jsonResponse(
      {
        ok: false,
        error: 'rate limit exceeded: 60 requests/min per producer token',
        retry_after_sec: retryAfter,
      },
      429,
    );
  }
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ ok: false, error: 'invalid JSON' }, 400);
  }
  if (!body || body.schema_version !== 1) {
    return jsonResponse({ ok: false, error: 'schema_version must be 1' }, 400);
  }
  if (typeof body.source !== 'string' || !body.source) {
    return jsonResponse({ ok: false, error: 'source is required' }, 400);
  }
  if (typeof body.source_ref !== 'string' || !body.source_ref) {
    return jsonResponse({ ok: false, error: 'source_ref is required' }, 400);
  }
  if (typeof body.event_id !== 'string' || !UUID_RE.test(body.event_id)) {
    return jsonResponse({ ok: false, error: 'event_id (UUID) is required' }, 400);
  }
  if (typeof body.type !== 'string' || !API_EVENT_TYPES.includes(body.type)) {
    return jsonResponse(
      { ok: false, error: 'type must be one of: ' + API_EVENT_TYPES.join(', ') },
      400,
    );
  }
  const required = TYPE_CAPABILITIES[body.type];
  if (!required.some((c) => auth.capabilities.includes(c))) {
    return jsonResponse(
      {
        ok: false,
        error: 'capability required: ' + required.join(' or ')
          + ' (producer "' + auth.producer + '" has: '
          + (auth.capabilities.join(', ') || 'none') + ')',
      },
      403,
    );
  }
  const accepted = acceptedAs(body.type);
  // Idempotency: return the original seq, do not store twice.
  const prior = await env.EVENTS_KV.get('event:' + body.event_id);
  if (prior) {
    const prev = JSON.parse(prior);
    return jsonResponse({
      ok: true, event_id: body.event_id, seq: prev.seq,
      accepted_as: accepted, duplicate: true,
    });
  }
  const payload = body.payload && typeof body.payload === 'object'
    ? { ...body.payload } : {};
  if (body.type === 'mission_created') {
    // Mission fields may arrive top-level or inside payload.
    for (const f of ['title', 'hard_deadline_at', 'first_reminder_at',
      'next_reminder_at', 'window_start', 'window_end', 'timezone',
      'estimated_minutes', 'effort', 'escalation', 'due', 'list',
      'details', 'notes']) {
      if (body[f] !== undefined && payload[f] === undefined) payload[f] = body[f];
    }
  }
  if (body.type === 'potential_parked') {
    if (!payload.potential_id) payload.potential_id = body.event_id;
    if (!payload.title && typeof body.title === 'string') payload.title = body.title;
    if (!payload.details && typeof body.details === 'string') payload.details = body.details;
    if (!payload.list && typeof body.list === 'string') payload.list = body.list;
    if (payload.due === undefined && typeof body.due === 'number') payload.due = body.due;
    payload.source = body.source;
    payload.source_ref = body.source_ref;
  }
  // A producer-created mission with no mission_id gets the server
  // seq as its (numeric) mission_id — pre-allocated so the stored
  // event and the read-model agree.
  let preSeq = null;
  let missionId = body.mission_id;
  if (body.type === 'mission_created'
      && (missionId === undefined || missionId === null || missionId === '')) {
    preSeq = await nextSeq(env);
    missionId = preSeq;
  }
  const res = await persistEvent(env, {
    event_id: body.event_id,
    mission_id: missionId,
    occurrence_id: body.occurrence_id || null,
    type: body.type,
    actor: body.actor || ('producer:' + auth.producer),
    client_time: body.client_time || Date.now(),
    payload,
    source: body.source,
    source_ref: body.source_ref,
    producer: auth.producer,
    revision: body.revision,
  }, preSeq);
  if (res.duplicate) {
    return jsonResponse({
      ok: true, event_id: body.event_id, seq: res.seq,
      accepted_as: accepted, duplicate: true,
    });
  }
  // monitor_updated also maintains the monitor read row the app lists.
  if (body.type === 'monitor_updated') {
    const monitorId = payload.monitor_id || payload.id;
    if (typeof monitorId === 'string' && monitorId) {
      const monitor = normalizeMonitor({
        id: monitorId,
        title: payload.title,
        expected_outcome: payload.expected_outcome,
        next_check: payload.next_check,
        external_deadline: payload.external_deadline,
        last_status: payload.last_status !== undefined
          ? payload.last_status : (payload.status || 'updated'),
        last_verified_at: payload.last_verified_at !== undefined
          ? payload.last_verified_at : Date.now(),
        source: payload.source || body.source,
      });
      await env.EVENTS_KV.put('monitor:' + monitor.id, JSON.stringify(monitor));
    }
  }
  return jsonResponse({
    ok: true, event_id: body.event_id, seq: res.seq, accepted_as: accepted,
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const path = url.pathname;
    try {
      if (request.method === 'POST' && path === '/events') {
        return await handleEvents(request, env);
      }
      if (request.method === 'GET' && path === '/sync') {
        return await handleSync(request, env);
      }
      if (request.method === 'POST' && path === '/fcm-token') {
        return await handleFcmToken(request, env);
      }
      if (request.method === 'GET' && path === '/fcm-tokens') {
        return await handleFcmTokens(request, env);
      }
      if (request.method === 'POST' && path === '/acks') {
        return await handleAcks(request, env);
      }
      if (request.method === 'GET' && path === '/missions') {
        if (!isAppAuthed(request, null, env)) {
          return jsonResponse({ ok: false, error: 'unauthorized device token' }, 401);
        }
        const { missions } = await replay(env);
        return jsonResponse({
          ok: true,
          missions: [...missions.values()].filter((m) => m.status === 'active'),
        });
      }
      if (request.method === 'GET' && path === '/potentials') {
        if (!isAppAuthed(request, null, env)) {
          return jsonResponse({ ok: false, error: 'unauthorized device token' }, 401);
        }
        const { potentials } = await replay(env);
        return jsonResponse({
          ok: true,
          potentials: [...potentials.values()].filter((p) => p.state === 'pending'),
        });
      }
      if (request.method === 'POST' && path === '/regenerate-sheet') {
        if (!isAntonAuthed(request, env)) {
          return jsonResponse({ ok: false, error: 'unauthorized' }, 401);
        }
        const { missions, potentials } = await replay(env);
        const result = await regenerateSheet(env, {
          missions: [...missions.values()],
          potentials: [...potentials.values()],
        });
        return jsonResponse(result);
      }
      if (request.method === 'POST' && path === '/voice') {
        return await handleVoiceUpload(request, env);
      }
      if (request.method === 'GET' && path.startsWith('/voice/')) {
        return await handleVoiceDownload(
          request, env, decodeURIComponent(path.slice('/voice/'.length)),
        );
      }
      if (request.method === 'DELETE' && path.startsWith('/voice/')) {
        return await handleVoiceDelete(
          request, env, decodeURIComponent(path.slice('/voice/'.length)),
        );
      }
      if (request.method === 'GET' && path === '/monitors') {
        return await handleMonitorsList(request, env);
      }
      if (request.method === 'POST' && path === '/monitors') {
        return await handleMonitorsPublish(request, env);
      }
      if (request.method === 'DELETE' && path.startsWith('/monitors/')) {
        return await handleMonitorsDelete(
          request, env, decodeURIComponent(path.slice('/monitors/'.length)),
        );
      }
      if (request.method === 'POST' && path === '/api/v1/events') {
        return await handleApiV1Events(request, env);
      }
      if (request.method === 'POST' && path === '/seq-seed') {
        // v0.9 one-off migration: seed the Durable Object counter
        // from the KV `seq` value so sequence numbers continue
        // without reuse. Anton-authed only; the DO seed handler
        // sets the counter only when it is currently empty, so a
        // re-run is safe (returns the live counter, seeded:false).
        if (!isAntonAuthed(request, env)) {
          return jsonResponse({ ok: false, error: 'unauthorized' }, 401);
        }
        if (!env.SEQ_ALLOCATOR) {
          return jsonResponse(
            { ok: false, error: 'no SEQ_ALLOCATOR binding' }, 500);
        }
        const kvSeq = parseInt((await env.EVENTS_KV.get('seq')) || '0', 10) || 0;
        const id = env.SEQ_ALLOCATOR.idFromName('missions-sync-seq');
        const stub = env.SEQ_ALLOCATOR.get(id);
        const res = await stub.fetch('https://do/seed', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ seq: kvSeq }),
        });
        const out = await res.json();
        return jsonResponse({ ok: true, kvSeq, ...out });
      }
      if (request.method === 'GET' && path === '/health') {
        return jsonResponse({ ok: true, service: 'missions-sync', version: '0.9' });
      }
      return jsonResponse({ ok: false, error: 'not found' }, 404);
    } catch (err) {
      return jsonResponse({ ok: false, error: String(err) }, 500);
    }
  },
};
