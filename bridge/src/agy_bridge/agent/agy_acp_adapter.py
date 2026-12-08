"""Local Antigravity CLI ACP (`agy acp`) stdio JSON-RPC 2.0 adapter.

Connects the Bridge directly to the locally installed & authenticated `agy` CLI
over newline-delimited JSON-RPC 2.0 (ACP protocolVersion 1) with ZERO
`GEMINI_API_KEY` required.
"""

from __future__ import annotations

import asyncio
import contextlib
import json
import os
import shutil
import time
from collections import deque
from collections.abc import AsyncIterator, Callable, Sequence
from pathlib import Path
from typing import Any, Literal

from agy_bridge import __version__
from agy_bridge.agent.approval import ApprovalManager
from agy_bridge.agent.base import (
    AgentAdapter,
    AgentRunCancelledError,
    AgentRunHandle,
    ExternalHistoryItem,
    ExternalSessionInfo,
    ExternalTextBlock,
    ExternalThoughtBlock,
    ExternalToolCall,
    ExternalUserMessage,
    RunContext,
    TextChunk,
    ThoughtChunk,
    ToolCallEvent,
    ToolResultEvent,
)
from agy_bridge.agent.hooks import (
    format_tool_args_preview,
    summarize_tool_call,
    tool_risk_level,
    validate_tool_call_paths,
)
from agy_bridge.config import BridgeSettings
from agy_bridge.schemas.common import BridgeError, ErrorCode, truncate_utf8

ACP_READLINE_LIMIT = 10 * 1024 * 1024  # 10 MiB to avoid asyncio's 64 KiB LimitOverrunError
ACP_HANDSHAKE_TIMEOUT = 30.0
ACP_CLOSE_TIMEOUT = 3.0


def discover_agy_binary(configured: str | None = None) -> str:
    """Locate the local `agy` executable on PATH or standard Windows install paths."""
    if configured:
        candidate = configured.strip()
        if candidate:
            cfg_path = Path(candidate).expanduser()
            if cfg_path.is_file():
                return str(cfg_path)
            resolved = shutil.which(candidate)
            if resolved:
                return resolved
            raise BridgeError(
                500,
                ErrorCode.AGENT_RUNTIME_ERROR,
                f"Configured sdk.agy_bin not found: {candidate}",
            )

    for name in ("agy", "agy.exe"):
        found = shutil.which(name)
        if found:
            return found

    fallback_candidates: list[Path] = []
    local_app_data = os.environ.get("LOCALAPPDATA")
    if local_app_data:
        fallback_candidates.append(Path(local_app_data) / "agy" / "bin" / "agy.exe")
    fallback_candidates.append(Path.home() / "AppData" / "Local" / "agy" / "bin" / "agy.exe")

    for path in fallback_candidates:
        if path.is_file():
            return str(path)

    raise BridgeError(
        500,
        ErrorCode.AGENT_RUNTIME_ERROR,
        "Could not locate local 'agy' executable. Add 'agy' to PATH or set sdk.agy_bin in config.yaml.",
    )


def normalize_acp_path(raw_path: str | Path) -> str:
    """Normalize local & ACP Windows/POSIX paths (e.g. '/C:/Users/...' vs 'C:\\Users\\...') for comparison."""
    text = str(raw_path).strip()
    if not text:
        return ""
    # ACP on Windows emits URI-style leading slash before drive letters: '/C:/Users/...'
    if len(text) >= 3 and text[0] in {"/", "\\"} and text[1].isalpha() and text[2] == ":":
        text = text[1:]
    # Normalize Windows drive-letter paths consistently even when running tests on Linux/macOS
    if os.name != "nt" and len(text) >= 2 and text[0].isalpha() and text[1] == ":":
        import ntpath

        return ntpath.normcase(ntpath.normpath(text.replace("/", "\\")))
    try:
        resolved = str(Path(text).resolve(strict=False))
    except OSError:
        resolved = os.path.normpath(text)
    return os.path.normcase(os.path.normpath(resolved))


def _map_acp_tool_status(raw_status: str) -> Literal["ok", "error", "denied", "in_progress"]:
    normalized = raw_status.strip().lower()
    if normalized in {"completed", "done", "ok"}:
        return "ok"
    if normalized == "denied":
        return "denied"
    if normalized in {"failed", "error", "cancelled"}:
        return "error"
    return "in_progress"


