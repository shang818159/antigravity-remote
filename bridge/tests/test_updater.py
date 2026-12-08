"""Unit tests for PC Bridge `agy-bridge update` (`agy_bridge.updater` + CLI)."""

from __future__ import annotations

import subprocess
import sys
from pathlib import Path
from unittest.mock import patch

import pytest

from agy_bridge import __version__
from agy_bridge.main import cli
from agy_bridge.updater import UpdaterError, format_update_report, run_update


def _git(repo: Path, *args: str) -> str:
    proc = subprocess.run(
        ["git", *args],
        cwd=str(repo),
        capture_output=True,
        text=True,
        encoding="utf-8",
        check=True,
    )
    return proc.stdout.strip()


def _create_remote_and_clone(tmp_path: Path) -> tuple[Path, Path, Path]:
    """Create a real bare origin repo, an upstream seed clone, and a local Bridge checkout."""
    origin_bare = tmp_path / "origin.git"
    origin_bare.mkdir()
    _git(origin_bare, "init", "--bare", "-b", "main")

    seed = tmp_path / "seed"
    _git(tmp_path, "clone", str(origin_bare), str(seed))
    _git(seed, "config", "user.email", "dev@example.com")
    _git(seed, "config", "user.name", "Dev User")

    bridge_dir = seed / "bridge"
    bridge_dir.mkdir()
    (bridge_dir / "pyproject.toml").write_text(
        '[project]\nname = "agy-bridge"\nversion = "0.1.0"\n',
        encoding="utf-8",
    )
    (seed / "README.md").write_text("# Antigravity Remote\n", encoding="utf-8")
    _git(seed, "add", ".")
    _git(seed, "commit", "-m", "feat: initial v0.1.0")
    _git(seed, "tag", "-a", "v0.1.0", "-m", "Release v0.1.0")
    _git(seed, "push", "-u", "origin", "main", "--tags")

    local_checkout = tmp_path / "local_checkout"
    _git(tmp_path, "clone", str(origin_bare), str(local_checkout))
    _git(local_checkout, "config", "user.email", "local@example.com")
    _git(local_checkout, "config", "user.name", "Local User")

    return origin_bare, seed, local_checkout


def _push_remote_release(seed: Path, *, filename: str, content: str, message: str, tag: str | None = None) -> str:
    target = seed / filename
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(content, encoding="utf-8")
    _git(seed, "add", filename)
    _git(seed, "commit", "-m", message)
    if tag:
        _git(seed, "tag", "-a", tag, "-m", f"Release {tag}")
        _git(seed, "push", "origin", "main", "--tags")
    else:
        _git(seed, "push", "origin", "main")
    return _git(seed, "rev-parse", "--short", "HEAD")


def test_update_check_reports_commits_behind_and_latest_tag_without_modifying_files(tmp_path: Path):
    _, seed, local_checkout = _create_remote_and_clone(tmp_path)
    initial_head = _git(local_checkout, "rev-parse", "--short", "HEAD")

    _push_remote_release(
        seed,
        filename="bridge/CHANGELOG.md",
        content="v0.1.1\n",
        message="chore: changelog 0.1.1",
    )
    _push_remote_release(
        seed,
        filename="bridge/CHANGELOG.md",
        content="v0.2.0\n",
        message="feat: release 0.2.0",
        tag="v0.2.0",
    )

    real_run = subprocess.run
    pip_calls: list[list[str]] = []

    def spy_run(argv, *args, **kwargs):
        assert kwargs.get("shell", False) is False
        if len(argv) >= 3 and argv[1] == "-m" and argv[2] == "pip":
            pip_calls.append(list(argv))
        return real_run(argv, *args, **kwargs)

    with patch("agy_bridge.updater.subprocess.run", side_effect=spy_run):
        report = run_update(check_only=True, start_dir=local_checkout / "bridge")

    assert report.check_only is True
    assert report.repo_root == local_checkout.resolve()
    assert report.bridge_dir == (local_checkout / "bridge").resolve()
    assert report.current_version == __version__
    assert report.previous_commit == initial_head
    assert report.current_commit == initial_head
    assert report.commits_behind == 2
    assert report.latest_tag == "v0.2.0"
    assert report.updated is False
    assert report.installed is False
    assert pip_calls == []
    # Working tree untouched
    assert _git(local_checkout, "rev-parse", "--short", "HEAD") == initial_head
    assert not (local_checkout / "bridge" / "CHANGELOG.md").exists()

    text = format_update_report(report)
    assert f"v{__version__}" in text
    assert "2 commit(s)" in text
    assert "v0.2.0" in text
    assert "Update available!" in text


