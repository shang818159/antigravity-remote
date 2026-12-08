"""Unit and integration tests for Desktop Antigravity 2.0 two-way control & live DB watcher."""

from __future__ import annotations

import asyncio
import json
import sqlite3
import subprocess
import sys
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any
from unittest.mock import AsyncMock, patch

import pytest
from fastapi.testclient import TestClient

from agy_bridge.app import create_app
from agy_bridge.config import WorkspaceConfig
from agy_bridge.schemas.common import ErrorCode
from agy_bridge.workspace.desktop_controller import (
    DesktopController,
    DesktopControlResult,
    _parse_json_stdout,
)
from agy_bridge.workspace.desktop_reader import (
    STEP_STATUS_CANCELED,
    STEP_STATUS_DONE,
    STEP_STATUS_ERROR,
    STEP_STATUS_RUNNING,
    STEP_TYPE_PLANNER_RESPONSE,
    STEP_TYPE_TOOL_EXECUTION,
    STEP_TYPE_USER_INPUT,
    DesktopConversationReader,
    db_file_fingerprint,
)
from tests.conftest import init_git_repo, make_test_settings, pair_and_get_headers
from tests.test_dashboard_and_desktop import (
    _create_desktop_db,
    _make_standard_steps,
    _pb_bytes,
    _pb_str,
    _pb_timestamp,
    _pb_varint,
)


class FakeDesktopController(DesktopController):
    """In-memory mock DesktopController recording calls and returning scripted outcomes."""

    def __init__(self, *, enabled: bool = True) -> None:
        super().__init__(enabled=enabled)
        self.check_calls: int = 0
        self.send_calls: list[dict[str, str]] = []
        self.stop_calls: list[dict[str, str]] = []
        self.next_check_result = DesktopControlResult(
            ok=True, code="OK", message="桌面端正常", details={"running": True, "locked": False}
        )
        self.next_send_result = DesktopControlResult(
            ok=True, code="OK", message="已成功发送到桌面端 Antigravity。", details={"confirmed": True}
        )
        self.next_stop_result = DesktopControlResult(
            ok=True, code="OK", message="已请求停止桌面端 Antigravity 生成。", details={}
        )

    async def check(self) -> DesktopControlResult:
        self.check_calls += 1
        return self.next_check_result

    async def send(
        self,
        *,
        title: str = "",
        text: str,
        conversation_id: str = "",
    ) -> DesktopControlResult:
        self.send_calls.append(
            {"conversation_id": conversation_id, "title": title, "text": text}
        )
        return self.next_send_result

    async def stop(
        self,
        *,
        title: str = "",
        conversation_id: str = "",
    ) -> DesktopControlResult:
        self.stop_calls.append({"conversation_id": conversation_id, "title": title})
        return self.next_stop_result


def _upsert_step(
    db_path: Path,
    *,
    idx: int,
    step_type: int,
    status: int,
    meta: bytes,
    payload: bytes,
    err_blob: bytes | None = None,
    wal_mode: bool = False,
) -> None:
    con = sqlite3.connect(str(db_path))
    if wal_mode:
        con.execute("PRAGMA journal_mode=WAL;")
    con.execute(
        """
        INSERT INTO steps (idx, step_type, status, metadata, error_details, step_payload)
        VALUES (?, ?, ?, ?, ?, ?)
        ON CONFLICT(idx) DO UPDATE SET
            step_type = excluded.step_type,
            status = excluded.status,
            metadata = excluded.metadata,
            error_details = excluded.error_details,
            step_payload = excluded.step_payload
        """,
        (idx, step_type, status, meta, err_blob, payload),
    )
    con.commit()
    con.close()


def _user_step_payload(text: str) -> bytes:
    return _pb_varint(1, STEP_TYPE_USER_INPUT) + _pb_bytes(19, _pb_str(2, text))


def _planner_step_payload(
    *,
    thought: str = "",
    response: str = "",
    tool_calls: list[tuple[str, str, dict[str, Any]]] | None = None,
) -> bytes:
    inner = b""
    if response:
        inner += _pb_str(1, response)
    if thought:
        inner += _pb_str(3, thought)
    for tc_id, tc_name, tc_args in tool_calls or []:
        tc_pb = (
            _pb_str(1, tc_id)
            + _pb_str(2, tc_name)
            + _pb_str(3, json.dumps(tc_args, ensure_ascii=False))
        )
        inner += _pb_bytes(7, tc_pb)
    return _pb_varint(1, STEP_TYPE_PLANNER_RESPONSE) + _pb_bytes(20, inner)


def _tool_exec_payload(
    *,
    ts: int,
    call_id: str,
    tool_name: str,
    args: dict[str, Any],
    output: str,
) -> tuple[bytes, bytes]:
    tc_pb = (
        _pb_str(1, call_id)
        + _pb_str(2, tool_name)
        + _pb_str(3, json.dumps(args, ensure_ascii=False))
    )
    meta = _pb_bytes(1, _pb_timestamp(ts)) + _pb_bytes(4, tc_pb)
    tool_res = _pb_bytes(2, _pb_str(1, output))
    payload = (
        _pb_varint(1, STEP_TYPE_TOOL_EXECUTION)
        + _pb_bytes(5, meta)
        + _pb_bytes(140, tool_res)
    )
    return meta, payload


