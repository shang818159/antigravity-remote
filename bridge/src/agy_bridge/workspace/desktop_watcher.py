"""Real-time Desktop Antigravity 2.0 SQLite/WAL watcher and incremental v1.1 event emitter."""

from __future__ import annotations

import asyncio
import logging
import re
import time
import uuid
from collections.abc import Awaitable, Callable
from dataclasses import dataclass, field
from typing import Literal

from agy_bridge.agent.hooks import format_tool_args_preview
from agy_bridge.config import BridgeSettings
from agy_bridge.schemas.common import truncate_utf8, utc_now_iso
from agy_bridge.schemas.ws_events import (
    ActiveStreamSnapshot,
    BlockFinishedPayload,
    BlockStartedPayload,
    DeltaPayload,
    RunFinishedPayload,
    RunStartedPayload,
    SessionUpdatedPayload,
    ToolCallFinishedPayload,
    ToolCallStartedPayload,
    UserMessagePayload,
    WsEnvelope,
)
from agy_bridge.storage.repositories import (
    EventRepository,
    SessionRecord,
    SessionRepository,
)
from agy_bridge.workspace.desktop_reader import (
    CANCELED_STEP_STATUSES,
    ERROR_STEP_STATUSES,
    STEP_TYPE_PLANNER_RESPONSE,
    STEP_TYPE_TOOL_EXECUTION,
    STEP_TYPE_USER_INPUT,
    DesktopConversationReader,
    DesktopStepRecord,
)
from agy_bridge.workspace.git_service import GitService

logger = logging.getLogger(__name__)

BroadcastFn = Callable[[WsEnvelope], Awaitable[None]]
LockProviderFn = Callable[[str], asyncio.Lock]

_WS_COLLAPSE_RE = re.compile(r"\s+")


def _normalize_text(text: str) -> str:
    return _WS_COLLAPSE_RE.sub(" ", text.replace("\r", "")).strip()


@dataclass
class _WatchedDesktopSession:
    session_id: str
    conversation_id: str
    synced_step_idx: int
    subscriber_count: int = 0
    last_fingerprint: tuple[int, int, int, int] | None = None
    active_run_id: str | None = None
    prompt_sent_at: float | None = None
    last_change_at: float = 0.0
    seen_activity_in_run: bool = False
    cancel_requested: bool = False
    cancel_requested_at: float | None = None
    pending_user_texts: list[str] = field(default_factory=list)
    emitted_user_steps: set[int] = field(default_factory=set)
    open_thought_blocks: dict[int, tuple[str, str]] = field(default_factory=dict)
    open_text_blocks: dict[int, tuple[str, str]] = field(default_factory=dict)
    closed_thought_steps: set[int] = field(default_factory=set)
    closed_text_steps: set[int] = field(default_factory=set)
    started_tool_calls: set[str] = field(default_factory=set)
    finished_tool_calls: set[str] = field(default_factory=set)
    task: asyncio.Task[None] | None = None


