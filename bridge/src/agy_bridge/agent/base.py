"""Abstract AgentAdapter interface and deterministic MockAgentAdapter for tests."""

from __future__ import annotations

import asyncio
from abc import ABC, abstractmethod
from collections.abc import AsyncIterator, Awaitable, Callable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Literal

from agy_bridge.agent.approval import ApprovalManager
from agy_bridge.agent.hooks import (
    format_tool_args_preview,
    summarize_tool_call,
    tool_risk_level,
    validate_tool_call_paths,
)
from agy_bridge.schemas.common import truncate_utf8


@dataclass(slots=True)
class ThoughtChunk:
    step_index: int
    text: str


@dataclass(slots=True)
class TextChunk:
    step_index: int
    text: str


@dataclass(slots=True)
class ToolCallEvent:
    call_id: str
    tool: str
    args: dict[str, Any] = field(default_factory=dict)


@dataclass(slots=True)
class ToolResultEvent:
    call_id: str
    status: Literal["ok", "error", "denied"]
    output: str


AgentStreamEvent = ThoughtChunk | TextChunk | ToolCallEvent | ToolResultEvent


@dataclass(slots=True)
class ExternalSessionInfo:
    """Metadata for a conversation discovered from an external runtime (e.g. `agy`)."""

    external_session_id: str
    cwd: str
    title: str
    updated_at: str
    model: str | None = None


@dataclass(slots=True)
class ExternalUserMessage:
    text: str


@dataclass(slots=True)
class ExternalThoughtBlock:
    text: str


@dataclass(slots=True)
class ExternalTextBlock:
    text: str


@dataclass(slots=True)
class ExternalToolCall:
    call_id: str
    tool: str
    args: dict[str, Any] = field(default_factory=dict)
    status: Literal["ok", "error", "denied", "in_progress"] = "ok"
    output: str = ""


ExternalHistoryItem = (
    ExternalUserMessage
    | ExternalThoughtBlock
    | ExternalTextBlock
    | ExternalToolCall
)


@dataclass(slots=True)
class RunContext:
    session_id: str
    run_id: str
    workspace_id: str
    workspace_root: Path
    sdk_conversation_id: str
    model: str
    on_tool_started: Callable[[ToolCallEvent], Awaitable[None]]
    on_tool_finished: Callable[[ToolResultEvent], Awaitable[None]]
    external_bound: bool = False
    on_conversation_bound: Callable[[str], Awaitable[None]] | None = None


class AgentRunCancelledError(Exception):
    """Raised by an adapter stream when a run is cancelled."""


class AgentRunHandle(ABC):
    """Represents a single in-flight agent run."""

    @abstractmethod
    def stream(self) -> AsyncIterator[AgentStreamEvent]:
        """Yield normalized stream events in execution order."""

    @abstractmethod
    async def cancel(self) -> None:
        """Request immediate cancellation of this run."""


class AgentAdapter(ABC):
    """Abstract runtime adapter (implemented by SdkAgentAdapter and MockAgentAdapter)."""

    @property
    @abstractmethod
    def status_label(self) -> str:
        """Human-readable status reported in /api/v1/health."""

    @abstractmethod
    async def start_run(self, ctx: RunContext, prompt: str) -> AgentRunHandle:
        """Start an agent turn for the given session context and prompt."""

    async def close_session(self, session_id: str) -> None:
        """Release any cached runtime resources associated with a session."""

    async def close_all(self) -> None:
        """Release all runtime resources on bridge shutdown."""

    async def list_external_sessions(
        self, workspace_root: Path | None = None
    ) -> list[ExternalSessionInfo]:
        """List external conversations known to the underlying runtime (optional)."""
        return []

    async def load_external_history(
        self, external_session_id: str, workspace_root: Path
    ) -> list[ExternalHistoryItem]:
        """Load ordered history items for an external conversation (optional)."""
        return []


# ---------------------------------------------------------------------------
# Deterministic Mock / Fake Adapter for automated tests (no GEMINI_API_KEY)
# ---------------------------------------------------------------------------


@dataclass(slots=True)
class MockStep:
    kind: Literal["thought", "text", "tool", "sleep", "error"]
    step_index: int = 0
    text: str = ""
    delay: float = 0.0
    call_id: str = ""
    tool: str = ""
    args: dict[str, Any] = field(default_factory=dict)
    tool_output: str = ""
    tool_error: bool = False


MockScriptFn = Callable[[str, RunContext], list[MockStep]]


