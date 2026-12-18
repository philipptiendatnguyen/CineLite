#!/usr/bin/env python3
"""CineLite self-hosted sync server (Python 3 stdlib only).

GET  /sync             current library document (204 if none yet)
POST /sync             merge the posted document (Last-Write-Wins per entry), return the merged result
GET  /events           server-sent events: "hello", then "sync" whenever another device changed something
GET  /snapshots        ids (epoch ms) of the kept states, newest first
GET  /snapshots/{id}   one of those states
POST /link/{id}        store an encrypted device-link bundle (once, for ten minutes)
GET  /link/{id}        fetch and forget it; no token, the new device has none yet
POST /party            open a watch-party room (4-character code)
POST /party/{room}/join|ready|state|leave
GET  /party/{room}/events
GET  /health           "ok" (no auth)

Auth: "Authorization: Bearer <SYNC_TOKEN>". Configuration via environment:
  SYNC_TOKEN   required, shared secret entered in the CineLite settings
  SYNC_DATA    data directory (default ./data)
  SYNC_HOST    bind address (default 0.0.0.0)
  SYNC_PORT    port (default 8787)
"""

import hmac
import json
import os
import queue
import re
import secrets
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

VERSION = "1.1.0"
SCHEMA = 1
SECTIONS = ("watchlist", "history", "progress", "prefs")
MAX_BODY = 8 * 1024 * 1024
MAX_LINK = 256 * 1024
LINK_SECONDS = 600
MAX_LINKS = 50
SNAPSHOTS = 15
SNAPSHOT_GAP = 600
ROOM_SECONDS = 6 * 3600
MEMBER_SECONDS = 60
MAX_ROOMS = 50
KEEPALIVE = 8
CODE_CHARS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

TOKEN = os.environ.get("SYNC_TOKEN", "")
DATA_DIR = os.environ.get("SYNC_DATA", os.path.join(os.getcwd(), "data"))
DOC_PATH = os.path.join(DATA_DIR, "cinelite-sync.json")
LOCK = threading.Lock()


# ---- Library document ----------------------------------------------------------------------------

def canonical(entry):
    return json.dumps(entry, sort_keys=True, separators=(",", ":"), ensure_ascii=False)


def pick(a, b):
    """Same rule as the apps: newer updatedAt wins, tie -> tombstone wins, tie -> larger canonical JSON."""
    if a is None:
        return b
    if b is None:
        return a
    ta, tb = int(a.get("updatedAt", 0)), int(b.get("updatedAt", 0))
    if ta != tb:
        return a if ta > tb else b
    da, db = bool(a.get("deleted", False)), bool(b.get("deleted", False))
    if da != db:
        return a if da else b
    return a if canonical(a) >= canonical(b) else b


def sections(*docs):
    """The base sections plus any section a newer app version added, so nothing is dropped on merge."""
    found = {k for d in docs for k, v in d.items() if isinstance(v, dict)}
    return list(SECTIONS) + sorted(found - set(SECTIONS))


def merge(x, y):
    out = {"schema": max(int(x.get("schema", SCHEMA)), int(y.get("schema", SCHEMA)), SCHEMA)}
    latest = 0
    for section in sections(x, y):
        sx, sy = x.get(section) or {}, y.get(section) or {}
        merged = {}
        for key in sorted(set(sx) | set(sy)):
            entry = pick(sx.get(key), sy.get(key))
            merged[key] = entry
            latest = max(latest, int(entry.get("updatedAt", 0)))
        out[section] = merged
    out["updatedAt"] = latest
    return out


def valid(doc):
    if not isinstance(doc, dict):
        return False
    if any(not isinstance(doc.get(s, {}), dict) for s in SECTIONS):
        return False
    for section in sections(doc):
        for entry in doc.get(section, {}).values():
            if not isinstance(entry, dict) or not isinstance(entry.get("updatedAt", 0), (int, float)):
                return False
    return True


def load():
    try:
        with open(DOC_PATH, "r", encoding="utf-8") as f:
            return json.load(f)
    except FileNotFoundError:
        return None


def write_json(path, doc):
    folder = os.path.dirname(path)
    os.makedirs(folder, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=folder, prefix=".tmp-", suffix=".json")
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        json.dump(doc, f, ensure_ascii=False, separators=(",", ":"))
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)


