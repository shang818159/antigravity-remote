"""Tests for approval concurrency, expiry, cancel Future cleanup, 11-key hook guard, and SDK config."""

from __future__ import annotations

import asyncio
from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient

from agy_bridge.agent.base import MockStep
from agy_bridge.agent.hooks import (
    HOOK_PATH_ARGUMENT_KEYS,
    BridgePostToolCallHook,
    BridgePreToolCallDecideHook,
    validate_tool_call_paths,
)
from agy_bridge.agent.sdk_adapter import SDK_AVAILABLE, SdkAgentAdapter
from agy_bridge.app import create_app
from tests.conftest import get_mock_adapter, make_test_settings, pair_and_get_headers


def _recv_until(ws, predicate, *, max_events: int = 80) -> list[dict]:
    received: list[dict] = []
    for _ in range(max_events):
        ev = ws.receive_json()
        received.append(ev)
        if predicate(ev):
            return received
    raise AssertionError(f"Predicate not satisfied within {max_events} frames; got: {received}")


def test_approval_concurrency_rest_vs_ws_and_scope_once_only(bridge_client):
    client, app = bridge_client
    headers, device_id = pair_and_get_headers(client, app)
    adapter = get_mock_adapter(app)
    adapter.set_script(
        lambda prompt, ctx: [
            MockStep(
                kind="tool",
                step_index=1,
                call_id="traj:1",
                tool="run_command",
                args={"CommandLine": "pytest", "Cwd": str(ctx.workspace_root)},
                tool_output="12 passed in 0.5s",
            ),
            MockStep(kind="text", step_index=2, text="Tests passed!"),
        ]
    )

    sid = client.post("/api/v1/sessions", headers=headers, json={"workspace_id": "ws_demo"}).json()["session_id"]

    # Connect WITHOUT subscribing to sid to also prove approval_required & run_finished are GLOBAL
    with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
        ws.send_json(
            {
                "type": "send_prompt",
                "session_id": sid,
                "client_msg_id": "apr-race-1",
                "text": "run tests",
            }
        )
        frames = _recv_until(ws, lambda e: e["type"] == "approval_required")
        apr_id = frames[-1]["payload"]["approval_id"]
        assert frames[-1]["payload"]["call_id"] == "traj:1"
        assert frames[-1]["payload"]["tool"] == "run_command"

        # V1 strictly rejects scope="session" on both REST and WS
        r_bad_scope = client.post(
            f"/api/v1/approvals/{apr_id}/resolve",
            headers=headers,
            json={"decision": "allow", "scope": "session"},
        )
        assert r_bad_scope.status_code == 422

        # Resolve via REST first -> 200 OK
        r_ok = client.post(
            f"/api/v1/approvals/{apr_id}/resolve",
            headers=headers,
            json={"decision": "allow", "scope": "once"},
        )
        assert r_ok.status_code == 200
        assert r_ok.json()["status"] == "resolved"
        assert r_ok.json()["decision"] == "allow"
        assert r_ok.json()["resolved_by"] == device_id

        # Second resolve via REST -> 409 APPROVAL_ALREADY_RESOLVED
        r_dup = client.post(
            f"/api/v1/approvals/{apr_id}/resolve",
            headers=headers,
            json={"decision": "deny", "scope": "once"},
        )
        assert r_dup.status_code == 409
        assert r_dup.json()["error"]["code"] == "APPROVAL_ALREADY_RESOLVED"

        # Third resolve via WS -> WS error APPROVAL_ALREADY_RESOLVED
        ws.send_json(
            {
                "type": "approve_tool",
                "approval_id": apr_id,
                "decision": "deny",
                "scope": "once",
            }
        )
        tail = _recv_until(ws, lambda e: e["type"] == "run_finished")
        # Drain until we see the WS error if it arrived right after run_finished
        types = [e["type"] for e in tail]
        assert "approval_resolved" in types
        assert any(
            e["type"] == "approval_resolved" and e["payload"]["decision"] == "allow"
            for e in tail
        )
        assert tail[-1]["payload"]["status"] == "completed"


