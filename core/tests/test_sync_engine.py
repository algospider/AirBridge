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

from airbridge_core import config, mac_share, sync_engine, webdav_proxy  # noqa: E402
from airbridge_core.client import PhoneClient  # noqa: E402
from airbridge_core.db import SyncDatabase  # noqa: E402


class SyncAndShareTests(unittest.TestCase):
    def test_default_config_is_realtime_with_no_auto_folder_copying(self):
        cfg = config.default_config()
        self.assertFalse(cfg["auto_sync_enabled"])
        self.assertTrue(cfg["auto_mount_finder"])
        self.assertTrue(cfg["mac_share_enabled"])
        self.assertTrue(all(not f["enabled"] for f in cfg["folders"]))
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
            try:
                db.upsert_state("drop", "notes/a.md", 12, 1000, 12, 1000)
                self.assertEqual(db.get_baseline("drop")["notes/a.md"], (12, 1000, 12, 1000))
                db.log_transfer("drop", "upload", "notes/a.md", 12)
                self.assertEqual(len(db.recent_history()), 1)
                db.remove_state("drop", "notes/a.md")
                self.assertEqual(db.get_baseline("drop"), {})
            finally:
                db.conn.close()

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
                r401 = conn.getresponse()
                r401.read()
                self.assertEqual(r401.status, 401)
                conn.close()

                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("GET", "/api/v1/mac/list", headers=hdrs)
                r200 = conn.getresponse()
                listing = json.loads(r200.read().decode("utf-8"))
                conn.close()
                self.assertEqual([e["name"] for e in listing["entries"]], ["Desktop", "Documents", ".hidden_work"])

                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("GET", "/api/v1/mac/file?path=.ssh/id_ed25519", headers=hdrs)
                r404 = conn.getresponse()
                r404.read()
                self.assertEqual(r404.status, 404)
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
                gchunk = conn.getresponse()
                chunk = gchunk.read()
                conn.close()
                self.assertEqual(chunk, b"456789")

                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("GET", "/api/v1/mac/search?q=range_sample", headers=hdrs)
                sresp = json.loads(conn.getresponse().read().decode("utf-8"))
                conn.close()
                self.assertEqual([e["path"] for e in sresp["entries"]], ["Documents/range_sample.bin"])

                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request(
                    "POST",
                    "/api/v1/mac/rename",
                    body=json.dumps({"path": "Documents/range_sample.bin", "name": "renamed.bin"}),
                    headers={**hdrs, "Content-Type": "application/json"},
                )
                rresp = json.loads(conn.getresponse().read().decode("utf-8"))
                conn.close()
                self.assertTrue(rresp["ok"])
                self.assertEqual(rresp["path"], "Documents/renamed.bin")
                self.assertTrue((root / "Documents" / "renamed.bin").exists())

                paused[0] = True
                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("GET", "/api/v1/mac/list", headers=hdrs)
                r503 = conn.getresponse()
                r503.read()
                self.assertEqual(r503.status, 503)
                conn.close()
            finally:
                srv.stop()

    def test_webdav_proxy_streams_large_payload_and_upload_meta(self):
        import http.server

        payload = b"AIRBRIDGE-STREAM-BLOCK-" * 40000  # ~920 KB > single 128 KB proxy chunk
        stored = {}

        class Upstream(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, *a):
                pass

            def do_PUT(self):
                length = int(self.headers.get("Content-Length", "0"))
                data = self.rfile.read(length)
                stored["data"] = data
                if self.path.startswith("/api/v1/file"):
                    body = json.dumps({"ok": True, "bytes": len(data), "mtimeMs": 1700000123000}).encode("utf-8")
                    self.send_response(200)
                    self.send_header("Content-Type", "application/json")
                    self.send_header("Content-Length", str(len(body)))
                    self.end_headers()
                    self.wfile.write(body)
                else:
                    self.send_response(201)
                    self.send_header("Content-Length", "0")
                    self.end_headers()

            def do_GET(self):
                data = stored.get("data", b"")
                self.send_response(200)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

        srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Upstream)
        up_port = srv.server_address[1]
        threading.Thread(target=srv.serve_forever, daemon=True).start()

        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            proxy_port = s.getsockname()[1]

        proxy = webdav_proxy.WebDavProxyServer(lambda: ("127.0.0.1", up_port, "tok-stream"), proxy_port)
        proxy.start()
        try:
            conn = http.client.HTTPConnection("127.0.0.1", proxy_port, timeout=10)
            conn.request("PUT", "/large.bin", body=payload, headers={"Content-Length": str(len(payload))})
            resp = conn.getresponse()
            resp.read()
            self.assertEqual(resp.status, 201)
            conn.close()

            conn = http.client.HTTPConnection("127.0.0.1", proxy_port, timeout=10)
            conn.request("GET", "/large.bin")
            g_resp = conn.getresponse()
            downloaded = g_resp.read()
            conn.close()
            self.assertEqual(g_resp.status, 200)
            self.assertEqual(downloaded, payload)

            with tempfile.TemporaryDirectory() as td:
                f = Path(td) / "sample.bin"
                f.write_bytes(b"hello-sync")
                client = PhoneClient("127.0.0.1", up_port, "tok-stream")
                try:
                    sent, remote_mtime = client.upload_file_with_meta(f, "Drop/sample.bin")
                    self.assertEqual(sent, 10)
                    self.assertEqual(remote_mtime, 1700000123000)
                finally:
                    client.close()
        finally:
            proxy.stop()
            srv.shutdown()
            srv.server_close()

    def test_unmount_finder_handles_timeouts_safely(self):
        import subprocess
        from unittest import mock

        cfg = {"mount_point": "/tmp/nonexistent_airbridge_mount_test"}
        with mock.patch("airbridge_core.webdav_proxy.is_mounted", return_value=True), \
             mock.patch("airbridge_core.webdav_proxy.subprocess.run", side_effect=subprocess.TimeoutExpired("umount", 4)):
            ok, msg = webdav_proxy.unmount_finder(cfg)
        self.assertFalse(ok)
        self.assertIn("timed out", msg.lower())


if __name__ == "__main__":
    unittest.main()