def _receive_until(ws, predicate, *, max_frames: int = 40) -> list[dict[str, Any]]:
    frames: list[dict[str, Any]] = []
    for _ in range(max_frames):
        ev = ws.receive_json()
        frames.append(ev)
        if predicate(ev, frames):
            return frames
    raise AssertionError(f"Condition not met within {max_frames} frames; got: {frames}")


# ---------------------------------------------------------------------------
# 1. DesktopController unit tests (subprocess safety, UTF-8 temp file, JSON parsing)
# ---------------------------------------------------------------------------


def test_parse_json_stdout_skips_noise_lines():
    raw = "WARNING: some module notice\nnot json\n{\"ok\": true, \"code\": \"OK\", \"message\": \"成功\"}\n"
    parsed = _parse_json_stdout(raw)
    assert parsed == {"ok": True, "code": "OK", "message": "成功"}
    assert _parse_json_stdout("no json here") is None


@pytest.mark.asyncio
async def test_desktop_controller_disabled_and_utf8_temp_file_cleanup(tmp_path: Path):
    disabled = DesktopController(enabled=False)
    res_dis = await disabled.check()
    assert res_dis.ok is False
    assert res_dis.code == ErrorCode.DESKTOP_CONTROL_ERROR.value

    fake_script = tmp_path / "ctrl.ps1"
    fake_script.write_text("# dummy\n", encoding="utf-8")

    captured_argv: list[str] = []
    captured_text: list[str] = []
    captured_file_path: list[Path] = []

    class FakeProc:
        returncode = 0

        async def communicate(self):
            payload = {
                "ok": True,
                "code": "OK",
                "message": "已成功发送到桌面端 Antigravity。",
                "details": {"confirmed": True},
            }
            return json.dumps(payload, ensure_ascii=False).encode("utf-8"), b""

    async def fake_create_subprocess_exec(*argv, **kwargs):
        captured_argv.extend(str(a) for a in argv)
        assert "shell" not in kwargs
        if "-TextFile" in argv:
            tf_idx = argv.index("-TextFile") + 1
            p = Path(argv[tf_idx])
            captured_file_path.append(p)
            captured_text.append(p.read_text(encoding="utf-8"))
        return FakeProc()

    ctrl = DesktopController(enabled=True, script_path=fake_script)
    with patch("sys.platform", "win32"), patch(
        "asyncio.create_subprocess_exec", side_effect=fake_create_subprocess_exec
    ):
        res = await ctrl.send(
            conversation_id="11111111-1111-1111-1111-111111111111",
            title="中文对话标题",
            text="你好，请帮我修复这个 Bug！\n第二行",
        )

    assert res.ok is True
    assert res.code == "OK"
    assert captured_argv[0] == "powershell.exe"
    assert "-NoProfile" in captured_argv
    assert "-NonInteractive" in captured_argv
    assert "-ExecutionPolicy" in captured_argv
    assert "Bypass" in captured_argv
    assert "-File" in captured_argv
    assert captured_text == ["你好，请帮我修复这个 Bug！\n第二行"]
    # Temporary UTF-8 prompt file MUST be cleaned up in finally
    assert len(captured_file_path) == 1
    assert not captured_file_path[0].exists()


# ---------------------------------------------------------------------------
# 2. DesktopConversationReader incremental snapshot, WAL detection & active status
# ---------------------------------------------------------------------------


def test_desktop_reader_snapshot_wal_fingerprint_and_status_detection(tmp_path: Path):
    desktop_dir = tmp_path / "antigravity"
    ws_dir = tmp_path / "repo"
    ws_dir.mkdir()
    now_ts = int(datetime.now(timezone.utc).timestamp()) - 300
    cid = "22222222-2222-2222-2222-222222222222"

    db_path = _create_desktop_db(
        desktop_dir,
        cid=cid,
        workspace_uri=ws_dir.resolve().as_uri(),
        created_ts=now_ts,
        steps=_make_standard_steps(now_ts),
        gen_rows=[(0, "gemini-4-neon", 1000, 2000, 500)],
        title="WAL Test Chat",
    )

    reader = DesktopConversationReader(desktop_dir)
    fp1 = db_file_fingerprint(db_path)
    assert fp1 is not None

    snap_idle = reader.load_snapshot(cid, after_idx=3)
    assert snap_idle is not None
    assert snap_idle.is_running is False
    assert snap_idle.max_step_idx == 3

    # Append an active RUNNING step in WAL mode and verify fingerprint + is_running
    _upsert_step(
        db_path,
        idx=4,
        step_type=STEP_TYPE_PLANNER_RESPONSE,
        status=STEP_STATUS_RUNNING,
        meta=_pb_bytes(1, _pb_timestamp(now_ts + 20)),
        payload=_planner_step_payload(thought="正在思考", response="部分回答"),
        wal_mode=True,
    )
    fp2 = db_file_fingerprint(db_path)
    assert fp2 is not None
    assert fp2 != fp1

    snap_running = reader.load_snapshot(cid, after_idx=3)
    assert snap_running is not None
    assert snap_running.is_running is True
    assert len(snap_running.steps) == 1
    assert snap_running.steps[0].idx == 4
    assert snap_running.steps[0].is_active is True
    assert snap_running.steps[0].thought_text == "正在思考"
    assert snap_running.steps[0].response_text == "部分回答"

    # terminal_only=True must stop before the active step 4
    hist_term = reader.load_history(cid, terminal_only=True)
    assert max(e.step_idx for e in hist_term) == 3

    # Mark step 4 as CANCELED
    _upsert_step(
        db_path,
        idx=4,
        step_type=STEP_TYPE_PLANNER_RESPONSE,
        status=STEP_STATUS_CANCELED,
        meta=_pb_bytes(1, _pb_timestamp(now_ts + 25)),
        payload=_planner_step_payload(thought="正在思考", response="部分回答"),
        wal_mode=True,
    )
    snap_canceled = reader.load_snapshot(cid, after_idx=3)
    assert snap_canceled is not None
    assert snap_canceled.is_running is False
    assert snap_canceled.has_canceled_tail is True

    # Mark step 4 as ERROR
    _upsert_step(
        db_path,
        idx=4,
        step_type=STEP_TYPE_PLANNER_RESPONSE,
        status=STEP_STATUS_ERROR,
        meta=_pb_bytes(1, _pb_timestamp(now_ts + 26)),
        payload=_planner_step_payload(response=""),
        err_blob=b"err",
        wal_mode=True,
    )
    snap_err = reader.load_snapshot(cid, after_idx=3)
    assert snap_err is not None
    assert snap_err.is_running is False
    assert snap_err.has_error_tail is True


