"""Workspace whitelist registry with strict Path.resolve(strict=True) + is_relative_to boundary checks."""

from __future__ import annotations

import fnmatch
from dataclasses import dataclass
from pathlib import Path

from agy_bridge.config import WorkspaceConfig
from agy_bridge.schemas.common import BridgeError, ErrorCode


SENSITIVE_EXACT_NAMES: frozenset[str] = frozenset(
    {
        ".env",
        "id_rsa",
        "id_ed25519",
        "id_ecdsa",
        "id_dsa",
        ".npmrc",
        ".pypirc",
        ".netrc",
        "credentials.json",
        "secrets.yaml",
        "secrets.yml",
        ".htpasswd",
    }
)

SENSITIVE_GLOB_PATTERNS: tuple[str, ...] = (
    ".env.*",
    "*.pem",
    "*.key",
    "*.p12",
    "*.pfx",
    "*.jks",
    "*.keystore",
    "id_rsa.*",
    "id_ed25519.*",
    "id_ecdsa.*",
    "service-account*.json",
    "*.secret",
)

SENSITIVE_REL_SUFFIXES: tuple[tuple[str, ...], ...] = (
    (".git", "config"),
    (".git", "credentials"),
    (".aws", "credentials"),
    (".ssh", "config"),
)


def is_sensitive_path(path: Path) -> bool:
    """Return True if path refers to a sensitive credential or secret file."""
    parts = [p.lower() for p in path.parts]
    if not parts:
        return False

    name = parts[-1]
    if name in SENSITIVE_EXACT_NAMES:
        return True
    for pattern in SENSITIVE_GLOB_PATTERNS:
        if fnmatch.fnmatch(name, pattern):
            return True

    # Check multi-segment sensitive paths anywhere in the path (e.g. .git/config)
    for seq in SENSITIVE_REL_SUFFIXES:
        seq_len = len(seq)
        for i in range(len(parts) - seq_len + 1):
            if tuple(parts[i : i + seq_len]) == seq:
                return True

    return False


@dataclass(slots=True)
class WorkspaceEntry:
    id: str
    name: str
    root_path: Path


def resolve_path_within_root(
    root_path: Path,
    raw_path: str | Path,
    *,
    allow_nonexistent: bool = False,
) -> Path:
    """Validate that `raw_path` stays inside `root_path` and is not sensitive.

    Enforces `Path.resolve(strict=True)` + `is_relative_to(root.resolve(strict=True))`
    per protocol v1.1 Section 7.2, catching symlink escapes and sensitive files.
    """
    raw_str = str(raw_path)
    if "\x00" in raw_str:
        raise BridgeError(403, ErrorCode.PATH_FORBIDDEN, "Null byte in path is forbidden")

    try:
        root = Path(root_path).resolve(strict=True)
    except OSError as exc:
        raise BridgeError(
            404,
            ErrorCode.WORKSPACE_NOT_FOUND,
            f"Workspace root does not exist: {root_path}",
        ) from exc

    candidate_input = Path(raw_str)
    candidate = candidate_input if candidate_input.is_absolute() else (root / candidate_input)

    # Check lexical candidate for sensitive filenames before resolving symlinks too
    if is_sensitive_path(candidate):
        raise BridgeError(
            403,
            ErrorCode.PATH_FORBIDDEN,
            f"Access to sensitive file is forbidden: {raw_str}",
        )

    if candidate.exists() or candidate.is_symlink():
        try:
            target = candidate.resolve(strict=True)
        except OSError as exc:
            # Broken symlink or inaccessible path
            raise BridgeError(
                403,
                ErrorCode.PATH_FORBIDDEN,
                f"Path cannot be resolved safely: {raw_str}",
            ) from exc
    elif allow_nonexistent:
        # New or deleted file: verify nearest existing ancestor via resolve(strict=True)
        ancestor = candidate.parent
        while not ancestor.exists() and ancestor != ancestor.parent:
            ancestor = ancestor.parent
        try:
            resolved_ancestor = ancestor.resolve(strict=True)
        except OSError as exc:
            raise BridgeError(
                403,
                ErrorCode.PATH_FORBIDDEN,
                f"Parent directory cannot be resolved safely: {raw_str}",
            ) from exc
        if not resolved_ancestor.is_relative_to(root):
            raise BridgeError(
                403,
                ErrorCode.PATH_FORBIDDEN,
                f"Path escapes workspace root: {raw_str}",
            )
        target = candidate.resolve(strict=False)
    else:
        try:
            target = candidate.resolve(strict=True)
        except OSError as exc:
            raise BridgeError(
                403,
                ErrorCode.PATH_FORBIDDEN,
                f"Path does not exist or escapes workspace root: {raw_str}",
            ) from exc

    if not target.is_relative_to(root):
        raise BridgeError(
            403,
            ErrorCode.PATH_FORBIDDEN,
            f"Path escapes workspace root: {raw_str}",
        )

    if is_sensitive_path(target):
        raise BridgeError(
            403,
            ErrorCode.PATH_FORBIDDEN,
            f"Access to sensitive file is forbidden: {raw_str}",
        )

    return target


class WorkspaceRegistry:
    """In-memory whitelist of configured workspaces."""

    def __init__(self, workspaces: list[WorkspaceConfig]) -> None:
        self._workspaces: dict[str, WorkspaceEntry] = {}
        for ws in workspaces:
            self._workspaces[ws.id] = WorkspaceEntry(
                id=ws.id,
                name=ws.name,
                root_path=Path(ws.root_path),
            )

    def list_workspaces(self) -> list[WorkspaceEntry]:
        return list(self._workspaces.values())

    def get(self, workspace_id: str) -> WorkspaceEntry:
        entry = self._workspaces.get(workspace_id)
        if entry is None:
            raise BridgeError(
                404,
                ErrorCode.WORKSPACE_NOT_FOUND,
                f"Workspace not found: {workspace_id}",
                {"workspace_id": workspace_id},
            )
        return entry

    def resolve_path(
        self,
        workspace_id: str,
        raw_path: str | Path,
        *,
        allow_nonexistent: bool = False,
    ) -> tuple[WorkspaceEntry, Path, str]:
        """Resolve and validate path, returning `(workspace, abs_target, rel_posix_path)`."""
        ws = self.get(workspace_id)
        root = ws.root_path.resolve(strict=True)
        target = resolve_path_within_root(root, raw_path, allow_nonexistent=allow_nonexistent)
        rel_posix = target.relative_to(root).as_posix()
        return ws, target, rel_posix
