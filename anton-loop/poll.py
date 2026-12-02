#!/usr/bin/env python3
"""Anton-side Missions loop poller (v0.8.1).

Polls the missions-sync Worker for app events, turns them into
Anton-side actions, and acks them back. The other half of the loop
(Anton -> app) is publish.py in the same directory.

  GET /sync?since=<cursor>   (device token, Bearer)
  POST /acks                 (X-Anton-Token, only for events actually
                              processed -- ack is NEVER a receipt for
                              a bare HTTP 200)
  GET /voice/:id / DELETE /voice/:id   (X-Anton-Token)
  GET /fcm-tokens            (X-Anton-Token, watch for registration)

State (NOT in the repo): ~/.missions-sync/anton-loop-state.json
  {last_seq, processed: {event_id: {seq, type, outcome}},
   potentials: {potential_id: {state, reason, at}},
   blocked_voice: {event_id: {reason, at}},
   snooze_counts: {mission_id: n}, blockers: {mission_id: {...}}}
Runs log: ~/.missions-sync/anton-loop-runs.log (one line per run).
Needs-attention flags: ~/.missions-sync/anton-loop-attention.json
  (blocker reasons, 4+-snooze missions with no blocker answer --
  the parent surfaces these to User; this script never messages
  him directly).
Voice archive: anton-loop/voice/<event_id>.3gp (+ transcript dir).
  Local copies are KEPT after acking (the Worker bytes are deleted,
  the app deletes its file on ack) so a transcript can be redone
  with a better model later.

Transcription: local faster-whisper (tiny) in
~/.missions-sync/venv-transcribe, model ~/workspace/models/whisper-tiny.
Verified Dec 1 on the app's exact format (.3gp / AMR-NB 8kHz mono):
a real AMR-NB speech sample transcribed to coherent English, and a
known-words TTS sample came back with the key facts intact
($483 refund, tomorrow 9 AM). Tiny garbles names ("United" ->
"you night"), so transcripts are kept verbatim in the Potential
details for User to correct, and the audio is archived. Swap in
whisper-small (~/workspace/models/whisper-small) when the VM has
~1 GB free -- tiny was chosen because the VM had ~600 MB free.

Auth: tokens from the environment or ~/.missions-sync/{worker-url,
device-token,anton-token} (0600). Nothing secret in this file.

Usage:
  poll.py [--once] [--dry-run] [--since N]
  --dry-run fetches and prints what would happen; changes nothing
  (no acks, no publishes, no sheet writes, no voice deletes).
"""
import argparse
import json
import os
import subprocess
import sys
import time
import urllib.request
import urllib.error
from datetime import datetime
from zoneinfo import ZoneInfo

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import publish as pub

PT = ZoneInfo("America/Los_Angeles")
STATE_PATH = os.path.expanduser("~/.missions-sync/anton-loop-state.json")
RUNS_LOG = os.path.expanduser("~/.missions-sync/anton-loop-runs.log")
ATTENTION_PATH = os.path.expanduser(
    "~/.missions-sync/anton-loop-attention.json")
VOICE_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "voice")
# Sheet mirror id: env MISSIONS_SHEET_ID, else
# ~/.missions-sync/sheet-id, else the placeholder (public copy).
SHEET_ID = (os.environ.get("MISSIONS_SHEET_ID")
            or pub._read_secret_file("sheet-id")
            or "YOUR_SPREADSHEET_ID")
VENV_PY = os.path.expanduser(
    "~/.missions-sync/venv-transcribe/bin/python")
TRANSCRIBE_HELPER = "/opt/muse/assets/audio/transcribe_chunks.py"
MODEL_DIR = os.path.expanduser("~/workspace/models/whisper-tiny")

UA = ("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0 Safari/537.36")

DRY_RUN = False


def log_run(msg):
    if DRY_RUN:
        return
    ts = datetime.now(PT).strftime("%Y-%m-%d %H:%M:%S %Z")
    with open(RUNS_LOG, "a") as f:
        f.write("%s %s\n" % (ts, msg))


def load_state():
    try:
        with open(STATE_PATH) as f:
            st = json.load(f)
    except (OSError, ValueError):
        st = {}
    st.setdefault("last_seq", 0)
    st.setdefault("processed", {})
    st.setdefault("potentials", {})
    st.setdefault("blocked_voice", {})
    st.setdefault("snooze_counts", {})
    st.setdefault("blockers", {})
    return st


