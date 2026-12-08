"""Unit & integration tests for `/api/v1/dashboard`, `agy` CLI parsers, and Desktop 2.0 mirror."""

from __future__ import annotations

import json
import sqlite3
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

from agy_bridge.agent.usage_service import (
    build_fallback_models,
    build_heatmap_26w,
    build_quota_details,
    parse_agy_models,
    parse_agy_usage,
)
from agy_bridge.app import create_app
from agy_bridge.config import WorkspaceConfig
from agy_bridge.schemas.common import utc_now_iso
from agy_bridge.workspace.desktop_reader import (
    STEP_TYPE_PLANNER_RESPONSE,
    STEP_TYPE_TOOL_EXECUTION,
    STEP_TYPE_USER_INPUT,
    DesktopConversationReader,
    parse_annotation_pbtxt,
)
from tests.conftest import init_git_repo, make_test_settings, pair_and_get_headers

# ---------------------------------------------------------------------------
# Minimal protobuf wire-format encoder helpers for deterministic test fixtures
# ---------------------------------------------------------------------------


def _enc_varint(val: int) -> bytes:
    out = bytearray()
    v = val & 0xFFFFFFFFFFFFFFFF
    while True:
        b = v & 0x7F
        v >>= 7
        if v:
            out.append(b | 0x80)
        else:
            out.append(b)
            break
    return bytes(out)


def _pb_varint(field_num: int, val: int) -> bytes:
    return _enc_varint((field_num << 3) | 0) + _enc_varint(val)


def _pb_bytes(field_num: int, raw: bytes) -> bytes:
    return _enc_varint((field_num << 3) | 2) + _enc_varint(len(raw)) + raw


def _pb_str(field_num: int, text: str) -> bytes:
    return _pb_bytes(field_num, text.encode("utf-8"))


def _pb_timestamp(seconds: int, nanos: int = 0) -> bytes:
    return _pb_varint(1, seconds) + (_pb_varint(2, nanos) if nanos else b"")


def _create_desktop_db(
    base_dir: Path,
    *,
    cid: str,
    workspace_uri: str,
    created_ts: int,
    steps: list[tuple[int, int, int, bytes, bytes | None, bytes]],
    gen_rows: list[tuple[int, str, int, int, int]],
    title: str | None = None,
    archived: bool = False,
    is_worker: bool = False,
) -> Path:
    conv_dir = base_dir / "conversations"
    ann_dir = base_dir / "annotations"
    conv_dir.mkdir(parents=True, exist_ok=True)
    ann_dir.mkdir(parents=True, exist_ok=True)

    db_path = conv_dir / f"{cid}.db"
    con = sqlite3.connect(str(db_path))
    con.executescript(
        """
        CREATE TABLE trajectory_meta (
            trajectory_id text PRIMARY KEY,
            cascade_id text,
            trajectory_type integer,
            source integer
        );
        CREATE TABLE trajectory_metadata_blob (
            id text PRIMARY KEY DEFAULT "main",
            data blob
        );
        CREATE TABLE steps (
            idx integer PRIMARY KEY,
            step_type integer NOT NULL DEFAULT 0,
            status integer NOT NULL DEFAULT 0,
            has_subtrajectory numeric NOT NULL DEFAULT false,
            metadata blob,
            error_details blob,
            permissions blob,
            task_details blob,
            render_info blob,
            step_payload blob,
            step_format integer NOT NULL DEFAULT 0
        );
        CREATE TABLE gen_metadata (
            idx integer PRIMARY KEY,
            data blob,
            size integer NOT NULL DEFAULT 0
        );
        """
    )
    con.execute(
        "INSERT INTO trajectory_meta VALUES (?, ?, 4, 1)",
        (f"traj-{cid}", cid),
    )

    meta_blob = (
        _pb_bytes(1, _pb_str(1, workspace_uri))
        + _pb_bytes(2, _pb_timestamp(created_ts))
        + _pb_str(6, cid)
    )
    if is_worker:
        meta_blob += _pb_bytes(8, _pb_str(1, "worker") + _pb_str(2, "Swarm Worker"))
    con.execute("INSERT INTO trajectory_metadata_blob VALUES ('main', ?)", (meta_blob,))

    for idx, stype, status_code, meta, err_blob, payload in steps:
        con.execute(
            "INSERT INTO steps (idx, step_type, status, metadata, error_details, step_payload) "
            "VALUES (?, ?, ?, ?, ?, ?)",
            (idx, stype, status_code, meta, err_blob, payload),
        )

    for gidx, model_name, in_tok, cached_tok, out_tok in gen_rows:
        usage_pb = _pb_varint(2, in_tok) + _pb_varint(3, out_tok) + _pb_varint(5, cached_tok)
        inner_pb = _pb_bytes(4, usage_pb) + _pb_str(19, model_name)
        gblob = _pb_bytes(1, inner_pb)
        con.execute("INSERT INTO gen_metadata VALUES (?, ?, 0)", (gidx, gblob))

    con.commit()
    con.close()

    if title is not None or archived:
        parts = []
        if title is not None:
            escaped = title.replace("\\", "\\\\").replace('"', '\\"')
            parts.append(f'title:"{escaped}"')
        if archived:
            parts.append("archived:true")
        parts.append(f"last_user_view_time:{{seconds:{created_ts + 60} nanos:0}}")
        (ann_dir / f"{cid}.pbtxt").write_text("  ".join(parts) + "\n", encoding="utf-8")

    return db_path


