"""Atomic SQLite repositories for devices, sessions, events, approvals, and client messages."""

from __future__ import annotations

import json
import sqlite3
import uuid
from dataclasses import dataclass
from typing import Any

from agy_bridge.schemas.common import normalize_utc_iso, utc_now_iso
from agy_bridge.schemas.ws_events import WsEnvelope
from agy_bridge.storage.db import Database


@dataclass(slots=True)
class DeviceRecord:
    id: str
    name: str
    platform: str
    token_hash: str
    created_at: str
    revoked_at: str | None


@dataclass(slots=True)
class SessionRecord:
    id: str
    workspace_id: str
    title: str
    model: str
    sdk_conversation_id: str
    run_state: str
    last_seq: int
    pending_approvals: int
    created_at: str
    updated_at: str
    is_external: bool = False
    external_bound: bool = False
    needs_hydration: bool = False
    source: str = "agy"
    read_only: bool = False
    archived: bool = False
    desktop_synced_step_idx: int = -1


def _row_to_session(row: Any) -> SessionRecord:
    data = dict(row)
    raw_source = str(data.get("source") or "agy")
    if raw_source not in {"bridge", "agy", "desktop"}:
        raw_source = "agy"
    return SessionRecord(
        id=data["id"],
        workspace_id=data["workspace_id"],
        title=data["title"],
        model=data["model"],
        sdk_conversation_id=data["sdk_conversation_id"],
        run_state=data["run_state"],
        last_seq=int(data["last_seq"]),
        pending_approvals=int(data["pending_approvals"]),
        created_at=data["created_at"],
        updated_at=data["updated_at"],
        is_external=bool(data.get("is_external", 0)),
        external_bound=bool(data.get("external_bound", 0)),
        needs_hydration=bool(data.get("needs_hydration", 0)),
        source=raw_source,
        read_only=bool(data.get("read_only", 0)),
        archived=bool(data.get("archived", 0)),
        desktop_synced_step_idx=int(data.get("desktop_synced_step_idx", -1)),
    )


@dataclass(slots=True)
class ApprovalRecord:
    id: str
    session_id: str
    run_id: str | None
    call_id: str
    tool: str
    summary: str
    args_preview: str
    risk: str
    status: str
    decision: str | None
    resolved_by: str | None
    expires_at: str
    created_at: str
    resolved_at: str | None


class DeviceRepository:
    def __init__(self, db: Database) -> None:
        self._db = db

    async def create(
        self,
        *,
        device_id: str,
        name: str,
        platform: str,
        token_hash: str,
    ) -> DeviceRecord:
        now = utc_now_iso()
        async with self._db.write_lock:
            await self._db.conn.execute(
                """
                INSERT INTO devices (id, name, platform, token_hash, created_at, revoked_at)
                VALUES (?, ?, ?, ?, ?, NULL)
                """,
                (device_id, name, platform, token_hash, now),
            )
            await self._db.conn.commit()
        return DeviceRecord(
            id=device_id,
            name=name,
            platform=platform,
            token_hash=token_hash,
            created_at=now,
            revoked_at=None,
        )

    async def get_active_by_token_hash(self, token_hash: str) -> DeviceRecord | None:
        cur = await self._db.conn.execute(
            """
            SELECT id, name, platform, token_hash, created_at, revoked_at
            FROM devices
            WHERE token_hash = ? AND revoked_at IS NULL
            """,
            (token_hash,),
        )
        row = await cur.fetchone()
        if row is None:
            return None
        return DeviceRecord(**dict(row))

    async def revoke(self, device_id: str) -> bool:
        now = utc_now_iso()
        async with self._db.write_lock:
            cur = await self._db.conn.execute(
                """
                UPDATE devices
                SET revoked_at = ?
                WHERE id = ? AND revoked_at IS NULL
                """,
                (now, device_id),
            )
            await self._db.conn.commit()
            return cur.rowcount == 1

    async def list_all(self) -> list[DeviceRecord]:
        cur = await self._db.conn.execute(
            "SELECT id, name, platform, token_hash, created_at, revoked_at FROM devices ORDER BY created_at DESC"
        )
        rows = await cur.fetchall()
        return [DeviceRecord(**dict(r)) for r in rows]


