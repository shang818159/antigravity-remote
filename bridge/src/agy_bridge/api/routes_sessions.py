"""Session CRUD, paginated event history, and REST approval resolution routes."""

from __future__ import annotations

from typing import Annotated

from fastapi import APIRouter, Depends, Query, status

from agy_bridge.api.deps import BridgeRuntime, get_runtime, require_authenticated_device
from agy_bridge.schemas.rest import (
    CreateSessionRequest,
    DeleteSessionResponse,
    ResolveApprovalRequest,
    ResolveApprovalResponse,
    SessionDto,
    SessionEventsResponse,
    SessionListResponse,
)
from agy_bridge.storage.repositories import DeviceRecord, SessionRecord

router = APIRouter(prefix="/api/v1", tags=["sessions"])


def _to_session_dto(rec: SessionRecord) -> SessionDto:
    return SessionDto(
        session_id=rec.id,
        workspace_id=rec.workspace_id,
        title=rec.title,
        model=rec.model,
        run_state=rec.run_state,  # type: ignore[arg-type]
        last_seq=rec.last_seq,
        pending_approvals=rec.pending_approvals,
        created_at=rec.created_at,
        updated_at=rec.updated_at,
        source=rec.source,  # type: ignore[arg-type]
        read_only=rec.read_only,
    )


@router.get("/sessions", response_model=SessionListResponse)
async def list_sessions(
    runtime: Annotated[BridgeRuntime, Depends(get_runtime)],
    _device: Annotated[DeviceRecord, Depends(require_authenticated_device)],
    workspace_id: Annotated[str | None, Query()] = None,
    limit: Annotated[int, Query(ge=1, le=200)] = 20,
    include_archived: Annotated[bool, Query()] = False,
) -> SessionListResponse:
    # Treat empty query param `?workspace_id=` as unfiltered
    ws_filter = workspace_id if workspace_id else None
    records = await runtime.session_manager.list_sessions(
        workspace_id=ws_filter,
        limit=limit,
        include_archived=include_archived,
    )
    return SessionListResponse(sessions=[_to_session_dto(r) for r in records])


@router.post("/sessions", response_model=SessionDto, status_code=status.HTTP_201_CREATED)
async def create_session(
    body: CreateSessionRequest,
    runtime: Annotated[BridgeRuntime, Depends(get_runtime)],
    _device: Annotated[DeviceRecord, Depends(require_authenticated_device)],
) -> SessionDto:
    rec = await runtime.session_manager.create_session(
        workspace_id=body.workspace_id,
        title=body.title,
        model=body.model,
    )
    return _to_session_dto(rec)


@router.get("/sessions/{session_id}", response_model=SessionDto)
async def get_session(
    session_id: str,
    runtime: Annotated[BridgeRuntime, Depends(get_runtime)],
    _device: Annotated[DeviceRecord, Depends(require_authenticated_device)],
) -> SessionDto:
    rec = await runtime.session_manager.get_session(session_id)
    return _to_session_dto(rec)


@router.delete("/sessions/{session_id}", response_model=DeleteSessionResponse)
async def delete_session(
    session_id: str,
    runtime: Annotated[BridgeRuntime, Depends(get_runtime)],
    _device: Annotated[DeviceRecord, Depends(require_authenticated_device)],
) -> DeleteSessionResponse:
    await runtime.session_manager.delete_session(session_id)
    return DeleteSessionResponse(session_id=session_id, deleted=True)


@router.get("/sessions/{session_id}/events", response_model=SessionEventsResponse)
async def get_session_events(
    session_id: str,
    runtime: Annotated[BridgeRuntime, Depends(get_runtime)],
    _device: Annotated[DeviceRecord, Depends(require_authenticated_device)],
    after_seq: Annotated[int, Query(ge=0)] = 0,
    limit: Annotated[int, Query(ge=1, le=500)] = 200,
) -> SessionEventsResponse:
    await runtime.session_manager.get_session(session_id)
    await runtime.session_manager.ensure_history_hydrated(session_id)
    events, has_more, latest_seq = await runtime.event_repo.list_after(
        session_id,
        after_seq=after_seq,
        limit=limit,
    )
    return SessionEventsResponse(
        session_id=session_id,
        events=events,
        has_more=has_more,
        latest_seq=latest_seq,
    )


@router.post("/approvals/{approval_id}/resolve", response_model=ResolveApprovalResponse)
async def resolve_approval(
    approval_id: str,
    body: ResolveApprovalRequest,
    runtime: Annotated[BridgeRuntime, Depends(get_runtime)],
    device: Annotated[DeviceRecord, Depends(require_authenticated_device)],
) -> ResolveApprovalResponse:
    record = await runtime.approval_manager.resolve(
        approval_id=approval_id,
        decision=body.decision,
        resolved_by=device.id,
    )
    return ResolveApprovalResponse(
        approval_id=record.id,
        status="resolved",
        decision=record.decision,  # type: ignore[arg-type]
        resolved_by=record.resolved_by or device.id,
        resolved_at=record.resolved_at or "",
    )
