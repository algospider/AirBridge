"""Authenticated HTTP file server exposing Mac storage with Range streaming & path safety."""

from __future__ import annotations

import hmac
import http.server
import json
import mimetypes
import os
import platform
import shutil
import socket
import sys
import threading
import urllib.parse
from collections import deque
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Tuple

from .config import (
    DEFAULT_MAC_MEDIA_PORT,
    DEFAULT_MAC_SHARE_PORT,
    DEFAULT_MAC_SHARE_ROOT,
    SENSITIVE_MAC_EXTS,
    SENSITIVE_MAC_FILES,
    SENSITIVE_MAC_TOP_DIRS,
    is_ignored_name,
)
from .continuity import MAX_CONTINUITY_BODY_BYTES, ContinuityHub, get_mac_live_telemetry


def is_sensitive_mac_path(rel_parts: Tuple[str, ...]) -> bool:
    if not rel_parts:
        return False
    if rel_parts[0] in SENSITIVE_MAC_TOP_DIRS:
        return True
    name = rel_parts[-1]
    if name in SENSITIVE_MAC_FILES:
        return True
    lower = name.lower()
    if lower.startswith(".env") or any(lower.endswith(ext) for ext in SENSITIVE_MAC_EXTS):
        return True
    return False


def resolve_safe_mac_path(share_root: Path, rel_path: str) -> Optional[Path]:
    clean = rel_path.strip().lstrip("/")
    root_resolved = share_root.resolve()
    target = (root_resolved / clean).resolve() if clean else root_resolved
    if target != root_resolved and not target.is_relative_to(root_resolved):
        return None
    if target != root_resolved:
        rel_parts = target.relative_to(root_resolved).parts
        if is_sensitive_mac_path(rel_parts):
            return None
    return target


def get_mac_storage_info(share_root: Path, media_port: int = DEFAULT_MAC_MEDIA_PORT) -> Dict[str, Any]:
    usage = shutil.disk_usage(str(share_root))
    host_label = socket.gethostname().removesuffix(".local") or "Mac"
    shortcuts = []
    for name in ("Desktop", "Downloads", "Documents", "Pictures", "Movies", "PhoneSync"):
        p = share_root / name
        if p.exists() and p.is_dir():
            shortcuts.append({"name": name, "path": name})
    telemetry = get_mac_live_telemetry()
    return {
        "name": host_label,
        "platform": f"macOS {platform.mac_ver()[0]}",
        "shareRoot": str(share_root),
        "mediaPort": media_port,
        "totalBytes": usage.total,
        "usedBytes": usage.used,
        "freeBytes": usage.free,
        "shortcuts": shortcuts,
        **telemetry,
    }


def list_mac_directory(share_root: Path, target: Path, sort_by: str = "name") -> List[Dict[str, Any]]:
    entries: List[Dict[str, Any]] = []
    root_resolved = share_root.resolve()
    for child in target.iterdir():
        if is_ignored_name(child.name):
            continue
        try:
            rc = child.resolve()
            if not rc.is_relative_to(root_resolved):
                continue
            rel_parts = rc.relative_to(root_resolved).parts
            if is_sensitive_mac_path(rel_parts):
                continue
            st = child.stat()
            is_dir = child.is_dir()
            mime, _ = mimetypes.guess_type(child.name)
            entries.append({
                "name": child.name,
                "path": rc.relative_to(root_resolved).as_posix(),
                "isDir": is_dir,
                "size": 0 if is_dir else st.st_size,
                "mtimeMs": int(st.st_mtime * 1000),
                "mime": "vnd.android.document/directory" if is_dir else (mime or "application/octet-stream"),
            })
        except OSError:
            continue

    def sort_key(e: Dict[str, Any]):
        name_l = e["name"].lower()
        dir_rank = 0 if e["isDir"] else 1
        dot_rank = 1 if e["name"].startswith(".") else 0
        if sort_by == "mtime":
            return (dir_rank, dot_rank, -int(e["mtimeMs"]), name_l)
        if sort_by == "size":
            return (dir_rank, dot_rank, -int(e["size"]), name_l)
        return (dir_rank, dot_rank, name_l)

    entries.sort(key=sort_key)
    return entries