def _make_standard_steps(ts: int) -> list[tuple[int, int, int, bytes, bytes | None, bytes]]:
    meta_user = _pb_bytes(1, _pb_timestamp(ts))
    payload_user = _pb_varint(1, STEP_TYPE_USER_INPUT) + _pb_bytes(
        19, _pb_str(2, "帮我检查 Bridge 代码")
    )

    meta_plan_1 = _pb_bytes(1, _pb_timestamp(ts + 5))
    tc_pb = (
        _pb_str(1, "call_desk_1")
        + _pb_str(2, "read_file")
        + _pb_str(3, json.dumps({"Path": "hello.py"}))
    )
    payload_plan_1 = _pb_varint(1, STEP_TYPE_PLANNER_RESPONSE) + _pb_bytes(
        20, _pb_str(3, "先查看 hello.py 文件内容") + _pb_bytes(7, tc_pb)
    )

    meta_tool = _pb_bytes(1, _pb_timestamp(ts + 8)) + _pb_bytes(4, tc_pb)
    tool_result_pb = _pb_bytes(2, _pb_str(1, "print('hello')\n"))
    payload_tool = (
        _pb_varint(1, STEP_TYPE_TOOL_EXECUTION)
        + _pb_bytes(5, meta_tool)
        + _pb_bytes(140, tool_result_pb)
    )

    meta_plan_2 = _pb_bytes(1, _pb_timestamp(ts + 12))
    payload_plan_2 = _pb_varint(1, STEP_TYPE_PLANNER_RESPONSE) + _pb_bytes(
        20, _pb_str(1, "代码检查完成，一切正常！")
    )

    return [
        (0, STEP_TYPE_USER_INPUT, 3, meta_user, None, payload_user),
        (1, STEP_TYPE_PLANNER_RESPONSE, 3, meta_plan_1, None, payload_plan_1),
        (2, STEP_TYPE_TOOL_EXECUTION, 3, meta_tool, None, payload_tool),
        (3, STEP_TYPE_PLANNER_RESPONSE, 3, meta_plan_2, None, payload_plan_2),
    ]


# ---------------------------------------------------------------------------
# 1. `agy usage` & `agy models` parser unit tests
# ---------------------------------------------------------------------------


REAL_AGY_USAGE_SAMPLE = """\
Gemini Models\tWeekly Limit Remaining\t44%\t2026-12-13T08:09:38Z
Gemini Models\tFive Hour Limit Remaining\t94%\t2026-12-07T17:30:39Z
Claude and GPT models\tWeekly Limit Remaining\t100%\t1970-01-01T00:00:00Z
Claude and GPT models\tFive Hour Limit Remaining\t100%\t1970-01-01T00:00:00Z
"""