# ---------------------------------------------------------------------------
# 3. End-to-end two-way desktop sessions, live watcher streaming & deduplication
# ---------------------------------------------------------------------------


def test_desktop_two_way_send_live_streaming_dedup_and_delete_protection(tmp_path: Path):
    ws_dir = tmp_path / "ws_live"
    init_git_repo(ws_dir)
    desktop_dir = tmp_path / "desktop_ag"
    now_ts = int(datetime.now(timezone.utc).timestamp()) - 180
    cid = "33333333-3333-3333-3333-333333333333"
    cid_arch = "44444444-4444-4444-4444-444444444444"

    db_path = _create_desktop_db(
        desktop_dir,
        cid=cid,
        workspace_uri=ws_dir.resolve().as_uri(),
        created_ts=now_ts,
        steps=_make_standard_steps(now_ts),
        gen_rows=[(0, "gemini-4-neon", 5_000, 15_000, 1_000)],
        title="桌面双向会话",
        archived=False,
    )
    _create_desktop_db(
        desktop_dir,
        cid=cid_arch,
        workspace_uri=ws_dir.resolve().as_uri(),
        created_ts=now_ts - 600,
        steps=_make_standard_steps(now_ts - 600),
        gen_rows=[(0, "gemini-4-neon", 5_000, 15_000, 1_000)],
        title="已归档桌面会话",
        archived=True,
    )

    fake_ctrl = FakeDesktopController(enabled=True)
    settings = make_test_settings(
        tmp_path,
        workspaces=[WorkspaceConfig(id="ws_live", name="Live", root_path=ws_dir)],
        desktop_antigravity_dir=desktop_dir,
        desktop_control_enabled=True,
        desktop_poll_interval_seconds=0.06,
    )
    app = create_app(settings, desktop_controller_override=fake_ctrl)

    with TestClient(app) as client:
        headers, _ = pair_and_get_headers(client, app)

        # (a) Non-archived desktop session is source="desktop", read_only=False; archived is read_only=True
        r_all = client.get(
            "/api/v1/sessions",
            params={"include_archived": "true"},
            headers=headers,
        )
        assert r_all.status_code == 200
        by_title = {s["title"]: s for s in r_all.json()["sessions"]}
        active_sess = by_title["桌面双向会话"]
        arch_sess = by_title["已归档桌面会话"]
        assert active_sess["source"] == "desktop"
        assert active_sess["read_only"] is False
        assert arch_sess["source"] == "desktop"
        assert arch_sess["read_only"] is True
        desk_sid = active_sess["session_id"]

        # DELETE on desktop session MUST remain forbidden even when read_only=False
        r_del = client.delete(f"/api/v1/sessions/{desk_sid}", headers=headers)
        assert r_del.status_code == 403
        assert r_del.json()["error"]["code"] == "SESSION_READ_ONLY"
        assert db_path.exists()

        # (b) Subscribe over WS, send prompt, and stream live incremental DB mutations
        with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
            ws.send_json({"type": "subscribe_session", "session_id": desk_sid, "last_seq": 0})
            init_frames = _receive_until(ws, lambda ev, _: ev["type"] == "sync_complete")
            assert len(init_frames[:-1]) == 7

            # Send prompt -> triggers DesktopController.send
            prompt_text = "请继续优化桌面端同步逻辑"
            ws.send_json(
                {
                    "type": "send_prompt",
                    "session_id": desk_sid,
                    "client_msg_id": "mobile-msg-1",
                    "text": prompt_text,
                }
            )
            prompt_frames = _receive_until(
                ws,
                lambda ev, all_f: any(f["type"] == "run_started" for f in all_f)
                and ev["type"] == "session_updated",
            )
            assert [f["type"] for f in prompt_frames] == [
                "user_message",
                "run_started",
                "session_updated",
            ]
            assert prompt_frames[0]["payload"]["text"] == prompt_text
            assert len(fake_ctrl.send_calls) == 1
            assert fake_ctrl.send_calls[0] == {
                "conversation_id": cid,
                "title": "桌面双向会话",
                "text": prompt_text,
            }

            # Step 4: Desktop writes matching USER_INPUT + Step 5 RUNNING planner with partial thought
            t0 = int(datetime.now(timezone.utc).timestamp())
            _upsert_step(
                db_path,
                idx=4,
                step_type=STEP_TYPE_USER_INPUT,
                status=STEP_STATUS_DONE,
                meta=_pb_bytes(1, _pb_timestamp(t0)),
                payload=_user_step_payload(prompt_text),
                wal_mode=True,
            )
            _upsert_step(
                db_path,
                idx=5,
                step_type=STEP_TYPE_PLANNER_RESPONSE,
                status=STEP_STATUS_RUNNING,
                meta=_pb_bytes(1, _pb_timestamp(t0 + 1)),
                payload=_planner_step_payload(thought="先分析现状"),
                wal_mode=True,
            )

            f_th1 = _receive_until(ws, lambda ev, _: ev["type"] == "thought_delta")
            # Must NOT emit a duplicate user_message for step 4!
            assert all(f["type"] != "user_message" for f in f_th1)
            assert [f["type"] for f in f_th1] == ["block_started", "thought_delta"]
            assert f_th1[1]["payload"]["delta"] == "先分析现状"
            assert f_th1[1]["payload"]["offset"] == 0

            # Update Step 5: more thought + tool call (closes thought & starts tool_call)
            _upsert_step(
                db_path,
                idx=5,
                step_type=STEP_TYPE_PLANNER_RESPONSE,
                status=STEP_STATUS_DONE,
                meta=_pb_bytes(1, _pb_timestamp(t0 + 2)),
                payload=_planner_step_payload(
                    thought="先分析现状，准备读取文件",
                    tool_calls=[("call_live_1", "read_file", {"Path": "bridge.py"})],
                ),
                wal_mode=True,
            )
            f_tc_start = _receive_until(ws, lambda ev, _: ev["type"] == "tool_call_started")
            types_mid = [f["type"] for f in f_tc_start]
            assert "thought_delta" in types_mid
            assert "block_finished" in types_mid
            assert types_mid[-1] == "tool_call_started"
            th_delta2 = next(f for f in f_tc_start if f["type"] == "thought_delta")
            assert th_delta2["payload"]["delta"] == "，准备读取文件"
            assert th_delta2["payload"]["offset"] == len("先分析现状")

            # Step 6: Tool execution completes
            meta_t6, pay_t6 = _tool_exec_payload(
                ts=t0 + 3,
                call_id="call_live_1",
                tool_name="read_file",
                args={"Path": "bridge.py"},
                output="ok_content\n",
            )
            _upsert_step(
                db_path,
                idx=6,
                step_type=STEP_TYPE_TOOL_EXECUTION,
                status=STEP_STATUS_DONE,
                meta=meta_t6,
                payload=pay_t6,
                wal_mode=True,
            )
            f_tc_fin = _receive_until(ws, lambda ev, _: ev["type"] == "tool_call_finished")
            # Tool call was already started in step 5 -> no duplicate tool_call_started!
            assert [f["type"] for f in f_tc_fin] == ["tool_call_finished"]
            assert f_tc_fin[0]["payload"]["call_id"] == "call_live_1"
            assert f_tc_fin[0]["payload"]["status"] == "ok"
            assert f_tc_fin[0]["payload"]["output_preview"] == "ok_content\n"

            # Step 7: Final planner text streams in two chunks then finishes run
            _upsert_step(
                db_path,
                idx=7,
                step_type=STEP_TYPE_PLANNER_RESPONSE,
                status=STEP_STATUS_RUNNING,
                meta=_pb_bytes(1, _pb_timestamp(t0 + 4)),
                payload=_planner_step_payload(response="优化"),
                wal_mode=True,
            )
            f_tx1 = _receive_until(ws, lambda ev, _: ev["type"] == "token_delta")
            assert [f["type"] for f in f_tx1] == ["block_started", "token_delta"]
            assert f_tx1[1]["payload"]["delta"] == "优化"
            assert f_tx1[1]["payload"]["offset"] == 0

            _upsert_step(
                db_path,
                idx=7,
                step_type=STEP_TYPE_PLANNER_RESPONSE,
                status=STEP_STATUS_DONE,
                meta=_pb_bytes(1, _pb_timestamp(t0 + 5)),
                payload=_planner_step_payload(response="优化完成！"),
                wal_mode=True,
            )
            f_done = _receive_until(
                ws,
                lambda ev, all_f: any(f["type"] == "run_finished" for f in all_f)
                and ev["type"] == "session_updated",
            )
            assert [f["type"] for f in f_done] == [
                "token_delta",
                "block_finished",
                "run_finished",
                "session_updated",
            ]
            assert f_done[0]["payload"]["delta"] == "完成！"
            assert f_done[0]["payload"]["offset"] == len("优化")
            assert f_done[1]["payload"]["content"] == "优化完成！"
            assert f_done[2]["payload"]["status"] == "completed"
            assert f_done[3]["payload"]["run_state"] == "idle"

        # After WS disconnect & idle run, watcher MUST stop polling automatically
        watcher = app.state.runtime.session_manager.desktop_watcher
        assert watcher is not None
        deadline = time.monotonic() + 2.0
        while desk_sid in watcher.watched_session_ids and time.monotonic() < deadline:
            time.sleep(0.05)
        assert desk_sid not in watcher.watched_session_ids

        # Reopening via REST GET /events and a fresh WS subscribe MUST NOT duplicate anything!
        r_ev1 = client.get(f"/api/v1/sessions/{desk_sid}/events", headers=headers)
        assert r_ev1.status_code == 200
        events_after = r_ev1.json()["events"]
        user_msgs = [e["payload"]["text"] for e in events_after if e["type"] == "user_message"]
        assert user_msgs == ["帮我检查 Bridge 代码", prompt_text]
        text_blocks = [
            e["payload"]["content"]
            for e in events_after
            if e["type"] == "block_finished" and e["payload"]["type"] == "text"
        ]
        assert text_blocks == ["代码检查完成，一切正常！", "优化完成！"]

        with client.websocket_connect("/ws/v1/stream", headers=headers) as ws2:
            ws2.send_json({"type": "subscribe_session", "session_id": desk_sid, "last_seq": 0})
            reopen_frames = _receive_until(ws2, lambda ev, _: ev["type"] == "sync_complete")
            assert len(reopen_frames[:-1]) == len(events_after)


