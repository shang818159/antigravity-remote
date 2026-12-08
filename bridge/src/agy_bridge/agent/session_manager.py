"""Session state machine, single-session concurrency locks, idempotency, and active_streams snapshots."""

from __future__ import annotations

import asyncio
import logging
import uuid
from collections.abc import Awaitable, Callable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Literal

from agy_bridge.agent.agy_acp_adapter import normalize_acp_path
from agy_bridge.agent.approval import ApprovalManager
from agy_bridge.agent.base import (
    AgentAdapter,
    AgentRunCancelledError,
    AgentRunHandle,
    ExternalTextBlock,
    ExternalThoughtBlock,
    ExternalToolCall,
    ExternalUserMessage,
    RunContext,
    TextChunk,
    ThoughtChunk,
    ToolCallEvent,
    ToolResultEvent,
)
from agy_bridge.agent.hooks import format_tool_args_preview
from agy_bridge.config import BridgeSettings
from agy_bridge.schemas.common import BridgeError, ErrorCode, truncate_utf8, utc_now_iso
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
    WsErrorPayload,
)
from agy_bridge.storage.repositories import (
    EventRepository,
    SessionRecord,
    SessionRepository,
)
from agy_bridge.workspace.desktop_controller import DesktopController
from agy_bridge.workspace.desktop_reader import DesktopConversationReader, match_workspace_id
from agy_bridge.workspace.desktop_watcher import DesktopSessionWatcher
from agy_bridge.workspace.git_service import GitService
from agy_bridge.workspace.registry import WorkspaceEntry, WorkspaceRegistry

logger = logging.getLogger(__name__)


BroadcastFn = Callable[[WsEnvelope], Awaitable[None]]


@dataclass(slots=True)
class _ActiveBlock:
    block_id: str
    block_type: Literal["thought", "text"]
    step_index: int
    content: str = ""


@dataclass
class _ActiveRun:
    run_id: str
    session_id: str
    task: asyncio.Task[None] | None = None
    handle: AgentRunHandle | None = None
    cancel_requested: bool = False
    open_blocks: dict[str, _ActiveBlock] = field(default_factory=dict)
    current_block_id: str | None = None
    seen_tool_calls: set[str] = field(default_factory=set)


