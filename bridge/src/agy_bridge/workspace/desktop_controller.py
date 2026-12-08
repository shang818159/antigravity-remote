"""Windows UI Automation controller wrapper for Desktop Antigravity 2.0 windows.

Invokes `scripts/antigravity_desktop_ctrl.ps1` via `asyncio.create_subprocess_exec`
(never `shell=True`), passing UTF-8 prompt text strictly via temporary files.
"""

from __future__ import annotations

import asyncio
import json
import logging
import os
import sys
import tempfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from agy_bridge.schemas.common import BridgeError, ErrorCode

logger = logging.getLogger(__name__)

_DEFAULT_SCRIPT_PATH = Path(__file__).resolve().parent / "scripts" / "antigravity_desktop_ctrl.ps1"

_CODE_TO_HTTP_STATUS: dict[str, int] = {
    ErrorCode.DESKTOP_NOT_RUNNING.value: 503,
    ErrorCode.DESKTOP_LOCKED.value: 503,
    ErrorCode.CONVERSATION_NOT_FOUND.value: 404,
    ErrorCode.DRAFT_IN_BOX.value: 409,
    ErrorCode.SEND_UNAVAILABLE.value: 503,
    ErrorCode.STOP_UNAVAILABLE.value: 409,
    ErrorCode.DESKTOP_CONTROL_ERROR.value: 500,
}

_KNOWN_ERROR_CODES = frozenset(_CODE_TO_HTTP_STATUS.keys())


@dataclass(slots=True)
class DesktopControlResult:
    ok: bool
    code: str
    message: str
    details: dict[str, Any] = field(default_factory=dict)

    def to_bridge_error(self) -> BridgeError:
        err_code = self.code if self.code in _KNOWN_ERROR_CODES else ErrorCode.DESKTOP_CONTROL_ERROR.value
        status_code = _CODE_TO_HTTP_STATUS.get(err_code, 500)
        return BridgeError(
            status_code=status_code,
            code=err_code,
            message=self.message or "桌面端 Antigravity 控制失败。",
            details=dict(self.details),
        )


def _parse_json_stdout(stdout_text: str) -> dict[str, Any] | None:
    """Parse the last valid JSON object line emitted by the PowerShell controller."""
    for line in reversed(stdout_text.splitlines()):
        stripped = line.strip()
        if not stripped or not stripped.startswith("{"):
            continue
        try:
            obj = json.loads(stripped)
            if isinstance(obj, dict):
                return obj
        except json.JSONDecodeError:
            continue
    return None