def _parse_acp_history_updates(updates: list[dict[str, Any]]) -> list[ExternalHistoryItem]:
    """Reconstruct ordered conversation history items from ACP `session/load` replay updates."""
    items: list[ExternalHistoryItem] = []
    tools_by_id: dict[str, ExternalToolCall] = {}

    for update in updates:
        kind = str(update.get("sessionUpdate") or "")
        if kind == "user_message_chunk":
            text = _extract_text_from_content(update.get("content"))
            if text:
                items.append(ExternalUserMessage(text=text))
        elif kind == "agent_thought_chunk":
            text = _extract_text_from_content(update.get("content"))
            if text:
                if items and isinstance(items[-1], ExternalThoughtBlock):
                    items[-1].text += text
                else:
                    items.append(ExternalThoughtBlock(text=text))
        elif kind == "agent_message_chunk":
            text = _extract_text_from_content(update.get("content"))
            if text:
                if items and isinstance(items[-1], ExternalTextBlock):
                    items[-1].text += text
                else:
                    items.append(ExternalTextBlock(text=text))
        elif kind in {"tool_call", "tool_call_update"}:
            call_id = str(update.get("toolCallId") or "").strip()
            if not call_id:
                continue
            tool_name = str(
                update.get("name")
                or update.get("title")
                or update.get("kind")
                or "unknown"
            )
            args = _extract_tool_args(update)
            mapped_status = _map_acp_tool_status(str(update.get("status") or ""))
            output = _extract_tool_output(update)

            existing = tools_by_id.get(call_id)
            if existing is None:
                tc = ExternalToolCall(
                    call_id=call_id,
                    tool=tool_name,
                    args=args,
                    status=mapped_status,
                    output=output,
                )
                tools_by_id[call_id] = tc
                items.append(tc)
            else:
                if existing.tool == "unknown" and tool_name != "unknown":
                    existing.tool = tool_name
                if not existing.args and args:
                    existing.args = args
                if mapped_status != "in_progress":
                    existing.status = mapped_status
                if output:
                    existing.output = output

    return items


def _is_session_not_found_error(err: Any) -> bool:
    if isinstance(err, dict):
        if err.get("code") == -32002:
            return True
        msg = str(err.get("message") or "").lower()
        return "not found" in msg
    return "not found" in str(err).lower()


def _extract_text_from_content(content: Any) -> str:
    """Extract plain text from ACP content payloads (dict, nested content block, list, or str)."""
    if content is None:
        return ""
    if isinstance(content, str):
        return content
    if isinstance(content, dict):
        if isinstance(content.get("text"), str):
            return content["text"]
        if "content" in content:
            return _extract_text_from_content(content["content"])
        return ""
    if isinstance(content, list):
        parts = [_extract_text_from_content(item) for item in content]
        return "".join(p for p in parts if p)
    return str(content)


def _extract_tool_args(payload: dict[str, Any]) -> dict[str, Any]:
    args = payload.get("args")
    if isinstance(args, dict):
        return dict(args)
    raw_input = payload.get("rawInput")
    if isinstance(raw_input, dict):
        return dict(raw_input)
    if raw_input is not None:
        return {"input": raw_input}
    return {}


def _extract_tool_output(update: dict[str, Any]) -> str:
    text = _extract_text_from_content(update.get("content"))
    if text:
        return text
    raw_output = update.get("rawOutput")
    if raw_output is None:
        return ""
    if isinstance(raw_output, str):
        return raw_output
    if isinstance(raw_output, dict):
        if isinstance(raw_output.get("output"), str):
            return raw_output["output"]
        return json.dumps(raw_output, ensure_ascii=False, default=str)
    if isinstance(raw_output, list):
        return json.dumps(raw_output, ensure_ascii=False, default=str)
    return str(raw_output)


def _pick_permission_option(options: list[dict[str, Any]], *, allow: bool) -> str | None:
    """Select the best matching ACP optionId for allow_once or reject_once."""
    preferred_kinds = ("allow_once", "allow_always") if allow else ("reject_once", "reject_always")
    for kind in preferred_kinds:
        for opt in options:
            if opt.get("kind") == kind and opt.get("optionId") is not None:
                return str(opt["optionId"])

    keywords = ("allow", "accept", "approve") if allow else ("deny", "reject", "decline")
    for opt in options:
        opt_id = str(opt.get("optionId") or "")
        name = str(opt.get("name") or "")
        combined = f"{opt_id} {name}".lower()
        if any(kw in combined for kw in keywords) and opt_id:
            return opt_id
    return None


