"""FastAPI application assembly, strict CORS policy, lifespan management, and error handling."""

from __future__ import annotations

from collections.abc import AsyncIterator
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse

from agy_bridge import __version__
from agy_bridge.agent.agy_acp_adapter import AgyAcpAdapter
from agy_bridge.agent.approval import ApprovalManager
from agy_bridge.agent.base import AgentAdapter, MockAgentAdapter
from agy_bridge.agent.sdk_adapter import SdkAgentAdapter
from agy_bridge.agent.session_manager import SessionManager
from agy_bridge.agent.usage_service import UsageService
from agy_bridge.api.deps import BridgeRuntime
from agy_bridge.api.routes_auth import router as auth_router
from agy_bridge.api.routes_dashboard import router as dashboard_router
from agy_bridge.api.routes_sessions import router as sessions_router
from agy_bridge.api.routes_workspace import router as workspace_router
from agy_bridge.api.ws_stream import ConnectionHub, router as ws_router
from agy_bridge.auth.pairing import PairingManager
from agy_bridge.auth.tls import TlsMaterial, discover_endpoints, ensure_tls_certificate
from agy_bridge.auth.token import TokenService
from agy_bridge.config import BridgeSettings
from agy_bridge.schemas.common import BridgeError, ErrorCode, ErrorDetail, ErrorResponse
from agy_bridge.storage.db import Database
from agy_bridge.storage.repositories import (
    ApprovalRepository,
    DeviceRepository,
    EventRepository,
    SessionRepository,
)
from agy_bridge.workspace.desktop_controller import DesktopController
from agy_bridge.workspace.desktop_reader import DesktopConversationReader
from agy_bridge.workspace.git_service import GitService
from agy_bridge.workspace.registry import WorkspaceRegistry