REAL_AGY_MODELS_SAMPLE = """\
Fetching available models...
gemini-4-neon-high\tGemini 4 Neon (High)
gemini-4-neon-xhigh\tGemini 4 Neon (XHigh)
gemini-4-neon-medium\tGemini 4 Neon (Medium)
gemini-4-carbon-medium\tGemini 4 Carbon (Medium)
gemini-pro-orchestrator-neon\tOrchestrator (Neon)
claude-opus-5-5-high\tClaude Opus 5.5 (High)
claude-sonnet-5-5-low\tClaude Sonnet 5.5 (Low)
"""


def test_parse_agy_usage_and_models_real_format():
    ref_now = datetime(2026, 12, 7, 13, 0, 0, tzinfo=timezone.utc)
    pools, pool_meta = parse_agy_usage(REAL_AGY_USAGE_SAMPLE, now=ref_now)
    assert [p.id for p in pools] == ["gemini", "claude_gpt"]

    gem = pools[0]
    assert gem.name == "Gemini"
    assert gem.five_hour_pct == 94
    assert gem.weekly_pct == 44
    assert gem.status_label == "充裕"
    assert "小时后重置" in gem.reset_hint

    cg = pools[1]
    assert cg.name == "Claude / GPT"
    assert cg.five_hour_pct == 100
    assert cg.weekly_pct == 100
    assert cg.status_label == "充裕"
    assert cg.reset_hint == "额度满载"
    assert pool_meta["claude_gpt"] == (100, "")

    models = parse_agy_models(REAL_AGY_MODELS_SAMPLE)
    assert len(models) == 7
    by_id = {m.id: m for m in models}
    assert by_id["gemini-4-neon-high"].display_name == "Gemini 4 Neon"
    assert by_id["gemini-4-neon-high"].tier == "高"
    assert by_id["gemini-4-neon-high"].pool == "gemini"
    assert by_id["gemini-4-neon-xhigh"].tier == "极高"
    assert by_id["claude-opus-5-5-high"].display_name == "Claude Opus 5.5"
    assert by_id["claude-opus-5-5-high"].pool == "claude_gpt"
    assert by_id["claude-sonnet-5-5-low"].tier == "低"

    details = build_quota_details(models, pools, pool_meta)
    detail_names = {d.display_name for d in details}
    assert {"Gemini 4 Neon", "Gemini 4 Carbon", "Claude Opus 5.5", "Claude Sonnet 5.5"} <= detail_names
    neon_detail = next(d for d in details if d.display_name == "Gemini 4 Neon")
    assert neon_detail.model_id == "gemini-4-neon-high"
    assert neon_detail.remaining_pct == 94
    assert neon_detail.reset_at == "2026-12-07T17:30:39Z"


def test_parse_agy_usage_low_and_exhausted_labels_and_fallback_models():
    sample = (
        "Gemini Models\tFive Hour Limit Remaining\t0%\t2026-12-07T14:25:00Z\n"
        "Gemini Models\tWeekly Limit Remaining\t15%\t2026-12-13T00:00:00Z\n"
        "Claude and GPT models\tFive Hour Limit Remaining\t12%\t2026-12-07T16:00:00Z\n"
        "Claude and GPT models\tWeekly Limit Remaining\t50%\t2026-12-13T00:00:00Z\n"
    )
    ref_now = datetime(2026, 12, 7, 14, 0, 0, tzinfo=timezone.utc)
    pools, _ = parse_agy_usage(sample, now=ref_now)
    assert pools[0].status_label == "已耗尽"
    assert pools[0].reset_hint == "约 25 分钟后重置"
    assert pools[1].status_label == "紧张"

    fb = build_fallback_models({"pro": "gemini-4-neon-high", "flash": "gemini-4-carbon-medium"})
    assert [m.id for m in fb] == ["gemini-4-neon-high", "gemini-4-carbon-medium"]
    assert all(m.pool == "gemini" for m in fb)


