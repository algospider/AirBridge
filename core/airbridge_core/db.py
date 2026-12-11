"""SQLite persistence for 3-way sync baselines and recent transfer history."""

from __future__ import annotations

import sqlite3
import threading
import time
from pathlib import Path
from typing import Any, Dict, List, Tuple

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
