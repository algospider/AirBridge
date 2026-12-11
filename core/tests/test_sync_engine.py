#!/usr/bin/env python3
import http.client
import json
import socket
import sys
import tempfile
import threading
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from airbridge_core import mac_share, sync_engine, webdav_proxy  # noqa: E402
from airbridge_core.db import SyncDatabase  # noqa: E402


class SyncAndShareTests(unittest.TestCase):
    def test_phone_to_mac_downloads_new_and_updated_never_deletes_remote(self):
        local = {
            "IMG_001.jpg": sync_engine.FileMeta("IMG_001.jpg", 100, 10000),
            "MAC_ONLY.jpg": sync_engine.FileMeta("MAC_ONLY.jpg", 200, 10000),
        }
        remote = {
            "IMG_001.jpg": sync_engine.FileMeta("IMG_001.jpg", 120, 20000),
            "IMG_002.jpg": sync_engine.FileMeta("IMG_002.jpg", 300, 30000),
        }
        baseline = {"IMG_001.jpg": (100, 10000, 100, 10000)}
        actions = sync_engine.compute_sync_plan("phone_to_mac", local, remote, baseline)
        self.assertEqual({(a.op, a.rel_path) for a in actions}, {("download", "IMG_001.jpg"), ("download", "IMG_002.jpg")})

    def test_two_way_propagates_adds_edits_deletes_and_preserves_conflicts(self):
        local = {
            "unchanged.txt": sync_engine.FileMeta("unchanged.txt", 10, 1000),
            "edited_mac.txt": sync_engine.FileMeta("edited_mac.txt", 22, 5000),
            "new_mac.txt": sync_engine.FileMeta("new_mac.txt", 30, 5000),
            "both_changed.txt": sync_engine.FileMeta("both_changed.txt", 50, 9000),
            "deleted_on_phone.txt": sync_engine.FileMeta("deleted_on_phone.txt", 10, 1000),
        }
        remote = {
            "unchanged.txt": sync_engine.FileMeta("unchanged.txt", 10, 1000),
            "edited_mac.txt": sync_engine.FileMeta("edited_mac.txt", 10, 1000),
            "new_phone.txt": sync_engine.FileMeta("new_phone.txt", 40, 6000),
            "both_changed.txt": sync_engine.FileMeta("both_changed.txt", 45, 7000),
            "deleted_on_mac.txt": sync_engine.FileMeta("deleted_on_mac.txt", 10, 1000),
        }
        baseline = {
            k: (10, 1000, 10, 1000)
            for k in ("unchanged.txt", "edited_mac.txt", "both_changed.txt", "deleted_on_phone.txt", "deleted_on_mac.txt")
        }
        actions = sync_engine.compute_sync_plan("two_way", local, remote, baseline)
        self.assertEqual(
            {(a.op, a.rel_path) for a in actions},
            {
                ("upload", "edited_mac.txt"),
                ("upload", "new_mac.txt"),
                ("download", "new_phone.txt"),
                ("conflict_upload", "both_changed.txt"),
                ("delete_local", "deleted_on_phone.txt"),
                ("delete_remote", "deleted_on_mac.txt"),
            },
        )

    def test_sync_db_roundtrip(self):
        with tempfile.TemporaryDirectory() as td:
            db = SyncDatabase(Path(td) / "sync.db")
            db.upsert_state("drop", "notes/a.md", 12, 1000, 12, 1000)
            self.assertEqual(db.get_baseline("drop")["notes/a.md"], (12, 1000, 12, 1000))
            db.log_transfer("drop", "upload", "notes/a.md", 12)
            self.assertEqual(len(db.recent_history()), 1)
            db.remove_state("drop", "notes/a.md")
            self.assertEqual(db.get_baseline("drop"), {})

    def test_nomedia_folder_excluded_from_scan(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "normal.jpg").write_bytes(b"img-ok")
            (root / "PrivateCache").mkdir()
            (root / "PrivateCache" / ".nomedia").write_text("", encoding="utf-8")
            (root / "PrivateCache" / "sticker.webp").write_bytes(b"skip-me")
            (root / ".thumbnails").mkdir()
            (root / ".thumbnails" / "thumb.jpg").write_bytes(b"skip-thumb")

            scanned = sync_engine.scan_local_folder(root, skip_nomedia=True)
            self.assertEqual(set(scanned.keys()), {"normal.jpg"})

    def test_webdav_proxy_injects_token_and_rewrites_destination(self):
        import http.server

        captured = {}

        class Upstream(http.server.BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_MOVE(self):
                captured["token"] = self.headers.get("X-AirBridge-Token")
                captured["dest"] = self.headers.get("Destination")
                self.send_response(204)
                self.send_header("Content-Length", "0")
                self.end_headers()

        srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Upstream)
        up_port = srv.server_address[1]
        threading.Thread(target=srv.serve_forever, daemon=True).start()

        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            proxy_port = s.getsockname()[1]
        proxy = webdav_proxy.WebDavProxyServer(lambda: ("127.0.0.1", up_port, "secret-tok-123"), proxy_port)
        proxy.start()
        try:
            conn = http.client.HTTPConnection("127.0.0.1", proxy_port, timeout=5)
            conn.request("MOVE", "/AirBridgeDrop/a.txt", headers={"Destination": f"http://127.0.0.1:{proxy_port}/AirBridgeDrop/b.txt"})
            resp = conn.getresponse()
            resp.read()
            conn.close()
            self.assertEqual(resp.status, 204)
            self.assertEqual(captured.get("token"), "secret-tok-123")
            self.assertEqual(captured.get("dest"), f"http://127.0.0.1:{up_port}/AirBridgeDrop/b.txt")
        finally:
            proxy.stop()
            srv.shutdown()
            srv.server_close()

    def test_mac_share_security_range_head_stat_and_sorting(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            (root / "Desktop").mkdir()
            (root / ".hidden_work").mkdir()
            (root / "Documents").mkdir()
            (root / "Documents" / "range_sample.bin").write_bytes(b"0123456789ABCDEF")
            (root / ".ssh").mkdir()
            (root / ".ssh" / "id_ed25519").write_text("PRIVATE-KEY", encoding="utf-8")
            (root / ".env").write_text("SECRET=1", encoding="utf-8")

            with socket.socket() as s:
                s.bind(("127.0.0.1", 0))
                port = s.getsockname()[1]

            cfg = {"token": "tok-range-123", "mac_share_root": str(root), "mac_share_port": port}
            paused = [False]
            srv = mac_share.MacShareServer(lambda: cfg, lambda: paused[0])
            srv.start()
            try:
                hdrs = {"X-AirBridge-Token": "tok-range-123", "Connection": "close"}
                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("GET", "/api/v1/mac/list")
                self.assertEqual(conn.getresponse().status, 401)
                conn.close()

                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("GET", "/api/v1/mac/list", headers=hdrs)
                listing = json.loads(conn.getresponse().read().decode("utf-8"))
                conn.close()
                self.assertEqual([e["name"] for e in listing["entries"]], ["Desktop", "Documents", ".hidden_work"])

                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("GET", "/api/v1/mac/file?path=.ssh/id_ed25519", headers=hdrs)
                self.assertEqual(conn.getresponse().status, 404)
                conn.close()

                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("GET", "/api/v1/mac/stat?path=Documents/range_sample.bin", headers=hdrs)
                stat_data = json.loads(conn.getresponse().read().decode("utf-8"))
                conn.close()
                self.assertEqual(stat_data["size"], 16)

                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("HEAD", "/api/v1/mac/file?path=Documents/range_sample.bin", headers=hdrs)
                hresp = conn.getresponse()
                hresp.read()
                self.assertEqual(hresp.status, 200)
                self.assertEqual(hresp.getheader("Accept-Ranges"), "bytes")
                conn.close()

                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("GET", "/api/v1/mac/file?path=Documents/range_sample.bin", headers={**hdrs, "Range": "bytes=4-9"})
                chunk = conn.getresponse().read()
                conn.close()
                self.assertEqual(chunk, b"456789")

                paused[0] = True
                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("GET", "/api/v1/mac/list", headers=hdrs)
                self.assertEqual(conn.getresponse().status, 503)
                conn.close()
            finally:
                srv.stop()


if __name__ == "__main__":
    unittest.main()
