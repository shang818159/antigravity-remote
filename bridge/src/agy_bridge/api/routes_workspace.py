"""Workspace listing and read-only Git status / lazy per-file diff routes."""

from __future__ import annotations

from typing import Annotated

from fastapi import APIRouter, Depends, Query

from agy_bridge.api.deps import BridgeRuntime, get_runtime, require_authenticated_device
from agy_bridge.schemas.rest import (
    GitDiffResponse,
    GitStatusResponse,
    WorkspaceListResponse,
    WorkspaceSummary,
)
from agy_bridge.storage.repositories import DeviceRecord

router = APIRouter(prefix="/api/v1/workspaces", tags=["workspaces"])


@router.get("", response_model=WorkspaceListResponse)
async def list_workspaces(
    runtime: Annotated[BridgeRuntime, Depends(get_runtime)],
    _device: Annotated[DeviceRecord, Depends(require_authenticated_device)],
) -> WorkspaceListResponse:
    summaries: list[WorkspaceSummary] = []
    for ws in runtime.workspace_registry.list_workspaces():
        is_repo = await runtime.git_service.is_git_repo(ws)
        branch: str | None = None
        changed_count = 0
        if is_repo:
            status = await runtime.git_service.get_status(ws.id)
            branch = status.branch or None
            changed_count = len(status.files)
        summaries.append(
            WorkspaceSummary(
                id=ws.id,
                name=ws.name,
                root_path=str(ws.root_path),
                is_git_repo=is_repo,
                git_branch=branch,
                changed_files_count=changed_count,
            )
        )
    return WorkspaceListResponse(workspaces=summaries)


@router.get("/{ws_id}/git/status", response_model=GitStatusResponse)
async def get_git_status(
    ws_id: str,
    runtime: Annotated[BridgeRuntime, Depends(get_runtime)],
    _device: Annotated[DeviceRecord, Depends(require_authenticated_device)],
) -> GitStatusResponse:
    return await runtime.git_service.get_status(ws_id)


@router.get("/{ws_id}/git/diff", response_model=GitDiffResponse)
async def get_git_diff(
    ws_id: str,
    runtime: Annotated[BridgeRuntime, Depends(get_runtime)],
    _device: Annotated[DeviceRecord, Depends(require_authenticated_device)],
    path: Annotated[str, Query(min_length=1)],
    max_bytes: Annotated[int | None, Query(ge=1024, le=262_144)] = None,
) -> GitDiffResponse:
    return await runtime.git_service.get_diff(ws_id, path, max_bytes=max_bytes)
