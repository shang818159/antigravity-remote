"""Shared pytest fixtures for agy-bridge tests."""

from __future__ import annotations

import subprocess
from pathlib import Path
from typing import Any

import pytest
from fastapi.testclient import TestClient

from agy_bridge.agent.base import MockAgentAdapter
from agy_bridge.app import create_app
from agy_bridge.config import (
    ApprovalConfig,
    BridgeSettings,
    LimitsConfig,
    PairingConfig,
    SdkConfig,
    TlsConfig,
    WorkspaceConfig,
)


def init_git_repo(repo_dir: Path) -> None:
    """Create a real local git repository with an initial commit."""
    repo_dir.mkdir(parents=True, exist_ok=True)
    subprocess.run(["git", "init", "-b", "main"], cwd=repo_dir, check=True, capture_output=True)
    subprocess.run(["git", "config", "user.email", "test@example.com"], cwd=repo_dir, check=True, capture_output=True)
    subprocess.run(["git", "config", "user.name", "Test User"], cwd=repo_dir, check=True, capture_output=True)
    (repo_dir / "hello.py").write_text("print('hello')\n", encoding="utf-8")
    (repo_dir / "logo.png").write_bytes(b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR")
    subprocess.run(["git", "add", "."], cwd=repo_dir, check=True, capture_output=True)
    subprocess.run(["git", "commit", "-m", "initial commit"], cwd=repo_dir, check=True, capture_output=True)


def make_test_settings(
    tmp_path: Path,
    *,
    workspaces: list[WorkspaceConfig] | None = None,
    approval_timeout: int = 10,
    ws_replay_limit: int = 200,
    rate_limit_per_minute: int = 5,
    max_failed_attempts: int = 5,
    pair_ttl: int = 300,
    git_diff_max_bytes: int = 131_072,
    tool_output_max_bytes: int = 16_384,
    desktop_antigravity_dir: Path | None = None,
    desktop_control_enabled: bool = True,
    desktop_poll_interval_seconds: float = 1.2,
) -> BridgeSettings:
    data_dir = tmp_path / "data"
    if workspaces is None:
        ws_dir = tmp_path / "ws_demo"
        init_git_repo(ws_dir)
        workspaces = [WorkspaceConfig(id="ws_demo", name="Demo Repo", root_path=ws_dir)]

    return BridgeSettings(
        host_name="Test-PC",
        bind_host="127.0.0.1",
        port=8765,
        data_dir=data_dir,
        db_path=data_dir / "bridge.db",
        desktop_antigravity_dir=desktop_antigravity_dir or (data_dir / "desktop_empty"),
        desktop_control_enabled=desktop_control_enabled,
        desktop_poll_interval_seconds=desktop_poll_interval_seconds,
        tls=TlsConfig(
            enabled=True,
            cert_path=data_dir / "cert.pem",
            key_path=data_dir / "key.pem",
        ),
        advertised_endpoints=["https://100.88.1.2:8765", "https://192.168.1.10:8765"],
        cors_allowed_origins=[],
        pairing=PairingConfig(
            ttl_seconds=pair_ttl,
            max_failed_attempts=max_failed_attempts,
            rate_limit_per_minute=rate_limit_per_minute,
        ),
        approval=ApprovalConfig(timeout_seconds=approval_timeout),
        limits=LimitsConfig(
            git_diff_max_bytes=git_diff_max_bytes,
            tool_args_max_bytes=4096,
            tool_output_max_bytes=tool_output_max_bytes,
            ws_replay_limit=ws_replay_limit,
        ),
        sdk=SdkConfig(adapter="mock", save_dir=data_dir / "sdk_sessions"),
        workspaces=workspaces,
    )


@pytest.fixture
def bridge_client(tmp_path: Path):
    settings = make_test_settings(tmp_path)
    app = create_app(settings)
    with TestClient(app) as client:
        yield client, app


def pair_and_get_headers(client: TestClient, app: Any) -> tuple[dict[str, str], str]:
    pair_code = app.state.runtime.pairing_manager.current_qr_payload().pair_code
    resp = client.post(
        "/api/v1/pair",
        json={"pair_code": pair_code, "device_name": "Pixel 9 Pro", "platform": "android"},
    )
    assert resp.status_code == 200, resp.text
    body = resp.json()
    return {"Authorization": f"Bearer {body['access_token']}"}, body["device_id"]


def get_mock_adapter(app: Any) -> MockAgentAdapter:
    adapter = app.state.runtime.adapter
    assert isinstance(adapter, MockAgentAdapter)
    return adapter
