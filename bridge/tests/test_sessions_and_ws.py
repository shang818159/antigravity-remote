"""Tests for Session CRUD, WS /ws/v1/stream, active_streams reconnect, replay cap, idempotency, and 409."""

from __future__ import annotations

import asyncio
import re
import time

from fastapi.testclient import TestClient

from agy_bridge.agent.base import MockStep
from agy_bridge.app import create_app
from tests.conftest import get_mock_adapter, make_test_settings, pair_and_get_headers


def _recv_until(ws, predicate, *, max_events: int = 80) -> list[dict]:
    received: list[dict] = []
    for _ in range(max_events):
        ev = ws.receive_json()
        received.append(ev)
        if predicate(ev):
            return received
    raise AssertionError(f"Did not receive matching event within {max_events} frames; got: {received}")


def test_session_crud_and_32char_conversation_id(bridge_client):
    client, app = bridge_client
    headers, _ = pair_and_get_headers(client, app)

    r_create = client.post(
        "/api/v1/sessions",
        headers=headers,
        json={"workspace_id": "ws_demo", "title": "Fix auth bug", "model": "pro"},
    )
    assert r_create.status_code == 201
    ses = r_create.json()
    sid = ses["session_id"]
    assert sid.startswith("ses_")
    assert ses["workspace_id"] == "ws_demo"
    assert ses["run_state"] == "idle"
    assert ses["last_seq"] == 0
    assert ses["pending_approvals"] == 0

    # Verify 32-char hex sdk_conversation_id stored in SQLite per v1.1 Section 7.3
    rec = asyncio.run(app.state.runtime.session_repo.get(sid))
    assert rec is not None
    assert len(rec.sdk_conversation_id) >= 32
    assert re.fullmatch(r"[a-zA-Z0-9-]+", rec.sdk_conversation_id)

    # List & get
    r_list = client.get("/api/v1/sessions", params={"workspace_id": "ws_demo", "limit": 20}, headers=headers)
    assert r_list.status_code == 200
    assert any(s["session_id"] == sid for s in r_list.json()["sessions"])

    r_get = client.get(f"/api/v1/sessions/{sid}", headers=headers)
    assert r_get.status_code == 200
    assert r_get.json()["title"] == "Fix auth bug"

    # Delete -> subsequent GET is 404 SESSION_NOT_FOUND
    r_del = client.delete(f"/api/v1/sessions/{sid}", headers=headers)
    assert r_del.status_code == 200
    assert r_del.json()["deleted"] is True

    r_missing = client.get(f"/api/v1/sessions/{sid}", headers=headers)
    assert r_missing.status_code == 404
    assert r_missing.json()["error"]["code"] == "SESSION_NOT_FOUND"