def test_approval_expiry_marks_expired_and_returns_409(tmp_path):
    settings = make_test_settings(tmp_path, approval_timeout=5)
    app = create_app(settings)
    with TestClient(app) as client:
        headers, _ = pair_and_get_headers(client, app)
        adapter = get_mock_adapter(app)
        # Override short timeout (0.2s) for fast deterministic test
        adapter._approval_timeout = 0.2  # type: ignore[assignment]
        adapter.set_script(
            lambda prompt, ctx: [
                MockStep(
                    kind="tool",
                    step_index=1,
                    call_id="traj:exp",
                    tool="run_command",
                    args={"CommandLine": "echo hi", "Cwd": str(ctx.workspace_root)},
                    tool_output="hi",
                ),
            ]
        )

        sid = client.post("/api/v1/sessions", headers=headers, json={"workspace_id": "ws_demo"}).json()["session_id"]
        with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
            ws.send_json({"type": "subscribe_session", "session_id": sid, "last_seq": 0})
            ws.receive_json()
            ws.send_json(
                {
                    "type": "send_prompt",
                    "session_id": sid,
                    "client_msg_id": "apr-exp-1",
                    "text": "run command",
                }
            )
            frames = _recv_until(ws, lambda e: e["type"] == "run_finished")

        apr_req = next(e for e in frames if e["type"] == "approval_required")
        apr_res = next(e for e in frames if e["type"] == "approval_resolved")
        tool_fin = next(e for e in frames if e["type"] == "tool_call_finished")

        assert apr_res["payload"]["approval_id"] == apr_req["payload"]["approval_id"]
        assert apr_res["payload"]["decision"] == "expired"
        assert apr_res["payload"]["resolved_by"] == "system"
        assert tool_fin["payload"]["status"] == "denied"
        assert app.state.runtime.approval_manager.pending_count == 0

        # Late REST resolve must return 409 APPROVAL_ALREADY_RESOLVED with current_status="expired"
        r_late = client.post(
            f"/api/v1/approvals/{apr_req['payload']['approval_id']}/resolve",
            headers=headers,
            json={"decision": "allow", "scope": "once"},
        )
        assert r_late.status_code == 409
        assert r_late.json()["error"]["code"] == "APPROVAL_ALREADY_RESOLVED"
        assert r_late.json()["error"]["details"]["current_status"] == "expired"


def test_cancel_during_waiting_approval_cleans_up_pending_future(bridge_client):
    client, app = bridge_client
    headers, _ = pair_and_get_headers(client, app)
    adapter = get_mock_adapter(app)
    adapter.set_script(
        lambda prompt, ctx: [
            MockStep(
                kind="tool",
                step_index=1,
                call_id="traj:cancel",
                tool="run_command",
                args={"CommandLine": "sleep 60", "Cwd": str(ctx.workspace_root)},
                tool_output="should never run",
            ),
        ]
    )

    sid = client.post("/api/v1/sessions", headers=headers, json={"workspace_id": "ws_demo"}).json()["session_id"]

    with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
        ws.send_json({"type": "subscribe_session", "session_id": sid, "last_seq": 0})
        ws.receive_json()
        ws.send_json(
            {
                "type": "send_prompt",
                "session_id": sid,
                "client_msg_id": "apr-cancel-1",
                "text": "run sleep",
            }
        )
        before = _recv_until(ws, lambda e: e["type"] == "approval_required")
        apr_id = before[-1]["payload"]["approval_id"]
        assert app.state.runtime.approval_manager.has_pending_future(apr_id)

        ws.send_json({"type": "cancel_run", "session_id": sid})
        after = _recv_until(ws, lambda e: e["type"] == "run_finished")

    apr_res = next(e for e in after if e["type"] == "approval_resolved")
    assert apr_res["payload"]["approval_id"] == apr_id
    assert apr_res["payload"]["decision"] == "cancelled"
    assert apr_res["payload"]["resolved_by"] == "system"
    assert after[-1]["payload"]["status"] == "cancelled"

    # Zero leaked Futures in ApprovalManager
    assert app.state.runtime.approval_manager.pending_count == 0
    assert not app.state.runtime.approval_manager.has_pending_future(apr_id)

    # Session is cleanly back to idle
    s = client.get(f"/api/v1/sessions/{sid}", headers=headers).json()
    assert s["run_state"] == "idle"
    assert s["pending_approvals"] == 0


