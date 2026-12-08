"""Tool approval manager with asyncio.Lock, atomic SQLite resolution, expiry, and cancel cleanup."""

from __future__ import annotations

import asyncio
import datetime
import uuid
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from typing import Literal

from agy_bridge.schemas.common import BridgeError, ErrorCode, utc_now_iso
from agy_bridge.schemas.ws_events import (
    ApprovalRequiredPayload,
    ApprovalResolvedPayload,
    SessionUpdatedPayload,
    WsEnvelope,
)
from agy_bridge.storage.repositories import (
    ApprovalRecord,
    ApprovalRepository,
    EventRepository,
    SessionRepository,
)


BroadcastFn = Callable[[WsEnvelope], Awaitable[None]]


@dataclass(slots=True)
class ApprovalOutcome:
    allow: bool
    decision: Literal["allow", "deny", "expired", "cancelled"]
    message: str


@dataclass(slots=True)
class _PendingApproval:
    approval_id: str
    session_id: str
    run_id: str | None
    future: asyncio.Future[ApprovalOutcome]


class ApprovalManager:
    """Shared single entry point for WS approve_tool, REST resolve, timeout expiry, and cancel."""

    def __init__(
        self,
        *,
        approval_repo: ApprovalRepository,
        session_repo: SessionRepository,
        event_repo: EventRepository,
        broadcast: BroadcastFn,
    ) -> None:
        self._approvals = approval_repo
        self._sessions = session_repo
        self._events = event_repo
        self._broadcast = broadcast
        self._lock = asyncio.Lock()
        self._pending: dict[str, _PendingApproval] = {}

    @property
    def pending_count(self) -> int:
        return len(self._pending)

    def has_pending_future(self, approval_id: str) -> bool:
        return approval_id in self._pending

    async def _broadcast_session_updated(self, session_id: str, run_id: str | None = None) -> None:
        session = await self._sessions.get(session_id)
        if session is None:
            return
        payload = SessionUpdatedPayload(
            run_state=session.run_state,  # type: ignore[arg-type]
            last_seq=session.last_seq,
            pending_approvals=session.pending_approvals,
            updated_at=session.updated_at,
        ).model_dump()
        await self._broadcast(
            WsEnvelope(
                seq=None,
                session_id=session_id,
                run_id=run_id,
                timestamp=utc_now_iso(),
                type="session_updated",
                payload=payload,
            )
        )

    async def request_approval(
        self,
        *,
        session_id: str,
        run_id: str | None,
        call_id: str,
        tool: str,
        summary: str,
        args_preview: str,
        risk: Literal["low", "medium", "high"] = "high",
        timeout_seconds: float = 300.0,
    ) -> ApprovalOutcome:
        """Create a pending approval, broadcast globally, and suspend until resolved/expired/cancelled."""
        approval_id = f"apr_{uuid.uuid4().hex[:16]}"
        expires_dt = datetime.datetime.now(datetime.timezone.utc) + datetime.timedelta(
            seconds=timeout_seconds
        )
        expires_at = expires_dt.isoformat(timespec="seconds").replace("+00:00", "Z")

        loop = asyncio.get_running_loop()
        future: asyncio.Future[ApprovalOutcome] = loop.create_future()

        async with self._lock:
            await self._approvals.create(
                approval_id=approval_id,
                session_id=session_id,
                run_id=run_id,
                call_id=call_id,
                tool=tool,
                summary=summary,
                args_preview=args_preview,
                risk=risk,
                expires_at=expires_at,
            )
            self._pending[approval_id] = _PendingApproval(
                approval_id=approval_id,
                session_id=session_id,
                run_id=run_id,
                future=future,
            )
            await self._sessions.update_run_state(session_id, "waiting_approval")
            env = await self._events.append(
                session_id=session_id,
                run_id=run_id,
                event_type="approval_required",
                payload=ApprovalRequiredPayload(
                    approval_id=approval_id,
                    call_id=call_id,
                    tool=tool,
                    summary=summary,
                    args_preview=args_preview,
                    risk=risk,
                    expires_at=expires_at,
                ).model_dump(),
            )

        await self._broadcast(env)
        await self._broadcast_session_updated(session_id, run_id=run_id)

        try:
            return await asyncio.wait_for(asyncio.shield(future), timeout=timeout_seconds)
        except asyncio.TimeoutError:
            await self.expire(approval_id)
            if future.done() and not future.cancelled():
                return future.result()
            return ApprovalOutcome(
                allow=False,
                decision="expired",
                message="Approval expired",
            )
        finally:
            async with self._lock:
                self._pending.pop(approval_id, None)

    async def resolve(
        self,
        *,
        approval_id: str,
        decision: Literal["allow", "deny"],
        resolved_by: str,
    ) -> ApprovalRecord:
        """Resolve a pending approval atomically; raises 404 or 409 on conflict."""
        env: WsEnvelope | None = None
        session_id: str | None = None
        run_id: str | None = None

        async with self._lock:
            existing = await self._approvals.get(approval_id)
            if existing is None:
                raise BridgeError(
                    404,
                    ErrorCode.APPROVAL_NOT_FOUND,
                    f"Approval not found: {approval_id}",
                    {"approval_id": approval_id},
                )

            changed, current = await self._approvals.resolve_atomic(
                approval_id=approval_id,
                status="resolved",
                decision=decision,
                resolved_by=resolved_by,
            )
            if not changed or current is None:
                raise BridgeError(
                    409,
                    ErrorCode.APPROVAL_ALREADY_RESOLVED,
                    "Approval request has already been resolved or expired",
                    {
                        "approval_id": approval_id,
                        "current_status": current.status if current else existing.status,
                    },
                )

            session_id = current.session_id
            run_id = current.run_id
            pending = self._pending.pop(approval_id, None)
            if pending is not None and not pending.future.done():
                pending.future.set_result(
                    ApprovalOutcome(
                        allow=(decision == "allow"),
                        decision=decision,
                        message="Approved" if decision == "allow" else "Denied by user",
                    )
                )

            # Transition session back to running if no other pending approvals remain
            session = await self._sessions.get(session_id)
            if session is not None and session.run_state == "waiting_approval" and session.pending_approvals == 0:
                await self._sessions.update_run_state(session_id, "running")

            env = await self._events.append(
                session_id=session_id,
                run_id=run_id,
                event_type="approval_resolved",
                payload=ApprovalResolvedPayload(
                    approval_id=approval_id,
                    decision=decision,
                    resolved_by=resolved_by,
                ).model_dump(),
            )

        if env is not None:
            await self._broadcast(env)
        if session_id is not None:
            await self._broadcast_session_updated(session_id, run_id=run_id)
        return current

    async def expire(self, approval_id: str) -> bool:
        """Expire a pending approval on timeout; broadcasts approval_resolved(expired, system)."""
        env: WsEnvelope | None = None
        session_id: str | None = None
        run_id: str | None = None

        async with self._lock:
            changed, current = await self._approvals.resolve_atomic(
                approval_id=approval_id,
                status="expired",
                decision="expired",
                resolved_by="system",
            )
            pending = self._pending.pop(approval_id, None)
            if pending is not None and not pending.future.done():
                pending.future.set_result(
                    ApprovalOutcome(
                        allow=False,
                        decision="expired",
                        message="Approval expired",
                    )
                )
            if not changed or current is None:
                return False

            session_id = current.session_id
            run_id = current.run_id
            session = await self._sessions.get(session_id)
            if session is not None and session.run_state == "waiting_approval" and session.pending_approvals == 0:
                await self._sessions.update_run_state(session_id, "running")

            env = await self._events.append(
                session_id=session_id,
                run_id=run_id,
                event_type="approval_resolved",
                payload=ApprovalResolvedPayload(
                    approval_id=approval_id,
                    decision="expired",
                    resolved_by="system",
                ).model_dump(),
            )

        if env is not None:
            await self._broadcast(env)
        if session_id is not None:
            await self._broadcast_session_updated(session_id, run_id=run_id)
        return True

    async def cancel_pending_for_session(self, session_id: str) -> list[str]:
        """Explicitly cancel and release all pending approval Futures for a session.

        Mandatory before calling `await response.cancel()` per protocol v1.1 Section 6.4 & 7.3
        to prevent leaked PreToolCallDecideHook coroutines.
        """
        cancelled_ids: list[str] = []
        envelopes: list[WsEnvelope] = []
        last_run_id: str | None = None

        async with self._lock:
            db_pending = await self._approvals.list_pending_for_session(session_id)
            candidate_ids = {rec.id for rec in db_pending}
            for aid, pend in list(self._pending.items()):
                if pend.session_id == session_id:
                    candidate_ids.add(aid)

            for aid in sorted(candidate_ids):
                changed, current = await self._approvals.resolve_atomic(
                    approval_id=aid,
                    status="cancelled",
                    decision="cancelled",
                    resolved_by="system",
                )
                pending = self._pending.pop(aid, None)
                if pending is not None and not pending.future.done():
                    pending.future.set_result(
                        ApprovalOutcome(
                            allow=False,
                            decision="cancelled",
                            message="Run cancelled",
                        )
                    )
                if changed and current is not None:
                    cancelled_ids.append(aid)
                    last_run_id = current.run_id
                    env = await self._events.append(
                        session_id=session_id,
                        run_id=current.run_id,
                        event_type="approval_resolved",
                        payload=ApprovalResolvedPayload(
                            approval_id=aid,
                            decision="cancelled",
                            resolved_by="system",
                        ).model_dump(),
                    )
                    envelopes.append(env)

        for env in envelopes:
            await self._broadcast(env)
        if cancelled_ids:
            await self._broadcast_session_updated(session_id, run_id=last_run_id)
        return cancelled_ids