def test_build_heatmap_26w_exact_shape_and_bounds():
    ref_today = date(2026, 12, 7)  # Monday
    old_day = (ref_today - timedelta(weeks=30)).isoformat()
    start_day = (ref_today - timedelta(weeks=25)).isoformat()
    counts = {
        old_day: 99,  # outside 26-week window -> ignored
        start_day: 3,
        ref_today.isoformat(): 7,
        "not-a-date": 5,
    }
    grid = build_heatmap_26w(counts, today=ref_today)
    assert len(grid) == 26
    assert all(len(week) == 7 for week in grid)
    assert all(v >= 0 for week in grid for v in week)
    assert grid[0][0] == 3
    assert grid[25][0] == 7
    assert sum(sum(w) for w in grid) == 10


# ---------------------------------------------------------------------------
# 2. Desktop SQLite + protobuf reader unit tests
# ---------------------------------------------------------------------------


def test_desktop_reader_parses_db_annotations_history_and_handles_corrupt_bytes(tmp_path: Path):
    desktop_dir = tmp_path / "antigravity"
    ws_dir = tmp_path / "repo_a"
    ws_dir.mkdir()
    ws_uri = ws_dir.resolve().as_uri()
    now_ts = int(datetime.now(timezone.utc).timestamp()) - 300

    _create_desktop_db(
        desktop_dir,
        cid="11111111-1111-1111-1111-111111111111",
        workspace_uri=ws_uri,
        created_ts=now_ts,
        steps=_make_standard_steps(now_ts),
        gen_rows=[
            (0, "gemini-4-neon", 10_000, 90_000, 2_000),
            (1, "gemini-4-neon", 5_000, 95_000, 1_500),
        ],
        title='Desktop "Quoted" Chat',
        archived=False,
    )
    # Also create a corrupt/malformed DB file that must be skipped without crashing
    (desktop_dir / "conversations" / "corrupt-bad.db").write_bytes(b"not a sqlite file")

    ann = parse_annotation_pbtxt(
        desktop_dir / "annotations" / "11111111-1111-1111-1111-111111111111.pbtxt"
    )
    assert ann.title == 'Desktop "Quoted" Chat'
    assert ann.archived is False

    reader = DesktopConversationReader(desktop_dir)
    convs = reader.list_conversations(include_workers=False, include_archived=True)
    assert len(convs) == 1
    c = convs[0]
    assert c.conversation_id == "11111111-1111-1111-1111-111111111111"
    assert c.title == 'Desktop "Quoted" Chat'
    assert c.model == "gemini-4-neon"
    assert c.model_calls == 2
    assert c.input_tokens == 15_000
    assert c.cached_tokens == 185_000
    assert c.output_tokens == 3_500
    assert c.total_tokens == 203_500

    history = reader.load_history(c.conversation_id)
    assert len(history) == 4
    assert history[0].item.text == "帮我检查 Bridge 代码"  # type: ignore[union-attr]
    assert history[1].item.text == "先查看 hello.py 文件内容"  # type: ignore[union-attr]
    assert history[2].item.tool == "read_file"  # type: ignore[union-attr]
    assert history[2].item.output == "print('hello')\n"  # type: ignore[union-attr]
    assert history[3].item.text == "代码检查完成，一切正常！"  # type: ignore[union-attr]


# ---------------------------------------------------------------------------
# 3. `/api/v1/dashboard` endpoint, caching, range/workspace/archived filtering
# ---------------------------------------------------------------------------