# ---------------------------------------------------------------------------
# 4. Cancel run & structured desktop error handling
# ---------------------------------------------------------------------------


def test_desktop_cancel_run_and_structured_error_codes(tmp_path: Path):
    ws_dir = tmp_path / "ws_err"
    init_git_repo(ws_dir)
    desktop_dir = tmp_path / "desktop_ag"
    now_ts = int(datetime.now(timezone.utc).timestamp()) - 180
    cid = "55555555-5555-5555-5555-555555555555"

    db_path = _create_desktop_db(
        desktop_dir,
        cid=cid,
        workspace_uri=ws_dir.resolve().as_uri(),
        created_ts=now_ts,
        steps=_make_standard_steps(now_ts),
        gen_rows=[(0, "gemini-4-neon", 2_000, 8_000, 400)],
        title="错误与停止测试会话",
        archived=False,
    )

    fake_ctrl = FakeDesktopController(enabled=True)
    settings = make_test_settings(
        tmp_path,
        workspaces=[WorkspaceConfig(id="ws_err", name="Err", root_path=ws_dir)],
        desktop_antigravity_dir=desktop_dir,
        desktop_control_enabled=True,
        desktop_poll_interval_seconds=0.06,
    )
    app = create_app(settings, desktop_controller_override=fake_ctrl)

    with TestClient(app) as client:
        headers, _ = pair_and_get_headers(client, app)
        sessions = client.get("/api/v1/sessions", headers=headers).json()["sessions"]
        desk_sid = sessions[0]["session_id"]

        with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
            ws.send_json({"type": "subscribe_session", "session_id": desk_sid, "last_seq": 0})
            _receive_until(ws, lambda ev, _: ev["type"] == "sync_complete")

            # (a) Test DESKTOP_NOT_RUNNING, DRAFT_IN_BOX, DESKTOP_LOCKED errors
            error_cases = [
                (
                    ErrorCode.DESKTOP_NOT_RUNNING.value,
                    "未检测到运行中的桌面端 Antigravity，请先在电脑上打开 Antigravity 客户端。",
                ),
                (
                    ErrorCode.DRAFT_IN_BOX.value,
                    "桌面端输入框已有未发送草稿，为避免覆盖您的本地输入已拒绝发送。",
                ),
                (
                    ErrorCode.DESKTOP_LOCKED.value,
                    "电脑当前处于锁屏状态，无法操控桌面端 Antigravity，请先解锁电脑。",
                ),
            ]
            for err_code, err_msg in error_cases:
                fake_ctrl.next_send_result = DesktopControlResult(
                    ok=False, code=err_code, message=err_msg
                )
                ws.send_json(
                    {
                        "type": "send_prompt",
                        "session_id": desk_sid,
                        "client_msg_id": "retryable-msg-id",
                        "text": "测试错误重试",
                    }
                )
                err_frame = ws.receive_json()
                assert err_frame["type"] == "error"
                assert err_frame["payload"]["code"] == err_code
                assert err_frame["payload"]["message"] == err_msg

            # (b) After fixing error, retrying with SAME client_msg_id succeeds!
            fake_ctrl.next_send_result = DesktopControlResult(
                ok=True, code="OK", message="已成功发送"
            )
            ws.send_json(
                {
                    "type": "send_prompt",
                    "session_id": desk_sid,
                    "client_msg_id": "retryable-msg-id",
                    "text": "测试错误重试",
                }
            )
            _receive_until(
                ws,
                lambda ev, all_f: any(f["type"] == "run_started" for f in all_f)
                and ev["type"] == "session_updated",
            )

            # (c) Cancel run invokes DesktopController.stop and transitions to cancelled
            ws.send_json({"type": "cancel_run", "session_id": desk_sid})
            # Simulate desktop writing a canceled planner step
            t0 = int(datetime.now(timezone.utc).timestamp())
            _upsert_step(
                db_path,
                idx=4,
                step_type=STEP_TYPE_PLANNER_RESPONSE,
                status=STEP_STATUS_CANCELED,
                meta=_pb_bytes(1, _pb_timestamp(t0)),
                payload=_planner_step_payload(response="已中断"),
                wal_mode=True,
            )
            cancel_frames = _receive_until(
                ws,
                lambda ev, all_f: any(f["type"] == "run_finished" for f in all_f)
                and ev["type"] == "session_updated",
            )
            assert len(fake_ctrl.stop_calls) == 1
            assert fake_ctrl.stop_calls[0] == {
                "conversation_id": cid,
                "title": "错误与停止测试会话",
            }
            fin = next(f for f in cancel_frames if f["type"] == "run_finished")
            assert fin["payload"]["status"] == "cancelled"

            # (d) Stop when nothing running returns STOP_UNAVAILABLE error frame
            fake_ctrl.next_stop_result = DesktopControlResult(
                ok=False,
                code=ErrorCode.STOP_UNAVAILABLE.value,
                message="当前桌面端会话没有正在运行的生成任务可停止。",
            )
            ws.send_json({"type": "cancel_run", "session_id": desk_sid})
            stop_err = ws.receive_json()
            assert stop_err["type"] == "error"
            assert stop_err["payload"]["code"] == ErrorCode.STOP_UNAVAILABLE.value


