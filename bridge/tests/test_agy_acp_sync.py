"""Automated tests for local `agy` workspace history sync, lazy hydration, and cross-restart resume."""

from __future__ import annotations

import asyncio
import json
import sqlite3
import sys
import textwrap
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from agy_bridge.agent.agy_acp_adapter import AgyAcpAdapter, normalize_acp_path
from agy_bridge.app import create_app
from agy_bridge.schemas.common import utc_now_iso
from tests.conftest import make_test_settings, pair_and_get_headers

# Stateful fake ACP stdio server backed by a shared JSON file (simulates real `agy` disk persistence).
FAKE_SYNC_ACP_SERVER_CODE = textwrap.dedent(
    r'''
    import json
    import os
    import sys
    import threading
    import time
    from pathlib import Path

    sys.stdin.reconfigure(encoding="utf-8")
    sys.stdout.reconfigure(encoding="utf-8", write_through=True)

    state_path = Path(os.environ["FAKE_SYNC_STATE"])
    log_path = Path(os.environ["FAKE_SYNC_LOG"])
    load_delay = float(os.environ.get("FAKE_SYNC_LOAD_DELAY", "0"))
    write_lock = threading.Lock()
    file_lock = threading.Lock()

    def record(entry: dict) -> None:
        with file_lock:
            with log_path.open("a", encoding="utf-8") as fh:
                fh.write(json.dumps(entry, ensure_ascii=False) + "\n")

    def read_state() -> dict:
        with file_lock:
            if not state_path.exists():
                return {"sessions": {}, "seq": 0}
            return json.loads(state_path.read_text(encoding="utf-8"))

    def write_state(data: dict) -> None:
        with file_lock:
            tmp = state_path.with_suffix(".tmp")
            tmp.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
            tmp.replace(state_path)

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

    def to_acp_cwd(cwd: str) -> str:
        norm = cwd.replace("\\", "/")
        if len(norm) >= 2 and norm[1] == ":" and not norm.startswith("/"):
            return "/" + norm
        return norm

    def main() -> None:
        for raw in sys.stdin:
            raw = raw.strip()
            if not raw:
                continue
            msg = json.loads(raw)
            method = msg.get("method")
            req_id = msg.get("id")
            params = msg.get("params") or {}
            record({"pid": os.getpid(), "method": method, "params": params})

            if method == "initialize":
                send({
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {
                        "protocolVersion": 1,
                        "agentCapabilities": {
                            "loadSession": True,
                            "sessionCapabilities": {
                                "list": {},
                                "load": {},
                                "resume": {},
                                "close": {},
                            },
                        },
                        "agentInfo": {"name": "Fake Sync ACP", "version": "1.0.0"},
                    },
                })
            elif method == "session/list":
                state = read_state()
                entries = []
                for sid, sdata in state["sessions"].items():
                    entries.append({
                        "sessionId": sid,
                        "cwd": sdata["cwd"],
                        "title": sdata.get("title", ""),
                        "updatedAt": sdata.get("updatedAt", "2026-12-07T10:00:00Z"),
                    })
                entries.sort(key=lambda x: x["updatedAt"], reverse=True)
                send({
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {"sessions": entries},
                })
            elif method == "session/new":
                state = read_state()
                state["seq"] = int(state.get("seq", 0)) + 1
                new_sid = f"acp-new-{state['seq']}"
                state["sessions"][new_sid] = {
                    "cwd": to_acp_cwd(str(params.get("cwd") or os.getcwd())),
                    "title": f"Auto Title {state['seq']}",
                    "updatedAt": "2026-12-07T12:00:00Z",
                    "history": [],
                    "memory": [],
                }
                write_state(state)
                send({
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {
                        "sessionId": new_sid,
                        "models": {
                            "availableModels": [
                                {"modelId": "gemini-4-neon-high", "name": "Gemini 4 Neon (High)"},
                            ],
                            "currentModelId": "gemini-4-neon-high",
                        },
                    },
                })
            elif method == "session/load":
                sid = str(params.get("sessionId") or "")
                if load_delay > 0:
                    time.sleep(load_delay)
                state = read_state()
                sdata = state["sessions"].get(sid)
                if sdata is None:
                    send({
                        "jsonrpc": "2.0",
                        "id": req_id,
                        "error": {"code": -32002, "message": f"Session not found: {sid}"},
                    })
                    continue
                for upd in sdata.get("history", []):
                    send_update(sid, upd)
                send_update(sid, {"sessionUpdate": "available_commands_update", "availableCommands": []})
                send_update(sid, {"sessionUpdate": "usage_update", "used": 100, "size": 10000})
                send_update(sid, {"sessionUpdate": "session_info_update", "title": sdata.get("title", "")})
                send({
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {
                        "sessionId": sid,
                        "models": {
                            "availableModels": [
                                {"modelId": "gemini-4-neon-high", "name": "Gemini 4 Neon (High)"},
                            ],
                            "currentModelId": "gemini-4-neon-high",
                        },
                    },
                })
            elif method == "session/set_model":
                send({"jsonrpc": "2.0", "id": req_id, "result": {}})
            elif method == "session/prompt":
                sid = str(params.get("sessionId") or "")
                prompt_text = params["prompt"][0]["text"]
                state = read_state()
                sdata = state["sessions"].setdefault(sid, {
                    "cwd": to_acp_cwd(os.getcwd()),
                    "title": "Recovered",
                    "updatedAt": "2026-12-07T12:05:00Z",
                    "history": [],
                    "memory": [],
                })
                sdata["history"].append({
                    "sessionUpdate": "user_message_chunk",
                    "content": {"type": "text", "text": prompt_text},
                })
                if prompt_text.startswith("remember:"):
                    token = prompt_text.split(":", 1)[1].strip()
                    sdata.setdefault("memory", []).append(token)
                    reply = f"STORED:{token}"
                elif prompt_text == "recall":
                    mem = ",".join(sdata.get("memory", []))
                    reply = f"RECALLED:{mem}"
                else:
                    reply = f"CONT[{sid}]:{prompt_text}|MEM={','.join(sdata.get('memory', []))}"
                sdata["history"].append({
                    "sessionUpdate": "agent_message_chunk",
                    "content": {"type": "text", "text": reply},
                })
                sdata["updatedAt"] = "2026-12-07T12:10:00Z"
                write_state(state)

                send_update(sid, {
                    "sessionUpdate": "agent_message_chunk",
                    "content": {"type": "text", "text": reply},
                })
                send({"jsonrpc": "2.0", "id": req_id, "result": {"stopReason": "end_turn"}})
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


def _read_log(log_path: Path) -> list[dict]:
    if not log_path.exists():
        return []
    return [
        json.loads(line)
        for line in log_path.read_text(encoding="utf-8").splitlines()
        if line.strip()
    ]


def _make_acp_cwd_variant(path: Path, *, lowercase_drive: bool = False) -> str:
    s = str(path.resolve()).replace("\\", "/")
    if len(s) >= 2 and s[1] == ":":
        drive = s[0].lower() if lowercase_drive else s[0].upper()
        return f"/{drive}{s[1:]}"
    return s


@pytest.fixture
def sync_acp_env(tmp_path: Path, monkeypatch: pytest.MonkeyPatch):
    script_path = tmp_path / "fake_sync_acp_server.py"
    script_path.write_text(FAKE_SYNC_ACP_SERVER_CODE, encoding="utf-8")
    state_path = tmp_path / "fake_sync_state.json"
    log_path = tmp_path / "fake_sync.log"

    monkeypatch.setenv("FAKE_SYNC_STATE", str(state_path))
    monkeypatch.setenv("FAKE_SYNC_LOG", str(log_path))
    monkeypatch.setenv("FAKE_SYNC_LOAD_DELAY", "0")

    settings = make_test_settings(tmp_path, approval_timeout=10, tool_output_max_bytes=512)
    settings.sdk.adapter = "agy_acp"
    ws_root = settings.workspaces[0].root_path
    other_dir = tmp_path / "other_unconfigured_repo"
    other_dir.mkdir()

    # Seed 2 workspace conversations (with uppercase & lowercase '/C:/...' Windows cwd variants)
    # plus 1 unrelated workspace conversation that must NOT be synced.
    big_tool_output = "Z" * 10_000
    initial_state = {
        "seq": 0,
        "sessions": {
            "ext-rich-1": {
                "cwd": _make_acp_cwd_variant(ws_root, lowercase_drive=False),
                "title": "Desktop Rich Session",
                "updatedAt": "2026-12-07T11:20:00Z",
                "memory": ["ALPHA-7"],
                "history": [
                    {
                        "sessionUpdate": "user_message_chunk",
                        "content": {"type": "text", "text": "检查代码 🎉"},
                    },
                    {
                        "sessionUpdate": "agent_thought_chunk",
                        "content": {"type": "text", "text": "思考1 "},
                    },
                    {
                        "sessionUpdate": "agent_thought_chunk",
                        "content": {"type": "text", "text": "思考2"},
                    },
                    {
                        "sessionUpdate": "tool_call",
                        "toolCallId": "call_hist_1",
                        "name": "read_file",
                        "args": {"Path": "hello.py"},
                        "status": "completed",
                        "rawOutput": {"output": big_tool_output},
                        "content": [{"type": "content", "content": {"type": "text", "text": big_tool_output}}],
                    },
                    {
                        "sessionUpdate": "tool_call",
                        "toolCallId": "call_hist_2",
                        "name": "run_command",
                        "args": {"CommandLine": "pytest"},
                        "status": "in_progress",
                    },
                    {
                        "sessionUpdate": "tool_call_update",
                        "toolCallId": "call_hist_2",
                        "name": "run_command",
                        "status": "failed",
                        "rawOutput": {"output": "exit code 1"},
                    },
                    {
                        "sessionUpdate": "agent_message_chunk",
                        "content": {"type": "text", "text": "结果: "},
                    },
                    {
                        "sessionUpdate": "agent_message_chunk",
                        "content": {"type": "text", "text": "完成 🚀"},
                    },
                ],
            },
            "ext-simple-2": {
                "cwd": _make_acp_cwd_variant(ws_root, lowercase_drive=True),
                "title": "Lowercase Drive Session",
                "updatedAt": "2026-12-07T11:10:00Z",
                "memory": ["BETA-2"],
                "history": [
                    {
                        "sessionUpdate": "user_message_chunk",
                        "content": {"type": "text", "text": "Hello from PC"},
                    },
                    {
                        "sessionUpdate": "agent_message_chunk",
                        "content": {"type": "text", "text": "Hi there!"},
                    },
                ],
            },
            "ext-other-ws": {
                "cwd": _make_acp_cwd_variant(other_dir, lowercase_drive=False),
                "title": "Other Workspace Secret",
                "updatedAt": "2026-12-07T11:30:00Z",
                "memory": [],
                "history": [],
            },
        },
    }
    state_path.write_text(json.dumps(initial_state, ensure_ascii=False), encoding="utf-8")

    def build_app():
        app = create_app(settings)
        adapter = app.state.runtime.adapter
        assert isinstance(adapter, AgyAcpAdapter)
        adapter._command_override = [sys.executable, "-u", str(script_path)]
        adapter._list_cache_ttl = 0.0
        return app

    return build_app, settings, state_path, log_path


def test_normalize_acp_path_handles_windows_leading_slash_and_case():
    p1 = normalize_acp_path("/C:/Users/DevUser/Projects/antigravity-remote")
    p2 = normalize_acp_path("/c:/Users/DevUser/Projects/antigravity-remote/")
    p3 = normalize_acp_path(r"C:\Users\devuser\Projects\antigravity-remote")
    p4 = normalize_acp_path("/C:/Users/DevUser/Projects/other-repo")
    assert p1 == p2 == p3
    assert p1 != p4


def test_list_sync_hydration_via_ws_and_rest_with_unicode_and_truncation(sync_acp_env):
    build_app, _, _, log_path = sync_acp_env
    app = build_app()

    with TestClient(app) as client:
        headers, _ = pair_and_get_headers(client, app)

        # 1. GET /api/v1/sessions syncs only matching workspace sessions (both /C:/ and /c:/)
        r1 = client.get("/api/v1/sessions", params={"workspace_id": "ws_demo"}, headers=headers)
        assert r1.status_code == 200
        sessions = r1.json()["sessions"]
        assert [s["title"] for s in sessions] == ["Desktop Rich Session", "Lowercase Drive Session"]
        assert all(s["title"] != "Other Workspace Secret" for s in sessions)
        assert sessions[0]["updated_at"] == "2026-12-07T11:20:00.000Z"

        rich_sid = sessions[0]["session_id"]
        simple_sid = sessions[1]["session_id"]

        # Repeated list produces zero duplicates and stable session IDs
        r2 = client.get("/api/v1/sessions", params={"workspace_id": "ws_demo"}, headers=headers)
        assert [s["session_id"] for s in r2.json()["sessions"]] == [rich_sid, simple_sid]

        # 2. Subscribing via WS lazily hydrates rich_sid once and replays normalized v1.1 events
        with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
            ws.send_json({"type": "subscribe_session", "session_id": rich_sid, "last_seq": 0})
            frames = _recv_until(ws, lambda e: e["type"] == "sync_complete")

        sync_frame = frames[-1]
        replayed = frames[:-1]
        event_types = [e["type"] for e in replayed]
        assert event_types == [
            "user_message",
            "block_started",
            "block_finished",
            "tool_call_started",
            "tool_call_finished",
            "tool_call_started",
            "tool_call_finished",
            "block_started",
            "block_finished",
        ]
        assert sync_frame["payload"]["latest_seq"] == len(replayed)
        assert [e["seq"] for e in replayed] == list(range(1, len(replayed) + 1))

        # Verify Unicode code-point offsets and coalescing
        assert replayed[0]["payload"]["text"] == "检查代码 🎉"
        thought_fin = replayed[2]["payload"]
        assert thought_fin["type"] == "thought"
        assert thought_fin["content"] == "思考1 思考2"
        assert thought_fin["offset"] == len("思考1 思考2")

        # Verify large tool output truncation (512 bytes) & split tool_call_update failed status
        tc1_fin = replayed[4]["payload"]
        assert tc1_fin["call_id"] == "call_hist_1"
        assert tc1_fin["status"] == "ok"
        assert tc1_fin["truncated"] is True
        assert tc1_fin["total_bytes"] == 10_000
        assert len(tc1_fin["output_preview"].encode("utf-8")) <= 512

        tc2_fin = replayed[6]["payload"]
        assert tc2_fin["call_id"] == "call_hist_2"
        assert tc2_fin["status"] == "error"
        assert tc2_fin["output_preview"] == "exit code 1"

        text_fin = replayed[8]["payload"]
        assert text_fin["type"] == "text"
        assert text_fin["content"] == "结果: 完成 🚀"
        assert text_fin["offset"] == len("结果: 完成 🚀")

        # Hydration must preserve historical updated_at
        rich_meta = client.get(f"/api/v1/sessions/{rich_sid}", headers=headers).json()
        assert rich_meta["updated_at"] == "2026-12-07T11:20:00.000Z"
        assert rich_meta["last_seq"] == len(replayed)

        # 3. Hydrating simple_sid via REST GET /events also works
        ev_resp = client.get(f"/api/v1/sessions/{simple_sid}/events", headers=headers)
        assert ev_resp.status_code == 200
        ev_body = ev_resp.json()
        assert [e["type"] for e in ev_body["events"]] == [
            "user_message",
            "block_started",
            "block_finished",
        ]
        assert ev_body["events"][0]["payload"]["text"] == "Hello from PC"
        assert ev_body["events"][2]["payload"]["content"] == "Hi there!"

        # 4. Brand-new phone-created empty session MUST NOT call session/load on subscribe or /events
        phone_sid = client.post(
            "/api/v1/sessions",
            headers=headers,
            json={"workspace_id": "ws_demo", "title": "Phone Fresh"},
        ).json()["session_id"]
        loads_before = sum(1 for e in _read_log(log_path) if e.get("method") == "session/load")
        assert client.get(f"/api/v1/sessions/{phone_sid}/events", headers=headers).json()["events"] == []
        with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
            ws.send_json({"type": "subscribe_session", "session_id": phone_sid, "last_seq": 0})
            sync = ws.receive_json()
            assert sync["type"] == "sync_complete"
            assert sync["payload"]["latest_seq"] == 0
        loads_after = sum(1 for e in _read_log(log_path) if e.get("method") == "session/load")
        assert loads_after == loads_before


def test_concurrent_hydration_is_idempotent(sync_acp_env, monkeypatch: pytest.MonkeyPatch):
    build_app, _, _, log_path = sync_acp_env
    monkeypatch.setenv("FAKE_SYNC_LOAD_DELAY", "0.25")
    app = build_app()

    with TestClient(app) as client:
        headers, _ = pair_and_get_headers(client, app)
        sessions = client.get("/api/v1/sessions", params={"workspace_id": "ws_demo"}, headers=headers).json()["sessions"]
        target_sid = next(s["session_id"] for s in sessions if s["title"] == "Lowercase Drive Session")

        # Fire 5 concurrent ensure_history_hydrated calls on the live event loop
        async def fire_concurrent():
            sm = app.state.runtime.session_manager
            return await asyncio.gather(*(sm.ensure_history_hydrated(target_sid) for _ in range(5)))

        # Run via TestClient's portal so we share the exact DB connection & loop
        assert client.portal is not None
        results = client.portal.call(fire_concurrent)
        assert results.count(True) == 1
        assert results.count(False) == 4

        ev_body = client.get(f"/api/v1/sessions/{target_sid}/events", headers=headers).json()
        assert [e["seq"] for e in ev_body["events"]] == [1, 2, 3]

        load_calls = [
            e for e in _read_log(log_path)
            if e.get("method") == "session/load" and (e.get("params") or {}).get("sessionId") == "ext-simple-2"
        ]
        assert len(load_calls) == 1


def test_synced_session_continuation_and_cross_restart_resume_no_duplicates(sync_acp_env):
    build_app, _, _, log_path = sync_acp_env

    # --- Phase 1: Continue synced desktop session & create a phone session ---
    app1 = build_app()
    with TestClient(app1) as client1:
        headers, _ = pair_and_get_headers(client1, app1)

        # 1a. Continue synced desktop session "ext-rich-1" (which remembers ALPHA-7)
        sessions = client1.get("/api/v1/sessions", params={"workspace_id": "ws_demo"}, headers=headers).json()["sessions"]
        rich_sid = next(s["session_id"] for s in sessions if s["title"] == "Desktop Rich Session")

        with client1.websocket_connect("/ws/v1/stream", headers=headers) as ws:
            ws.send_json({"type": "subscribe_session", "session_id": rich_sid, "last_seq": 0})
            init_frames = _recv_until(ws, lambda e: e["type"] == "sync_complete")
            hydrated_last_seq = init_frames[-1]["payload"]["latest_seq"]
            assert hydrated_last_seq == 9

            ws.send_json({
                "type": "send_prompt",
                "session_id": rich_sid,
                "client_msg_id": "cont-desktop-1",
                "text": "recall",
            })
            live_frames = _recv_until(ws, lambda e: e["type"] == "run_finished")

        assert live_frames[-1]["payload"]["status"] == "completed"
        # Verify replay notifications during session/load were silently drained (only the live reply is emitted)
        live_texts = [
            e["payload"]["content"]
            for e in live_frames
            if e["type"] == "block_finished" and e["payload"]["type"] == "text"
        ]
        assert live_texts == ["RECALLED:ALPHA-7"]

        # 1b. Create brand-new phone session, run prompt 1 -> binds real ACP sessionId -> no duplicate on list!
        phone_sid = client1.post(
            "/api/v1/sessions",
            headers=headers,
            json={"workspace_id": "ws_demo", "title": "Session in Demo Repo"},
        ).json()["session_id"]

        with client1.websocket_connect("/ws/v1/stream", headers=headers) as ws:
            ws.send_json({"type": "subscribe_session", "session_id": phone_sid, "last_seq": 0})
            ws.receive_json()  # sync_complete
            ws.send_json({
                "type": "send_prompt",
                "session_id": phone_sid,
                "client_msg_id": "phone-turn-1",
                "text": "remember:SECRET-99",
            })
            turn1_frames = _recv_until(ws, lambda e: e["type"] == "run_finished")

        assert any(
            e["type"] == "block_finished" and e["payload"]["content"] == "STORED:SECRET-99"
            for e in turn1_frames
        )

        # Verify Bridge persisted real ACP sessionId & external_bound=True
        rec = client1.portal.call(app1.state.runtime.session_repo.get, phone_sid)
        assert rec is not None
        assert rec.sdk_conversation_id == "acp-new-1"
        assert rec.external_bound is True

        # Listing sessions again must NOT duplicate acp-new-1!
        after_list = client1.get("/api/v1/sessions", params={"workspace_id": "ws_demo"}, headers=headers).json()["sessions"]
        assert len(after_list) == 3
        phone_entry = next(s for s in after_list if s["session_id"] == phone_sid)
        # Generic "Session in ..." title gets auto-updated to agy's title
        assert phone_entry["title"] == "Auto Title 1"

    # --- Phase 2: Simulate full Bridge restart using the exact same bridge.db ---
    app2 = build_app()
    with TestClient(app2) as client2:
        # Existing Bearer token from Phase 1 is still valid in bridge.db!
        with client2.websocket_connect("/ws/v1/stream", headers=headers) as ws:
            ws.send_json({"type": "subscribe_session", "session_id": phone_sid, "last_seq": 0})
            _recv_until(ws, lambda e: e["type"] == "sync_complete")

            ws.send_json({
                "type": "send_prompt",
                "session_id": phone_sid,
                "client_msg_id": "phone-turn-2",
                "text": "recall",
            })
            turn2_frames = _recv_until(ws, lambda e: e["type"] == "run_finished")

        assert turn2_frames[-1]["payload"]["status"] == "completed"
        turn2_texts = [
            e["payload"]["content"]
            for e in turn2_frames
            if e["type"] == "block_finished" and e["payload"]["type"] == "text"
        ]
        assert turn2_texts == ["RECALLED:SECRET-99"]

        # Confirm session/load was called for acp-new-1 after restart
        assert any(
            e.get("method") == "session/load"
            and (e.get("params") or {}).get("sessionId") == "acp-new-1"
            for e in _read_log(log_path)
        )


def test_legacy_bridge_db_migrates_safely_without_losing_devices_or_sessions(tmp_path: Path):
    settings = make_test_settings(tmp_path)
    db_path = settings.resolved_db_path
    db_path.parent.mkdir(parents=True, exist_ok=True)

    # Create a legacy pre-sync SQLite schema (without is_external, external_bound, needs_hydration)
    now = utc_now_iso()
    con = sqlite3.connect(str(db_path))
    con.executescript(
        """
        CREATE TABLE devices (
            id TEXT PRIMARY KEY,
            name TEXT NOT NULL,
            platform TEXT NOT NULL,
            token_hash TEXT NOT NULL UNIQUE,
            created_at TEXT NOT NULL,
            revoked_at TEXT
        );
        CREATE TABLE sessions (
            id TEXT PRIMARY KEY,
            workspace_id TEXT NOT NULL,
            title TEXT NOT NULL,
            model TEXT NOT NULL,
            sdk_conversation_id TEXT NOT NULL,
            run_state TEXT NOT NULL DEFAULT 'idle',
            last_seq INTEGER NOT NULL DEFAULT 0,
            created_at TEXT NOT NULL,
            updated_at TEXT NOT NULL
        );
        """
    )
    con.execute(
        "INSERT INTO devices VALUES (?, ?, ?, ?, ?, NULL)",
        ("dev_legacy", "Old Phone", "android", "hash_legacy_123", now),
    )
    con.execute(
        "INSERT INTO sessions VALUES (?, ?, ?, ?, ?, 'idle', 4, ?, ?)",
        ("ses_legacy_1", "ws_demo", "Legacy Chat", "pro", "a" * 32, now, now),
    )
    con.commit()
    con.close()

    app = create_app(settings)
    with TestClient(app) as client:
        assert client.portal is not None
        devices = client.portal.call(app.state.runtime.device_repo.list_all)
        assert any(d.id == "dev_legacy" for d in devices)

        rec = client.portal.call(app.state.runtime.session_repo.get, "ses_legacy_1")
        assert rec is not None
        assert rec.title == "Legacy Chat"
        assert rec.last_seq == 4
        assert rec.is_external is False
        assert rec.external_bound is False
        assert rec.needs_hydration is False


def test_list_sessions_gracefully_degrades_when_agy_unavailable(tmp_path: Path):
    settings = make_test_settings(tmp_path)
    settings.sdk.adapter = "agy_acp"
    app = create_app(settings)
    adapter = app.state.runtime.adapter
    assert isinstance(adapter, AgyAcpAdapter)
    adapter._command_override = [sys.executable, "-c", "import sys; sys.exit(1)"]
    adapter._list_cache_ttl = 0.0

    with TestClient(app) as client:
        headers, _ = pair_and_get_headers(client, app)
        sid = client.post(
            "/api/v1/sessions",
            headers=headers,
            json={"workspace_id": "ws_demo", "title": "Local Fallback"},
        ).json()["session_id"]

        resp = client.get("/api/v1/sessions", params={"workspace_id": "ws_demo"}, headers=headers)
        assert resp.status_code == 200
        assert [s["session_id"] for s in resp.json()["sessions"]] == [sid]