class _AcpRunHandle(AgentRunHandle):
    """In-flight ACP `session/prompt` turn bound to an `_AcpSessionProcess`."""

    def __init__(
        self,
        *,
        session_proc: _AcpSessionProcess,
        ctx: RunContext,
        prompt: str,
        approval_manager: ApprovalManager,
        readonly_allowlist: set[str],
        approval_timeout: float,
        args_max_bytes: int,
        output_max_bytes: int,
    ) -> None:
        self._proc = session_proc
        self._ctx = ctx
        self._prompt = prompt
        self._approvals = approval_manager
        self._readonly_allowlist = readonly_allowlist
        self._approval_timeout = approval_timeout
        self._args_max_bytes = args_max_bytes
        self._output_max_bytes = output_max_bytes

        self._queue: asyncio.Queue[tuple[str, Any]] = asyncio.Queue()
        self._cancelled = asyncio.Event()
        self._cancel_sent = False
        self._started_calls: set[str] = set()
        self._finished_calls: set[str] = set()
        self._denied_calls: dict[str, str] = {}
        self._permission_tasks: set[asyncio.Task[None]] = set()
        self._prompt_task: asyncio.Task[None] | None = None
        self._step_index = 0
        self._last_block_kind: str | None = None

    def start(self) -> None:
        self._prompt_task = asyncio.create_task(
            self._run_prompt_rpc(),
            name=f"acp-prompt-{self._ctx.session_id}-{self._ctx.run_id}",
        )

    async def _run_prompt_rpc(self) -> None:
        try:
            resp = await self._proc.request(
                "session/prompt",
                {
                    "sessionId": self._proc.acp_session_id,
                    "prompt": [{"type": "text", "text": self._prompt}],
                },
            )
            if "error" in resp and resp["error"] is not None:
                err = resp["error"]
                msg = err.get("message", str(err)) if isinstance(err, dict) else str(err)
                if self._cancelled.is_set():
                    self._queue.put_nowait(("cancelled", None))
                else:
                    self._queue.put_nowait(
                        (
                            "error",
                            BridgeError(
                                500,
                                ErrorCode.AGENT_RUNTIME_ERROR,
                                f"Antigravity ACP prompt error: {msg}",
                            ),
                        )
                    )
                return

            result = resp.get("result") or {}
            stop_reason = str(result.get("stopReason") or "")
            if self._cancelled.is_set() or stop_reason == "cancelled":
                self._queue.put_nowait(("cancelled", None))
            else:
                self._queue.put_nowait(("eof", None))
        except asyncio.CancelledError:
            self._queue.put_nowait(("cancelled", None))
        except Exception as exc:
            if self._cancelled.is_set():
                self._queue.put_nowait(("cancelled", None))
            else:
                self._queue.put_nowait(("error", exc))

    def on_session_update(self, update: dict[str, Any]) -> None:
        kind = str(update.get("sessionUpdate") or "")
        if kind == "agent_thought_chunk":
            text = _extract_text_from_content(update.get("content"))
            if text:
                self._queue.put_nowait(("thought", text))
        elif kind == "agent_message_chunk":
            text = _extract_text_from_content(update.get("content"))
            if text:
                self._queue.put_nowait(("text", text))
        elif kind in {"tool_call", "tool_call_update"}:
            call_id = str(update.get("toolCallId") or "")
            if not call_id:
                return
            tool_name = str(
                update.get("name")
                or update.get("title")
                or update.get("kind")
                or "unknown"
            )
            args = _extract_tool_args(update)
            status = str(update.get("status") or "").lower()

            if call_id not in self._started_calls:
                self._queue.put_nowait(
                    ("tool_started", ToolCallEvent(call_id=call_id, tool=tool_name, args=args))
                )

            if status in {"completed", "failed", "error", "cancelled", "denied"}:
                output = _extract_tool_output(update)
                self._queue.put_nowait(("tool_update_terminal", (call_id, status, output)))

    def on_permission_request(self, msg: dict[str, Any]) -> None:
        # Enqueue so all preceding thoughts, text chunks, and tool_call_started events
        # are flushed to SessionManager before approval_required is broadcast.
        self._queue.put_nowait(("permission", msg))

    def on_process_eof(self, exc: Exception) -> None:
        if self._cancelled.is_set():
            self._queue.put_nowait(("cancelled", None))
        else:
            self._queue.put_nowait(("error", exc))

    async def _emit_tool_started_once(self, ev: ToolCallEvent) -> None:
        if ev.call_id in self._started_calls:
            return
        self._started_calls.add(ev.call_id)
        self._last_block_kind = "tool"
        await self._ctx.on_tool_started(ev)

    async def _emit_tool_finished_once(
        self,
        *,
        call_id: str,
        status: Literal["ok", "error", "denied"],
        output: str,
    ) -> None:
        if call_id in self._finished_calls:
            return
        self._finished_calls.add(call_id)
        preview, _, _ = truncate_utf8(output, self._output_max_bytes)
        await self._ctx.on_tool_finished(
            ToolResultEvent(call_id=call_id, status=status, output=preview)
        )

    async def _reply_permission_selected(self, req_id: Any, option_id: str) -> None:
        await self._proc.send(
            {
                "jsonrpc": "2.0",
                "id": req_id,
                "result": {
                    "outcome": {
                        "outcome": "selected",
                        "optionId": option_id,
                    }
                },
            }
        )

    async def _reply_permission_cancelled(self, req_id: Any) -> None:
        await self._proc.send(
            {
                "jsonrpc": "2.0",
                "id": req_id,
                "result": {
                    "outcome": {
                        "outcome": "cancelled",
                    }
                },
            }
        )

    async def _handle_permission_request(self, msg: dict[str, Any]) -> None:
        req_id = msg.get("id")
        params = msg.get("params") or {}
        tool_call = params.get("toolCall") or {}
        options = params.get("options") if isinstance(params.get("options"), list) else []

        call_id = str(tool_call.get("toolCallId") or f"acp_perm:{req_id}")
        tool_name = str(
            tool_call.get("name")
            or tool_call.get("title")
            or tool_call.get("kind")
            or "unknown"
        )
        args = _extract_tool_args(tool_call)

        await self._emit_tool_started_once(
            ToolCallEvent(call_id=call_id, tool=tool_name, args=args)
        )

        allow_opt = _pick_permission_option(options, allow=True)
        reject_opt = _pick_permission_option(options, allow=False)

        # 1. Enforce Bridge workspace boundary + sensitive-file denylist BEFORE bothering the phone.
        denial = validate_tool_call_paths(self._ctx.workspace_root, tool_name, args)
        if denial is not None:
            self._denied_calls[call_id] = denial
            await self._emit_tool_finished_once(
                call_id=call_id,
                status="denied",
                output=denial,
            )
            if reject_opt is not None:
                await self._reply_permission_selected(req_id, reject_opt)
            else:
                await self._reply_permission_cancelled(req_id)
            return

        # 2. Static read-only tool allowlist -> auto-approve once.
        if tool_name.lower() in self._readonly_allowlist and allow_opt is not None:
            await self._reply_permission_selected(req_id, allow_opt)
            return

        # 3. Delegate to Bridge ApprovalManager (pushes approval_required to the paired phone).
        if self._cancelled.is_set():
            await self._reply_permission_cancelled(req_id)
            return

        args_preview, _, _ = format_tool_args_preview(args, self._args_max_bytes)
        outcome = await self._approvals.request_approval(
            session_id=self._ctx.session_id,
            run_id=self._ctx.run_id,
            call_id=call_id,
            tool=tool_name,
            summary=summarize_tool_call(tool_name, args),
            args_preview=args_preview,
            risk=tool_risk_level(tool_name),
            timeout_seconds=self._approval_timeout,
        )

        if self._cancelled.is_set() or outcome.decision == "cancelled":
            self._denied_calls[call_id] = outcome.message or "Run cancelled"
            with contextlib.suppress(Exception):
                await self._reply_permission_cancelled(req_id)
            return

        if outcome.allow and allow_opt is not None:
            await self._reply_permission_selected(req_id, allow_opt)
            return

        reason = outcome.message or "Denied by user"
        self._denied_calls[call_id] = reason
        await self._emit_tool_finished_once(
            call_id=call_id,
            status="denied",
            output=reason,
        )
        if reject_opt is not None:
            await self._reply_permission_selected(req_id, reject_opt)
        else:
            await self._reply_permission_cancelled(req_id)

    async def cancel(self) -> None:
        self._cancelled.set()
        # Clear pending approvals first so any suspended request_approval wakes immediately.
        await self._approvals.cancel_pending_for_session(self._ctx.session_id)
        if not self._cancel_sent:
            self._cancel_sent = True
            with contextlib.suppress(Exception):
                await self._proc.send(
                    {
                        "jsonrpc": "2.0",
                        "method": "session/cancel",
                        "params": {"sessionId": self._proc.acp_session_id},
                    }
                )

    async def stream(self) -> AsyncIterator[ThoughtChunk | TextChunk]:
        try:
            while True:
                kind, payload = await self._queue.get()

                if kind == "thought":
                    if self._last_block_kind != "thought":
                        self._step_index += 1
                        self._last_block_kind = "thought"
                    yield ThoughtChunk(step_index=self._step_index, text=str(payload))
                elif kind == "text":
                    if self._last_block_kind != "text":
                        self._step_index += 1
                        self._last_block_kind = "text"
                    yield TextChunk(step_index=self._step_index, text=str(payload))
                elif kind == "tool_started":
                    await self._emit_tool_started_once(payload)
                elif kind == "tool_update_terminal":
                    call_id, raw_status, output = payload
                    if call_id in self._denied_calls:
                        mapped_status: Literal["ok", "error", "denied"] = "denied"
                        final_output = self._denied_calls[call_id]
                    elif raw_status == "completed":
                        mapped_status = "ok"
                        final_output = output
                    elif raw_status == "denied":
                        mapped_status = "denied"
                        final_output = output or "Denied"
                    else:
                        mapped_status = "error"
                        final_output = output
                    await self._emit_tool_finished_once(
                        call_id=call_id,
                        status=mapped_status,
                        output=final_output,
                    )
                elif kind == "permission":
                    task = asyncio.create_task(
                        self._handle_permission_request(payload),
                        name=f"acp-perm-{self._ctx.session_id}",
                    )
                    self._permission_tasks.add(task)
                    task.add_done_callback(self._permission_tasks.discard)
                elif kind == "cancelled":
                    raise AgentRunCancelledError("Antigravity ACP run cancelled")
                elif kind == "error":
                    if self._cancelled.is_set():
                        raise AgentRunCancelledError("Antigravity ACP run cancelled")
                    raise payload
                elif kind == "eof":
                    if self._cancelled.is_set():
                        raise AgentRunCancelledError("Antigravity ACP run cancelled")
                    return
        finally:
            if self._permission_tasks:
                for task in list(self._permission_tasks):
                    if not task.done():
                        task.cancel()
                await asyncio.gather(*list(self._permission_tasks), return_exceptions=True)
                self._permission_tasks.clear()
            if self._prompt_task is not None and not self._prompt_task.done():
                self._prompt_task.cancel()
                with contextlib.suppress(asyncio.CancelledError, Exception):
                    await self._prompt_task
            self._proc.clear_active_run(self)


