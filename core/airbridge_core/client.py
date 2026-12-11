"""Pooled direct HTTP/1.1 client for communicating with the Android BridgeServer."""

from __future__ import annotations

import http.client
import json
import os
import threading
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, Dict, Optional, Tuple

_DIRECT_OPENER = urllib.request.build_opener(urllib.request.ProxyHandler({}))


class PhoneClient:
    def __init__(self, host: str, port: int, token: str, timeout: float = 8.0):
        self.host = host
        self.port = port
        self.token = token
        self.timeout = timeout
        self._tls = threading.local()

    def _get_conn(self) -> http.client.HTTPConnection:
        conn = getattr(self._tls, "conn", None)
        if conn is None:
            conn = http.client.HTTPConnection(self.host, self.port, timeout=120.0)
            self._tls.conn = conn
        return conn

    def _reset_conn(self) -> None:
        conn = getattr(self._tls, "conn", None)
        if conn is not None:
            try:
                conn.close()
            except Exception:
                pass
            self._tls.conn = None

    def close(self) -> None:
        self._reset_conn()

    @property
    def base_url(self) -> str:
        return f"http://{self.host}:{self.port}"

    def _headers(self, extra: Optional[Dict[str, str]] = None) -> Dict[str, str]:
        h = {"X-AirBridge-Token": self.token}
        if extra:
            h.update(extra)
        return h

    def _open(self, req: urllib.request.Request, timeout: float):
        return _DIRECT_OPENER.open(req, timeout=timeout)

    def health(self, timeout: float = 2.5) -> Optional[Dict[str, Any]]:
        try:
            req = urllib.request.Request(f"{self.base_url}/health", method="GET")
            with self._open(req, timeout=timeout) as resp:
                return json.loads(resp.read().decode("utf-8"))
        except Exception:
            return None

    def info(self, timeout: Optional[float] = None) -> Dict[str, Any]:
        req = urllib.request.Request(f"{self.base_url}/api/v1/info", headers=self._headers(), method="GET")
        with self._open(req, timeout=timeout or self.timeout) as resp:
            return json.loads(resp.read().decode("utf-8"))

    def manifest(self, remote_path: str, respect_nomedia: bool = True) -> Dict[str, Any]:
        qs = urllib.parse.urlencode({"path": remote_path, "nomedia": "1" if respect_nomedia else "0"})
        req = urllib.request.Request(f"{self.base_url}/api/v1/manifest?{qs}", headers=self._headers(), method="GET")
        with self._open(req, timeout=30.0) as resp:
            return json.loads(resp.read().decode("utf-8"))

    def download_file(self, remote_path: str, local_dest: Path, expected_mtime_ms: Optional[int] = None) -> int:
        local_dest.parent.mkdir(parents=True, exist_ok=True)
        tmp = local_dest.with_name(f".airbridge_tmp_{local_dest.name}")
        qs = urllib.parse.urlencode({"path": remote_path})
        req = urllib.request.Request(f"{self.base_url}/api/v1/file?{qs}", headers=self._headers(), method="GET")
        total = 0
        try:
            with self._open(req, timeout=120.0) as resp, tmp.open("wb") as out:
                hdr_mtime = resp.headers.get("X-Mtime-Ms")
                if expected_mtime_ms is None and hdr_mtime and hdr_mtime.isdigit():
                    expected_mtime_ms = int(hdr_mtime)
                while True:
                    chunk = resp.read(128 * 1024)
                    if not chunk:
                        break
                    out.write(chunk)
                    total += len(chunk)
            tmp.replace(local_dest)
            if expected_mtime_ms and expected_mtime_ms > 0:
                sec = expected_mtime_ms / 1000.0
                os.utime(local_dest, (sec, sec))
            return total
        except Exception:
            if tmp.exists():
                tmp.unlink(missing_ok=True)
            raise

    def upload_file_with_meta(self, local_src: Path, remote_path: str) -> Tuple[int, Optional[int]]:
        st = local_src.stat()
        mtime_ms = int(st.st_mtime * 1000)
        size = st.st_size
        qs = urllib.parse.urlencode({"path": remote_path, "mtime": str(mtime_ms)})
        for attempt in range(2):
            conn = self._get_conn()
            try:
                conn.putrequest("PUT", f"/api/v1/file?{qs}")
                conn.putheader("X-AirBridge-Token", self.token)
                conn.putheader("Content-Length", str(size))
                conn.putheader("Content-Type", "application/octet-stream")
                conn.putheader("Connection", "keep-alive")
                conn.endheaders()
                sent = 0
                with local_src.open("rb") as f:
                    while True:
                        chunk = f.read(128 * 1024)
                        if not chunk:
                            break
                        conn.send(chunk)
                        sent += len(chunk)
                resp = conn.getresponse()
                body = resp.read()
                if resp.getheader("Connection", "").lower() == "close":
                    self._reset_conn()
                if resp.status >= 300:
                    raise RuntimeError(f"Upload failed ({resp.status}): {body.decode('utf-8', 'ignore')}")
                remote_mtime: Optional[int] = None
                try:
                    meta = json.loads(body.decode("utf-8"))
                    if isinstance(meta.get("mtimeMs"), int) and meta["mtimeMs"] > 0:
                        remote_mtime = int(meta["mtimeMs"])
                except Exception:
                    pass
                return sent, remote_mtime
            except (http.client.HTTPException, OSError):
                self._reset_conn()
                if attempt == 1:
                    raise
        return 0, None

    def upload_file(self, local_src: Path, remote_path: str) -> int:
        sent, _ = self.upload_file_with_meta(local_src, remote_path)
        return sent

    def delete_file(self, remote_path: str) -> None:
        qs = urllib.parse.urlencode({"path": remote_path})
        req = urllib.request.Request(f"{self.base_url}/api/v1/file?{qs}", headers=self._headers(), method="DELETE")
        with self._open(req, timeout=self.timeout) as resp:
            resp.read()

    def mkdir(self, remote_path: str) -> None:
        qs = urllib.parse.urlencode({"path": remote_path})
        req = urllib.request.Request(f"{self.base_url}/api/v1/mkdir?{qs}", headers=self._headers(), data=b"", method="POST")
        with self._open(req, timeout=self.timeout) as resp:
            resp.read()

    def cleanup_clutter(self, mode: str = "archive") -> Dict[str, Any]:
        req = urllib.request.Request(
            f"{self.base_url}/api/v1/cleanup",
            headers=self._headers({"Content-Type": "application/json"}),
            data=json.dumps({"mode": mode}).encode("utf-8"),
            method="POST",
        )
        with self._open(req, timeout=15.0) as resp:
            return json.loads(resp.read().decode("utf-8"))

    def list_dir(self, remote_path: str = "", sort_by: str = "name") -> Dict[str, Any]:
        qs = urllib.parse.urlencode({"path": remote_path, "sort": sort_by})
        req = urllib.request.Request(f"{self.base_url}/api/v1/ls?{qs}", headers=self._headers(), method="GET")
        with self._open(req, timeout=15.0) as resp:
            return json.loads(resp.read().decode("utf-8"))

    def register_mac_peer(self, mac_host: str, mac_port: int, mac_name: str, share_root: str) -> Dict[str, Any]:
        payload = json.dumps({
            "macHost": mac_host,
            "macPort": mac_port,
            "macName": mac_name,
            "macRoot": share_root,
        }).encode("utf-8")
        req = urllib.request.Request(
            f"{self.base_url}/api/v1/mac-peer",
            headers=self._headers({"Content-Type": "application/json"}),
            data=payload,
            method="POST",
        )
        with self._open(req, timeout=5.0) as resp:
            return json.loads(resp.read().decode("utf-8"))
