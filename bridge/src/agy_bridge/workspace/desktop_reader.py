"""Read-only parser for Desktop Antigravity 2.0 conversation DBs and annotations.

Reads `~/.gemini/antigravity/conversations/*.db` (SQLite `?mode=ro`) and
`~/.gemini/antigravity/annotations/*.pbtxt` using a zero-dependency minimal
wire-format protobuf decoder. Never mutates or writes to desktop files.
"""

from __future__ import annotations

import json
import logging
import os
import re
import sqlite3
import struct
import urllib.parse
from collections import Counter
from dataclasses import dataclass, field
from datetime import date, datetime, timezone
from pathlib import Path
from typing import Any, Iterator

from agy_bridge.agent.agy_acp_adapter import normalize_acp_path
from agy_bridge.agent.base import (
    ExternalHistoryItem,
    ExternalTextBlock,
    ExternalThoughtBlock,
    ExternalToolCall,
    ExternalUserMessage,
)
from agy_bridge.schemas.common import normalize_utc_iso

logger = logging.getLogger(__name__)

_PBTXT_TITLE_RE = re.compile(r'title\s*:\s*"((?:[^"\\]|\\.)*)"')
_PBTXT_ARCHIVED_RE = re.compile(r"\barchived\s*:\s*(true|false)\b", re.IGNORECASE)
_PBTXT_LAST_VIEW_RE = re.compile(
    r"last_user_view_time\s*:\s*\{[^}]*seconds\s*:\s*(\d+)", re.DOTALL
)

# Valid step_types in Antigravity 2.0 desktop conversation DBs
STEP_TYPE_USER_INPUT = 14
STEP_TYPE_PLANNER_RESPONSE = 15
STEP_TYPE_TOOL_EXECUTION = 132

# CortexStepStatus values observed in Antigravity 2.x desktop conversation DBs
STEP_STATUS_UNSPECIFIED = 0
STEP_STATUS_PENDING = 1
STEP_STATUS_RUNNING = 2
STEP_STATUS_DONE = 3
STEP_STATUS_ERROR = 4
STEP_STATUS_QUEUED = 5
STEP_STATUS_CANCELED = 6
STEP_STATUS_FAILED = 7
STEP_STATUS_INTERRUPTED = 8
STEP_STATUS_WAITING = 9

ACTIVE_STEP_STATUSES = frozenset(
    {
        STEP_STATUS_PENDING,
        STEP_STATUS_RUNNING,
        STEP_STATUS_QUEUED,
        STEP_STATUS_WAITING,
    }
)
ERROR_STEP_STATUSES = frozenset({STEP_STATUS_ERROR, STEP_STATUS_FAILED})
CANCELED_STEP_STATUSES = frozenset({STEP_STATUS_CANCELED, STEP_STATUS_INTERRUPTED})