class _AcpSessionProcess:
    """Owns one `agy acp --stdio` subprocess and JSON-RPC 2.0 NDJSON transport."""

    def __init__(
        self,
        *,
        cmd: list[str],
        workspace_root: Path,
    ) -> None:
        self._cmd = cmd
        self.workspace_root = workspace_root
        self.acp_session_id: str = ""
        self.available_models: set[str] = set()
        self.current_model_id: str | None = None

        self._proc: asyncio.subprocess.Process | None = None
        self._write_lock = asyncio.Lock()
        self._next_req_id = 0
        self._pending: dict[int | str, asyncio.Future[dict[str, Any]]] = {}
        self._active_run: _AcpRunHandle | None = None
        self._update_sink: Callable[[dict[str, Any]], None] | None = None
        self._reader_task: asyncio.Task[None] | None = None
        self._stderr_task: asyncio.Task[None] | None = None
        self._stderr_tail: deque[str] = deque(maxlen=50)
        self._closed = False

    @property
    def is_alive(self) -> bool:
        return (
            not self._closed
            and self._proc is not None
            and self._proc.returncode is None
        )

    def set_active_run(self, handle: _AcpRunHandle) -> None:
        self._active_run = handle

    def clear_active_run(self, handle: _AcpRunHandle) -> None:
        if self._active_run is handle:
            self._active_run = None

    def set_update_sink(self, sink: Callable[[dict[str, Any]], None] | None) -> None:
        self._update_sink = sink

    def _apply_models_info(self, result: dict[str, Any]) -> None:
        models_info = result.get("models") or {}
        if isinstance(models_info, dict):
            avail = models_info.get("availableModels") or []
            self.available_models = {
                str(m["modelId"])
                for m in avail
                if isinstance(m, dict) and m.get("modelId")
            }
            cur = models_info.get("currentModelId")
            self.current_model_id = str(cur) if cur else None

    async def start_control(self) -> dict[str, Any]:
        """Spawn the ACP process and complete `initialize`, returning `agentCapabilities`."""
        env = dict(os.environ)
        env.setdefault("PYTHONUTF8", "1")
        self._proc = await asyncio.create_subprocess_exec(
            *self._cmd,
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
            cwd=str(self.workspace_root),
            env=env,
            limit=ACP_READLINE_LIMIT,
        )
        assert self._proc.stdin is not None
        assert self._proc.stdout is not None
        assert self._proc.stderr is not None

        self._reader_task = asyncio.create_task(
            self._stdout_loop(),
            name=f"acp-stdout-{self._proc.pid}",
        )
        self._stderr_task = asyncio.create_task(
            self._stderr_loop(),
            name=f"acp-stderr-{self._proc.pid}",
        )

        try:
            init_resp = await asyncio.wait_for(
                self.request(
                    "initialize",
                    {
                        "protocolVersion": 1,
                        "clientCapabilities": {},
                        "clientInfo": {"name": "agy-bridge", "version": __version__},
                    },
                ),
                timeout=ACP_HANDSHAKE_TIMEOUT,
            )
            if "error" in init_resp and init_resp["error"] is not None:
                raise BridgeError(
                    500,
                    ErrorCode.AGENT_RUNTIME_ERROR,
                    f"Antigravity ACP initialize failed: {init_resp['error']}",
                )
            init_result = init_resp.get("result") or {}
            caps = init_result.get("agentCapabilities")
            return caps if isinstance(caps, dict) else {}
        except Exception:
            await self.close()
            raise

    async def start(
        self,
        *,
        preferred_model: str | None = None,
        resume_session_id: str | None = None,
    ) -> None:
        await self.start_control()
        try:
            loaded = False
            result: dict[str, Any] = {}
            if resume_session_id:
                load_resp = await asyncio.wait_for(
                    self.request(
                        "session/load",
                        {
                            "sessionId": resume_session_id,
                            "cwd": str(self.workspace_root),
                            "mcpServers": [],
                        },
                    ),
                    timeout=ACP_HANDSHAKE_TIMEOUT,
                )
                err = load_resp.get("error")
                if err is None:
                    result = load_resp.get("result") or {}
                    self.acp_session_id = str(result.get("sessionId") or resume_session_id)
                    loaded = True
                elif not _is_session_not_found_error(err):
                    raise BridgeError(
                        500,
                        ErrorCode.AGENT_RUNTIME_ERROR,
                        f"Antigravity ACP session/load failed: {err}",
                    )

            if not loaded:
                sess_resp = await asyncio.wait_for(
                    self.request(
                        "session/new",
                        {
                            "cwd": str(self.workspace_root),
                            "mcpServers": [],
                        },
                    ),
                    timeout=ACP_HANDSHAKE_TIMEOUT,
                )
                if "error" in sess_resp and sess_resp["error"] is not None:
                    raise BridgeError(
                        500,
                        ErrorCode.AGENT_RUNTIME_ERROR,
                        f"Antigravity ACP session/new failed: {sess_resp['error']}",
                    )
                result = sess_resp.get("result") or {}
                session_id = result.get("sessionId")
                if not session_id:
                    raise BridgeError(
                        500,
                        ErrorCode.AGENT_RUNTIME_ERROR,
                        "Antigravity ACP session/new did not return a sessionId",
                    )
                self.acp_session_id = str(session_id)

            self._apply_models_info(result)

            if preferred_model:
                await self.maybe_set_model(preferred_model)
        except Exception:
            await self.close()
            raise

    async def maybe_set_model(self, model_id: str) -> None:
        if not model_id or not self.available_models:
            return
        if model_id not in self.available_models or model_id == self.current_model_id:
            return
        resp = await asyncio.wait_for(
            self.request(
                "session/set_model",
                {
                    "sessionId": self.acp_session_id,
                    "modelId": model_id,
                },
            ),
            timeout=15.0,
        )
        if "error" not in resp or resp["error"] is None:
            self.current_model_id = model_id

    async def send(self, payload: dict[str, Any]) -> None:
        if self._closed or self._proc is None or self._proc.stdin is None:
            raise BridgeError(
                500,
                ErrorCode.AGENT_RUNTIME_ERROR,
                "Antigravity ACP process stdin is closed",
            )
        encoded = (json.dumps(payload, ensure_ascii=False) + "\n").encode("utf-8")
        async with self._write_lock:
            self._proc.stdin.write(encoded)
            await self._proc.stdin.drain()

    async def request(self, method: str, params: dict[str, Any]) -> dict[str, Any]:
        self._next_req_id += 1
        req_id = self._next_req_id
        loop = asyncio.get_running_loop()
        future: asyncio.Future[dict[str, Any]] = loop.create_future()
        self._pending[req_id] = future
        try:
            await self.send(
                {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "method": method,
                    "params": params,
                }
            )
            return await future
        finally:
            self._pending.pop(req_id, None)

    async def _stderr_loop(self) -> None:
        assert self._proc is not None and self._proc.stderr is not None
        try:
            while True:
                line = await self._proc.stderr.readline()
                if not line:
                    break
                text = line.decode("utf-8", errors="replace").rstrip()
                if text:
                    self._stderr_tail.append(text)
        except asyncio.CancelledError:
            return
        except Exception:
            return

    async def _stdout_loop(self) -> None:
        assert self._proc is not None and self._proc.stdout is not None
        try:
            while True:
                line = await self._proc.stdout.readline()
                if not line:
                    break
                raw = line.decode("utf-8", errors="replace").strip()
                if not raw:
                    continue
                try:
                    msg = json.loads(raw)
                except json.JSONDecodeError:
                    continue
                if not isinstance(msg, dict):
                    continue

                # 1. JSON-RPC response to our client-to-server request
                if "id" in msg and "method" not in msg:
                    fut = self._pending.pop(msg["id"], None)
                    if fut is not None and not fut.done():
                        fut.set_result(msg)
                    continue

                method = msg.get("method")
                # 2. Server-to-client JSON-RPC request (expects a response)
                if "id" in msg and method:
                    if method == "session/request_permission":
                        if self._active_run is not None:
                            self._active_run.on_permission_request(msg)
                        else:
                            with contextlib.suppress(Exception):
                                await self.send(
                                    {
                                        "jsonrpc": "2.0",
                                        "id": msg["id"],
                                        "result": {"outcome": {"outcome": "cancelled"}},
                                    }
                                )
                    else:
                        with contextlib.suppress(Exception):
                            await self.send(
                                {
                                    "jsonrpc": "2.0",
                                    "id": msg["id"],
                                    "error": {
                                        "code": -32601,
                                        "message": f"Unsupported ACP client method: {method}",
                                    },
                                }
                            )
                    continue

                # 3. Server-to-client notification
                if method == "session/update":
                    params = msg.get("params") or {}
                    update = params.get("update")
                    if isinstance(update, dict):
                        if self._update_sink is not None:
                            self._update_sink(update)
                        elif self._active_run is not None:
                            self._active_run.on_session_update(update)
        except asyncio.CancelledError:
            return
        except Exception as exc:
            self._fail_pending(
                BridgeError(
                    500,
                    ErrorCode.AGENT_RUNTIME_ERROR,
                    f"Antigravity ACP stdout reader failed: {exc}",
                )
            )
            return
        finally:
            if not self._closed:
                stderr_hint = " | ".join(list(self._stderr_tail)[-5:])
                rc = self._proc.returncode if self._proc is not None else None
                detail = f" (rc={rc})" if rc is not None else ""
                if stderr_hint:
                    detail += f": {stderr_hint}"
                eof_err = BridgeError(
                    500,
                    ErrorCode.AGENT_RUNTIME_ERROR,
                    f"Antigravity ACP process exited unexpectedly{detail}",
                )
                self._fail_pending(eof_err)

    def _fail_pending(self, exc: Exception) -> None:
        for fut in list(self._pending.values()):
            if not fut.done():
                fut.set_exception(exc)
        self._pending.clear()
        if self._active_run is not None:
            self._active_run.on_process_eof(exc)

    async def close(self) -> None:
        if self._closed:
            return
        self._closed = True

        proc = self._proc
        if proc is not None and proc.returncode is None:
            if self.acp_session_id and proc.stdin is not None:
                with contextlib.suppress(Exception):
                    data = (
                        json.dumps(
                            {
                                "jsonrpc": "2.0",
                                "method": "session/close",
                                "params": {"sessionId": self.acp_session_id},
                            },
                            ensure_ascii=False,
                        )
                        + "\n"
                    ).encode("utf-8")
                    proc.stdin.write(data)
                    await proc.stdin.drain()
            if proc.stdin is not None:
                with contextlib.suppress(Exception):
                    proc.stdin.close()
            with contextlib.suppress(ProcessLookupError, Exception):
                proc.terminate()
            try:
                await asyncio.wait_for(proc.wait(), timeout=ACP_CLOSE_TIMEOUT)
            except asyncio.TimeoutError:
                with contextlib.suppress(ProcessLookupError, Exception):
                    proc.kill()
                with contextlib.suppress(Exception):
                    await asyncio.wait_for(proc.wait(), timeout=2.0)

        for task in (self._reader_task, self._stderr_task):
            if task is not None and not task.done():
                task.cancel()
                with contextlib.suppress(asyncio.CancelledError, Exception):
                    await task

        for fut in list(self._pending.values()):
            if not fut.done():
                fut.cancel()
        self._pending.clear()