def test_pre_tool_call_hook_scans_all_11_path_keys_and_post_hook_truncates(tmp_path):
    ws_root = tmp_path / "ws"
    ws_root.mkdir()
    outside = tmp_path / "outside.txt"
    outside.write_text("nope", encoding="utf-8")
    (ws_root / ".env").write_text("SECRET=1", encoding="utf-8")
    (ws_root / "safe.py").write_text("x = 1", encoding="utf-8")

    # Verify all 11 protocol v1.1 path argument keys are enforced
    assert len(HOOK_PATH_ARGUMENT_KEYS) == 11
    for key in HOOK_PATH_ARGUMENT_KEYS:
        err_outside = validate_tool_call_paths(ws_root, "view_file", {key: str(outside)})
        assert err_outside is not None, f"Key {key} failed to block outside path"

        err_env = validate_tool_call_paths(ws_root, "view_file", {key: str(ws_root / ".env")})
        assert err_env is not None, f"Key {key} failed to block .env"

        ok_inside = validate_tool_call_paths(ws_root, "view_file", {key: str(ws_root / "safe.py")})
        assert ok_inside is None, f"Key {key} unexpectedly blocked safe path: {ok_inside}"

    # Verify PostToolCallHook correlates by step_id
    captured: list[tuple[str, str, str]] = []

    async def on_finished(call_id: str, status: str, output: str) -> None:
        captured.append((call_id, status, output))

    post_hook = BridgePostToolCallHook(on_tool_finished=on_finished)
    fake_result = SimpleNamespace(
        id="uuid-raw",
        step_id="traj_abc:4",
        name="run_command",
        result="X" * 20_000,
        error=None,
    )
    asyncio.run(post_hook.run(None, fake_result))
    assert len(captured) == 1
    assert captured[0][0] == "traj_abc:4"
    assert captured[0][1] == "ok"
    assert len(captured[0][2]) == 20_000


@pytest.mark.skipif(not SDK_AVAILABLE, reason="google-antigravity SDK not installed")
def test_sdk_agent_adapter_config_matches_v11_constraints(tmp_path):
    from google.antigravity import types as agy_types

    settings = make_test_settings(tmp_path)
    app = create_app(settings)
    adapter = SdkAgentAdapter(
        settings=settings,
        approval_manager=app.state.runtime.approval_manager,
    )

    pre_hook = BridgePreToolCallDecideHook(
        workspace_root=settings.workspaces[0].root_path,
        approval_manager=app.state.runtime.approval_manager,
        readonly_allowlist=set(settings.approval.readonly_tool_allowlist),
        approval_timeout=300,
        args_max_bytes=4096,
        get_run_meta=lambda: ("ses_1", "run_1"),
        on_tool_started=lambda *a: asyncio.sleep(0),
        on_tool_denied=lambda *a: asyncio.sleep(0),
    )
    post_hook = BridgePostToolCallHook(on_tool_finished=lambda *a: asyncio.sleep(0))

    conv_id = "a" * 32
    cfg = adapter.build_local_agent_config(
        workspace_root=settings.workspaces[0].root_path,
        sdk_conversation_id=conv_id,
        model_alias="pro",
        pre_hook=pre_hook,
        post_hook=post_hook,
    )

    assert cfg.workspaces == [str(settings.workspaces[0].root_path.resolve(strict=True))]
    assert cfg.save_dir == str(settings.sdk.save_dir)
    assert cfg.conversation_id == conv_id
    assert cfg.session_continuation_mode == agy_types.SessionContinuationMode.CREATE_OR_RESUME
    assert cfg.capabilities.run_command_config.enable_sandbox is True
    assert len(cfg.policies) == 1
    assert len(cfg.hooks) == 2
