#!/usr/bin/env python3
"""Command-line entrypoint for AirBridge."""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
from pathlib import Path

from .client import PhoneClient
from .config import load_config, save_config
from .daemon import DaemonState, bootstrap_usb, perform_sync_cycle, run_daemon, stop_daemon_process
from .db import SyncDatabase
from .discovery import discover_phone_ip, probe_host
from .webdav_proxy import is_mounted, mount_finder, unmount_finder


def main() -> int:
    parser = argparse.ArgumentParser(prog="airbridge", description="Wireless Android <-> macOS Dual Storage Bridge")
    sub = parser.add_subparsers(dest="cmd", required=True)

    sub.add_parser("status", help="Show connection, mount, and storage status")
    p_sync = sub.add_parser("sync", help="Run incremental folder sync now")
    p_sync.add_argument("--dry-run", action="store_true")
    p_conn = sub.add_parser("connect", help="Probe/connect to phone by IP or auto-discovery")
    p_conn.add_argument("host", nargs="?", default=None)
    sub.add_parser("mount", help="Mount phone storage wirelessly in Finder")
    sub.add_parser("unmount", help="Unmount phone storage from Finder")
    sub.add_parser("discover", help="Discover phone on Wi-Fi")
    p_boot = sub.add_parser("bootstrap-usb", help="Provision wireless sync & ADB from USB connection")
    p_boot.add_argument("--serial", default=None)
    p_boot.add_argument("--apk", default=None)
    sub.add_parser("daemon", help="Run WebDAV proxy, Mac share, Control API, and auto-sync loop")
    sub.add_parser("stop", help="Stop daemon and unmount Finder (zero background battery drain)")
    sub.add_parser("quit", help="Stop daemon, unmount Finder, and quit AirBridge.app")
    sub.add_parser("cleanup-clutter", help="Archive stray root .xml dumps on phone to /sdcard/AirBridgeTrash")

    args = parser.parse_args()
    cfg = load_config()

    if args.cmd == "bootstrap-usb":
        print(json.dumps(bootstrap_usb(args.serial, args.apk), indent=2))
        return 0

    if args.cmd in ("discover", "connect"):
        ip = args.host.strip() if getattr(args, "host", None) else discover_phone_ip(cfg)
        if ip and probe_host(ip, int(cfg["port"])):
            cfg["host"] = ip
            save_config(cfg)
            print(json.dumps({"connected": True, "ip": ip, "port": cfg["port"]}))
            return 0
        print(json.dumps({"connected": False}))
        return 1

    if args.cmd == "status":
        client = PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"])
        pinfo = None
        try:
            pinfo = client.info()
        except Exception:
            pass
        print(json.dumps({
            "host": cfg["host"],
            "port": cfg["port"],
            "mounted": is_mounted(Path(cfg["mount_point"])),
            "mount_point": cfg["mount_point"],
            "sync_root": cfg["sync_root"],
            "phone": pinfo,
        }, indent=2))
        return 0

    if args.cmd == "sync":
        res = perform_sync_cycle(DaemonState(cfg, SyncDatabase()), dry_run=args.dry_run)
        print(json.dumps(res, indent=2))
        return 0 if res.get("ok") else 1

    if args.cmd == "mount":
        ok, msg = mount_finder(cfg)
        print(msg)
        return 0 if ok else 1

    if args.cmd == "unmount":
        ok, msg = unmount_finder(cfg)
        print(msg)
        return 0 if ok else 1

    if args.cmd == "daemon":
        run_daemon()
        return 0

    if args.cmd in ("stop", "quit"):
        res = stop_daemon_process()
        if args.cmd == "quit":
            subprocess.run(["osascript", "-e", 'tell application "AirBridge" to quit'], capture_output=True)
        print(json.dumps(res))
        return 0

    if args.cmd == "cleanup-clutter":
        res = PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).cleanup_clutter("archive")
        print(json.dumps(res, indent=2))
        return 0

    return 0


if __name__ == "__main__":
    sys.exit(main())