class SessionManager:
    """Orchestrates session CRUD, single-run concurrency, block streaming, snapshots, and cancellation."""

    def __init__(
        self,
        *,
        settings: BridgeSettings,
        session_repo: SessionRepository,
        event_repo: EventRepository,
        approval_manager: ApprovalManager,
        workspace_registry: WorkspaceRegistry,
        git_service: GitService,
        adapter: AgentAdapter,
        broadcast: BroadcastFn,
        desktop_reader: DesktopConversationReader | None = None,
        desktop_controller: DesktopController | None = None,
    ) -> None:
        self._settings = settings
        self._sessions = session_repo
        self._events = event_repo
        self._approvals = approval_manager
        self._workspaces = workspace_registry
        self._git = git_service
        self._adapter = adapter
        self._broadcast = broadcast
        self._desktop_reader = desktop_reader
        self._desktop_controller = desktop_controller or DesktopController(
            enabled=settings.desktop_control_enabled
        )

        self._session_locks: dict[str, asyncio.Lock] = {}
        self._active_runs: dict[str, _ActiveRun] = {}
        self._desktop_watcher: DesktopSessionWatcher | None = (
            DesktopSessionWatcher(
                settings=settings,
                desktop_reader=desktop_reader,
                session_repo=session_repo,
                event_repo=event_repo,
                git_service=git_service,
                broadcast=broadcast,
                get_session_lock=self._get_lock,
            )
            if desktop_reader is not None
            else None
        )

    @property
    def desktop_controller(self) -> DesktopController:
        return self._desktop_controller

    @property
    def desktop_watcher(self) -> DesktopSessionWatcher | None:
        return self._desktop_watcher

    @property
    def active_run_count(self) -> int:
        desktop_runs = self._desktop_watcher.active_run_count if self._desktop_watcher else 0
        return len(self._active_runs) + desktop_runs

    def _get_lock(self, session_id: str) -> asyncio.Lock:
        lock = self._session_locks.get(session_id)
        if lock is None:
            lock = asyncio.Lock()
            self._session_locks[session_id] = lock
        return lock

    async def create_session(
        self,
        *,
        workspace_id: str,
        title: str | None = None,
        model: str | None = None,
    ) -> SessionRecord:
        ws = self._workspaces.get(workspace_id)
        return await self._sessions.create(
            workspace_id=ws.id,
            title=(title or "").strip() or f"Session in {ws.name}",
            model=(model or "").strip() or self._settings.sdk.default_model,
        )

    async def _sync_external_sessions(self, workspace_id: str | None) -> None:
        if workspace_id is not None:
            workspaces = [self._workspaces.get(workspace_id)]
        else:
            workspaces = self._workspaces.list_workspaces()

        if not workspaces:
            return

        ws_by_norm_root: dict[str, WorkspaceEntry] = {}
        for ws in workspaces:
            try:
                norm_root = normalize_acp_path(ws.root_path.resolve(strict=True))
            except OSError:
                norm_root = normalize_acp_path(ws.root_path)
            ws_by_norm_root[norm_root] = ws

        filter_root: Path | None = None
        if workspace_id is not None:
            try:
                filter_root = workspaces[0].root_path.resolve(strict=True)
            except OSError:
                filter_root = workspaces[0].root_path

        try:
            external_sessions = await self._adapter.list_external_sessions(filter_root)
        except Exception as exc:
            logger.warning("Failed to sync external sessions: %s", exc)
            external_sessions = []

        for ext in external_sessions:
            norm_cwd = normalize_acp_path(ext.cwd)
            ws = ws_by_norm_root.get(norm_cwd)
            if ws is None:
                continue
            title = ext.title.strip() or f"Session in {ws.name}"
            model = (ext.model or "").strip() or self._settings.sdk.default_model
            await self._sessions.upsert_external_session(
                workspace_id=ws.id,
                sdk_conversation_id=ext.external_session_id,
                title=title,
                model=model,
                updated_at=ext.updated_at,
                source="agy",
                read_only=False,
            )

        # Also mirror local Desktop Antigravity 2.0 conversations (writable when desktop_control_enabled=True)
        if self._desktop_reader is not None:
            ws_id_by_norm_root = {norm: ws.id for norm, ws in ws_by_norm_root.items()}
            try:
                desktop_convs = await asyncio.to_thread(
                    self._desktop_reader.list_conversations,
                    include_workers=False,
                    include_archived=True,
                )
            except Exception as exc:
                logger.warning("Failed to sync desktop conversations: %s", exc)
                desktop_convs = []

            for conv in desktop_convs:
                matched_ws_id = match_workspace_id(conv.workspace_path, ws_id_by_norm_root)
                if matched_ws_id is None:
                    continue
                if workspace_id is not None and matched_ws_id != workspace_id:
                    continue
                desktop_read_only = (not self._settings.desktop_control_enabled) or conv.archived
                await self._sessions.upsert_external_session(
                    workspace_id=matched_ws_id,
                    sdk_conversation_id=conv.conversation_id,
                    title=conv.title,
                    model=conv.model,
                    created_at=conv.created_at,
                    updated_at=conv.updated_at,
                    source="desktop",
                    read_only=desktop_read_only,
                    archived=conv.archived,
                )

    async def list_sessions(
        self,
        *,
        workspace_id: str | None = None,
        limit: int = 20,
        include_archived: bool = False,
    ) -> list[SessionRecord]:
        if workspace_id is not None:
            self._workspaces.get(workspace_id)
        await self._sync_external_sessions(workspace_id)
        return await self._sessions.list_sessions(
            workspace_id=workspace_id,
            limit=limit,
            include_archived=include_archived,
        )

    async def _hydrate_locked(self, session: SessionRecord) -> bool:
        """Hydrate external conversation history while caller holds `self._get_lock(session.id)`."""
        fresh = await self._sessions.get(session.id)
        if fresh is None:
            return False
        if not fresh.needs_hydration or fresh.last_seq > 0:
            if fresh.needs_hydration and fresh.last_seq > 0:
                await self._sessions.mark_hydrated(fresh.id)
            return False

        item_entries: list[tuple[Any, str | None]] = []
        desktop_max_step_idx: int | None = None
        try:
            if fresh.source == "desktop" and self._desktop_reader is not None:
                desktop_entries = await asyncio.to_thread(
                    self._desktop_reader.load_history,
                    fresh.sdk_conversation_id,
                    terminal_only=True,
                )
                item_entries = [(e.item, e.timestamp) for e in desktop_entries]
                desktop_max_step_idx = max((e.step_idx for e in desktop_entries), default=-1)
            else:
                ws = self._workspaces.get(fresh.workspace_id)
                workspace_root = ws.root_path.resolve(strict=True)
                history_items = await self._adapter.load_external_history(
                    fresh.sdk_conversation_id,
                    workspace_root,
                )
                item_entries = [(item, None) for item in history_items]
        except Exception as exc:
            logger.warning(
                "Failed to hydrate external history for session %s (%s): %s",
                fresh.id,
                fresh.sdk_conversation_id,
                exc,
            )
            return False

        events_to_persist: list[tuple[str, dict[str, Any], str | None, str | None]] = []
        for idx, (item, item_ts) in enumerate(item_entries):
            if isinstance(item, ExternalUserMessage):
                events_to_persist.append(
                    (
                        "user_message",
                        UserMessagePayload(
                            client_msg_id=f"ext_{fresh.id}_{idx}",
                            text=item.text,
                        ).model_dump(),
                        None,
                        item_ts,
                    )
                )
            elif isinstance(item, ExternalThoughtBlock):
                block_id = f"blk_ext_{idx}_{uuid.uuid4().hex[:8]}"
                events_to_persist.append(
                    (
                        "block_started",
                        BlockStartedPayload(block_id=block_id, type="thought").model_dump(),
                        None,
                        item_ts,
                    )
                )
                events_to_persist.append(
                    (
                        "block_finished",
                        BlockFinishedPayload(
                            block_id=block_id,
                            type="thought",
                            content=item.text,
                            offset=len(item.text),
                        ).model_dump(),
                        None,
                        item_ts,
                    )
                )
            elif isinstance(item, ExternalTextBlock):
                block_id = f"blk_ext_{idx}_{uuid.uuid4().hex[:8]}"
                events_to_persist.append(
                    (
                        "block_started",
                        BlockStartedPayload(block_id=block_id, type="text").model_dump(),
                        None,
                        item_ts,
                    )
                )
                events_to_persist.append(
                    (
                        "block_finished",
                        BlockFinishedPayload(
                            block_id=block_id,
                            type="text",
                            content=item.text,
                            offset=len(item.text),
                        ).model_dump(),
                        None,
                        item_ts,
                    )
                )
            elif isinstance(item, ExternalToolCall):
                args_preview, args_trunc, args_bytes = format_tool_args_preview(
                    item.args, self._settings.limits.tool_args_max_bytes
                )
                events_to_persist.append(
                    (
                        "tool_call_started",
                        ToolCallStartedPayload(
                            call_id=item.call_id,
                            tool=item.tool,
                            args_preview=args_preview,
                            truncated=args_trunc,
                            total_bytes=args_bytes,
                        ).model_dump(),
                        None,
                        item_ts,
                    )
                )
                if item.status in {"ok", "error", "denied"} or item.output:
                    fin_status: Literal["ok", "error", "denied"] = (
                        item.status if item.status in {"ok", "error", "denied"} else "ok"
                    )
                    out_preview, out_trunc, out_bytes = truncate_utf8(
                        item.output, self._settings.limits.tool_output_max_bytes
                    )
                    events_to_persist.append(
                        (
                            "tool_call_finished",
                            ToolCallFinishedPayload(
                                call_id=item.call_id,
                                status=fin_status,
                                output_preview=out_preview,
                                truncated=out_trunc,
                                total_bytes=out_bytes,
                            ).model_dump(),
                            None,
                            item_ts,
                        )
                    )

        if events_to_persist:
            await self._events.append_batch(
                session_id=fresh.id,
                items=events_to_persist,
                timestamp=fresh.updated_at,
                preserve_updated_at=True,
                mark_hydrated=True,
                require_empty=True,
                desktop_synced_step_idx=desktop_max_step_idx,
            )
        else:
            await self._sessions.mark_hydrated(
                fresh.id,
                desktop_synced_step_idx=desktop_max_step_idx,
            )
        return True

    async def ensure_history_hydrated(self, session_id: str) -> bool:
        """Lazily hydrate an external synced session's history once, guarded by a per-session lock.

        For already-hydrated Desktop Antigravity sessions, also performs a lightweight catch-up
        sync so steps added on the PC while disconnected are persisted before replay.
        """
        session = await self.get_session(session_id)
        lock = self._get_lock(session_id)
        if session.needs_hydration and session.last_seq == 0:
            async with lock:
                return await self._hydrate_locked(session)
        if session.source == "desktop" and self._desktop_watcher is not None:
            async with lock:
                fresh = await self._sessions.get(session_id)
                if fresh is not None and not self._desktop_watcher.is_run_active(session_id):
                    return await self._desktop_watcher.sync_once_locked(fresh, broadcast=False)
        return False

    def notify_subscribers_decreased_sync(self, session_id: str, subscriber_count: int) -> None:
        """Synchronously notify desktop watcher of subscriber removal (cancellation-safe)."""
        if self._desktop_watcher is None:
            return
        self._desktop_watcher.update_subscriber_count_sync(session_id, subscriber_count)

    async def notify_subscribers_changed(self, session_id: str, subscriber_count: int) -> None:
        """Start or stop live desktop DB watching when WS subscribers join/leave a session."""
        if self._desktop_watcher is None:
            return
        if subscriber_count <= 0:
            self._desktop_watcher.update_subscriber_count_sync(session_id, 0)
            return
        session = await self._sessions.get(session_id)
        if session is not None and session.source == "desktop":
            await self._desktop_watcher.notify_subscribers_changed(session, subscriber_count)

    async def _bind_conversation(self, session_id: str, external_conv_id: str) -> None:
        if not external_conv_id:
            return
        await self._sessions.update_sdk_conversation_id(
            session_id,
            external_conv_id,
            external_bound=True,
        )

    async def get_session(self, session_id: str) -> SessionRecord:
        record = await self._sessions.get(session_id)
        if record is None:
            raise BridgeError(
                404,
                ErrorCode.SESSION_NOT_FOUND,
                f"Session not found: {session_id}",
                {"session_id": session_id},
            )
        return record

    async def delete_session(self, session_id: str) -> None:
        session = await self.get_session(session_id)
        if session.read_only or session.source == "desktop":
            raise BridgeError(
                403,
                ErrorCode.SESSION_READ_ONLY,
                "桌面端同步记录受保护，无法在远程端删除。",
                {"session_id": session_id, "source": session.source},
            )
        await self.cancel_run(session_id, wait=True)
        await self._adapter.close_session(session_id)
        await self._sessions.delete(session_id)
        self._session_locks.pop(session_id, None)

    def get_active_streams_snapshot(self, session_id: str) -> list[ActiveStreamSnapshot]:
        """Return in-flight blocks (not yet block_finished) for sync_complete recovery."""
        active = self._active_runs.get(session_id)
        if active is not None:
            return [
                ActiveStreamSnapshot(
                    block_id=blk.block_id,
                    type=blk.block_type,
                    content=blk.content,
                    offset=len(blk.content),  # Python str len == Unicode code points per Section 6.3
                )
                for blk in active.open_blocks.values()
            ]
        if self._desktop_watcher is not None:
            return self._desktop_watcher.get_active_streams_snapshot(session_id)
        return []

    async def _broadcast_session_updated(self, session_id: str, run_id: str | None = None) -> None:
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

    async def send_prompt(
        self,
        *,
        session_id: str,
        client_msg_id: str,
        text: str,
    ) -> str | None:
        """Accept a prompt with (session_id, client_msg_id) idempotency and single-session lock.

        Returns the new `run_id`, or `None` if `client_msg_id` was an idempotent duplicate.
        Raises `BridgeError(409, RUN_IN_PROGRESS)` if another run is currently active.
        """
        lock = self._get_lock(session_id)
        async with lock:
            session = await self.get_session(session_id)
            if session.read_only:
                raise BridgeError(
                    403,
                    ErrorCode.SESSION_READ_ONLY,
                    "桌面端同步记录为只读，无法继续发送消息，请在工作台新建会话。",
                    {"session_id": session_id, "source": session.source},
                )

            # 1. Deduplicate (session_id, client_msg_id) BEFORE rejecting on run_state so retries
            #    of an already-accepted message are cleanly idempotent.
            if await self._sessions.has_client_message(session_id, client_msg_id):
                return None

            # 2. Enforce single active run per session (do NOT burn client_msg_id on 409)
            active = self._active_runs.get(session_id)
            desktop_active = (
                self._desktop_watcher is not None
                and self._desktop_watcher.is_run_active(session_id)
            )
            if (
                active is not None
                or desktop_active
                or session.run_state in {"running", "waiting_approval"}
            ):
                raise BridgeError(
                    409,
                    ErrorCode.RUN_IN_PROGRESS,
                    "A run is already in progress for this session",
                    {"session_id": session_id, "run_state": session.run_state},
                )

            # Desktop Antigravity 2.0 two-way window control path
            if session.source == "desktop":
                if not self._settings.desktop_control_enabled:
                    raise BridgeError(
                        403,
                        ErrorCode.SESSION_READ_ONLY,
                        "桌面端远程控制未启用，当前桌面会话为只读模式。",
                        {"session_id": session_id, "source": session.source},
                    )

                if session.needs_hydration and session.last_seq == 0:
                    await self._hydrate_locked(session)
                    session = await self.get_session(session_id)
                elif self._desktop_watcher is not None:
                    await self._desktop_watcher.sync_once_locked(session, broadcast=True)
                    session = await self.get_session(session_id)

                if (
                    self._desktop_watcher is not None
                    and self._desktop_watcher.is_run_active(session_id)
                ) or session.run_state in {"running", "waiting_approval"}:
                    raise BridgeError(
                        409,
                        ErrorCode.RUN_IN_PROGRESS,
                        "A run is already in progress for this session",
                        {"session_id": session_id, "run_state": session.run_state},
                    )

                ctrl_res = await self._desktop_controller.send(
                    conversation_id=session.sdk_conversation_id,
                    title=session.title,
                    text=text,
                )
                if not ctrl_res.ok:
                    raise ctrl_res.to_bridge_error()

                is_new = await self._sessions.register_client_message(session_id, client_msg_id)
                if not is_new:
                    return None

                run_id = f"drun_{uuid.uuid4().hex[:16]}"
                user_env = await self._events.append(
                    session_id=session_id,
                    run_id=run_id,
                    event_type="user_message",
                    payload=UserMessagePayload(client_msg_id=client_msg_id, text=text).model_dump(),
                )
                assert user_env.seq is not None
                await self._sessions.link_client_message_seq(
                    session_id, client_msg_id, user_env.seq
                )

                await self._sessions.update_run_state(session_id, "running")
                run_started_env = await self._events.append(
                    session_id=session_id,
                    run_id=run_id,
                    event_type="run_started",
                    payload=RunStartedPayload(model=session.model).model_dump(),
                )

                await self._broadcast(user_env)
                await self._broadcast(run_started_env)
                await self._broadcast_session_updated(session_id, run_id=run_id)

                if self._desktop_watcher is not None:
                    fresh_session = await self.get_session(session_id)
                    await self._desktop_watcher.on_prompt_sent_locked(
                        fresh_session,
                        run_id=run_id,
                        prompt_text=text,
                    )
                return run_id

            # 3. Atomically record (session_id, client_msg_id)
            is_new = await self._sessions.register_client_message(session_id, client_msg_id)
            if not is_new:
                return None

            # Ensure synced external history is persisted before appending the new prompt
            if session.needs_hydration and session.last_seq == 0:
                await self._hydrate_locked(session)
                session = await self.get_session(session_id)

            ws = self._workspaces.get(session.workspace_id)
            run_id = f"run_{uuid.uuid4().hex[:16]}"

            # Persist user_message & run_started
            user_env = await self._events.append(
                session_id=session_id,
                run_id=run_id,
                event_type="user_message",
                payload=UserMessagePayload(client_msg_id=client_msg_id, text=text).model_dump(),
            )
            assert user_env.seq is not None
            await self._sessions.link_client_message_seq(session_id, client_msg_id, user_env.seq)

            await self._sessions.update_run_state(session_id, "running")
            run_started_env = await self._events.append(
                session_id=session_id,
                run_id=run_id,
                event_type="run_started",
                payload=RunStartedPayload(model=session.model).model_dump(),
            )

            active_run = _ActiveRun(run_id=run_id, session_id=session_id)
            self._active_runs[session_id] = active_run

            await self._broadcast(user_env)
            await self._broadcast(run_started_env)
            await self._broadcast_session_updated(session_id, run_id=run_id)

            active_run.task = asyncio.create_task(
                self._execute_run(
                    active_run=active_run,
                    session=session,
                    workspace_root=ws.root_path.resolve(strict=True),
                    prompt=text,
                ),
                name=f"agy-run-{session_id}-{run_id}",
            )
            return run_id

    async def _flush_open_blocks(self, active_run: _ActiveRun) -> None:
        if not active_run.open_blocks:
            return
        blocks = list(active_run.open_blocks.values())
        active_run.open_blocks.clear()
        active_run.current_block_id = None
        for blk in blocks:
            env = await self._events.append(
                session_id=active_run.session_id,
                run_id=active_run.run_id,
                event_type="block_finished",
                payload=BlockFinishedPayload(
                    block_id=blk.block_id,
                    type=blk.block_type,
                    content=blk.content,
                    offset=len(blk.content),
                ).model_dump(),
            )
            await self._broadcast(env)

    async def _handle_stream_delta(
        self,
        active_run: _ActiveRun,
        *,
        block_type: Literal["thought", "text"],
        step_index: int,
        delta: str,
    ) -> None:
        if not delta:
            return
        cur_blk = (
            active_run.open_blocks.get(active_run.current_block_id)
            if active_run.current_block_id
            else None
        )
        if cur_blk is None or cur_blk.block_type != block_type or cur_blk.step_index != step_index:
            await self._flush_open_blocks(active_run)
            block_id = f"blk_{uuid.uuid4().hex[:12]}"
            cur_blk = _ActiveBlock(
                block_id=block_id,
                block_type=block_type,
                step_index=step_index,
                content="",
            )
            active_run.open_blocks[block_id] = cur_blk
            active_run.current_block_id = block_id
            started_env = await self._events.append(
                session_id=active_run.session_id,
                run_id=active_run.run_id,
                event_type="block_started",
                payload=BlockStartedPayload(block_id=block_id, type=block_type).model_dump(),
            )
            await self._broadcast(started_env)

        offset = len(cur_blk.content)  # Unicode code points (0-based)
        cur_blk.content += delta
        delta_type = "thought_delta" if block_type == "thought" else "token_delta"
        await self._broadcast(
            WsEnvelope(
                seq=None,
                session_id=active_run.session_id,
                run_id=active_run.run_id,
                timestamp=utc_now_iso(),
                type=delta_type,
                payload=DeltaPayload(
                    block_id=cur_blk.block_id,
                    offset=offset,
                    delta=delta,
                ).model_dump(),
            )
        )

    async def _emit_tool_started(self, active_run: _ActiveRun, ev: ToolCallEvent) -> None:
        if ev.call_id in active_run.seen_tool_calls:
            return
        active_run.seen_tool_calls.add(ev.call_id)
        await self._flush_open_blocks(active_run)
        args_preview, truncated, total_bytes = format_tool_args_preview(
            ev.args, self._settings.limits.tool_args_max_bytes
        )
        env = await self._events.append(
            session_id=active_run.session_id,
            run_id=active_run.run_id,
            event_type="tool_call_started",
            payload=ToolCallStartedPayload(
                call_id=ev.call_id,
                tool=ev.tool,
                args_preview=args_preview,
                truncated=truncated,
                total_bytes=total_bytes,
            ).model_dump(),
        )
        await self._broadcast(env)

    async def _emit_tool_finished(self, active_run: _ActiveRun, ev: ToolResultEvent) -> None:
        output_preview, truncated, total_bytes = truncate_utf8(
            ev.output, self._settings.limits.tool_output_max_bytes
        )
        env = await self._events.append(
            session_id=active_run.session_id,
            run_id=active_run.run_id,
            event_type="tool_call_finished",
            payload=ToolCallFinishedPayload(
                call_id=ev.call_id,
                status=ev.status,
                output_preview=output_preview,
                truncated=truncated,
                total_bytes=total_bytes,
            ).model_dump(),
        )
        await self._broadcast(env)

    async def _execute_run(
        self,
        *,
        active_run: _ActiveRun,
        session: SessionRecord,
        workspace_root,
        prompt: str,
    ) -> None:
        final_status: Literal["completed", "cancelled", "failed"] = "completed"
        try:
            ctx = RunContext(
                session_id=session.id,
                run_id=active_run.run_id,
                workspace_id=session.workspace_id,
                workspace_root=workspace_root,
                sdk_conversation_id=session.sdk_conversation_id,
                model=session.model,
                on_tool_started=lambda ev: self._emit_tool_started(active_run, ev),
                on_tool_finished=lambda ev: self._emit_tool_finished(active_run, ev),
                external_bound=session.external_bound,
                on_conversation_bound=lambda conv_id: self._bind_conversation(session.id, conv_id),
            )
            handle = await self._adapter.start_run(ctx, prompt)
            active_run.handle = handle
            if active_run.cancel_requested:
                await handle.cancel()

            async for event in handle.stream():
                if isinstance(event, ThoughtChunk):
                    await self._handle_stream_delta(
                        active_run,
                        block_type="thought",
                        step_index=event.step_index,
                        delta=event.text,
                    )
                elif isinstance(event, TextChunk):
                    await self._handle_stream_delta(
                        active_run,
                        block_type="text",
                        step_index=event.step_index,
                        delta=event.text,
                    )
                elif isinstance(event, ToolCallEvent):
                    await self._emit_tool_started(active_run, event)
                elif isinstance(event, ToolResultEvent):
                    await self._emit_tool_finished(active_run, event)

            if active_run.cancel_requested:
                final_status = "cancelled"
        except (AgentRunCancelledError, asyncio.CancelledError):
            final_status = "cancelled"
        except Exception as exc:
            final_status = "failed"
            err_env = await self._events.append(
                session_id=session.id,
                run_id=active_run.run_id,
                event_type="error",
                payload=WsErrorPayload(
                    code=ErrorCode.AGENT_RUNTIME_ERROR.value,
                    message=str(exc),
                    details={},
                ).model_dump(),
            )
            await self._broadcast(err_env)
        finally:
            try:
                await self._flush_open_blocks(active_run)
            except Exception:
                pass

            # Ensure no orphaned pending approval Futures survive run exit
            try:
                await self._approvals.cancel_pending_for_session(session.id)
            except Exception:
                pass

            changed_files_count = 0
            try:
                git_status = await self._git.get_status(session.workspace_id)
                changed_files_count = len(git_status.files)
            except Exception:
                changed_files_count = 0

            async with self._get_lock(session.id):
                if self._active_runs.get(session.id) is active_run:
                    self._active_runs.pop(session.id, None)
                if await self._sessions.get(session.id) is not None:
                    await self._sessions.update_run_state(session.id, "idle")
                    finished_env = await self._events.append(
                        session_id=session.id,
                        run_id=active_run.run_id,
                        event_type="run_finished",
                        payload=RunFinishedPayload(
                            status=final_status,
                            changed_files_count=changed_files_count,
                        ).model_dump(),
                    )
                    await self._broadcast(finished_env)
                    await self._broadcast_session_updated(session.id, run_id=active_run.run_id)

    async def cancel_run(
        self,
        session_id: str,
        *,
        run_id: str | None = None,
        wait: bool = False,
    ) -> bool:
        """Cancel an active run. Always resolves pending approval Futures FIRST (v1.1 Section 6.4 & 7.3)."""
        session = await self._sessions.get(session_id)
        if session is not None and session.source == "desktop":
            if session.read_only or not self._settings.desktop_control_enabled:
                raise BridgeError(
                    403,
                    ErrorCode.SESSION_READ_ONLY,
                    "桌面端同步记录为只读，无法停止运行。",
                    {"session_id": session_id, "source": session.source},
                )
            ctrl_res = await self._desktop_controller.stop(
                conversation_id=session.sdk_conversation_id,
                title=session.title,
            )
            if not ctrl_res.ok:
                raise ctrl_res.to_bridge_error()
            if self._desktop_watcher is not None:
                async with self._get_lock(session_id):
                    fresh = await self._sessions.get(session_id)
                    if fresh is not None:
                        await self._desktop_watcher.on_cancel_requested_locked(fresh)
            return True

        active = self._active_runs.get(session_id)
        if active is None:
            # Even if no run task is tracked, clean up any lingering pending approvals
            await self._approvals.cancel_pending_for_session(session_id)
            return False

        if run_id is not None and active.run_id != run_id:
            return False

        active.cancel_requested = True

        # STEP 1 (MANDATORY): Resolve all suspended PreToolCallDecideHook approval Futures first!
        await self._approvals.cancel_pending_for_session(session_id)

        # STEP 2: Signal SDK response.cancel()
        if active.handle is not None:
            try:
                await active.handle.cancel()
            except Exception:
                pass

        if wait and active.task is not None:
            try:
                await asyncio.wait_for(asyncio.shield(active.task), timeout=10.0)
            except (asyncio.TimeoutError, asyncio.CancelledError):
                active.task.cancel()
                try:
                    await active.task
                except Exception:
                    pass
        return True

    async def shutdown(self) -> None:
        if self._desktop_watcher is not None:
            await self._desktop_watcher.shutdown()
        for sid in list(self._active_runs.keys()):
            await self.cancel_run(sid, wait=True)
        await self._adapter.close_all()