def save_state(st):
    # Prune old processed ids so the file stays small.
    keep_from = st.get("last_seq", 0) - 1000
    st["processed"] = {
        k: v for k, v in st.get("processed", {}).items()
        if v.get("seq", 0) >= keep_from
    }
    tmp = STATE_PATH + ".tmp"
    with open(tmp, "w") as f:
        json.dump(st, f, indent=1, sort_keys=True)
    os.replace(tmp, STATE_PATH)


def _curl(method, url, headers=None, body=None, out_file=None):
    """curl-based transport. urllib's http.client hit IncompleteRead
    against the Worker (chunked body cut mid-read) twice in a row
    while curl fetched the same URLs cleanly, so curl is the
    transport here. Returns (status, bytes). Retries transient
    failures 3x with backoff."""
    h = {"User-Agent": UA}
    if headers:
        h.update(headers)
    if body is not None:
        h.setdefault("Content-Type", "application/json; charset=utf-8")
    for attempt in (1, 2, 3):
        cmd = ["curl", "-sS", "-w", "\n%{http_code}", "--max-time", "60",
               "-X", method]
        for k, v in h.items():
            cmd += ["-H", "%s: %s" % (k, v)]
        if body is not None:
            cmd += ["--data-binary", json.dumps(body)]
        if out_file:
            cmd += ["-o", out_file]
        cmd.append(url)
        try:
            r = subprocess.run(cmd, capture_output=True, timeout=90)
        except Exception as e:
            if attempt == 3:
                return 0, str(e).encode()
            time.sleep(2 * attempt)
            continue
        out = r.stdout
        if out_file:
            # Body went to the file; stdout holds only the status line.
            status_s = out.decode("utf-8", "replace").strip().splitlines()
            status = int(status_s[-1]) if status_s else 0
            try:
                with open(out_file, "rb") as f:
                    return status, f.read()
            except OSError as e:
                return 0, str(e).encode()
        if b"\n" not in out:
            if attempt == 3:
                return 0, out or b"empty curl response"
            time.sleep(2 * attempt)
            continue
        payload, _, status_s = out.rpartition(b"\n")
        try:
            status = int(status_s.decode("utf-8", "replace").strip())
        except ValueError:
            if attempt == 3:
                return 0, out
            time.sleep(2 * attempt)
            continue
        if status == 0 and attempt < 3:
            time.sleep(2 * attempt)
            continue
        return status, payload
    return 0, b"curl retries exhausted"


def http_json(method, url, headers=None, body=None):
    status, raw = _curl(method, url, headers, body)
    if isinstance(raw, bytes):
        try:
            return status, json.loads(raw.decode("utf-8"))
        except ValueError:
            return status, raw
    return status, raw


def http_bytes(method, url, headers=None):
    return _curl(method, url, headers)


def base_url():
    return pub.worker_url().rstrip("/")


def device_headers():
    token = pub.device_token()
    if not token:
        raise SystemExit("no device token (DEVICE_TOKEN or "
                         "~/.missions-sync/device-token)")
    return {"Authorization": "Bearer " + token}


def anton_headers():
    token = pub.anton_token()
    if not token:
        raise SystemExit("no Anton token (ANTON_TOKEN or "
                         "~/.missions-sync/anton-token)")
    return {"X-Anton-Token": token}


def today_log_path(when=None):
    when = when or datetime.now(PT)
    return os.path.expanduser(
        "~/memory/%s.md" % when.strftime("%Y-%m-%d"))


def append_daily_log(lines, when=None):
    """Append notable items to the day's memory log, under a
    'Missions loop' heading. No-op when lines is empty, and never
    writes in dry-run mode (a dry run must not leave a duplicate
    block in the log)."""
    if not lines or DRY_RUN:
        return
    path = today_log_path(when)
    stamp = datetime.now(PT).strftime("%H:%M")
    block = "\n".join("- %s %s" % (stamp, ln) for ln in lines)
    try:
        existing = ""
        if os.path.exists(path):
            with open(path) as f:
                existing = f.read()
        if "## Missions loop" in existing:
            # Insert after the heading line.
            parts = existing.split("## Missions loop", 1)
            head, rest = parts[0], parts[1]
            first_nl = rest.find("\n")
            new = (head + "## Missions loop"
                   + rest[:first_nl + 1] + block + "\n" + rest[first_nl + 1:])
        else:
            new = existing
            if new and not new.endswith("\n"):
                new += "\n"
            new += "\n## Missions loop\n" + block + "\n"
        with open(path, "w") as f:
            f.write(new)
    except OSError as e:
        log_run("daily-log write failed: %s" % e)