class SessionRepository:
    def __init__(self, db: Database) -> None:
        self._db = db

    async def create(
        self,
        *,
        workspace_id: str,
        title: str,
        model: str,
        session_id: str | None = None,
        sdk_conversation_id: str | None = None,
        source: str = "bridge",
        read_only: bool = False,
        archived: bool = False,
    ) -> SessionRecord:
        sid = session_id or f"ses_{uuid.uuid4().hex[:16]}"
        conv_id = sdk_conversation_id or uuid.uuid4().hex  # 32-char hex per v1.1 Section 7.3
        now = utc_now_iso()
        async with self._db.write_lock:
            await self._db.conn.execute(
                """
                INSERT INTO sessions (
                    id, workspace_id, title, model, sdk_conversation_id,
                    run_state, last_seq, source, read_only, archived, created_at, updated_at
                )
                VALUES (?, ?, ?, ?, ?, 'idle', 0, ?, ?, ?, ?, ?)
                """,
                (
                    sid,
                    workspace_id,
                    title,
                    model,
                    conv_id,
                    source,
                    1 if read_only else 0,
                    1 if archived else 0,
                    now,
                    now,
                ),
            )
            await self._db.conn.commit()
        return SessionRecord(
            id=sid,
            workspace_id=workspace_id,
            title=title,
            model=model,
            sdk_conversation_id=conv_id,
            run_state="idle",
            last_seq=0,
            pending_approvals=0,
            created_at=now,
            updated_at=now,
            source=source,
            read_only=read_only,
            archived=archived,
        )

    async def get(self, session_id: str) -> SessionRecord | None:
        cur = await self._db.conn.execute(
            """
            SELECT
                s.id, s.workspace_id, s.title, s.model, s.sdk_conversation_id,
                s.run_state, s.last_seq, s.is_external, s.external_bound, s.needs_hydration,
                s.source, s.read_only, s.archived, s.desktop_synced_step_idx, s.created_at, s.updated_at,
                (SELECT COUNT(*) FROM approvals a WHERE a.session_id = s.id AND a.status = 'pending')
                    AS pending_approvals
            FROM sessions s
            WHERE s.id = ?
            """,
            (session_id,),
        )
        row = await cur.fetchone()
        if row is None:
            return None
        return _row_to_session(row)

    async def get_by_sdk_conversation_id(self, sdk_conversation_id: str) -> SessionRecord | None:
        cur = await self._db.conn.execute(
            """
            SELECT
                s.id, s.workspace_id, s.title, s.model, s.sdk_conversation_id,
                s.run_state, s.last_seq, s.is_external, s.external_bound, s.needs_hydration,
                s.source, s.read_only, s.archived, s.desktop_synced_step_idx, s.created_at, s.updated_at,
                (SELECT COUNT(*) FROM approvals a WHERE a.session_id = s.id AND a.status = 'pending')
                    AS pending_approvals
            FROM sessions s
            WHERE s.sdk_conversation_id = ?
            LIMIT 1
            """,
            (sdk_conversation_id,),
        )
        row = await cur.fetchone()
        if row is None:
            return None
        return _row_to_session(row)

    async def update_sdk_conversation_id(
        self,
        session_id: str,
        sdk_conversation_id: str,
        *,
        external_bound: bool = True,
    ) -> SessionRecord | None:
        async with self._db.write_lock:
            await self._db.conn.execute(
                """
                UPDATE sessions
                SET sdk_conversation_id = ?, external_bound = ?
                WHERE id = ?
                """,
                (sdk_conversation_id, 1 if external_bound else 0, session_id),
            )
            await self._db.conn.commit()
        return await self.get(session_id)

    async def mark_hydrated(
        self,
        session_id: str,
        *,
        desktop_synced_step_idx: int | None = None,
    ) -> None:
        async with self._db.write_lock:
            if desktop_synced_step_idx is not None:
                await self._db.conn.execute(
                    """
                    UPDATE sessions
                    SET needs_hydration = 0, desktop_synced_step_idx = ?
                    WHERE id = ?
                    """,
                    (desktop_synced_step_idx, session_id),
                )
            else:
                await self._db.conn.execute(
                    """
                    UPDATE sessions
                    SET needs_hydration = 0
                    WHERE id = ?
                    """,
                    (session_id,),
                )
            await self._db.conn.commit()

    async def update_desktop_synced_step_idx(
        self,
        session_id: str,
        step_idx: int,
    ) -> None:
        async with self._db.write_lock:
            await self._db.conn.execute(
                """
                UPDATE sessions
                SET desktop_synced_step_idx = ?
                WHERE id = ? AND desktop_synced_step_idx < ?
                """,
                (step_idx, session_id, step_idx),
            )
            await self._db.conn.commit()

    async def upsert_external_session(
        self,
        *,
        workspace_id: str,
        sdk_conversation_id: str,
        title: str,
        model: str,
        updated_at: str | None = None,
        created_at: str | None = None,
        source: str = "agy",
        read_only: bool = False,
        archived: bool = False,
    ) -> SessionRecord:
        """Insert or update a session discovered from an external runtime (e.g. `agy` or Desktop).

        Never duplicates an existing session with the same `sdk_conversation_id`,
        never clobbers `run_state`, never downgrades a writable session to read-only desktop,
        and never re-flags an already-hydrated session.
        """
        norm_updated = normalize_utc_iso(updated_at)
        norm_created = normalize_utc_iso(created_at) if created_at else norm_updated
        clean_title = title.strip()

        async with self._db.write_lock:
            cur = await self._db.conn.execute(
                """
                SELECT
                    s.id, s.workspace_id, s.title, s.model, s.sdk_conversation_id,
                    s.run_state, s.last_seq, s.is_external, s.external_bound, s.needs_hydration,
                    s.source, s.read_only, s.archived, s.desktop_synced_step_idx, s.created_at, s.updated_at,
                    (SELECT COUNT(*) FROM approvals a WHERE a.session_id = s.id AND a.status = 'pending')
                        AS pending_approvals
                FROM sessions s
                WHERE s.sdk_conversation_id = ?
                LIMIT 1
                """,
                (sdk_conversation_id,),
            )
            row = await cur.fetchone()
            if row is not None:
                existing = _row_to_session(row)
                # Never overwrite a writable bridge/agy session with a desktop mirror
                if source == "desktop" and existing.source != "desktop":
                    return existing
                new_title = existing.title
                if clean_title and (
                    existing.is_external or existing.title.startswith("Session in ")
                ):
                    new_title = clean_title
                new_updated = (
                    norm_updated if norm_updated > existing.updated_at else existing.updated_at
                )
                new_archived = archived if source == "desktop" else existing.archived
                new_read_only = read_only if source == "desktop" else existing.read_only
                new_model = model if (source == "desktop" and model) else existing.model
                if (
                    new_title != existing.title
                    or new_updated != existing.updated_at
                    or new_archived != existing.archived
                    or new_read_only != existing.read_only
                    or new_model != existing.model
                    or not existing.external_bound
                ):
                    await self._db.conn.execute(
                        """
                        UPDATE sessions
                        SET title = ?, updated_at = ?, archived = ?, read_only = ?, model = ?, external_bound = 1
                        WHERE id = ?
                        """,
                        (
                            new_title,
                            new_updated,
                            1 if new_archived else 0,
                            1 if new_read_only else 0,
                            new_model,
                            existing.id,
                        ),
                    )
                    await self._db.conn.commit()
                    existing.title = new_title
                    existing.updated_at = new_updated
                    existing.archived = new_archived
                    existing.read_only = new_read_only
                    existing.model = new_model
                    existing.external_bound = True
                return existing

            sid = f"ses_{uuid.uuid4().hex[:16]}"
            final_title = clean_title or "Untitled Session"
            await self._db.conn.execute(
                """
                INSERT INTO sessions (
                    id, workspace_id, title, model, sdk_conversation_id,
                    run_state, last_seq, is_external, external_bound, needs_hydration,
                    source, read_only, archived, created_at, updated_at
                )
                VALUES (?, ?, ?, ?, ?, 'idle', 0, 1, 1, 1, ?, ?, ?, ?, ?)
                """,
                (
                    sid,
                    workspace_id,
                    final_title,
                    model,
                    sdk_conversation_id,
                    source,
                    1 if read_only else 0,
                    1 if archived else 0,
                    norm_created,
                    norm_updated,
                ),
            )
            await self._db.conn.commit()

        return SessionRecord(
            id=sid,
            workspace_id=workspace_id,
            title=final_title,
            model=model,
            sdk_conversation_id=sdk_conversation_id,
            run_state="idle",
            last_seq=0,
            pending_approvals=0,
            created_at=norm_created,
            updated_at=norm_updated,
            is_external=True,
            external_bound=True,
            needs_hydration=True,
            source=source,
            read_only=read_only,
            archived=archived,
        )

    async def list_sessions(
        self,
        *,
        workspace_id: str | None = None,
        limit: int = 20,
        include_archived: bool = False,
    ) -> list[SessionRecord]:
        clauses: list[str] = []
        params: list[Any] = []
        if workspace_id:
            clauses.append("s.workspace_id = ?")
            params.append(workspace_id)
        if not include_archived:
            clauses.append("s.archived = 0")
        where_sql = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        params.append(limit)
        cur = await self._db.conn.execute(
            f"""
            SELECT
                s.id, s.workspace_id, s.title, s.model, s.sdk_conversation_id,
                s.run_state, s.last_seq, s.is_external, s.external_bound, s.needs_hydration,
                s.source, s.read_only, s.archived, s.desktop_synced_step_idx, s.created_at, s.updated_at,
                (SELECT COUNT(*) FROM approvals a WHERE a.session_id = s.id AND a.status = 'pending')
                    AS pending_approvals
            FROM sessions s
            {where_sql}
            ORDER BY s.updated_at DESC
            LIMIT ?
            """,
            tuple(params),
        )
        rows = await cur.fetchall()
        return [_row_to_session(r) for r in rows]

    async def list_all_for_stats(
        self,
        *,
        workspace_id: str | None = None,
        include_archived: bool = False,
    ) -> list[SessionRecord]:
        clauses: list[str] = []
        params: list[Any] = []
        if workspace_id:
            clauses.append("s.workspace_id = ?")
            params.append(workspace_id)
        if not include_archived:
            clauses.append("s.archived = 0")
        where_sql = f"WHERE {' AND '.join(clauses)}" if clauses else ""
        cur = await self._db.conn.execute(
            f"""
            SELECT
                s.id, s.workspace_id, s.title, s.model, s.sdk_conversation_id,
                s.run_state, s.last_seq, s.is_external, s.external_bound, s.needs_hydration,
                s.source, s.read_only, s.archived, s.desktop_synced_step_idx, s.created_at, s.updated_at,
                (SELECT COUNT(*) FROM approvals a WHERE a.session_id = s.id AND a.status = 'pending')
                    AS pending_approvals
            FROM sessions s
            {where_sql}
            ORDER BY s.updated_at DESC
            """,
            tuple(params),
        )
        rows = await cur.fetchall()
        return [_row_to_session(r) for r in rows]

    async def update_run_state(self, session_id: str, run_state: str) -> SessionRecord | None:
        now = utc_now_iso()
        async with self._db.write_lock:
            await self._db.conn.execute(
                """
                UPDATE sessions
                SET run_state = ?, updated_at = ?
                WHERE id = ?
                """,
                (run_state, now, session_id),
            )
            await self._db.conn.commit()
        return await self.get(session_id)

    async def delete(self, session_id: str) -> bool:
        async with self._db.write_lock:
            cur = await self._db.conn.execute(
                "DELETE FROM sessions WHERE id = ?",
                (session_id,),
            )
            await self._db.conn.commit()
            return cur.rowcount == 1

    async def has_client_message(
        self,
        session_id: str,
        client_msg_id: str,
    ) -> bool:
        """Check whether (session_id, client_msg_id) was already accepted."""
        cur = await self._db.conn.execute(
            """
            SELECT 1 FROM client_messages
            WHERE session_id = ? AND client_msg_id = ?
            """,
            (session_id, client_msg_id),
        )
        return (await cur.fetchone()) is not None

    async def register_client_message(
        self,
        session_id: str,
        client_msg_id: str,
    ) -> bool:
        """Atomically record (session_id, client_msg_id). Returns True if new, False if duplicate."""
        now = utc_now_iso()
        async with self._db.write_lock:
            try:
                await self._db.conn.execute(
                    """
                    INSERT INTO client_messages (session_id, client_msg_id, event_seq, created_at)
                    VALUES (?, ?, NULL, ?)
                    """,
                    (session_id, client_msg_id, now),
                )
                await self._db.conn.commit()
                return True
            except sqlite3.IntegrityError:
                return False

    async def link_client_message_seq(
        self,
        session_id: str,
        client_msg_id: str,
        event_seq: int,
    ) -> None:
        async with self._db.write_lock:
            await self._db.conn.execute(
                """
                UPDATE client_messages
                SET event_seq = ?
                WHERE session_id = ? AND client_msg_id = ?
                """,
                (event_seq, session_id, client_msg_id),
            )
            await self._db.conn.commit()

    async def recover_stale_state(self) -> None:
        """On Bridge restart, expire stale pending approvals and reset stuck run states."""
        now = utc_now_iso()
        async with self._db.write_lock:
            await self._db.conn.execute(
                """
                UPDATE approvals
                SET status = 'expired', decision = 'expired', resolved_by = 'system', resolved_at = ?
                WHERE status = 'pending'
                """,
                (now,),
            )
            await self._db.conn.execute(
                """
                UPDATE sessions
                SET run_state = 'idle', updated_at = ?
                WHERE run_state != 'idle'
                """,
                (now,),
            )
            await self._db.conn.commit()


