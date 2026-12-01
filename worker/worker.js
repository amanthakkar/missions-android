/**
 * Missions sync relay — Cloudflare Worker (v0.5 M4).
 *
 * Plain JavaScript, no build step, Cloudflare Workers runtime APIs
 * only (fetch, KV, WebCrypto). No npm dependencies.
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
 *  - Anton calls (POST /acks, POST /regenerate-sheet): the
 *    ANTON_TOKEN secret in the `X-Anton-Token` header.
 *
 * Storage (KV namespace EVENTS_KV):
 *  - `event:<event_id>` -> the stored event JSON (dedupe by id).
 *  - `seq`             -> the server sequence counter (ordering authority).
 *  - `ack:<event_id>`  -> "1" once Anton has consumed the event.
 *  - `order:<seq>`     -> event_id, so /sync can replay new events.
 *  - `fcm:<device_token>` -> {"fcm_token": "...", "updated_at": ...}
 *    (v0.7, POST /fcm-token; read by GET /fcm-tokens, Anton only).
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

async function nextSeq(env) {
  const raw = await env.EVENTS_KV.get('seq');
  const n = (raw ? parseInt(raw, 10) : 0) + 1;
  await env.EVENTS_KV.put('seq', String(n));
  return n;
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
    const key = 'event:' + ev.event_id;
    const existing = await env.EVENTS_KV.get(key);
    if (existing) {
      duplicates.push(ev.event_id);
      continue;
    }
    seq = await nextSeq(env);
    const stored = {
      event_id: ev.event_id,
      mission_id: typeof ev.mission_id === 'number' ? ev.mission_id : 0,
      occurrence_id: ev.occurrence_id || null,
      type: ev.type || 'unknown',
      actor: ev.actor || 'user',
      client_time: ev.client_time || Date.now(),
      server_time: Date.now(),
      seq,
      payload: ev.payload || null,
    };
    await env.EVENTS_KV.put(key, JSON.stringify(stored));
    await env.EVENTS_KV.put('order:' + seq, ev.event_id);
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
  for (let s = since + 1; s <= seq; s++) {
    const id = await env.EVENTS_KV.get('order:' + s);
    if (!id) continue;
    const raw = await env.EVENTS_KV.get('event:' + id);
    if (raw) events.push(JSON.parse(raw));
  }
  // Acks: every acked event id the app has ever sent. The app marks
  // each acknowledged locally, then deletes acknowledged voice files.
  // (KV list() is paginated; acks are few — one prefix scan suffices
  // at this scale; revisit if the ack set grows past ~1000.)
  const acks = [];
  const listed = await env.EVENTS_KV.list({ prefix: 'ack:' });
  for (const k of listed.keys) acks.push(k.name.slice(4));
  return jsonResponse({ ok: true, seq, events, acks });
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
async function replay(env) {
  const missions = new Map();
  const potentials = new Map();
  const seqRaw = await env.EVENTS_KV.get('seq');
  const seq = seqRaw ? parseInt(seqRaw, 10) : 0;
  for (let s = 1; s <= seq; s++) {
    const id = await env.EVENTS_KV.get('order:' + s);
    if (!id) continue;
    const raw = await env.EVENTS_KV.get('event:' + id);
    if (!raw) continue;
    const ev = JSON.parse(raw);
    const payload = ev.payload || {};
    const potentialId =
      typeof payload === 'object' ? payload.potential_id : null;
    if (ev.type === 'potential_created' && potentialId) {
      potentials.set(potentialId, {
        potential_id: potentialId,
        title: payload.title || '',
        details: payload.details || '',
        list: payload.list || '',
        due: typeof payload.due === 'number' ? payload.due : 0,
        source: payload.source || '',
        source_ref: payload.source_ref || '',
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
    } else if (ev.mission_id) {
      const mid = String(ev.mission_id);
      if (ev.type === 'created' || ev.type === 'updated') {
        const m = missions.get(mid) || {
          mission_id: mid,
          title: '',
          due: 0,
          list: '',
          notes: '',
          status: 'active',
          revision: 0,
        };
        if (typeof payload.title === 'string') m.title = payload.title;
        if (typeof payload.due === 'number') m.due = payload.due;
        if (typeof payload.list === 'string') m.list = payload.list;
        if (typeof payload.details === 'string') m.notes = payload.details;
        if (typeof payload.notes === 'string') m.notes = payload.notes;
        m.status = 'active';
        m.revision += 1;
        missions.set(mid, m);
      } else if (ev.type === 'done' || ev.type === 'cancelled') {
        const m = missions.get(mid);
        if (m) {
          m.status = ev.type === 'done' ? 'done' : 'cancelled';
          m.revision += 1;
        }
      } else if (ev.type === 'reopened') {
        const m = missions.get(mid);
        if (m) {
          m.status = 'active';
          m.revision += 1;
        }
      }
    }
  }
  return { missions, potentials, seq };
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
      if (request.method === 'GET' && path === '/health') {
        return jsonResponse({ ok: true, service: 'missions-sync', version: '0.7' });
      }
      return jsonResponse({ ok: false, error: 'not found' }, 404);
    } catch (err) {
      return jsonResponse({ ok: false, error: String(err) }, 500);
    }
  },
};
