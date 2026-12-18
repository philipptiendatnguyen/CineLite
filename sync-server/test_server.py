"""Run with: python -m unittest discover sync-server"""

import json
import os
import tempfile
import threading
import unittest
import urllib.error
import urllib.request

os.environ["SYNC_TOKEN"] = "test-token-0123456789"
os.environ["SYNC_DATA"] = tempfile.mkdtemp()

import server  # noqa: E402  (reads its configuration on import)


class ServerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        server.Handler.log_message = lambda *a: None
        cls.httpd = server.Server(("127.0.0.1", 0), server.Handler)
        cls.base = "http://127.0.0.1:%d" % cls.httpd.server_address[1]
        threading.Thread(target=cls.httpd.serve_forever, daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.httpd.shutdown()
        cls.httpd.server_close()

    def call(self, path, body=None, auth=True, device="a", raw=None):
        data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
        req = urllib.request.Request(self.base + path, data=data, headers={"X-Device": device})
        if auth:
            req.add_header("Authorization", "Bearer " + server.TOKEN)
        try:
            with urllib.request.urlopen(req, timeout=5) as r:
                text = r.read().decode()
                return r.status, json.loads(text) if text[:1] in "[{" and text else text
        except urllib.error.HTTPError as e:
            return e.code, None

    def events(self, path, device="a"):
        req = urllib.request.Request(self.base + path, headers={"Authorization": "Bearer " + server.TOKEN, "X-Device": device})
        return urllib.request.urlopen(req, timeout=10)

    def next_event(self, stream):
        name = None
        while True:
            line = stream.readline().decode().strip()
            if line.startswith("event:"):
                name = line[6:].strip()
            elif line.startswith("data:"):
                return name, line[5:].strip()

    def test_merge_keeps_unknown_sections_and_tombstones(self):
        a = {"seen": {"main/movie:1": {"at": 1, "updatedAt": 5}}, "watchlist": {"movie:1": {"updatedAt": 9}}}
        b = {"seen": {"main/movie:1": {"at": 1, "updatedAt": 5, "deleted": True}}, "watchlist": {"movie:1": {"updatedAt": 3}}}
        m = server.merge(a, b)
        self.assertTrue(m["seen"]["main/movie:1"]["deleted"])
        self.assertEqual(m, server.merge(b, a))
        self.assertEqual(9, m["updatedAt"])

    def test_sync_is_pushed_live(self):
        with self.events("/events") as s:
            self.assertEqual(("hello", server.VERSION), self.next_event(s))
            status, _ = self.call("/sync", {"prefs": {"accentColor": {"value": "FF3B4E", "updatedAt": 10}}}, device="phone")
            self.assertEqual(200, status)
            self.assertEqual(("sync", "phone"), self.next_event(s))

    def test_auth(self):
        for path in ("/sync", "/events", "/snapshots", "/party/ABCD/events"):
            self.assertEqual(401, self.call(path, auth=False)[0])
        self.assertEqual(401, self.call("/link/" + "0" * 32, raw=b"x", auth=False)[0])

    def test_link_works_once_and_limits_guessing(self):
        links = server.Links()
        key = "a" * 32
        self.assertTrue(links.put(key, b"sealed", now=1000))
        self.assertEqual(b"sealed", links.take(key, "ip", now=1001))
        self.assertIsNone(links.take(key, "ip", now=1002))
        links.put(key, b"sealed", now=1000)
        self.assertIsNone(links.take(key, "other", now=1000 + server.LINK_SECONDS + 1))
        for _ in range(10):
            links.take("b" * 32, "guesser", now=2000)
        self.assertIs(False, links.take(key, "guesser", now=2001))
        self.assertIsNone(links.take("c" * 32, "guesser", now=2100))

    def test_link_over_http(self):
        key = "0123456789abcdef" * 2
        self.assertEqual(200, self.call("/link/" + key, raw=b"CLS1sealed")[0])
        self.assertEqual((200, "CLS1sealed"), self.call("/link/" + key, auth=False))
        self.assertEqual(404, self.call("/link/" + key, auth=False)[0])
        self.assertEqual(400, self.call("/link/short", raw=b"x")[0])

    def test_snapshots_keep_fifteen(self):
        for i in range(20):
            server.take_snapshot({"updatedAt": i}, now=10_000 + i * server.SNAPSHOT_GAP)
        server.take_snapshot({"updatedAt": 99}, now=10_000 + 19 * server.SNAPSHOT_GAP + 5)
        status, ids = self.call("/snapshots")
        self.assertEqual((200, 15), (status, len(ids)))
        self.assertEqual(19, self.call("/snapshots/%d" % ids[0])[1]["updatedAt"])
        self.assertEqual(404, self.call("/snapshots/1")[0])

    def test_party_shares_state(self):
        room = self.call("/party", {})[1]["room"]
        self.assertEqual(4, len(room))
        self.call("/party/%s/join" % room, {"id": "a", "name": "Wohnzimmer"})
        with self.events("/party/%s/events" % room) as s:
            self.assertEqual("party", self.next_event(s)[0])
            self.call("/party/%s/join" % room.lower(), {"id": "b", "name": "Handy"}, device="b")
            self.assertEqual(2, len(json.loads(self.next_event(s)[1])["members"]))
            self.call("/party/%s/ready" % room, {"id": "b", "ready": True}, device="b")
            self.assertTrue(json.loads(self.next_event(s)[1])["members"][1]["ready"])
            media = {"id": 603, "type": "movie", "title": "Matrix"}
            self.call("/party/%s/state" % room, {"media": media, "playing": True, "position": 61.5}, device="b")
            state = json.loads(self.next_event(s)[1])
            self.assertEqual((61.5, True, "b"), (state["position"], state["playing"], state["by"]))
            self.assertFalse(any(m["ready"] for m in state["members"]))
        self.assertEqual(400, self.call("/party/%s/state" % room, {"position": "x"})[0])
        self.assertEqual(404, self.call("/party/ZZZZ/join", {"id": "a"})[0])

    def test_party_age_and_leave(self):
        rooms = server.Rooms()
        code = rooms.open(now=100)["room"]
        rooms.act(code, "join", {"id": "a"}, "a", now=100)
        rooms.act(code, "state", {"playing": True, "position": 10}, "a", now=100)
        self.assertEqual(3000, rooms.get(code, now=103)["age"])
        self.assertEqual([], rooms.act(code, "leave", {"id": "a"}, "a", now=104)["members"])
        self.assertIsNone(rooms.get(code))


if __name__ == "__main__":
    unittest.main()