def create_app(
    settings: BridgeSettings,
    *,
    adapter_override: AgentAdapter | None = None,
    desktop_controller_override: DesktopController | None = None,
    issue_initial_pair_code: bool = True,
) -> FastAPI:
    """Create and wire the complete Antigravity Remote Bridge FastAPI application."""
    tls_material: TlsMaterial | None = None
    if settings.tls.enabled:
        tls_material = ensure_tls_certificate(
            settings.tls.cert_path,
            settings.tls.key_path,
            host_name=settings.host_name,
            extra_san_ips=settings.tls.extra_san_ips,
            extra_san_dns=settings.tls.extra_san_dns,
        )

    endpoints = discover_endpoints(settings.port, settings.advertised_endpoints)
    cert_sha256 = tls_material.cert_sha256 if tls_material else ""

    db = Database(settings.resolved_db_path)
    device_repo = DeviceRepository(db)
    session_repo = SessionRepository(db)
    event_repo = EventRepository(db)
    approval_repo = ApprovalRepository(db)

    token_service = TokenService(device_repo)
    pairing_manager = PairingManager(
        host_name=settings.host_name,
        endpoints=endpoints,
        cert_sha256=cert_sha256,
        ttl_seconds=settings.pairing.ttl_seconds,
        max_failed_attempts=settings.pairing.max_failed_attempts,
        rate_limit_per_minute=settings.pairing.rate_limit_per_minute,
    )
    if issue_initial_pair_code:
        pairing_manager.issue_new_code()

    ws_hub = ConnectionHub()
    workspace_registry = WorkspaceRegistry(settings.workspaces)
    git_service = GitService(
        workspace_registry,
        default_max_bytes=settings.limits.git_diff_max_bytes,
    )
    approval_manager = ApprovalManager(
        approval_repo=approval_repo,
        session_repo=session_repo,
        event_repo=event_repo,
        broadcast=ws_hub.broadcast,
    )

    if adapter_override is not None:
        adapter: AgentAdapter = adapter_override
    elif settings.sdk.adapter == "mock":
        adapter = MockAgentAdapter(
            approval_manager=approval_manager,
            readonly_allowlist=settings.approval.readonly_tool_allowlist,
            approval_timeout=settings.approval.timeout_seconds,
            args_max_bytes=settings.limits.tool_args_max_bytes,
            output_max_bytes=settings.limits.tool_output_max_bytes,
        )
    elif settings.sdk.adapter == "agy_acp":
        adapter = AgyAcpAdapter(
            settings=settings,
            approval_manager=approval_manager,
        )
    else:
        adapter = SdkAgentAdapter(
            settings=settings,
            approval_manager=approval_manager,
        )

    desktop_reader = DesktopConversationReader(settings.desktop_antigravity_dir)
    desktop_controller = desktop_controller_override or DesktopController(
        enabled=settings.desktop_control_enabled
    )
    usage_service = UsageService(
        settings=settings,
        session_repo=session_repo,
        event_repo=event_repo,
        approval_repo=approval_repo,
        workspace_registry=workspace_registry,
        desktop_reader=desktop_reader,
    )

    session_manager = SessionManager(
        settings=settings,
        session_repo=session_repo,
        event_repo=event_repo,
        approval_manager=approval_manager,
        workspace_registry=workspace_registry,
        git_service=git_service,
        adapter=adapter,
        broadcast=ws_hub.broadcast,
        desktop_reader=desktop_reader,
        desktop_controller=desktop_controller,
    )

    runtime = BridgeRuntime(
        settings=settings,
        tls=tls_material,
        db=db,
        device_repo=device_repo,
        session_repo=session_repo,
        event_repo=event_repo,
        approval_repo=approval_repo,
        token_service=token_service,
        pairing_manager=pairing_manager,
        workspace_registry=workspace_registry,
        git_service=git_service,
        approval_manager=approval_manager,
        adapter=adapter,
        session_manager=session_manager,
        ws_hub=ws_hub,
        desktop_reader=desktop_reader,
        desktop_controller=desktop_controller,
        usage_service=usage_service,
    )

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        await db.connect()
        await session_repo.recover_stale_state()
        try:
            yield
        finally:
            await session_manager.shutdown()
            await db.close()

    app = FastAPI(
        title="Antigravity Remote Bridge",
        version=__version__,
        lifespan=lifespan,
    )
    app.state.runtime = runtime

    # CORS Hardening (v1.1 Section 4.3): NEVER allow wildcard "*"; disabled unless explicitly configured.
    if settings.cors_allowed_origins:
        app.add_middleware(
            CORSMiddleware,
            allow_origins=list(settings.cors_allowed_origins),
            allow_credentials=True,
            allow_methods=["GET", "POST", "DELETE", "OPTIONS"],
            allow_headers=["Authorization", "Content-Type"],
        )

    @app.exception_handler(BridgeError)
    async def bridge_error_handler(_request: Request, exc: BridgeError) -> JSONResponse:
        return JSONResponse(
            status_code=exc.status_code,
            content=exc.to_response().model_dump(),
        )

    @app.exception_handler(RequestValidationError)
    async def validation_error_handler(
        request: Request, exc: RequestValidationError
    ) -> JSONResponse:
        errors = exc.errors()
        print(
            f"[422 ValidationError] {request.method} {request.url.path} "
            f"content-type={request.headers.get('content-type')} errors={errors}",
            flush=True,
        )
        summary = "; ".join(
            f"{'.'.join(str(p) for p in e.get('loc', []))}: {e.get('msg', '')}"
            for e in errors[:3]
        )
        err = ErrorResponse(
            error=ErrorDetail(
                code=ErrorCode.BAD_REQUEST.value,
                message=f"Request validation failed ({summary})" if summary else "Request validation failed",
                details={"errors": errors},
            )
        )
        return JSONResponse(status_code=422, content=err.model_dump())

    @app.exception_handler(Exception)
    async def unhandled_error_handler(_request: Request, exc: Exception) -> JSONResponse:
        err = ErrorResponse(
            error=ErrorDetail(
                code=ErrorCode.AGENT_RUNTIME_ERROR.value,
                message=str(exc) or "Internal bridge error",
                details={},
            )
        )
        return JSONResponse(status_code=500, content=err.model_dump())

    app.include_router(auth_router)
    app.include_router(dashboard_router)
    app.include_router(workspace_router)
    app.include_router(sessions_router)
    app.include_router(ws_router)
    return app
