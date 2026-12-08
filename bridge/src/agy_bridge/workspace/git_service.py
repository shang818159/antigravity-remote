"""Read-only Git status and lazy per-file diff service (no shell=True, always uses `--`)."""

from __future__ import annotations

import asyncio
from pathlib import Path

from agy_bridge.schemas.common import BridgeError, ErrorCode, truncate_utf8
from agy_bridge.schemas.rest import GitDiffResponse, GitFileStatus, GitStatusResponse
from agy_bridge.workspace.registry import WorkspaceEntry, WorkspaceRegistry, is_sensitive_path


async def _run_git(root: Path, args: list[str], *, timeout: float = 15.0) -> tuple[int, bytes, bytes]:
    """Execute git safely via create_subprocess_exec (NEVER shell=True)."""
    proc = await asyncio.create_subprocess_exec(
        "git",
        "-C",
        str(root),
        *args,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    try:
        stdout, stderr = await asyncio.wait_for(proc.communicate(), timeout=timeout)
    except asyncio.TimeoutError:
        proc.kill()
        await proc.wait()
        raise BridgeError(500, ErrorCode.AGENT_RUNTIME_ERROR, "Git command timed out")
    return proc.returncode or 0, stdout, stderr


def _looks_binary(path: Path) -> bool:
    try:
        with path.open("rb") as fh:
            chunk = fh.read(8192)
        return b"\x00" in chunk
    except OSError:
        return False


def _parse_numstat_z(raw: bytes) -> dict[str, tuple[int, int, bool]]:
    """Parse `git diff --numstat -z` output into {rel_path: (additions, deletions, is_binary)}."""
    stats: dict[str, tuple[int, int, bool]] = {}
    if not raw:
        return stats
    tokens = raw.split(b"\x00")
    i = 0
    while i < len(tokens):
        entry = tokens[i]
        if not entry:
            i += 1
            continue
        parts = entry.split(b"\t")
        if len(parts) == 3:
            add_b, del_b, path_b = parts
            if path_b == b"":
                # Rename entry: "<add>\t<del>\t\0<old>\0<new>\0"
                if i + 2 < len(tokens):
                    path_str = tokens[i + 2].decode("utf-8", errors="replace")
                    i += 3
                else:
                    i += 1
                    continue
            else:
                path_str = path_b.decode("utf-8", errors="replace")
                i += 1
            if add_b == b"-" or del_b == b"-":
                stats[path_str] = (0, 0, True)
            else:
                try:
                    stats[path_str] = (int(add_b), int(del_b), False)
                except ValueError:
                    stats[path_str] = (0, 0, False)
        else:
            i += 1
    return stats


def _xy_to_status(xy: str) -> str:
    if "U" in xy or xy in {"AA", "DD"}:
        return "conflicted"
    if "R" in xy:
        return "renamed"
    if "C" in xy:
        return "copied"
    if "A" in xy:
        return "added"
    if "D" in xy:
        return "deleted"
    return "modified"


class GitService:
    """Provides read-only Git summaries and per-file unified diffs with strict safety checks."""

    def __init__(self, registry: WorkspaceRegistry, *, default_max_bytes: int = 131_072) -> None:
        self._registry = registry
        self._default_max_bytes = min(default_max_bytes, 262_144)

    async def is_git_repo(self, ws: WorkspaceEntry) -> bool:
        if not ws.root_path.exists():
            return False
        rc, out, _ = await _run_git(ws.root_path.resolve(strict=True), ["rev-parse", "--is-inside-work-tree"])
        return rc == 0 and out.strip() == b"true"

    async def get_status(self, workspace_id: str) -> GitStatusResponse:
        ws = self._registry.get(workspace_id)
        root = ws.root_path.resolve(strict=True)

        if not await self.is_git_repo(ws):
            return GitStatusResponse(
                workspace_id=workspace_id,
                branch="",
                ahead=0,
                behind=0,
                files=[],
            )

        rc, out, _ = await _run_git(root, ["status", "--porcelain=v2", "--branch", "-z"])
        if rc != 0:
            return GitStatusResponse(workspace_id=workspace_id, branch="", ahead=0, behind=0, files=[])

        branch = ""
        ahead = 0
        behind = 0
        file_entries: list[tuple[str, str]] = []  # (path, status)

        records = out.split(b"\x00")
        idx = 0
        while idx < len(records):
            rec = records[idx]
            idx += 1
            if not rec:
                continue
            line = rec.decode("utf-8", errors="replace")
            if line.startswith("# branch.head "):
                branch = line.removeprefix("# branch.head ").strip()
            elif line.startswith("# branch.ab "):
                ab = line.removeprefix("# branch.ab ").strip().split()
                for part in ab:
                    if part.startswith("+"):
                        try:
                            ahead = int(part[1:])
                        except ValueError:
                            pass
                    elif part.startswith("-"):
                        try:
                            behind = int(part[1:])
                        except ValueError:
                            pass
            elif line.startswith("1 "):
                # 1 <XY> <sub> <mH> <mI> <mW> <hH> <hI> <path>
                parts = line.split(" ", 8)
                if len(parts) == 9:
                    file_entries.append((parts[8], _xy_to_status(parts[1])))
            elif line.startswith("2 "):
                # 2 <XY> <sub> <mH> <mI> <mW> <hH> <hI> <X><score> <path>\0<origPath>
                parts = line.split(" ", 9)
                if len(parts) == 10:
                    file_entries.append((parts[9], _xy_to_status(parts[1])))
                # Consume origPath record
                idx += 1
            elif line.startswith("u "):
                parts = line.split(" ", 10)
                if len(parts) == 11:
                    file_entries.append((parts[10], "conflicted"))
            elif line.startswith("? "):
                rel = line[2:]
                file_entries.append((rel, "untracked"))

        # Collect numstat for unstaged + staged changes
        _, unstaged_raw, _ = await _run_git(root, ["diff", "--numstat", "-z"])
        _, staged_raw, _ = await _run_git(root, ["diff", "--cached", "--numstat", "-z"])
        unstaged_stats = _parse_numstat_z(unstaged_raw)
        staged_stats = _parse_numstat_z(staged_raw)

        files: list[GitFileStatus] = []
        for rel_path, status in file_entries:
            # Never expose sensitive files in status/diff listings
            if is_sensitive_path(Path(rel_path)):
                continue

            if status == "untracked":
                abs_file = root / rel_path
                is_bin = _looks_binary(abs_file)
                additions = 0
                if not is_bin:
                    try:
                        additions = sum(1 for _ in abs_file.open("rb"))
                    except OSError:
                        additions = 0
                files.append(
                    GitFileStatus(
                        path=rel_path,
                        status="untracked",
                        additions=additions,
                        deletions=0,
                        is_binary=is_bin,
                    )
                )
            else:
                u_add, u_del, u_bin = unstaged_stats.get(rel_path, (0, 0, False))
                s_add, s_del, s_bin = staged_stats.get(rel_path, (0, 0, False))
                is_bin = u_bin or s_bin
                files.append(
                    GitFileStatus(
                        path=rel_path,
                        status=status,
                        additions=0 if is_bin else (u_add + s_add),
                        deletions=0 if is_bin else (u_del + s_del),
                        is_binary=is_bin,
                    )
                )

        return GitStatusResponse(
            workspace_id=workspace_id,
            branch=branch,
            ahead=ahead,
            behind=behind,
            files=files,
        )

    async def get_diff(
        self,
        workspace_id: str,
        rel_path: str,
        *,
        max_bytes: int | None = None,
    ) -> GitDiffResponse:
        if not rel_path or rel_path.startswith("-") or "\x00" in rel_path:
            raise BridgeError(
                403,
                ErrorCode.PATH_FORBIDDEN,
                f"Invalid or forbidden diff path: {rel_path}",
            )

        ws, target, normalized_rel = self._registry.resolve_path(
            workspace_id,
            rel_path,
            allow_nonexistent=True,
        )
        root = ws.root_path.resolve(strict=True)
        effective_max = min(max_bytes or self._default_max_bytes, 262_144)

        if not normalized_rel or normalized_rel == ".":
            raise BridgeError(403, ErrorCode.PATH_FORBIDDEN, "Must specify a file path for git diff")

        if not await self.is_git_repo(ws):
            return GitDiffResponse(
                workspace_id=workspace_id,
                path=normalized_rel,
                is_binary=False,
                truncated=False,
                max_bytes=effective_max,
                total_bytes=0,
                diff="",
            )

        # Check if file is tracked or untracked
        rc_ls, ls_out, _ = await _run_git(root, ["ls-files", "--", normalized_rel])
        is_tracked = rc_ls == 0 and bool(ls_out.strip())

        if not is_tracked:
            if not target.exists() or target.is_dir():
                return GitDiffResponse(
                    workspace_id=workspace_id,
                    path=normalized_rel,
                    is_binary=False,
                    truncated=False,
                    max_bytes=effective_max,
                    total_bytes=0,
                    diff="",
                )
            if _looks_binary(target):
                return GitDiffResponse(
                    workspace_id=workspace_id,
                    path=normalized_rel,
                    is_binary=True,
                    truncated=False,
                    max_bytes=effective_max,
                    total_bytes=0,
                    diff="",
                )
            # Generate unified diff for untracked file safely with `--`
            # git diff --no-index returns exit code 1 when differences exist
            _, diff_raw, _ = await _run_git(
                root,
                ["diff", "--no-index", "--", "/dev/null", normalized_rel],
            )
            diff_text = diff_raw.decode("utf-8", errors="replace")
            preview, truncated, total_bytes = truncate_utf8(diff_text, effective_max)
            return GitDiffResponse(
                workspace_id=workspace_id,
                path=normalized_rel,
                is_binary=False,
                truncated=truncated,
                max_bytes=effective_max,
                total_bytes=total_bytes,
                diff=preview,
            )

        # Tracked file: check if HEAD exists
        rc_head, _, _ = await _run_git(root, ["rev-parse", "--verify", "HEAD"])
        has_head = rc_head == 0

        # Check binary status via --numstat -- <path>
        numstat_cmd = (
            ["diff", "HEAD", "--numstat", "-z", "--", normalized_rel]
            if has_head
            else ["diff", "--cached", "--numstat", "-z", "--", normalized_rel]
        )
        _, num_raw, _ = await _run_git(root, numstat_cmd)
        stats = _parse_numstat_z(num_raw)
        is_binary = any(v[2] for v in stats.values()) or (target.exists() and target.is_file() and _looks_binary(target))
        if is_binary:
            return GitDiffResponse(
                workspace_id=workspace_id,
                path=normalized_rel,
                is_binary=True,
                truncated=False,
                max_bytes=effective_max,
                total_bytes=0,
                diff="",
            )

        diff_cmd = (
            ["diff", "HEAD", "--", normalized_rel]
            if has_head
            else ["diff", "--", normalized_rel]
        )
        _, diff_raw, _ = await _run_git(root, diff_cmd)
        if not diff_raw and not has_head:
            _, diff_raw, _ = await _run_git(root, ["diff", "--cached", "--", normalized_rel])

        diff_text = diff_raw.decode("utf-8", errors="replace")
        preview, truncated, total_bytes = truncate_utf8(diff_text, effective_max)
        return GitDiffResponse(
            workspace_id=workspace_id,
            path=normalized_rel,
            is_binary=False,
            truncated=truncated,
            max_bytes=effective_max,
            total_bytes=total_bytes,
            diff=preview,
        )
