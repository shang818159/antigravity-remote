"""SDK PreToolCallDecideHook and PostToolCallHook with full 11-key path boundary enforcement."""

from __future__ import annotations

import json
import uuid
from collections.abc import Awaitable, Callable
from pathlib import Path
from typing import Any, Literal

from agy_bridge.agent.approval import ApprovalManager
from agy_bridge.schemas.common import BridgeError, truncate_utf8
from agy_bridge.workspace.registry import resolve_path_within_root

try:
    from google.antigravity import types as agy_types
    from google.antigravity.hooks import (
        HookContext,
        PostToolCallHook as _SdkPostToolCallHook,
        PreToolCallDecideHook as _SdkPreToolCallDecideHook,
    )

    SDK_HOOKS_AVAILABLE = True
except ImportError:  # pragma: no cover - fallback when SDK is absent
    SDK_HOOKS_AVAILABLE = False
    agy_types = None  # type: ignore[assignment]
    HookContext = Any  # type: ignore[misc, assignment]

    class _SdkPreToolCallDecideHook:  # type: ignore[no-redef]
        pass

    class _SdkPostToolCallHook:  # type: ignore[no-redef]
        pass


# Exact 11 path argument keys required by protocol v1.1 Section 7.2
HOOK_PATH_ARGUMENT_KEYS: tuple[str, ...] = (
    "AbsolutePath",
    "TargetFile",
    "DirectoryPath",
    "SearchPath",
    "Cwd",
    "path",
    "file_path",
    "directory_path",
    "output_path",
    "script_path",
    "ScriptPath",
)

HOOK_PATH_ARGUMENT_KEYS_SET: frozenset[str] = frozenset(HOOK_PATH_ARGUMENT_KEYS)

HIGH_RISK_TOOLS: frozenset[str] = frozenset(
    {
        "run_command",
        "write_to_file",
        "edit_file",
        "replace_file_content",
        "multi_replace_file_content",
        "delete_file",
        "send_command_input",
    }
)


def extract_path_arguments(
    args: dict[str, Any] | None,
    *,
    canonical_path: str | None = None,
) -> list[tuple[str, str]]:
    """Collect all path argument values across all 11 protocol v1.1 keys (recursively) + canonical_path."""
    found: list[tuple[str, str]] = []

    def _walk(obj: Any) -> None:
        if isinstance(obj, dict):
            for k, v in obj.items():
                if k in HOOK_PATH_ARGUMENT_KEYS_SET:
                    if isinstance(v, str) and v.strip():
                        found.append((k, v.strip()))
                    elif isinstance(v, list):
                        for item in v:
                            if isinstance(item, str) and item.strip():
                                found.append((k, item.strip()))
                elif isinstance(v, (dict, list)):
                    _walk(v)
        elif isinstance(obj, list):
            for item in obj:
                _walk(item)

    if args:
        _walk(args)
    if canonical_path and canonical_path.strip():
        found.append(("canonical_path", canonical_path.strip()))
    return found


def validate_tool_call_paths(
    workspace_root: Path,
    tool_name: str,
    args: dict[str, Any] | None,
    *,
    canonical_path: str | None = None,
) -> str | None:
    """Validate all path arguments against workspace boundary & sensitive denylist.

    Returns an error reason string if forbidden, or None if all paths are safe.
    """
    path_entries = extract_path_arguments(args, canonical_path=canonical_path)
    for key, raw_val in path_entries:
        try:
            resolve_path_within_root(workspace_root, raw_val, allow_nonexistent=True)
        except BridgeError as exc:
            return f"Blocked by workspace policy ({tool_name}.{key}): {exc.message}"
    return None


def format_tool_args_preview(args: dict[str, Any] | None, max_bytes: int) -> tuple[str, bool, int]:
    serialized = json.dumps(args or {}, ensure_ascii=False, default=str)
    return truncate_utf8(serialized, max_bytes)


def summarize_tool_call(tool: str, args: dict[str, Any] | None) -> str:
    data = args or {}
    cmd = data.get("CommandLine") or data.get("command_line") or data.get("command")
    if isinstance(cmd, str) and cmd.strip():
        short = cmd.strip().replace("\n", " ")[:120]
        return f"Run command: {short}"
    for key in HOOK_PATH_ARGUMENT_KEYS:
        val = data.get(key)
        if isinstance(val, str) and val.strip():
            return f"{tool} on {val.strip()}"
    return f"Execute tool {tool}"


