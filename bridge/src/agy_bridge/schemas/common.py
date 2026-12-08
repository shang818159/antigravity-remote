"""Common error structures, error codes, and helpers aligned with protocol v1.1."""

from __future__ import annotations

from datetime import datetime, timezone
from enum import Enum
from typing import Any

from pydantic import BaseModel, Field


class ErrorCode(str, Enum):
    UNAUTHORIZED = "UNAUTHORIZED"
    PAIR_CODE_INVALID = "PAIR_CODE_INVALID"
    PATH_FORBIDDEN = "PATH_FORBIDDEN"
    WORKSPACE_NOT_FOUND = "WORKSPACE_NOT_FOUND"
    SESSION_NOT_FOUND = "SESSION_NOT_FOUND"
    SESSION_READ_ONLY = "SESSION_READ_ONLY"
    APPROVAL_NOT_FOUND = "APPROVAL_NOT_FOUND"
    APPROVAL_ALREADY_RESOLVED = "APPROVAL_ALREADY_RESOLVED"
    RUN_IN_PROGRESS = "RUN_IN_PROGRESS"
    PAIR_CODE_EXPIRED = "PAIR_CODE_EXPIRED"
    PAIR_RATE_LIMITED = "PAIR_RATE_LIMITED"
    AGENT_RUNTIME_ERROR = "AGENT_RUNTIME_ERROR"
    BAD_REQUEST = "BAD_REQUEST"
    DESKTOP_CONTROL_ERROR = "DESKTOP_CONTROL_ERROR"
    DESKTOP_NOT_RUNNING = "DESKTOP_NOT_RUNNING"
    DESKTOP_LOCKED = "DESKTOP_LOCKED"
    CONVERSATION_NOT_FOUND = "CONVERSATION_NOT_FOUND"
    DRAFT_IN_BOX = "DRAFT_IN_BOX"
    SEND_UNAVAILABLE = "SEND_UNAVAILABLE"
    STOP_UNAVAILABLE = "STOP_UNAVAILABLE"


class ErrorDetail(BaseModel):
    code: str
    message: str
    details: dict[str, Any] = Field(default_factory=dict)


class ErrorResponse(BaseModel):
    error: ErrorDetail


class BridgeError(Exception):
    """Domain exception serialized to the uniform v1.1 error response envelope."""

    def __init__(
        self,
        status_code: int,
        code: ErrorCode | str,
        message: str,
        details: dict[str, Any] | None = None,
    ) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code.value if isinstance(code, ErrorCode) else str(code)
        self.message = message
        self.details = details or {}

    def to_response(self) -> ErrorResponse:
        return ErrorResponse(
            error=ErrorDetail(
                code=self.code,
                message=self.message,
                details=self.details,
            )
        )


def utc_now_iso() -> str:
    """Return RFC3339 UTC timestamp string with millisecond precision and Z suffix."""
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def normalize_utc_iso(raw: str | None) -> str:
    """Normalize any ISO-8601 timestamp string to millisecond-precision UTC 'Z' format."""
    if not raw or not raw.strip():
        return utc_now_iso()
    text = raw.strip()
    try:
        parsed = datetime.fromisoformat(text.replace("Z", "+00:00"))
        if parsed.tzinfo is None:
            parsed = parsed.replace(tzinfo=timezone.utc)
        else:
            parsed = parsed.astimezone(timezone.utc)
        return parsed.isoformat(timespec="milliseconds").replace("+00:00", "Z")
    except ValueError:
        return utc_now_iso()


def truncate_utf8(text: str, max_bytes: int) -> tuple[str, bool, int]:
    """UTF-8 safe byte-bounded truncation returning (preview, truncated, total_bytes)."""
    raw = text.encode("utf-8")
    total_bytes = len(raw)
    if total_bytes <= max_bytes:
        return text, False, total_bytes
    clipped = raw[:max_bytes].decode("utf-8", errors="ignore")
    return clipped, True, total_bytes