# ---------------------------------------------------------------------------
# 5. Read-only fallback when desktop_control_enabled=False
# ---------------------------------------------------------------------------


def test_desktop_control_disabled_fallback_is_read_only(tmp_path: Path):
    ws_dir = tmp_path / "ws_ro"
    init_git_repo(ws_dir)
    desktop_dir = tmp_path / "desktop_ag"
    now_ts = int(datetime.now(timezone.utc).timestamp()) - 180
    cid = "66666666-6666-6666-6666-666666666666"

    _create_desktop_db(
        desktop_dir,
        cid=cid,
        workspace_uri=ws_dir.resolve().as_uri(),
        created_ts=now_ts,
        steps=_make_standard_steps(now_ts),
        gen_rows=[(0, "gemini-4-neon", 1_000, 4_000, 200)],
        title="只读回退会话",
        archived=False,
    )

    fake_ctrl = FakeDesktopController(enabled=False)
    settings = make_test_settings(
        tmp_path,
        workspaces=[WorkspaceConfig(id="ws_ro", name="RO", root_path=ws_dir)],
        desktop_antigravity_dir=desktop_dir,
        desktop_control_enabled=False,
    )
    app = create_app(settings, desktop_controller_override=fake_ctrl)

    with TestClient(app) as client:
        headers, _ = pair_and_get_headers(client, app)
        sessions = client.get("/api/v1/sessions", headers=headers).json()["sessions"]
        assert len(sessions) == 1
        assert sessions[0]["source"] == "desktop"
        assert sessions[0]["read_only"] is True
        desk_sid = sessions[0]["session_id"]

        with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
            ws.send_json({"type": "subscribe_session", "session_id": desk_sid, "last_seq": 0})
            _receive_until(ws, lambda ev, _: ev["type"] == "sync_complete")

            ws.send_json(
                {
                    "type": "send_prompt",
                    "session_id": desk_sid,
                    "client_msg_id": "ro-msg-1",
                    "text": "should be rejected",
                }
            )
            err1 = ws.receive_json()
            assert err1["type"] == "error"
            assert err1["payload"]["code"] == ErrorCode.SESSION_READ_ONLY.value

            ws.send_json({"type": "cancel_run", "session_id": desk_sid})
            err2 = ws.receive_json()
            assert err2["type"] == "error"
            assert err2["payload"]["code"] == ErrorCode.SESSION_READ_ONLY.value

        assert fake_ctrl.send_calls == []
        assert fake_ctrl.stop_calls == []


