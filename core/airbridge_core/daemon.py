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
    DEFAULT_MAC_SHARE_PORT,
    DEFAULT_MAC_SHARE_ROOT,
    DEFAULT_UI_PORT,
    PID_PATH,
    format_bytes,
    load_config,
    save_config,
)
from .db import SyncDatabase
from .discovery import discover_phone_ip, get_outbound_ip_for, probe_host
from .mac_share import MacShareServer, get_mac_storage_info, list_mac_directory, resolve_safe_mac_path
from .sync_engine import run_sync
from .webdav_proxy import WebDavProxyServer, is_mounted, mount_finder, unmount_finder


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
                            pinfo = PhoneClient(host_now, int(cfg["port"]), cfg["token"]).info(timeout=2.2)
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
                mounted = is_mounted(Path(cfg["mount_point"]))
                mac_info = get_mac_storage_info(Path(cfg.get("mac_share_root", str(DEFAULT_MAC_SHARE_ROOT))))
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
                })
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
                with dstate.lock:
                    dstate.paused = True
                unmount_finder(load_config())
                self._json(200, {"ok": True, "paused": True})
                return
            if parsed.path == "/api/resume":
                with dstate.lock:
                    dstate.paused = False
                dstate.wake_event.set()
                self._json(200, {"ok": True, "paused": False})
                return
            if parsed.path == "/api/shutdown":
                with dstate.lock:
                    dstate.paused = True
                dstate.stop_event.set()
                dstate.wake_event.set()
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
                health = probe_host(target_ip, port) if target_ip else None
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
                ok, msg = unmount_finder(cfg) if is_mounted(Path(cfg["mount_point"])) else mount_finder(cfg)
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
            self._json(404, {"error": "not found"})

    class ReusableServer(http.server.ThreadingHTTPServer):
        allow_reuse_address = True

        def handle_error(self, request, client_address) -> None:
            exc = sys.exc_info()[1]
            if isinstance(exc, (ConnectionResetError, BrokenPipeError)):
                return
            super().handle_error(request, client_address)

    port = int(dstate.cfg.get("ui_port", DEFAULT_UI_PORT))
    srv = ReusableServer(("127.0.0.1", port), UiHandler)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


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
    mac_share = MacShareServer(load_config, lambda: dstate.paused)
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

    signal.signal(signal.SIGINT, handle_sig)
    signal.signal(signal.SIGTERM, handle_sig)

    miss_count = 0
    while not stop_event.is_set():
        c = load_config()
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
                    )
                except Exception:
                    pass
                if c.get("auto_mount_finder", True) and not is_mounted(Path(c["mount_point"])):
                    mount_finder(c)
                if c.get("auto_sync_enabled", False):
                    perform_sync_cycle(dstate)
            else:
                miss_count += 1
        interval = max(10, int(c.get("auto_sync_interval_sec", 30)))
        wait_sec = 5 if is_paused else (min(60, interval + miss_count * 10) if miss_count else interval)
        dstate.wake_event.wait(wait_sec)
        dstate.wake_event.clear()

    unmount_finder(load_config())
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
    PID_PATH.unlink(missing_ok=True)


def stop_daemon_process() -> Dict[str, Any]:
    cfg = load_config()
    unmount_finder(cfg)
    try:
        req = urllib.request.Request(
            f"http://127.0.0.1:{int(cfg.get('ui_port', DEFAULT_UI_PORT))}/api/shutdown",
            data=b"{}",
            method="POST",
        )
        with _DIRECT_OPENER.open(req, timeout=2.0) as resp:
            resp.read()
        time.sleep(0.5)
    except Exception:
        pass
    if PID_PATH.exists():
        try:
            pid = int(PID_PATH.read_text().strip())
            os.kill(pid, signal.SIGTERM)
            for _ in range(15):
                time.sleep(0.1)
                os.kill(pid, 0)
        except (ProcessLookupError, Exception):
            pass
        PID_PATH.unlink(missing_ok=True)
    user = os.environ.get("USER", "")
    if user:
        subprocess.run(["pkill", "-u", user, "-f", r"_airbridge(_mac)?\._tcp"], capture_output=True)
    plist = Path.home() / "Library/LaunchAgents/com.algospider.airbridge.daemon.plist"
    if plist.exists():
        subprocess.run(["launchctl", "bootout", f"gui/{os.getuid()}/com.algospider.airbridge.daemon"], capture_output=True)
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
    run_adb(["shell", f"pm grant {ANDROID_PKG} android.permission.POST_NOTIFICATIONS"], check=False)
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