def sheet_potential_status(potential_id, status):
    """Best-effort mirror: set a Potential row's Status by
    potential_id. Returns True/False; never raises."""
    try:
        get = subprocess.run(
            ["/opt/hatch/bin/hatch_gws_cli", "sheets",
             "spreadsheets", "values", "get", "--params",
             json.dumps({"spreadsheetId": SHEET_ID,
                         "range": "Potential!A:H"})],
            capture_output=True, text=True, timeout=60)
        data = json.loads(get.stdout)
        rows = data.get("values", [])
        row_idx = None
        for i, row in enumerate(rows[1:], start=2):
            if row and row[0] == potential_id:
                row_idx = i
                break
        if row_idx is None:
            return False
        upd = subprocess.run(
            ["/opt/hatch/bin/hatch_gws_cli", "sheets",
             "spreadsheets", "values", "update", "--params",
             json.dumps({"spreadsheetId": SHEET_ID,
                         "range": "Potential!H%d" % row_idx,
                         "valueInputOption": "RAW"}),
             "--json", json.dumps({"values": [[status]]})],
            capture_output=True, text=True, timeout=60)
        return upd.returncode == 0
    except Exception as e:
        log_run("sheet mirror failed for %s: %s" % (potential_id, e))
        return False


def transcribe_audio(path):
    """Transcribe one audio file with the local faster-whisper
    (tiny) helper. Returns (ok, text_or_reason)."""
    if not os.path.exists(VENV_PY):
        return False, "no transcribe venv (faster-whisper not installed)"
    if not os.path.isdir(MODEL_DIR):
        return False, "no whisper model at %s" % MODEL_DIR
    outdir = path + ".transcript"
    cmd = [VENV_PY, TRANSCRIBE_HELPER, "--input", path,
           "--model", MODEL_DIR, "--output-dir", outdir,
           "--language", "en"]
    try:
        r = subprocess.run(cmd, capture_output=True, text=True,
                           timeout=900)
    except subprocess.TimeoutExpired:
        return False, "transcription timed out (>15 min)"
    except Exception as e:
        return False, "transcription run failed: %s" % e
    txt_path = os.path.join(outdir, "transcript.txt")
    if not os.path.exists(txt_path):
        return False, "helper finished without transcript.txt: %s" % (
            r.stdout[-300:] + r.stderr[-300:])
    # transcript.txt lines look like "[0.000 - 1.860]  words..."
    parts = []
    with open(txt_path) as f:
        for line in f:
            if "]" in line:
                parts.append(line.split("]", 1)[1].strip())
            elif line.strip():
                parts.append(line.strip())
    text = " ".join(p for p in parts if p)
    if not text:
        return False, "transcript empty (no speech detected)"
    return True, text


def process_voice(st, ev, dry_run, daily_lines):
    """Voice note event: download bytes, transcribe, propose the
    mission(s) as Potential, ack + purge Worker bytes. Returns
    True when the event was fully processed (safe to ack)."""
    event_id = ev["event_id"]
    mission_id = ev.get("mission_id") or 0
    if event_id in st.get("blocked_voice", {}):
        return False  # already recorded blocked; do not ack, do not spam
    url = base_url() + "/voice/" + event_id
    status, data = http_bytes("GET", url, anton_headers())
    if status == 404:
        # Bytes not uploaded yet (app uploads them separately).
        # Leave unacked; next run retries.
        log_run("voice %s: bytes not on Worker yet (404), waiting"
                % event_id[:8])
        return False
    if status != 200 or not isinstance(data, (bytes, bytearray)):
        st.setdefault("blocked_voice", {})[event_id] = {
            "reason": "voice download HTTP %s" % status,
            "at": int(time.time() * 1000)}
        daily_lines.append(
            "Missions: voice note %s download failed (HTTP %s) -- "
            "left queued, not acked" % (event_id[:8], status))
        return False
    os.makedirs(VOICE_DIR, exist_ok=True)
    path = os.path.join(VOICE_DIR, event_id + ".3gp")
    with open(path, "wb") as f:
        f.write(data)
    ok, text = transcribe_audio(path)
    if not ok:
        st.setdefault("blocked_voice", {})[event_id] = {
            "reason": text, "at": int(time.time() * 1000)}
        daily_lines.append(
            "Missions: voice note %s NOT transcribed (%s) -- audio kept "
            "at %s, event left unacked" % (event_id[:8], text, path))
        return False
    # Propose as a Potential (title = first line, details = transcript).
    title = text if len(text) <= 100 else text[:97] + "..."
    ref = "pot-voice--" + event_id[:8]
    details = ("Voice note (mission %s, %s). Transcript (tiny model, "
               "may garble names -- audio kept):\n%s"
               % (mission_id, event_id[:8], text))
    if dry_run:
        daily_lines.append(
            "Missions: [dry-run] voice %s -> potential %s: %s"
            % (event_id[:8], ref, title))
        return False
    status, resp = pub.publish_potential(
        ref, title, details, "", 0)
    if not (status == 200 and resp.get("ok")):
        st.setdefault("blocked_voice", {})[event_id] = {
            "reason": "potential publish failed: %s" % resp,
            "at": int(time.time() * 1000)}
        daily_lines.append(
            "Missions: voice %s transcribed but Potential publish "
            "failed (%s) -- left unacked" % (event_id[:8], resp))
        return False
    # Full success: ack + purge Worker bytes (local archive stays).
    status, resp = http_json(
        "POST", base_url() + "/acks", anton_headers(),
        {"event_ids": [event_id]})
    if not (status == 200 and resp.get("ok")):
        daily_lines.append(
            "Missions: voice %s transcribed + proposed, but ack "
            "failed (%s) -- will retry ack next run"
            % (event_id[:8], resp))
        return False
    http_bytes("DELETE", base_url() + "/voice/" + event_id,
               anton_headers())
    daily_lines.append(
        "Missions: voice note %s transcribed -> Potential '%s' "
        "(mission %s); acked, Worker bytes purged, audio archived"
        % (event_id[:8], title, mission_id))
    return True