# ---------------------------------------------------------------------------
# 6. PowerShell script syntax, UTF-8 BOM, safety invariants & bilingual UIA matchers
# ---------------------------------------------------------------------------


def _desktop_ctrl_script_path() -> Path:
    return (
        Path(__file__).resolve().parents[1]
        / "src"
        / "agy_bridge"
        / "workspace"
        / "scripts"
        / "antigravity_desktop_ctrl.ps1"
    )


@pytest.mark.skipif(sys.platform != "win32", reason="Windows PowerShell parser check")
def test_desktop_ctrl_ps1_utf8_bom_syntax_and_safety_invariants():
    script_path = _desktop_ctrl_script_path()
    raw = script_path.read_bytes()
    # Windows PowerShell 5.1 requires UTF-8 BOM to parse Chinese string/regex literals cleanly
    assert raw.startswith(b"\xef\xbb\xbf"), "antigravity_desktop_ctrl.ps1 must keep UTF-8 BOM"

    text = raw.decode("utf-8-sig")

    # Safety ordering invariants in `-Action send`
    send_section = text.split("# Action: send", 1)[1]
    draft_idx = send_section.index("DRAFT_IN_BOX")
    paste_idx = send_section.index("Paste-IntoBox")
    send_btn_idx = send_section.index("Find-SendButton")
    enter_fallback_idx = send_section.index("SendWait('{ENTER}')")
    assert draft_idx < paste_idx < send_btn_idx < enter_fallback_idx
    assert "DESKTOP_LOCKED" in text
    assert "finally {" in text and "SetDataObject" in text

    # Official PowerShell Language Parser syntax check (0 parse errors)
    ps_cmd = (
        f"$p = '{str(script_path)}'; "
        "$tokens = $null; $errors = $null; "
        "$null = [System.Management.Automation.Language.Parser]::ParseFile($p, [ref]$tokens, [ref]$errors); "
        "if ($errors -and $errors.Count -gt 0) { "
        "$errors | ForEach-Object { [Console]::Error.WriteLine($_.Message) }; exit 1 "
        "} else { Write-Output 'PS1_SYNTAX_OK' }"
    )
    proc = subprocess.run(
        ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", ps_cmd],
        capture_output=True,
        text=True,
        timeout=15,
        check=False,
    )
    assert proc.returncode == 0, f"PS1 parse failed: {proc.stderr}"
    assert "PS1_SYNTAX_OK" in proc.stdout