def _decode_varint(buf: bytes | memoryview, pos: int) -> tuple[int, int]:
    """Decode a protobuf base-128 varint starting at `pos`."""
    result = 0
    shift = 0
    n = len(buf)
    while pos < n:
        b = buf[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            return result, pos
        shift += 7
        if shift > 70:
            raise ValueError("Varint overflow")
    raise ValueError("Truncated varint")


def iter_proto_fields(buf: bytes | memoryview) -> Iterator[tuple[int, int, Any]]:
    """Safely iterate over `(field_number, wire_type, value)` in a raw protobuf message.

    Stops cleanly on malformed/truncated tail bytes rather than crashing.
    """
    pos = 0
    n = len(buf)
    while pos < n:
        try:
            tag, pos = _decode_varint(buf, pos)
        except ValueError:
            return
        field_num = tag >> 3
        wire_type = tag & 0x07
        if field_num == 0:
            return
        if wire_type == 0:
            try:
                val, pos = _decode_varint(buf, pos)
            except ValueError:
                return
            yield field_num, 0, val
        elif wire_type == 1:
            if pos + 8 > n:
                return
            yield field_num, 1, struct.unpack("<Q", buf[pos : pos + 8])[0]
            pos += 8
        elif wire_type == 2:
            try:
                length, pos = _decode_varint(buf, pos)
            except ValueError:
                return
            if length < 0 or pos + length > n:
                return
            yield field_num, 2, bytes(buf[pos : pos + length])
            pos += length
        elif wire_type == 5:
            if pos + 4 > n:
                return
            yield field_num, 5, struct.unpack("<I", buf[pos : pos + 4])[0]
            pos += 4
        else:
            # Unsupported/deprecated wire types (3, 4, 6, 7) -> stop safely
            return


def _decode_utf8(raw: bytes) -> str:
    return raw.decode("utf-8", errors="replace")


def _extract_timestamp_seconds(msg_bytes: bytes) -> int | None:
    """Extract `seconds` (field 1) from a google.protobuf.Timestamp message."""
    for fn, wt, val in iter_proto_fields(msg_bytes):
        if fn == 1 and wt == 0 and isinstance(val, int) and val > 0:
            return val
    return None


def _unix_seconds_to_utc_iso(seconds: int | None) -> str | None:
    if seconds is None or seconds <= 0:
        return None
    try:
        dt = datetime.fromtimestamp(seconds, tz=timezone.utc)
        return dt.isoformat(timespec="milliseconds").replace("+00:00", "Z")
    except (OSError, OverflowError, ValueError):
        return None


def _file_uri_to_local_path(uri: str) -> str:
    """Convert `file:///c:/Users/...` or `file:///c%3A/Users/...` to a local filesystem path."""
    text = uri.strip()
    if not text:
        return ""
    if text.lower().startswith("file://"):
        parsed = urllib.parse.urlparse(text)
        raw_path = urllib.parse.unquote(parsed.path or "")
        # Windows file URI: /c:/Users/... -> c:/Users/...
        if len(raw_path) >= 3 and raw_path[0] == "/" and raw_path[2] == ":":
            raw_path = raw_path[1:]
        elif parsed.netloc and not raw_path.startswith("/"):
            raw_path = f"//{parsed.netloc}/{raw_path}"
        return os.path.normpath(raw_path)
    return text


def _unescape_pbtxt_string(raw: str) -> str:
    """Decode protobuf text-format string escapes (e.g. \\\", \\n, \\\\, \\uXXXX, octal)."""
    try:
        # Handle UTF-8 bytes encoded via protobuf octal escapes if present, else standard escapes
        if "\\u" in raw or "\\" in raw:
            # Decode standard escapes safely without corrupting existing UTF-8 characters
            out: list[str] = []
            i = 0
            n = len(raw)
            while i < n:
                ch = raw[i]
                if ch == "\\" and i + 1 < n:
                    nxt = raw[i + 1]
                    if nxt == '"':
                        out.append('"')
                        i += 2
                    elif nxt == "\\":
                        out.append("\\")
                        i += 2
                    elif nxt == "n":
                        out.append("\n")
                        i += 2
                    elif nxt == "r":
                        out.append("\r")
                        i += 2
                    elif nxt == "t":
                        out.append("\t")
                        i += 2
                    elif nxt in "01234567":
                        # Collect consecutive octal byte escapes into bytes -> utf-8
                        oct_bytes = bytearray()
                        while i + 1 < n and raw[i] == "\\" and raw[i + 1] in "01234567":
                            j = i + 1
                            while j < min(i + 4, n) and raw[j] in "01234567":
                                j += 1
                            oct_bytes.append(int(raw[i + 1 : j], 8) & 0xFF)
                            i = j
                        out.append(oct_bytes.decode("utf-8", errors="replace"))
                    else:
                        out.append(nxt)
                        i += 2
                else:
                    out.append(ch)
                    i += 1
            return "".join(out)
    except Exception:
        pass
    return raw


@dataclass(slots=True)
class DesktopAnnotation:
    conversation_id: str
    title: str = ""
    archived: bool = False
    last_view_ts: int | None = None


@dataclass(slots=True)
class DesktopConversationSummary:
    conversation_id: str
    db_path: Path
    title: str
    workspace_path: str
    model: str
    archived: bool
    is_worker: bool
    created_at: str
    updated_at: str
    model_calls: int = 0
    input_tokens: int = 0
    cached_tokens: int = 0
    output_tokens: int = 0
    # Per-day activity counts keyed by YYYY-MM-DD (local date)
    daily_activity: dict[str, int] = field(default_factory=dict)
    # Timestamped generation records (unix seconds) for range-filtered stats
    call_timestamps: list[int] = field(default_factory=list)
    call_token_records: list[tuple[int, int, int, int]] = field(default_factory=list)
    # (unix_ts, input_tokens, cached_tokens, output_tokens)

    @property
    def total_tokens(self) -> int:
        return self.input_tokens + self.cached_tokens + self.output_tokens


@dataclass(slots=True)
class DesktopHistoryEntry:
    item: ExternalHistoryItem
    timestamp: str | None = None
    step_idx: int = -1


@dataclass(slots=True)
class DesktopStepRecord:
    idx: int
    step_type: int
    status: int
    has_error: bool = False
    timestamp: str | None = None
    user_text: str = ""
    thought_text: str = ""
    response_text: str = ""
    tool_calls: list[tuple[str, str, dict[str, Any]]] = field(default_factory=list)
    tool_exec_call_id: str = ""
    tool_exec_name: str = ""
    tool_exec_args: dict[str, Any] = field(default_factory=dict)
    tool_exec_output: str = ""

    @property
    def is_active(self) -> bool:
        return (self.status in ACTIVE_STEP_STATUSES) and not self.has_error

    @property
    def is_terminal(self) -> bool:
        return not self.is_active


@dataclass(slots=True)
class DesktopConversationSnapshot:
    conversation_id: str
    fingerprint: tuple[int, int, int, int]
    steps: list[DesktopStepRecord]
    max_step_idx: int
    is_running: bool
    has_canceled_tail: bool = False
    has_error_tail: bool = False


def db_file_fingerprint(db_path: Path) -> tuple[int, int, int, int] | None:
    """Return `(db_mtime_ns, db_size, wal_mtime_ns, wal_size)` for a SQLite DB + WAL pair."""
    try:
        st = db_path.stat()
    except OSError:
        return None
    wal_path = db_path.with_name(db_path.name + "-wal")
    wal_mtime_ns = 0
    wal_size = 0
    try:
        wst = wal_path.stat()
        wal_mtime_ns = wst.st_mtime_ns
        wal_size = wst.st_size
    except OSError:
        pass
    return (st.st_mtime_ns, st.st_size, wal_mtime_ns, wal_size)


def parse_annotation_pbtxt(path: Path) -> DesktopAnnotation:
    """Parse a `.pbtxt` annotation file cleanly without crashing on unknown fields."""
    cid = path.stem
    try:
        text = path.read_text(encoding="utf-8", errors="replace")
    except OSError:
        return DesktopAnnotation(conversation_id=cid)

    title = ""
    m_title = _PBTXT_TITLE_RE.search(text)
    if m_title:
        title = _unescape_pbtxt_string(m_title.group(1)).strip()

    archived = False
    m_arch = _PBTXT_ARCHIVED_RE.search(text)
    if m_arch:
        archived = m_arch.group(1).lower() == "true"

    last_view_ts: int | None = None
    m_view = _PBTXT_LAST_VIEW_RE.search(text)
    if m_view:
        try:
            last_view_ts = int(m_view.group(1))
        except ValueError:
            last_view_ts = None

    return DesktopAnnotation(
        conversation_id=cid,
        title=title,
        archived=archived,
        last_view_ts=last_view_ts,
    )


def _open_ro_sqlite(db_path: Path) -> sqlite3.Connection:
    """Open a SQLite database strictly in read-only URI mode (`?mode=ro`)."""
    # Convert Path to file URI properly on both Windows and POSIX
    resolved = db_path.resolve()
    uri = resolved.as_uri() + "?mode=ro"
    return sqlite3.connect(uri, uri=True, timeout=2.0)


def _parse_trajectory_metadata_blob(blob: bytes) -> tuple[str, int | None, bool]:
    """Return `(workspace_path, created_ts, is_worker)` from `trajectory_metadata_blob.data`."""
    workspace_uri = ""
    fallback_uri = ""
    created_ts: int | None = None
    is_worker = False

    for fn, wt, val in iter_proto_fields(blob):
        if fn == 1 and wt == 2:
            for sfn, swt, sval in iter_proto_fields(val):
                if sfn == 1 and swt == 2 and not workspace_uri:
                    workspace_uri = _decode_utf8(sval).strip()
        elif fn == 2 and wt == 2:
            ts = _extract_timestamp_seconds(val)
            if ts:
                created_ts = ts
        elif fn == 7 and wt == 2 and not fallback_uri:
            fallback_uri = _decode_utf8(val).strip()
        elif fn == 8 and wt == 2:
            is_worker = True

    raw_uri = workspace_uri or fallback_uri
    workspace_path = _file_uri_to_local_path(raw_uri) if raw_uri else ""
    return workspace_path, created_ts, is_worker


def _parse_step_metadata(blob: bytes) -> tuple[int | None, tuple[str, str, str] | None, tuple[int, int, int] | None]:
    """Return `(ts_seconds, tool_call_tuple, usage_tuple)` from a step's `metadata` blob.

    - `tool_call_tuple`: `(call_id, tool_name, args_json)` if present in `f4`
    - `usage_tuple`: `(input_tokens, cached_tokens, output_tokens)` if present in `f9`
    """
    ts_seconds: int | None = None
    completed_seconds: int | None = None
    tool_call: tuple[str, str, str] | None = None
    usage: tuple[int, int, int] | None = None

    for fn, wt, val in iter_proto_fields(blob):
        if fn == 1 and wt == 2 and ts_seconds is None:
            ts_seconds = _extract_timestamp_seconds(val)
        elif fn == 8 and wt == 2:
            completed_seconds = _extract_timestamp_seconds(val)
        elif fn == 4 and wt == 2:
            cid = tname = args_raw = ""
            for sfn, swt, sval in iter_proto_fields(val):
                if sfn == 1 and swt == 2:
                    cid = _decode_utf8(sval)
                elif sfn == 2 and swt == 2:
                    tname = _decode_utf8(sval)
                elif sfn == 3 and swt == 2:
                    args_raw = _decode_utf8(sval)
            if cid or tname:
                tool_call = (cid, tname, args_raw)
        elif fn == 9 and wt == 2:
            in_tok = out_tok = cached_tok = 0
            for sfn, swt, sval in iter_proto_fields(val):
                if sfn == 2 and swt == 0:
                    in_tok = int(sval)
                elif sfn == 3 and swt == 0:
                    out_tok = int(sval)
                elif sfn == 5 and swt == 0:
                    cached_tok = int(sval)
            if in_tok or out_tok or cached_tok:
                usage = (in_tok, cached_tok, out_tok)

    return completed_seconds or ts_seconds, tool_call, usage


def _parse_gen_metadata_row(blob: bytes) -> tuple[str, int, int, int]:
    """Return `(model_name, input_tokens, cached_tokens, output_tokens)` from `gen_metadata.data`."""
    model_name = ""
    in_tok = 0
    cached_tok = 0
    out_tok = 0

    for fn, wt, val in iter_proto_fields(blob):
        if fn == 1 and wt == 2:
            for sfn, swt, sval in iter_proto_fields(val):
                if sfn == 4 and swt == 2:
                    for ufn, uwt, uval in iter_proto_fields(sval):
                        if ufn == 2 and uwt == 0:
                            in_tok = int(uval)
                        elif ufn == 3 and uwt == 0:
                            out_tok = int(uval)
                        elif ufn == 5 and uwt == 0:
                            cached_tok = int(uval)
                elif sfn == 19 and swt == 2 and not model_name:
                    model_name = _decode_utf8(sval).strip()
    return model_name, in_tok, cached_tok, out_tok


def _parse_user_step_payload(payload: bytes) -> str:
    """Extract user prompt text from `step_type == 14` (`step_payload.f19.f2` or `f19.f3`)."""
    primary = ""
    fallback = ""
    for fn, wt, val in iter_proto_fields(payload):
        if fn == 19 and wt == 2:
            for sfn, swt, sval in iter_proto_fields(val):
                if sfn == 2 and swt == 2 and not primary:
                    primary = _decode_utf8(sval).strip()
                elif sfn == 3 and swt == 2 and not fallback:
                    # f19.f3 may be a nested message with f1=text
                    inner_txt = ""
                    for ifn, iwt, ival in iter_proto_fields(sval):
                        if ifn == 1 and iwt == 2:
                            inner_txt = _decode_utf8(ival).strip()
                            break
                    fallback = inner_txt or _decode_utf8(sval).strip()
    return primary or fallback


def _parse_planner_step_payload(
    payload: bytes,
) -> tuple[str, str, list[tuple[str, str, str]]]:
    """Extract `(thought_text, response_text, tool_calls)` from `step_type == 15` (`step_payload.f20`)."""
    thought = ""
    text_f1 = ""
    text_f8 = ""
    tool_calls: list[tuple[str, str, str]] = []

    for fn, wt, val in iter_proto_fields(payload):
        if fn == 20 and wt == 2:
            for sfn, swt, sval in iter_proto_fields(val):
                if sfn == 1 and swt == 2:
                    text_f1 = _decode_utf8(sval)
                elif sfn == 3 and swt == 2:
                    thought = _decode_utf8(sval)
                elif sfn == 8 and swt == 2 and not text_f8:
                    text_f8 = _decode_utf8(sval)
                elif sfn == 7 and swt == 2:
                    cid = tname = args_raw = ""
                    for tfn, twt, tval in iter_proto_fields(sval):
                        if tfn == 1 and twt == 2:
                            cid = _decode_utf8(tval)
                        elif tfn == 2 and twt == 2:
                            tname = _decode_utf8(tval)
                        elif tfn == 3 and twt == 2:
                            args_raw = _decode_utf8(tval)
                    if cid or tname:
                        tool_calls.append((cid, tname, args_raw))

    return thought.strip(), (text_f1 or text_f8).strip(), tool_calls


def _parse_tool_step_payload(
    payload: bytes,
) -> tuple[str, str, dict[str, Any], str]:
    """Extract `(call_id, tool_name, args_dict, output_text)` from `step_type == 132`."""
    call_id = ""
    tool_name = ""
    args_json_raw = ""
    kv_args: dict[str, Any] = {}
    output_text = ""

    for fn, wt, val in iter_proto_fields(payload):
        if fn == 5 and wt == 2:
            _, tc, _ = _parse_step_metadata(val)
            if tc is not None:
                call_id, tool_name, args_json_raw = tc
        elif fn == 140 and wt == 2:
            for sfn, swt, sval in iter_proto_fields(val):
                if sfn == 1 and swt == 2:
                    k = v = ""
                    for kfn, kwt, kval in iter_proto_fields(sval):
                        if kfn == 1 and kwt == 2:
                            k = _decode_utf8(kval)
                        elif kfn == 2 and kwt == 2:
                            v = _decode_utf8(kval)
                    if k:
                        kv_args[k] = v
                elif sfn == 2 and swt == 2 and not output_text:
                    for ofn, owt, oval in iter_proto_fields(sval):
                        if ofn == 1 and owt == 2:
                            output_text = _decode_utf8(oval)
                            break

    args_dict: dict[str, Any] = {}
    if args_json_raw:
        try:
            loaded = json.loads(args_json_raw)
            if isinstance(loaded, dict):
                args_dict = loaded
            else:
                args_dict = {"input": loaded}
        except json.JSONDecodeError:
            args_dict = {"raw": args_json_raw}
    elif kv_args:
        args_dict = kv_args

    return call_id, tool_name, args_dict, output_text


def _safe_parse_json_args(raw: str) -> dict[str, Any]:
    if not raw:
        return {}
    try:
        obj = json.loads(raw)
        if isinstance(obj, dict):
            return obj
        return {"input": obj}
    except json.JSONDecodeError:
        return {"raw": raw}


class DesktopConversationReader:
    """Read-only reader for Desktop Antigravity 2.0 conversation DBs and annotations."""

    def __init__(self, base_dir: Path | None = None) -> None:
        self._base_dir = Path(base_dir) if base_dir is not None else (Path.home() / ".gemini" / "antigravity")
        # Cache keyed by str(db_path) -> (fingerprint_4tuple, ann_mtime_ns, summary)
        self._summary_cache: dict[
            str, tuple[tuple[int, int, int, int], int, DesktopConversationSummary]
        ] = {}

    @property
    def base_dir(self) -> Path:
        return self._base_dir

    @property
    def conversations_dir(self) -> Path:
        return self._base_dir / "conversations"

    @property
    def annotations_dir(self) -> Path:
        return self._base_dir / "annotations"

    def _load_annotations(self) -> dict[str, tuple[int, DesktopAnnotation]]:
        result: dict[str, tuple[int, DesktopAnnotation]] = {}
        ann_dir = self.annotations_dir
        if not ann_dir.is_dir():
            return result
        try:
            for p in ann_dir.glob("*.pbtxt"):
                try:
                    mtime_ns = p.stat().st_mtime_ns
                except OSError:
                    mtime_ns = 0
                ann = parse_annotation_pbtxt(p)
                result[ann.conversation_id] = (mtime_ns, ann)
        except OSError:
            return result
        return result

    def _inspect_db(
        self,
        db_path: Path,
        annotation: DesktopAnnotation | None,
    ) -> DesktopConversationSummary | None:
        cid = db_path.stem
        try:
            st = db_path.stat()
            fallback_ts = int(st.st_mtime)
        except OSError:
            return None

        workspace_path = ""
        created_ts: int | None = None
        is_worker = False
        first_user_text = ""
        latest_step_ts: int | None = None
        earliest_step_ts: int | None = None
        daily_counts: Counter[str] = Counter()
        call_timestamps: list[int] = []
        call_token_records: list[tuple[int, int, int, int]] = []
        model = ""
        model_calls = 0
        total_in = 0
        total_cached = 0
        total_out = 0

        try:
            con = _open_ro_sqlite(db_path)
        except sqlite3.Error as exc:
            logger.debug("Skipping unreadable desktop DB %s: %s", db_path.name, exc)
            return None

        try:
            cur = con.cursor()
            tables = {
                str(r[0])
                for r in cur.execute(
                    "SELECT name FROM sqlite_master WHERE type='table'"
                ).fetchall()
            }

            if "trajectory_metadata_blob" in tables:
                row = cur.execute(
                    "SELECT data FROM trajectory_metadata_blob WHERE id = 'main' LIMIT 1"
                ).fetchone()
                if row and isinstance(row[0], (bytes, bytearray)):
                    workspace_path, created_ts, is_worker = _parse_trajectory_metadata_blob(
                        bytes(row[0])
                    )

            step_planner_timestamps: list[int] = []
            if "steps" in tables:
                rows = cur.execute(
                    "SELECT idx, step_type, metadata, step_payload FROM steps ORDER BY idx ASC"
                ).fetchall()
                for _idx, step_type, meta_blob, payload_blob in rows:
                    ts_sec: int | None = None
                    if isinstance(meta_blob, (bytes, bytearray)):
                        ts_sec, _, _ = _parse_step_metadata(bytes(meta_blob))
                    if ts_sec is not None:
                        if earliest_step_ts is None or ts_sec < earliest_step_ts:
                            earliest_step_ts = ts_sec
                        if latest_step_ts is None or ts_sec > latest_step_ts:
                            latest_step_ts = ts_sec
                        if step_type == STEP_TYPE_PLANNER_RESPONSE:
                            step_planner_timestamps.append(ts_sec)
                            local_day = datetime.fromtimestamp(ts_sec, tz=timezone.utc).astimezone().date().isoformat()
                            daily_counts[local_day] += 1
                    if (
                        step_type == STEP_TYPE_USER_INPUT
                        and not first_user_text
                        and isinstance(payload_blob, (bytes, bytearray))
                    ):
                        first_user_text = _parse_user_step_payload(bytes(payload_blob))

            if "gen_metadata" in tables:
                gen_rows = cur.execute(
                    "SELECT idx, data FROM gen_metadata ORDER BY idx ASC"
                ).fetchall()
                model_calls = len(gen_rows)
                for g_i, (_gidx, gblob) in enumerate(gen_rows):
                    if not isinstance(gblob, (bytes, bytearray)):
                        continue
                    mname, in_tok, cached_tok, out_tok = _parse_gen_metadata_row(bytes(gblob))
                    if mname and not model:
                        model = mname
                    total_in += in_tok
                    total_cached += cached_tok
                    total_out += out_tok
                    # Pair each generation with the corresponding planner step timestamp if available
                    if g_i < len(step_planner_timestamps):
                        gts = step_planner_timestamps[g_i]
                    else:
                        gts = latest_step_ts or created_ts or fallback_ts
                    call_timestamps.append(gts)
                    call_token_records.append((gts, in_tok, cached_tok, out_tok))
            elif step_planner_timestamps:
                model_calls = len(step_planner_timestamps)
                call_timestamps = list(step_planner_timestamps)
        except sqlite3.Error as exc:
            logger.debug("SQLite read error on desktop DB %s: %s", db_path.name, exc)
            return None
        finally:
            con.close()

        # If no planner steps were stamped, still attribute activity to created/fallback day
        if not daily_counts and (created_ts or fallback_ts):
            ts_use = latest_step_ts or created_ts or fallback_ts
            local_day = datetime.fromtimestamp(ts_use, tz=timezone.utc).astimezone().date().isoformat()
            daily_counts[local_day] = max(1, model_calls)

        eff_created = created_ts or earliest_step_ts or fallback_ts
        eff_updated = latest_step_ts or (
            annotation.last_view_ts if annotation and annotation.last_view_ts else None
        ) or eff_created
        if annotation and annotation.last_view_ts and annotation.last_view_ts > eff_updated:
            eff_updated = annotation.last_view_ts

        title = ""
        archived = False
        if annotation is not None:
            title = annotation.title
            archived = annotation.archived
        if not title and first_user_text:
            first_line = first_user_text.splitlines()[0].strip()
            title = first_line[:60] + ("..." if len(first_line) > 60 else "")
        if not title:
            title = f"Desktop Session {cid[:8]}"

        created_iso = _unix_seconds_to_utc_iso(eff_created) or normalize_utc_iso(None)
        updated_iso = _unix_seconds_to_utc_iso(eff_updated) or created_iso

        return DesktopConversationSummary(
            conversation_id=cid,
            db_path=db_path,
            title=title,
            workspace_path=workspace_path,
            model=model or "gemini-4-neon",
            archived=archived,
            is_worker=is_worker,
            created_at=created_iso,
            updated_at=updated_iso,
            model_calls=model_calls,
            input_tokens=total_in,
            cached_tokens=total_cached,
            output_tokens=total_out,
            daily_activity=dict(daily_counts),
            call_timestamps=call_timestamps,
            call_token_records=call_token_records,
        )

    def list_conversations(
        self,
        *,
        include_workers: bool = False,
        include_archived: bool = True,
    ) -> list[DesktopConversationSummary]:
        """Scan `~/.gemini/antigravity/conversations/*.db` using mtime/size caching."""
        conv_dir = self.conversations_dir
        if not conv_dir.is_dir():
            return []

        annotations = self._load_annotations()
        summaries: list[DesktopConversationSummary] = []
        seen_keys: set[str] = set()

        try:
            db_files = sorted(conv_dir.glob("*.db"))
        except OSError:
            return []

        for db_path in db_files:
            key = str(db_path)
            seen_keys.add(key)
            cid = db_path.stem
            ann_mtime, ann = annotations.get(cid, (0, None))
            fp = db_file_fingerprint(db_path)
            if fp is None:
                continue

            cached = self._summary_cache.get(key)
            if cached is not None and cached[0] == fp and cached[1] == ann_mtime:
                summary = cached[2]
            else:
                parsed = self._inspect_db(db_path, ann)
                if parsed is None:
                    continue
                self._summary_cache[key] = (fp, ann_mtime, parsed)
                summary = parsed

            if not include_workers and summary.is_worker:
                continue
            if not include_archived and summary.archived:
                continue
            summaries.append(summary)

        # Prune removed files from cache
        for stale_key in list(self._summary_cache.keys()):
            if stale_key not in seen_keys:
                self._summary_cache.pop(stale_key, None)

        summaries.sort(key=lambda s: s.updated_at, reverse=True)
        return summaries

    def get_db_signature(self, conversation_id: str) -> tuple[int, int, int, int] | None:
        """Return the `(db_mtime_ns, db_size, wal_mtime_ns, wal_size)` fingerprint or None."""
        db_path = self.conversations_dir / f"{conversation_id}.db"
        return db_file_fingerprint(db_path)

    def load_snapshot(
        self,
        conversation_id: str,
        *,
        after_idx: int = -1,
        recently_prompted: bool = False,
    ) -> DesktopConversationSnapshot | None:
        """Load incremental step records (`idx > after_idx`) and detect live running state."""
        db_path = self.conversations_dir / f"{conversation_id}.db"
        fp = db_file_fingerprint(db_path)
        if fp is None:
            return None

        try:
            con = _open_ro_sqlite(db_path)
        except sqlite3.Error as exc:
            logger.debug("Could not open desktop DB snapshot %s: %s", conversation_id, exc)
            return None

        steps: list[DesktopStepRecord] = []
        max_step_idx = after_idx
        last_meaningful: DesktopStepRecord | None = None

        try:
            cur = con.cursor()
            tables = {
                str(r[0])
                for r in cur.execute(
                    "SELECT name FROM sqlite_master WHERE type='table'"
                ).fetchall()
            }
            if "steps" not in tables:
                return DesktopConversationSnapshot(
                    conversation_id=conversation_id,
                    fingerprint=fp,
                    steps=[],
                    max_step_idx=-1,
                    is_running=False,
                )

            max_row = cur.execute("SELECT MAX(idx) FROM steps").fetchone()
            if max_row and max_row[0] is not None:
                max_step_idx = int(max_row[0])

            rows = cur.execute(
                "SELECT idx, step_type, status, metadata, error_details, step_payload "
                "FROM steps WHERE idx > ? ORDER BY idx ASC",
                (after_idx,),
            ).fetchall()

            for idx, step_type, step_status, meta_blob, err_blob, payload_blob in rows:
                idx_int = int(idx)
                stype_int = int(step_type)
                status_int = int(step_status)
                has_err = bool(err_blob) or (status_int in ERROR_STEP_STATUSES)

                ts_sec: int | None = None
                meta_tc: tuple[str, str, str] | None = None
                if isinstance(meta_blob, (bytes, bytearray)):
                    ts_sec, meta_tc, _ = _parse_step_metadata(bytes(meta_blob))
                ts_iso = _unix_seconds_to_utc_iso(ts_sec)

                rec = DesktopStepRecord(
                    idx=idx_int,
                    step_type=stype_int,
                    status=status_int,
                    has_error=has_err,
                    timestamp=ts_iso,
                )

                if isinstance(payload_blob, (bytes, bytearray)):
                    payload = bytes(payload_blob)
                    if stype_int == STEP_TYPE_USER_INPUT:
                        rec.user_text = _parse_user_step_payload(payload)
                    elif stype_int == STEP_TYPE_PLANNER_RESPONSE:
                        thought, response_text, raw_tcs = _parse_planner_step_payload(payload)
                        rec.thought_text = thought
                        rec.response_text = response_text
                        rec.tool_calls = [
                            (tc_id, tc_name, _safe_parse_json_args(tc_args_raw))
                            for tc_id, tc_name, tc_args_raw in raw_tcs
                        ]
                    elif stype_int == STEP_TYPE_TOOL_EXECUTION:
                        tc_id, tc_name, args_dict, out_text = _parse_tool_step_payload(payload)
                        if not tc_id and meta_tc is not None:
                            tc_id = meta_tc[0]
                        if not tc_name and meta_tc is not None:
                            tc_name = meta_tc[1]
                        if not args_dict and meta_tc is not None and meta_tc[2]:
                            args_dict = _safe_parse_json_args(meta_tc[2])
                        rec.tool_exec_call_id = tc_id
                        rec.tool_exec_name = tc_name
                        rec.tool_exec_args = args_dict
                        rec.tool_exec_output = out_text

                steps.append(rec)
                if stype_int in (
                    STEP_TYPE_USER_INPUT,
                    STEP_TYPE_PLANNER_RESPONSE,
                    STEP_TYPE_TOOL_EXECUTION,
                ):
                    last_meaningful = rec

            # If no new steps > after_idx were returned, inspect the very last step for tail state
            if last_meaningful is None and max_step_idx >= 0:
                tail_row = cur.execute(
                    "SELECT idx, step_type, status, error_details, step_payload "
                    "FROM steps WHERE step_type IN (?, ?, ?) ORDER BY idx DESC LIMIT 1",
                    (STEP_TYPE_USER_INPUT, STEP_TYPE_PLANNER_RESPONSE, STEP_TYPE_TOOL_EXECUTION),
                ).fetchone()
                if tail_row is not None:
                    t_idx, t_type, t_status, t_err, t_pay = tail_row
                    t_rec = DesktopStepRecord(
                        idx=int(t_idx),
                        step_type=int(t_type),
                        status=int(t_status),
                        has_error=bool(t_err) or (int(t_status) in ERROR_STEP_STATUSES),
                    )
                    if int(t_type) == STEP_TYPE_PLANNER_RESPONSE and isinstance(
                        t_pay, (bytes, bytearray)
                    ):
                        _, _, raw_tcs = _parse_planner_step_payload(bytes(t_pay))
                        t_rec.tool_calls = [
                            (tc_id, tc_name, _safe_parse_json_args(tc_args_raw))
                            for tc_id, tc_name, tc_args_raw in raw_tcs
                        ]
                    last_meaningful = t_rec
        except sqlite3.Error as exc:
            logger.debug("SQLite error loading snapshot for %s: %s", conversation_id, exc)
            return None
        finally:
            con.close()

        latest_mtime_sec = max(fp[0], fp[2]) / 1_000_000_000.0
        age_sec = max(0.0, datetime.now(timezone.utc).timestamp() - latest_mtime_sec)

        is_running = any(s.is_active for s in steps)
        if not is_running and last_meaningful is not None:
            if last_meaningful.is_active:
                is_running = True
            elif last_meaningful.step_type == STEP_TYPE_USER_INPUT and (
                recently_prompted or age_sec < 60.0
            ):
                is_running = True
            elif (
                last_meaningful.step_type == STEP_TYPE_PLANNER_RESPONSE
                and last_meaningful.status == STEP_STATUS_DONE
                and bool(last_meaningful.tool_calls)
                and (recently_prompted or age_sec < 15.0)
            ):
                is_running = True
            elif (
                last_meaningful.step_type == STEP_TYPE_TOOL_EXECUTION
                and last_meaningful.status == STEP_STATUS_DONE
                and (recently_prompted or age_sec < 15.0)
            ):
                is_running = True

        has_canceled_tail = (
            last_meaningful is not None and last_meaningful.status in CANCELED_STEP_STATUSES
        )
        has_error_tail = (
            last_meaningful is not None
            and last_meaningful.step_type == STEP_TYPE_PLANNER_RESPONSE
            and last_meaningful.has_error
        )

        return DesktopConversationSnapshot(
            conversation_id=conversation_id,
            fingerprint=fp,
            steps=steps,
            max_step_idx=max_step_idx,
            is_running=is_running,
            has_canceled_tail=has_canceled_tail,
            has_error_tail=has_error_tail,
        )

    def load_history(
        self,
        conversation_id: str,
        *,
        terminal_only: bool = False,
    ) -> list[DesktopHistoryEntry]:
        """Load ordered read-only chat history from a desktop conversation DB.

        When `terminal_only=True`, stops before the first active/in-progress step
        so live watchers can stream in-flight steps without prematurely finalizing them.
        """
        db_path = self.conversations_dir / f"{conversation_id}.db"
        if not db_path.is_file():
            return []

        try:
            con = _open_ro_sqlite(db_path)
        except sqlite3.Error as exc:
            logger.warning("Could not open desktop conversation DB %s: %s", conversation_id, exc)
            return []

        entries: list[DesktopHistoryEntry] = []
        tool_by_call_id: dict[str, ExternalToolCall] = {}

        try:
            cur = con.cursor()
            tables = {
                str(r[0])
                for r in cur.execute(
                    "SELECT name FROM sqlite_master WHERE type='table'"
                ).fetchall()
            }
            if "steps" not in tables:
                return []

            rows = cur.execute(
                "SELECT idx, step_type, status, metadata, error_details, step_payload "
                "FROM steps ORDER BY idx ASC"
            ).fetchall()

            for idx, step_type, step_status, meta_blob, err_blob, payload_blob in rows:
                if terminal_only and int(step_status) in ACTIVE_STEP_STATUSES and not err_blob:
                    break
                if not isinstance(payload_blob, (bytes, bytearray)):
                    continue
                payload = bytes(payload_blob)
                ts_sec: int | None = None
                meta_tc: tuple[str, str, str] | None = None
                if isinstance(meta_blob, (bytes, bytearray)):
                    ts_sec, meta_tc, _ = _parse_step_metadata(bytes(meta_blob))
                ts_iso = _unix_seconds_to_utc_iso(ts_sec)

                if step_type == STEP_TYPE_USER_INPUT:
                    user_text = _parse_user_step_payload(payload)
                    if user_text:
                        entries.append(
                            DesktopHistoryEntry(
                                item=ExternalUserMessage(text=user_text),
                                timestamp=ts_iso,
                                step_idx=int(idx),
                            )
                        )

                elif step_type == STEP_TYPE_PLANNER_RESPONSE:
                    thought, response_text, tool_calls = _parse_planner_step_payload(payload)
                    if thought:
                        entries.append(
                            DesktopHistoryEntry(
                                item=ExternalThoughtBlock(text=thought),
                                timestamp=ts_iso,
                                step_idx=int(idx),
                            )
                        )
                    if response_text:
                        entries.append(
                            DesktopHistoryEntry(
                                item=ExternalTextBlock(text=response_text),
                                timestamp=ts_iso,
                                step_idx=int(idx),
                            )
                        )
                    for tc_id, tc_name, tc_args_raw in tool_calls:
                        cid_eff = tc_id or f"desktop_call_{idx}_{len(tool_by_call_id)}"
                        if cid_eff not in tool_by_call_id:
                            tc_obj = ExternalToolCall(
                                call_id=cid_eff,
                                tool=tc_name or "tool",
                                args=_safe_parse_json_args(tc_args_raw),
                                status="ok",
                                output="",
                            )
                            tool_by_call_id[cid_eff] = tc_obj
                            entries.append(
                                DesktopHistoryEntry(
                                    item=tc_obj, timestamp=ts_iso, step_idx=int(idx)
                                )
                            )

                elif step_type == STEP_TYPE_TOOL_EXECUTION:
                    tc_id, tc_name, args_dict, out_text = _parse_tool_step_payload(payload)
                    if not tc_id and meta_tc is not None:
                        tc_id = meta_tc[0]
                    if not tc_name and meta_tc is not None:
                        tc_name = meta_tc[1]
                    if not args_dict and meta_tc is not None and meta_tc[2]:
                        args_dict = _safe_parse_json_args(meta_tc[2])

                    cid_eff = tc_id or f"desktop_tool_{idx}"
                    has_error = (
                        bool(err_blob)
                        or (step_status in ERROR_STEP_STATUSES)
                        or (step_status in CANCELED_STEP_STATUSES)
                    )
                    fin_status = "error" if has_error else "ok"

                    existing = tool_by_call_id.get(cid_eff)
                    if existing is not None:
                        if tc_name and existing.tool == "tool":
                            existing.tool = tc_name
                        if args_dict and not existing.args:
                            existing.args = args_dict
                        existing.status = fin_status  # type: ignore[assignment]
                        if out_text:
                            existing.output = out_text
                    else:
                        tc_obj = ExternalToolCall(
                            call_id=cid_eff,
                            tool=tc_name or "tool",
                            args=args_dict,
                            status=fin_status,  # type: ignore[assignment]
                            output=out_text,
                        )
                        tool_by_call_id[cid_eff] = tc_obj
                        entries.append(
                            DesktopHistoryEntry(
                                item=tc_obj, timestamp=ts_iso, step_idx=int(idx)
                            )
                        )
        except sqlite3.Error as exc:
            logger.warning("SQLite error loading history for %s: %s", conversation_id, exc)
        finally:
            con.close()

        return entries


def match_workspace_id(
    workspace_path: str,
    ws_by_norm_root: dict[str, str],
) -> str | None:
    """Match a desktop conversation workspace path against configured workspaces.

    Prefers exact normalized path match; falls back to parent/child containment
    so sub-project workspaces (e.g. `chat/antigravity-remote`) still match a
    parent desktop workspace (`chat`) when only the sub-project is configured.
    """
    if not workspace_path or not ws_by_norm_root:
        return None
    norm_conv = normalize_acp_path(workspace_path)
    if not norm_conv:
        return None
    if norm_conv in ws_by_norm_root:
        return ws_by_norm_root[norm_conv]

    # Longest configured root that is a parent of norm_conv
    sep = os.sep
    best_parent_len = -1
    best_parent_id: str | None = None
    for norm_root, ws_id in ws_by_norm_root.items():
        if norm_conv.startswith(norm_root + sep) and len(norm_root) > best_parent_len:
            best_parent_len = len(norm_root)
            best_parent_id = ws_id
    if best_parent_id is not None:
        return best_parent_id

    # Otherwise check if a configured root is a child inside norm_conv
    for norm_root, ws_id in ws_by_norm_root.items():
        if norm_root.startswith(norm_conv + sep):
            return ws_id
    return None
