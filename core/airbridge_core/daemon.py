"""Local Control API, mDNS daemon lifecycle, clean zero-process stop, and USB provisioning."""

from __future__ import annotations

import http.server
import json
import os
import re
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, Dict, List, Optional

from .client import _DIRECT_OPENER, PhoneClient
from .config import (
    ANDROID_PKG,
    APP_DIR,
    DEFAULT_DAV_PROXY_PORT,
    DEFAULT_MAC_MEDIA_PORT,
    DEFAULT_MAC_SHARE_PORT,
    DEFAULT_MAC_SHARE_ROOT,
    DEFAULT_UI_PORT,
    PID_PATH,
    format_bytes,
    load_config,
    save_config,
)
from .continuity import ContinuityHub, get_mirror_capabilities, launch_scrcpy, stop_scrcpy_processes
from .db import SyncDatabase
from .discovery import discover_phone_candidates, discover_phone_ip, get_outbound_ip_for, probe_host
from .mac_share import MacShareServer, get_mac_storage_info, list_mac_directory, resolve_safe_mac_path
from .sync_engine import run_sync
from .webdav_proxy import WebDavProxyServer, is_mount_healthy, is_mounted, mount_finder, unmount_finder


class DaemonState:
    def __init__(self, cfg: Dict[str, Any], db: SyncDatabase, stop_event: Optional[threading.Event] = None):
        self.cfg = cfg
        self.db = db
        self.lock = threading.Lock()
        self.sync_lock = threading.Lock()
        self.last_sync_at: Optional[str] = None
        self.last_sync_summary: str = "Realtime drive ready"
        self.phone_info: Optional[Dict[str, Any]] = None
        self.syncing: bool = False
        self.paused: bool = False
        self.stop_event = stop_event or threading.Event()
        self.wake_event = threading.Event()
        self.mac_ip: Optional[str] = None
        self.last_status_probe_at: float = 0.0
        muted = (cfg.get("continuity") or {}).get("muted_notification_packages") or []
        self.continuity = ContinuityHub(db, muted_packages=muted)


def perform_sync_cycle(dstate: DaemonState, dry_run: bool = False) -> Dict[str, Any]:
    if not dstate.sync_lock.acquire(blocking=False):
        return {"ok": False, "message": "Sync already in progress"}
    try:
        with dstate.lock:
            dstate.syncing = True
        cfg = load_config()
        summary = run_sync(cfg, dstate.db, dry_run=dry_run)
        now = time.strftime("%H:%M:%S")
        msg = f"↑{summary.uploaded} ↓{summary.downloaded} del:{summary.deleted_local + summary.deleted_remote} ({format_bytes(summary.bytes_transferred)})"
        if summary.errors:
            msg += f" · {len(summary.errors)} err"
        with dstate.lock:
            dstate.last_sync_at = now
            dstate.last_sync_summary = msg
            dstate.syncing = False
        return {
            "ok": len(summary.errors) == 0,
            "uploaded": summary.uploaded,
            "downloaded": summary.downloaded,
            "deleted": summary.deleted_local + summary.deleted_remote,
            "conflicts": summary.conflicts,
            "bytes": summary.bytes_transferred,
            "errors": summary.errors,
            "message": msg,
        }
    finally:
        with dstate.lock:
            dstate.syncing = False
        dstate.sync_lock.release()


