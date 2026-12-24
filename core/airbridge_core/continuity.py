"""Continuity Hub: clipboard sync, notification mirroring, call/media state, handoff, camera & scrcpy helpers."""

from __future__ import annotations

import base64
import hashlib
import os
import queue
import re
import shutil
import subprocess
import threading
import time
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional, Set, Tuple

from .db import SyncDatabase

MAX_CLIPBOARD_IMAGE_BYTES = 8 * 1024 * 1024
MAX_CONTINUITY_BODY_BYTES = 16 * 1024 * 1024
MAX_NOTIFICATIONS = 60

_TELEMETRY_LOCK = threading.Lock()
_TELEMETRY_CACHE: Tuple[float, Dict[str, Any]] = (0.0, {})


def get_mac_live_telemetry() -> Dict[str, Any]:
    """Read Mac battery and Wi-Fi SSID quickly with a 5s cache."""
    global _TELEMETRY_CACHE
    now = time.monotonic()
    with _TELEMETRY_LOCK:
        if now - _TELEMETRY_CACHE[0] < 5.0 and _TELEMETRY_CACHE[1]:
            return dict(_TELEMETRY_CACHE[1])

    info: Dict[str, Any] = {
        "hasBattery": False,
        "batteryLevel": -1,
        "batteryCharging": False,
        "wifiSsid": "",
        "continuityReady": True,
    }
    try:
        res = subprocess.run(["pmset", "-g", "batt"], capture_output=True, text=True, timeout=1.5)
        out = res.stdout or ""
        m = re.search(r"(\d+)%", out)
        if m:
            info["hasBattery"] = True
            info["batteryLevel"] = int(m.group(1))
            info["batteryCharging"] = ("AC Power" in out) or ("charging;" in out and "discharging" not in out)
    except Exception:
        pass

    try:
        ipconfig_bin = "/usr/sbin/ipconfig"
        if Path(ipconfig_bin).exists():
            res = subprocess.run([ipconfig_bin, "getsummary", "en0"], capture_output=True, text=True, timeout=1.5)
            m = re.search(r"^\s*SSID\s*:\s*(.+)$", res.stdout or "", re.MULTILINE)
            if m and m.group(1).strip() != "<redacted>":
                info["wifiSsid"] = m.group(1).strip()
    except Exception:
        pass

    with _TELEMETRY_LOCK:
        _TELEMETRY_CACHE = (now, dict(info))
    return info


def _find_bin(name: str, extra_paths: Tuple[str, ...]) -> Optional[str]:
    found = shutil.which(name)
    if found:
        return found
    for p in extra_paths:
        if Path(p).is_file() and os.access(p, os.X_OK):
            return p
    return None


def resolve_adb_serial(cfg: Dict[str, Any], try_connect: bool = True) -> Optional[str]:
    """Return a connected ADB serial matching the configured device or first active Android device."""
    adb_bin = _find_bin("adb", ("/opt/homebrew/bin/adb", "/usr/local/bin/adb"))
    if not adb_bin:
        return None
    try:
        res = subprocess.run([adb_bin, "devices", "-l"], capture_output=True, text=True, timeout=1.2)
        lines = [ln.strip() for ln in res.stdout.splitlines()[1:] if ln.strip()]
        preferred_serial = (cfg.get("adb_serial") or "").strip()
        devices: List[Tuple[str, str]] = []
        for ln in lines:
            parts = ln.split()
            if len(parts) >= 2 and parts[1] == "device":
                devices.append((parts[0], ln))
        if preferred_serial:
            for serial, _ in devices:
                if preferred_serial in serial:
                    return serial
        if devices:
            return devices[0][0]
        if try_connect:
            host = (cfg.get("host") or "").strip()
            if host:
                conn_res = subprocess.run([adb_bin, "connect", f"{host}:5555"], capture_output=True, text=True, timeout=2.0)
                if "connected" in (conn_res.stdout or "").lower():
                    return f"{host}:5555"
    except Exception:
        pass
    return None


def get_mirror_capabilities(cfg: Dict[str, Any], try_connect: bool = False) -> Dict[str, Any]:
    adb_bin = _find_bin("adb", ("/opt/homebrew/bin/adb", "/usr/local/bin/adb"))
    scrcpy_bin = _find_bin("scrcpy", ("/opt/homebrew/bin/scrcpy", "/usr/local/bin/scrcpy"))
    serial = resolve_adb_serial(cfg, try_connect=try_connect) if adb_bin else None
    return {
        "adbAvailable": bool(adb_bin),
        "scrcpyAvailable": bool(scrcpy_bin),
        "adbSerial": serial or "",
        "mirrorReady": bool(adb_bin and scrcpy_bin and serial),
    }


