"""Unit and integration tests for AgyAcpAdapter using a deterministic fake ACP stdio server."""

from __future__ import annotations

import json
import os
import sys
import textwrap
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from agy_bridge.agent.agy_acp_adapter import AgyAcpAdapter, discover_agy_binary
from agy_bridge.app import create_app
from agy_bridge.schemas.common import BridgeError
from tests.conftest import make_test_settings, pair_and_get_headers

FAKE_ACP_SERVER_CODE = textwrap.dedent(
    r'''
    import json
    import os
    import sys
    import threading
    import time
    from pathlib import Path

    # Force UTF-8 stdio on Windows
    sys.stdin.reconfigure(encoding="utf-8")
    sys.stdout.reconfigure(encoding="utf-8", write_through=True)

    log_path = Path(os.environ["FAKE_ACP_LOG"])
    write_lock = threading.Lock()
    perm_responses: dict[str, dict] = {}
    perm_events: dict[str, threading.Event] = {}
    cancel_events: dict[str, threading.Event] = {}
    state_lock = threading.Lock()
    perm_seq = 0

    def record(entry: dict) -> None:
        with log_path.open("a", encoding="utf-8") as fh:
            fh.write(json.dumps(entry, ensure_ascii=False) + "\n")

    def send(msg: dict) -> None:
        line = json.dumps(msg, ensure_ascii=False) + "\n"
        with write_lock:
            sys.stdout.write(line)
            sys.stdout.flush()

    def send_update(session_id: str, update: dict) -> None:
        send({
            "jsonrpc": "2.0",
            "method": "session/update",
            "params": {"sessionId": session_id, "update": update},
        })

    def ask_permission(session_id: str, tool_call: dict) -> dict:
        global perm_seq
        with state_lock:
            perm_seq += 1
            pid = str(perm_seq)
            ev = threading.Event()
            perm_events[pid] = ev

        send({
            "jsonrpc": "2.0",
            "id": pid,
            "method": "session/request_permission",
            "params": {
                "sessionId": session_id,
                "toolCall": tool_call,
                "options": [
                    {"optionId": "allow", "name": "Allow", "kind": "allow_once"},
                    {"optionId": "deny", "name": "Deny", "kind": "reject_once"},
                ],
            },
        })
        ev.wait(timeout=15.0)
        with state_lock:
            resp = perm_responses.pop(pid, {})
            perm_events.pop(pid, None)
        record({"kind": "perm_response", "id": pid, "resp": resp})
        return resp

    def handle_prompt(req_id, params: dict) -> None:
        session_id = params["sessionId"]
        prompt_text = params["prompt"][0]["text"]
        cancel_ev = cancel_events.setdefault(session_id, threading.Event())
        cancel_ev.clear()

        if prompt_text == "stream_and_large_tool":
            send_update(session_id, {
                "sessionUpdate": "agent_thought_chunk",
                "content": {"type": "text", "text": "Thinking part 1. "},
            })
            send_update(session_id, {
                "sessionUpdate": "agent_thought_chunk",
                "content": {"type": "text", "text": "Thinking part 2."},
            })
            send_update(session_id, {
                "sessionUpdate": "agent_message_chunk",
                "content": {"type": "text", "text": "Intro "},
            })
            send_update(session_id, {
                "sessionUpdate": "agent_message_chunk",
                "content": {"type": "text", "text": "text."},
            })
            # Emit a large >80KB line to prove readline buffer > 64KB works
            big_output = "A" * 80_000
            send_update(session_id, {
                "sessionUpdate": "tool_call",
                "toolCallId": "call_large_1",
                "name": "read_file",
                "args": {"AbsolutePath": "hello.py"},
                "status": "in_progress",
            })
            send_update(session_id, {
                "sessionUpdate": "tool_call_update",
                "toolCallId": "call_large_1",
                "name": "read_file",
                "status": "completed",
                "rawOutput": {"output": big_output},
                "content": [{"type": "content", "content": {"type": "text", "text": big_output}}],
            })
            send_update(session_id, {
                "sessionUpdate": "agent_message_chunk",
                "content": {"type": "text", "text": "All done!"},
            })
            send({"jsonrpc": "2.0", "id": req_id, "result": {"stopReason": "end_turn"}})
            return

        if prompt_text.startswith("perm_cmd:"):
            cmd = prompt_text.split(":", 1)[1]
            tc = {
                "sessionUpdate": "tool_call",
                "toolCallId": "call_cmd_1",
                "name": "run_command",
                "args": {"CommandLine": cmd},
                "status": "pending",
            }
            send_update(session_id, dict(tc, status="in_progress"))
            send_update(session_id, tc)
            resp = ask_permission(session_id, tc)
            outcome = (resp.get("result") or {}).get("outcome") or {}
            if outcome.get("outcome") == "selected" and outcome.get("optionId") == "allow":
                send_update(session_id, {
                    "sessionUpdate": "tool_call_update",
                    "toolCallId": "call_cmd_1",
                    "name": "run_command",
                    "status": "completed",
                    "rawOutput": {"output": f"CMD_RAN_OK:{cmd}", "exit_code": 0},
                    "content": [{"type": "content", "content": {"type": "text", "text": f"CMD_RAN_OK:{cmd}"}}],
                })
                send_update(session_id, {
                    "sessionUpdate": "agent_message_chunk",
                    "content": {"type": "text", "text": "Command succeeded."},
                })
                send({"jsonrpc": "2.0", "id": req_id, "result": {"stopReason": "end_turn"}})
            elif outcome.get("outcome") == "cancelled":
                # Wait briefly for session/cancel notification to arrive and be logged
                cancel_ev.wait(timeout=3.0)
                send_update(session_id, {
                    "sessionUpdate": "tool_call_update",
                    "toolCallId": "call_cmd_1",
                    "name": "run_command",
                    "status": "failed",
                    "rawOutput": "cancelled",
                })
                send({"jsonrpc": "2.0", "id": req_id, "result": {"stopReason": "cancelled"}})
            else:
                # Mirror real agy acp: sends status=failed after user deny
                send_update(session_id, {
                    "sessionUpdate": "tool_call_update",
                    "toolCallId": "call_cmd_1",
                    "name": "run_command",
                    "status": "failed",
                    "rawOutput": "permission check failed: user denied",
                })
                send_update(session_id, {
                    "sessionUpdate": "agent_message_chunk",
                    "content": {"type": "text", "text": "Skipped denied command."},
                })
                send({"jsonrpc": "2.0", "id": req_id, "result": {"stopReason": "end_turn"}})
            return

        if prompt_text.startswith("perm_path:"):
            target_path = prompt_text.split(":", 1)[1]
            tc = {
                "sessionUpdate": "tool_call",
                "toolCallId": "call_path_1",
                "name": "write_to_file",
                "args": {"TargetFile": target_path},
                "status": "pending",
            }
            send_update(session_id, tc)
            resp = ask_permission(session_id, tc)
            outcome = (resp.get("result") or {}).get("outcome") or {}
            if outcome.get("outcome") == "selected" and outcome.get("optionId") == "deny":
                send_update(session_id, {
                    "sessionUpdate": "tool_call_update",
                    "toolCallId": "call_path_1",
                    "name": "write_to_file",
                    "status": "failed",
                    "rawOutput": "denied by client",
                })
            send({"jsonrpc": "2.0", "id": req_id, "result": {"stopReason": "end_turn"}})
            return

        if prompt_text.startswith("perm_readonly:"):
            target_path = prompt_text.split(":", 1)[1]
            tc = {
                "sessionUpdate": "tool_call",
                "toolCallId": "call_ro_1",
                "name": "read_file",
                "args": {"AbsolutePath": target_path},
                "status": "pending",
            }
            send_update(session_id, tc)
            resp = ask_permission(session_id, tc)
            outcome = (resp.get("result") or {}).get("outcome") or {}
            if outcome.get("outcome") == "selected" and outcome.get("optionId") == "allow":
                send_update(session_id, {
                    "sessionUpdate": "tool_call_update",
                    "toolCallId": "call_ro_1",
                    "name": "read_file",
                    "status": "completed",
                    "rawOutput": {"output": "READONLY_OK"},
                })
            send({"jsonrpc": "2.0", "id": req_id, "result": {"stopReason": "end_turn"}})
            return

        if prompt_text == "whoami_pid":
            send_update(session_id, {
                "sessionUpdate": "agent_message_chunk",
                "content": {"type": "text", "text": f"PID={os.getpid()};SID={session_id}"},
            })
            send({"jsonrpc": "2.0", "id": req_id, "result": {"stopReason": "end_turn"}})
            return

        send_update(session_id, {
            "sessionUpdate": "agent_message_chunk",
            "content": {"type": "text", "text": f"ECHO:{prompt_text}"},
        })
        send({"jsonrpc": "2.0", "id": req_id, "result": {"stopReason": "end_turn"}})

    def main() -> None:
        sid = f"fake-acp-{os.getpid()}"
        for raw in sys.stdin:
            raw = raw.strip()
            if not raw:
                continue
            msg = json.loads(raw)
            record({"kind": "incoming", "msg": msg})

            if "id" in msg and "method" not in msg:
                pid = str(msg["id"])
                with state_lock:
                    perm_responses[pid] = msg
                    ev = perm_events.get(pid)
                if ev:
                    ev.set()
                continue

            method = msg.get("method")
            req_id = msg.get("id")
            params = msg.get("params") or {}

            if method == "initialize":
                send({
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {
                        "protocolVersion": 1,
                        "agentCapabilities": {"loadSession": True},
                        "agentInfo": {"name": "Fake ACP", "version": "0.0.1"},
                    },
                })
            elif method == "session/new":
                send({
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {
                        "sessionId": sid,
                        "models": {
                            "availableModels": [
                                {"modelId": "gemini-4-neon-high", "name": "Gemini 4 Neon (High)"},
                                {"modelId": "gemini-4-carbon-medium", "name": "Gemini 4 Carbon (Medium)"},
                            ],
                            "currentModelId": "gemini-4-neon-high",
                        },
                    },
                })
            elif method == "session/set_model":
                send({"jsonrpc": "2.0", "id": req_id, "result": {}})
            elif method == "session/prompt":
                threading.Thread(target=handle_prompt, args=(req_id, params), daemon=True).start()
            elif method == "session/cancel":
                target_sid = params.get("sessionId")
                ev = cancel_events.setdefault(target_sid, threading.Event())
                ev.set()
            elif method == "session/close":
                if req_id is not None:
                    send({"jsonrpc": "2.0", "id": req_id, "result": {}})
                break

    if __name__ == "__main__":
        main()
    '''
)