def process_event(st, ev, dry_run, daily_lines, attention):
    """Process one new event. Returns 'ack' (safe to ack), 'skip'
    (no ack -- blocked/waiting/own event), or 'done-noack'."""
    event_id = ev["event_id"]
    etype = ev.get("type", "unknown")
    actor = ev.get("actor", "")
    mid = ev.get("mission_id") or 0
    payload = ev.get("payload") or {}
    if actor == "anton":
        return "done-noack"  # own publish; nothing to consume
    if etype in ("voice_note", "voice_uploaded"):
        if process_voice(st, ev, dry_run, daily_lines):
            return "ack"
        return "skip"
    if etype == "potential_deleted":
        pid = payload.get("potential_id", "")
        reason = payload.get("reason", "")
        state = ("dismissed-done" if reason == "already-done"
                 else "dismissed-not-doing")
        st.setdefault("potentials", {})[pid] = {
            "state": state, "reason": reason,
            "at": ev.get("server_time", 0)}
        if not dry_run:
            sheet_potential_status(pid, state)
        daily_lines.append(
            "Missions: Potential %s dismissed (%s) -- never re-propose"
            % (pid, reason or state))
        return "ack"
    if etype == "potential_parked":
        pid = payload.get("potential_id", "")
        st.setdefault("potentials", {})[pid] = {
            "state": "parked",
            "parked_until": payload.get("parked_until"),
            "at": ev.get("server_time", 0)}
        until = payload.get("parked_until")
        until_s = ""
        if isinstance(until, int) and until:
            until_s = " until %s" % datetime.fromtimestamp(
                until / 1000, PT).strftime("%b %d %H:%M")
        daily_lines.append(
            "Missions: Potential %s parked by User%s"
            % (pid, until_s))
        return "ack"
    if etype in ("potential_converted", "potential_restored"):
        pid = payload.get("potential_id", "")
        st.setdefault("potentials", {})[pid] = {
            "state": ("converted" if etype == "potential_converted"
                      else "pending"),
            "at": ev.get("server_time", 0)}
        daily_lines.append(
            "Missions: Potential %s %s" % (pid, etype))
        return "ack"
    if etype in ("done", "mission_completed"):
        daily_lines.append(
            "Missions: mission %s done (title not in Worker log)" % mid)
        return "ack"
    if etype in ("snoozed", "mission_snoozed"):
        delay = payload.get("delay")
        if isinstance(delay, int):
            st.setdefault("snooze_counts", {})[str(mid)] = delay
        new_due = payload.get("newDue") or payload.get("new_due")
        line = "Missions: mission %s snoozed" % mid
        if delay is not None:
            line += " (snooze #%s)" % delay
        if new_due:
            line += " -> %s" % datetime.fromtimestamp(
                new_due / 1000, PT).strftime("%b %d %H:%M")
        daily_lines.append(line)
        if isinstance(delay, int) and delay >= 4 \
                and str(mid) not in st.get("blockers", {}):
            attention.setdefault("snoozed_no_blocker", {})[str(mid)] = {
                "snoozes": delay,
                "last_seen": ev.get("server_time", 0),
                "note": "4+ snoozes, no blocker reason reported yet"}
        return "ack"
    if etype == "blocker_reported":
        reason = payload.get("reason", "")
        free = payload.get("free_text", "")
        st.setdefault("blockers", {})[str(mid)] = {
            "reason": reason, "free_text": free,
            "at": ev.get("server_time", 0)}
        attention.setdefault("blockers", {})[str(mid)] = {
            "reason": reason, "free_text": free,
            "at": ev.get("server_time", 0)}
        daily_lines.append(
            "Missions: BLOCKER on mission %s: %s%s"
            % (mid, reason, (" -- " + free) if free else ""))
        return "ack"
    if etype == "created" and actor == "sheet-edit" \
            and not payload:
        # Import echo: the app re-uploads a null-payload 'created'
        # for every mission it imports, which lands as an empty-title
        # row in the Worker's read model. Cancel the echo row so a
        # later pull cannot import it as a blank mission. (The
        # Worker's replay guard in v0.8.1 makes this belt-and-braces;
        # the app fix stops the echo at the source.)
        if not dry_run:
            pub.cancel_mission(mid, "import echo cleanup")
        daily_lines.append(
            "Missions: import echo for local mission %s %scancelled "
            "from the Worker read model"
            % (mid, "[dry-run] " if dry_run else ""))
        return "ack"
    if etype in ("deferred", "fired", "displayed", "reopened",
                 "created", "updated", "context_updated",
                 "reminder_rescheduled", "doing_started",
                 "doing_extended", "monitor_updated",
                 "anton_processed"):
        return "ack"  # routine telemetry: counted, not logged per event
    daily_lines.append(
        "Missions: unhandled event type %s (mission %s, actor %s)"
        % (etype, mid, actor))
    return "ack"


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--once", action="store_true",
                    help="single pass (default)")
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--since", type=int, default=None)
    args = ap.parse_args(argv)
    global DRY_RUN
    DRY_RUN = args.dry_run
    st = load_state()
    since = args.since if args.since is not None else st.get("last_seq", 0)
    status, resp = http_json(
        "GET", base_url() + "/sync?since=%d" % since, device_headers())
    if status != 200 or not isinstance(resp, dict) \
            or not resp.get("ok"):
        log_run("sync FAILED HTTP %s: %s" % (status, resp))
        return 1
    server_seq = resp.get("seq", since)
    events = resp.get("events", [])
    acks_seen = resp.get("acks", [])
    new_events = [e for e in events
                  if e["event_id"] not in st.get("processed", {})]
    daily_lines = []
    attention = {}
    try:
        with open(ATTENTION_PATH) as f:
            attention = json.load(f)
    except (OSError, ValueError):
        attention = {}
    to_ack = []
    counts = {}
    for ev in sorted(new_events, key=lambda e: e.get("seq", 0)):
        counts[ev.get("type", "?")] = counts.get(ev.get("type", "?"), 0) + 1
        outcome = process_event(st, ev, args.dry_run, daily_lines,
                                attention)
        st.setdefault("processed", {})[ev["event_id"]] = {
            "seq": ev.get("seq", 0), "type": ev.get("type"),
            "outcome": outcome}
        if outcome == "ack" and not args.dry_run:
            to_ack.append(ev["event_id"])
    if to_ack:
        status, resp = http_json(
            "POST", base_url() + "/acks", anton_headers(),
            {"event_ids": to_ack})
        if not (status == 200 and resp.get("ok")):
            log_run("acks FAILED HTTP %s: %s (acked 0/%d)"
                    % (status, resp, len(to_ack)))
            daily_lines.append(
                "Missions: WARNING ack post failed (%s) -- %d event(s) "
                "will be reprocessed next run" % (resp, len(to_ack)))
        else:
            log_run("acked %d event(s)" % len(to_ack))
    # FCM watch: note the moment a token lands.
    fstatus, ftokens = http_json(
        "GET", base_url() + "/fcm-tokens", anton_headers())
    if fstatus == 200 and isinstance(ftokens, dict) \
            and ftokens.get("tokens"):
        n = len(ftokens["tokens"])
        if not st.get("fcm_seen"):
            daily_lines.append(
                "Missions: FCM token registered (%d token(s)) -- push "
                "delivery now possible" % n)
        st["fcm_seen"] = n
    if not args.dry_run:
        st["last_seq"] = max(server_seq, st.get("last_seq", 0))
        save_state(st)
        with open(ATTENTION_PATH, "w") as f:
            json.dump(attention, f, indent=1, sort_keys=True)
    summary = ("seq=%d events=%d new=%d acked=%d counts=%s"
               % (server_seq, len(events), len(new_events),
                  len(to_ack), json.dumps(counts, sort_keys=True)))
    log_run(summary)
    if daily_lines:
        append_daily_log(daily_lines)
        print("\n".join(daily_lines))
    print(summary)
    return 0


if __name__ == "__main__":
    sys.exit(main())
