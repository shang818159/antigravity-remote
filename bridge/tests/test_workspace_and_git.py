"""Tests for workspace path boundary enforcement, sensitive file denylist, and Git `--` safety."""

from __future__ import annotations

import os
from pathlib import Path

from fastapi.testclient import TestClient

from agy_bridge.app import create_app
from tests.conftest import make_test_settings, pair_and_get_headers


def test_workspace_list_git_status_and_lazy_diff(tmp_path):
    settings = make_test_settings(tmp_path, git_diff_max_bytes=2048)
    ws_root = settings.workspaces[0].root_path

    # Modify tracked text file, modify binary file, add untracked text + sensitive .env
    (ws_root / "hello.py").write_text("print('hello')\nprint('world')\n", encoding="utf-8")
    (ws_root / "logo.png").write_bytes(b"\x89PNG\r\n\x1a\n\x00\x01\x02\x03")
    (ws_root / "notes.txt").write_text("line1\nline2\n", encoding="utf-8")
    (ws_root / ".env").write_text("SECRET_KEY=supersecret\n", encoding="utf-8")
    (ws_root / "big.txt").write_text("A" * 5000 + "\n", encoding="utf-8")

    app = create_app(settings)
    with TestClient(app) as client:
        headers, _ = pair_and_get_headers(client, app)

        # 1. List workspaces
        r_ws = client.get("/api/v1/workspaces", headers=headers)
        assert r_ws.status_code == 200
        ws_list = r_ws.json()["workspaces"]
        assert len(ws_list) == 1
        assert ws_list[0]["id"] == "ws_demo"
        assert ws_list[0]["is_git_repo"] is True
        assert ws_list[0]["git_branch"] == "main"

        # 2. Git status hides .env and marks binary correctly
        r_st = client.get("/api/v1/workspaces/ws_demo/git/status", headers=headers)
        assert r_st.status_code == 200
        st = r_st.json()
        assert st["branch"] == "main"
        by_path = {f["path"]: f for f in st["files"]}
        assert ".env" not in by_path
        assert by_path["hello.py"]["status"] == "modified"
        assert by_path["hello.py"]["additions"] >= 1
        assert by_path["hello.py"]["is_binary"] is False
        assert by_path["logo.png"]["is_binary"] is True
        assert by_path["notes.txt"]["status"] == "untracked"

        # 3. Lazy diff for tracked modified file
        r_diff = client.get("/api/v1/workspaces/ws_demo/git/diff", params={"path": "hello.py"}, headers=headers)
        assert r_diff.status_code == 200
        diff_data = r_diff.json()
        assert diff_data["is_binary"] is False
        assert diff_data["truncated"] is False
        assert "+print('world')" in diff_data["diff"]

        # 4. Lazy diff for binary file returns empty diff with is_binary=True
        r_bin = client.get("/api/v1/workspaces/ws_demo/git/diff", params={"path": "logo.png"}, headers=headers)
        assert r_bin.status_code == 200
        assert r_bin.json()["is_binary"] is True
        assert r_bin.json()["diff"] == ""

        # 5. Truncation on large diff
        r_big = client.get("/api/v1/workspaces/ws_demo/git/diff", params={"path": "big.txt"}, headers=headers)
        assert r_big.status_code == 200
        big_data = r_big.json()
        assert big_data["truncated"] is True
        assert big_data["max_bytes"] == 2048
        assert big_data["total_bytes"] > 2048
        assert len(big_data["diff"].encode("utf-8")) <= 2048


def test_workspace_path_traversal_sensitive_and_git_flag_injection_blocked(tmp_path):
    settings = make_test_settings(tmp_path)
    ws_root = settings.workspaces[0].root_path
    outside = tmp_path / "outside_secret.txt"
    outside.write_text("TOP SECRET", encoding="utf-8")

    (ws_root / ".env").write_text("API_KEY=123\n", encoding="utf-8")
    (ws_root / ".env.production").write_text("API_KEY=456\n", encoding="utf-8")
    (ws_root / "private.pem").write_text("PRIVATE KEY\n", encoding="utf-8")
    (ws_root / "id_rsa").write_text("SSH KEY\n", encoding="utf-8")

    # Best-effort symlink escape test (Windows may restrict symlinks without Developer Mode)
    symlink_path = ws_root / "escape_link.txt"
    symlink_created = False
    try:
        os.symlink(outside, symlink_path)
        symlink_created = True
    except OSError:
        symlink_created = False

    app = create_app(settings)
    with TestClient(app) as client:
        headers, _ = pair_and_get_headers(client, app)

        forbidden_paths = [
            "../outside_secret.txt",
            str(outside),
            ".env",
            ".env.production",
            ".git/config",
            "private.pem",
            "id_rsa",
            "--output=/tmp/pwned",
            "-p",
        ]
        if symlink_created:
            forbidden_paths.append("escape_link.txt")

        for bad in forbidden_paths:
            r = client.get("/api/v1/workspaces/ws_demo/git/diff", params={"path": bad}, headers=headers)
            assert r.status_code == 403, f"Expected 403 for path={bad!r}, got {r.status_code}: {r.text}"
            assert r.json()["error"]["code"] == "PATH_FORBIDDEN"

        # Unknown workspace -> 404 WORKSPACE_NOT_FOUND
        r_404 = client.get("/api/v1/workspaces/ws_missing/git/status", headers=headers)
        assert r_404.status_code == 404
        assert r_404.json()["error"]["code"] == "WORKSPACE_NOT_FOUND"