def tool_risk_level(tool: str) -> Literal["low", "medium", "high"]:
    if tool.lower() in HIGH_RISK_TOOLS:
        return "high"
    return "medium"


def serialize_tool_result_output(result: Any, error: Any) -> tuple[Literal["ok", "error"], str]:
    if error:
        return "error", str(error)
    if result is None:
        return "ok", ""
    if hasattr(result, "model_dump"):
        try:
            return "ok", json.dumps(result.model_dump(), ensure_ascii=False, default=str)
        except Exception:
            return "ok", str(result)
    if isinstance(result, (dict, list)):
        return "ok", json.dumps(result, ensure_ascii=False, default=str)
    return "ok", str(result)


class BridgePreToolCallDecideHook(_SdkPreToolCallDecideHook):
    """Enforces workspace path boundaries, sensitive-file denylist, static readonly allowlist,
    and blocking `once`-only human approval via ApprovalManager."""

    def __init__(
        self,
        *,
        workspace_root: Path,
        approval_manager: ApprovalManager,
        readonly_allowlist: set[str],
        approval_timeout: int,
        args_max_bytes: int,
        get_run_meta: Callable[[], tuple[str, str | None]],
        on_tool_started: Callable[[str, str, dict[str, Any]], Awaitable[None]],
        on_tool_denied: Callable[[str, str], Awaitable[None]],
    ) -> None:
        self._workspace_root = workspace_root
        self._approvals = approval_manager
        self._readonly_allowlist = {t.lower() for t in readonly_allowlist}
        self._approval_timeout = approval_timeout
        self._args_max_bytes = args_max_bytes
        self._get_run_meta = get_run_meta
        self._on_tool_started = on_tool_started
        self._on_tool_denied = on_tool_denied

    def _make_result(self, *, allow: bool, message: str = "") -> Any:
        if agy_types is not None:
            return agy_types.HookResult(allow=allow, message=message)
        return {"allow": allow, "message": message}

    async def run(self, context: HookContext, data: Any) -> Any:
        tool_name = str(getattr(data, "name", "unknown"))
        args = dict(getattr(data, "args", None) or {})
        canonical_path = getattr(data, "canonical_path", None)
        # Correlate using step_id per protocol v1.1 Section 7.1 & 7.3
        call_id = str(getattr(data, "step_id", None) or getattr(data, "id", None) or uuid.uuid4().hex)

        await self._on_tool_started(call_id, tool_name, args)

        # 1. Workspace boundary + sensitive file denylist across all 11 path keys
        denial = validate_tool_call_paths(
            self._workspace_root,
            tool_name,
            args,
            canonical_path=canonical_path,
        )
        if denial is not None:
            await self._on_tool_denied(call_id, denial)
            return self._make_result(allow=False, message=denial)

        # 2. Static read-only tool allowlist (V1 has NO scope="session")
        if tool_name.lower() in self._readonly_allowlist:
            return self._make_result(allow=True)

        # 3. Blocking `once`-only human approval via ApprovalManager
        session_id, run_id = self._get_run_meta()
        args_preview, _, _ = format_tool_args_preview(args, self._args_max_bytes)
        outcome = await self._approvals.request_approval(
            session_id=session_id,
            run_id=run_id,
            call_id=call_id,
            tool=tool_name,
            summary=summarize_tool_call(tool_name, args),
            args_preview=args_preview,
            risk=tool_risk_level(tool_name),
            timeout_seconds=float(self._approval_timeout),
        )
        if not outcome.allow:
            await self._on_tool_denied(call_id, outcome.message)
            return self._make_result(allow=False, message=outcome.message)

        return self._make_result(allow=True)


class BridgePostToolCallHook(_SdkPostToolCallHook):
    """Captures types.ToolResult (not emitted by response.chunks) and correlates via step_id."""

    def __init__(
        self,
        *,
        on_tool_finished: Callable[[str, Literal["ok", "error"], str], Awaitable[None]],
    ) -> None:
        self._on_tool_finished = on_tool_finished

    async def run(self, context: HookContext, data: Any) -> None:
        call_id = str(getattr(data, "step_id", None) or getattr(data, "id", None) or "")
        result = getattr(data, "result", None)
        error = getattr(data, "error", None)
        status, output_str = serialize_tool_result_output(result, error)
        await self._on_tool_finished(call_id, status, output_str)