def stat_mac_entry(share_root: Path, rel: str) -> Optional[Dict[str, Any]]:
    clean = rel.strip("/")
    target = resolve_safe_mac_path(share_root, clean)
    if target is None or not target.exists():
        return None
    st = target.stat()
    is_dir = target.is_dir()
    mime, _ = mimetypes.guess_type(target.name)
    return {
        "name": socket.gethostname().removesuffix(".local") if not clean else target.name,
        "path": clean,
        "isDir": is_dir,
        "size": 0 if is_dir else st.st_size,
        "mtimeMs": int(st.st_mtime * 1000),
        "mime": "vnd.android.document/directory" if is_dir else (mime or "application/octet-stream"),
    }


def search_mac_entries(share_root: Path, query: str, limit: int = 80) -> List[Dict[str, Any]]:
    """Breadth-first case-insensitive search so shallow folders and user files match before deep caches."""
    q = query.strip().lower()
    if not q:
        return []
    skip_search_dirs = {"node_modules", ".venv", "venv", ".gradle", "build", "Pods", "DerivedData", "__pycache__", ".Trash"}
    root_resolved = share_root.resolve()
    matches: List[Dict[str, Any]] = []
    seen_paths = set()
    queue: deque[Tuple[Path, Tuple[str, ...]]] = deque([(root_resolved, ())])
    visited = 0

    while queue and len(matches) < limit and visited < 8000:
        cur, rel_dir = queue.popleft()
        try:
            children = sorted(cur.iterdir(), key=lambda p: (not p.is_dir(), p.name.startswith("."), p.name.lower()))
        except OSError:
            continue
        for child in children:
            visited += 1
            if visited > 8000:
                break
            name = child.name
            if is_ignored_name(name):
                continue
            rel_parts = rel_dir + (name,)
            if is_sensitive_mac_path(rel_parts):
                continue
            try:
                is_dir = child.is_dir()
                st = child.stat()
            except OSError:
                continue
            rel_posix = "/".join(rel_parts)
            if q in name.lower() and rel_posix not in seen_paths:
                seen_paths.add(rel_posix)
                mime, _ = mimetypes.guess_type(name)
                matches.append({
                    "name": name,
                    "path": rel_posix,
                    "isDir": is_dir,
                    "size": 0 if is_dir else st.st_size,
                    "mtimeMs": int(st.st_mtime * 1000),
                    "mime": "vnd.android.document/directory" if is_dir else (mime or "application/octet-stream"),
                })
                if len(matches) >= limit:
                    break
            if is_dir and name not in skip_search_dirs and not (not rel_dir and name.startswith(".")):
                queue.append((child, rel_parts))
    return matches


