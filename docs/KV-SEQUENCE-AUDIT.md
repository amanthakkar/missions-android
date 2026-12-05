# KV Sequence Audit — missions-sync Worker (v0.8)

Date: 2026-12-01. Scope: `worker/worker.js` sequence allocation (`seq`
counter, `order:<seq>` index) and read consistency, plus the
rate-limit counter that uses the same pattern.

## Verdict

**KV alone is NOT safe for atomic counters under concurrent writers.
The hazard is real in this code.** Two concurrent `POST /events`
(or `POST /api/v1/events`) calls can interleave `get('seq')` →
`put('seq', …)` and lose an increment, so two events share one `seq`
and the later `order:<seq>` write overwrites the earlier one. The
earlier event then becomes invisible to any replay that walks
`order:1..seq` — exactly what `/sync` and `replay()` did before v0.8.

This is not theoretical: Cloudflare Workers run many isolates
concurrently with no locking primitive in KV, and KV has no
compare-and-swap, no atomic increment, and no transaction. The
window is small (one get→put round trip) and the app is a single
device posting mostly serially, so collisions are unlikely in
practice — but "unlikely" is not "safe", and the failure mode is
silent data loss (the API still returns 200).

## The code, precisely

`nextSeq()` (worker.js):

```js
const raw = await env.EVENTS_KV.get('seq');
const n = (raw ? parseInt(raw, 10) : 0) + 1;
await env.EVENTS_KV.put('seq', String(n));
return n;
```

Interleaving:

```
Writer A: get('seq') -> 41
Writer B: get('seq') -> 41
Writer A: put('seq', 42), put('event:A', {seq:42}), put('order:42', A)
Writer B: put('seq', 42), put('event:B', {seq:42}), put('order:42', B)
```

Result: counter ends at 42 (should be 43), `order:42` points at B,
event A is reachable only via its `event:<id>` key. An order-only
replay returns B twice-ish and never returns A. A is not deleted —
it is orphaned.

Secondary instances of the same pattern in this file:

| Site | Pattern | Consequence if it races |
|---|---|---|
| `nextSeq()` | get→put on `seq` | Duplicate seq, orphaned event (above). |
| `persistEvent()` dedupe check | get `event:<id>` → put | Two identical concurrent uploads both store; last write wins, same content — benign. |
| `checkRateLimit()` | get→put on `rl:<token>:<minute>` | Under-count under concurrency; the 60/min limit is soft, never strict. Acceptable, documented in code. |
| `handleEvents` / `handleApiV1Events` multi-put | `event:<id>` then `order:<seq>` | A crash between the two puts leaves an event with no order entry (a gap, not a duplicate). The fallback scan recovers it. |

Also relevant, but not a race: **KV is eventually consistent**.
A `put` followed immediately by a `get` from another colo can read
stale data. In practice the Worker reads its own writes promptly,
but a client must not assume a `seq` it just received is visible
to every other reader in the same millisecond. The app's polling
model (`/sync?since=<seq>`) tolerates this: a missed event shows
up on the next poll.

## Mitigation implemented in v0.8 (honest scope)

What changed, and what it does NOT do:

1. **Fallback scan in `handleSync` and `replay()`** (`listStoredEvents`,
   prefix `event:`). After the `order:1..seq` walk, both functions
   list all stored events and append any whose `event_id` the order
   walk did not already yield. A duplicate-seq orphan is therefore
   still returned by `/sync` and still folded into the
   `/missions` / `/potentials` read-models.
2. **`/sync` now reports `recovered: [event_ids]` and `gaps: [seqs]`.**
   `recovered` is non-empty exactly when the race (or a partial
   write) actually bit; `gaps` lists order slots with no entry.
   Recovered events are returned even when their `seq` is at/below
   the caller's `since` — the caller may never have seen them — so
   the app **must dedupe `/sync` events by `event_id`** (it already
   does for its own echoed uploads).
3. **Deterministic tie-break.** Events sharing a seq sort by
   `(seq, event_id)`, so every consumer sees the same order.
4. **No change to `nextSeq()` itself.** Allocating a block of
   sequence numbers per request was considered and rejected as a
   mitigation: it is still a get→put race (two writers can claim
   overlapping blocks), it wastes numbers, and it does not remove
   the duplicate-seq case — it only makes it rarer. Nothing in
   v0.8 makes the counter atomic, and this document must not be
   read as claiming otherwise.

Residual risk after v0.8:

- Two events can still share a `seq`. Consumers that assume
  `seq` is unique (e.g. "one event per seq") will see two.
- If two writers interleave so that `order:<seq>` ends up
  pointing at the event whose `event:<id>` write has not landed
  yet, a concurrent `/sync` can briefly miss both; the next poll
  recovers them via the fallback scan.
- The fallback scan is a `list()` over `event:` keys (one page,
  1000 keys by default). At this scale that is fine; past ~1000
  events it needs cursor pagination, or the scan must move into
  the Durable Object below.

## The proper fix: Durable Object single-writer

KV cannot do this correctly. The correct primitive is a Durable
Object: one instance, one event loop, transactional storage
(`ctx.storage`) with real atomicity. Smallest migration sketch:

