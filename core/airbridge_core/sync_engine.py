"""3-way SQLite-backed folder sync engine with .nomedia protection and conflict preservation."""

from __future__ import annotations

import concurrent.futures
import dataclasses
import os
import shutil
import threading
import time
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional, Tuple

from .client import PhoneClient
from .config import is_ignored_name, save_config
from .db import SyncDatabase
from .discovery import discover_phone_ip

MTIME_TOLERANCE_MS = 2500


@dataclasses.dataclass
class FileMeta:
    rel_path: str
    size: int
    mtime_ms: int


@dataclasses.dataclass
class SyncAction:
    op: str  # "upload", "download", "delete_local", "delete_remote", "conflict_download", "conflict_upload"
    rel_path: str
    size: int = 0
    detail: str = ""


@dataclasses.dataclass
class SyncSummary:
    uploaded: int = 0
    downloaded: int = 0
    deleted_local: int = 0
    deleted_remote: int = 0
    conflicts: int = 0
    bytes_transferred: int = 0
    errors: List[str] = dataclasses.field(default_factory=list)
    actions: List[SyncAction] = dataclasses.field(default_factory=list)


def meta_changed(cur: FileMeta, prev_size: int, prev_mtime_ms: int) -> bool:
    if cur.size != prev_size:
        return True
    return abs(cur.mtime_ms - prev_mtime_ms) > MTIME_TOLERANCE_MS


def metas_match(a: FileMeta, b: FileMeta) -> bool:
    return a.size == b.size and abs(a.mtime_ms - b.mtime_ms) <= MTIME_TOLERANCE_MS


def scan_local_folder(local_root: Path, skip_nomedia: bool = True) -> Dict[str, FileMeta]:
    result: Dict[str, FileMeta] = {}
    if not local_root.exists():
        return result
    root_resolved = local_root.resolve()
    for dirpath, dirnames, filenames in os.walk(root_resolved):
        cur_path = Path(dirpath)
        if skip_nomedia and cur_path != root_resolved and ".nomedia" in filenames:
            dirnames[:] = []
            continue
        dirnames[:] = [d for d in dirnames if not is_ignored_name(d)]
        for fn in filenames:
            if is_ignored_name(fn):
                continue
            full = cur_path / fn
            try:
                st = full.stat()
            except OSError:
                continue
            rel = full.relative_to(root_resolved).as_posix()
            result[rel] = FileMeta(rel_path=rel, size=st.st_size, mtime_ms=int(st.st_mtime * 1000))
    return result


def compute_sync_plan(
    mode: str,
    local_map: Dict[str, FileMeta],
    remote_map: Dict[str, FileMeta],
    baseline: Dict[str, Tuple[int, int, int, int]],
) -> List[SyncAction]:
    actions: List[SyncAction] = []
    all_paths = sorted(set(local_map.keys()) | set(remote_map.keys()) | set(baseline.keys()))

    for rel in all_paths:
        l_meta = local_map.get(rel)
        r_meta = remote_map.get(rel)
        base = baseline.get(rel)

        if mode == "phone_to_mac":
            if r_meta is not None:
                if l_meta is None:
                    actions.append(SyncAction("download", rel, r_meta.size, "New on phone"))
                elif not metas_match(l_meta, r_meta):
                    if base is None or meta_changed(r_meta, base[2], base[3]):
                        actions.append(SyncAction("download", rel, r_meta.size, "Updated on phone"))
            continue

        if mode == "mac_to_phone":
            if l_meta is not None:
                if r_meta is None:
                    actions.append(SyncAction("upload", rel, l_meta.size, "New on Mac"))
                elif not metas_match(l_meta, r_meta):
                    if base is None or meta_changed(l_meta, base[0], base[1]):
                        actions.append(SyncAction("upload", rel, l_meta.size, "Updated on Mac"))
            continue

        if base is None:
            if l_meta is not None and r_meta is None:
                actions.append(SyncAction("upload", rel, l_meta.size, "New on Mac"))
            elif r_meta is not None and l_meta is None:
                actions.append(SyncAction("download", rel, r_meta.size, "New on phone"))
            elif l_meta is not None and r_meta is not None and not metas_match(l_meta, r_meta):
                if l_meta.mtime_ms >= r_meta.mtime_ms:
                    actions.append(SyncAction("conflict_upload", rel, l_meta.size, "Both exist (Mac newer)"))
                else:
                    actions.append(SyncAction("conflict_download", rel, r_meta.size, "Both exist (Phone newer)"))
        else:
            b_lsz, b_lmtime, b_rsz, b_rmtime = base
            if l_meta is not None and r_meta is not None:
                l_chg = meta_changed(l_meta, b_lsz, b_lmtime)
                r_chg = meta_changed(r_meta, b_rsz, b_rmtime)
                if l_chg and not r_chg:
                    actions.append(SyncAction("upload", rel, l_meta.size, "Modified on Mac"))
                elif r_chg and not l_chg:
                    actions.append(SyncAction("download", rel, r_meta.size, "Modified on phone"))
                elif l_chg and r_chg and not metas_match(l_meta, r_meta):
                    if l_meta.mtime_ms >= r_meta.mtime_ms:
                        actions.append(SyncAction("conflict_upload", rel, l_meta.size, "Both modified (Mac newer)"))
                    else:
                        actions.append(SyncAction("conflict_download", rel, r_meta.size, "Both modified (Phone newer)"))
            elif l_meta is not None and r_meta is None:
                if meta_changed(l_meta, b_lsz, b_lmtime):
                    actions.append(SyncAction("upload", rel, l_meta.size, "Modified on Mac vs deleted on phone"))
                else:
                    actions.append(SyncAction("delete_local", rel, 0, "Deleted on phone"))
            elif r_meta is not None and l_meta is None:
                if meta_changed(r_meta, b_rsz, b_rmtime):
                    actions.append(SyncAction("download", rel, r_meta.size, "Modified on phone vs deleted on Mac"))
                else:
                    actions.append(SyncAction("delete_remote", rel, 0, "Deleted on Mac"))

    return actions


