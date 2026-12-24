"""Configuration, constants, ignore predicates, and byte formatting."""

from __future__ import annotations

import json
import os
from pathlib import Path
from typing import Any, Dict

APP_DIR = Path.home() / ".airbridge"
CONFIG_PATH = APP_DIR / "config.json"
DB_PATH = APP_DIR / "sync.db"
PID_PATH = APP_DIR / "daemon.pid"
LOG_PATH = APP_DIR / "airbridge.log"
DEFAULT_MOUNT_POINT = Path.home() / "Phone"
DEFAULT_SYNC_ROOT = Path.home() / "PhoneSync"
DEFAULT_MAC_SHARE_ROOT = Path.home()
DEFAULT_PHONE_PORT = 8787
DEFAULT_MAC_SHARE_PORT = 8788
DEFAULT_MAC_MEDIA_PORT = 8789
DEFAULT_DAV_PROXY_PORT = 18787
DEFAULT_UI_PORT = 8765
ANDROID_PKG = "com.algospider.airbridge"

IGNORE_NAMES = {
    ".DS_Store", ".localized", ".trash-storage", "AirBridgeTrash", ".git", ".nomedia", ".thumbnails"
}

SENSITIVE_MAC_TOP_DIRS = {
    ".ssh", ".gnupg", ".aws", ".kube", ".airbridge", ".android", ".docker",
    ".npm", ".gradle", ".cache", "Library"
}
SENSITIVE_MAC_FILES = {".env", ".netrc", ".bash_history", ".zsh_history"}
SENSITIVE_MAC_EXTS = {".pem", ".key", ".p12", ".jks", ".keystore"}


def is_ignored_name(name: str) -> bool:
    return name in IGNORE_NAMES or name.startswith("._") or name.startswith(".airbridge_tmp_")


def default_config() -> Dict[str, Any]:
    return {
        "device_name": "Android Phone",
        "host": "",
        "port": DEFAULT_PHONE_PORT,
        "token": "",
        "adb_serial": "",
        "mount_point": str(DEFAULT_MOUNT_POINT),
        "sync_root": str(DEFAULT_SYNC_ROOT),
        "mac_share_root": str(DEFAULT_MAC_SHARE_ROOT),
        "mac_share_port": DEFAULT_MAC_SHARE_PORT,
        "mac_media_port": DEFAULT_MAC_MEDIA_PORT,
        "mac_share_enabled": True,
        "dav_proxy_port": DEFAULT_DAV_PROXY_PORT,
        "ui_port": DEFAULT_UI_PORT,
        "auto_sync_enabled": False,
        "auto_sync_interval_sec": 30,
        "auto_mount_finder": True,
        "skip_nomedia": True,
        "continuity": {
            "clipboard_sync": True,
            "notification_sync": True,
            "sms_sync": True,
            "call_sync": True,
            "media_sync": True,
            "handoff_auto_open": False,
            "dnd_sync": False,
            "muted_notification_packages": [],
        },
        "folders": [
            {"id": "drop", "local": "Drop", "remote": "AirBridgeDrop", "mode": "two_way", "enabled": False},
            {"id": "college", "local": "College", "remote": "College", "mode": "two_way", "enabled": False},
            {"id": "documents", "local": "Documents", "remote": "Documents", "mode": "two_way", "enabled": False},
            {"id": "camera", "local": "Camera", "remote": "DCIM/Camera", "mode": "phone_to_mac", "enabled": False},
            {"id": "screenshots", "local": "Screenshots", "remote": "Pictures/Screenshots", "mode": "phone_to_mac", "enabled": False},
            {"id": "downloads", "local": "Downloads", "remote": "Download", "mode": "phone_to_mac", "enabled": False},
        ],
    }


def load_config() -> Dict[str, Any]:
    APP_DIR.mkdir(parents=True, exist_ok=True)
    if not CONFIG_PATH.exists():
        cfg = default_config()
        save_config(cfg)
        return cfg
    with CONFIG_PATH.open("r", encoding="utf-8") as f:
        cfg = json.load(f)
    base = default_config()
    for k, v in base.items():
        if isinstance(v, dict) and isinstance(cfg.get(k), dict):
            merged = dict(v)
            merged.update(cfg[k])
            cfg[k] = merged
        else:
            cfg.setdefault(k, v)
    return cfg


def save_config(cfg: Dict[str, Any]) -> None:
    APP_DIR.mkdir(parents=True, exist_ok=True)
    tmp = CONFIG_PATH.with_suffix(".tmp")
    with tmp.open("w", encoding="utf-8") as f:
        json.dump(cfg, f, indent=2)
    os.chmod(tmp, 0o600)
    tmp.replace(CONFIG_PATH)


def format_bytes(n: int) -> str:
    val = float(n)
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if val < 1024.0 or unit == "TB":
            return f"{int(val)} {unit}" if unit == "B" else f"{val:.1f} {unit}"
        val /= 1024.0
    return f"{n} B"
