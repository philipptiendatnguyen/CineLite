#!/usr/bin/env python3
"""CineLite self-hosted sync server (Python 3 stdlib only).

GET  /sync   -> current library document (204 if none yet)
POST /sync   -> merge the posted document (Last-Write-Wins per entry) and return the merged result
GET  /health -> "ok" (no auth)

Auth: "Authorization: Bearer <SYNC_TOKEN>". Configuration via environment:
  SYNC_TOKEN   required, shared secret entered in the CineLite settings
  SYNC_DATA    data directory (default ./data)
  SYNC_HOST    bind address (default 0.0.0.0)
  SYNC_PORT    port (default 8787)
"""

import hmac
import json
import os
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

SCHEMA = 1
SECTIONS = ("watchlist", "history", "progress", "prefs")
MAX_BODY = 8 * 1024 * 1024

TOKEN = os.environ.get("SYNC_TOKEN", "")
DATA_DIR = os.environ.get("SYNC_DATA", os.path.join(os.getcwd(), "data"))
DOC_PATH = os.path.join(DATA_DIR, "cinelite-sync.json")
LOCK = threading.Lock()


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


def merge(x, y):
    out = {"schema": max(int(x.get("schema", SCHEMA)), int(y.get("schema", SCHEMA)), SCHEMA)}
    latest = 0
    for section in SECTIONS:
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
    for section in SECTIONS:
        value = doc.get(section, {})
        if not isinstance(value, dict):
            return False
        for entry in value.values():
            if not isinstance(entry, dict) or not isinstance(entry.get("updatedAt", 0), (int, float)):
                return False
    return True


def load():
    try:
        with open(DOC_PATH, "r", encoding="utf-8") as f:
            return json.load(f)
    except FileNotFoundError:
        return None


def save(doc):
    os.makedirs(DATA_DIR, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=DATA_DIR, prefix=".sync-", suffix=".json")
    with os.fdopen(fd, "w", encoding="utf-8") as f:
        json.dump(doc, f, ensure_ascii=False, separators=(",", ":"))
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, DOC_PATH)


class Handler(BaseHTTPRequestHandler):
    server_version = "CineLiteSync/1.0"

    def log_message(self, fmt, *args):
        sys.stderr.write("%s %s\n" % (self.address_string(), fmt % args))

    def send_json(self, status, payload):
        body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def authorized(self):
        header = self.headers.get("Authorization", "")
        if not header.startswith("Bearer "):
            return False
        return hmac.compare_digest(header[7:].strip().encode(), TOKEN.encode())

    def do_GET(self):
        path = self.path.split("?", 1)[0].rstrip("/")
        if path == "/health":
            self.send_response(200)
            self.send_header("Content-Type", "text/plain")
            self.send_header("Content-Length", "2")
            self.end_headers()
            self.wfile.write(b"ok")
            return
        if path != "/sync":
            return self.send_json(404, {"error": "not found"})
        if not self.authorized():
            return self.send_json(401, {"error": "unauthorized"})
        with LOCK:
            doc = load()
        if doc is None:
            self.send_response(204)
            self.end_headers()
            return
        self.send_json(200, doc)

    def do_POST(self):
        if self.path.split("?", 1)[0].rstrip("/") != "/sync":
            return self.send_json(404, {"error": "not found"})
        if not self.authorized():
            return self.send_json(401, {"error": "unauthorized"})
        length = int(self.headers.get("Content-Length") or 0)
        if length <= 0 or length > MAX_BODY:
            return self.send_json(413 if length > MAX_BODY else 400, {"error": "invalid body size"})
        try:
            incoming = json.loads(self.rfile.read(length).decode("utf-8"))
        except (ValueError, UnicodeDecodeError):
            return self.send_json(400, {"error": "invalid json"})
        if not valid(incoming):
            return self.send_json(400, {"error": "invalid document"})
        with LOCK:
            current = load() or {}
            merged = merge(current, incoming)
            if merged != current:
                save(merged)
        self.send_json(200, merged)


def main():
    if len(TOKEN) < 16:
        sys.exit("SYNC_TOKEN must be set (at least 16 characters).")
    host = os.environ.get("SYNC_HOST", "0.0.0.0")
    port = int(os.environ.get("SYNC_PORT", "8787"))
    httpd = ThreadingHTTPServer((host, port), Handler)
    print("CineLite sync server listening on %s:%d (data: %s)" % (host, port, DATA_DIR), flush=True)
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
