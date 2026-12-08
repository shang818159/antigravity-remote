"""REST request and response Pydantic schemas aligned with protocol v1.1 Section 4 & 5."""

from __future__ import annotations

from typing import Literal

from pydantic import BaseModel, Field

from agy_bridge.schemas.ws_events import WsEnvelope


# ---------------------------------------------------------------------------
# Pairing & Health
# ---------------------------------------------------------------------------


class HealthResponse(BaseModel):
    status: Literal["ok"] = "ok"
    bridge_version: str
    host_name: str
    sdk_status: str
    cert_sha256: str | None = None


class PairingQrPayload(BaseModel):
    v: int = 1
    host_name: str
    endpoints: list[str]
    cert_sha256: str
    pair_code: str
    expires_at: str


class PairRequest(BaseModel):
    pair_code: str = Field(..., min_length=4, max_length=64)
    device_name: str = Field(..., min_length=1, max_length=128)
    platform: str = Field(default="android", min_length=1, max_length=32)


class PairResponse(BaseModel):
    device_id: str
    access_token: str
    host_name: str
    bridge_version: str


# ---------------------------------------------------------------------------
# Workspaces & Git
# ---------------------------------------------------------------------------


class WorkspaceSummary(BaseModel):
    id: str
    name: str
    root_path: str
    is_git_repo: bool = False
    git_branch: str | None = None
    changed_files_count: int = 0


class WorkspaceListResponse(BaseModel):
    workspaces: list[WorkspaceSummary]


class GitFileStatus(BaseModel):
    path: str
    status: str
    additions: int = 0
    deletions: int = 0
    is_binary: bool = False


class GitStatusResponse(BaseModel):
    workspace_id: str
    branch: str
    ahead: int = 0
    behind: int = 0
    files: list[GitFileStatus] = Field(default_factory=list)


class GitDiffResponse(BaseModel):
    workspace_id: str
    path: str
    is_binary: bool = False
    truncated: bool = False
    max_bytes: int
    total_bytes: int
    diff: str = ""


# ---------------------------------------------------------------------------
# Sessions & History
# ---------------------------------------------------------------------------

RunState = Literal["idle", "running", "waiting_approval"]
SessionSource = Literal["bridge", "agy", "desktop"]


class CreateSessionRequest(BaseModel):
    workspace_id: str = Field(..., min_length=1)
    title: str | None = Field(default=None, max_length=200)
    model: str | None = Field(default=None, max_length=64)


class SessionDto(BaseModel):
    session_id: str
    workspace_id: str
    title: str
    model: str
    run_state: RunState = "idle"
    last_seq: int = 0
    pending_approvals: int = 0
    created_at: str
    updated_at: str
    source: SessionSource = "agy"
    read_only: bool = False


class SessionListResponse(BaseModel):
    sessions: list[SessionDto]


class DeleteSessionResponse(BaseModel):
    session_id: str
    deleted: bool = True


class SessionEventsResponse(BaseModel):
    session_id: str
    events: list[WsEnvelope]
    has_more: bool = False
    latest_seq: int = 0


# ---------------------------------------------------------------------------
# Dashboard (Quotas, Models, 26-Week Activity Heatmap & Stats)
# ---------------------------------------------------------------------------


class QuotaPoolDto(BaseModel):
    id: str
    name: str
    status_label: str
    five_hour_pct: int = Field(ge=0, le=100)
    weekly_pct: int = Field(ge=0, le=100)
    reset_hint: str = ""


class QuotaDetailDto(BaseModel):
    model_id: str
    display_name: str
    pool: str
    remaining_pct: int = Field(ge=0, le=100)
    reset_at: str = ""


class ModelOptionDto(BaseModel):
    id: str
    display_name: str
    tier: str
    pool: str
    available: bool = True


class DashboardStatsDto(BaseModel):
    session_count: int = 0
    model_calls: int = 0
    total_tokens: int = 0
    active_days: int = 0
    cache_hit_pct: int = Field(default=0, ge=0, le=100)
    hp_books: int = Field(default=0, ge=0)


class DashboardResponse(BaseModel):
    host_name: str
    adapter: str
    online: bool = True
    network_mode: str
    active_runs: int = 0
    pending_approvals: int = 0
    default_model: str
    quota_pools: list[QuotaPoolDto] = Field(default_factory=list)
    quota_details: list[QuotaDetailDto] = Field(default_factory=list)
    models: list[ModelOptionDto] = Field(default_factory=list)
    heatmap_26w: list[list[int]]
    stats: DashboardStatsDto


# ---------------------------------------------------------------------------
# Approvals
# ---------------------------------------------------------------------------


class ResolveApprovalRequest(BaseModel):
    decision: Literal["allow", "deny"]
    scope: Literal["once"] = "once"


class ResolveApprovalResponse(BaseModel):
    approval_id: str
    status: Literal["resolved"] = "resolved"
    decision: Literal["allow", "deny"]
    resolved_by: str
    resolved_at: str
