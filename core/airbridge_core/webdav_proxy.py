"""Loopback WebDAV proxy and native macOS Finder mount_webdav manager."""

from __future__ import annotations

import http.client
import http.server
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
                length = int(self.headers.get("Content-Length", "0") or "0")
                is_chunked = "chunked" in (self.headers.get("Transfer-Encoding", "") or "").lower()
                body = b""
                if is_chunked:
                    chunks = []
                    while True:
                        sz_line = self.rfile.readline().strip()
                        if not sz_line:
                            break
                        sz = int(sz_line.split(b";", 1)[0], 16)
                        if sz == 0:
                            while self.rfile.readline().strip():
                                pass
                            break
                        chunks.append(self.rfile.read(sz))
                        self.rfile.read(2)
                    body = b"".join(chunks)
                elif length > 0:
                    body = self.rfile.read(length)

                fwd_headers: Dict[str, str] = {}
                for k, v in self.headers.items():
                    kl = k.lower()
                    if kl in ("host", "connection", "proxy-connection", "transfer-encoding", "content-length", "expect"):
                        continue
                    if kl == "destination":
                        v = re.sub(r"^https?://[^/]+", f"http://{host}:{port}", v)
                    fwd_headers[k] = v
                fwd_headers["Host"] = f"{host}:{port}"
                fwd_headers["X-AirBridge-Token"] = token
                fwd_headers["Content-Length"] = str(len(body))
                fwd_headers["Connection"] = "close"

                conn = http.client.HTTPConnection(host, port, timeout=60.0)
                try:
                    conn.request(self.command, self.path, body=body, headers=fwd_headers)
                    resp = conn.getresponse()
                    resp_body = resp.read()
                    self.send_response(resp.status, resp.reason)
                    for rk, rv in resp.getheaders():
                        if rk.lower() in ("transfer-encoding", "connection", "content-length"):
                            continue
                        self.send_header(rk, rv)
                    self.send_header("Content-Length", str(len(resp_body)))
                    self.send_header("Connection", "close")
                    self.end_headers()
                    if self.command != "HEAD" and resp_body:
                        try:
                            self.wfile.write(resp_body)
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

            def handle_error(self, request, client_address) -> None:
                exc = sys.exc_info()[1]
                if isinstance(exc, (ConnectionResetError, BrokenPipeError)):
                    return
                super().handle_error(request, client_address)

        self._server = ReusableThreadingServer(("127.0.0.1", self.listen_port), ProxyHandler)
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)
        self._thread.start()

    def stop(self) -> None:
        if self._server:
            self._server.shutdown()
            self._server.server_close()
            self._server = None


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


def mount_finder(cfg: Dict[str, Any]) -> Tuple[bool, str]:
    mount_point = Path(cfg.get("mount_point", str(DEFAULT_MOUNT_POINT)))
    mount_point.mkdir(parents=True, exist_ok=True)
    if is_mounted(mount_point):
        return True, f"Already mounted at {mount_point}"

    dav_port = int(cfg.get("dav_proxy_port", DEFAULT_DAV_PROXY_PORT))
    vol_name = cfg.get("device_name", "Galaxy S25")
    res = subprocess.run(
        ["/sbin/mount_webdav", "-S", "-v", vol_name, f"http://127.0.0.1:{dav_port}/", str(mount_point)],
        capture_output=True,
        text=True,
        timeout=10,
    )
    if res.returncode == 0:
        return True, f"Mounted {vol_name} at {mount_point}"
    return False, (res.stderr or res.stdout or f"mount_webdav exited {res.returncode}").strip()


def unmount_finder(cfg: Dict[str, Any]) -> Tuple[bool, str]:
    mount_point = Path(cfg.get("mount_point", str(DEFAULT_MOUNT_POINT)))
    if not is_mounted(mount_point):
        return True, "Not mounted"
    res = subprocess.run(["/sbin/umount", str(mount_point)], capture_output=True, text=True, timeout=6)
    if res.returncode != 0:
        res = subprocess.run(["/usr/sbin/diskutil", "unmount", "force", str(mount_point)], capture_output=True, text=True, timeout=6)
    return res.returncode == 0, (res.stdout or res.stderr or "Unmounted").strip()