class MacShareServer:
    def __init__(
        self,
        get_cfg: Callable[[], Dict[str, Any]],
        is_paused: Callable[[], bool],
        continuity_hub: Optional[ContinuityHub] = None,
    ):
        self.get_cfg = get_cfg
        self.is_paused = is_paused
        self.continuity_hub = continuity_hub
        self._server: Optional[http.server.ThreadingHTTPServer] = None
        self._thread: Optional[threading.Thread] = None

    def start(self) -> None:
        if self._server is not None:
            return
        cfg = self.get_cfg()
        port = int(cfg.get("mac_share_port", DEFAULT_MAC_SHARE_PORT))
        get_cfg_fn = self.get_cfg
        is_paused_fn = self.is_paused
        hub = self.continuity_hub

        class MacShareHandler(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, format: str, *args: Any) -> None:
                pass

            def _safe_write(self, data: bytes) -> None:
                try:
                    self.wfile.write(data)
                except (BrokenPipeError, ConnectionResetError):
                    pass

            def _keep_alive(self) -> bool:
                return self.headers.get("Connection", "").lower() != "close"

            def _send_json(self, code: int, obj: Any) -> None:
                body = json.dumps(obj).encode("utf-8")
                ka = self._keep_alive()
                self.send_response(code)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(body)))
                self.send_header("Connection", "keep-alive" if ka else "close")
                self.end_headers()
                self._safe_write(body)

            def _authorized(self, tok: str) -> bool:
                if not tok:
                    return False
                hdr = self.headers.get("X-AirBridge-Token", "")
                if not hdr:
                    auth = self.headers.get("Authorization", "")
                    if auth.lower().startswith("bearer "):
                        hdr = auth[7:].strip()
                return bool(hdr) and hmac.compare_digest(hdr.encode("utf-8"), tok.encode("utf-8"))

            def _serve_file_common(self, target: Path, head_only: bool) -> None:
                st = target.stat()
                total_len = st.st_size
                start = 0
                end = max(0, total_len - 1)
                partial = False
                rng = self.headers.get("Range", "")
                if rng.lower().startswith("bytes=") and total_len > 0:
                    spec = rng[6:].split(",")[0].strip()
                    if "-" in spec:
                        s_p, e_p = spec.split("-", 1)
                        try:
                            if not s_p and e_p:
                                start = max(0, total_len - int(e_p))
                                end = total_len - 1
                                partial = True
                            elif s_p:
                                start = int(s_p)
                                end = min(total_len - 1, int(e_p)) if e_p else total_len - 1
                                partial = True
                        except ValueError:
                            pass
                if partial and (start < 0 or start >= total_len or end < start):
                    self.send_response(416)
                    self.send_header("Content-Range", f"bytes */{total_len}")
                    self.send_header("Content-Length", "0")
                    self.send_header("Connection", "close")
                    self.end_headers()
                    return

                content_len = 0 if total_len == 0 else (end - start + 1)
                mime, _ = mimetypes.guess_type(target.name)
                ka = self._keep_alive()
                self.send_response(206 if partial else 200)
                self.send_header("Content-Type", mime or "application/octet-stream")
                self.send_header("Content-Length", str(content_len))
                self.send_header("Accept-Ranges", "bytes")
                self.send_header("X-Mtime-Ms", str(int(st.st_mtime * 1000)))
                if partial:
                    self.send_header("Content-Range", f"bytes {start}-{end}/{total_len}")
                self.send_header("Connection", "keep-alive" if ka else "close")
                self.end_headers()
                if not head_only and content_len > 0:
                    try:
                        with target.open("rb") as f:
                            if start > 0:
                                f.seek(start)
                            rem = content_len
                            while rem > 0:
                                chunk = f.read(min(128 * 1024, rem))
                                if not chunk:
                                    break
                                self.wfile.write(chunk)
                                rem -= len(chunk)
                    except (BrokenPipeError, ConnectionResetError):
                        pass

            def do_HEAD(self) -> None:
                cfg_now = get_cfg_fn()
                parsed = urllib.parse.urlparse(self.path)
                if is_paused_fn() or not self._authorized(cfg_now.get("token", "")):
                    self.send_response(503 if is_paused_fn() else 401)
                    self.send_header("Content-Length", "0")
                    self.send_header("Connection", "close")
                    self.end_headers()
                    return
                if parsed.path != "/api/v1/mac/file":
                    self.send_response(404)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                share_root = Path(cfg_now.get("mac_share_root", str(DEFAULT_MAC_SHARE_ROOT)))
                rel = urllib.parse.parse_qs(parsed.query).get("path", [""])[0]
                target = resolve_safe_mac_path(share_root, rel)
                if target is None or not target.exists() or not target.is_file():
                    self.send_response(404)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                self._serve_file_common(target, head_only=True)

            def do_GET(self) -> None:
                cfg_now = get_cfg_fn()
                parsed = urllib.parse.urlparse(self.path)
                if parsed.path == "/health":
                    self._send_json(200, {
                        "ok": not is_paused_fn(),
                        "paused": is_paused_fn(),
                        "role": "mac",
                        "name": socket.gethostname().removesuffix(".local") or "Mac",
                    })
                    return
                if is_paused_fn():
                    self._send_json(503, {"error": "AirBridge paused on Mac"})
                    return
                if not self._authorized(cfg_now.get("token", "")):
                    self._send_json(401, {"error": "Unauthorized"})
                    return

                share_root = Path(cfg_now.get("mac_share_root", str(DEFAULT_MAC_SHARE_ROOT)))
                qs = urllib.parse.parse_qs(parsed.query)
                rel = qs.get("path", [""])[0]

                if parsed.path == "/api/v1/mac/info":
                    media_port = int(cfg_now.get("mac_media_port", DEFAULT_MAC_MEDIA_PORT))
                    self._send_json(200, get_mac_storage_info(share_root, media_port=media_port))
                    return
                if parsed.path == "/api/v1/mac/stat":
                    info = stat_mac_entry(share_root, rel)
                    if info is None:
                        self._send_json(404, {"error": "Not found"})
                        return
                    self._send_json(200, info)
                    return
                if parsed.path == "/api/v1/mac/list":
                    target = resolve_safe_mac_path(share_root, rel)
                    if target is None or not target.exists() or not target.is_dir():
                        self._send_json(404, {"error": "Directory not found"})
                        return
                    sort_by = qs.get("sort", ["name"])[0]
                    try:
                        entries = list_mac_directory(share_root, target, sort_by=sort_by)
                    except PermissionError:
                        self._send_json(403, {"error": "Permission denied"})
                        return
                    self._send_json(200, {"path": rel.strip("/"), "entries": entries})
                    return
                if parsed.path == "/api/v1/mac/search":
                    q_term = qs.get("q", [""])[0]
                    self._send_json(200, {"query": q_term, "entries": search_mac_entries(share_root, q_term)})
                    return
                if parsed.path == "/api/v1/mac/file":
                    target = resolve_safe_mac_path(share_root, rel)
                    if target is None or not target.exists() or not target.is_file():
                        self._send_json(404, {"error": "File not found"})
                        return
                    self._serve_file_common(target, head_only=False)
                    return
                if parsed.path == "/api/v1/continuity/clipboard":
                    if hub is None:
                        self._send_json(200, {"clipboard": None})
                        return
                    self._send_json(200, {"clipboard": hub.snapshot().get("clipboard")})
                    return
                if parsed.path == "/api/v1/continuity/note":
                    if hub is None:
                        self._send_json(200, {"note": {"origin": "mac", "text": "", "tsMs": 0}})
                        return
                    self._send_json(200, {"note": hub.snapshot().get("sharedNote")})
                    return

                self._send_json(404, {"error": "Not found"})

            def do_PUT(self) -> None:
                cfg_now = get_cfg_fn()
                if is_paused_fn():
                    self._send_json(503, {"error": "AirBridge paused on Mac"})
                    return
                if not self._authorized(cfg_now.get("token", "")):
                    self._send_json(401, {"error": "Unauthorized"})
                    return
                parsed = urllib.parse.urlparse(self.path)
                if parsed.path != "/api/v1/mac/file":
                    self._send_json(404, {"error": "Not found"})
                    return
                qs = urllib.parse.parse_qs(parsed.query)
                rel = qs.get("path", [""])[0]
                share_root = Path(cfg_now.get("mac_share_root", str(DEFAULT_MAC_SHARE_ROOT)))
                target = resolve_safe_mac_path(share_root, rel)
                if target is None or target == share_root.resolve():
                    self._send_json(403, {"error": "Forbidden path"})
                    return
                target.parent.mkdir(parents=True, exist_ok=True)
                length = int(self.headers.get("Content-Length", "0") or "0")
                tmp = target.with_name(f".airbridge_tmp_{target.name}")
                written = 0
                try:
                    with tmp.open("wb") as out:
                        rem = length
                        while rem > 0:
                            chunk = self.rfile.read(min(128 * 1024, rem))
                            if not chunk:
                                break
                            out.write(chunk)
                            written += len(chunk)
                            rem -= len(chunk)
                    tmp.replace(target)
                    mtime_q = qs.get("mtime", [None])[0]
                    if mtime_q and str(mtime_q).isdigit():
                        sec = int(mtime_q) / 1000.0
                        os.utime(target, (sec, sec))
                except Exception as exc:
                    tmp.unlink(missing_ok=True)
                    self._send_json(500, {"error": str(exc)})
                    return
                self._send_json(200, {"ok": True, "path": rel, "bytes": written})

            def do_POST(self) -> None:
                cfg_now = get_cfg_fn()
                if is_paused_fn():
                    self._send_json(503, {"error": "AirBridge paused on Mac"})
                    return
                if not self._authorized(cfg_now.get("token", "")):
                    self._send_json(401, {"error": "Unauthorized"})
                    return
                parsed = urllib.parse.urlparse(self.path)
                if parsed.path == "/api/v1/mac/mkdir":
                    qs = urllib.parse.parse_qs(parsed.query)
                    rel = qs.get("path", [""])[0]
                    share_root = Path(cfg_now.get("mac_share_root", str(DEFAULT_MAC_SHARE_ROOT)))
                    target = resolve_safe_mac_path(share_root, rel)
                    if target is None:
                        self._send_json(403, {"error": "Forbidden"})
                        return
                    target.mkdir(parents=True, exist_ok=True)
                    self._send_json(200, {"ok": True})
                    return
                if parsed.path == "/api/v1/mac/rename":
                    length = int(self.headers.get("Content-Length", "0") or "0")
                    raw = self.rfile.read(length) if length > 0 else b"{}"
                    try:
                        payload = json.loads(raw.decode("utf-8"))
                    except Exception:
                        self._send_json(400, {"error": "Invalid JSON"})
                        return
                    rel = str(payload.get("path", "")).strip("/")
                    new_name = str(payload.get("name", "")).strip()
                    if not new_name or "/" in new_name or "\\" in new_name or new_name in (".", ".."):
                        self._send_json(400, {"error": "Invalid target name"})
                        return
                    share_root = Path(cfg_now.get("mac_share_root", str(DEFAULT_MAC_SHARE_ROOT)))
                    root_resolved = share_root.resolve()
                    src = resolve_safe_mac_path(share_root, rel)
                    if src is None or src == root_resolved or len(src.relative_to(root_resolved).parts) < 2:
                        self._send_json(403, {"error": "Cannot rename root or top-level Mac folder"})
                        return
                    if not src.exists():
                        self._send_json(404, {"error": "Source not found"})
                        return
                    new_rel = src.parent.relative_to(root_resolved).joinpath(new_name).as_posix()
                    dst = resolve_safe_mac_path(share_root, new_rel)
                    if dst is None:
                        self._send_json(403, {"error": "Forbidden destination"})
                        return
                    if dst.exists():
                        self._send_json(409, {"error": "Destination already exists"})
                        return
                    src.rename(dst)
                    self._send_json(200, {"ok": True, "path": new_rel, "name": new_name})
                    return
                if parsed.path == "/api/v1/continuity/event":
                    if hub is None:
                        self._send_json(503, {"error": "Continuity hub unavailable"})
                        return
                    length = int(self.headers.get("Content-Length", "0") or "0")
                    if length > MAX_CONTINUITY_BODY_BYTES:
                        self._send_json(413, {"error": "Payload too large"})
                        return
                    raw = self.rfile.read(length) if length > 0 else b"{}"
                    try:
                        body = json.loads(raw.decode("utf-8"))
                    except Exception:
                        self._send_json(400, {"error": "Invalid JSON"})
                        return
                    ev_type = str(body.get("type") or "").strip()
                    payload = body.get("payload") if isinstance(body.get("payload"), dict) else {}
                    cont_cfg = cfg_now.get("continuity") or {}
                    try:
                        if ev_type == "clipboard":
                            if not cont_cfg.get("clipboard_sync", True):
                                self._send_json(200, {"ok": True, "ignored": "disabled"})
                                return
                            item, _ = hub.ingest_clipboard(
                                origin=str(payload.get("origin") or "phone"),
                                kind=str(payload.get("kind") or "text"),
                                text=str(payload.get("text") or ""),
                                image_base64=str(payload.get("imageBase64") or ""),
                                mime=str(payload.get("mime") or "text/plain"),
                                ts_ms=payload.get("tsMs"),
                            )
                            self._send_json(200, {"ok": True, "hash": item.get("hash", "")})
                            return
                        if ev_type == "notification":
                            if not cont_cfg.get("notification_sync", True):
                                self._send_json(200, {"ok": True, "ignored": "disabled"})
                                return
                            accepted = hub.ingest_notification(payload)
                            self._send_json(200, {"ok": True, "accepted": accepted})
                            return
                        if ev_type == "notification_snapshot":
                            items = payload.get("items") if isinstance(payload.get("items"), list) else []
                            if cont_cfg.get("notification_sync", True):
                                hub.sync_notification_snapshot(items)
                            self._send_json(200, {"ok": True})
                            return
                        if ev_type == "notification_dismissed":
                            hub.dismiss_notification(str(payload.get("key") or ""))
                            self._send_json(200, {"ok": True})
                            return
                        if ev_type == "call_state":
                            if cont_cfg.get("call_sync", True):
                                hub.update_call_state(payload)
                            self._send_json(200, {"ok": True})
                            return
                        if ev_type == "sms_received":
                            if cont_cfg.get("sms_sync", True):
                                hub.ingest_sms_event(payload)
                            self._send_json(200, {"ok": True})
                            return
                        if ev_type == "media_state":
                            if cont_cfg.get("media_sync", True):
                                hub.update_media_state(payload)
                            self._send_json(200, {"ok": True})
                            return
                        if ev_type == "handoff":
                            saved_h = hub.ingest_handoff(payload)
                            self._send_json(200, {"ok": True, "handoff": saved_h})
                            return
                        if ev_type == "camera_capture":
                            res = hub.ingest_camera_result(payload)
                            self._send_json(200, {"ok": True, "localPath": res["localPath"], "bytes": res["bytes"]})
                            return
                        if ev_type == "ping_mac":
                            hub.ingest_ping_mac(payload)
                            self._send_json(200, {"ok": True})
                            return
                        if ev_type == "telemetry":
                            hub.update_phone_telemetry(payload)
                            self._send_json(200, {"ok": True})
                            return
                        if ev_type == "note":
                            saved_note = hub.update_note(
                                origin=str(payload.get("origin") or "phone"),
                                text=str(payload.get("text") or ""),
                                ts_ms=payload.get("tsMs"),
                            )
                            self._send_json(200, {"ok": True, "note": saved_note})
                            return
                        if ev_type == "media_bridge":
                            saved_mb = hub.update_media_bridge(payload)
                            self._send_json(200, {"ok": True, "mediaBridgeState": saved_mb})
                            return
                        self._send_json(400, {"error": f"Unknown continuity event: {ev_type}"})
                        return
                    except ValueError as exc:
                        self._send_json(400, {"error": str(exc)})
                        return
                self._send_json(404, {"error": "Not found"})

            def do_DELETE(self) -> None:
                cfg_now = get_cfg_fn()
                if is_paused_fn():
                    self._send_json(503, {"error": "AirBridge paused on Mac"})
                    return
                if not self._authorized(cfg_now.get("token", "")):
                    self._send_json(401, {"error": "Unauthorized"})
                    return
                parsed = urllib.parse.urlparse(self.path)
                if parsed.path == "/api/v1/mac/file":
                    qs = urllib.parse.parse_qs(parsed.query)
                    rel = qs.get("path", [""])[0]
                    share_root = Path(cfg_now.get("mac_share_root", str(DEFAULT_MAC_SHARE_ROOT)))
                    target = resolve_safe_mac_path(share_root, rel)
                    if target is None or target == share_root.resolve() or len(target.relative_to(share_root.resolve()).parts) < 2:
                        self._send_json(403, {"error": "Cannot delete root or top-level Mac folder"})
                        return
                    if target.is_dir():
                        shutil.rmtree(target)
                    elif target.exists():
                        target.unlink()
                    self._send_json(200, {"ok": True})
                    return
                self._send_json(404, {"error": "Not found"})

        class ReusableMacShareServer(http.server.ThreadingHTTPServer):
            allow_reuse_address = True
            daemon_threads = True
            block_on_close = False

            def handle_error(self, request, client_address) -> None:
                exc = sys.exc_info()[1]
                if isinstance(exc, (ConnectionResetError, BrokenPipeError)):
                    return
                super().handle_error(request, client_address)

        self._server = ReusableMacShareServer(("0.0.0.0", port), MacShareHandler)
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)
        self._thread.start()

    def stop(self) -> None:
        srv = self._server
        self._server = None
        if srv:
            try:
                srv.shutdown()
                srv.server_close()
            except Exception:
                pass
