"""Dashboard REST route (`GET /api/v1/dashboard`) serving real quotas, models, 26w heatmap & stats."""

from __future__ import annotations

from typing import Annotated, Literal

from fastapi import APIRouter, Depends, Query

from agy_bridge.api.deps import BridgeRuntime, get_current_device, get_runtime
from agy_bridge.schemas.rest import DashboardResponse
from agy_bridge.storage.repositories import DeviceRecord

router = APIRouter(prefix="/api/v1", tags=["dashboard"])


@router.get("/dashboard", response_model=DashboardResponse)
async def get_dashboard(
    runtime: Annotated[BridgeRuntime, Depends(get_runtime)],
    _device: Annotated[DeviceRecord, Depends(get_current_device)],
    time_range: Annotated[Literal["all", "30d", "7d"], Query(alias="range")] = "all",
    workspace_id: Annotated[str | None, Query()] = None,
    include_archived: Annotated[bool, Query()] = False,
) -> DashboardResponse:
    ws_filter = workspace_id if workspace_id else None
    return await runtime.usage_service.build_dashboard(
        adapter_label=runtime.adapter.status_label,
        active_runs=runtime.session_manager.active_run_count,
        time_range=time_range,
        workspace_id=ws_filter,
        include_archived=include_archived,
    )