def test_dashboard_endpoint_contract_caching_and_filtering(tmp_path: Path):
    ws_a = tmp_path / "ws_a"
    ws_b = tmp_path / "ws_b"
    init_git_repo(ws_a)
    init_git_repo(ws_b)
    desktop_dir = tmp_path / "desktop_ag"

    now_dt = datetime.now(timezone.utc)
    recent_ts = int((now_dt - timedelta(days=2)).timestamp())
    mid_ts = int((now_dt - timedelta(days=15)).timestamp())
    old_ts = int((now_dt - timedelta(days=60)).timestamp())

    # Conv 1: ws_a, 2 days ago, active (100k tokens)
    _create_desktop_db(
        desktop_dir,
        cid="aaaa1111-0000-0000-0000-000000000001",
        workspace_uri=ws_a.resolve().as_uri(),
        created_ts=recent_ts,
        steps=_make_standard_steps(recent_ts),
        gen_rows=[(0, "gemini-4-neon", 10_000, 88_000, 2_000)],
        title="Recent A",
        archived=False,
    )
    # Conv 2: ws_a, 15 days ago, active (200k tokens)
    _create_desktop_db(
        desktop_dir,
        cid="aaaa2222-0000-0000-0000-000000000002",
        workspace_uri=ws_a.resolve().as_uri(),
        created_ts=mid_ts,
        steps=_make_standard_steps(mid_ts),
        gen_rows=[(0, "gemini-4-hydrogen", 20_000, 175_000, 5_000)],
        title="Mid A",
        archived=False,
    )
    # Conv 3: ws_b, 60 days ago, ARCHIVED (300k tokens)
    _create_desktop_db(
        desktop_dir,
        cid="bbbb3333-0000-0000-0000-000000000003",
        workspace_uri=ws_b.resolve().as_uri(),
        created_ts=old_ts,
        steps=_make_standard_steps(old_ts),
        gen_rows=[(0, "gemini-4-neon", 30_000, 265_000, 5_000)],
        title="Old Archived B",
        archived=True,
    )

    settings = make_test_settings(
        tmp_path,
        workspaces=[
            WorkspaceConfig(id="ws_a", name="Workspace A", root_path=ws_a),
            WorkspaceConfig(id="ws_b", name="Workspace B", root_path=ws_b),
        ],
        desktop_antigravity_dir=desktop_dir,
    )
    settings.sdk.model_map = {"pro": "gemini-4-neon-high", "flash": "gemini-4-carbon-medium"}
    app = create_app(settings)

    cli_calls: list[list[str]] = []

    async def fake_cli(cmd: list[str]) -> tuple[int, str, str]:
        cli_calls.append(list(cmd))
        if len(cmd) >= 2 and cmd[1] == "usage":
            return 0, REAL_AGY_USAGE_SAMPLE, ""
        if len(cmd) >= 2 and cmd[1] == "models":
            return 0, REAL_AGY_MODELS_SAMPLE, ""
        return 1, "", "unknown"

    app.state.runtime.usage_service._cli_runner = fake_cli
    app.state.runtime.usage_service._cache_ttl = 60.0

    with TestClient(app) as client:
        # 1. Requires Bearer auth
        assert client.get("/api/v1/dashboard").status_code == 401

        headers, _ = pair_and_get_headers(client, app)

        # 2. Full contract check (range=all, include_archived=false -> Conv1 + Conv2 = 300k tokens)
        r_all = client.get("/api/v1/dashboard", headers=headers)
        assert r_all.status_code == 200
        body = r_all.json()
        assert body["host_name"] == "Test-PC"
        assert body["adapter"] == "mock"
        assert body["online"] is True
        assert body["network_mode"] == "局域网直连 · TLS 加密"
        assert body["active_runs"] == 0
        assert body["pending_approvals"] == 0
        assert body["default_model"] == "gemini-4-neon-high"
        assert len(body["quota_pools"]) == 2
        assert len(body["quota_details"]) >= 4
        assert len(body["models"]) == 7

        hm = body["heatmap_26w"]
        assert len(hm) == 26
        assert all(len(week) == 7 and all(isinstance(v, int) and v >= 0 for v in week) for week in hm)

        stats = body["stats"]
        assert stats["session_count"] == 2
        assert stats["model_calls"] == 2
        assert stats["total_tokens"] == 300_000
        assert stats["active_days"] == 2
        assert stats["cache_hit_pct"] == 90  # (88k+175k)/(10k+20k+88k+175k) = 263/293 = 89.76%
        assert stats["hp_books"] == 3

        # 3. Verify 60s CLI cache: second request must NOT re-invoke `agy usage` / `agy models`
        assert len(cli_calls) == 2
        r_7d = client.get("/api/v1/dashboard", params={"range": "7d"}, headers=headers)
        assert r_7d.status_code == 200
        assert len(cli_calls) == 2  # served from 60s cache!
        assert r_7d.json()["stats"]["session_count"] == 1
        assert r_7d.json()["stats"]["total_tokens"] == 100_000

        # 4. include_archived=true adds Conv 3 (total 600k tokens)
        r_arch = client.get(
            "/api/v1/dashboard",
            params={"range": "all", "include_archived": "true"},
            headers=headers,
        )
        assert r_arch.status_code == 200
        assert r_arch.json()["stats"]["session_count"] == 3
        assert r_arch.json()["stats"]["total_tokens"] == 600_000
        assert r_arch.json()["stats"]["hp_books"] == 6

        # 5. workspace_id filter isolates ws_b (0 unarchived, 1 archived)
        r_ws_b = client.get(
            "/api/v1/dashboard",
            params={"workspace_id": "ws_b", "include_archived": "false"},
            headers=headers,
        )
        assert r_ws_b.status_code == 200
        assert r_ws_b.json()["stats"]["session_count"] == 0
        assert r_ws_b.json()["stats"]["total_tokens"] == 0

        r_ws_b_arch = client.get(
            "/api/v1/dashboard",
            params={"workspace_id": "ws_b", "include_archived": "true"},
            headers=headers,
        )
        assert r_ws_b_arch.status_code == 200
        assert r_ws_b_arch.json()["stats"]["session_count"] == 1
        assert r_ws_b_arch.json()["stats"]["total_tokens"] == 300_000

        # 6. Unknown workspace returns 404
        assert (
            client.get(
                "/api/v1/dashboard",
                params={"workspace_id": "ws_nonexistent"},
                headers=headers,
            ).status_code
            == 404
        )