class DesktopController:
    """Controls the local Windows Desktop Antigravity 2.0 window via UI Automation."""

    def __init__(
        self,
        *,
        enabled: bool = True,
        script_path: Path | None = None,
        timeout_seconds: float = 25.0,
    ) -> None:
        self._enabled = enabled
        self._script_path = Path(script_path) if script_path is not None else _DEFAULT_SCRIPT_PATH
        self._timeout_seconds = timeout_seconds
        self._ui_lock = asyncio.Lock()

    @property
    def enabled(self) -> bool:
        return self._enabled

    @property
    def script_path(self) -> Path:
        return self._script_path

    async def _run_script(
        self,
        *,
        action: str,
        conversation_id: str = "",
        title: str = "",
        text: str | None = None,
    ) -> DesktopControlResult:
        if not self._enabled:
            return DesktopControlResult(
                ok=False,
                code=ErrorCode.DESKTOP_CONTROL_ERROR.value,
                message="桌面端远程控制未启用（desktop_control_enabled=false）。",
            )

        if sys.platform != "win32":
            return DesktopControlResult(
                ok=False,
                code=ErrorCode.DESKTOP_CONTROL_ERROR.value,
                message="桌面端窗口控制目前仅支持 Windows 主机。",
                details={"platform": sys.platform},
            )

        if not self._script_path.is_file():
            return DesktopControlResult(
                ok=False,
                code=ErrorCode.DESKTOP_CONTROL_ERROR.value,
                message="未找到桌面端控制脚本 antigravity_desktop_ctrl.ps1。",
                details={"script_path": str(self._script_path)},
            )

        tmp_file_path: str | None = None
        async with self._ui_lock:
            try:
                argv: list[str] = [
                    "powershell.exe",
                    "-STA",
                    "-NoProfile",
                    "-NonInteractive",
                    "-ExecutionPolicy",
                    "Bypass",
                    "-File",
                    str(self._script_path),
                    "-Action",
                    action,
                ]
                if conversation_id:
                    argv.extend(["-ConversationId", conversation_id])
                if title:
                    argv.extend(["-Title", title])
                if text is not None:
                    with tempfile.NamedTemporaryFile(
                        mode="w",
                        encoding="utf-8",
                        suffix=".txt",
                        prefix="agy_prompt_",
                        delete=False,
                    ) as fh:
                        fh.write(text)
                        tmp_file_path = fh.name
                    argv.extend(["-TextFile", tmp_file_path])

                proc = await asyncio.create_subprocess_exec(
                    *argv,
                    stdout=asyncio.subprocess.PIPE,
                    stderr=asyncio.subprocess.PIPE,
                )
                try:
                    stdout_raw, stderr_raw = await asyncio.wait_for(
                        proc.communicate(),
                        timeout=self._timeout_seconds,
                    )
                except asyncio.TimeoutError:
                    try:
                        proc.kill()
                        await proc.wait()
                    except Exception:
                        pass
                    return DesktopControlResult(
                        ok=False,
                        code=ErrorCode.DESKTOP_CONTROL_ERROR.value,
                        message="桌面端控制超时，请确认 Antigravity 桌面窗口未卡死或弹窗阻塞。",
                        details={"action": action, "timeout_seconds": self._timeout_seconds},
                    )

                stdout_text = stdout_raw.decode("utf-8", errors="replace").strip()
                stderr_text = stderr_raw.decode("utf-8", errors="replace").strip()

                parsed = _parse_json_stdout(stdout_text)
                if parsed is None:
                    logger.warning(
                        "Desktop controller (%s) returned non-JSON output (rc=%s): stdout=%r stderr=%r",
                        action,
                        proc.returncode,
                        stdout_text[:300],
                        stderr_text[:300],
                    )
                    return DesktopControlResult(
                        ok=False,
                        code=ErrorCode.DESKTOP_CONTROL_ERROR.value,
                        message="桌面端控制脚本返回异常输出。",
                        details={
                            "action": action,
                            "returncode": proc.returncode,
                            "stderr": stderr_text[:400],
                        },
                    )

                ok = bool(parsed.get("ok", False))
                code = str(parsed.get("code") or ("OK" if ok else ErrorCode.DESKTOP_CONTROL_ERROR.value))
                message = str(parsed.get("message") or ("操作成功" if ok else "桌面端控制失败"))
                details = parsed.get("details")
                if not isinstance(details, dict):
                    details = {}
                if not ok:
                    logger.warning(
                        "Desktop controller (%s) failed: code=%s details=%s",
                        action,
                        code,
                        details,
                    )
                return DesktopControlResult(ok=ok, code=code, message=message, details=details)
            except FileNotFoundError:
                return DesktopControlResult(
                    ok=False,
                    code=ErrorCode.DESKTOP_CONTROL_ERROR.value,
                    message="未在系统中找到 powershell.exe，无法执行桌面端窗口控制。",
                )
            except Exception as exc:
                logger.exception("Desktop controller (%s) raised unexpected error", action)
                return DesktopControlResult(
                    ok=False,
                    code=ErrorCode.DESKTOP_CONTROL_ERROR.value,
                    message=f"桌面端控制发生异常：{exc}",
                )
            finally:
                if tmp_file_path:
                    try:
                        os.unlink(tmp_file_path)
                    except OSError:
                        pass

    async def check(self) -> DesktopControlResult:
        """Check whether Desktop Antigravity is running, unlocked, and UIA-accessible."""
        return await self._run_script(action="check")

    async def send(
        self,
        *,
        title: str = "",
        text: str,
        conversation_id: str = "",
    ) -> DesktopControlResult:
        """Send a UTF-8 prompt into the matching Desktop Antigravity conversation."""
        return await self._run_script(
            action="send",
            conversation_id=conversation_id,
            title=title,
            text=text,
        )

    async def stop(
        self,
        *,
        title: str = "",
        conversation_id: str = "",
    ) -> DesktopControlResult:
        """Stop an active run in the matching Desktop Antigravity conversation."""
        return await self._run_script(
            action="stop",
            conversation_id=conversation_id,
            title=title,
        )