def conflict_name(rel_path: str) -> str:
    p = Path(rel_path)
    ts = time.strftime("%Y%m%d-%H%M%S")
    new_name = f"{p.stem}.conflict-{ts}{p.suffix}"
    return (p.parent / new_name).as_posix() if str(p.parent) != "." else new_name


def run_sync(
    cfg: Dict[str, Any],
    db: SyncDatabase,
    dry_run: bool = False,
    on_progress: Optional[Callable[[str], None]] = None,
) -> SyncSummary:
    summary = SyncSummary()
    host = cfg["host"]
    port = int(cfg["port"])
    token = cfg["token"]
    client = PhoneClient(host, port, token)

    if not client.health():
        discovered = discover_phone_ip(cfg)
        if discovered:
            cfg["host"] = discovered
            save_config(cfg)
            client = PhoneClient(discovered, port, token)
        else:
            summary.errors.append("Phone AirBridge service unreachable on Wi-Fi")
            return summary

    skip_nomedia = bool(cfg.get("skip_nomedia", True))
    sync_root = Path(cfg["sync_root"])
    sync_root.mkdir(parents=True, exist_ok=True)

    for folder in cfg.get("folders", []):
        if not folder.get("enabled", True):
            continue
        pid = folder["id"]
        mode = folder.get("mode", "two_way")
        local_dir = sync_root / folder["local"]
        local_dir.mkdir(parents=True, exist_ok=True)
        remote_root = folder["remote"].strip("/")

        try:
            manifest_resp = client.manifest(remote_root, respect_nomedia=skip_nomedia)
            if not manifest_resp.get("exists", False) and mode == "two_way":
                client.mkdir(remote_root)
                manifest_resp = {"exists": True, "entries": []}
        except Exception as exc:
            summary.errors.append(f"[{pid}] manifest error: {exc}")
            continue

        remote_map: Dict[str, FileMeta] = {}
        for entry in manifest_resp.get("entries", []):
            if entry.get("isDir"):
                continue
            rel = entry["path"]
            if is_ignored_name(Path(rel).name):
                continue
            remote_map[rel] = FileMeta(rel_path=rel, size=int(entry["size"]), mtime_ms=int(entry["mtimeMs"]))

        local_map = scan_local_folder(local_dir, skip_nomedia=skip_nomedia)
        baseline = db.get_baseline(pid)
        actions = compute_sync_plan(mode, local_map, remote_map, baseline)

        for rel in list(baseline.keys()):
            if rel not in local_map and rel not in remote_map and not dry_run:
                db.remove_state(pid, rel)

        for rel, l_meta in local_map.items():
            r_meta = remote_map.get(rel)
            if r_meta and rel not in baseline and metas_match(l_meta, r_meta) and not dry_run:
                db.upsert_state(pid, rel, l_meta.size, l_meta.mtime_ms, r_meta.size, r_meta.mtime_ms)

        sum_lock = threading.Lock()

        def execute_action(act: SyncAction) -> None:
            local_file = local_dir / act.rel_path
            remote_file = f"{remote_root}/{act.rel_path}" if remote_root else act.rel_path
            try:
                if on_progress:
                    on_progress(f"{act.op}: {folder['local']}/{act.rel_path}")
                if act.op == "download":
                    n = client.download_file(remote_file, local_file, remote_map[act.rel_path].mtime_ms)
                    st = local_file.stat()
                    r = remote_map[act.rel_path]
                    db.upsert_state(pid, act.rel_path, st.st_size, int(st.st_mtime * 1000), r.size, r.mtime_ms)
                    db.log_transfer(pid, "download", act.rel_path, n)
                    with sum_lock:
                        summary.downloaded += 1
                        summary.bytes_transferred += n
                elif act.op == "upload":
                    if hasattr(client, "upload_file_with_meta"):
                        n, remote_mtime = client.upload_file_with_meta(local_file, remote_file)
                    else:
                        n, remote_mtime = client.upload_file(local_file, remote_file), None
                    st = local_file.stat()
                    lm = int(st.st_mtime * 1000)
                    db.upsert_state(pid, act.rel_path, st.st_size, lm, st.st_size, remote_mtime or lm)
                    db.log_transfer(pid, "upload", act.rel_path, n)
                    with sum_lock:
                        summary.uploaded += 1
                        summary.bytes_transferred += n
                elif act.op == "conflict_download":
                    c_rel = conflict_name(act.rel_path)
                    c_local = local_dir / c_rel
                    shutil.copy2(local_file, c_local)
                    client.upload_file(c_local, f"{remote_root}/{c_rel}")
                    n = client.download_file(remote_file, local_file, remote_map[act.rel_path].mtime_ms)
                    st = local_file.stat()
                    r = remote_map[act.rel_path]
                    db.upsert_state(pid, act.rel_path, st.st_size, int(st.st_mtime * 1000), r.size, r.mtime_ms)
                    db.log_transfer(pid, "conflict_download", act.rel_path, n)
                    with sum_lock:
                        summary.downloaded += 1
                        summary.conflicts += 1
                        summary.bytes_transferred += n
                elif act.op == "conflict_upload":
                    c_rel = conflict_name(act.rel_path)
                    c_local = local_dir / c_rel
                    client.download_file(remote_file, c_local, remote_map[act.rel_path].mtime_ms)
                    client.upload_file(c_local, f"{remote_root}/{c_rel}")
                    if hasattr(client, "upload_file_with_meta"):
                        n, remote_mtime = client.upload_file_with_meta(local_file, remote_file)
                    else:
                        n, remote_mtime = client.upload_file(local_file, remote_file), None
                    st = local_file.stat()
                    lm = int(st.st_mtime * 1000)
                    db.upsert_state(pid, act.rel_path, st.st_size, lm, st.st_size, remote_mtime or lm)
                    db.log_transfer(pid, "conflict_upload", act.rel_path, n)
                    with sum_lock:
                        summary.uploaded += 1
                        summary.conflicts += 1
                        summary.bytes_transferred += n
                elif act.op == "delete_local":
                    if local_file.exists():
                        local_file.unlink()
                    db.remove_state(pid, act.rel_path)
                    db.log_transfer(pid, "delete_local", act.rel_path, 0)
                    with sum_lock:
                        summary.deleted_local += 1
                elif act.op == "delete_remote":
                    client.delete_file(remote_file)
                    db.remove_state(pid, act.rel_path)
                    db.log_transfer(pid, "delete_remote", act.rel_path, 0)
                    with sum_lock:
                        summary.deleted_remote += 1
            except Exception as exc:
                with sum_lock:
                    summary.errors.append(f"[{pid}/{act.rel_path}] {act.op}: {exc}")

        for act in actions:
            summary.actions.append(act)
        if not dry_run and actions:
            with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
                list(pool.map(execute_action, actions))

    return summary