@pytest.mark.skipif(sys.platform != "win32", reason="Windows PowerShell helper verification")
def test_desktop_ctrl_ps1_bilingual_uia_label_matchers():
    script_path = _desktop_ctrl_script_path()
    # Load ONLY the pure Test-* function definitions from the parsed PS1 AST and run them in real PowerShell 5.1
    ps_driver = f"""
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$p = '{str(script_path)}'
$tokens = $null
$errors = $null
$ast = [System.Management.Automation.Language.Parser]::ParseFile($p, [ref]$tokens, [ref]$errors)
if ($errors -and $errors.Count -gt 0) {{ exit 2 }}
$funcs = $ast.FindAll({{ param($n) $n -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $n.Name -like 'Test-Is*' }}, $true)
foreach ($f in $funcs) {{ Invoke-Expression $f.Extent.Text }}

$results = [ordered]@{{
  send_en_plain       = (Test-IsSendButtonLabel 'Send message')
  send_en_enter       = (Test-IsSendButtonLabel 'Send message (Enter)')
  send_en_ctrl_enter  = (Test-IsSendButtonLabel 'Send message (Ctrl+Enter)')
  send_en_cmd_enter   = (Test-IsSendButtonLabel 'Send message (Cmd+Enter)')
  send_en_short       = (Test-IsSendButtonLabel 'Send')
  send_en_submit      = (Test-IsSendButtonLabel 'Submit')
  send_zh_plain       = (Test-IsSendButtonLabel '发送消息')
  send_zh_enter       = (Test-IsSendButtonLabel '发送消息 (Enter)')
  send_zh_ctrl_enter  = (Test-IsSendButtonLabel '发送消息 (Ctrl+Enter)')
  send_zh_short       = (Test-IsSendButtonLabel '发送')
  send_zh_trad        = (Test-IsSendButtonLabel '發送訊息')
  send_zh_immediate   = (Test-IsSendButtonLabel '立即发送消息')
  send_zh_submit      = (Test-IsSendButtonLabel '提交')
  reject_feedback_en  = (Test-IsSendButtonLabel 'Send feedback')
  reject_feedback_zh  = (Test-IsSendButtonLabel '发送反馈')
  reject_cancel_send  = (Test-IsSendButtonLabel 'Cancel Sending Message')
  reject_cancel_zh    = (Test-IsSendButtonLabel '取消发送消息')
  reject_queue_en     = (Test-IsSendButtonLabel 'Queue Message')
  reject_queue_zh     = (Test-IsSendButtonLabel '排队发送消息')
  reject_next_queue   = (Test-IsSendButtonLabel 'Send next message in queue')

  ph_en_input         = (Test-IsPlaceholderText 'Message input')
  ph_en_ask           = (Test-IsPlaceholderText 'Ask anything')
  ph_en_full          = (Test-IsPlaceholderText 'Ask anything, @ to mention, / for actions')
  ph_zh_input         = (Test-IsPlaceholderText '消息输入')
  ph_zh_full          = (Test-IsPlaceholderText '输入任何问题，输入 @ 提及，输入 / 执行操作')
  draft_en_real       = (Test-IsPlaceholderText 'Ask anything about Python async')
  draft_zh_real       = (Test-IsPlaceholderText '输入任何问题：帮我解释这段代码')

  box_en              = (Test-IsMessageBoxLabel 'Message input')
  box_zh              = (Test-IsMessageBoxLabel '消息输入')
  box_zh_chat         = (Test-IsMessageBoxLabel '向此对话发送消息')

  stop_en_ctrl_d      = (Test-IsGenerationStopLabel 'Cancel (Ctrl+D)' $false)
  stop_zh_ctrl_d      = (Test-IsGenerationStopLabel '取消 (Ctrl+D)' $false)
  stop_zh_gen         = (Test-IsGenerationStopLabel '取消生成' $false)
  stop_zh_stopping    = (Test-IsGenerationStopLabel '停止生成' $false)
  stop_bare_far       = (Test-IsGenerationStopLabel 'Cancel' $false)
  stop_bare_near      = (Test-IsGenerationStopLabel 'Cancel' $true)
  stop_bare_zh_far    = (Test-IsGenerationStopLabel '取消' $false)
  stop_bare_zh_near   = (Test-IsGenerationStopLabel '取消' $true)
  stop_reject_exec_en = (Test-IsGenerationStopLabel 'Stop execution' $true)
  stop_reject_exec_zh = (Test-IsGenerationStopLabel '停止执行' $true)
  stop_reject_task_en = (Test-IsGenerationStopLabel 'Stop Task' $true)
  stop_reject_task_zh = (Test-IsGenerationStopLabel '停止任务' $true)

  task_en             = (Test-IsTaskStopLabel 'Stop Task')
  task_zh             = (Test-IsTaskStopLabel '停止任务')
  quest_en            = (Test-IsQuestionnaireCancelLabel 'Cancel Questionnaire and Stop the Agent')
  quest_zh            = (Test-IsQuestionnaireCancelLabel '取消问卷并停止智能体')
  sidebar_en          = (Test-IsToggleSidebarLabel 'Toggle Sidebar')
  sidebar_zh          = (Test-IsToggleSidebarLabel '切换侧边栏（有对话需要关注）')
  see_all_en          = (Test-IsSeeAllLabel 'See all (14)')
  see_all_zh          = (Test-IsSeeAllLabel '查看全部 (14)')
  see_all_zh_items    = (Test-IsSeeAllLabel '查看全部 14 项')
}}
[Console]::Out.WriteLine(($results | ConvertTo-Json -Compress))
"""
    proc = subprocess.run(
        ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", ps_driver],
        capture_output=True,
        encoding="utf-8",
        timeout=15,
        check=False,
    )
    assert proc.returncode == 0, f"PS1 helper test failed: {proc.stderr}"
    data = json.loads(proc.stdout.strip())

    # Positive Send button labels (EN + ZH)
    for k in (
        "send_en_plain",
        "send_en_enter",
        "send_en_ctrl_enter",
        "send_en_cmd_enter",
        "send_en_short",
        "send_en_submit",
        "send_zh_plain",
        "send_zh_enter",
        "send_zh_ctrl_enter",
        "send_zh_short",
        "send_zh_trad",
        "send_zh_immediate",
        "send_zh_submit",
    ):
        assert data[k] is True, f"Expected {k}=True"

    # Negative Send button labels
    for k in (
        "reject_feedback_en",
        "reject_feedback_zh",
        "reject_cancel_send",
        "reject_cancel_zh",
        "reject_queue_en",
        "reject_queue_zh",
        "reject_next_queue",
    ):
        assert data[k] is False, f"Expected {k}=False"

    # Placeholders vs real drafts
    for k in ("ph_en_input", "ph_en_ask", "ph_en_full", "ph_zh_input", "ph_zh_full"):
        assert data[k] is True, f"Expected {k}=True"
    for k in ("draft_en_real", "draft_zh_real"):
        assert data[k] is False, f"Expected {k}=False (real user draft must be protected!)"

    # Message box labels
    for k in ("box_en", "box_zh", "box_zh_chat"):
        assert data[k] is True, f"Expected {k}=True"

    # Generation stop vs bare vs excluded buttons
    for k in (
        "stop_en_ctrl_d",
        "stop_zh_ctrl_d",
        "stop_zh_gen",
        "stop_zh_stopping",
        "stop_bare_near",
        "stop_bare_zh_near",
        "task_en",
        "task_zh",
        "quest_en",
        "quest_zh",
        "sidebar_en",
        "sidebar_zh",
        "see_all_en",
        "see_all_zh",
        "see_all_zh_items",
    ):
        assert data[k] is True, f"Expected {k}=True"

    for k in (
        "stop_bare_far",
        "stop_bare_zh_far",
        "stop_reject_exec_en",
        "stop_reject_exec_zh",
        "stop_reject_task_en",
        "stop_reject_task_zh",
    ):
        assert data[k] is False, f"Expected {k}=False"