def _recv_until(ws, predicate, *, max_events: int = 120) -> list[dict]:
    received: list[dict] = []
    for _ in range(max_events):
        ev = ws.receive_json()
        received.append(ev)
        if predicate(ev):
            return received
    raise AssertionError(f"Predicate not satisfied within {max_events} frames; got: {received}")


@pytest.fixture
def acp_bridge_env(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    script_path = tmp_path / "fake_acp_server.py"
    script_path.write_text(FAKE_ACP_SERVER_CODE, encoding="utf-8")
    log_path = tmp_path / "fake_acp.log"
    monkeypatch.setenv("FAKE_ACP_LOG", str(log_path))

    settings = make_test_settings(tmp_path, approval_timeout=10, tool_output_max_bytes=1024)
    settings.sdk.adapter = "agy_acp"

    app = create_app(settings)
    # Inject fake stdio python script into the real AgyAcpAdapter created by create_app
    adapter = app.state.runtime.adapter
    assert isinstance(adapter, AgyAcpAdapter)
    adapter._command_override = [sys.executable, "-u", str(script_path)]

    with TestClient(app) as client:
        yield client, app, log_path


def _read_log(log_path: Path) -> list[dict]:
    if not log_path.exists():
        return []
    return [
        json.loads(line)
        for line in log_path.read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]


def test_health_reports_agy_acp_and_binary_discovery(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    settings = make_test_settings(tmp_path)
    settings.sdk.adapter = "agy_acp"
    app = create_app(settings)
    with TestClient(app) as client:
        health = client.get("/api/v1/health").json()
        assert health["sdk_status"] == "agy_acp"
        assert isinstance(app.state.runtime.adapter, AgyAcpAdapter)

    # Configured binary path works
    fake_exe = tmp_path / "custom_agy.exe"
    fake_exe.write_text("stub", encoding="utf-8")
    assert discover_agy_binary(str(fake_exe)) == str(fake_exe)

    # Missing configured binary raises BridgeError
    with pytest.raises(BridgeError):
        discover_agy_binary(str(tmp_path / "does_not_exist.exe"))

    # Fallback to %LOCALAPPDATA%\agy\bin\agy.exe when not on PATH
    fake_local = tmp_path / "localappdata"
    fallback_exe = fake_local / "agy" / "bin" / "agy.exe"
    fallback_exe.parent.mkdir(parents=True)
    fallback_exe.write_text("stub", encoding="utf-8")
    monkeypatch.setattr("agy_bridge.agent.agy_acp_adapter.shutil.which", lambda _: None)
    monkeypatch.setenv("LOCALAPPDATA", str(fake_local))
    assert discover_agy_binary(None) == str(fallback_exe)


def test_acp_streaming_thoughts_text_and_large_tool_truncation(acp_bridge_env):
    client, app, _ = acp_bridge_env
    headers, _ = pair_and_get_headers(client, app)

    sid = client.post("/api/v1/sessions", headers=headers, json={"workspace_id": "ws_demo"}).json()["session_id"]

    with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
        ws.send_json({"type": "subscribe_session", "session_id": sid, "last_seq": 0})
        ws.receive_json()  # sync_complete

        ws.send_json({
            "type": "send_prompt",
            "session_id": sid,
            "client_msg_id": "acp-stream-1",
            "text": "stream_and_large_tool",
        })
        frames = _recv_until(ws, lambda e: e["type"] == "run_finished")

    assert frames[-1]["payload"]["status"] == "completed"

    thought_deltas = "".join(e["payload"]["delta"] for e in frames if e["type"] == "thought_delta")
    assert thought_deltas == "Thinking part 1. Thinking part 2."

    text_blocks = [e["payload"]["content"] for e in frames if e["type"] == "block_finished" and e["payload"]["type"] == "text"]
    assert text_blocks == ["Intro text.", "All done!"]

    tool_started = next(e for e in frames if e["type"] == "tool_call_started")
    assert tool_started["payload"]["call_id"] == "call_large_1"
    assert tool_started["payload"]["tool"] == "read_file"

    tool_finished = next(e for e in frames if e["type"] == "tool_call_finished")
    assert tool_finished["payload"]["call_id"] == "call_large_1"
    assert tool_finished["payload"]["status"] == "ok"
    # Adapter truncated >80KB output to configured tool_output_max_bytes (1024)
    assert len(tool_finished["payload"]["output_preview"].encode("utf-8")) <= 1024


def test_acp_permission_allow_once_and_deny(acp_bridge_env):
    client, app, log_path = acp_bridge_env
    headers, _ = pair_and_get_headers(client, app)
    sid = client.post("/api/v1/sessions", headers=headers, json={"workspace_id": "ws_demo"}).json()["session_id"]

    with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
        ws.send_json({"type": "subscribe_session", "session_id": sid, "last_seq": 0})
        ws.receive_json()

        # 1. Phone taps Allow Once
        ws.send_json({
            "type": "send_prompt",
            "session_id": sid,
            "client_msg_id": "acp-allow-1",
            "text": "perm_cmd:echo hi",
        })
        before_allow = _recv_until(ws, lambda e: e["type"] == "approval_required")
        apr_id = before_allow[-1]["payload"]["approval_id"]
        assert before_allow[-1]["payload"]["tool"] == "run_command"

        res = client.post(
            f"/api/v1/approvals/{apr_id}/resolve",
            headers=headers,
            json={"decision": "allow", "scope": "once"},
        )
        assert res.status_code == 200

        after_allow = _recv_until(ws, lambda e: e["type"] == "run_finished")
        assert after_allow[-1]["payload"]["status"] == "completed"
        tf_allow = next(e for e in after_allow if e["type"] == "tool_call_finished")
        assert tf_allow["payload"]["status"] == "ok"
        assert "CMD_RAN_OK:echo hi" in tf_allow["payload"]["output_preview"]

        # 2. Phone taps Deny
        ws.send_json({
            "type": "send_prompt",
            "session_id": sid,
            "client_msg_id": "acp-deny-1",
            "text": "perm_cmd:rm -rf /",
        })
        before_deny = _recv_until(ws, lambda e: e["type"] == "approval_required")
        apr_id_2 = before_deny[-1]["payload"]["approval_id"]

        res2 = client.post(
            f"/api/v1/approvals/{apr_id_2}/resolve",
            headers=headers,
            json={"decision": "deny", "scope": "once"},
        )
        assert res2.status_code == 200

        after_deny = _recv_until(ws, lambda e: e["type"] == "run_finished")
        assert after_deny[-1]["payload"]["status"] == "completed"
        tf_list = [e for e in after_deny if e["type"] == "tool_call_finished"]
        assert len(tf_list) == 1
        assert tf_list[0]["payload"]["status"] == "denied"

    perm_logs = [e for e in _read_log(log_path) if e.get("kind") == "perm_response"]
    assert len(perm_logs) == 2
    assert perm_logs[0]["resp"]["result"]["outcome"] == {"outcome": "selected", "optionId": "allow"}
    assert perm_logs[1]["resp"]["result"]["outcome"] == {"outcome": "selected", "optionId": "deny"}


def test_acp_permission_workspace_path_rejection_and_readonly_auto_allow(acp_bridge_env, tmp_path: Path):
    client, app, log_path = acp_bridge_env
    headers, _ = pair_and_get_headers(client, app)
    sid = client.post("/api/v1/sessions", headers=headers, json={"workspace_id": "ws_demo"}).json()["session_id"]

    outside_file = tmp_path / "outside_secret.txt"
    safe_file = app.state.runtime.settings.workspaces[0].root_path / "hello.py"

    with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
        ws.send_json({"type": "subscribe_session", "session_id": sid, "last_seq": 0})
        ws.receive_json()

        # 1. Path outside workspace -> auto-rejected without sending approval_required to phone
        ws.send_json({
            "type": "send_prompt",
            "session_id": sid,
            "client_msg_id": "acp-path-1",
            "text": f"perm_path:{outside_file}",
        })
        frames_outside = _recv_until(ws, lambda e: e["type"] == "run_finished")
        assert not any(e["type"] == "approval_required" for e in frames_outside)
        tf_outside = [e for e in frames_outside if e["type"] == "tool_call_finished"]
        assert len(tf_outside) == 1
        assert tf_outside[0]["payload"]["status"] == "denied"
        assert "Blocked by workspace policy" in tf_outside[0]["payload"]["output_preview"]

        # 2. Read-only tool inside workspace -> auto-approved without bothering phone
        ws.send_json({
            "type": "send_prompt",
            "session_id": sid,
            "client_msg_id": "acp-ro-1",
            "text": f"perm_readonly:{safe_file}",
        })
        frames_ro = _recv_until(ws, lambda e: e["type"] == "run_finished")
        assert not any(e["type"] == "approval_required" for e in frames_ro)
        tf_ro = next(e for e in frames_ro if e["type"] == "tool_call_finished")
        assert tf_ro["payload"]["status"] == "ok"
        assert "READONLY_OK" in tf_ro["payload"]["output_preview"]

    perm_logs = [e for e in _read_log(log_path) if e.get("kind") == "perm_response"]
    assert perm_logs[0]["resp"]["result"]["outcome"] == {"outcome": "selected", "optionId": "deny"}
    assert perm_logs[1]["resp"]["result"]["outcome"] == {"outcome": "selected", "optionId": "allow"}


def test_acp_cancel_sends_session_cancel_and_cancels_pending_approval(acp_bridge_env):
    client, app, log_path = acp_bridge_env
    headers, _ = pair_and_get_headers(client, app)
    sid = client.post("/api/v1/sessions", headers=headers, json={"workspace_id": "ws_demo"}).json()["session_id"]

    with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
        ws.send_json({"type": "subscribe_session", "session_id": sid, "last_seq": 0})
        ws.receive_json()

        ws.send_json({
            "type": "send_prompt",
            "session_id": sid,
            "client_msg_id": "acp-cancel-1",
            "text": "perm_cmd:sleep 60",
        })
        before = _recv_until(ws, lambda e: e["type"] == "approval_required")
        apr_id = before[-1]["payload"]["approval_id"]
        assert app.state.runtime.approval_manager.has_pending_future(apr_id)

        ws.send_json({"type": "cancel_run", "session_id": sid})
        after = _recv_until(ws, lambda e: e["type"] == "run_finished")

    apr_res = next(e for e in after if e["type"] == "approval_resolved")
    assert apr_res["payload"]["approval_id"] == apr_id
    assert apr_res["payload"]["decision"] == "cancelled"
    assert after[-1]["payload"]["status"] == "cancelled"
    assert app.state.runtime.approval_manager.pending_count == 0

    logs = _read_log(log_path)
    assert any(
        e.get("kind") == "incoming" and (e.get("msg") or {}).get("method") == "session/cancel"
        for e in logs
    )
    perm_logs = [e for e in logs if e.get("kind") == "perm_response"]
    assert perm_logs[-1]["resp"]["result"]["outcome"] == {"outcome": "cancelled"}

    s = client.get(f"/api/v1/sessions/{sid}", headers=headers).json()
    assert s["run_state"] == "idle"
    assert s["pending_approvals"] == 0


def test_acp_reuses_session_process_and_closes_on_delete(acp_bridge_env):
    client, app, _ = acp_bridge_env
    headers, _ = pair_and_get_headers(client, app)
    sid = client.post("/api/v1/sessions", headers=headers, json={"workspace_id": "ws_demo"}).json()["session_id"]

    outputs: list[str] = []
    with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
        ws.send_json({"type": "subscribe_session", "session_id": sid, "last_seq": 0})
        ws.receive_json()

        for idx in (1, 2):
            ws.send_json({
                "type": "send_prompt",
                "session_id": sid,
                "client_msg_id": f"acp-reuse-{idx}",
                "text": "whoami_pid",
            })
            frames = _recv_until(ws, lambda e: e["type"] == "run_finished")
            text = "".join(
                e["payload"]["content"]
                for e in frames
                if e["type"] == "block_finished" and e["payload"]["type"] == "text"
            )
            outputs.append(text)

    assert len(outputs) == 2
    assert outputs[0] == outputs[1]
    assert outputs[0].startswith("PID=")

    # Deleting session cleanly closes and removes the ACP subprocess
    adapter = app.state.runtime.adapter
    assert isinstance(adapter, AgyAcpAdapter)
    assert sid in adapter._sessions
    proc_wrapper = adapter._sessions[sid]

    del_resp = client.delete(f"/api/v1/sessions/{sid}", headers=headers)
    assert del_resp.status_code == 200
    assert del_resp.json()["deleted"] is True
    assert sid not in adapter._sessions
    assert not proc_wrapper.is_alive
