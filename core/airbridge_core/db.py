"""SQLite persistence for 3-way sync baselines and recent transfer history."""

from __future__ import annotations

import sqlite3
import threading
import time
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

from .config import DB_PATH


class SyncDatabase:
    def __init__(self, db_path: Path = DB_PATH):
        db_path.parent.mkdir(parents=True, exist_ok=True)
        self.conn = sqlite3.connect(str(db_path), check_same_thread=False)
        self.lock = threading.Lock()
        self._init_schema()

    def _init_schema(self) -> None:
        with self.lock:
            self.conn.execute(
                """
                CREATE TABLE IF NOT EXISTS sync_state (
                    profile_id TEXT NOT NULL,
                    rel_path TEXT NOT NULL,
                    local_size INTEGER NOT NULL,
                    local_mtime_ms INTEGER NOT NULL,
                    remote_size INTEGER NOT NULL,
                    remote_mtime_ms INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL,
                    PRIMARY KEY (profile_id, rel_path)
                )
                """
            )
            self.conn.execute(
                """
                CREATE TABLE IF NOT EXISTS transfer_history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    ts INTEGER NOT NULL,
                    profile_id TEXT NOT NULL,
                    op TEXT NOT NULL,
                    rel_path TEXT NOT NULL,
                    bytes INTEGER NOT NULL
                )
                """
            )
            self.conn.execute(
                """
                CREATE TABLE IF NOT EXISTS continuity_clipboard (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    ts_ms INTEGER NOT NULL,
                    origin TEXT NOT NULL,
                    kind TEXT NOT NULL,
                    hash TEXT NOT NULL UNIQUE,
                    mime TEXT NOT NULL,
                    text TEXT NOT NULL,
                    image_b64 TEXT NOT NULL
                )
                """
            )
            self.conn.execute(
                """
                CREATE TABLE IF NOT EXISTS continuity_events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    ts_ms INTEGER NOT NULL,
                    event_type TEXT NOT NULL,
                    summary TEXT NOT NULL
                )
                """
            )
            self.conn.execute(
                """
                CREATE TABLE IF NOT EXISTS continuity_notes (
                    id INTEGER PRIMARY KEY CHECK (id = 1),
                    origin TEXT NOT NULL,
                    text TEXT NOT NULL,
                    ts_ms INTEGER NOT NULL
                )
                """
            )
            self.conn.commit()

    def get_baseline(self, profile_id: str) -> Dict[str, Tuple[int, int, int, int]]:
        with self.lock:
            cur = self.conn.execute(
                "SELECT rel_path, local_size, local_mtime_ms, remote_size, remote_mtime_ms FROM sync_state WHERE profile_id = ?",
                (profile_id,),
            )
            return {row[0]: (row[1], row[2], row[3], row[4]) for row in cur.fetchall()}

    def upsert_state(self, profile_id: str, rel_path: str, l_size: int, l_mtime: int, r_size: int, r_mtime: int) -> None:
        with self.lock:
            self.conn.execute(
                """
                INSERT INTO sync_state (profile_id, rel_path, local_size, local_mtime_ms, remote_size, remote_mtime_ms, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(profile_id, rel_path) DO UPDATE SET
                    local_size=excluded.local_size,
                    local_mtime_ms=excluded.local_mtime_ms,
                    remote_size=excluded.remote_size,
                    remote_mtime_ms=excluded.remote_mtime_ms,
                    updated_at=excluded.updated_at
                """,
                (profile_id, rel_path, l_size, l_mtime, r_size, r_mtime, int(time.time())),
            )
            self.conn.commit()

    def remove_state(self, profile_id: str, rel_path: str) -> None:
        with self.lock:
            self.conn.execute(
                "DELETE FROM sync_state WHERE profile_id = ? AND rel_path = ?",
                (profile_id, rel_path),
            )
            self.conn.commit()

    def log_transfer(self, profile_id: str, op: str, rel_path: str, size: int) -> None:
        with self.lock:
            self.conn.execute(
                "INSERT INTO transfer_history (ts, profile_id, op, rel_path, bytes) VALUES (?, ?, ?, ?, ?)",
                (int(time.time()), profile_id, op, rel_path, size),
            )
            self.conn.commit()

    def recent_history(self, limit: int = 40) -> List[Dict[str, Any]]:
        with self.lock:
            cur = self.conn.execute(
                "SELECT ts, profile_id, op, rel_path, bytes FROM transfer_history ORDER BY id DESC LIMIT ?",
                (limit,),
            )
            return [
                {"ts": r[0], "profile_id": r[1], "op": r[2], "rel_path": r[3], "bytes": r[4]}
                for r in cur.fetchall()
            ]

    def save_clipboard_item(
        self,
        ts_ms: int,
        origin: str,
        kind: str,
        content_hash: str,
        mime: str,
        text: str = "",
        image_b64: str = "",
    ) -> None:
        with self.lock:
            self.conn.execute(
                """
                INSERT INTO continuity_clipboard (ts_ms, origin, kind, hash, mime, text, image_b64)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(hash) DO UPDATE SET
                    ts_ms=excluded.ts_ms,
                    origin=excluded.origin,
                    kind=excluded.kind,
                    mime=excluded.mime,
                    text=excluded.text,
                    image_b64=excluded.image_b64
                """,
                (ts_ms, origin, kind, content_hash, mime, text, image_b64),
            )
            # Keep history bounded to latest 50 rows so SQLite stays tiny
            self.conn.execute(
                """
                DELETE FROM continuity_clipboard
                WHERE id NOT IN (SELECT id FROM continuity_clipboard ORDER BY ts_ms DESC LIMIT 50)
                """
            )
            self.conn.commit()

    def recent_clipboard(self, limit: int = 20) -> List[Dict[str, Any]]:
        with self.lock:
            cur = self.conn.execute(
                """
                SELECT ts_ms, origin, kind, hash, mime, text, image_b64
                FROM continuity_clipboard
                ORDER BY ts_ms DESC
                LIMIT ?
                """,
                (limit,),
            )
            return [
                {
                    "tsMs": r[0],
                    "origin": r[1],
                    "kind": r[2],
                    "hash": r[3],
                    "mime": r[4],
                    "text": r[5],
                    "imageBase64": r[6],
                }
                for r in cur.fetchall()
            ]

    def record_continuity_event(self, event_type: str, summary: str, ts_ms: Optional[int] = None) -> None:
        now_ms = ts_ms or int(time.time() * 1000)
        with self.lock:
            self.conn.execute(
                "INSERT INTO continuity_events (ts_ms, event_type, summary) VALUES (?, ?, ?)",
                (now_ms, event_type, summary[:400]),
            )
            self.conn.execute(
                """
                DELETE FROM continuity_events
                WHERE id NOT IN (SELECT id FROM continuity_events ORDER BY id DESC LIMIT 100)
                """
            )
            self.conn.commit()

    def recent_continuity_events(self, limit: int = 30) -> List[Dict[str, Any]]:
        with self.lock:
            cur = self.conn.execute(
                "SELECT id, ts_ms, event_type, summary FROM continuity_events ORDER BY id DESC LIMIT ?",
                (limit,),
            )
            return [
                {"id": r[0], "tsMs": r[1], "type": r[2], "summary": r[3]}
                for r in cur.fetchall()
            ]

    def save_shared_note(self, origin: str, text: str, ts_ms: Optional[int] = None) -> Dict[str, Any]:
        now_ms = int(ts_ms or time.time() * 1000)
        with self.lock:
            self.conn.execute(
                """
                INSERT INTO continuity_notes (id, origin, text, ts_ms)
                VALUES (1, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    origin=excluded.origin,
                    text=excluded.text,
                    ts_ms=excluded.ts_ms
                """,
                (origin, text, now_ms),
            )
            self.conn.commit()
        return {"origin": origin, "text": text, "tsMs": now_ms}

    def get_shared_note(self) -> Dict[str, Any]:
        with self.lock:
            cur = self.conn.execute("SELECT origin, text, ts_ms FROM continuity_notes WHERE id = 1")
            row = cur.fetchone()
        if not row:
            return {"origin": "mac", "text": "", "tsMs": 0}
        return {"origin": row[0], "text": row[1], "tsMs": row[2]}
