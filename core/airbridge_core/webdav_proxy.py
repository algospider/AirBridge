"""Loopback WebDAV proxy and native macOS Finder mount_webdav manager."""

from __future__ import annotations

import http.client
import http.server
import os
import re
import subprocess
import sys
import threading
from pathlib import Path
from typing import Any, Callable, Dict, Optional, Tuple

from .config import DEFAULT_DAV_PROXY_PORT, DEFAULT_MOUNT_POINT


class WebDavProxyServer:
    """Loopback HTTP/WebDAV proxy on 127.0.0.1 that injects X-AirBridge-Token."""

    def __init__(self, get_target: Callable[[], Tuple[str, int, str]], listen_port: int):
        self.get_target = get_target
        self.listen_port = listen_port
        self._server: Optional[http.server.ThreadingHTTPServer] = None
        self._thread: Optional[threading.Thread] = None

    def start(self) -> None:
        if self._server is not None:
            return
        get_target_fn = self.get_target

        class ProxyHandler(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, format: str, *args: Any) -> None:
                pass

            def _proxy(self) -> None:
                host, port, token = get_target_fn()
                raw_len = self.headers.get("Content-Length")
                length = int(raw_len) if raw_len and raw_len.isdigit() else 0
                is_chunked = "chunked" in (self.headers.get("Transfer-Encoding", "") or "").lower()

                conn = http.client.HTTPConnection(host, port, timeout=120.0)
                try:
                    conn.putrequest(self.command, self.path)
                    for k, v in self.headers.items():
                        kl = k.lower()
                        if kl in ("host", "connection", "proxy-connection", "transfer-encoding", "content-length", "expect"):
                            continue
                        if kl == "destination":
                            v = re.sub(r"^https?://[^/]+", f"http://{host}:{port}", v)
                        conn.putheader(k, v)
                    conn.putheader("Host", f"{host}:{port}")
                    conn.putheader("X-AirBridge-Token", token)
                    conn.putheader("Connection", "close")
                    if is_chunked:
                        conn.putheader("Transfer-Encoding", "chunked")
                    else:
                        conn.putheader("Content-Length", str(length))
                    conn.endheaders()

                    buf_sz = 128 * 1024
                    if is_chunked:
                        while True:
                            sz_line = self.rfile.readline().strip()
                            if not sz_line:
                                break
                            sz = int(sz_line.split(b";", 1)[0], 16)
                            if sz == 0:
                                while self.rfile.readline().strip():
                                    pass
                                conn.send(b"0\r\n\r\n")
                                break
                            conn.send(f"{sz:x}\r\n".encode("ascii"))
                            rem_chunk = sz
                            while rem_chunk > 0:
                                data = self.rfile.read(min(buf_sz, rem_chunk))
                                if not data:
                                    break
                                conn.send(data)
                                rem_chunk -= len(data)
                            conn.send(b"\r\n")
                            self.rfile.read(2)
                    elif length > 0:
                        rem = length
                        while rem > 0:
                            data = self.rfile.read(min(buf_sz, rem))
                            if not data:
                                break
                            conn.send(data)
                            rem -= len(data)

                    resp = conn.getresponse()
                    self.send_response(resp.status, resp.reason)
                    resp_len_hdr = resp.getheader("Content-Length")
                    resp_chunked = "chunked" in (resp.getheader("Transfer-Encoding") or "").lower()
                    for rk, rv in resp.getheaders():
                        if rk.lower() in ("transfer-encoding", "connection", "content-length"):
                            continue
                        self.send_header(rk, rv)
                    if resp_len_hdr is not None and not resp_chunked:
                        self.send_header("Content-Length", resp_len_hdr)
                    elif resp_chunked or self.command == "HEAD":
                        if self.command != "HEAD":
                            self.send_header("Transfer-Encoding", "chunked")
                    self.send_header("Connection", "close")
                    self.end_headers()

                    if self.command != "HEAD":
                        try:
                            if resp_chunked:
                                while True:
                                    chunk = resp.read(buf_sz)
                                    if not chunk:
                                        self.wfile.write(b"0\r\n\r\n")
                                        break
                                    self.wfile.write(f"{len(chunk):x}\r\n".encode("ascii") + chunk + b"\r\n")
                            else:
                                while True:
                                    chunk = resp.read(buf_sz)
                                    if not chunk:
                                        break
                                    self.wfile.write(chunk)
                        except (BrokenPipeError, ConnectionResetError):
                            pass
                except Exception as exc:
                    msg = f"Proxy error: {exc}\n".encode("utf-8")
                    try:
                        self.send_response(502, "Bad Gateway")
                        self.send_header("Content-Length", str(len(msg)))
                        self.send_header("Connection", "close")
                        self.end_headers()
                        self.wfile.write(msg)
                    except (BrokenPipeError, ConnectionResetError):
                        pass
                finally:
                    conn.close()

            def __getattr__(self, name: str) -> Any:
                if name.startswith("do_"):
                    return self._proxy
                raise AttributeError(name)

        class ReusableThreadingServer(http.server.ThreadingHTTPServer):
            allow_reuse_address = True
            daemon_threads = True
            block_on_close = False

            def handle_error(self, request, client_address) -> None:
                exc = sys.exc_info()[1]
                if isinstance(exc, (ConnectionResetError, BrokenPipeError)):
                    return
                super().handle_error(request, client_address)

        self._server = ReusableThreadingServer(("127.0.0.1", self.listen_port), ProxyHandler)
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