def save(doc):
    write_json(DOC_PATH, doc)


# ---- Snapshots -----------------------------------------------------------------------------------

def snapshot_dir():
    return os.path.join(DATA_DIR, "snapshots")


def snapshot_ids():
    try:
        names = os.listdir(snapshot_dir())
    except FileNotFoundError:
        return []
    return sorted((int(n[:-5]) for n in names if re.fullmatch(r"\d+\.json", n)), reverse=True)


def take_snapshot(doc, now=None):
    """Keeps the state from before a change: at most one every ten minutes, the newest fifteen."""
    now = int((now or time.time()) * 1000)
    ids = snapshot_ids()
    if not doc or (ids and now - ids[0] < SNAPSHOT_GAP * 1000):
        return
    write_json(os.path.join(snapshot_dir(), "%d.json" % now), doc)
    for old in ids[SNAPSHOTS - 1:]:
        os.remove(os.path.join(snapshot_dir(), "%d.json" % old))


# ---- Event streams -------------------------------------------------------------------------------

class Hub:
    """Fan-out of events to open connections; a reader that stops reading is dropped, never waited for."""

    def __init__(self):
        self.lock = threading.Lock()
        self.readers = {}

    def join(self, topic):
        q = queue.Queue(maxsize=32)
        with self.lock:
            self.readers.setdefault(topic, set()).add(q)
        return q

    def leave(self, topic, q):
        with self.lock:
            group = self.readers.get(topic)
            if group:
                group.discard(q)
                if not group:
                    del self.readers[topic]

    def send(self, topic, event, data):
        with self.lock:
            for q in list(self.readers.get(topic, ())):
                try:
                    q.put_nowait((event, data))
                except queue.Full:
                    self.readers[topic].discard(q)


HUB = Hub()


# ---- Device links --------------------------------------------------------------------------------

class Links:
    def __init__(self):
        self.lock = threading.Lock()
        self.items = {}
        self.misses = {}

    def put(self, key, body, now=None):
        now = now or time.time()
        with self.lock:
            self.items = {k: v for k, v in self.items.items() if v[0] > now}
            if len(self.items) >= MAX_LINKS:
                return False
            self.items[key] = (now + LINK_SECONDS, body)
            return True

    def take(self, key, ip, now=None):
        """The bundle (once), None if unknown, False when this address guessed too often."""
        now = now or time.time()
        with self.lock:
            recent = [t for t in self.misses.get(ip, ()) if now - t < 60]
            if len(recent) >= 10:
                return False
            item = self.items.pop(key, None)
            if item and item[0] > now:
                return item[1]
            self.misses[ip] = recent + [now]
            if len(self.misses) > 1000:
                self.misses.clear()
            return None


LINKS = Links()


# ---- Watch party ---------------------------------------------------------------------------------