def launch_scrcpy(
    cfg: Dict[str, Any],
    mode: str = "display",
    camera_facing: str = "back",
    turn_screen_off: bool = False,
    audio: bool = True,
) -> Dict[str, Any]:
    scrcpy_bin = _find_bin("scrcpy", ("/opt/homebrew/bin/scrcpy", "/usr/local/bin/scrcpy"))
    if not scrcpy_bin:
        return {"ok": False, "error": "scrcpy not found. Install via: brew install scrcpy"}
    serial = resolve_adb_serial(cfg)
    if not serial:
        return {"ok": False, "error": "No wireless ADB target connected. Enable Wireless Debugging or run bootstrap-usb."}

    model = (cfg.get("device_name") or "Galaxy S25").strip()
    args = [scrcpy_bin, "-s", serial, "--stay-awake", "--shortcut-mod=lctrl,lsuper"]
    if mode == "camera":
        facing = "front" if camera_facing == "front" else "back"
        args.extend([
            "--video-source=camera",
            f"--camera-facing={facing}",
            "--camera-size=1920x1080",
            "--camera-fps=30",
            f"--window-title={model} · Continuity Camera ({facing})",
        ])
        if audio:
            args.append("--audio-source=mic-voice-communication")
        else:
            args.append("--no-audio")
    else:
        args.extend([f"--window-title={model} · AirBridge Mirror"])
        if turn_screen_off:
            args.append("--turn-screen-off")
        if audio:
            args.append("--audio-source=output")
        else:
            args.append("--no-audio")

    env = dict(os.environ)
    adb_bin = _find_bin("adb", ("/opt/homebrew/bin/adb", "/usr/local/bin/adb"))
    if adb_bin:
        env["ADB"] = adb_bin
    try:
        proc = subprocess.Popen(
            args,
            env=env,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            start_new_session=True,
        )
        with _SCRCPY_LOCK:
            dead = {p for p in _SCRCPY_PROCS if p.poll() is not None}
            _SCRCPY_PROCS.difference_update(dead)
            _SCRCPY_PROCS.add(proc)
        return {"ok": True, "pid": proc.pid, "serial": serial, "mode": mode}
    except Exception as exc:
        return {"ok": False, "error": str(exc)}


_SCRCPY_LOCK = threading.Lock()
_SCRCPY_PROCS: Set[subprocess.Popen[bytes]] = set()


def stop_scrcpy_processes() -> int:
    """Terminate any AirBridge scrcpy mirror/webcam child windows cleanly."""
    with _SCRCPY_LOCK:
        procs = list(_SCRCPY_PROCS)
        _SCRCPY_PROCS.clear()
    stopped = 0
    for proc in procs:
        if proc.poll() is None:
            try:
                proc.terminate()
                proc.wait(timeout=0.4)
                stopped += 1
            except Exception:
                try:
                    proc.kill()
                    stopped += 1
                except Exception:
                    pass
    user = os.environ.get("USER", "")
    if user:
        subprocess.run(
            ["pkill", "-u", user, "-f", r"(AirBridge Mirror|Continuity Camera \((front|back)\))"],
            capture_output=True,
        )
    return stopped