class AgyAcpAdapter(AgentAdapter):
    """AgentAdapter backed by local `agy acp --stdio` subprocesses (no GEMINI_API_KEY)."""

    def __init__(
        self,
        *,
        settings: BridgeSettings,
        approval_manager: ApprovalManager,
        command_override: Sequence[str] | None = None,
        list_cache_ttl: float = 5.0,
    ) -> None:
        self._settings = settings
        self._approvals = approval_manager
        self._command_override = list(command_override) if command_override is not None else None
        self._sessions: dict[str, _AcpSessionProcess] = {}
        self._lock = asyncio.Lock()
        self._list_cache_ttl = max(0.0, float(list_cache_ttl))
        self._list_cache_lock = asyncio.Lock()
        self._list_cache_items: list[ExternalSessionInfo] | None = None
        self._list_cache_ts: float = 0.0

    def _invalidate_list_cache(self) -> None:
        self._list_cache_items = None
        self._list_cache_ts = 0.0

    @property
    def status_label(self) -> str:
        return "agy_acp"

    def _build_command(self) -> list[str]:
        if self._command_override is not None:
            return list(self._command_override)
        binary = discover_agy_binary(self._settings.sdk.agy_bin)
        return [binary, "acp", "--stdio"]

    def _resolve_model_id(self, model_alias: str) -> str:
        return self._settings.sdk.model_map.get(model_alias, model_alias)

    async def list_external_sessions(
        self, workspace_root: Path | None = None
    ) -> list[ExternalSessionInfo]:
        """List local `agy` sessions via ACP `session/list` with short TTL caching."""
        async with self._list_cache_lock:
            now = time.monotonic()
            if (
                self._list_cache_ttl > 0.0
                and self._list_cache_items is not None
                and (now - self._list_cache_ts) < self._list_cache_ttl
            ):
                all_items = list(self._list_cache_items)
            else:
                spawn_cwd = Path.cwd()
                if workspace_root is not None:
                    try:
                        spawn_cwd = workspace_root.resolve(strict=True)
                    except OSError:
                        spawn_cwd = Path.cwd()

                proc = _AcpSessionProcess(cmd=self._build_command(), workspace_root=spawn_cwd)
                all_items = []
                try:
                    caps = await proc.start_control()
                    sess_caps = (
                        caps.get("sessionCapabilities")
                        or caps.get("session_capabilities")
                        or {}
                    )
                    supports_list = (
                        isinstance(sess_caps, dict) and "list" in sess_caps
                    ) or bool(caps.get("listSessions"))

                    if supports_list:
                        cursor: str | None = None
                        seen_cursors: set[str] = set()
                        for _ in range(20):
                            params: dict[str, Any] = {}
                            if cursor:
                                params["cursor"] = cursor
                            resp = await asyncio.wait_for(
                                proc.request("session/list", params),
                                timeout=ACP_HANDSHAKE_TIMEOUT,
                            )
                            if resp.get("error") is not None:
                                break
                            result = resp.get("result") or {}
                            raw_sessions = result.get("sessions") or []
                            for raw in raw_sessions:
                                if not isinstance(raw, dict):
                                    continue
                                ext_id = str(raw.get("sessionId") or "").strip()
                                if not ext_id:
                                    continue
                                all_items.append(
                                    ExternalSessionInfo(
                                        external_session_id=ext_id,
                                        cwd=str(raw.get("cwd") or ""),
                                        title=str(raw.get("title") or "").strip(),
                                        updated_at=str(raw.get("updatedAt") or "").strip(),
                                        model=str(raw["model"]) if raw.get("model") else None,
                                    )
                                )
                            next_cursor = result.get("nextCursor")
                            if not next_cursor or str(next_cursor) in seen_cursors:
                                break
                            cursor = str(next_cursor)
                            seen_cursors.add(cursor)
                finally:
                    await proc.close()

                self._list_cache_items = list(all_items)
                self._list_cache_ts = time.monotonic()

        if workspace_root is None:
            return all_items

        target_norm = normalize_acp_path(workspace_root)
        return [
            item
            for item in all_items
            if normalize_acp_path(item.cwd) == target_norm
        ]

    async def load_external_history(
        self, external_session_id: str, workspace_root: Path
    ) -> list[ExternalHistoryItem]:
        """Load ordered history for an existing `agy` conversation via ACP `session/load`."""
        resolved_root = workspace_root.resolve(strict=True)
        proc = _AcpSessionProcess(cmd=self._build_command(), workspace_root=resolved_root)
        collected: list[dict[str, Any]] = []
        try:
            proc.set_update_sink(collected.append)
            await proc.start_control()
            load_resp = await asyncio.wait_for(
                proc.request(
                    "session/load",
                    {
                        "sessionId": external_session_id,
                        "cwd": str(resolved_root),
                        "mcpServers": [],
                    },
                ),
                timeout=ACP_HANDSHAKE_TIMEOUT,
            )
            if load_resp.get("error") is not None:
                raise BridgeError(
                    500,
                    ErrorCode.AGENT_RUNTIME_ERROR,
                    f"Antigravity ACP session/load failed: {load_resp['error']}",
                )
            return _parse_acp_history_updates(collected)
        finally:
            proc.set_update_sink(None)
            await proc.close()

    async def _get_or_create_session(self, ctx: RunContext) -> _AcpSessionProcess:
        resolved_root = ctx.workspace_root.resolve(strict=True)
        preferred_model = self._resolve_model_id(ctx.model)

        stale: _AcpSessionProcess | None = None
        async with self._lock:
            existing = self._sessions.get(ctx.session_id)
            if existing is not None:
                if existing.is_alive and existing.workspace_root == resolved_root:
                    await existing.maybe_set_model(preferred_model)
                    return existing
                stale = self._sessions.pop(ctx.session_id, None)

        if stale is not None:
            await stale.close()

        resume_id = (
            ctx.sdk_conversation_id
            if ctx.external_bound and ctx.sdk_conversation_id
            else None
        )
        cmd = self._build_command()
        proc = _AcpSessionProcess(cmd=cmd, workspace_root=resolved_root)
        await proc.start(preferred_model=preferred_model, resume_session_id=resume_id)

        async with self._lock:
            # Guard against concurrent startup for the same session_id
            prev = self._sessions.get(ctx.session_id)
            if prev is not None and prev.is_alive:
                await proc.close()
                return prev
            self._sessions[ctx.session_id] = proc

        if ctx.on_conversation_bound is not None and (
            not ctx.external_bound or proc.acp_session_id != ctx.sdk_conversation_id
        ):
            await ctx.on_conversation_bound(proc.acp_session_id)
            self._invalidate_list_cache()

        return proc

    async def start_run(self, ctx: RunContext, prompt: str) -> AgentRunHandle:
        session_proc = await self._get_or_create_session(ctx)
        handle = _AcpRunHandle(
            session_proc=session_proc,
            ctx=ctx,
            prompt=prompt,
            approval_manager=self._approvals,
            readonly_allowlist={
                t.lower() for t in self._settings.approval.readonly_tool_allowlist
            },
            approval_timeout=float(self._settings.approval.timeout_seconds),
            args_max_bytes=self._settings.limits.tool_args_max_bytes,
            output_max_bytes=self._settings.limits.tool_output_max_bytes,
        )
        session_proc.set_active_run(handle)
        handle.start()
        return handle

    async def close_session(self, session_id: str) -> None:
        async with self._lock:
            proc = self._sessions.pop(session_id, None)
        if proc is not None:
            await proc.close()

    async def close_all(self) -> None:
        async with self._lock:
            procs = list(self._sessions.values())
            self._sessions.clear()
        for proc in procs:
            with contextlib.suppress(Exception):
                await proc.close()