def is_mounted(mount_point: Path) -> bool:
    try:
        res = subprocess.run(["/sbin/mount"], capture_output=True, text=True, timeout=3)
        target = str(mount_point.resolve()) if mount_point.exists() else str(mount_point)
        for line in res.stdout.splitlines():
            if f" on {target} " in line or f" on {mount_point} " in line:
                return True
    except Exception:
        pass
    return False


def is_mount_healthy(mount_point: Path, timeout: float = 2.0) -> bool:
    """Verify mount is present and its root vnode responds without stale ENOENT/hang."""
    if not is_mounted(mount_point):
        return False
    ok = [False]

    def _probe() -> None:
        try:
            os.listdir(str(mount_point))
            ok[0] = True
        except Exception:
            ok[0] = False

    t = threading.Thread(target=_probe, daemon=True)
    t.start()
    t.join(timeout=timeout)
    return ok[0]


def mount_finder(cfg: Dict[str, Any]) -> Tuple[bool, str]:
    mount_point = Path(cfg.get("mount_point", str(DEFAULT_MOUNT_POINT)))
    if is_mounted(mount_point):
        if is_mount_healthy(mount_point, timeout=1.5):
            return True, f"Already mounted at {mount_point}"
        unmount_finder(cfg)
    mount_point.mkdir(parents=True, exist_ok=True)

    dav_port = int(cfg.get("dav_proxy_port", DEFAULT_DAV_PROXY_PORT))
    vol_name = cfg.get("device_name") or "Android Phone"
    try:
        res = subprocess.run(
            ["/sbin/mount_webdav", "-S", "-v", vol_name, f"http://127.0.0.1:{dav_port}/", str(mount_point)],
            capture_output=True,
            text=True,
            timeout=10,
        )
        if res.returncode == 0:
            return True, f"Mounted {vol_name} at {mount_point}"
        return False, (res.stderr or res.stdout or f"mount_webdav exited {res.returncode}").strip()
    except (subprocess.TimeoutExpired, OSError) as exc:
        return False, f"Mount failed: {exc}"


def unmount_finder(cfg: Dict[str, Any]) -> Tuple[bool, str]:
    mount_point = Path(cfg.get("mount_point", str(DEFAULT_MOUNT_POINT)))
    if not is_mounted(mount_point):
        return True, "Not mounted"
    for cmd in (
        ["/sbin/umount", str(mount_point)],
        ["/sbin/umount", "-f", str(mount_point)],
        ["/usr/sbin/diskutil", "unmount", "force", str(mount_point)],
    ):
        try:
            res = subprocess.run(cmd, capture_output=True, text=True, timeout=4)
            if res.returncode == 0 or not is_mounted(mount_point):
                return True, (res.stdout or res.stderr or "Unmounted").strip()
        except (subprocess.TimeoutExpired, OSError):
            continue
    return not is_mounted(mount_point), "Unmount timed out"