class EventRepository:
    def __init__(self, db: Database) -> None:
        self._db = db

    async def append(
        self,
        *,
        session_id: str,
        event_type: str,
        payload: dict[str, Any],
        run_id: str | None = None,
        timestamp: str | None = None,
    ) -> WsEnvelope:
        ts = timestamp or utc_now_iso()
        payload_json = json.dumps(payload, ensure_ascii=False)
        async with self._db.write_lock:
            cur = await self._db.conn.execute(
                "SELECT last_seq FROM sessions WHERE id = ?",
                (session_id,),
            )
            row = await cur.fetchone()
            if row is None:
                raise KeyError(f"Session not found: {session_id}")
            next_seq = int(row["last_seq"]) + 1
            await self._db.conn.execute(
                """
                INSERT INTO events (session_id, seq, run_id, type, payload_json, timestamp)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                (session_id, next_seq, run_id, event_type, payload_json, ts),
            )
            await self._db.conn.execute(
                """
                UPDATE sessions
                SET last_seq = ?, updated_at = ?
                WHERE id = ?
                """,
                (next_seq, ts, session_id),
            )
            await self._db.conn.commit()

        return WsEnvelope(
            seq=next_seq,
            session_id=session_id,
            run_id=run_id,
            timestamp=ts,
            type=event_type,
            payload=payload,
        )

    async def append_batch(
        self,
        *,
        session_id: str,
        items: list[tuple[str, dict[str, Any], str | None]]
        | list[tuple[str, dict[str, Any], str | None, str | None]],
        timestamp: str | None = None,
        preserve_updated_at: bool = True,
        mark_hydrated: bool = True,
        require_empty: bool = False,
        desktop_synced_step_idx: int | None = None,
    ) -> list[WsEnvelope]:
        """Atomically persist multiple ordered events in a single SQLite transaction."""
        ts = timestamp or utc_now_iso()
        envelopes: list[WsEnvelope] = []
        async with self._db.write_lock:
            cur = await self._db.conn.execute(
                "SELECT last_seq, updated_at FROM sessions WHERE id = ?",
                (session_id,),
            )
            row = await cur.fetchone()
            if row is None:
                raise KeyError(f"Session not found: {session_id}")
            current_seq = int(row["last_seq"])
            if require_empty and current_seq > 0:
                if mark_hydrated:
                    await self._db.conn.execute(
                        "UPDATE sessions SET needs_hydration = 0 WHERE id = ?",
                        (session_id,),
                    )
                    await self._db.conn.commit()
                return []

            next_seq = current_seq
            for entry in items:
                if len(entry) == 4:
                    event_type, payload, run_id, item_ts = entry  # type: ignore[misc]
                    ev_ts = item_ts or ts
                else:
                    event_type, payload, run_id = entry  # type: ignore[misc]
                    ev_ts = ts
                next_seq += 1
                payload_json = json.dumps(payload, ensure_ascii=False)
                await self._db.conn.execute(
                    """
                    INSERT INTO events (session_id, seq, run_id, type, payload_json, timestamp)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    (session_id, next_seq, run_id, event_type, payload_json, ev_ts),
                )
                envelopes.append(
                    WsEnvelope(
                        seq=next_seq,
                        session_id=session_id,
                        run_id=run_id,
                        timestamp=ev_ts,
                        type=event_type,
                        payload=payload,
                    )
                )

            new_updated_at = str(row["updated_at"]) if preserve_updated_at else ts
            set_clauses = ["last_seq = ?", "updated_at = ?"]
            params: list[Any] = [next_seq, new_updated_at]
            if mark_hydrated:
                set_clauses.append("needs_hydration = 0")
            if desktop_synced_step_idx is not None:
                set_clauses.append("desktop_synced_step_idx = MAX(desktop_synced_step_idx, ?)")
                params.append(desktop_synced_step_idx)
            params.append(session_id)
            await self._db.conn.execute(
                f"UPDATE sessions SET {', '.join(set_clauses)} WHERE id = ?",
                tuple(params),
            )
            await self._db.conn.commit()

        return envelopes

    async def list_after(
        self,
        session_id: str,
        *,
        after_seq: int = 0,
        limit: int = 200,
    ) -> tuple[list[WsEnvelope], bool, int]:
        """Return (events, has_more, latest_seq)."""
        cur_meta = await self._db.conn.execute(
            "SELECT last_seq FROM sessions WHERE id = ?",
            (session_id,),
        )
        meta_row = await cur_meta.fetchone()
        latest_seq = int(meta_row["last_seq"]) if meta_row is not None else 0

        cur = await self._db.conn.execute(
            """
            SELECT seq, session_id, run_id, type, payload_json, timestamp
            FROM events
            WHERE session_id = ? AND seq > ?
            ORDER BY seq ASC
            LIMIT ?
            """,
            (session_id, after_seq, limit + 1),
        )
        rows = await cur.fetchall()
        has_more = len(rows) > limit
        selected = rows[:limit]

        events = [
            WsEnvelope(
                seq=int(r["seq"]),
                session_id=r["session_id"],
                run_id=r["run_id"],
                timestamp=r["timestamp"],
                type=r["type"],
                payload=json.loads(r["payload_json"]),
            )
            for r in selected
        ]
        return events, has_more, latest_seq

    async def list_activity_for_stats(
        self,
        *,
        workspace_id: str | None = None,
        include_archived: bool = False,
        since_iso: str | None = None,
        exclude_sources: tuple[str, ...] = ("desktop",),
    ) -> list[dict[str, Any]]:
        """Return lightweight event rows for Bridge/agy activity stats & heatmap aggregation."""
        clauses: list[str] = ["e.type IN ('run_started', 'user_message', 'block_finished')"]
        params: list[Any] = []
        if workspace_id:
            clauses.append("s.workspace_id = ?")
            params.append(workspace_id)
        if not include_archived:
            clauses.append("s.archived = 0")
        if since_iso:
            clauses.append("e.timestamp >= ?")
            params.append(since_iso)
        if exclude_sources:
            placeholders = ",".join("?" for _ in exclude_sources)
            clauses.append(f"s.source NOT IN ({placeholders})")
            params.extend(exclude_sources)
        where_sql = " AND ".join(clauses)
        cur = await self._db.conn.execute(
            f"""
            SELECT e.session_id, s.sdk_conversation_id, e.type, e.payload_json, e.timestamp
            FROM events e
            JOIN sessions s ON s.id = e.session_id
            WHERE {where_sql}
            """,
            tuple(params),
        )
        rows = await cur.fetchall()
        return [dict(r) for r in rows]