def test_ws_streaming_unicode_offsets_and_global_events(bridge_client):
    client, app = bridge_client
    headers, _ = pair_and_get_headers(client, app)
    adapter = get_mock_adapter(app)
    adapter.set_script(
        lambda prompt, ctx: [
            MockStep(kind="thought", step_index=1, text="先检查"),
            MockStep(kind="thought", step_index=1, text="测试配置..."),
            MockStep(kind="text", step_index=2, text="完成: "),
            MockStep(kind="text", step_index=2, text="🎉OK"),
        ]
    )

    sid = client.post("/api/v1/sessions", headers=headers, json={"workspace_id": "ws_demo"}).json()["session_id"]

    with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
        ws.send_json({"type": "subscribe_session", "session_id": sid, "last_seq": 0})
        sync = ws.receive_json()
        assert sync["type"] == "sync_complete"
        assert sync["payload"]["latest_seq"] == 0
        assert sync["payload"]["truncated"] is False
        assert sync["payload"]["active_streams"] == []

        ws.send_json(
            {
                "type": "send_prompt",
                "session_id": sid,
                "client_msg_id": "msg-unicode-1",
                "text": "run test",
            }
        )
        events = _recv_until(ws, lambda e: e["type"] == "run_finished")

    types = [e["type"] for e in events]
    assert "user_message" in types
    assert "run_started" in types
    assert "block_started" in types
    assert "thought_delta" in types
    assert "token_delta" in types
    assert "block_finished" in types
    assert "run_finished" in types

    thought_deltas = [e["payload"] for e in events if e["type"] == "thought_delta"]
    assert len(thought_deltas) == 2
    assert thought_deltas[0]["offset"] == 0
    assert thought_deltas[1]["offset"] == len("先检查")
    assert thought_deltas[0]["block_id"] == thought_deltas[1]["block_id"]

    thought_finished = [
        e["payload"] for e in events if e["type"] == "block_finished" and e["payload"]["type"] == "thought"
    ][0]
    assert thought_finished["content"] == "先检查测试配置..."
    assert thought_finished["offset"] == 10  # Unicode code points

    text_deltas = [e["payload"] for e in events if e["type"] == "token_delta"]
    assert text_deltas[0]["offset"] == 0
    assert text_deltas[1]["offset"] == len("完成: ")
    text_finished = [
        e["payload"] for e in events if e["type"] == "block_finished" and e["payload"]["type"] == "text"
    ][0]
    assert text_finished["content"] == "完成: 🎉OK"
    assert text_finished["offset"] == len("完成: 🎉OK")

    # Persisted events have strictly monotonic seq, ephemeral deltas have seq=None
    persisted_seqs = [e["seq"] for e in events if e["seq"] is not None]
    assert persisted_seqs == sorted(persisted_seqs)
    assert len(set(persisted_seqs)) == len(persisted_seqs)
    assert all(e["seq"] is None for e in events if e["type"] in {"thought_delta", "token_delta", "session_updated"})


def test_ws_reconnect_active_streams_snapshot(bridge_client):
    client, app = bridge_client
    headers, _ = pair_and_get_headers(client, app)
    adapter = get_mock_adapter(app)
    adapter.set_script(
        lambda prompt, ctx: [
            MockStep(kind="text", step_index=1, text="Part1-"),
            MockStep(kind="text", step_index=1, text="Part2", delay=0.4),
        ]
    )

    sid = client.post("/api/v1/sessions", headers=headers, json={"workspace_id": "ws_demo"}).json()["session_id"]

    # Connect, trigger prompt, wait until first token_delta arrives, then disconnect mid-stream
    last_seq = 0
    first_block_id = None
    with client.websocket_connect("/ws/v1/stream", headers=headers) as ws1:
        ws1.send_json({"type": "subscribe_session", "session_id": sid, "last_seq": 0})
        ws1.receive_json()  # sync_complete
        ws1.send_json(
            {
                "type": "send_prompt",
                "session_id": sid,
                "client_msg_id": "msg-reconn-1",
                "text": "stream slowly",
            }
        )
        seen = _recv_until(ws1, lambda e: e["type"] == "token_delta")
        for ev in seen:
            if ev["seq"] is not None:
                last_seq = ev["seq"]
        first_block_id = seen[-1]["payload"]["block_id"]

    # Reconnect immediately while Part2 is still sleeping -> sync_complete must contain active_streams
    with client.websocket_connect("/ws/v1/stream", headers=headers) as ws2:
        ws2.send_json({"type": "subscribe_session", "session_id": sid, "last_seq": last_seq})
        sync_events = _recv_until(ws2, lambda e: e["type"] == "sync_complete")
        sync_ev = sync_events[-1]
        active = sync_ev["payload"]["active_streams"]
        assert len(active) == 1
        assert active[0]["block_id"] == first_block_id
        assert active[0]["type"] == "text"
        assert active[0]["content"] == "Part1-"
        assert active[0]["offset"] == len("Part1-")

        rest = _recv_until(ws2, lambda e: e["type"] == "run_finished")
        assert any(e["type"] == "block_finished" and e["payload"]["content"] == "Part1-Part2" for e in rest)


