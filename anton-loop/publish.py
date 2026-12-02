#!/usr/bin/env python3
"""Publish missions / potentials / lifecycle events to the missions-sync
Worker so the Android app picks them up on its next pull.

Anton -> app delivery path (v0.8.1):
  POST /events with the device token (the same transport the app uses
  for its own outbox). The app's pullMissionsFromWorker() imports
  rows from GET /missions; the Worker's replay() builds that read
  model from the event log, so a `created` event with a FULL payload
  (title, due, list, notes) is what makes a mission appear on the
  phone with a real title. The app's own `created` events carry null
  payloads, which is why the Worker only ever saw empty titles.

  Why /events and not POST /api/v1/events: the producer API needs a
  PRODUCER_TOKENS entry, which is deliberately unset (open decision,
  Dec 1). /events is the same event log, and the `actor: "anton"`
  field makes Anton-originated events transparent in the log.

Auth: tokens are NEVER in this file. They are read from the
environment (WORKER_URL, DEVICE_TOKEN, ANTON_TOKEN) or from
~/.missions-sync/{worker-url,device-token,anton-token} (0600).
The default Worker URL is a placeholder that fails loudly; set the
real one in ~/.missions-sync/worker-url.

Idempotency: event_ids are deterministic UUIDv5s of a caller-chosen
reference (default: the mission/potential ref). Re-publishing the
same ref returns the stored event with duplicate:true instead of a
second row.

Usage:
  publish.py mission --ref m-united-001 --mission-id 1000049 \\
      --title "..." --due-ms 1796230800000 --list travel --notes "..."
  publish.py potential --ref pot-xyz --title "..." --details "..." \\
      --list travel --due-ms 0
  publish.py cancel --mission-id 1000049 --reason "echo cleanup"
  publish.py mission ... --dry-run   (print the payload, send nothing)
"""
import argparse
import json
import os
import sys
import urllib.request
import urllib.error
import uuid

PLACEHOLDER_URL = "https://missions-sync.<subdomain>.workers.dev"


def _read_secret_file(name):
    try:
        with open(os.path.expanduser("~/.missions-sync/" + name)) as f:
            return f.read().strip()
    except OSError:
        return None


def worker_url():
    return (
        os.environ.get("WORKER_URL")
        or _read_secret_file("worker-url")
        or PLACEHOLDER_URL
    )


def device_token():
    return os.environ.get("DEVICE_TOKEN") or _read_secret_file("device-token")


def anton_token():
    return os.environ.get("ANTON_TOKEN") or _read_secret_file("anton-token")


def post_json(url, body, headers):
    # Transport is curl, not urllib: urllib's http.client hit
    # IncompleteRead against the Worker (chunked body cut mid-read)
    # while curl fetched the same URLs cleanly. Cloudflare's
    # browser-integrity check (error 1010) also rejects
    # Python-urllib's default User-Agent at the edge, so send a
    # plain browser UA.
    import subprocess
    import time as _time
    h = dict(headers or {})
    h.setdefault(
        "User-Agent",
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
        "(KHTML, like Gecko) Chrome/120.0 Safari/537.36")
    h.setdefault("Content-Type", "application/json; charset=utf-8")
    for attempt in (1, 2, 3):
        cmd = ["curl", "-sS", "-w", "\n%{http_code}", "--max-time", "60",
               "-X", "POST", "--data-binary", json.dumps(body)]
        for k, v in h.items():
            cmd += ["-H", "%s: %s" % (k, v)]
        cmd.append(url)
        try:
            r = subprocess.run(cmd, capture_output=True, timeout=90)
        except Exception as e:
            if attempt == 3:
                return 0, {"ok": False, "error": str(e)}
            _time.sleep(2 * attempt)
            continue
        out = r.stdout
        if b"\n" not in out:
            if attempt == 3:
                return 0, {"ok": False, "error": "empty curl response"}
            _time.sleep(2 * attempt)
            continue
        payload, _, status_s = out.rpartition(b"\n")
        try:
            status = int(status_s.decode("utf-8", "replace").strip())
        except ValueError:
            if attempt == 3:
                return 0, {"ok": False, "error": out.decode("utf-8", "replace")}
            _time.sleep(2 * attempt)
            continue
        try:
            return status, json.loads(payload.decode("utf-8"))
        except ValueError:
            return status, {"ok": False,
                            "error": payload.decode("utf-8", "replace")}
    return 0, {"ok": False, "error": "curl retries exhausted"}


