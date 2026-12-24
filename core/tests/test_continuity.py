#!/usr/bin/env python3
import base64
import http.client
import json
import socket
import sys
import tempfile
import threading
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from airbridge_core import config, continuity, mac_share  # noqa: E402
from airbridge_core.db import SyncDatabase  # noqa: E402


class ContinuityCoreTests(unittest.TestCase):
    def test_continuity_defaults_present_in_config(self):
        cfg = config.default_config()
        c = cfg["continuity"]
        self.assertTrue(c["clipboard_sync"])
        self.assertTrue(c["notification_sync"])
        self.assertTrue(c["sms_sync"])
        self.assertTrue(c["call_sync"])
        self.assertTrue(c["media_sync"])
        self.assertFalse(c["handoff_auto_open"])
        self.assertEqual(c["muted_notification_packages"], [])

    def test_clipboard_deduplication_echo_prevention_and_size_limit(self):
        with tempfile.TemporaryDirectory() as td:
            db = SyncDatabase(Path(td) / "sync.db")
            try:
                hub = continuity.ContinuityHub(db)
                item1, forward1 = hub.ingest_clipboard(
                    origin="phone",
                    kind="text",
                    text="hello s25",
                    mime="text/plain",
                )
                self.assertTrue(forward1)
                self.assertEqual(item1["text"], "hello s25")
                self.assertEqual(len(item1["hash"]), 64)

                # Identical content arriving from Mac right after applying phone clip must NOT loop
                _, forward_echo = hub.ingest_clipboard(
                    origin="mac",
                    kind="text",
                    text="hello s25",
                    mime="text/plain",
                )
                self.assertFalse(forward_echo)

                # Oversized image (>8 MB) raises ValueError
                huge_b64 = base64.b64encode(b"x" * (8 * 1024 * 1024 + 10)).decode("ascii")
                with self.assertRaises(ValueError):
                    hub.ingest_clipboard(origin="phone", kind="image", image_base64=huge_b64, mime="image/png")

                # Persistence survives reload
                history = db.recent_clipboard(limit=10)
                self.assertEqual(len(history), 1)
                self.assertEqual(history[0]["hash"], item1["hash"])
            finally:
                db.conn.close()

    def test_notification_mute_filter_store_and_dismiss(self):
        with tempfile.TemporaryDirectory() as td:
            db = SyncDatabase(Path(td) / "sync.db")
            try:
                hub = continuity.ContinuityHub(db, muted_packages={"com.spam.app"})
                accepted = hub.ingest_notification({
                    "key": "0|com.spam.app|1",
                    "pkg": "com.spam.app",
                    "appName": "Spam",
                    "title": "Buy now",
                    "text": "Promo",
                    "postTime": 1000,
                })
                self.assertFalse(accepted)
                self.assertEqual(hub.snapshot()["notifications"], [])

                accepted2 = hub.ingest_notification({
                    "key": "0|com.whatsapp|42",
                    "pkg": "com.whatsapp",
                    "appName": "WhatsApp",
                    "title": "Alex",
                    "text": "On my way",
                    "postTime": 2000,
                    "actions": [{"index": 0, "title": "Reply", "hasRemoteInput": True}],
                })
                self.assertTrue(accepted2)
                self.assertEqual(len(hub.snapshot()["notifications"]), 1)

                hub.dismiss_notification("0|com.whatsapp|42")
                self.assertEqual(hub.snapshot()["notifications"], [])
            finally:
                db.conn.close()

    def test_sse_subscriber_receives_call_media_and_handoff_events(self):
        with tempfile.TemporaryDirectory() as td:
            db = SyncDatabase(Path(td) / "sync.db")
            try:
                hub = continuity.ContinuityHub(db)
                sub = hub.subscribe()
                try:
                    hub.update_call_state({"state": "ringing", "number": "+15551234567", "displayName": "Mom"})
                    hub.update_media_state({"title": "Midnight City", "artist": "M83", "isPlaying": True})
                    hub.ingest_handoff({"origin": "phone", "kind": "url", "url": "https://example.com", "title": "Example"})

                    ev1 = sub.get(timeout=1.0)
                    ev2 = sub.get(timeout=1.0)
                    ev3 = sub.get(timeout=1.0)
                    self.assertEqual(ev1["type"], "call_state")
                    self.assertEqual(ev2["type"], "media_state")
                    self.assertEqual(ev3["type"], "handoff")
                    snap = hub.snapshot()
                    self.assertEqual(snap["callState"]["displayName"], "Mom")
                    self.assertEqual(snap["mediaState"]["title"], "Midnight City")
                    self.assertEqual(snap["lastHandoff"]["url"], "https://example.com")
                finally:
                    hub.unsubscribe(sub)
            finally:
                db.conn.close()

    def test_mac_share_continuity_event_endpoint_auth_and_delivery(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            db = SyncDatabase(root / "sync.db")
            hub = continuity.ContinuityHub(db)

            with socket.socket() as s:
                s.bind(("127.0.0.1", 0))
                port = s.getsockname()[1]

            cfg = {"token": "tok-cont-1234567890", "mac_share_root": str(root), "mac_share_port": port}
            paused = [False]
            srv = mac_share.MacShareServer(lambda: cfg, lambda: paused[0], continuity_hub=hub)
            srv.start()
            try:
                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("POST", "/api/v1/continuity/event", body=b"{}")
                r401 = conn.getresponse()
                r401.read()
                self.assertEqual(r401.status, 401)
                conn.close()

                hdrs = {
                    "X-AirBridge-Token": cfg["token"],
                    "Content-Type": "application/json",
                    "Connection": "close",
                }
                payload = json.dumps({
                    "type": "notification",
                    "payload": {
                        "key": "0|com.google.android.apps.messaging|7",
                        "pkg": "com.google.android.apps.messaging",
                        "appName": "Messages",
                        "title": "Sam",
                        "text": "Coffee at 4?",
                        "postTime": 1700000000000,
                    },
                }).encode("utf-8")
                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("POST", "/api/v1/continuity/event", body=payload, headers=hdrs)
                r200 = conn.getresponse()
                body = json.loads(r200.read().decode("utf-8"))
                conn.close()
                self.assertEqual(r200.status, 200)
                self.assertTrue(body["ok"])
                self.assertEqual(len(hub.snapshot()["notifications"]), 1)

                # Mac info should include battery / host fields without failing
                conn = http.client.HTTPConnection("127.0.0.1", port, timeout=3)
                conn.request("GET", "/api/v1/mac/info", headers=hdrs)
                minfo = json.loads(conn.getresponse().read().decode("utf-8"))
                conn.close()
                self.assertIn("name", minfo)
                self.assertIn("continuityReady", minfo)

                # Camera capture result saves image cleanly
                cam_b64 = base64.b64encode(b"\xff\xd8\xff\xe0MOCKJPEG").decode("ascii")
                cam_res = hub.ingest_camera_result(
                    {"requestId": "req-1", "mode": "document", "imageBase64": cam_b64, "mime": "image/jpeg"},
                    save_dir=root / "Desktop",
                )
                self.assertTrue(Path(cam_res["localPath"]).exists())
                self.assertEqual(cam_res["mode"], "scan")
            finally:
                srv.stop()
                db.conn.close()

    def test_ui_server_continuity_state_and_clipboard_forward(self):
        import http.server
        from airbridge_core import daemon

        forwarded = []

        class FakePhone(http.server.BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_POST(self):
                length = int(self.headers.get("Content-Length", "0"))
                body = json.loads(self.rfile.read(length).decode("utf-8"))
                forwarded.append((self.path, body))
                out = json.dumps({"ok": True}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Length", str(len(out)))
                self.end_headers()
                self.wfile.write(out)

        phone_srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FakePhone)
        phone_port = phone_srv.server_address[1]
        threading.Thread(target=phone_srv.serve_forever, daemon=True).start()

        with tempfile.TemporaryDirectory() as td:
            td_path = Path(td)
            db = SyncDatabase(td_path / "sync.db")
            with socket.socket() as s:
                s.bind(("127.0.0.1", 0))
                ui_port = s.getsockname()[1]

            cfg = {
                **config.default_config(),
                "host": "127.0.0.1",
                "port": phone_port,
                "token": "ui-tok-123",
                "ui_port": ui_port,
                "mac_share_root": str(td_path),
            }
            orig_load = daemon.load_config
            orig_save = daemon.save_config
            daemon.load_config = lambda: cfg
            daemon.save_config = lambda c: cfg.update(c)
            stop_ev = threading.Event()
            dstate = daemon.DaemonState(cfg, db, stop_event=stop_ev)
            ui_srv = daemon.start_ui_server(dstate)
            try:
                conn = http.client.HTTPConnection("127.0.0.1", ui_port, timeout=3)
                conn.request(
                    "POST",
                    "/api/continuity/clipboard/push",
                    body=json.dumps({"origin": "mac", "kind": "text", "text": "synced from mac"}).encode("utf-8"),
                    headers={"Content-Type": "application/json", "Connection": "close"},
                )
                resp = json.loads(conn.getresponse().read().decode("utf-8"))
                conn.close()
                self.assertTrue(resp["ok"])
                self.assertTrue(resp["pushedToPhone"])
                self.assertEqual(forwarded[0][0], "/api/v1/continuity/clipboard")
                self.assertEqual(forwarded[0][1]["text"], "synced from mac")

                conn = http.client.HTTPConnection("127.0.0.1", ui_port, timeout=3)
                conn.request("GET", "/api/continuity/state", headers={"Connection": "close"})
                state_resp = json.loads(conn.getresponse().read().decode("utf-8"))
                conn.close()
                self.assertEqual(state_resp["clipboard"]["text"], "synced from mac")

                # Verify s25-media control forwards to Phone /api/v1/continuity/media-bridge
                conn = http.client.HTTPConnection("127.0.0.1", ui_port, timeout=3)
                conn.request(
                    "POST",
                    "/api/continuity/s25-media",
                    body=json.dumps({"camera": True, "mic": True, "facing": "front", "torch": False}).encode("utf-8"),
                    headers={"Content-Type": "application/json", "Connection": "close"},
                )
                mresp = json.loads(conn.getresponse().read().decode("utf-8"))
                conn.close()
                self.assertTrue(mresp["ok"])
                self.assertEqual(forwarded[-1][0], "/api/v1/continuity/media-bridge")
                self.assertEqual(forwarded[-1][1]["facing"], "front")
            finally:
                stop_ev.set()
                ui_srv.shutdown()
                ui_srv.server_close()
                phone_srv.shutdown()
                phone_srv.server_close()
                daemon.load_config = orig_load
                daemon.save_config = orig_save
                db.conn.close()

    def test_mac_info_reports_media_port(self):
        with tempfile.TemporaryDirectory() as td:
            info = mac_share.get_mac_storage_info(Path(td), media_port=8789)
            self.assertEqual(info["mediaPort"], 8789)

    def test_shared_note_persists_and_broadcasts_sse(self):
        with tempfile.TemporaryDirectory() as td:
            db = SyncDatabase(Path(td) / "sync.db")
            try:
                hub = continuity.ContinuityHub(db)
                sub = hub.subscribe()
                try:
                    note = hub.update_note(origin="mac", text="Buy milk & cables")
                    self.assertEqual(note["text"], "Buy milk & cables")
                    ev = sub.get(timeout=1.0)
                    self.assertEqual(ev["type"], "note")
                    self.assertEqual(ev["payload"]["text"], "Buy milk & cables")
                finally:
                    hub.unsubscribe(sub)

                # Reload from SQLite
                hub2 = continuity.ContinuityHub(db)
                self.assertEqual(hub2.snapshot()["sharedNote"]["text"], "Buy milk & cables")
            finally:
                db.conn.close()

    def test_stale_webdav_mount_detected_when_listdir_fails(self):
        from unittest import mock
        from airbridge_core import webdav_proxy

        with tempfile.TemporaryDirectory() as td:
            mp = Path(td)
            with mock.patch("airbridge_core.webdav_proxy.is_mounted", return_value=True), \
                 mock.patch("airbridge_core.webdav_proxy.os.listdir", side_effect=FileNotFoundError("stale")):
                self.assertFalse(webdav_proxy.is_mount_healthy(mp))

            with mock.patch("airbridge_core.webdav_proxy.is_mounted", return_value=True), \
                 mock.patch("airbridge_core.webdav_proxy.os.listdir", return_value=["DCIM"]):
                self.assertTrue(webdav_proxy.is_mount_healthy(mp))

    def test_mount_finder_unmounts_stale_mount_before_remounting(self):
        from unittest import mock
        from airbridge_core import webdav_proxy

        with tempfile.TemporaryDirectory() as td:
            mp = Path(td) / "Phone"
            cfg = {"mount_point": str(mp), "dav_proxy_port": 18787, "device_name": "Galaxy S25"}
            with mock.patch("airbridge_core.webdav_proxy.is_mounted", return_value=True), \
                 mock.patch("airbridge_core.webdav_proxy.is_mount_healthy", return_value=False), \
                 mock.patch("airbridge_core.webdav_proxy.unmount_finder", return_value=(True, "Unmounted")) as unm, \
                 mock.patch("airbridge_core.webdav_proxy.subprocess.run") as subrun:
                subrun.return_value = mock.Mock(returncode=0, stdout="", stderr="")
                ok, msg = webdav_proxy.mount_finder(cfg)
                self.assertTrue(ok)
                self.assertIn("Mounted", msg)
                unm.assert_called_once()
                subrun.assert_called_once()

    def test_shutdown_unblocks_sse_stream_immediately_and_pause_stops_phone_media(self):
        import http.server
        import time as _time
        from unittest import mock
        from airbridge_core import daemon

        calls = []

        class FakePhone(http.server.BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_POST(self):
                length = int(self.headers.get("Content-Length", "0"))
                body = json.loads(self.rfile.read(length).decode("utf-8")) if length else {}
                calls.append((self.path, body))
                out = json.dumps({"ok": True}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Length", str(len(out)))
                self.end_headers()
                self.wfile.write(out)

        phone_srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FakePhone)
        phone_port = phone_srv.server_address[1]
        threading.Thread(target=phone_srv.serve_forever, daemon=True).start()

        with tempfile.TemporaryDirectory() as td:
            td_path = Path(td)
            db = SyncDatabase(td_path / "sync.db")
            with socket.socket() as s:
                s.bind(("127.0.0.1", 0))
                ui_port = s.getsockname()[1]

            cfg = {
                **config.default_config(),
                "host": "127.0.0.1",
                "port": phone_port,
                "token": "ui-tok-123",
                "ui_port": ui_port,
                "mount_point": str(td_path / "Phone"),
                "mac_share_root": str(td_path),
            }
            orig_load = daemon.load_config
            orig_save = daemon.save_config
            daemon.load_config = lambda: cfg
            daemon.save_config = lambda c: cfg.update(c)
            stop_ev = threading.Event()
            dstate = daemon.DaemonState(cfg, db, stop_event=stop_ev)
            ui_srv = daemon.start_ui_server(dstate)
            try:
                stream_ended = threading.Event()

                def _read_sse():
                    c = http.client.HTTPConnection("127.0.0.1", ui_port, timeout=4.0)
                    c.request("GET", "/api/continuity/stream")
                    resp = c.getresponse()
                    # Read initial snapshot line then drain until EOF
                    resp.readline()
                    resp.read()
                    c.close()
                    stream_ended.set()

                t = threading.Thread(target=_read_sse, daemon=True)
                t.start()
                _time.sleep(0.15)

                with mock.patch("airbridge_core.daemon.unmount_finder", return_value=(True, "ok")), \
                     mock.patch("airbridge_core.daemon.stop_scrcpy_processes") as sc_stop:
                    conn = http.client.HTTPConnection("127.0.0.1", ui_port, timeout=3)
                    conn.request("POST", "/api/pause", body=b"{}", headers={"Content-Type": "application/json", "Connection": "close"})
                    p_resp = json.loads(conn.getresponse().read().decode("utf-8"))
                    conn.close()
                    self.assertTrue(p_resp["paused"])
                    sc_stop.assert_called()

                    _time.sleep(0.2)
                    self.assertTrue(any(path == "/api/v1/continuity/media-bridge" and not body.get("camera") and not body.get("mic") for path, body in calls))

                    t0 = _time.monotonic()
                    conn = http.client.HTTPConnection("127.0.0.1", ui_port, timeout=3)
                    conn.request("POST", "/api/shutdown", body=b"{}", headers={"Content-Type": "application/json", "Connection": "close"})
                    s_resp = json.loads(conn.getresponse().read().decode("utf-8"))
                    conn.close()
                    self.assertTrue(s_resp["shuttingDown"])
                    self.assertTrue(stream_ended.wait(timeout=1.2), "SSE stream did not close quickly on shutdown")
                    self.assertLess(_time.monotonic() - t0, 1.2)
            finally:
                stop_ev.set()
                if hasattr(dstate.continuity, "close_all"):
                    dstate.continuity.close_all()
                ui_srv.shutdown()
                ui_srv.server_close()
                phone_srv.shutdown()
                phone_srv.server_close()
                daemon.load_config = orig_load
                daemon.save_config = orig_save
                db.conn.close()

    def test_kill_pid_cleanly_escalates_sigterm_to_sigkill(self):
        import signal as _sig
        from unittest import mock
        from airbridge_core import daemon

        sent = []
        alive_calls = {"n": 0}

        def fake_alive(pid):
            alive_calls["n"] += 1
            return alive_calls["n"] < 5

        def fake_kill(pid, sig):
            sent.append((pid, sig))

        with mock.patch("airbridge_core.daemon._pid_alive", side_effect=fake_alive), \
             mock.patch("airbridge_core.daemon.os.kill", side_effect=fake_kill):
            daemon._kill_pid_cleanly(42424, wait_term_sec=0.05)

        self.assertEqual(sent[0], (42424, _sig.SIGTERM))
        self.assertEqual(sent[-1], (42424, _sig.SIGKILL))

    def test_get_mirror_capabilities_does_not_block_with_adb_connect(self):
        from unittest import mock

        cmds = []

        def fake_run(cmd, **kwargs):
            cmds.append(cmd)
            return mock.Mock(returncode=0, stdout="List of devices attached\n\n")

        with mock.patch("airbridge_core.continuity._find_bin", return_value="/opt/homebrew/bin/adb"), \
             mock.patch("airbridge_core.continuity.subprocess.run", side_effect=fake_run):
            res = continuity.get_mirror_capabilities({"host": "192.0.2.50", "adb_serial": ""})

        self.assertFalse(res["mirrorReady"])
        self.assertFalse(any("connect" in c for c in cmds))

    def test_wireless_pair_and_s25_screen_controls_forward_without_adb(self):
        import http.server
        from airbridge_core import daemon

        seen = []

        class FakePhone(http.server.BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_POST(self):
                length = int(self.headers.get("Content-Length", "0"))
                body = json.loads(self.rfile.read(length).decode("utf-8")) if length else {}
                seen.append(("POST", self.path, body))
                if self.path == "/api/v1/pair/request":
                    out = json.dumps({"ok": True, "requestId": "pair-1", "code": body["code"], "model": "SM-S931W"}).encode("utf-8")
                else:
                    out = json.dumps({"ok": True}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Length", str(len(out)))
                self.end_headers()
                self.wfile.write(out)

            def do_GET(self):
                seen.append(("GET", self.path, {}))
                if self.path.startswith("/api/v1/pair/status"):
                    out = json.dumps({"ok": True, "status": "approved", "approved": True, "token": "new-tok-999", "model": "SM-S931W"}).encode("utf-8")
                else:
                    out = json.dumps({"ok": True}).encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Length", str(len(out)))
                self.end_headers()
                self.wfile.write(out)

        phone_srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FakePhone)
        phone_port = phone_srv.server_address[1]
        threading.Thread(target=phone_srv.serve_forever, daemon=True).start()

        with tempfile.TemporaryDirectory() as td:
            td_path = Path(td)
            db = SyncDatabase(td_path / "sync.db")
            with socket.socket() as s:
                s.bind(("127.0.0.1", 0))
                ui_port = s.getsockname()[1]
            cfg = {**config.default_config(), "host": "127.0.0.1", "port": phone_port, "token": "", "ui_port": ui_port, "mac_share_root": str(td_path)}
            orig_load = daemon.load_config
            orig_save = daemon.save_config
            daemon.load_config = lambda: cfg
            daemon.save_config = lambda c: cfg.update(c)
            stop_ev = threading.Event()
            dstate = daemon.DaemonState(cfg, db, stop_event=stop_ev)
            ui_srv = daemon.start_ui_server(dstate)
            try:
                conn = http.client.HTTPConnection("127.0.0.1", ui_port, timeout=3)
                conn.request("POST", "/api/pair/start", body=json.dumps({"host": "127.0.0.1", "macName": "TestMac"}).encode("utf-8"), headers={"Content-Type": "application/json", "Connection": "close"})
                pr = json.loads(conn.getresponse().read().decode("utf-8"))
                conn.close()
                self.assertTrue(pr["ok"])
                self.assertEqual(pr["requestId"], "pair-1")

                conn = http.client.HTTPConnection("127.0.0.1", ui_port, timeout=3)
                conn.request("POST", "/api/pair/poll", body=json.dumps({"host": "127.0.0.1", "requestId": "pair-1"}).encode("utf-8"), headers={"Content-Type": "application/json", "Connection": "close"})
                pl = json.loads(conn.getresponse().read().decode("utf-8"))
                conn.close()
                self.assertTrue(pl["approved"])
                self.assertEqual(cfg["token"], "new-tok-999")

                conn = http.client.HTTPConnection("127.0.0.1", ui_port, timeout=3)
                conn.request("POST", "/api/continuity/s25-screen/input", body=json.dumps({"action": "tap", "x": 0.4, "y": 0.6}).encode("utf-8"), headers={"Content-Type": "application/json", "Connection": "close"})
                inp = json.loads(conn.getresponse().read().decode("utf-8"))
                conn.close()
                self.assertTrue(inp["ok"])
                self.assertEqual(seen[-1][1], "/api/v1/continuity/screen/input")
            finally:
                stop_ev.set()
                dstate.continuity.close_all()
                ui_srv.shutdown()
                ui_srv.server_close()
                phone_srv.shutdown()
                phone_srv.server_close()
                daemon.load_config = orig_load
                daemon.save_config = orig_save
                db.conn.close()


if __name__ == "__main__":
    unittest.main()