class ApprovalRepository:
    def __init__(self, db: Database) -> None:
        self._db = db

    async def create(
        self,
        *,
        approval_id: str,
        session_id: str,
        run_id: str | None,
        call_id: str,
        tool: str,
        summary: str,
        args_preview: str,
        risk: str,
        expires_at: str,
    ) -> ApprovalRecord:
        now = utc_now_iso()
        async with self._db.write_lock:
            await self._db.conn.execute(
                """
                INSERT INTO approvals (
                    id, session_id, run_id, call_id, tool, summary,
                    args_preview, risk, status, decision, resolved_by,
                    expires_at, created_at, resolved_at
                )
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'pending', NULL, NULL, ?, ?, NULL)
                """,
                (
                    approval_id,
                    session_id,
                    run_id,
                    call_id,
                    tool,
                    summary,
                    args_preview,
                    risk,
                    expires_at,
                    now,
                ),
            )
            await self._db.conn.commit()
        return ApprovalRecord(
            id=approval_id,
            session_id=session_id,
            run_id=run_id,
            call_id=call_id,
            tool=tool,
            summary=summary,
            args_preview=args_preview,
            risk=risk,
            status="pending",
            decision=None,
            resolved_by=None,
            expires_at=expires_at,
            created_at=now,
            resolved_at=None,
        )

    async def get(self, approval_id: str) -> ApprovalRecord | None:
        cur = await self._db.conn.execute(
            """
            SELECT
                id, session_id, run_id, call_id, tool, summary,
                args_preview, risk, status, decision, resolved_by,
                expires_at, created_at, resolved_at
            FROM approvals
            WHERE id = ?
            """,
            (approval_id,),
        )
        row = await cur.fetchone()
        if row is None:
            return None
        return ApprovalRecord(**dict(row))

    async def resolve_atomic(
        self,
        *,
        approval_id: str,
        status: str,
        decision: str,
        resolved_by: str,
        resolved_at: str | None = None,
    ) -> tuple[bool, ApprovalRecord | None]:
        """Atomically transition an approval from 'pending' -> target status.

        Uses `WHERE id = ? AND status = 'pending'` per protocol v1.1 Section 6.4.
        Returns `(changed, current_record)`.
        """
        ts = resolved_at or utc_now_iso()
        async with self._db.write_lock:
            cur = await self._db.conn.execute(
                """
                UPDATE approvals
                SET status = ?, decision = ?, resolved_by = ?, resolved_at = ?
                WHERE id = ? AND status = 'pending'
                """,
                (status, decision, resolved_by, ts, approval_id),
            )
            await self._db.conn.commit()
            changed = cur.rowcount == 1
        current = await self.get(approval_id)
        return changed, current

    async def list_pending_for_session(self, session_id: str) -> list[ApprovalRecord]:
        cur = await self._db.conn.execute(
            """
            SELECT
                id, session_id, run_id, call_id, tool, summary,
                args_preview, risk, status, decision, resolved_by,
                expires_at, created_at, resolved_at
            FROM approvals
            WHERE session_id = ? AND status = 'pending'
            ORDER BY created_at ASC
            """,
            (session_id,),
        )
        rows = await cur.fetchall()
        return [ApprovalRecord(**dict(r)) for r in rows]

    async def count_pending(self) -> int:
        cur = await self._db.conn.execute(
            "SELECT COUNT(*) AS cnt FROM approvals WHERE status = 'pending'"
        )
        row = await cur.fetchone()
        return int(row["cnt"]) if row is not None else 0
