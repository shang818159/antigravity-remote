"""google-antigravity SDK adapter adhering to all empirically verified v1.1 constraints."""

from __future__ import annotations

import asyncio
import os
from collections.abc import AsyncIterator
from dataclasses import dataclass
from pathlib import Path
from typing import Any

from agy_bridge.agent.approval import ApprovalManager
from agy_bridge.agent.base import (
    AgentAdapter,
    AgentRunCancelledError,
    AgentRunHandle,
    RunContext,
    TextChunk,
    ThoughtChunk,
    ToolCallEvent,
    ToolResultEvent,
)
from agy_bridge.agent.hooks import BridgePostToolCallHook, BridgePreToolCallDecideHook
from agy_bridge.config import BridgeSettings
from agy_bridge.schemas.common import BridgeError, ErrorCode

try:
    from google.antigravity import (
        Agent,
        CapabilitiesConfig,
        LocalAgentConfig,
        ModelTarget,
        ModelType,
        types as agy_types,
    )
    from google.antigravity.hooks import policy as agy_policy

    SDK_AVAILABLE = True
except ImportError:  # pragma: no cover
    SDK_AVAILABLE = False
    Agent = None  # type: ignore[assignment, misc]
    CapabilitiesConfig = None  # type: ignore[assignment, misc]
    LocalAgentConfig = None  # type: ignore[assignment, misc]
    ModelTarget = None  # type: ignore[assignment, misc]
    ModelType = None  # type: ignore[assignment, misc]
    agy_types = None  # type: ignore[assignment]
    agy_policy = None  # type: ignore[assignment]


@dataclass
class _ActiveSessionAgent:
    agent: Any
    ctx_ref: list[RunContext | None]


class _SdkRunHandle(AgentRunHandle):
    def __init__(self, response: Any, ctx: RunContext) -> None:
        self._response = response
        self._ctx = ctx

    async def cancel(self) -> None:
        await self._response.cancel()

    async def stream(self) -> AsyncIterator[ThoughtChunk | TextChunk | ToolCallEvent]:
        try:
            async for chunk in self._response.chunks:
                if agy_types is not None and isinstance(chunk, agy_types.Thought):
                    if chunk.text:
                        yield ThoughtChunk(step_index=int(chunk.step_index), text=chunk.text)
                elif agy_types is not None and isinstance(chunk, agy_types.Text):
                    if chunk.text:
                        yield TextChunk(step_index=int(chunk.step_index), text=chunk.text)
                elif agy_types is not None and isinstance(chunk, agy_types.ToolCall):
                    call_id = str(chunk.step_id or chunk.id)
                    yield ToolCallEvent(
                        call_id=call_id,
                        tool=str(chunk.name),
                        args=dict(chunk.args or {}),
                    )
        except asyncio.CancelledError as exc:
            # types.AntigravityCancelledError is a subclass of asyncio.CancelledError
            if agy_types is not None and isinstance(exc, agy_types.AntigravityCancelledError):
                raise AgentRunCancelledError("SDK run cancelled") from exc
            raise AgentRunCancelledError("Run task cancelled") from exc