class Rooms:
    def __init__(self):
        self.lock = threading.Lock()
        self.rooms = {}

    def prune(self, now):
        self.rooms = {k: r for k, r in self.rooms.items() if now - r["touched"] < ROOM_SECONDS}

    def open(self, now=None):
        now = now or time.time()
        with self.lock:
            self.prune(now)
            if len(self.rooms) >= MAX_ROOMS:
                return None
            while True:
                code = "".join(secrets.choice(CODE_CHARS) for _ in range(4))
                if code not in self.rooms:
                    break
            self.rooms[code] = {
                "rev": 0, "by": "", "media": None, "season": 1, "episode": 1,
                "playing": False, "position": 0.0, "at": now, "touched": now, "members": {},
            }
            return self.view(code, now)

    def view(self, code, now):
        r = self.rooms[code]
        out = {
            "room": code, "rev": r["rev"], "by": r["by"], "season": r["season"], "episode": r["episode"],
            "playing": r["playing"], "position": r["position"], "age": int((now - r["at"]) * 1000),
            "members": [{"id": k, "name": m["name"], "ready": m["ready"]} for k, m in sorted(r["members"].items())],
        }
        if r["media"]:
            out["media"] = r["media"]
        return out

    def get(self, code, now=None):
        now = now or time.time()
        with self.lock:
            return self.view(code, now) if code in self.rooms else None

    def touch(self, code, device, now=None):
        """A member with an open stream stays in the room; members without one fade out."""
        now = now or time.time()
        with self.lock:
            r = self.rooms.get(code)
            if not r:
                return False
            r["touched"] = now
            if device in r["members"]:
                r["members"][device]["at"] = now
            gone = [k for k, m in r["members"].items() if now - m["at"] > MEMBER_SECONDS]
            for k in gone:
                del r["members"][k]
            if gone:
                r["rev"] += 1
            return bool(gone)

    def act(self, code, action, body, device, now=None):
        now = now or time.time()
        with self.lock:
            r = self.rooms.get(code)
            if not r:
                return None
            member = str(body.get("id") or device)[:40]
            if action == "join":
                r["members"][member] = {"name": str(body.get("name", ""))[:40], "ready": False, "at": now}
            elif action == "ready" and member in r["members"]:
                r["members"][member].update(ready=bool(body.get("ready")), at=now)
            elif action == "leave":
                r["members"].pop(member, None)
                if not r["members"]:
                    del self.rooms[code]
                    return {"room": code, "rev": r["rev"] + 1, "members": []}
            elif action == "state":
                media = body.get("media")
                if isinstance(media, dict):
                    changed = (media.get("type"), media.get("id"), body.get("season"), body.get("episode")) != (
                        (r["media"] or {}).get("type"), (r["media"] or {}).get("id"), r["season"], r["episode"])
                    r["media"] = media
                    if changed:
                        for m in r["members"].values():
                            m["ready"] = False
                r.update(season=int(body.get("season", 1)), episode=int(body.get("episode", 1)),
                         playing=bool(body.get("playing")), position=max(0.0, float(body.get("position", 0))), at=now, by=device)
            r["rev"] += 1
            r["touched"] = now
            return self.view(code, now)


ROOMS = Rooms()


# ---- HTTP ----------------------------------------------------------------------------------------

