"""FastAPI shared dependencies (runtime container access & Bearer token auth)."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Annotated

from fastapi import Depends, Header, Request

from agy_bridge.agent.approval import ApprovalManager
from agy_bridge.agent.base import AgentAdapter
from agy_bridge.agent.session_manager import SessionManager
from agy_bridge.agent.usage_service import UsageService
from agy_bridge.auth.pairing import PairingManager
from agy_bridge.auth.tls import TlsMaterial
from agy_bridge.auth.token import TokenService
from agy_bridge.config import BridgeSettings
from agy_bridge.storage.db import Database
from agy_bridge.storage.repositories import (
    ApprovalRepository,
    DeviceRecord,
    DeviceRepository,
    EventRepository,
    SessionRepository,
)
from agy_bridge.workspace.desktop_controller import DesktopController
from agy_bridge.workspace.desktop_reader import DesktopConversationReader
from agy_bridge.workspace.git_service import GitService
from agy_bridge.workspace.registry import WorkspaceRegistry


@dataclass
class BridgeRuntime:
    settings: BridgeSettings
    tls: TlsMaterial | None
    db: Database
    device_repo: DeviceRepository
    session_repo: SessionRepository
    event_repo: EventRepository
    approval_repo: ApprovalRepository
    token_service: TokenService
    pairing_manager: PairingManager
    workspace_registry: WorkspaceRegistry
    git_service: GitService
    approval_manager: ApprovalManager
    adapter: AgentAdapter
    session_manager: SessionManager
    ws_hub: object  # ConnectionHub (defined in ws_stream.py)
    desktop_reader: DesktopConversationReader
    desktop_controller: DesktopController
    usage_service: UsageService


def get_runtime(request: Request) -> BridgeRuntime:
    return request.app.state.runtime


async def require_authenticated_device(
    runtime: Annotated[BridgeRuntime, Depends(get_runtime)],
    authorization: Annotated[str | None, Header()] = None,
) -> DeviceRecord:
    return await runtime.token_service.verify_authorization(authorization)


get_current_device = require_authenticated_device
