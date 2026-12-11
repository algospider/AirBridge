"""mDNS (dns-sd), ADB, and ARP wireless discovery + outbound IP resolution."""

from __future__ import annotations

import re
import shutil
import socket
import subprocess
import time
from pathlib import Path
from typing import Any, Dict, Optional

from .client import PhoneClient
from .config import DEFAULT_PHONE_PORT


def probe_host(ip: str, port: int) -> Optional[Dict[str, Any]]:
    return PhoneClient(ip, port, "").health()


def get_outbound_ip_for(remote_host: str, remote_port: int = 8787) -> str:
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect((remote_host, remote_port))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


def discover_phone_ip(cfg: Dict[str, Any]) -> Optional[str]:
    port = int(cfg.get("port", DEFAULT_PHONE_PORT))
    saved_host = cfg.get("host", "").strip()
    if saved_host and probe_host(saved_host, port):
        return saved_host

    # 1. mDNS via macOS dns-sd with strict terminate/kill cleanup
    try:
        proc = subprocess.Popen(
            ["dns-sd", "-B", "_airbridge._tcp", "local."],
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
        )
        out = ""
        try:
            time.sleep(1.2)
            proc.terminate()
            out, _ = proc.communicate(timeout=1.5)
        except Exception:
            proc.kill()
            proc.wait(timeout=1.0)
        for line in out.splitlines():
            if "AirBridge" in line:
                instance = line.split()[-1].strip()
                rproc = subprocess.Popen(
                    ["dns-sd", "-L", instance, "_airbridge._tcp", "local."],
                    stdout=subprocess.PIPE,
                    stderr=subprocess.DEVNULL,
                    text=True,
                )
                rout = ""
                try:
                    time.sleep(0.9)
                    rproc.terminate()
                    rout, _ = rproc.communicate(timeout=1.5)
                except Exception:
                    rproc.kill()
                    rproc.wait(timeout=1.0)
                m = re.search(r"can be reached at\s+([^\s:]+):(\d+)", rout)
                if m:
                    hostname = m.group(1).rstrip(".")
                    try:
                        resolved_ip = socket.gethostbyname(hostname)
                        if probe_host(resolved_ip, port):
                            return resolved_ip
                    except Exception:
                        pass
    except Exception:
        pass

    # 2. Check attached ADB devices wlan0 interface
    adb_bin = shutil.which("adb") or "/opt/homebrew/bin/adb"
    if Path(adb_bin).exists():
        try:
            res = subprocess.run([adb_bin, "devices"], capture_output=True, text=True, timeout=3)
            for line in res.stdout.splitlines()[1:]:
                parts = line.split()
                if len(parts) >= 2 and parts[1] == "device":
                    ip_res = subprocess.run(
                        [adb_bin, "-s", parts[0], "shell", "ip -f inet addr show wlan0"],
                        capture_output=True,
                        text=True,
                        timeout=3,
                    )
                    m = re.search(r"inet\s+(\d+\.\d+\.\d+\.\d+)/", ip_res.stdout)
                    if m and probe_host(m.group(1), port):
                        return m.group(1)
        except Exception:
            pass

    # 3. Probe ARP cache peers
    try:
        arp = subprocess.run(["arp", "-an"], capture_output=True, text=True, timeout=2)
        for ip in re.findall(r"\((\d+\.\d+\.\d+\.\d+)\)", arp.stdout):
            if ip.endswith(".255") or ip.endswith(".1"):
                continue
            if probe_host(ip, port):
                return ip
    except Exception:
        pass

    return None
