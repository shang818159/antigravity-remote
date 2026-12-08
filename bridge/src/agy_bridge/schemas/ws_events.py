"""WebSocket upstream & downstream event schemas aligned with protocol v1.1 Section 6."""

from __future__ import annotations

from typing import Annotated, Any, Literal, Union

from pydantic import BaseModel, Field


# ---------------------------------------------------------------------------
# Upstream (Android -> PC)
# ---------------------------------------------------------------------------


class SubscribeSessionMessage(BaseModel):
    type: Literal["subscribe_session"]
    session_id: str
    last_seq: int = Field(default=0, ge=0)


class UnsubscribeSessionMessage(BaseModel):
    type: Literal["unsubscribe_session"]
    session_id: str


class SendPromptMessage(BaseModel):
    type: Literal["send_prompt"]
    session_id: str
    client_msg_id: str = Field(..., min_length=1, max_length=128)
    text: str = Field(..., min_length=1)


class CancelRunMessage(BaseModel):
    type: Literal["cancel_run"]
    session_id: str
    run_id: str | None = None


class ApproveToolMessage(BaseModel):
    type: Literal["approve_tool"]
    approval_id: str
    decision: Literal["allow", "deny"]
    scope: Literal["once"] = "once"


ClientWsMessage = Annotated[
    Union[
        SubscribeSessionMessage,
        UnsubscribeSessionMessage,
        SendPromptMessage,
        CancelRunMessage,
        ApproveToolMessage,
    ],
    Field(discriminator="type"),
]


# ---------------------------------------------------------------------------
# Downstream (PC -> Android)
# ---------------------------------------------------------------------------

GLOBAL_EVENT_TYPES: frozenset[str] = frozenset(
    {
        "approval_required",
        "approval_resolved",
        "run_finished",
        "session_updated",
    }
)


class ActiveStreamSnapshot(BaseModel):
    block_id: str
    type: Literal["thought", "text"]
    content: str
    offset: int


class SyncCompletePayload(BaseModel):
    latest_seq: int
    truncated: bool
    run_state: Literal["idle", "running", "waiting_approval"]
    active_streams: list[ActiveStreamSnapshot] = Field(default_factory=list)


class SessionUpdatedPayload(BaseModel):
    run_state: Literal["idle", "running", "waiting_approval"]
    last_seq: int
    pending_approvals: int
    updated_at: str


class UserMessagePayload(BaseModel):
    client_msg_id: str
    text: str


class RunStartedPayload(BaseModel):
    model: str


class BlockStartedPayload(BaseModel):
    block_id: str
    type: Literal["thought", "text"]


class DeltaPayload(BaseModel):
    block_id: str
    offset: int
    delta: str


class BlockFinishedPayload(BaseModel):
    block_id: str
    type: Literal["thought", "text"]
    content: str
    offset: int


class ToolCallStartedPayload(BaseModel):
    call_id: str
    tool: str
    args_preview: str
    truncated: bool
    total_bytes: int


class ApprovalRequiredPayload(BaseModel):
    approval_id: str
    call_id: str
    tool: str
    summary: str
    args_preview: str
    risk: Literal["low", "medium", "high"] = "high"
    expires_at: str


class ApprovalResolvedPayload(BaseModel):
    approval_id: str
    decision: Literal["allow", "deny", "expired", "cancelled"]
    resolved_by: str


class ToolCallFinishedPayload(BaseModel):
    call_id: str
    status: Literal["ok", "error", "denied"]
    output_preview: str
    truncated: bool
    total_bytes: int


class RunFinishedPayload(BaseModel):
    status: Literal["completed", "cancelled", "failed"]
    changed_files_count: int = 0


class WsErrorPayload(BaseModel):
    code: str
    message: str
    details: dict[str, Any] = Field(default_factory=dict)


class WsEnvelope(BaseModel):
    seq: int | None = None
    session_id: str | None = None
    run_id: str | None = None
    timestamp: str
    type: str
    payload: dict[str, Any] = Field(default_factory=dict)