def test_update_clean_ff_only_pull_and_pip_sync_ignores_untracked_config(tmp_path: Path):
    _, seed, local_checkout = _create_remote_and_clone(tmp_path)
    initial_head = _git(local_checkout, "rev-parse", "--short", "HEAD")
    new_remote_head = _push_remote_release(
        seed,
        filename="bridge/CHANGELOG.md",
        content="v0.2.0\n",
        message="feat: release 0.2.0",
        tag="v0.2.0",
    )

    # Local untracked config.yaml & .env MUST NOT block updates
    (local_checkout / "bridge" / "config.yaml").write_text("host_name: local\n", encoding="utf-8")
    (local_checkout / "bridge" / ".env").write_text("GEMINI_API_KEY=dummy\n", encoding="utf-8")

    real_run = subprocess.run
    pip_calls: list[tuple[list[str], str | None]] = []

    def intercepted_run(argv, *args, **kwargs):
        assert kwargs.get("shell", False) is False
        if len(argv) >= 3 and argv[1] == "-m" and argv[2] == "pip":
            pip_calls.append((list(argv), kwargs.get("cwd")))
            return subprocess.CompletedProcess(argv, 0, stdout="Successfully installed agy-bridge\n", stderr="")
        return real_run(argv, *args, **kwargs)

    with patch("agy_bridge.updater.subprocess.run", side_effect=intercepted_run):
        report = run_update(check_only=False, skip_install=False, start_dir=local_checkout / "bridge")

    assert report.updated is True
    assert report.previous_commit == initial_head
    assert report.current_commit == new_remote_head
    assert report.latest_tag == "v0.2.0"
    assert report.installed is True
    assert report.restart_required is True
    assert (local_checkout / "bridge" / "CHANGELOG.md").read_text(encoding="utf-8") == "v0.2.0\n"
    assert (local_checkout / "bridge" / "config.yaml").exists()

    assert len(pip_calls) == 1
    expected_bridge_dir = str((local_checkout / "bridge").resolve())
    assert pip_calls[0][0] == [
        sys.executable,
        "-m",
        "pip",
        "install",
        "--no-build-isolation",
        "-e",
        expected_bridge_dir,
    ]
    assert pip_calls[0][1] == expected_bridge_dir

    rendered = format_update_report(report)
    assert f"{initial_head} -> {new_remote_head}" in rendered
    assert "agy-bridge serve" in rendered


def test_update_skip_install_pulls_without_invoking_pip(tmp_path: Path):
    _, seed, local_checkout = _create_remote_and_clone(tmp_path)
    new_remote_head = _push_remote_release(
        seed,
        filename="README.md",
        content="# Updated README\n",
        message="docs: update readme",
    )

    real_run = subprocess.run
    pip_called = False

    def spy_run(argv, *args, **kwargs):
        nonlocal pip_called
        if len(argv) >= 3 and argv[1] == "-m" and argv[2] == "pip":
            pip_called = True
        return real_run(argv, *args, **kwargs)

    with patch("agy_bridge.updater.subprocess.run", side_effect=spy_run):
        report = run_update(check_only=False, skip_install=True, start_dir=local_checkout)

    assert report.updated is True
    assert report.current_commit == new_remote_head
    assert report.installed is False
    assert pip_called is False
    assert "Skipped (--skip-install)" in format_update_report(report)


def test_update_refuses_dirty_tracked_working_tree(tmp_path: Path):
    _, seed, local_checkout = _create_remote_and_clone(tmp_path)
    initial_head = _git(local_checkout, "rev-parse", "--short", "HEAD")
    _push_remote_release(
        seed,
        filename="README.md",
        content="# Upstream change\n",
        message="docs: upstream",
    )

    # Modify a tracked file locally
    (local_checkout / "bridge" / "pyproject.toml").write_text(
        '[project]\nname = "agy-bridge"\nversion = "0.1.0-dirty"\n',
        encoding="utf-8",
    )

    with pytest.raises(UpdaterError) as exc_info:
        run_update(check_only=False, start_dir=local_checkout)

    msg = str(exc_info.value)
    assert "uncommitted" in msg.lower()
    assert "pyproject.toml" in msg
    # HEAD must NOT have moved
    assert _git(local_checkout, "rev-parse", "--short", "HEAD") == initial_head


def test_update_fails_cleanly_in_non_git_directory(tmp_path: Path):
    non_git_dir = tmp_path / "plain_folder"
    non_git_dir.mkdir()

    with pytest.raises(UpdaterError) as exc_info:
        run_update(check_only=True, start_dir=non_git_dir)

    assert "not inside a git repository" in str(exc_info.value).lower()


def test_update_fails_cleanly_when_branch_diverged_from_remote(tmp_path: Path):
    _, seed, local_checkout = _create_remote_and_clone(tmp_path)
    _push_remote_release(
        seed,
        filename="README.md",
        content="# Remote commit\n",
        message="docs: remote commit",
    )

    # Create a diverging local commit
    (local_checkout / "LOCAL_ONLY.txt").write_text("local work\n", encoding="utf-8")
    _git(local_checkout, "add", "LOCAL_ONLY.txt")
    _git(local_checkout, "commit", "-m", "local diverged commit")

    with pytest.raises(UpdaterError) as exc_info:
        run_update(check_only=False, skip_install=True, start_dir=local_checkout)

    assert "fast-forward" in str(exc_info.value).lower()


def test_cli_update_subcommand_check_and_error_codes(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
):
    _, seed, local_checkout = _create_remote_and_clone(tmp_path)
    _push_remote_release(
        seed,
        filename="README.md",
        content="# CLI Check\n",
        message="docs: cli check",
        tag="v0.1.1",
    )

    monkeypatch.chdir(local_checkout)
    rc = cli(["update", "--check"])
    captured = capsys.readouterr()
    assert rc == 0
    assert "1 commit(s)" in captured.out
    assert "v0.1.1" in captured.out

    # Dirty working tree through CLI returns exit code 1 and writes to stderr
    (local_checkout / "README.md").write_text("# local edit\n", encoding="utf-8")
    rc_dirty = cli(["update"])
    captured_dirty = capsys.readouterr()
    assert rc_dirty == 1
    assert "Update error:" in captured_dirty.err
    assert "README.md" in captured_dirty.err