1. **Add a DO class** (e.g. `SequenceAllocator` in `worker/do.js`,
   or in `worker.js` — Workers supports DO classes in the same
   module):
   ```js
   export class SequenceAllocator {
     constructor(state) { this.state = state; }
     async fetch(request) {
       // Single-threaded per instance: no interleave possible.
       const n = ((await this.state.storage.get('seq')) || 0) + 1;
       await this.state.storage.put('seq', n);
       return new Response(JSON.stringify({ seq: n }), {
         headers: { 'Content-Type': 'application/json' },
       });
     }
   }
   ```
   Optionally the DO owns the whole append (`event:<id>` +
   `order:<seq>` writes) instead of just the counter; then the
   multi-put partial-write case disappears too.
2. **Bind it in `wrangler.toml`:**
   ```toml
   [[durable_objects.bindings]]
   name = "SEQ_ALLOCATOR"
   class_name = "SequenceAllocator"

   [[migrations]]
   tag = "v0.9-do"
   new_classes = ["SequenceAllocator"]
   ```
3. **Migrate the counter once:** read `seq` from KV, seed the DO
   with that value (a one-off Anton call or deploy-time script).
4. **Route `nextSeq()` through the DO stub:**
   ```js
   const id = env.SEQ_ALLOCATOR.idFromName('missions-sync-seq');
   const stub = env.SEQ_ALLOCATOR.get(id);
   const { seq } = await (await stub.fetch('https://do/next')).json();
   ```
   Keep `persistEvent`'s KV event writes as-is; keep the v0.8
   fallback scan as belt-and-braces (it also covers pre-migration
   orphans).
5. **Verify:** fire N concurrent `POST /events` from the harness,
   assert N distinct seqs and zero `recovered` entries.

Cost: one DO instance, no new service, no schema change, no app
change. The rate-limit counter can stay in KV (soft limit, race
is benign there).

## What to watch

- Alert if `/sync` ever returns a non-empty `recovered` array in
  production: that is the race firing, not a bug in the scan.
  (Until the DO lands, a rare non-empty `recovered` is expected
  behaviour under concurrent uploads, not data loss.)
- After the DO migration, `recovered` should stay empty; a
  non-empty value then means a pre-migration orphan or a new bug.

---

## Addendum — v0.9: Durable Object migration implemented (Dec 4, 2026)

Implemented exactly per the sketch above, with one deliberate
strengthening: the DO increments inside `state.storage.transaction()`.
The sketch's plain get→put inside a DO handler can still interleave
at an await point; the transaction is the actual atomic primitive,
so the DO is a fix, not a narrowing of the race window.

What shipped (worker.js + wrangler.toml):

- `export class SequenceAllocator` in worker.js (same module, no new
  file): `POST /seed {seq}` sets the counter only when it is
  currently empty (never overwrites a live counter; re-seed returns
  the current value with `seeded:false`); any other fetch allocates
  the next seq inside a storage transaction.
- `wrangler.toml`: `[durable_objects]` binding `SEQ_ALLOCATOR` /
  `SequenceAllocator` + `[[migrations]]` tag `v0.9-do`,
  `new_sqlite_classes = ["SequenceAllocator"]`. Note: the audit
  sketch says `new_classes`, but the account is on a free plan and
  the deploy API rejects that with error 10097 — free plans must
  use a `new_sqlite_classes` migration. Same class, same tag, same
  transactional storage API (`state.storage.transaction()` works
  on SQLite-backed DOs).
- `nextSeq()` routes through the DO stub
  (`idFromName('missions-sync-seq')`), then best-effort writes the
  returned seq back to KV `seq` so `/sync`'s order walk and any KV
  fallback stay near-current. On DO error or a missing binding it
  falls back to the old KV get→put (dupes recovered by the v0.8
  fallback scan, unchanged).
- One-off seed route `POST /seq-seed` (Anton-authed via existing
  `isAntonAuthed`): reads KV `seq` and calls the DO's internal
  `POST /seed`. The DO's seed handler is only reachable through
  this route.
- `persistEvent`'s KV event writes unchanged; the v0.8 fallback scan
  unchanged (belt-and-braces; also covers pre-migration orphans).
- `/health` version is now `0.9`.

Verification (local node harness, stub env with in-memory KV and a
fake DO binding wrapping the real `SequenceAllocator` with a
serialised fake transaction — harness at /tmp/do-harness.mjs, not
shipped): seeded KV seq 122 → DO seeded at 122; re-seed idempotent
(`seeded:false`); 20 concurrent POST /events returned 20 distinct,
sequential seqs 123–142; GET /sync showed all 20 with
`recovered: []` and `gaps: []`; GET /missions showed no junk
mission; env without the binding fell back to the KV path (501).
Live verification after deploy: same 20-concurrent shape against
the deployed Worker (see CHANGELOG v0.9).

What to watch now: `recovered` should stay empty in production.
A non-empty value now means a pre-migration orphan or a new bug —
not the race. If the DO is ever unavailable, `nextSeq()` silently
falls back to KV; a burst of `recovered` entries after a DO outage
is the expected signature of that fallback, not data loss.