@pytest.mark.asyncio
async def test_desktop_controller_send_unavailable_preserves_diagnostic_details(tmp_path: Path):
    fake_script = tmp_path / "ctrl.ps1"
    fake_script.write_text("# dummy\n", encoding="utf-8")

    class FakeFailProc:
        returncode = 0

        async def communicate(self):
            payload = {
                "ok": False,
                "code": "SEND_UNAVAILABLE",
                "message": "桌面端发送按钮当前不可用（会话可能正在生成中或等待权限确认）。",
                "details": {
                    "reason": "generation_in_progress",
                    "has_stop_button": True,
                    "send_btn_found": False,
                    "composer_buttons": ["取消 (Ctrl+D)[en=True]"],
                },
            }
            return json.dumps(payload, ensure_ascii=False).encode("utf-8"), b""

    async def fake_exec(*argv, **kwargs):
        assert "shell" not in kwargs
        return FakeFailProc()

    ctrl = DesktopController(enabled=True, script_path=fake_script)
    with patch("sys.platform", "win32"), patch(
        "asyncio.create_subprocess_exec", side_effect=fake_exec
    ):
        res = await ctrl.send(
            conversation_id="77777777-7777-7777-7777-777777777777",
            title="Understanding Hachimi Meme",
            text="你好",
        )

    assert res.ok is False
    assert res.code == ErrorCode.SEND_UNAVAILABLE.value
    assert res.details["reason"] == "generation_in_progress"
    assert res.details["has_stop_button"] is True
    err = res.to_bridge_error()
    assert err.status_code == 503
    assert err.code == ErrorCode.SEND_UNAVAILABLE.value
    assert err.details["composer_buttons"] == ["取消 (Ctrl+D)[en=True]"]