class ContinuityHub:
    """Thread-safe coordinator for clipboard, notifications, calls, SMS, media, handoff, and SSE subscribers."""

    def __init__(self, db: SyncDatabase, muted_packages: Optional[Iterable[str]] = None):
        self.db = db
        self._lock = threading.Lock()
        self._subscribers: Set[queue.Queue[Optional[Dict[str, Any]]]] = set()
        self._muted: Set[str] = {p.strip() for p in (muted_packages or []) if p and p.strip()}
        self._notifications: Dict[str, Dict[str, Any]] = {}
        self._call_state: Dict[str, Any] = {"state": "idle", "number": "", "displayName": "", "tsMs": 0}
        self._media_state: Dict[str, Any] = {"isPlaying": False, "title": "", "artist": "", "album": "", "packageName": ""}
        self._last_handoff: Optional[Dict[str, Any]] = None
        self._last_camera: Optional[Dict[str, Any]] = None
        self._phone_telemetry: Dict[str, Any] = {}
        self._last_battery_alert: str = ""
        self._media_bridge_state: Dict[str, Any] = {
            "s25CameraStreaming": False,
            "s25MicStreaming": False,
            "s25ScreenStreaming": False,
            "facing": "back",
            "torch": False,
            "zoom": 1.0,
        }
        self._shared_note: Dict[str, Any] = self.db.get_shared_note()
        history = self.db.recent_clipboard(limit=1)
        if history:
            self._current_clipboard: Optional[Dict[str, Any]] = history[0]
            self._last_clip_hash: str = history[0]["hash"]
        else:
            self._current_clipboard = None
            self._last_clip_hash = ""

    def subscribe(self) -> queue.Queue[Optional[Dict[str, Any]]]:
        q: queue.Queue[Optional[Dict[str, Any]]] = queue.Queue(maxsize=128)
        with self._lock:
            self._subscribers.add(q)
        return q

    def unsubscribe(self, q: queue.Queue[Optional[Dict[str, Any]]]) -> None:
        with self._lock:
            self._subscribers.discard(q)

    def close_all(self) -> None:
        """Unblock every waiting SSE stream immediately with a None sentinel."""
        with self._lock:
            subs = list(self._subscribers)
            self._subscribers.clear()
        for q in subs:
            try:
                while not q.empty():
                    try:
                        q.get_nowait()
                    except queue.Empty:
                        break
                q.put_nowait(None)
            except Exception:
                pass

    def _broadcast(self, event_type: str, payload: Any) -> None:
        msg = {"type": event_type, "payload": payload, "tsMs": int(time.time() * 1000)}
        with self._lock:
            subs = list(self._subscribers)
        for q in subs:
            try:
                q.put_nowait(msg)
            except queue.Full:
                try:
                    q.get_nowait()
                    q.put_nowait(msg)
                except Exception:
                    pass

    def set_muted_packages(self, pkgs: Iterable[str]) -> List[str]:
        clean = sorted({p.strip() for p in pkgs if p and p.strip()})
        with self._lock:
            self._muted = set(clean)
            if self._muted:
                for k in list(self._notifications.keys()):
                    if self._notifications[k].get("pkg") in self._muted:
                        del self._notifications[k]
        return clean

    def toggle_mute_package(self, pkg: str, muted: bool) -> List[str]:
        clean = pkg.strip()
        with self._lock:
            if muted and clean:
                self._muted.add(clean)
                for k in list(self._notifications.keys()):
                    if self._notifications[k].get("pkg") == clean:
                        del self._notifications[k]
            elif clean:
                self._muted.discard(clean)
            res = sorted(self._muted)
        return res

    def ingest_clipboard(
        self,
        origin: str,
        kind: str,
        text: str = "",
        image_base64: str = "",
        mime: str = "text/plain",
        ts_ms: Optional[int] = None,
    ) -> Tuple[Dict[str, Any], bool]:
        now_ms = int(ts_ms or time.time() * 1000)
        norm_kind = "image" if kind == "image" else "text"
        clean_b64 = ""
        clean_text = ""

        if norm_kind == "image":
            raw_b64 = (image_base64 or "").strip()
            if not raw_b64:
                raise ValueError("Empty clipboard image payload")
            try:
                decoded = base64.b64decode(raw_b64, validate=True)
            except Exception as exc:
                raise ValueError(f"Invalid base64 clipboard image: {exc}") from exc
            if len(decoded) > MAX_CLIPBOARD_IMAGE_BYTES:
                raise ValueError("Clipboard image exceeds 8 MB limit")
            content_hash = hashlib.sha256(b"image:" + decoded).hexdigest()
            clean_b64 = base64.b64encode(decoded).decode("ascii")
            mime = mime or "image/png"
        else:
            clean_text = text or ""
            if not clean_text:
                raise ValueError("Empty clipboard text")
            content_hash = hashlib.sha256(("text:" + clean_text).encode("utf-8")).hexdigest()
            mime = "text/plain"

        item = {
            "tsMs": now_ms,
            "origin": origin,
            "kind": norm_kind,
            "hash": content_hash,
            "mime": mime,
            "text": clean_text,
            "imageBase64": clean_b64,
        }

        with self._lock:
            if content_hash == self._last_clip_hash:
                return (self._current_clipboard or item), False
            self._last_clip_hash = content_hash
            self._current_clipboard = item

        self.db.save_clipboard_item(now_ms, origin, norm_kind, content_hash, mime, clean_text, clean_b64)
        preview = clean_text[:60] if norm_kind == "text" else f"Image ({mime})"
        self.db.record_continuity_event("clipboard", f"{origin}: {preview}", now_ms)
        self._broadcast("clipboard", item)
        return item, True

    def ingest_notification(self, notif: Dict[str, Any]) -> bool:
        key = str(notif.get("key") or "").strip()
        pkg = str(notif.get("pkg") or "").strip()
        if not key or not pkg:
            return False
        with self._lock:
            if pkg in self._muted:
                return False
            entry = {
                "key": key,
                "pkg": pkg,
                "appName": str(notif.get("appName") or pkg),
                "title": str(notif.get("title") or ""),
                "text": str(notif.get("text") or ""),
                "bigText": str(notif.get("bigText") or ""),
                "subText": str(notif.get("subText") or ""),
                "postTime": int(notif.get("postTime") or int(time.time() * 1000)),
                "clearable": bool(notif.get("clearable", True)),
                "isOngoing": bool(notif.get("isOngoing", False)),
                "actions": list(notif.get("actions") or []),
                "appIconBase64": str(notif.get("appIconBase64") or ""),
                "messages": list(notif.get("messages") or []),
            }
            self._notifications[key] = entry
            if len(self._notifications) > MAX_NOTIFICATIONS:
                sorted_keys = sorted(
                    self._notifications.keys(),
                    key=lambda k: self._notifications[k].get("postTime", 0),
                    reverse=True,
                )
                for old_k in sorted_keys[MAX_NOTIFICATIONS:]:
                    del self._notifications[old_k]
        self.db.record_continuity_event("notification", f"{entry['appName']}: {entry['title'] or entry['text']}")
        self._broadcast("notification", entry)
        return True

    def dismiss_notification(self, key: str) -> None:
        with self._lock:
            removed = self._notifications.pop(key, None)
        if removed is not None:
            self._broadcast("notification_dismissed", {"key": key})

    def sync_notification_snapshot(self, items: List[Dict[str, Any]]) -> None:
        new_map: Dict[str, Dict[str, Any]] = {}
        with self._lock:
            for item in items:
                key = str(item.get("key") or "").strip()
                pkg = str(item.get("pkg") or "").strip()
                if key and pkg and pkg not in self._muted:
                    new_map[key] = item
            self._notifications = new_map
        self._broadcast("notification_snapshot", self.snapshot()["notifications"])

    def update_call_state(self, call: Dict[str, Any]) -> None:
        state_obj = {
            "state": str(call.get("state") or "idle"),
            "number": str(call.get("number") or ""),
            "displayName": str(call.get("displayName") or ""),
            "tsMs": int(call.get("tsMs") or int(time.time() * 1000)),
        }
        with self._lock:
            self._call_state = state_obj
        self.db.record_continuity_event("call", f"{state_obj['state']}: {state_obj['displayName'] or state_obj['number']}")
        self._broadcast("call_state", state_obj)

    def update_media_state(self, media: Dict[str, Any]) -> None:
        m = {
            "isPlaying": bool(media.get("isPlaying", False)),
            "title": str(media.get("title") or ""),
            "artist": str(media.get("artist") or ""),
            "album": str(media.get("album") or ""),
            "packageName": str(media.get("packageName") or ""),
            "appName": str(media.get("appName") or ""),
            "artBase64": str(media.get("artBase64") or ""),
            "durationMs": int(media.get("durationMs") or 0),
            "positionMs": int(media.get("positionMs") or 0),
        }
        with self._lock:
            self._media_state = m
        self._broadcast("media_state", m)

    def ingest_handoff(self, handoff: Dict[str, Any]) -> Dict[str, Any]:
        h = {
            "origin": str(handoff.get("origin") or "phone"),
            "kind": str(handoff.get("kind") or "url"),
            "url": str(handoff.get("url") or ""),
            "title": str(handoff.get("title") or ""),
            "text": str(handoff.get("text") or ""),
            "filePath": str(handoff.get("filePath") or ""),
            "tsMs": int(handoff.get("tsMs") or int(time.time() * 1000)),
        }
        with self._lock:
            self._last_handoff = h
        self.db.record_continuity_event("handoff", f"{h['origin']}: {h['url'] or h['filePath'] or h['text']}")
        self._broadcast("handoff", h)
        return h

    def ingest_sms_event(self, sms: Dict[str, Any]) -> None:
        summary = f"{sms.get('displayName') or sms.get('address') or 'SMS'}: {sms.get('body', '')}"
        self.db.record_continuity_event("sms", summary)
        self._broadcast("sms_received", sms)

    def ingest_camera_result(self, payload: Dict[str, Any], save_dir: Optional[Path] = None) -> Dict[str, Any]:
        b64 = str(payload.get("imageBase64") or "").strip()
        if not b64:
            raise ValueError("Missing imageBase64")
        raw = base64.b64decode(b64, validate=True)
        if len(raw) > MAX_CONTINUITY_BODY_BYTES:
            raise ValueError("Camera capture exceeds 16 MB limit")
        mode = "scan" if payload.get("mode") == "document" else "photo"
        out_dir = save_dir or (Path.home() / "Desktop")
        out_dir.mkdir(parents=True, exist_ok=True)
        stamp = time.strftime("%Y%m%d-%H%M%S")
        ext = "png" if str(payload.get("mime", "")).endswith("png") else "jpg"
        dest = out_dir / f"S25-{mode}-{stamp}.{ext}"
        dest.write_bytes(raw)
        result = {
            "requestId": str(payload.get("requestId") or ""),
            "mode": mode,
            "localPath": str(dest),
            "bytes": len(raw),
            "mime": f"image/{'png' if ext == 'png' else 'jpeg'}",
            "imageBase64": b64 if len(raw) <= MAX_CLIPBOARD_IMAGE_BYTES else "",
            "tsMs": int(time.time() * 1000),
        }
        with self._lock:
            self._last_camera = result
        self.db.record_continuity_event("camera", f"Captured {mode} -> {dest.name}")
        self._broadcast("camera_capture", result)
        return result

    def ingest_ping_mac(self, payload: Dict[str, Any]) -> None:
        self.db.record_continuity_event("ping_mac", "Find Mac ring triggered from S25")
        self._broadcast("ping_mac", payload)

    def update_phone_telemetry(self, tel: Dict[str, Any]) -> None:
        alert_kind = ""
        lvl = tel.get("batteryLevel")
        charging = bool(tel.get("batteryCharging", False))
        with self._lock:
            self._phone_telemetry = dict(tel)
            if isinstance(lvl, int) and lvl > 0:
                if lvl <= 15 and not charging and self._last_battery_alert != "low":
                    self._last_battery_alert = "low"
                    alert_kind = "low"
                elif lvl >= 100 and charging and self._last_battery_alert != "full":
                    self._last_battery_alert = "full"
                    alert_kind = "full"
                elif 20 < lvl < 95:
                    self._last_battery_alert = ""
        self._broadcast("phone_telemetry", tel)
        if alert_kind:
            self._broadcast("battery_alert", {"kind": alert_kind, "level": lvl, "charging": charging})

    def update_note(self, origin: str, text: str, ts_ms: Optional[int] = None) -> Dict[str, Any]:
        saved = self.db.save_shared_note(origin=origin, text=text, ts_ms=ts_ms)
        with self._lock:
            self._shared_note = saved
        self.db.record_continuity_event("note", f"{origin}: {text[:50]}")
        self._broadcast("note", saved)
        return saved

    def update_media_bridge(self, payload: Dict[str, Any]) -> Dict[str, Any]:
        with self._lock:
            self._media_bridge_state = dict(payload)
        self._broadcast("media_bridge", dict(payload))
        return dict(payload)

    def snapshot(self) -> Dict[str, Any]:
        with self._lock:
            notifs = sorted(
                self._notifications.values(),
                key=lambda x: int(x.get("postTime") or 0),
                reverse=True,
            )
            return {
                "clipboard": self._current_clipboard,
                "clipboardHistory": self.db.recent_clipboard(limit=20),
                "notifications": notifs,
                "mutedPackages": sorted(self._muted),
                "callState": dict(self._call_state),
                "mediaState": dict(self._media_state),
                "lastHandoff": self._last_handoff,
                "lastCameraCapture": self._last_camera,
                "phoneTelemetry": dict(self._phone_telemetry),
                "mediaBridgeState": dict(self._media_bridge_state),
                "sharedNote": dict(self._shared_note),
                "recentEvents": self.db.recent_continuity_events(limit=30),
            }