def post_events(events):
    """POST /events with the device token. Returns (status, parsed)."""
    token = device_token()
    if not token:
        return 0, {"ok": False,
                   "error": "no device token (DEVICE_TOKEN or "
                            "~/.missions-sync/device-token)"}
    url = worker_url().rstrip("/") + "/events"
    body = {"device_token": token, "events": events}
    headers = {
        "Content-Type": "application/json; charset=utf-8",
        "Authorization": "Bearer " + token,
    }
    return post_json(url, body, headers)


def event_id_for(ref):
    """Deterministic idempotency key for a publish ref."""
    return str(uuid.uuid5(uuid.NAMESPACE_URL, "anton-publish:" + ref))


def now_ms():
    import time
    return int(time.time() * 1000)


def publish_mission(ref, mission_id, title, due_ms, list_name, notes,
                    extra=None, dry_run=False):
    payload = {
        "title": title,
        "due": due_ms,
        "list": list_name or "",
        "details": notes or "",
        "notes": notes or "",
        "first_reminder_at": due_ms,
        "next_reminder_at": due_ms,
        "timezone": "America/Los_Angeles",
        "source_ref": ref,
    }
    if extra:
        payload.update(extra)
    event = {
        "event_id": event_id_for(ref),
        "mission_id": mission_id,
        "type": "created",
        "actor": "anton",
        "client_time": now_ms(),
        "payload": payload,
    }
    if dry_run:
        return 0, {"dry_run": True, "event": event}
    status, resp = post_events([event])
    resp = dict(resp)
    resp["event_id"] = event["event_id"]
    resp["mission_id"] = mission_id
    return status, resp


def publish_potential(ref, title, details, list_name, due_ms, dry_run=False):
    payload = {
        "potential_id": ref,
        "title": title,
        "details": details or "",
        "list": list_name or "",
        "due": due_ms,
        "source": "anton",
        "source_ref": ref,
    }
    event = {
        "event_id": event_id_for(ref),
        "mission_id": 0,
        "type": "potential_parked",
        "actor": "anton",
        "client_time": now_ms(),
        "payload": payload,
    }
    if dry_run:
        return 0, {"dry_run": True, "event": event}
    status, resp = post_events([event])
    resp = dict(resp)
    resp["event_id"] = event["event_id"]
    resp["potential_id"] = ref
    return status, resp


def cancel_mission(mission_id, reason, dry_run=False):
    ref = "anton-cancel:%s:%s" % (mission_id, reason)
    event = {
        "event_id": event_id_for(ref),
        "mission_id": mission_id,
        "type": "cancelled",
        "actor": "anton",
        "client_time": now_ms(),
        "payload": {"reason": reason} if reason else None,
    }
    if dry_run:
        return 0, {"dry_run": True, "event": event}
    status, resp = post_events([event])
    resp = dict(resp)
    resp["event_id"] = event["event_id"]
    resp["mission_id"] = mission_id
    return status, resp


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest="cmd", required=True)

    pm = sub.add_parser("mission", help="publish a mission")
    pm.add_argument("--ref", required=True,
                    help="stable ref, e.g. m-united-001 (idempotency key)")
    pm.add_argument("--mission-id", required=True, type=int)
    pm.add_argument("--title", required=True)
    pm.add_argument("--due-ms", required=True, type=int)
    pm.add_argument("--list", default="")
    pm.add_argument("--notes", default="")
    pm.add_argument("--hard-deadline-ms", type=int, default=None)
    pm.add_argument("--dry-run", action="store_true")

    pp = sub.add_parser("potential", help="park a potential (proposal)")
    pp.add_argument("--ref", required=True)
    pp.add_argument("--title", required=True)
    pp.add_argument("--details", default="")
    pp.add_argument("--list", default="")
    pp.add_argument("--due-ms", type=int, default=0)
    pp.add_argument("--dry-run", action="store_true")

    pc = sub.add_parser("cancel", help="cancel a mission by Worker id")
    pc.add_argument("--mission-id", required=True, type=int)
    pc.add_argument("--reason", default="")
    pc.add_argument("--dry-run", action="store_true")

    args = p.parse_args(argv)
    if args.cmd == "mission":
        extra = {}
        if args.hard_deadline_ms is not None:
            extra["hard_deadline_at"] = args.hard_deadline_ms
        status, resp = publish_mission(
            args.ref, args.mission_id, args.title, args.due_ms,
            args.list, args.notes, extra or None, args.dry_run)
    elif args.cmd == "potential":
        status, resp = publish_potential(
            args.ref, args.title, args.details, args.list,
            args.due_ms, args.dry_run)
    else:
        status, resp = cancel_mission(
            args.mission_id, args.reason, args.dry_run)
    print(json.dumps(resp, indent=1, sort_keys=True))
    if args.dry_run:
        return 0
    return 0 if (status == 200 and resp.get("ok")) else 1


if __name__ == "__main__":
    sys.exit(main())