def start_ui_server(dstate: DaemonState) -> http.server.ThreadingHTTPServer:
    class UiHandler(http.server.BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:
            pass

        def _safe_write(self, data: bytes) -> None:
            try:
                self.wfile.write(data)
            except (BrokenPipeError, ConnectionResetError):
                pass

        def _json(self, code: int, obj: Any) -> None:
            data = json.dumps(obj).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self._safe_write(data)

        def do_GET(self) -> None:
            parsed = urllib.parse.urlparse(self.path)
            if parsed.path == "/api/status":
                cfg = load_config()
                with dstate.lock:
                    paused = dstate.paused
                    last_at = dstate.last_sync_at
                    last_sum = dstate.last_sync_summary
                    syncing = dstate.syncing
                    mac_ip = dstate.mac_ip
                pinfo = None
                if not paused:
                    host_now = cfg.get("host", "").strip()
                    if host_now and cfg.get("token"):
                        try:
                            pinfo = PhoneClient(host_now, int(cfg["port"]), cfg["token"]).info(timeout=0.9)
                        except Exception:
                            pinfo = None
                    if pinfo is None:
                        now_ts = time.monotonic()
                        with dstate.lock:
                            should_wake = (now_ts - dstate.last_status_probe_at) >= 8.0
                            if should_wake:
                                dstate.last_status_probe_at = now_ts
                        if should_wake:
                            dstate.wake_event.set()
                    elif pinfo.get("model") and cfg.get("device_name", "") in ("", "Android Phone", "Galaxy S25"):
                        cfg["device_name"] = pinfo["model"]
                        save_config(cfg)
                with dstate.lock:
                    dstate.phone_info = pinfo
                hist = [{**h, "bytesHuman": format_bytes(h["bytes"])} for h in dstate.db.recent_history(25)]
                mounted = is_mount_healthy(Path(cfg["mount_point"]), timeout=0.6)
                mac_info = get_mac_storage_info(
                    Path(cfg.get("mac_share_root", str(DEFAULT_MAC_SHARE_ROOT))),
                    media_port=int(cfg.get("mac_media_port", DEFAULT_MAC_MEDIA_PORT)),
                )
                if mac_ip:
                    mac_info["ip"] = mac_ip
                    mac_info["port"] = int(cfg.get("mac_share_port", DEFAULT_MAC_SHARE_PORT))
                self._json(200, {
                    "config": {**cfg, "token": "***"},
                    "paused": paused,
                    "phone": pinfo,
                    "mac": mac_info,
                    "mounted": mounted,
                    "syncing": syncing,
                    "lastSyncAt": last_at,
                    "lastSyncSummary": last_sum,
                    "usedHuman": format_bytes(pinfo["usedBytes"]) if pinfo else "—",
                    "totalHuman": format_bytes(pinfo["totalBytes"]) if pinfo else "—",
                    "history": hist,
                    "continuity": dstate.continuity.snapshot(),
                    "mirror": get_mirror_capabilities(cfg),
                })
                return

            if parsed.path == "/api/continuity/state":
                cfg = load_config()
                snap = dstate.continuity.snapshot()
                snap["settings"] = cfg.get("continuity") or {}
                snap["mirror"] = get_mirror_capabilities(cfg)
                self._json(200, snap)
                return

            if parsed.path == "/api/continuity/stream":
                import queue as _q

                self.close_connection = True
                self.send_response(200)
                self.send_header("Content-Type", "text/event-stream; charset=utf-8")
                self.send_header("Cache-Control", "no-cache")
                self.send_header("Connection", "close")
                self.end_headers()
                sub = dstate.continuity.subscribe()
                try:
                    init_ev = json.dumps({"type": "snapshot", "payload": dstate.continuity.snapshot()})
                    self.wfile.write(f"data: {init_ev}\n\n".encode("utf-8"))
                    self.wfile.flush()
                    while not dstate.stop_event.is_set():
                        try:
                            ev = sub.get(timeout=15.0)
                            if ev is None:
                                break
                            line = f"data: {json.dumps(ev)}\n\n".encode("utf-8")
                            self.wfile.write(line)
                            self.wfile.flush()
                        except _q.Empty:
                            self.wfile.write(b": keepalive\n\n")
                            self.wfile.flush()
                except (BrokenPipeError, ConnectionResetError, OSError):
                    pass
                finally:
                    dstate.continuity.unsubscribe(sub)
                return

            if parsed.path == "/api/continuity/sms/threads":
                cfg = load_config()
                qs = urllib.parse.parse_qs(parsed.query)
                limit = int(qs.get("limit", ["40"])[0])
                try:
                    self._json(200, PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).continuity_sms_threads(limit))
                except Exception as exc:
                    self._json(502, {"error": str(exc)})
                return

            if parsed.path == "/api/continuity/sms/messages":
                cfg = load_config()
                qs = urllib.parse.parse_qs(parsed.query)
                tid = int(qs.get("threadId", ["0"])[0])
                limit = int(qs.get("limit", ["80"])[0])
                try:
                    self._json(200, PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).continuity_sms_messages(tid, limit))
                except Exception as exc:
                    self._json(502, {"error": str(exc)})
                return

            if parsed.path == "/api/continuity/contacts":
                cfg = load_config()
                qs = urllib.parse.parse_qs(parsed.query)
                q = qs.get("q", [""])[0]
                limit = int(qs.get("limit", ["40"])[0])
                try:
                    self._json(200, PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).continuity_contacts(q, limit))
                except Exception as exc:
                    self._json(502, {"error": str(exc)})
                return

            if parsed.path == "/api/continuity/calls/log":
                cfg = load_config()
                qs = urllib.parse.parse_qs(parsed.query)
                limit = int(qs.get("limit", ["40"])[0])
                try:
                    self._json(200, PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).continuity_calls_log(limit))
                except Exception as exc:
                    self._json(502, {"error": str(exc)})
                return

            if parsed.path == "/api/discover":
                cfg = load_config()
                self._json(200, {"ok": True, "phones": discover_phone_candidates(cfg)})
                return

            if parsed.path == "/api/continuity/status":
                cfg = load_config()
                try:
                    self._json(200, PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).continuity_status())
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/mirror/status":
                self._json(200, get_mirror_capabilities(load_config()))
                return

            if parsed.path == "/api/continuity/photos/recent":
                cfg = load_config()
                qs = urllib.parse.parse_qs(parsed.query)
                limit = int(qs.get("limit", ["36"])[0])
                try:
                    self._json(200, PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).continuity_photos_recent(limit))
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc), "photos": []})
                return

            if parsed.path == "/api/continuity/note":
                self._json(200, {"ok": True, "note": dstate.continuity.snapshot().get("sharedNote")})
                return

            if parsed.path == "/api/phone/ls":
                cfg = load_config()
                qs = urllib.parse.parse_qs(parsed.query)
                rel = qs.get("path", [""])[0]
                sort_by = qs.get("sort", ["name"])[0]
                try:
                    self._json(200, PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).list_dir(rel, sort_by=sort_by))
                except Exception as exc:
                    self._json(502, {"error": str(exc)})
                return

            if parsed.path == "/api/mac/ls":
                cfg = load_config()
                qs = urllib.parse.parse_qs(parsed.query)
                rel = qs.get("path", [""])[0]
                sort_by = qs.get("sort", ["name"])[0]
                share_root = Path(cfg.get("mac_share_root", str(DEFAULT_MAC_SHARE_ROOT)))
                target = resolve_safe_mac_path(share_root, rel)
                if target is None or not target.exists() or not target.is_dir():
                    self._json(404, {"error": "Directory not found"})
                    return
                self._json(200, {"path": rel.strip("/"), "entries": list_mac_directory(share_root, target, sort_by=sort_by)})
                return

            self._json(404, {"error": "not found"})

        def do_POST(self) -> None:
            parsed = urllib.parse.urlparse(self.path)
            length = int(self.headers.get("Content-Length", "0") or "0")
            raw = self.rfile.read(length) if length > 0 else b"{}"
            if parsed.path == "/api/pause":
                cfg = load_config()
                with dstate.lock:
                    dstate.paused = True
                dstate.wake_event.set()
                unmount_finder(cfg)
                stop_scrcpy_processes()
                threading.Thread(target=_stop_remote_phone_media, args=(cfg,), daemon=True).start()
                self._json(200, {"ok": True, "paused": True})
                return
            if parsed.path == "/api/resume":
                with dstate.lock:
                    dstate.paused = False
                dstate.wake_event.set()
                self._json(200, {"ok": True, "paused": False})
                return
            if parsed.path == "/api/shutdown":
                cfg = load_config()
                self.close_connection = True
                with dstate.lock:
                    dstate.paused = True
                dstate.stop_event.set()
                dstate.wake_event.set()
                dstate.continuity.close_all()
                stop_scrcpy_processes()
                threading.Thread(target=_stop_remote_phone_media, args=(cfg,), daemon=True).start()
                self._json(200, {"ok": True, "shuttingDown": True})
                return
            if parsed.path == "/api/connect":
                try:
                    payload = json.loads(raw.decode("utf-8")) if raw else {}
                except Exception:
                    self._json(400, {"ok": False, "error": "Invalid JSON"})
                    return
                cfg = load_config()
                manual_host = (payload.get("host") or "").strip()
                manual_tok = (payload.get("token") or "").strip()
                if manual_tok:
                    cfg["token"] = manual_tok
                port = int(cfg["port"])
                target_ip = manual_host or discover_phone_ip(cfg)
                health = probe_host(target_ip, port, timeout=2.5) if target_ip else None
                if not health and target_ip:
                    health = probe_host(target_ip, port, timeout=2.5)
                if not health:
                    self._json(502, {"ok": False, "error": f"Phone unreachable at {manual_host or 'auto-discovery'}"})
                    return
                if not cfg.get("token"):
                    self._json(401, {"ok": False, "error": "Pairing token missing — enter token from Android app or run bootstrap-usb"})
                    return
                try:
                    pinfo = PhoneClient(target_ip, port, cfg["token"]).info(timeout=2.5)
                except Exception as exc:
                    err_txt = str(exc)
                    msg = "Token mismatch — check pair token on phone" if "401" in err_txt else f"Handshake failed: {err_txt}"
                    self._json(401 if "401" in err_txt else 502, {"ok": False, "error": msg})
                    return
                cfg["host"] = target_ip
                if pinfo.get("model"):
                    cfg["device_name"] = pinfo["model"]
                save_config(cfg)
                with dstate.lock:
                    dstate.paused = False
                    dstate.phone_info = pinfo
                dstate.wake_event.set()
                self._json(200, {"ok": True, "host": target_ip, "model": pinfo.get("model", "")})
                return
            if parsed.path == "/api/pair/start":
                try:
                    payload = json.loads(raw.decode("utf-8")) if raw else {}
                    cfg = load_config()
                    port = int(cfg["port"])
                    target_ip = str(payload.get("host") or "").strip() or discover_phone_ip(cfg)
                    if not target_ip:
                        cands = discover_phone_candidates(cfg)
                        target_ip = cands[0]["host"] if cands else ""
                    if not target_ip:
                        self._json(502, {"ok": False, "error": "No Galaxy S25 found on Wi-Fi. Open AirBridge on your phone first."})
                        return
                    import random
                    code = f"{random.randint(100000, 999999)}"
                    mac_name = str(payload.get("macName") or socket.gethostname().removesuffix(".local") or "Mac")
                    res = PhoneClient(target_ip, port, "").pair_request(mac_name, code)
                    self._json(200, {**res, "host": target_ip, "port": port, "code": code})
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return
            if parsed.path == "/api/pair/poll":
                try:
                    payload = json.loads(raw.decode("utf-8")) if raw else {}
                    cfg = load_config()
                    host = str(payload.get("host") or "").strip()
                    req_id = str(payload.get("requestId") or "").strip()
                    if not host or not req_id:
                        self._json(400, {"ok": False, "error": "Missing host or requestId"})
                        return
                    res = PhoneClient(host, int(cfg["port"]), "").pair_status(req_id)
                    if res.get("approved") and res.get("token"):
                        cfg["host"] = host
                        cfg["token"] = str(res["token"])
                        if res.get("model"):
                            cfg["device_name"] = str(res["model"])
                        save_config(cfg)
                        with dstate.lock:
                            dstate.paused = False
                        dstate.wake_event.set()
                    self._json(200, res)
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return
            if parsed.path == "/api/settings":
                try:
                    payload = json.loads(raw.decode("utf-8"))
                    cfg = load_config()
                    if "skip_nomedia" in payload:
                        cfg["skip_nomedia"] = bool(payload["skip_nomedia"])
                    if "auto_sync_enabled" in payload:
                        cfg["auto_sync_enabled"] = bool(payload["auto_sync_enabled"])
                    if "auto_mount_finder" in payload:
                        cfg["auto_mount_finder"] = bool(payload["auto_mount_finder"])
                    save_config(cfg)
                    if not cfg.get("auto_mount_finder", True):
                        unmount_finder(cfg)
                    dstate.wake_event.set()
                    self._json(200, {
                        "ok": True,
                        "skip_nomedia": cfg["skip_nomedia"],
                        "auto_sync_enabled": cfg.get("auto_sync_enabled", False),
                        "auto_mount_finder": cfg.get("auto_mount_finder", True),
                    })
                except Exception as exc:
                    self._json(400, {"ok": False, "error": str(exc)})
                return
            if parsed.path == "/api/phone/pull":
                try:
                    payload = json.loads(raw.decode("utf-8"))
                    cfg = load_config()
                    remote_path = payload["remotePath"]
                    local_dest = Path(payload.get("localDest") or (Path.home() / "Downloads" / Path(remote_path).name))
                    n = PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).download_file(remote_path, local_dest)
                    self._json(200, {"ok": True, "bytes": n, "localPath": str(local_dest)})
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return
            if parsed.path == "/api/phone/push":
                try:
                    payload = json.loads(raw.decode("utf-8"))
                    cfg = load_config()
                    local_src = Path(payload["localPath"])
                    remote_dir = payload.get("remoteDir", "AirBridgeDrop").strip("/")
                    remote_path = f"{remote_dir}/{local_src.name}" if remote_dir else local_src.name
                    n = PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).upload_file(local_src, remote_path)
                    self._json(200, {"ok": True, "bytes": n, "remotePath": remote_path})
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return
            if parsed.path == "/api/phone/delete":
                try:
                    payload = json.loads(raw.decode("utf-8"))
                    cfg = load_config()
                    PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).delete_file(payload["remotePath"])
                    self._json(200, {"ok": True})
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return
            if parsed.path == "/api/phone/mkdir":
                try:
                    payload = json.loads(raw.decode("utf-8"))
                    cfg = load_config()
                    PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).mkdir(payload["remotePath"])
                    self._json(200, {"ok": True})
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return
            if parsed.path == "/api/sync":
                self._json(200, perform_sync_cycle(dstate))
                return
            if parsed.path == "/api/mount-toggle":
                cfg = load_config()
                mp = Path(cfg["mount_point"])
                ok, msg = unmount_finder(cfg) if is_mount_healthy(mp, timeout=0.6) else mount_finder(cfg)
                self._json(200, {"ok": ok, "message": msg})
                return
            if parsed.path == "/api/folder":
                try:
                    payload = json.loads(raw.decode("utf-8"))
                    cfg = load_config()
                    for f in cfg["folders"]:
                        if f["id"] == payload.get("id"):
                            if "mode" in payload:
                                f["mode"] = payload["mode"]
                            if "enabled" in payload:
                                f["enabled"] = bool(payload["enabled"])
                    save_config(cfg)
                    self._json(200, {"ok": True})
                except Exception as exc:
                    self._json(400, {"ok": False, "error": str(exc)})
                return
            if parsed.path == "/api/cleanup":
                try:
                    cfg = load_config()
                    self._json(200, PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).cleanup_clutter("archive"))
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            # --- Continuity POST Endpoints ---
            def _phone_client() -> tuple[Dict[str, Any], PhoneClient]:
                c = load_config()
                return c, PhoneClient(c["host"], int(c["port"]), c["token"])

            def _parse_body() -> Dict[str, Any]:
                return json.loads(raw.decode("utf-8")) if raw else {}

            if parsed.path == "/api/continuity/clipboard/push":
                try:
                    payload = _parse_body()
                    c, client = _phone_client()
                    item, forward = dstate.continuity.ingest_clipboard(
                        origin=str(payload.get("origin") or "mac"),
                        kind=str(payload.get("kind") or "text"),
                        text=str(payload.get("text") or ""),
                        image_base64=str(payload.get("imageBase64") or ""),
                        mime=str(payload.get("mime") or "text/plain"),
                        ts_ms=payload.get("tsMs"),
                    )
                    pushed = False
                    if forward and c.get("host") and c.get("token") and (c.get("continuity") or {}).get("clipboard_sync", True):
                        try:
                            client.continuity_clipboard_push(item)
                            pushed = True
                        except Exception:
                            pushed = False
                    self._json(200, {"ok": True, "item": item, "forwarded": forward, "pushedToPhone": pushed})
                except ValueError as exc:
                    self._json(400, {"ok": False, "error": str(exc)})
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/notifications/action":
                try:
                    payload = _parse_body()
                    _, client = _phone_client()
                    res = client.continuity_notification_action(
                        str(payload["key"]),
                        int(payload.get("actionIndex", 0)),
                        payload.get("replyText"),
                    )
                    self._json(200, res)
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/notifications/dismiss":
                try:
                    payload = _parse_body()
                    key = str(payload["key"])
                    dstate.continuity.dismiss_notification(key)
                    _, client = _phone_client()
                    try:
                        client.continuity_notification_dismiss(key)
                    except Exception:
                        pass
                    self._json(200, {"ok": True})
                except Exception as exc:
                    self._json(400, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/notifications/mute":
                try:
                    payload = _parse_body()
                    pkg = str(payload.get("pkg") or "").strip()
                    muted = bool(payload.get("muted", True))
                    updated = dstate.continuity.toggle_mute_package(pkg, muted)
                    c = load_config()
                    c.setdefault("continuity", {})["muted_notification_packages"] = updated
                    save_config(c)
                    self._json(200, {"ok": True, "mutedPackages": updated})
                except Exception as exc:
                    self._json(400, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/sms/send":
                try:
                    payload = _parse_body()
                    _, client = _phone_client()
                    self._json(200, client.continuity_sms_send(str(payload["address"]), str(payload["body"])))
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/calls/action":
                try:
                    payload = _parse_body()
                    _, client = _phone_client()
                    res = client.continuity_call_action(
                        str(payload["action"]),
                        str(payload.get("number") or ""),
                        str(payload.get("message") or ""),
                    )
                    self._json(200, res)
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/media/control":
                try:
                    payload = _parse_body()
                    _, client = _phone_client()
                    self._json(200, client.continuity_media_control(str(payload["command"])))
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/ring":
                try:
                    payload = _parse_body()
                    _, client = _phone_client()
                    self._json(200, client.continuity_ring(bool(payload.get("active", True))))
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/handoff":
                try:
                    payload = _parse_body()
                    _, client = _phone_client()
                    res = client.continuity_handoff(
                        str(payload.get("url") or ""),
                        str(payload.get("text") or ""),
                        str(payload.get("title") or ""),
                    )
                    dstate.continuity.ingest_handoff({
                        "origin": "mac",
                        "kind": "url" if payload.get("url") else "text",
                        "url": str(payload.get("url") or ""),
                        "text": str(payload.get("text") or ""),
                        "title": str(payload.get("title") or ""),
                    })
                    self._json(200, res)
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/camera/capture":
                try:
                    payload = _parse_body()
                    _, client = _phone_client()
                    self._json(200, client.continuity_camera_capture(
                        str(payload.get("mode") or "photo"),
                        str(payload.get("facing") or "back"),
                    ))
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/dnd":
                try:
                    payload = _parse_body()
                    _, client = _phone_client()
                    self._json(200, client.continuity_dnd(bool(payload.get("enabled", True))))
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/s25-media":
                try:
                    payload = _parse_body()
                    _, client = _phone_client()
                    res = client.continuity_s25_media(
                        camera=bool(payload.get("camera", False)),
                        mic=bool(payload.get("mic", False)),
                        facing=str(payload.get("facing") or "back"),
                        torch=bool(payload.get("torch", False)),
                        zoom=float(payload.get("zoom", 1.0)),
                    )
                    self._json(200, res)
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/s25-screen/start":
                try:
                    _, client = _phone_client()
                    self._json(200, client.continuity_screen_start())
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/s25-screen/stop":
                try:
                    _, client = _phone_client()
                    self._json(200, client.continuity_screen_stop())
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/s25-screen/input":
                try:
                    payload = _parse_body()
                    _, client = _phone_client()
                    self._json(200, client.continuity_screen_input(payload))
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/note":
                try:
                    payload = _parse_body()
                    text = str(payload.get("text") or "")
                    origin = str(payload.get("origin") or "mac")
                    saved = dstate.continuity.update_note(origin=origin, text=text, ts_ms=payload.get("tsMs"))
                    c, client = _phone_client()
                    if c.get("host") and c.get("token"):
                        try:
                            client.continuity_note_push(origin, text)
                        except Exception:
                            pass
                    self._json(200, {"ok": True, "note": saved})
                except Exception as exc:
                    self._json(400, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/photos/save":
                try:
                    payload = _parse_body()
                    remote_path = str(payload["remotePath"])
                    _, client = _phone_client()
                    raw_bytes = client.download_file_bytes(remote_path)
                    import base64
                    mode = str(payload.get("action") or "clipboard")
                    if mode == "desktop":
                        dest = Path.home() / "Desktop" / Path(remote_path).name
                        dest.write_bytes(raw_bytes)
                        self._json(200, {"ok": True, "localPath": str(dest), "bytes": len(raw_bytes)})
                    else:
                        b64 = base64.b64encode(raw_bytes).decode("ascii")
                        self._json(200, {"ok": True, "imageBase64": b64, "bytes": len(raw_bytes)})
                except Exception as exc:
                    self._json(502, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/mirror/launch":
                try:
                    payload = _parse_body()
                    res = launch_scrcpy(
                        load_config(),
                        mode=str(payload.get("mode") or "display"),
                        camera_facing=str(payload.get("facing") or "back"),
                        turn_screen_off=bool(payload.get("turnScreenOff", False)),
                        audio=bool(payload.get("audio", True)),
                    )
                    self._json(200 if res.get("ok") else 502, res)
                except Exception as exc:
                    self._json(500, {"ok": False, "error": str(exc)})
                return

            if parsed.path == "/api/continuity/settings":
                try:
                    payload = _parse_body()
                    c = load_config()
                    cont = c.setdefault("continuity", {})
                    for key in ("clipboard_sync", "notification_sync", "sms_sync", "call_sync", "media_sync", "handoff_auto_open", "dnd_sync"):
                        if key in payload:
                            cont[key] = bool(payload[key])
                    if "muted_notification_packages" in payload and isinstance(payload["muted_notification_packages"], list):
                        cont["muted_notification_packages"] = dstate.continuity.set_muted_packages(payload["muted_notification_packages"])
                    save_config(c)
                    self._json(200, {"ok": True, "continuity": cont})
                except Exception as exc:
                    self._json(400, {"ok": False, "error": str(exc)})
                return

            self._json(404, {"error": "not found"})

    class ReusableServer(http.server.ThreadingHTTPServer):
        allow_reuse_address = True
        daemon_threads = True
        block_on_close = False

        def handle_error(self, request, client_address) -> None:
            exc = sys.exc_info()[1]
            if isinstance(exc, (ConnectionResetError, BrokenPipeError)):
                return
            super().handle_error(request, client_address)

    port = int(dstate.cfg.get("ui_port", DEFAULT_UI_PORT))
    srv = ReusableServer(("127.0.0.1", port), UiHandler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


def _stop_remote_phone_media(cfg: Dict[str, Any]) -> None:
    """Best-effort fast halt of active phone camera/mic/ring streams on Mac pause/quit."""
    host = str(cfg.get("host") or "").strip()
    token = str(cfg.get("token") or "").strip()
    if not host or not token:
        return
    try:
        client = PhoneClient(host, int(cfg.get("port", 8787)), token)
        client.continuity_s25_media(camera=False, mic=False, timeout=0.6)
    except Exception:
        pass
    try:
        client = PhoneClient(host, int(cfg.get("port", 8787)), token)
        client.continuity_ring(False, timeout=0.6)
    except Exception:
        pass
    try:
        client = PhoneClient(host, int(cfg.get("port", 8787)), token)
        client.continuity_screen_stop(timeout=0.6)
    except Exception:
        pass


def run_daemon() -> None:
    cfg = load_config()
    APP_DIR.mkdir(parents=True, exist_ok=True)
    PID_PATH.write_text(str(os.getpid()), encoding="utf-8")

    db = SyncDatabase()
    stop_event = threading.Event()
    dstate = DaemonState(cfg, db, stop_event=stop_event)

    def current_target():
        c = load_config()
        return c["host"], int(c["port"]), c["token"]

    proxy = WebDavProxyServer(current_target, int(cfg.get("dav_proxy_port", DEFAULT_DAV_PROXY_PORT)))
    proxy.start()
    mac_share = MacShareServer(load_config, lambda: dstate.paused, continuity_hub=dstate.continuity)
    mac_share.start()
    ui_srv = start_ui_server(dstate)

    dns_proc: Optional[subprocess.Popen[bytes]] = None
    try:
        mac_name = socket.gethostname().removesuffix(".local") or "AirBridge-Mac"
        dns_proc = subprocess.Popen(
            ["dns-sd", "-R", mac_name, "_airbridge-mac._tcp", "local.", str(cfg.get("mac_share_port", DEFAULT_MAC_SHARE_PORT))],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
    except Exception:
        dns_proc = None

    def handle_sig(signum: int, frame: Any) -> None:
        stop_event.set()
        dstate.wake_event.set()
        dstate.continuity.close_all()

    signal.signal(signal.SIGINT, handle_sig)
    signal.signal(signal.SIGTERM, handle_sig)

    miss_count = 0
    while not stop_event.is_set():
        c = load_config()
        mp = Path(c["mount_point"])
        if is_mounted(mp) and not is_mount_healthy(mp):
            unmount_finder(c)
        with dstate.lock:
            is_paused = dstate.paused
        if not is_paused and c.get("token"):
            ip = discover_phone_ip(c)
            if ip:
                miss_count = 0
                if ip != c["host"]:
                    c["host"] = ip
                    save_config(c)
                outbound_ip = get_outbound_ip_for(ip, int(c["port"]))
                with dstate.lock:
                    dstate.mac_ip = outbound_ip
                try:
                    PhoneClient(ip, int(c["port"]), c["token"]).register_mac_peer(
                        outbound_ip,
                        int(c.get("mac_share_port", DEFAULT_MAC_SHARE_PORT)),
                        socket.gethostname().removesuffix(".local") or "Mac",
                        str(c.get("mac_share_root", str(DEFAULT_MAC_SHARE_ROOT))),
                        media_port=int(c.get("mac_media_port", DEFAULT_MAC_MEDIA_PORT)),
                    )
                except Exception:
                    pass
                if c.get("auto_mount_finder", True) and not is_mounted(mp):
                    mount_finder(c)
                if c.get("auto_sync_enabled", False):
                    perform_sync_cycle(dstate)
            else:
                miss_count += 1
        interval = max(10, int(c.get("auto_sync_interval_sec", 30)))
        wait_sec = 5 if is_paused else (min(60, interval + miss_count * 10) if miss_count else interval)
        dstate.wake_event.wait(wait_sec)
        dstate.wake_event.clear()

    final_cfg = load_config()
    stop_scrcpy_processes()
    threading.Thread(target=_stop_remote_phone_media, args=(final_cfg,), daemon=True).start()
    dstate.continuity.close_all()
    unmount_finder(final_cfg)
    if dns_proc:
        try:
            dns_proc.terminate()
            dns_proc.wait(timeout=1.0)
        except Exception:
            try:
                dns_proc.kill()
            except Exception:
                pass
    mac_share.stop()
    proxy.stop()
    ui_srv.shutdown()
    ui_srv.server_close()
    db.conn.close()
    PID_PATH.unlink(missing_ok=True)


def _pid_alive(pid: int) -> bool:
    try:
        os.kill(pid, 0)
        return True
    except OSError:
        return False


def _kill_pid_cleanly(pid: int, wait_term_sec: float = 1.2) -> None:
    if pid <= 1 or pid == os.getpid() or not _pid_alive(pid):
        return
    try:
        os.kill(pid, signal.SIGTERM)
    except OSError:
        return
    deadline = time.monotonic() + wait_term_sec
    while time.monotonic() < deadline:
        if not _pid_alive(pid):
            return
        time.sleep(0.08)
    if _pid_alive(pid):
        try:
            os.kill(pid, signal.SIGKILL)
        except OSError:
            pass


def stop_daemon_process() -> Dict[str, Any]:
    cfg = load_config()
    stop_scrcpy_processes()
    ui_port = int(cfg.get("ui_port", DEFAULT_UI_PORT))
    try:
        req = urllib.request.Request(
            f"http://127.0.0.1:{ui_port}/api/shutdown",
            data=b"{}",
            method="POST",
        )
        with _DIRECT_OPENER.open(req, timeout=0.6) as resp:
            resp.read()
    except Exception:
        pass
    if PID_PATH.exists():
        try:
            pid = int(PID_PATH.read_text().strip())
            deadline = time.monotonic() + 0.45
            while time.monotonic() < deadline and _pid_alive(pid):
                time.sleep(0.05)
            if _pid_alive(pid):
                _kill_pid_cleanly(pid, wait_term_sec=0.5)
        except Exception:
            pass
        PID_PATH.unlink(missing_ok=True)
    user = os.environ.get("USER", "")
    if user:
        subprocess.run(["pkill", "-u", user, "-f", r"_airbridge(_mac)?\._tcp"], capture_output=True)
        res = subprocess.run(["pgrep", "-u", user, "-f", r"(airbridge_core|bin/airbridge) daemon"], capture_output=True, text=True)
        for line in res.stdout.splitlines():
            if line.strip().isdigit():
                _kill_pid_cleanly(int(line.strip()), wait_term_sec=0.4)
    for port in (ui_port, int(cfg.get("mac_share_port", DEFAULT_MAC_SHARE_PORT))):
        try:
            lres = subprocess.run(["lsof", "-t", "-nP", f"-iTCP:{port}", "-sTCP:LISTEN"], capture_output=True, text=True, timeout=2)
            for line in lres.stdout.splitlines():
                if line.strip().isdigit():
                    _kill_pid_cleanly(int(line.strip()), wait_term_sec=0.4)
        except Exception:
            pass
    plist = Path.home() / "Library/LaunchAgents/com.algospider.airbridge.daemon.plist"
    if plist.exists():
        subprocess.run(["launchctl", "bootout", f"gui/{os.getuid()}/com.algospider.airbridge.daemon"], capture_output=True)
    unmount_finder(cfg)
    return {"ok": True, "stopped": True}


def bootstrap_usb(adb_serial: Optional[str] = None, apk_path: Optional[str] = None) -> Dict[str, Any]:
    adb = shutil.which("adb") or "/opt/homebrew/bin/adb"
    cfg = load_config()

    def run_adb(args: List[str], check: bool = True) -> subprocess.CompletedProcess[str]:
        cmd = [adb]
        if adb_serial:
            cmd.extend(["-s", adb_serial])
        cmd.extend(args)
        return subprocess.run(cmd, capture_output=True, text=True, check=check, timeout=30)

    if not adb_serial:
        dev_res = subprocess.run([adb, "devices"], capture_output=True, text=True, check=True)
        for line in dev_res.stdout.splitlines()[1:]:
            parts = line.split()
            if len(parts) >= 2 and parts[1] == "device" and ":" not in parts[0]:
                adb_serial = parts[0]
                break
        if not adb_serial:
            raise RuntimeError("No USB ADB device found")

    cfg["adb_serial"] = adb_serial
    model_out = run_adb(["shell", "getprop ro.product.model"], check=False).stdout.strip()
    if model_out:
        cfg["device_name"] = model_out
    ip_out = run_adb(["shell", "ip -f inet addr show wlan0"], check=False).stdout
    m = re.search(r"inet\s+(\d+\.\d+\.\d+\.\d+)/", ip_out)
    phone_ip = m.group(1) if m else cfg["host"]
    cfg["host"] = phone_ip

    if apk_path and Path(apk_path).exists():
        run_adb(["install", "-r", "-g", apk_path], check=True)

    run_adb(["shell", f"appops set {ANDROID_PKG} MANAGE_EXTERNAL_STORAGE allow"], check=False)
    for perm in (
        "POST_NOTIFICATIONS", "READ_SMS", "SEND_SMS", "RECEIVE_SMS",
        "READ_CONTACTS", "READ_PHONE_STATE", "READ_CALL_LOG",
        "CALL_PHONE", "ANSWER_PHONE_CALLS", "CAMERA", "RECORD_AUDIO",
    ):
        run_adb(["shell", f"pm grant {ANDROID_PKG} android.permission.{perm}"], check=False)
    run_adb(["shell", f"dumpsys deviceidle whitelist +{ANDROID_PKG}"], check=False)
    run_adb(["shell", f"am start -n {ANDROID_PKG}/.MainActivity"], check=False)
    time.sleep(2.0)

    tok_res = run_adb(["shell", f"run-as {ANDROID_PKG} cat files/token"], check=True)
    token = tok_res.stdout.strip()
    if len(token) < 16:
        raise RuntimeError(f"Unexpected token from phone: {token!r}")
    cfg["token"] = token
    save_config(cfg)

    run_adb(["tcpip", "5555"], check=False)
    time.sleep(2.5)
    subprocess.run([adb, "connect", f"{phone_ip}:5555"], capture_output=True, text=True, timeout=8)
    return {"ok": True, "serial": adb_serial, "ip": phone_ip, "port": cfg["port"], "token_len": len(token)}