class SdkAgentAdapter(AgentAdapter):
    """Wraps google-antigravity SDK with verified v1.1 config, hooks, persistence, and cancel."""

    def __init__(
        self,
        *,
        settings: BridgeSettings,
        approval_manager: ApprovalManager,
    ) -> None:
        self._settings = settings
        self._approvals = approval_manager
        self._agents: dict[str, _ActiveSessionAgent] = {}
        self._lock = asyncio.Lock()

    @property
    def status_label(self) -> str:
        if not SDK_AVAILABLE:
            return "unavailable"
        if os.environ.get("GEMINI_API_KEY"):
            return "ready"
        return "sdk_installed_no_api_key"

    def _resolve_model_name(self, model_alias: str) -> str:
        return self._settings.sdk.model_map.get(model_alias, model_alias)

    def build_local_agent_config(
        self,
        *,
        workspace_root: Path,
        sdk_conversation_id: str,
        model_alias: str,
        pre_hook: BridgePreToolCallDecideHook,
        post_hook: BridgePostToolCallHook,
    ) -> Any:
        """Build LocalAgentConfig strictly following v1.1 Section 7.1, 7.2, 7.3."""
        if not SDK_AVAILABLE:
            raise BridgeError(
                500,
                ErrorCode.AGENT_RUNTIME_ERROR,
                "google-antigravity SDK is not installed",
            )

        save_dir = self._settings.sdk.save_dir
        save_dir.mkdir(parents=True, exist_ok=True)
        resolved_root = workspace_root.resolve(strict=True)
        model_name = self._resolve_model_name(model_alias)

        api_key = os.environ.get("GEMINI_API_KEY")
        kwargs: dict[str, Any] = {
            "workspaces": [str(resolved_root)],
            # Mandatory per v1.1 Section 7.1 & 7.3: override default confirm_run_command()
            # so PreToolCallDecideHook acts as the single authoritative approval gate.
            "policies": [agy_policy.allow_all()],
            "hooks": [pre_hook, post_hook],
            "capabilities": CapabilitiesConfig(
                run_command_config=agy_types.RunCommandConfig(
                    enable_sandbox=self._settings.sdk.enable_sandbox
                )
            ),
            # Cross-restart trajectory persistence per v1.1 Section 7.3
            "save_dir": str(save_dir),
            "conversation_id": sdk_conversation_id,
            "session_continuation_mode": agy_types.SessionContinuationMode.CREATE_OR_RESUME,
            "models": [
                ModelTarget(
                    name=model_name,
                    types=[ModelType.TEXT],
                )
            ],
        }
        if api_key:
            kwargs["api_key"] = api_key

        return LocalAgentConfig(**kwargs)

    async def _get_or_create_agent(self, ctx: RunContext) -> _ActiveSessionAgent:
        async with self._lock:
            existing = self._agents.get(ctx.session_id)
            if existing is not None:
                existing.ctx_ref[0] = ctx
                return existing

            ctx_ref: list[RunContext | None] = [ctx]

            def get_run_meta() -> tuple[str, str | None]:
                current = ctx_ref[0]
                if current is None:
                    return ctx.session_id, None
                return current.session_id, current.run_id

            async def on_tool_started(call_id: str, tool: str, args: dict[str, Any]) -> None:
                current = ctx_ref[0]
                if current is not None:
                    await current.on_tool_started(
                        ToolCallEvent(call_id=call_id, tool=tool, args=args)
                    )

            async def on_tool_denied(call_id: str, reason: str) -> None:
                current = ctx_ref[0]
                if current is not None:
                    await current.on_tool_finished(
                        ToolResultEvent(call_id=call_id, status="denied", output=reason)
                    )

            async def on_tool_finished(call_id: str, status: Any, output: str) -> None:
                current = ctx_ref[0]
                if current is not None:
                    await current.on_tool_finished(
                        ToolResultEvent(call_id=call_id, status=status, output=output)
                    )

            pre_hook = BridgePreToolCallDecideHook(
                workspace_root=ctx.workspace_root,
                approval_manager=self._approvals,
                readonly_allowlist=set(self._settings.approval.readonly_tool_allowlist),
                approval_timeout=self._settings.approval.timeout_seconds,
                args_max_bytes=self._settings.limits.tool_args_max_bytes,
                get_run_meta=get_run_meta,
                on_tool_started=on_tool_started,
                on_tool_denied=on_tool_denied,
            )
            post_hook = BridgePostToolCallHook(on_tool_finished=on_tool_finished)

            config = self.build_local_agent_config(
                workspace_root=ctx.workspace_root,
                sdk_conversation_id=ctx.sdk_conversation_id,
                model_alias=ctx.model,
                pre_hook=pre_hook,
                post_hook=post_hook,
            )

            agent = Agent(config)
            await agent.__aenter__()
            entry = _ActiveSessionAgent(agent=agent, ctx_ref=ctx_ref)
            self._agents[ctx.session_id] = entry
            return entry

    async def start_run(self, ctx: RunContext, prompt: str) -> AgentRunHandle:
        entry = await self._get_or_create_agent(ctx)
        entry.ctx_ref[0] = ctx
        response = await entry.agent.chat(prompt)
        return _SdkRunHandle(response, ctx)

    async def close_session(self, session_id: str) -> None:
        async with self._lock:
            entry = self._agents.pop(session_id, None)
        if entry is not None:
            try:
                await entry.agent.__aexit__(None, None, None)
            except Exception:
                pass

    async def close_all(self) -> None:
        async with self._lock:
            entries = list(self._agents.values())
            self._agents.clear()
        for entry in entries:
            try:
                await entry.agent.__aexit__(None, None, None)
            except Exception:
                pass
