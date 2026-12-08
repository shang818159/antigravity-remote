"""Host-level realtime WebSocket endpoint (`/ws/v1/stream`) with session subscriptions & global events."""

from __future__ import annotations

import asyncio
import json
from dataclasses import dataclass, field

from fastapi import APIRouter, WebSocket, WebSocketDisconnect
from pydantic import TypeAdapter, ValidationError

from agy_bridge.api.deps import BridgeRuntime
from agy_bridge.schemas.common import BridgeError, ErrorCode, utc_now_iso
from agy_bridge.schemas.ws_events import (
    GLOBAL_EVENT_TYPES,
    ApproveToolMessage,
    CancelRunMessage,
    ClientWsMessage,
    SendPromptMessage,
    SubscribeSessionMessage,
    SyncCompletePayload,
    UnsubscribeSessionMessage,
    WsEnvelope,
    WsErrorPayload,
)

router = APIRouter(tags=["ws"])

_client_msg_adapter: TypeAdapter[ClientWsMessage] = TypeAdapter(ClientWsMessage)


@dataclass(eq=False)
class _ClientConnection:
    websocket: WebSocket
    device_id: str
    subscriptions: set[str] = field(default_factory=set)
    send_lock: asyncio.Lock = field(default_factory=asyncio.Lock)

    async def send_envelope(self, envelope: WsEnvelope) -> None:
        async with self.send_lock:
            await self.websocket.send_text(envelope.model_dump_json())


class ConnectionHub:
    """Manages active host-level WebSocket connections and routes global vs session-scoped events."""

    def __init__(self) -> None:
        self._connections: set[_ClientConnection] = set()
        self._lock = asyncio.Lock()

    async def register(self, conn: _ClientConnection) -> None:
        async with self._lock:
            self._connections.add(conn)

    def unregister_sync(self, conn: _ClientConnection) -> None:
        self._connections.discard(conn)

    async def unregister(self, conn: _ClientConnection) -> None:
        async with self._lock:
            self._connections.discard(conn)

    def subscriber_count(self, session_id: str) -> int:
        return sum(1 for conn in self._connections if session_id in conn.subscriptions)

    async def broadcast(self, envelope: WsEnvelope) -> None:
        async with self._lock:
            targets = list(self._connections)

        is_global = envelope.type in GLOBAL_EVENT_TYPES
        dead: list[_ClientConnection] = []

        for conn in targets:
            if not is_global:
                if envelope.session_id is None or envelope.session_id not in conn.subscriptions:
                    continue
            try:
                await conn.send_envelope(envelope)
            except Exception:
                dead.append(conn)

        if dead:
            async with self._lock:
                for conn in dead:
                    self._connections.discard(conn)


async def _send_ws_error(
    conn: _ClientConnection,
    *,
    code: str,
    message: str,
    details: dict | None = None,
    session_id: str | None = None,
) -> None:
    await conn.send_envelope(
        WsEnvelope(
            seq=None,
            session_id=session_id,
            run_id=None,
            timestamp=utc_now_iso(),
            type="error",
            payload=WsErrorPayload(
                code=code,
                message=message,
                details=details or {},
            ).model_dump(),
        )
    )


@router.websocket("/ws/v1/stream")
async def host_stream_ws(websocket: WebSocket) -> None:
    runtime: BridgeRuntime = websocket.app.state.runtime
    hub: ConnectionHub = runtime.ws_hub  # type: ignore[assignment]

    # Mandatory Bearer token via HTTP header only (NEVER URL query param per v1.1 Section 4.3)
    auth_header = websocket.headers.get("authorization")
    try:
        device = await runtime.token_service.verify_authorization(auth_header)
    except BridgeError:
        await websocket.close(code=4401, reason="UNAUTHORIZED")
        return

    await websocket.accept()
    conn = _ClientConnection(websocket=websocket, device_id=device.id)
    await hub.register(conn)

    try:
        while True:
            raw_text = await websocket.receive_text()
            try:
                raw_obj = json.loads(raw_text)
                msg = _client_msg_adapter.validate_python(raw_obj)
            except (json.JSONDecodeError, ValidationError) as exc:
                await _send_ws_error(
                    conn,
                    code=ErrorCode.BAD_REQUEST.value,
                    message="Invalid WebSocket message payload",
                    details={"reason": str(exc)},
                )
                continue

            if isinstance(msg, SubscribeSessionMessage):
                try:
                    await runtime.session_manager.ensure_history_hydrated(msg.session_id)
                    session = await runtime.session_manager.get_session(msg.session_id)
                except BridgeError as err:
                    await _send_ws_error(
                        conn,
                        code=err.code,
                        message=err.message,
                        details=err.details,
                        session_id=msg.session_id,
                    )
                    continue

                conn.subscriptions.add(msg.session_id)
                replay_limit = runtime.settings.limits.ws_replay_limit
                events, has_more, latest_seq = await runtime.event_repo.list_after(
                    msg.session_id,
                    after_seq=msg.last_seq,
                    limit=replay_limit,
                )
                for ev in events:
                    await conn.send_envelope(ev)

                active_streams = runtime.session_manager.get_active_streams_snapshot(msg.session_id)
                sync_payload = SyncCompletePayload(
                    latest_seq=latest_seq,
                    truncated=has_more,
                    run_state=session.run_state,  # type: ignore[arg-type]
                    active_streams=active_streams,
                ).model_dump()
                await conn.send_envelope(
                    WsEnvelope(
                        seq=None,
                        session_id=msg.session_id,
                        run_id=None,
                        timestamp=utc_now_iso(),
                        type="sync_complete",
                        payload=sync_payload,
                    )
                )
                await runtime.session_manager.notify_subscribers_changed(
                    msg.session_id,
                    hub.subscriber_count(msg.session_id),
                )

            elif isinstance(msg, UnsubscribeSessionMessage):
                conn.subscriptions.discard(msg.session_id)
                runtime.session_manager.notify_subscribers_decreased_sync(
                    msg.session_id,
                    hub.subscriber_count(msg.session_id),
                )

            elif isinstance(msg, SendPromptMessage):
                try:
                    await runtime.session_manager.send_prompt(
                        session_id=msg.session_id,
                        client_msg_id=msg.client_msg_id,
                        text=msg.text,
                    )
                except BridgeError as err:
                    await _send_ws_error(
                        conn,
                        code=err.code,
                        message=err.message,
                        details=err.details,
                        session_id=msg.session_id,
                    )

            elif isinstance(msg, CancelRunMessage):
                try:
                    await runtime.session_manager.get_session(msg.session_id)
                    await runtime.session_manager.cancel_run(
                        msg.session_id,
                        run_id=msg.run_id,
                        wait=False,
                    )
                except BridgeError as err:
                    await _send_ws_error(
                        conn,
                        code=err.code,
                        message=err.message,
                        details=err.details,
                        session_id=msg.session_id,
                    )

            elif isinstance(msg, ApproveToolMessage):
                try:
                    await runtime.approval_manager.resolve(
                        approval_id=msg.approval_id,
                        decision=msg.decision,
                        resolved_by=device.id,
                    )
                except BridgeError as err:
                    await _send_ws_error(
                        conn,
                        code=err.code,
                        message=err.message,
                        details=err.details,
                    )
    except WebSocketDisconnect:
        pass
    finally:
        old_subs = set(conn.subscriptions)
        hub.unregister_sync(conn)
        for sid in old_subs:
            runtime.session_manager.notify_subscribers_decreased_sync(
                sid,
                hub.subscriber_count(sid),
            )