def test_ws_replay_cap_200_and_rest_pagination_fallback(bridge_client):
    client, app = bridge_client
    headers, _ = pair_and_get_headers(client, app)
    sid = client.post("/api/v1/sessions", headers=headers, json={"workspace_id": "ws_demo"}).json()["session_id"]

    # Seed 205 persisted events directly via EventRepository
    async def seed_events():
        for i in range(205):
            await app.state.runtime.event_repo.append(
                session_id=sid,
                event_type="user_message",
                payload={"client_msg_id": f"seed-{i}", "text": f"msg {i}"},
            )

    asyncio.run(seed_events())

    # Subscribing from last_seq=0 must cap WS replay at 200 events and set truncated=True
    with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
        ws.send_json({"type": "subscribe_session", "session_id": sid, "last_seq": 0})
        frames = _recv_until(ws, lambda e: e["type"] == "sync_complete", max_events=250)

    replayed = [f for f in frames if f["type"] != "sync_complete"]
    sync = frames[-1]
    assert len(replayed) == 200
    assert replayed[0]["seq"] == 1
    assert replayed[-1]["seq"] == 200
    assert sync["payload"]["truncated"] is True
    assert sync["payload"]["latest_seq"] == 205

    # REST pagination fetches the remaining 5 events cleanly
    r_rest = client.get(
        f"/api/v1/sessions/{sid}/events",
        params={"after_seq": 200, "limit": 200},
        headers=headers,
    )
    assert r_rest.status_code == 200
    page = r_rest.json()
    assert page["has_more"] is False
    assert page["latest_seq"] == 205
    assert [e["seq"] for e in page["events"]] == [201, 202, 203, 204, 205]


def test_send_prompt_idempotency_and_409_run_in_progress(bridge_client):
    client, app = bridge_client
    headers, _ = pair_and_get_headers(client, app)
    adapter = get_mock_adapter(app)
    adapter.set_script(
        lambda prompt, ctx: [
            MockStep(kind="text", step_index=1, text="working...", delay=0.35),
        ]
    )

    sid = client.post("/api/v1/sessions", headers=headers, json={"workspace_id": "ws_demo"}).json()["session_id"]

    with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
        ws.send_json({"type": "subscribe_session", "session_id": sid, "last_seq": 0})
        ws.receive_json()  # sync_complete

        # 1. Start first run
        ws.send_json(
            {
                "type": "send_prompt",
                "session_id": sid,
                "client_msg_id": "idem-1",
                "text": "first prompt",
            }
        )
        _recv_until(ws, lambda e: e["type"] == "run_started")

        # 2. Retry SAME client_msg_id while running -> idempotently ignored (no error, no second run)
        ws.send_json(
            {
                "type": "send_prompt",
                "session_id": sid,
                "client_msg_id": "idem-1",
                "text": "first prompt",
            }
        )

        # 3. Send DIFFERENT client_msg_id while running -> must receive RUN_IN_PROGRESS error
        ws.send_json(
            {
                "type": "send_prompt",
                "session_id": sid,
                "client_msg_id": "second-msg",
                "text": "concurrent prompt",
            }
        )
        frames = _recv_until(ws, lambda e: e["type"] == "run_finished")
        err_events = [e for e in frames if e["type"] == "error"]
        assert len(err_events) == 1
        assert err_events[0]["payload"]["code"] == "RUN_IN_PROGRESS"

        # 4. Now that run 1 finished, retrying "second-msg" succeeds (was NOT burned by 409!)
        #    and retrying "idem-1" is still idempotently ignored
        ws.send_json(
            {
                "type": "send_prompt",
                "session_id": sid,
                "client_msg_id": "idem-1",
                "text": "first prompt",
            }
        )
        ws.send_json(
            {
                "type": "send_prompt",
                "session_id": sid,
                "client_msg_id": "second-msg",
                "text": "concurrent prompt",
            }
        )
        frames2 = _recv_until(ws, lambda e: e["type"] == "run_finished")
        assert any(e["type"] == "user_message" and e["payload"]["client_msg_id"] == "second-msg" for e in frames2)
        assert not any(e["type"] == "user_message" and e["payload"]["client_msg_id"] == "idem-1" for e in frames2)
