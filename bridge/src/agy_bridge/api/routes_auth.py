"""Health check and device pairing routes (`/api/v1/health`, `/api/v1/pair`)."""

from __future__ import annotations

from typing import Annotated

from fastapi import APIRouter, Depends, Request

from agy_bridge import __version__
from agy_bridge.api.deps import BridgeRuntime, get_runtime
from agy_bridge.schemas.rest import HealthResponse, PairRequest, PairResponse

router = APIRouter(prefix="/api/v1", tags=["auth"])


@router.get("/health", response_model=HealthResponse)
async def health_check(
    runtime: Annotated[BridgeRuntime, Depends(get_runtime)],
) -> HealthResponse:
    return HealthResponse(
        status="ok",
        bridge_version=__version__,
        host_name=runtime.settings.host_name,
        sdk_status=runtime.adapter.status_label,
        cert_sha256=runtime.tls.cert_sha256 if runtime.tls else None,
    )


@router.post("/pair", response_model=PairResponse)
async def pair_device(
    body: PairRequest,
    request: Request,
    runtime: Annotated[BridgeRuntime, Depends(get_runtime)],
) -> PairResponse:
    client_ip = request.client.host if request.client else "unknown"
    await runtime.pairing_manager.verify_and_consume(body.pair_code, client_ip=client_ip)
    device, access_token = await runtime.token_service.issue_device_token(
        device_name=body.device_name,
        platform=body.platform,
    )
    return PairResponse(
        device_id=device.id,
        access_token=access_token,
        host_name=runtime.settings.host_name,
        bridge_version=__version__,
    )