class _MockRunHandle(AgentRunHandle):
    def __init__(
        self,
        *,
        ctx: RunContext,
        steps: list[MockStep],
        approval_manager: ApprovalManager,
        readonly_allowlist: set[str],
        approval_timeout: int,
        args_max_bytes: int,
        output_max_bytes: int,
    ) -> None:
        self._ctx = ctx
        self._steps = steps
        self._approvals = approval_manager
        self._readonly_allowlist = readonly_allowlist
        self._approval_timeout = approval_timeout
        self._args_max_bytes = args_max_bytes
        self._output_max_bytes = output_max_bytes
        self._cancelled = asyncio.Event()

    async def cancel(self) -> None:
        self._cancelled.set()

    async def _sleep_cancellable(self, seconds: float) -> None:
        if seconds <= 0:
            return
        try:
            await asyncio.wait_for(self._cancelled.wait(), timeout=seconds)
            raise AgentRunCancelledError("Mock run cancelled")
        except asyncio.TimeoutError:
            return

    async def stream(self) -> AsyncIterator[AgentStreamEvent]:
        for step in self._steps:
            if self._cancelled.is_set():
                raise AgentRunCancelledError("Mock run cancelled")

            if step.delay > 0:
                await self._sleep_cancellable(step.delay)

            if self._cancelled.is_set():
                raise AgentRunCancelledError("Mock run cancelled")

            if step.kind == "thought":
                yield ThoughtChunk(step_index=step.step_index, text=step.text)
            elif step.kind == "text":
                yield TextChunk(step_index=step.step_index, text=step.text)
            elif step.kind == "sleep":
                await self._sleep_cancellable(step.delay or 10.0)
            elif step.kind == "error":
                raise RuntimeError(step.text or "Simulated mock error")
            elif step.kind == "tool":
                call_id = step.call_id or f"mock:{step.step_index}"
                ev = ToolCallEvent(call_id=call_id, tool=step.tool, args=dict(step.args))
                await self._ctx.on_tool_started(ev)

                # Run the exact same path-boundary + sensitive-file validation as PreToolCallDecideHook
                denial = validate_tool_call_paths(self._ctx.workspace_root, step.tool, step.args)
                if denial is not None:
                    await self._ctx.on_tool_finished(
                        ToolResultEvent(call_id=call_id, status="denied", output=denial)
                    )
                    continue

                if step.tool.lower() not in self._readonly_allowlist:
                    args_preview, _, _ = format_tool_args_preview(step.args, self._args_max_bytes)
                    outcome = await self._approvals.request_approval(
                        session_id=self._ctx.session_id,
                        run_id=self._ctx.run_id,
                        call_id=call_id,
                        tool=step.tool,
                        summary=summarize_tool_call(step.tool, step.args),
                        args_preview=args_preview,
                        risk=tool_risk_level(step.tool),
                        timeout_seconds=self._approval_timeout,
                    )
                    if self._cancelled.is_set() or outcome.decision == "cancelled":
                        raise AgentRunCancelledError("Mock run cancelled during approval")
                    if not outcome.allow:
                        await self._ctx.on_tool_finished(
                            ToolResultEvent(
                                call_id=call_id,
                                status="denied",
                                output=outcome.message or "Denied",
                            )
                        )
                        continue

                if self._cancelled.is_set():
                    raise AgentRunCancelledError("Mock run cancelled")

                out_preview, _, _ = truncate_utf8(step.tool_output, self._output_max_bytes)
                await self._ctx.on_tool_finished(
                    ToolResultEvent(
                        call_id=call_id,
                        status="error" if step.tool_error else "ok",
                        output=out_preview,
                    )
                )


class MockAgentAdapter(AgentAdapter):
    """Deterministic fake adapter supporting custom scripts per test."""

    def __init__(
        self,
        *,
        approval_manager: ApprovalManager,
        readonly_allowlist: list[str] | set[str],
        approval_timeout: int = 300,
        args_max_bytes: int = 4096,
        output_max_bytes: int = 16384,
        script_fn: MockScriptFn | None = None,
    ) -> None:
        self._approvals = approval_manager
        self._readonly_allowlist = {t.lower() for t in readonly_allowlist}
        self._approval_timeout = approval_timeout
        self._args_max_bytes = args_max_bytes
        self._output_max_bytes = output_max_bytes
        self._script_fn = script_fn

    def set_script(self, script_fn: MockScriptFn | None) -> None:
        self._script_fn = script_fn

    @property
    def status_label(self) -> str:
        return "mock"

    async def start_run(self, ctx: RunContext, prompt: str) -> AgentRunHandle:
        if self._script_fn is not None:
            steps = self._script_fn(prompt, ctx)
        else:
            steps = [
                MockStep(kind="thought", step_index=1, text="Analyzing request..."),
                MockStep(kind="text", step_index=2, text="Echo: "),
                MockStep(kind="text", step_index=2, text=prompt),
            ]
        return _MockRunHandle(
            ctx=ctx,
            steps=steps,
            approval_manager=self._approvals,
            readonly_allowlist=self._readonly_allowlist,
            approval_timeout=self._approval_timeout,
            args_max_bytes=self._args_max_bytes,
            output_max_bytes=self._output_max_bytes,
        )
