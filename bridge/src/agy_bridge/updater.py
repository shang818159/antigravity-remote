"""Git-based self-updater for the Antigravity Remote PC Bridge (`agy-bridge update`)."""

from __future__ import annotations

import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

from agy_bridge import __version__


class UpdaterError(RuntimeError):
    """Raised when `agy-bridge update` cannot safely check or apply an update."""


@dataclass(slots=True)
class UpdateReport:
    repo_root: Path
    bridge_dir: Path
    current_version: str
    branch: str
    previous_commit: str
    current_commit: str
    remote_ref: str
    commits_behind: int
    latest_tag: str | None
    check_only: bool
    updated: bool
    installed: bool
    restart_required: bool


def _run_cmd(argv: list[str], *, cwd: Path) -> subprocess.CompletedProcess[str]:
    """Execute a subprocess command strictly without shell=True."""
    try:
        return subprocess.run(
            argv,
            cwd=str(cwd),
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            check=False,
        )
    except FileNotFoundError as exc:
        raise UpdaterError(f"Required executable not found: {argv[0]}") from exc
    except OSError as exc:
        raise UpdaterError(f"Failed to execute {' '.join(argv)}: {exc}") from exc


def _git_toplevel(candidate_dir: Path) -> Path | None:
    if not candidate_dir.exists():
        return None
    proc = _run_cmd(["git", "rev-parse", "--show-toplevel"], cwd=candidate_dir)
    if proc.returncode != 0:
        return None
    out = proc.stdout.strip()
    if not out:
        return None
    return Path(out).resolve()


def discover_repo_root(start_dir: Path | None = None) -> Path:
    """Locate the enclosing Git repository root cleanly via `git rev-parse --show-toplevel`."""
    if start_dir is not None:
        root = _git_toplevel(start_dir)
        if root is None:
            raise UpdaterError(
                f"Not inside a Git repository: {start_dir}. "
                "Clone https://github.com/shang818159/antigravity-remote to use `agy-bridge update`."
            )
        return root

    candidates: list[Path] = [Path.cwd()]
    # Fallback to the installed package's bridge directory when invoked from outside the repo
    pkg_bridge_dir = Path(__file__).resolve().parents[2]
    if pkg_bridge_dir not in candidates:
        candidates.append(pkg_bridge_dir)

    for candidate in candidates:
        root = _git_toplevel(candidate)
        if root is not None:
            return root

    raise UpdaterError(
        "Current directory is not inside a Git repository. "
        "Run `agy-bridge update` inside your antigravity-remote checkout."
    )


def resolve_bridge_dir(repo_root: Path) -> Path:
    """Resolve the `bridge/` package directory inside the repository root."""
    candidate = repo_root / "bridge"
    if (candidate / "pyproject.toml").is_file():
        return candidate
    if (repo_root / "pyproject.toml").is_file():
        return repo_root
    return candidate


def _has_git_ref(repo_root: Path, ref: str) -> bool:
    proc = _run_cmd(["git", "rev-parse", "--verify", "--quiet", ref], cwd=repo_root)
    return proc.returncode == 0


def _has_upstream_branch(repo_root: Path) -> bool:
    proc = _run_cmd(
        ["git", "rev-parse", "--abbrev-ref", "--symbolic-full-name", "@{u}"],
        cwd=repo_root,
    )
    return proc.returncode == 0 and bool(proc.stdout.strip())


def _latest_version_tag(repo_root: Path) -> str | None:
    proc = _run_cmd(["git", "tag", "--list", "v*", "--sort=-v:refname"], cwd=repo_root)
    if proc.returncode != 0:
        return None
    for line in proc.stdout.splitlines():
        tag = line.strip()
        if tag:
            return tag
    return None


def _count_commits_behind(repo_root: Path, remote_ref: str) -> int:
    proc = _run_cmd(["git", "rev-list", "--count", f"HEAD..{remote_ref}"], cwd=repo_root)
    if proc.returncode != 0:
        detail = proc.stderr.strip() or proc.stdout.strip()
        raise UpdaterError(f"Unable to compare HEAD against {remote_ref}: {detail}")
    try:
        return int(proc.stdout.strip())
    except ValueError as exc:
        raise UpdaterError(f"Unexpected `git rev-list` output: {proc.stdout!r}") from exc


def _dirty_tracked_files(repo_root: Path) -> list[str]:
    proc = _run_cmd(["git", "status", "--porcelain", "--untracked-files=no"], cwd=repo_root)
    if proc.returncode != 0:
        detail = proc.stderr.strip() or proc.stdout.strip()
        raise UpdaterError(f"Failed to inspect working tree status: {detail}")
    return [line.rstrip() for line in proc.stdout.splitlines() if line.strip()]