class Handler(BaseHTTPRequestHandler):
    server_version = "CineLiteSync/" + VERSION
    timeout = 60

    def log_message(self, fmt, *args):
        # Link ids are bearer secrets for ten minutes: never write them to the log.
        line = re.sub(r"/link/[0-9a-fA-F]+", "/link/***", fmt % args)
        sys.stderr.write("%s %s\n" % (self.address_string(), line))

    def send_body(self, status, body, kind):
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def send_json(self, status, payload):
        body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        self.send_body(status, body, "application/json; charset=utf-8")

    def authorized(self):
        header = self.headers.get("Authorization", "")
        if not header.startswith("Bearer "):
            return False
        return hmac.compare_digest(header[7:].strip().encode(), TOKEN.encode())

    def route(self):
        return self.path.split("?", 1)[0].strip("/").split("/")

    def device(self):
        return re.sub(r"[^A-Za-z0-9_-]", "", self.headers.get("X-Device", ""))[:40]

    def read_body(self, limit):
        length = int(self.headers.get("Content-Length") or 0)
        if length <= 0 or length > limit:
            self.send_json(413 if length > limit else 400, {"error": "invalid body size"})
            return None
        return self.rfile.read(length)

    def stream(self, topic, first, beat=None):
        """Holds the connection open; a comment line every few seconds keeps proxies and clients awake."""
        q = HUB.join(topic)
        try:
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream; charset=utf-8")
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Accel-Buffering", "no")
            self.send_header("Connection", "close")
            self.end_headers()
            self.emit(*first)
            while True:
                try:
                    self.emit(*q.get(timeout=KEEPALIVE))
                except queue.Empty:
                    self.wfile.write(b": .\n\n")
                    self.wfile.flush()
                if beat:
                    beat()
        except (BrokenPipeError, ConnectionError, TimeoutError, OSError):
            pass
        finally:
            HUB.leave(topic, q)
            self.close_connection = True

    def emit(self, event, data):
        self.wfile.write(("event: %s\ndata: %s\n\n" % (event, data)).encode("utf-8"))
        self.wfile.flush()

    def do_GET(self):
        path = self.route()
        if path == ["health"]:
            return self.send_body(200, b"ok", "text/plain")
        if path[0] == "link" and len(path) == 2:
            found = LINKS.take(path[1], self.client_address[0])
            if found is False:
                return self.send_json(429, {"error": "too many attempts"})
            if found is None:
                return self.send_json(404, {"error": "not found"})
            return self.send_body(200, found, "text/plain; charset=utf-8")
        if path[0] not in ("sync", "events", "snapshots", "party"):
            return self.send_json(404, {"error": "not found"})
        if not self.authorized():
            return self.send_json(401, {"error": "unauthorized"})
        if path == ["sync"]:
            with LOCK:
                doc = load()
            if doc is None:
                self.send_response(204)
                self.end_headers()
                return None
            return self.send_json(200, doc)
        if path == ["events"]:
            return self.stream("sync", ("hello", VERSION))
        if path == ["snapshots"]:
            with LOCK:
                return self.send_json(200, snapshot_ids())
        if path[0] == "snapshots" and len(path) == 2 and path[1].isdigit():
            with LOCK:
                known = int(path[1]) in snapshot_ids()
                if known:
                    with open(os.path.join(snapshot_dir(), "%d.json" % int(path[1])), "r", encoding="utf-8") as f:
                        doc = json.load(f)
            return self.send_json(200, doc) if known else self.send_json(404, {"error": "not found"})
        if path[0] == "party" and len(path) == 3 and path[2] == "events":
            room, device = path[1].upper(), self.device()
            state = ROOMS.get(room)
            if state is None:
                return self.send_json(404, {"error": "no such room"})

            def beat():
                if ROOMS.touch(room, device):
                    self.announce(ROOMS.get(room))
            return self.stream("party/" + room, ("party", json.dumps(state, ensure_ascii=False)), beat)
        return self.send_json(404, {"error": "not found"})

    def announce(self, state):
        if state:
            HUB.send("party/" + state["room"], "party", json.dumps(state, ensure_ascii=False))

    def do_POST(self):
        path = self.route()
        if path[0] not in ("sync", "link", "party"):
            return self.send_json(404, {"error": "not found"})
        if not self.authorized():
            return self.send_json(401, {"error": "unauthorized"})
        raw = self.read_body(MAX_LINK if path[0] == "link" else MAX_BODY)
        if raw is None:
            return None
        if path[0] == "link":
            if len(path) != 2 or not re.fullmatch(r"[0-9a-f]{32}", path[1]):
                return self.send_json(400, {"error": "invalid id"})
            return self.send_json(200, {"ok": True}) if LINKS.put(path[1], raw) else self.send_json(429, {"error": "too many links"})
        try:
            incoming = json.loads(raw.decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            return self.send_json(400, {"error": "invalid json"})
        if path[0] == "party":
            return self.party(path[1:], incoming)
        if path != ["sync"]:
            return self.send_json(404, {"error": "not found"})
        if not valid(incoming):
            return self.send_json(400, {"error": "invalid document"})
        with LOCK:
            current = load() or {}
            merged = merge(current, incoming)
            changed = merged != current
            if changed:
                take_snapshot(current)
                save(merged)
        if changed:
            HUB.send("sync", "sync", self.device())
        return self.send_json(200, merged)

    def party(self, path, body):
        if not path:
            state = ROOMS.open()
            return self.send_json(200, state) if state else self.send_json(429, {"error": "too many rooms"})
        if len(path) != 2 or path[1] not in ("join", "ready", "state", "leave") or not isinstance(body, dict):
            return self.send_json(404, {"error": "not found"})
        try:
            state = ROOMS.act(path[0].upper(), path[1], body, self.device())
        except (TypeError, ValueError):
            return self.send_json(400, {"error": "invalid state"})
        if state is None:
            return self.send_json(404, {"error": "no such room"})
        self.announce(state)
        return self.send_json(200, state)


class Server(ThreadingHTTPServer):
    daemon_threads = True


def main():
    if len(TOKEN) < 16:
        sys.exit("SYNC_TOKEN must be set (at least 16 characters).")
    host = os.environ.get("SYNC_HOST", "0.0.0.0")
    port = int(os.environ.get("SYNC_PORT", "8787"))
    httpd = Server((host, port), Handler)
    print("CineLite sync server %s listening on %s:%d (data: %s)" % (VERSION, host, port, DATA_DIR), flush=True)
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
