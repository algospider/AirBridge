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
from .continuity import launch_scrcpy
from .daemon import DaemonState, bootstrap_usb, perform_sync_cycle, run_daemon, stop_daemon_process
from .db import SyncDatabase
from .discovery import discover_phone_ip, probe_host
from .webdav_proxy import is_mounted, mount_finder, unmount_finder


def main() -> int:
    parser = argparse.ArgumentParser(prog="airbridge", description="Wireless Android <-> macOS Full Continuity & Storage Bridge")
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
    sub.add_parser("daemon", help="Run WebDAV proxy, Mac share, Control API, and Continuity hub")
    sub.add_parser("stop", help="Stop daemon and unmount Finder (zero background battery drain)")
    sub.add_parser("quit", help="Stop daemon, unmount Finder, and quit AirBridge.app")
    sub.add_parser("cleanup-clutter", help="Archive stray root .xml dumps on phone to /sdcard/AirBridgeTrash")

    p_ring = sub.add_parser("ring", help="Ring Galaxy S25 (Find My Phone)")
    p_ring.add_argument("--stop", action="store_true")
    p_mirror = sub.add_parser("mirror", help="Mirror S25 screen or Continuity Camera via scrcpy")
    p_mirror.add_argument("--camera", action="store_true")
    p_mirror.add_argument("--facing", default="back", choices=("back", "front"))
    p_mirror.add_argument("--screen-off", action="store_true")
    p_clip = sub.add_parser("clipboard", help="Push text clipboard to S25 or pull from S25")
    p_clip.add_argument("text", nargs="?", default=None)
    p_handoff = sub.add_parser("handoff", help="Open URL or snippet on S25")
    p_handoff.add_argument("url")
    p_sms = sub.add_parser("sms", help="Send SMS from S25")
    p_sms.add_argument("number")
    p_sms.add_argument("message")
    p_call = sub.add_parser("call", help="Place a phone call from S25")
    p_call.add_argument("number")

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
            try:
                subprocess.run(["osascript", "-e", 'tell application "AirBridge" to quit'], capture_output=True, timeout=2.5)
            except Exception:
                pass
            import os, time
            user = os.environ.get("USER", "")
            for _ in range(12):
                chk = subprocess.run(["pgrep", "-u", user, "-x", "AirBridgeApp"], capture_output=True)
                if chk.returncode != 0:
                    break
                time.sleep(0.1)
            if user:
                subprocess.run(["pkill", "-TERM", "-u", user, "-x", "AirBridgeApp"], capture_output=True)
        print(json.dumps(res))
        return 0

    if args.cmd == "cleanup-clutter":
        res = PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).cleanup_clutter("archive")
        print(json.dumps(res, indent=2))
        return 0

    if args.cmd == "ring":
        res = PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).continuity_ring(not args.stop)
        print(json.dumps(res, indent=2))
        return 0

    if args.cmd == "mirror":
        res = launch_scrcpy(
            cfg,
            mode="camera" if args.camera else "display",
            camera_facing=args.facing,
            turn_screen_off=args.screen_off,
        )
        print(json.dumps(res, indent=2))
        return 0 if res.get("ok") else 1

    if args.cmd == "clipboard":
        client = PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"])
        if args.text is not None:
            res = client.continuity_clipboard_push({"origin": "mac", "kind": "text", "text": args.text})
        else:
            res = client.continuity_clipboard_pull()
        print(json.dumps(res, indent=2))
        return 0

    if args.cmd == "handoff":
        res = PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).continuity_handoff(url=args.url)
        print(json.dumps(res, indent=2))
        return 0

    if args.cmd == "sms":
        res = PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).continuity_sms_send(args.number, args.message)
        print(json.dumps(res, indent=2))
        return 0

    if args.cmd == "call":
        res = PhoneClient(cfg["host"], int(cfg["port"]), cfg["token"]).continuity_call_action("dial", number=args.number)
        print(json.dumps(res, indent=2))
        return 0

    return 0


if __name__ == "__main__":
    sys.exit(main())
