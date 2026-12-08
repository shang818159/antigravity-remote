"""SQLite connection management and schema migrations using aiosqlite."""

from __future__ import annotations

import asyncio
from pathlib import Path

import aiosqlite


SCHEMA_SQL = """
CREATE TABLE IF NOT EXISTS devices (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    platform TEXT NOT NULL,
    token_hash TEXT NOT NULL UNIQUE,
    created_at TEXT NOT NULL,
    revoked_at TEXT
);

CREATE TABLE IF NOT EXISTS sessions (
    id TEXT PRIMARY KEY,
    workspace_id TEXT NOT NULL,
    title TEXT NOT NULL,
    model TEXT NOT NULL,
    sdk_conversation_id TEXT NOT NULL,
    run_state TEXT NOT NULL DEFAULT 'idle',
    last_seq INTEGER NOT NULL DEFAULT 0,
    is_external INTEGER NOT NULL DEFAULT 0,
    external_bound INTEGER NOT NULL DEFAULT 0,
    needs_hydration INTEGER NOT NULL DEFAULT 0,
    source TEXT NOT NULL DEFAULT 'agy',
    read_only INTEGER NOT NULL DEFAULT 0,
    archived INTEGER NOT NULL DEFAULT 0,
    desktop_synced_step_idx INTEGER NOT NULL DEFAULT -1,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_sessions_workspace_updated
    ON sessions(workspace_id, updated_at DESC);

CREATE INDEX IF NOT EXISTS idx_sessions_sdk_conversation_id
    ON sessions(sdk_conversation_id);

CREATE TABLE IF NOT EXISTS events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    session_id TEXT NOT NULL,
    seq INTEGER NOT NULL,
    run_id TEXT,
    type TEXT NOT NULL,
    payload_json TEXT NOT NULL,
    timestamp TEXT NOT NULL,
    UNIQUE(session_id, seq),
    FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_events_session_seq
    ON events(session_id, seq);

CREATE TABLE IF NOT EXISTS approvals (
    id TEXT PRIMARY KEY,
    session_id TEXT NOT NULL,
    run_id TEXT,
    call_id TEXT NOT NULL,
    tool TEXT NOT NULL,
    summary TEXT NOT NULL,
    args_preview TEXT NOT NULL,
    risk TEXT NOT NULL DEFAULT 'high',
    status TEXT NOT NULL DEFAULT 'pending',
    decision TEXT,
    resolved_by TEXT,
    expires_at TEXT NOT NULL,
    created_at TEXT NOT NULL,
    resolved_at TEXT,
    FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_approvals_session_status
    ON approvals(session_id, status);

CREATE TABLE IF NOT EXISTS client_messages (
    session_id TEXT NOT NULL,
    client_msg_id TEXT NOT NULL,
    event_seq INTEGER,
    created_at TEXT NOT NULL,
    PRIMARY KEY(session_id, client_msg_id),
    FOREIGN KEY(session_id) REFERENCES sessions(id) ON DELETE CASCADE
);
"""


class Database:
    """Async SQLite wrapper with WAL mode, foreign keys, and write serialization."""

    def __init__(self, db_path: Path | str) -> None:
        self.db_path = Path(db_path)
        self._conn: aiosqlite.Connection | None = None
        self._write_lock = asyncio.Lock()

    async def connect(self) -> None:
        if self._conn is not None:
            return
        if str(self.db_path) != ":memory:":
            self.db_path.parent.mkdir(parents=True, exist_ok=True)
        conn = await aiosqlite.connect(str(self.db_path))
        conn.row_factory = aiosqlite.Row
        await conn.execute("PRAGMA foreign_keys = ON;")
        await conn.execute("PRAGMA journal_mode = WAL;")
        await conn.execute("PRAGMA busy_timeout = 5000;")
        await conn.executescript(SCHEMA_SQL)
        await self._migrate_sessions_table(conn)
        await conn.commit()
        self._conn = conn

    async def _migrate_sessions_table(self, conn: aiosqlite.Connection) -> None:
        """Non-destructively add new columns to existing bridge.db databases."""
        cur = await conn.execute("PRAGMA table_info(sessions)")
        existing_cols = {str(row["name"]) for row in await cur.fetchall()}
        migrations = (
            ("is_external", "INTEGER NOT NULL DEFAULT 0"),
            ("external_bound", "INTEGER NOT NULL DEFAULT 0"),
            ("needs_hydration", "INTEGER NOT NULL DEFAULT 0"),
            ("source", "TEXT NOT NULL DEFAULT 'agy'"),
            ("read_only", "INTEGER NOT NULL DEFAULT 0"),
            ("archived", "INTEGER NOT NULL DEFAULT 0"),
            ("desktop_synced_step_idx", "INTEGER NOT NULL DEFAULT -1"),
        )
        for col_name, col_def in migrations:
            if col_name not in existing_cols:
                await conn.execute(f"ALTER TABLE sessions ADD COLUMN {col_name} {col_def}")
        await conn.execute(
            "CREATE INDEX IF NOT EXISTS idx_sessions_sdk_conversation_id ON sessions(sdk_conversation_id)"
        )

    async def close(self) -> None:
        if self._conn is not None:
            await self._conn.close()
            self._conn = None

    @property
    def conn(self) -> aiosqlite.Connection:
        if self._conn is None:
            raise RuntimeError("Database is not connected; call connect() first")
        return self._conn

    @property
    def write_lock(self) -> asyncio.Lock:
        return self._write_lock