def test_dashboard_gracefully_falls_back_in_mock_mode(bridge_client):
    client, app = bridge_client
    headers, _ = pair_and_get_headers(client, app)

    r = client.get("/api/v1/dashboard", headers=headers)
    assert r.status_code == 200
    body = r.json()
    assert body["quota_pools"] == []
    assert body["quota_details"] == []
    assert len(body["models"]) >= 2  # from config model_map fallback
    assert len(body["heatmap_26w"]) == 26
    assert all(len(w) == 7 for w in body["heatmap_26w"])


# ---------------------------------------------------------------------------
# 4. Desktop session mirror, lazy hydration & read-only enforcement
# ---------------------------------------------------------------------------


def test_desktop_mirror_sessions_hydration_and_read_only_guard(tmp_path: Path):
    ws_dir = tmp_path / "ws_demo"
    init_git_repo(ws_dir)
    desktop_dir = tmp_path / "desktop_ag"
    now_ts = int(datetime.now(timezone.utc).timestamp()) - 120

    _create_desktop_db(
        desktop_dir,
        cid="dddd1111-0000-0000-0000-000000000001",
        workspace_uri=ws_dir.resolve().as_uri(),
        created_ts=now_ts,
        steps=_make_standard_steps(now_ts),
        gen_rows=[(0, "gemini-4-neon", 5_000, 15_000, 1_000)],
        title="Active Desktop Chat",
        archived=False,
    )
    _create_desktop_db(
        desktop_dir,
        cid="dddd2222-0000-0000-0000-000000000002",
        workspace_uri=ws_dir.resolve().as_uri(),
        created_ts=now_ts - 600,
        steps=_make_standard_steps(now_ts - 600),
        gen_rows=[(0, "gemini-4-neon", 5_000, 15_000, 1_000)],
        title="Archived Desktop Chat",
        archived=True,
    )

    settings = make_test_settings(
        tmp_path,
        workspaces=[WorkspaceConfig(id="ws_demo", name="Demo", root_path=ws_dir)],
        desktop_antigravity_dir=desktop_dir,
        desktop_control_enabled=False,
    )
    app = create_app(settings)

    with TestClient(app) as client:
        headers, _ = pair_and_get_headers(client, app)

        # Default include_archived=false returns only the active desktop conversation
        r_list = client.get("/api/v1/sessions", headers=headers)
        assert r_list.status_code == 200
        sessions = r_list.json()["sessions"]
        assert len(sessions) == 1
        desk = sessions[0]
        assert desk["title"] == "Active Desktop Chat"
        assert desk["source"] == "desktop"
        assert desk["read_only"] is True
        desk_sid = desk["session_id"]

        # include_archived=true returns both
        r_list_arch = client.get(
            "/api/v1/sessions",
            params={"include_archived": "true"},
            headers=headers,
        )
        assert r_list_arch.status_code == 200
        assert {s["title"] for s in r_list_arch.json()["sessions"]} == {
            "Active Desktop Chat",
            "Archived Desktop Chat",
        }

        # Subscribe over WS lazily hydrates desktop history cleanly
        with client.websocket_connect("/ws/v1/stream", headers=headers) as ws:
            ws.send_json({"type": "subscribe_session", "session_id": desk_sid, "last_seq": 0})
            frames = []
            for _ in range(30):
                ev = ws.receive_json()
                frames.append(ev)
                if ev["type"] == "sync_complete":
                    break

            replayed = frames[:-1]
            assert [e["type"] for e in replayed] == [
                "user_message",
                "block_started",
                "block_finished",
                "tool_call_started",
                "tool_call_finished",
                "block_started",
                "block_finished",
            ]
            assert replayed[0]["payload"]["text"] == "帮我检查 Bridge 代码"
            assert replayed[2]["payload"]["content"] == "先查看 hello.py 文件内容"
            assert replayed[4]["payload"]["output_preview"] == "print('hello')\n"
            assert replayed[6]["payload"]["content"] == "代码检查完成，一切正常！"

            # Sending a prompt to read_only=True desktop session returns SESSION_READ_ONLY error
            ws.send_json(
                {
                    "type": "send_prompt",
                    "session_id": desk_sid,
                    "client_msg_id": "try-write-desktop-1",
                    "text": "hello?",
                }
            )
            err_frame = ws.receive_json()
            assert err_frame["type"] == "error"
            assert err_frame["payload"]["code"] == "SESSION_READ_ONLY"

        # REST GET /events also returns hydrated events
        r_ev = client.get(f"/api/v1/sessions/{desk_sid}/events", headers=headers)
        assert r_ev.status_code == 200
        assert len(r_ev.json()["events"]) == 7

        # DELETE on read-only desktop session is rejected with 403 SESSION_READ_ONLY
        r_del = client.delete(f"/api/v1/sessions/{desk_sid}", headers=headers)
        assert r_del.status_code == 403
        assert r_del.json()["error"]["code"] == "SESSION_READ_ONLY"


def test_legacy_db_migrates_source_read_only_and_archived_safely(tmp_path: Path):
    settings = make_test_settings(tmp_path)
    db_path = settings.resolved_db_path
    db_path.parent.mkdir(parents=True, exist_ok=True)
    now = utc_now_iso()

    con = sqlite3.connect(str(db_path))
    con.executescript(
        """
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
        "INSERT INTO sessions VALUES (?, ?, ?, ?, ?, 'idle', 2, ?, ?)",
        ("ses_old_v1", "ws_demo", "V1 Session", "pro", "b" * 32, now, now),
    )
    con.commit()
    con.close()

    app = create_app(settings)
    with TestClient(app) as client:
        headers, _ = pair_and_get_headers(client, app)
        r = client.get("/api/v1/sessions/ses_old_v1", headers=headers)
        assert r.status_code == 200
        body = r.json()
        assert body["source"] == "agy"
        assert body["read_only"] is False