class DesktopSessionWatcher:
    """Polls active/subscribed Desktop Antigravity `.db`/`.db-wal` files and emits v1.1 WS events."""

    def __init__(
        self,
        *,
        settings: BridgeSettings,
        desktop_reader: DesktopConversationReader,
        session_repo: SessionRepository,
        event_repo: EventRepository,
        git_service: GitService,
        broadcast: BroadcastFn,
        get_session_lock: LockProviderFn,
        prompt_grace_seconds: float = 20.0,
    ) -> None:
        self._settings = settings
        self._reader = desktop_reader
        self._sessions = session_repo
        self._events = event_repo
        self._git = git_service
        self._broadcast = broadcast
        self._get_lock = get_session_lock
        self._prompt_grace_seconds = prompt_grace_seconds

        self._watched: dict[str, _WatchedDesktopSession] = {}
        self._closed = False

    @property
    def active_run_count(self) -> int:
        return sum(1 for st in self._watched.values() if st.active_run_id is not None)

    @property
    def watched_session_ids(self) -> set[str]:
        return set(self._watched.keys())

    def is_run_active(self, session_id: str) -> bool:
        st = self._watched.get(session_id)
        return st is not None and st.active_run_id is not None

    def get_active_streams_snapshot(self, session_id: str) -> list[ActiveStreamSnapshot]:
        st = self._watched.get(session_id)
        if st is None:
            return []
        out: list[ActiveStreamSnapshot] = []
        for _step_idx, (block_id, content) in sorted(st.open_thought_blocks.items()):
            out.append(
                ActiveStreamSnapshot(
                    block_id=block_id,
                    type="thought",
                    content=content,
                    offset=len(content),
                )
            )
        for _step_idx, (block_id, content) in sorted(st.open_text_blocks.items()):
            out.append(
                ActiveStreamSnapshot(
                    block_id=block_id,
                    type="text",
                    content=content,
                    offset=len(content),
                )
            )
        return out

    def _get_or_create_state(self, session: SessionRecord) -> _WatchedDesktopSession:
        st = self._watched.get(session.id)
        if st is None:
            st = _WatchedDesktopSession(
                session_id=session.id,
                conversation_id=session.sdk_conversation_id,
                synced_step_idx=session.desktop_synced_step_idx,
            )
            self._watched[session.id] = st
        else:
            if session.desktop_synced_step_idx > st.synced_step_idx:
                st.synced_step_idx = session.desktop_synced_step_idx
        return st

    def _ensure_poll_task(self, state: _WatchedDesktopSession) -> None:
        if self._closed:
            return
        if state.task is not None and not state.task.done():
            return
        state.task = asyncio.create_task(
            self._poll_loop(state.session_id),
            name=f"desktop-watch-{state.session_id}",
        )

    def _maybe_stop_watcher(self, session_id: str) -> None:
        st = self._watched.get(session_id)
        if st is None:
            return
        if st.subscriber_count > 0 or st.active_run_id is not None:
            return
        task = st.task
        self._watched.pop(session_id, None)
        if task is not None and not task.done():
            current = asyncio.current_task()
            if task is not current:
                task.cancel()

    def update_subscriber_count_sync(
        self,
        session_id: str,
        subscriber_count: int,
    ) -> None:
        """Synchronously update subscriber count (safe inside cancelled WS teardown blocks)."""
        st = self._watched.get(session_id)
        if st is None:
            return
        st.subscriber_count = max(0, subscriber_count)
        if st.subscriber_count == 0:
            self._maybe_stop_watcher(session_id)

    async def notify_subscribers_changed(
        self,
        session: SessionRecord,
        subscriber_count: int,
    ) -> None:
        if session.source != "desktop" or self._closed:
            return
        if subscriber_count > 0:
            st = self._get_or_create_state(session)
            st.subscriber_count = subscriber_count
            self._ensure_poll_task(st)
        else:
            self.update_subscriber_count_sync(session.id, 0)

    async def on_prompt_sent_locked(
        self,
        session: SessionRecord,
        *,
        run_id: str,
        prompt_text: str,
    ) -> None:
        """Start active watching immediately after `DesktopController.send` succeeds."""
        st = self._get_or_create_state(session)
        now = time.monotonic()
        st.active_run_id = run_id
        st.prompt_sent_at = now
        st.last_change_at = now
        st.seen_activity_in_run = False
        st.cancel_requested = False
        st.cancel_requested_at = None
        norm = _normalize_text(prompt_text)
        if norm:
            st.pending_user_texts.append(norm)
        # Force next poll to inspect DB even if mtime granularity matches
        st.last_fingerprint = None
        self._ensure_poll_task(st)

    async def on_cancel_requested_locked(self, session: SessionRecord) -> None:
        st = self._get_or_create_state(session)
        st.cancel_requested = True
        st.cancel_requested_at = time.monotonic()
        st.last_fingerprint = None
        self._ensure_poll_task(st)

    async def sync_once_locked(
        self,
        session: SessionRecord,
        *,
        broadcast: bool = True,
    ) -> bool:
        """Poll the desktop DB once while caller holds the per-session lock.

        Returns True if any new events or state transitions were processed.
        """
        if session.source != "desktop":
            return False

        st = self._get_or_create_state(session)
        now = time.monotonic()
        recently_prompted = (
            st.prompt_sent_at is not None
            and (now - st.prompt_sent_at) < self._prompt_grace_seconds
        )

        fp = await asyncio.to_thread(self._reader.get_db_signature, st.conversation_id)
        if fp is None:
            return False

        if fp == st.last_fingerprint:
            if st.active_run_id is None:
                return False
            # If cancel was requested and DB stayed quiescent for 3s, finalize as cancelled
            if (
                st.cancel_requested
                and st.cancel_requested_at is not None
                and (now - st.cancel_requested_at) >= 3.0
            ):
                await self._finish_run_locked(
                    session,
                    st,
                    final_status="cancelled",
                    broadcast=broadcast,
                )
                return True
            # No DB/WAL change; check if a prompted run timed out its grace window with no activity
            if (
                st.prompt_sent_at is not None
                and not recently_prompted
                and not st.seen_activity_in_run
            ):
                await self._finish_run_locked(
                    session,
                    st,
                    final_status="cancelled" if st.cancel_requested else "completed",
                    broadcast=broadcast,
                )
                return True
            # Re-evaluate snapshot heuristics once quiescence passes 15.5s so runs never stick
            if (now - st.last_change_at) < 15.5:
                return False

        snapshot = await asyncio.to_thread(
            self._reader.load_snapshot,
            st.conversation_id,
            after_idx=st.synced_step_idx,
            recently_prompted=recently_prompted,
        )
        if snapshot is None:
            return False

        if snapshot.fingerprint != st.last_fingerprint:
            st.last_change_at = now
        st.last_fingerprint = snapshot.fingerprint
        changed = False

        # Start an observed run if desktop is actively running or new model/tool steps arrived
        has_new_agent_step = any(
            s.step_type in (STEP_TYPE_PLANNER_RESPONSE, STEP_TYPE_TOOL_EXECUTION)
            for s in snapshot.steps
        )
        if st.active_run_id is None and (snapshot.is_running or has_new_agent_step):
            run_id = f"drun_{uuid.uuid4().hex[:12]}"
            st.active_run_id = run_id
            st.seen_activity_in_run = has_new_agent_step or snapshot.is_running
            st.cancel_requested = False
            await self._sessions.update_run_state(session.id, "running")
            run_started_env = await self._events.append(
                session_id=session.id,
                run_id=run_id,
                event_type="run_started",
                payload=RunStartedPayload(model=session.model).model_dump(),
            )
            if broadcast:
                await self._broadcast(run_started_env)
                await self._broadcast_session_updated(session.id, run_id=run_id)
            changed = True

        for step in snapshot.steps:
            step_changed = await self._process_step_locked(
                session,
                st,
                step,
                broadcast=broadcast,
            )
            if step_changed:
                changed = True

        # Advance desktop_synced_step_idx contiguously across completed steps
        new_synced_idx = st.synced_step_idx
        for step in snapshot.steps:
            if step.idx <= new_synced_idx:
                continue
            if not step.is_terminal:
                break
            if step.idx in st.open_thought_blocks or step.idx in st.open_text_blocks:
                break
            new_synced_idx = step.idx

        if new_synced_idx > st.synced_step_idx:
            st.synced_step_idx = new_synced_idx
            await self._sessions.update_desktop_synced_step_idx(session.id, new_synced_idx)
            st.emitted_user_steps = {i for i in st.emitted_user_steps if i > new_synced_idx}
            st.closed_thought_steps = {i for i in st.closed_thought_steps if i > new_synced_idx}
            st.closed_text_steps = {i for i in st.closed_text_steps if i > new_synced_idx}
            changed = True

        # Check run completion
        if st.active_run_id is not None:
            still_waiting_for_first_step = (
                st.prompt_sent_at is not None
                and recently_prompted
                and not st.seen_activity_in_run
                and not st.cancel_requested
            )
            has_open_blocks = bool(st.open_thought_blocks or st.open_text_blocks)
            if not snapshot.is_running and not has_open_blocks and not still_waiting_for_first_step:
                final_status: Literal["completed", "cancelled", "failed"] = "completed"
                if st.cancel_requested or snapshot.has_canceled_tail:
                    final_status = "cancelled"
                elif snapshot.has_error_tail:
                    final_status = "failed"
                await self._finish_run_locked(
                    session,
                    st,
                    final_status=final_status,
                    broadcast=broadcast,
                )
                changed = True

        return changed

    async def _process_step_locked(
        self,
        session: SessionRecord,
        st: _WatchedDesktopSession,
        step: DesktopStepRecord,
        *,
        broadcast: bool,
    ) -> bool:
        changed = False
        run_id = st.active_run_id

        if step.step_type == STEP_TYPE_USER_INPUT:
            if step.idx not in st.emitted_user_steps and step.user_text:
                norm = _normalize_text(step.user_text)
                if st.pending_user_texts and norm == st.pending_user_texts[0]:
                    st.pending_user_texts.pop(0)
                    st.emitted_user_steps.add(step.idx)
                else:
                    st.emitted_user_steps.add(step.idx)
                    user_env = await self._events.append(
                        session_id=session.id,
                        run_id=run_id,
                        event_type="user_message",
                        payload=UserMessagePayload(
                            client_msg_id=f"desk_{session.id}_{step.idx}",
                            text=step.user_text,
                        ).model_dump(),
                        timestamp=step.timestamp,
                    )
                    if broadcast:
                        await self._broadcast(user_env)
                    changed = True

        elif step.step_type == STEP_TYPE_PLANNER_RESPONSE:
            st.seen_activity_in_run = True

            # 1. Thought block
            if step.thought_text and step.idx not in st.closed_thought_steps:
                if step.idx not in st.open_thought_blocks:
                    blk_id = f"blk_desk_{step.idx}_th"
                    st.open_thought_blocks[step.idx] = (blk_id, "")
                    started_env = await self._events.append(
                        session_id=session.id,
                        run_id=run_id,
                        event_type="block_started",
                        payload=BlockStartedPayload(block_id=blk_id, type="thought").model_dump(),
                        timestamp=step.timestamp,
                    )
                    if broadcast:
                        await self._broadcast(started_env)
                    changed = True

                blk_id, prev_thought = st.open_thought_blocks[step.idx]
                if step.thought_text != prev_thought:
                    if step.thought_text.startswith(prev_thought):
                        delta = step.thought_text[len(prev_thought) :]
                        offset = len(prev_thought)
                    else:
                        delta = step.thought_text
                        offset = 0
                    st.open_thought_blocks[step.idx] = (blk_id, step.thought_text)
                    if broadcast and delta:
                        await self._broadcast(
                            WsEnvelope(
                                seq=None,
                                session_id=session.id,
                                run_id=run_id,
                                timestamp=utc_now_iso(),
                                type="thought_delta",
                                payload=DeltaPayload(
                                    block_id=blk_id,
                                    offset=offset,
                                    delta=delta,
                                ).model_dump(),
                            )
                        )
                    changed = True

                thought_should_close = (
                    step.is_terminal or bool(step.response_text) or bool(step.tool_calls)
                )
                if thought_should_close:
                    blk_id, final_thought = st.open_thought_blocks.pop(step.idx)
                    st.closed_thought_steps.add(step.idx)
                    fin_env = await self._events.append(
                        session_id=session.id,
                        run_id=run_id,
                        event_type="block_finished",
                        payload=BlockFinishedPayload(
                            block_id=blk_id,
                            type="thought",
                            content=final_thought,
                            offset=len(final_thought),
                        ).model_dump(),
                        timestamp=step.timestamp,
                    )
                    if broadcast:
                        await self._broadcast(fin_env)
                    changed = True

            # 2. Text response block
            if step.response_text and step.idx not in st.closed_text_steps:
                if step.idx not in st.open_text_blocks:
                    blk_id = f"blk_desk_{step.idx}_tx"
                    st.open_text_blocks[step.idx] = (blk_id, "")
                    started_env = await self._events.append(
                        session_id=session.id,
                        run_id=run_id,
                        event_type="block_started",
                        payload=BlockStartedPayload(block_id=blk_id, type="text").model_dump(),
                        timestamp=step.timestamp,
                    )
                    if broadcast:
                        await self._broadcast(started_env)
                    changed = True

                blk_id, prev_text = st.open_text_blocks[step.idx]
                if step.response_text != prev_text:
                    if step.response_text.startswith(prev_text):
                        delta = step.response_text[len(prev_text) :]
                        offset = len(prev_text)
                    else:
                        delta = step.response_text
                        offset = 0
                    st.open_text_blocks[step.idx] = (blk_id, step.response_text)
                    if broadcast and delta:
                        await self._broadcast(
                            WsEnvelope(
                                seq=None,
                                session_id=session.id,
                                run_id=run_id,
                                timestamp=utc_now_iso(),
                                type="token_delta",
                                payload=DeltaPayload(
                                    block_id=blk_id,
                                    offset=offset,
                                    delta=delta,
                                ).model_dump(),
                            )
                        )
                    changed = True

                if step.is_terminal:
                    blk_id, final_text = st.open_text_blocks.pop(step.idx)
                    st.closed_text_steps.add(step.idx)
                    fin_env = await self._events.append(
                        session_id=session.id,
                        run_id=run_id,
                        event_type="block_finished",
                        payload=BlockFinishedPayload(
                            block_id=blk_id,
                            type="text",
                            content=final_text,
                            offset=len(final_text),
                        ).model_dump(),
                        timestamp=step.timestamp,
                    )
                    if broadcast:
                        await self._broadcast(fin_env)
                    changed = True

            # 3. Planner-declared tool calls
            for tc_idx, (tc_id, tc_name, tc_args) in enumerate(step.tool_calls):
                cid_eff = tc_id or f"desktop_call_{step.idx}_{tc_idx}"
                if cid_eff not in st.started_tool_calls:
                    st.started_tool_calls.add(cid_eff)
                    args_preview, truncated, total_bytes = format_tool_args_preview(
                        tc_args, self._settings.limits.tool_args_max_bytes
                    )
                    tc_env = await self._events.append(
                        session_id=session.id,
                        run_id=run_id,
                        event_type="tool_call_started",
                        payload=ToolCallStartedPayload(
                            call_id=cid_eff,
                            tool=tc_name or "tool",
                            args_preview=args_preview,
                            truncated=truncated,
                            total_bytes=total_bytes,
                        ).model_dump(),
                        timestamp=step.timestamp,
                    )
                    if broadcast:
                        await self._broadcast(tc_env)
                    changed = True

        elif step.step_type == STEP_TYPE_TOOL_EXECUTION:
            st.seen_activity_in_run = True
            cid_eff = step.tool_exec_call_id or f"desktop_tool_{step.idx}"
            if cid_eff not in st.started_tool_calls:
                st.started_tool_calls.add(cid_eff)
                args_preview, truncated, total_bytes = format_tool_args_preview(
                    step.tool_exec_args, self._settings.limits.tool_args_max_bytes
                )
                tc_env = await self._events.append(
                    session_id=session.id,
                    run_id=run_id,
                    event_type="tool_call_started",
                    payload=ToolCallStartedPayload(
                        call_id=cid_eff,
                        tool=step.tool_exec_name or "tool",
                        args_preview=args_preview,
                        truncated=truncated,
                        total_bytes=total_bytes,
                    ).model_dump(),
                    timestamp=step.timestamp,
                )
                if broadcast:
                    await self._broadcast(tc_env)
                changed = True

            if step.is_terminal and cid_eff not in st.finished_tool_calls:
                st.finished_tool_calls.add(cid_eff)
                is_err = (
                    step.has_error
                    or step.status in ERROR_STEP_STATUSES
                    or step.status in CANCELED_STEP_STATUSES
                )
                fin_status: Literal["ok", "error", "denied"] = "error" if is_err else "ok"
                out_preview, truncated, total_bytes = truncate_utf8(
                    step.tool_exec_output, self._settings.limits.tool_output_max_bytes
                )
                fin_env = await self._events.append(
                    session_id=session.id,
                    run_id=run_id,
                    event_type="tool_call_finished",
                    payload=ToolCallFinishedPayload(
                        call_id=cid_eff,
                        status=fin_status,
                        output_preview=out_preview,
                        truncated=truncated,
                        total_bytes=total_bytes,
                    ).model_dump(),
                    timestamp=step.timestamp,
                )
                if broadcast:
                    await self._broadcast(fin_env)
                changed = True

        return changed

    async def _finish_run_locked(
        self,
        session: SessionRecord,
        st: _WatchedDesktopSession,
        *,
        final_status: Literal["completed", "cancelled", "failed"],
        broadcast: bool,
    ) -> None:
        run_id = st.active_run_id
        if run_id is None:
            return

        # Flush any remaining open blocks before finishing the run
        for step_idx, (blk_id, content) in list(st.open_thought_blocks.items()):
            st.open_thought_blocks.pop(step_idx, None)
            st.closed_thought_steps.add(step_idx)
            env = await self._events.append(
                session_id=session.id,
                run_id=run_id,
                event_type="block_finished",
                payload=BlockFinishedPayload(
                    block_id=blk_id,
                    type="thought",
                    content=content,
                    offset=len(content),
                ).model_dump(),
            )
            if broadcast:
                await self._broadcast(env)

        for step_idx, (blk_id, content) in list(st.open_text_blocks.items()):
            st.open_text_blocks.pop(step_idx, None)
            st.closed_text_steps.add(step_idx)
            env = await self._events.append(
                session_id=session.id,
                run_id=run_id,
                event_type="block_finished",
                payload=BlockFinishedPayload(
                    block_id=blk_id,
                    type="text",
                    content=content,
                    offset=len(content),
                ).model_dump(),
            )
            if broadcast:
                await self._broadcast(env)

        changed_files_count = 0
        try:
            git_status = await self._git.get_status(session.workspace_id)
            changed_files_count = len(git_status.files)
        except Exception:
            changed_files_count = 0

        st.active_run_id = None
        st.prompt_sent_at = None
        st.seen_activity_in_run = False
        st.cancel_requested = False
        st.cancel_requested_at = None

        if await self._sessions.get(session.id) is not None:
            await self._sessions.update_run_state(session.id, "idle")
            finished_env = await self._events.append(
                session_id=session.id,
                run_id=run_id,
                event_type="run_finished",
                payload=RunFinishedPayload(
                    status=final_status,
                    changed_files_count=changed_files_count,
                ).model_dump(),
            )
            if broadcast:
                await self._broadcast(finished_env)
                await self._broadcast_session_updated(session.id, run_id=run_id)

    async def _broadcast_session_updated(
        self,
        session_id: str,
        run_id: str | None = None,
    ) -> None:
        session = await self._sessions.get(session_id)
        if session is None:
            return
        await self._broadcast(
            WsEnvelope(
                seq=None,
                session_id=session_id,
                run_id=run_id,
                timestamp=utc_now_iso(),
                type="session_updated",
                payload=SessionUpdatedPayload(
                    run_state=session.run_state,  # type: ignore[arg-type]
                    last_seq=session.last_seq,
                    pending_approvals=session.pending_approvals,
                    updated_at=session.updated_at,
                ).model_dump(),
            )
        )

    async def _poll_loop(self, session_id: str) -> None:
        interval = self._settings.desktop_poll_interval_seconds
        try:
            while not self._closed:
                st = self._watched.get(session_id)
                if st is None:
                    return
                if st.subscriber_count <= 0 and st.active_run_id is None:
                    self._watched.pop(session_id, None)
                    return

                lock = self._get_lock(session_id)
                try:
                    async with lock:
                        session = await self._sessions.get(session_id)
                        if session is None or session.source != "desktop":
                            self._watched.pop(session_id, None)
                            return
                        await self.sync_once_locked(session, broadcast=True)
                except asyncio.CancelledError:
                    raise
                except Exception as exc:
                    logger.debug("Desktop watcher poll error for %s: %s", session_id, exc)

                st_after = self._watched.get(session_id)
                if st_after is None or (
                    st_after.subscriber_count <= 0 and st_after.active_run_id is None
                ):
                    self._watched.pop(session_id, None)
                    return

                await asyncio.sleep(interval)
        except asyncio.CancelledError:
            return

    async def shutdown(self) -> None:
        self._closed = True
        tasks = [
            st.task
            for st in self._watched.values()
            if st.task is not None and not st.task.done()
        ]
        self._watched.clear()
        for t in tasks:
            t.cancel()
        if tasks:
            await asyncio.gather(*tasks, return_exceptions=True)