def run_update(
    *,
    check_only: bool = False,
    skip_install: bool = False,
    start_dir: Path | None = None,
) -> UpdateReport:
    """Check for or apply a fast-forward Git update and sync Bridge Python dependencies."""
    repo_root = discover_repo_root(start_dir)
    bridge_dir = resolve_bridge_dir(repo_root)

    fetch_proc = _run_cmd(["git", "fetch", "origin", "--tags"], cwd=repo_root)
    if fetch_proc.returncode != 0:
        detail = fetch_proc.stderr.strip() or fetch_proc.stdout.strip()
        raise UpdaterError(f"`git fetch origin --tags` failed: {detail}")

    branch_proc = _run_cmd(["git", "rev-parse", "--abbrev-ref", "HEAD"], cwd=repo_root)
    branch = branch_proc.stdout.strip() if branch_proc.returncode == 0 else "unknown"

    head_proc = _run_cmd(["git", "rev-parse", "--short", "HEAD"], cwd=repo_root)
    if head_proc.returncode != 0:
        detail = head_proc.stderr.strip() or head_proc.stdout.strip()
        raise UpdaterError(f"Failed to read current commit: {detail}")
    previous_commit = head_proc.stdout.strip()

    remote_ref = "origin/main"
    if not _has_git_ref(repo_root, remote_ref) and _has_upstream_branch(repo_root):
        remote_ref = "@{u}"
    if not _has_git_ref(repo_root, remote_ref):
        raise UpdaterError(
            "Remote tracking branch `origin/main` was not found after fetching. "
            "Check your Git remote configuration (`git remote -v`)."
        )

    commits_behind = _count_commits_behind(repo_root, remote_ref)
    latest_tag = _latest_version_tag(repo_root)

    if check_only:
        return UpdateReport(
            repo_root=repo_root,
            bridge_dir=bridge_dir,
            current_version=__version__,
            branch=branch,
            previous_commit=previous_commit,
            current_commit=previous_commit,
            remote_ref=remote_ref,
            commits_behind=commits_behind,
            latest_tag=latest_tag,
            check_only=True,
            updated=False,
            installed=False,
            restart_required=False,
        )

    dirty_files = _dirty_tracked_files(repo_root)
    if dirty_files:
        preview = "\n".join(f"  {line}" for line in dirty_files[:15])
        if len(dirty_files) > 15:
            preview += f"\n  ... and {len(dirty_files) - 15} more"
        raise UpdaterError(
            "Refusing to update: tracked files have uncommitted local modifications:\n"
            f"{preview}\n"
            "Commit, stash (`git stash`), or discard your tracked changes and run `agy-bridge update` again."
        )

    pull_argv = ["git", "pull", "--ff-only"]
    if not _has_upstream_branch(repo_root):
        pull_argv.extend(["origin", "main"])
    pull_proc = _run_cmd(pull_argv, cwd=repo_root)
    if pull_proc.returncode != 0:
        detail = pull_proc.stderr.strip() or pull_proc.stdout.strip()
        raise UpdaterError(
            f"`{' '.join(pull_argv)}` failed (cannot fast-forward cleanly):\n{detail}"
        )

    new_head_proc = _run_cmd(["git", "rev-parse", "--short", "HEAD"], cwd=repo_root)
    current_commit = (
        new_head_proc.stdout.strip() if new_head_proc.returncode == 0 else previous_commit
    )

    installed = False
    if not skip_install:
        if not (bridge_dir / "pyproject.toml").is_file():
            raise UpdaterError(
                f"Bridge package directory missing pyproject.toml: {bridge_dir}"
            )
        pip_argv = [
            sys.executable,
            "-m",
            "pip",
            "install",
            "--no-build-isolation",
            "-e",
            str(bridge_dir),
        ]
        pip_proc = _run_cmd(pip_argv, cwd=bridge_dir)
        if pip_proc.returncode != 0:
            detail = pip_proc.stderr.strip() or pip_proc.stdout.strip()
            raise UpdaterError(f"Dependency sync via pip failed:\n{detail}")
        installed = True

    updated = current_commit != previous_commit
    return UpdateReport(
        repo_root=repo_root,
        bridge_dir=bridge_dir,
        current_version=__version__,
        branch=branch,
        previous_commit=previous_commit,
        current_commit=current_commit,
        remote_ref=remote_ref,
        commits_behind=commits_behind,
        latest_tag=latest_tag,
        check_only=False,
        updated=updated,
        installed=installed,
        restart_required=True,
    )


def format_update_report(report: UpdateReport) -> str:
    """Format an `UpdateReport` for clear CLI presentation."""
    tag_text = report.latest_tag or "none"
    lines = [
        "=== Antigravity Remote Bridge Update ===",
        f"Repository:      {report.repo_root}",
        f"Current Version: v{report.current_version}",
        f"Branch:          {report.branch}",
        f"Latest Tag:      {tag_text}",
    ]

    if report.check_only:
        lines.append(f"Current Commit:  {report.current_commit}")
        lines.append(f"Behind {report.remote_ref}: {report.commits_behind} commit(s)")
        if report.commits_behind > 0:
            lines.append("Status:          Update available! Run `agy-bridge update` to install.")
        else:
            lines.append("Status:          Up to date with remote.")
        return "\n".join(lines)

    if report.updated:
        lines.append(f"Commit Updated:  {report.previous_commit} -> {report.current_commit}")
    else:
        lines.append(f"Current Commit:  {report.current_commit} (already at latest commit)")

    if report.installed:
        lines.append(f"Dependencies:    Synced editable install ({report.bridge_dir})")
    else:
        lines.append("Dependencies:    Skipped (--skip-install)")

    lines.append("")
    lines.append("Reminder: Please restart `agy-bridge serve` so the running Bridge loads the updated code.")
    return "\n".join(lines)
