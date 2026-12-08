"""Dashboard telemetry service: `agy usage` / `agy models` CLI parsing, 60s cache, 26w heatmap & stats."""

from __future__ import annotations

import asyncio
import json
import logging
import os
import re
import time
from collections import Counter
from collections.abc import Awaitable, Callable
from datetime import date, datetime, timedelta, timezone
from typing import Literal

from agy_bridge.agent.agy_acp_adapter import discover_agy_binary, normalize_acp_path
from agy_bridge.config import BridgeSettings
from agy_bridge.schemas.rest import (
    DashboardResponse,
    DashboardStatsDto,
    ModelOptionDto,
    QuotaDetailDto,
    QuotaPoolDto,
)
from agy_bridge.storage.repositories import (
    ApprovalRepository,
    EventRepository,
    SessionRepository,
)
from agy_bridge.workspace.desktop_reader import DesktopConversationReader, match_workspace_id
from agy_bridge.workspace.registry import WorkspaceRegistry

logger = logging.getLogger(__name__)

DashboardRange = Literal["all", "30d", "7d"]
CliRunnerFn = Callable[[list[str]], Awaitable[tuple[int, str, str]]]

_TIER_MAP: dict[str, str] = {
    "xhigh": "极高",
    "high": "高",
    "medium": "中",
    "low": "低",
}
_PAREN_TIER_RE = re.compile(r"\s*\((XHigh|High|Medium|Low)\)\s*$", re.IGNORECASE)
_PCT_RE = re.compile(r"(\d{1,3})\s*%")


def _parse_iso_utc(raw: str | None) -> datetime | None:
    if not raw or not raw.strip():
        return None
    text = raw.strip()
    try:
        dt = datetime.fromisoformat(text.replace("Z", "+00:00"))
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt.astimezone(timezone.utc)
    except ValueError:
        return None


def _is_epoch_or_empty(raw: str | None) -> bool:
    dt = _parse_iso_utc(raw)
    if dt is None:
        return True
    return dt.year <= 1970


def _format_reset_hint(reset_iso: str, remaining_pct: int, now: datetime) -> str:
    dt = _parse_iso_utc(reset_iso)
    if dt is None or dt.year <= 1970:
        return "额度满载" if remaining_pct >= 100 else "待刷新"
    delta_secs = (dt - now).total_seconds()
    if delta_secs <= 0:
        return "即将重置"
    if delta_secs < 3600:
        mins = max(1, int(round(delta_secs / 60)))
        return f"约 {mins} 分钟后重置"
    if delta_secs < 86400:
        hours = max(1, int(round(delta_secs / 3600)))
        return f"约 {hours} 小时后重置"
    days = max(1, int(round(delta_secs / 86400)))
    return f"约 {days} 天后重置"


def _quota_status_label(five_hour_pct: int, weekly_pct: int) -> str:
    effective = min(five_hour_pct, weekly_pct)
    if effective <= 0:
        return "已耗尽"
    if effective < 20:
        return "紧张"
    if effective < 40:
        return "偏紧"
    return "充裕"


def parse_agy_usage(
    stdout: str,
    *,
    now: datetime | None = None,
) -> tuple[list[QuotaPoolDto], dict[str, tuple[int, str]]]:
    """Parse `agy usage` TSV output into `QuotaPoolDto` items and per-pool reset metadata."""
    ref_now = (now or datetime.now(timezone.utc)).astimezone(timezone.utc)
    pools_data: dict[str, dict[str, object]] = {}

    for raw_line in stdout.splitlines():
        line = raw_line.strip()
        if not line:
            continue
        if "\t" in line:
            parts = [p.strip() for p in line.split("\t")]
        else:
            parts = [p.strip() for p in re.split(r"\s{2,}", line)]
        if len(parts) < 3:
            continue

        group_raw, metric_raw, pct_raw = parts[0], parts[1], parts[2]
        reset_raw = parts[3] if len(parts) >= 4 else ""

        m_pct = _PCT_RE.search(pct_raw)
        if not m_pct:
            continue
        pct = max(0, min(100, int(m_pct.group(1))))

        group_lower = group_raw.lower()
        if "gemini" in group_lower:
            pool_id, pool_name = "gemini", "Gemini"
        elif "claude" in group_lower or "gpt" in group_lower:
            pool_id, pool_name = "claude_gpt", "Claude / GPT"
        else:
            pool_id = re.sub(r"[^a-z0-9]+", "_", group_lower).strip("_") or "other"
            pool_name = group_raw

        entry = pools_data.setdefault(
            pool_id,
            {
                "name": pool_name,
                "five_hour_pct": None,
                "weekly_pct": None,
                "five_hour_reset": "",
                "weekly_reset": "",
            },
        )

        metric_lower = metric_raw.lower()
        if "five hour" in metric_lower or "5h" in metric_lower or "5-hour" in metric_lower:
            entry["five_hour_pct"] = pct
            entry["five_hour_reset"] = reset_raw
        elif "weekly" in metric_lower or "week" in metric_lower:
            entry["weekly_pct"] = pct
            entry["weekly_reset"] = reset_raw

    preferred_order = ["gemini", "claude_gpt"]
    ordered_ids = [pid for pid in preferred_order if pid in pools_data] + [
        pid for pid in pools_data if pid not in preferred_order
    ]

    pools: list[QuotaPoolDto] = []
    pool_meta: dict[str, tuple[int, str]] = {}
    for pid in ordered_ids:
        entry = pools_data[pid]
        fh_raw = entry["five_hour_pct"]
        wk_raw = entry["weekly_pct"]
        five_hour_pct = int(fh_raw) if fh_raw is not None else (int(wk_raw) if wk_raw is not None else 100)
        weekly_pct = int(wk_raw) if wk_raw is not None else five_hour_pct

        fh_reset = str(entry["five_hour_reset"] or "")
        wk_reset = str(entry["weekly_reset"] or "")
        effective_reset = fh_reset if not _is_epoch_or_empty(fh_reset) else (
            wk_reset if not _is_epoch_or_empty(wk_reset) else ""
        )

        pools.append(
            QuotaPoolDto(
                id=pid,
                name=str(entry["name"]),
                status_label=_quota_status_label(five_hour_pct, weekly_pct),
                five_hour_pct=five_hour_pct,
                weekly_pct=weekly_pct,
                reset_hint=_format_reset_hint(effective_reset, five_hour_pct, ref_now),
            )
        )
        pool_meta[pid] = (five_hour_pct, effective_reset)

    return pools, pool_meta


def parse_agy_models(stdout: str) -> list[ModelOptionDto]:
    """Parse `agy models` TSV output into `ModelOptionDto` items."""
    models: list[ModelOptionDto] = []
    seen_ids: set[str] = set()

    for raw_line in stdout.splitlines():
        line = raw_line.strip()
        if not line or "\t" not in line:
            continue
        model_id, raw_label = [p.strip() for p in line.split("\t", 1)]
        if not model_id or model_id in seen_ids:
            continue
        seen_ids.add(model_id)

        tier = "标准"
        display_name = raw_label or model_id
        m_tier = _PAREN_TIER_RE.search(display_name)
        if m_tier:
            tier = _TIER_MAP.get(m_tier.group(1).lower(), "标准")
            display_name = _PAREN_TIER_RE.sub("", display_name).strip()
        else:
            id_lower = model_id.lower()
            for suffix, zh in _TIER_MAP.items():
                if id_lower.endswith(f"-{suffix}"):
                    tier = zh
                    break

        pool = "gemini" if model_id.lower().startswith("gemini") else "claude_gpt"
        models.append(
            ModelOptionDto(
                id=model_id,
                display_name=display_name or model_id,
                tier=tier,
                pool=pool,
                available=True,
            )
        )
    return models


def build_fallback_models(model_map: dict[str, str]) -> list[ModelOptionDto]:
    """Build fallback `ModelOptionDto` list from `settings.sdk.model_map`."""
    models: list[ModelOptionDto] = []
    seen: set[str] = set()
    for alias, full_id in model_map.items():
        mid = (full_id or alias).strip()
        if not mid or mid in seen:
            continue
        seen.add(mid)
        tier = "高" if ("pro" in alias.lower() or "high" in mid.lower()) else (
            "中" if ("flash" in alias.lower() or "medium" in mid.lower()) else "标准"
        )
        pool = "gemini" if mid.lower().startswith("gemini") else "claude_gpt"
        pretty = " ".join(part.capitalize() for part in mid.replace("_", "-").split("-"))
        models.append(
            ModelOptionDto(
                id=mid,
                display_name=pretty,
                tier=tier,
                pool=pool,
                available=True,
            )
        )
    return models


def build_quota_details(
    models: list[ModelOptionDto],
    quota_pools: list[QuotaPoolDto],
    pool_meta: dict[str, tuple[int, str]],
) -> list[QuotaDetailDto]:
    """Generate per-model-family `QuotaDetailDto` items mapped to their quota pool."""
    if not quota_pools:
        return []

    details: list[QuotaDetailDto] = []
    # Pick one representative model per (pool, display_name) preferring 高 -> 中 -> first
    grouped: dict[tuple[str, str], list[ModelOptionDto]] = {}
    for m in models:
        if m.pool not in pool_meta:
            continue
        grouped.setdefault((m.pool, m.display_name), []).append(m)

    tier_rank = {"高": 0, "中": 1, "极高": 2, "低": 3, "标准": 4}
    for (pool_id, display_name), variants in grouped.items():
        variants_sorted = sorted(variants, key=lambda x: tier_rank.get(x.tier, 99))
        rep = variants_sorted[0]
        remaining_pct, reset_at = pool_meta[pool_id]
        details.append(
            QuotaDetailDto(
                model_id=rep.id,
                display_name=display_name,
                pool=pool_id,
                remaining_pct=remaining_pct,
                reset_at=reset_at,
            )
        )

    if not details:
        for pool in quota_pools:
            remaining_pct, reset_at = pool_meta.get(pool.id, (pool.five_hour_pct, ""))
            details.append(
                QuotaDetailDto(
                    model_id=pool.id,
                    display_name=pool.name,
                    pool=pool.id,
                    remaining_pct=remaining_pct,
                    reset_at=reset_at,
                )
            )

    return details


def build_heatmap_26w(
    daily_counts: dict[str, int],
    *,
    today: date | None = None,
) -> list[list[int]]:
    """Build an exact 26x7 matrix of non-negative ints (26 weeks ending this week, Mon..Sun)."""
    ref_today = today or datetime.now().date()
    this_monday = ref_today - timedelta(days=ref_today.weekday())
    start_monday = this_monday - timedelta(weeks=25)
    grid: list[list[int]] = [[0] * 7 for _ in range(26)]

    for day_str, count in daily_counts.items():
        if count <= 0:
            continue
        try:
            d = date.fromisoformat(day_str)
        except ValueError:
            continue
        delta_days = (d - start_monday).days
        if 0 <= delta_days < 182:
            week_idx = delta_days // 7
            day_idx = delta_days % 7
            grid[week_idx][day_idx] += int(count)

    return grid


async def _default_cli_runner(cmd: list[str], timeout: float = 15.0) -> tuple[int, str, str]:
    env = dict(os.environ)
    env.setdefault("PYTHONUTF8", "1")
    proc = await asyncio.create_subprocess_exec(
        *cmd,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
        env=env,
    )
    try:
        stdout_b, stderr_b = await asyncio.wait_for(proc.communicate(), timeout=timeout)
    except asyncio.TimeoutError:
        try:
            proc.kill()
        except ProcessLookupError:
            pass
        await proc.wait()
        return -1, "", "Command timed out"
    return (
        int(proc.returncode or 0),
        stdout_b.decode("utf-8", errors="replace"),
        stderr_b.decode("utf-8", errors="replace"),
    )


class UsageService:
    """Computes Dashboard quotas, models, 26-week activity heatmap, and aggregate stats."""

    def __init__(
        self,
        *,
        settings: BridgeSettings,
        session_repo: SessionRepository,
        event_repo: EventRepository,
        approval_repo: ApprovalRepository,
        workspace_registry: WorkspaceRegistry,
        desktop_reader: DesktopConversationReader,
        cache_ttl_seconds: float = 60.0,
        cli_runner: CliRunnerFn | None = None,
    ) -> None:
        self._settings = settings
        self._sessions = session_repo
        self._events = event_repo
        self._approvals = approval_repo
        self._workspaces = workspace_registry
        self._desktop_reader = desktop_reader
        self._cache_ttl = max(0.0, float(cache_ttl_seconds))
        self._cli_runner = cli_runner or _default_cli_runner

        self._cli_cache_lock = asyncio.Lock()
        self._cli_cache_ts: float = 0.0
        self._cached_pools: list[QuotaPoolDto] = []
        self._cached_details: list[QuotaDetailDto] = []
        self._cached_models: list[ModelOptionDto] = []
        self._cli_cache_populated: bool = False

    def invalidate_cache(self) -> None:
        self._cli_cache_populated = False
        self._cli_cache_ts = 0.0

    async def get_cli_quotas_and_models(
        self,
        *,
        now: datetime | None = None,
    ) -> tuple[list[QuotaPoolDto], list[QuotaDetailDto], list[ModelOptionDto]]:
        """Fetch `agy usage` & `agy models` with 60s caching and graceful fallback."""
        async with self._cli_cache_lock:
            mono_now = time.monotonic()
            if (
                self._cli_cache_populated
                and self._cache_ttl > 0.0
                and (mono_now - self._cli_cache_ts) < self._cache_ttl
            ):
                return (
                    list(self._cached_pools),
                    list(self._cached_details),
                    list(self._cached_models),
                )

            fallback_models = build_fallback_models(self._settings.sdk.model_map)

            # In mock mode (without a custom cli_runner override), skip spawning `agy`
            if self._settings.sdk.adapter == "mock" and self._cli_runner is _default_cli_runner:
                self._cached_pools = []
                self._cached_details = []
                self._cached_models = fallback_models
                self._cli_cache_ts = time.monotonic()
                self._cli_cache_populated = True
                return [], [], list(fallback_models)

            try:
                agy_bin = (
                    "agy"
                    if self._cli_runner is not _default_cli_runner
                    else discover_agy_binary(self._settings.sdk.agy_bin)
                )
            except Exception as exc:
                logger.warning("agy binary unavailable for dashboard telemetry: %s", exc)
                self._cached_pools = []
                self._cached_details = []
                self._cached_models = fallback_models
                self._cli_cache_ts = time.monotonic()
                self._cli_cache_populated = True
                return [], [], list(fallback_models)

            pools: list[QuotaPoolDto] = []
            pool_meta: dict[str, tuple[int, str]] = {}
            models: list[ModelOptionDto] = []

            try:
                usage_res, models_res = await asyncio.gather(
                    self._cli_runner([agy_bin, "usage"]),
                    self._cli_runner([agy_bin, "models"]),
                    return_exceptions=True,
                )
            except Exception as exc:
                logger.warning("Dashboard CLI invocation failed: %s", exc)
                usage_res, models_res = exc, exc

            if isinstance(usage_res, tuple) and usage_res[0] == 0 and usage_res[1].strip():
                pools, pool_meta = parse_agy_usage(usage_res[1], now=now)
            elif self._cli_cache_populated:
                pools = list(self._cached_pools)

            if isinstance(models_res, tuple) and models_res[0] == 0 and models_res[1].strip():
                models = parse_agy_models(models_res[1])
            if not models:
                models = list(self._cached_models) if self._cached_models else fallback_models

            details = build_quota_details(models, pools, pool_meta) if pool_meta else (
                list(self._cached_details) if self._cli_cache_populated and pools else []
            )

            self._cached_pools = pools
            self._cached_details = details
            self._cached_models = models
            self._cli_cache_ts = time.monotonic()
            self._cli_cache_populated = True
            return list(pools), list(details), list(models)

    async def build_dashboard(
        self,
        *,
        adapter_label: str,
        active_runs: int,
        time_range: DashboardRange = "all",
        workspace_id: str | None = None,
        include_archived: bool = False,
        now: datetime | None = None,
    ) -> DashboardResponse:
        """Assemble the full `DashboardResponse` matching the shared Android/Bridge contract."""
        if workspace_id:
            # Validate workspace_id (raises 404 WORKSPACE_NOT_FOUND if unknown)
            self._workspaces.get(workspace_id)

        ref_now = (now or datetime.now(timezone.utc)).astimezone(timezone.utc)
        cutoff_dt: datetime | None = None
        if time_range == "7d":
            cutoff_dt = ref_now - timedelta(days=7)
        elif time_range == "30d":
            cutoff_dt = ref_now - timedelta(days=30)
        cutoff_ts = int(cutoff_dt.timestamp()) if cutoff_dt is not None else None
        cutoff_iso = (
            cutoff_dt.isoformat(timespec="milliseconds").replace("+00:00", "Z")
            if cutoff_dt is not None
            else None
        )

        pools, details, models = await self.get_cli_quotas_and_models(now=ref_now)
        pending_approvals = await self._approvals.count_pending()

        # Build workspace path lookup for matching desktop conversations
        ws_id_by_norm_root: dict[str, str] = {}
        for ws in self._workspaces.list_workspaces():
            try:
                norm_root = normalize_acp_path(ws.root_path.resolve(strict=True))
            except OSError:
                norm_root = normalize_acp_path(ws.root_path)
            ws_id_by_norm_root[norm_root] = ws.id

        # 1. Gather local Desktop Antigravity conversation telemetry (offload SQLite reads)
        desktop_convs = await asyncio.to_thread(
            self._desktop_reader.list_conversations,
            include_workers=True,
            include_archived=include_archived,
        )

        daily_counts: Counter[str] = Counter()
        active_day_set: set[str] = set()
        session_count = 0
        model_calls = 0
        total_input_tokens = 0
        total_cached_tokens = 0
        total_output_tokens = 0
        counted_desktop_ids: set[str] = set()

        for conv in desktop_convs:
            matched_ws = match_workspace_id(conv.workspace_path, ws_id_by_norm_root)
            if workspace_id is not None and matched_ws != workspace_id:
                continue

            # Filter call/token records by range cutoff
            if cutoff_ts is not None:
                conv_updated_dt = _parse_iso_utc(conv.updated_at)
                conv_in_range = (
                    conv_updated_dt is not None and conv_updated_dt >= cutoff_dt  # type: ignore[operator]
                )
                filtered_records = [
                    r for r in conv.call_token_records if r[0] >= cutoff_ts
                ]
                filtered_calls = [ts for ts in conv.call_timestamps if ts >= cutoff_ts]
                if not conv_in_range and not filtered_records and not filtered_calls:
                    continue

                if not conv.is_worker:
                    session_count += 1
                    counted_desktop_ids.add(conv.conversation_id)

                if filtered_records:
                    model_calls += len(filtered_records)
                    for gts, in_t, c_t, out_t in filtered_records:
                        total_input_tokens += in_t
                        total_cached_tokens += c_t
                        total_output_tokens += out_t
                        day_str = (
                            datetime.fromtimestamp(gts, tz=timezone.utc)
                            .astimezone()
                            .date()
                            .isoformat()
                        )
                        daily_counts[day_str] += 1
                        active_day_set.add(day_str)
                elif filtered_calls:
                    model_calls += len(filtered_calls)
                    for gts in filtered_calls:
                        day_str = (
                            datetime.fromtimestamp(gts, tz=timezone.utc)
                            .astimezone()
                            .date()
                            .isoformat()
                        )
                        daily_counts[day_str] += 1
                        active_day_set.add(day_str)
                elif conv_in_range and conv_updated_dt is not None:
                    day_str = conv_updated_dt.astimezone().date().isoformat()
                    daily_counts[day_str] += 1
                    active_day_set.add(day_str)
            else:
                if not conv.is_worker:
                    session_count += 1
                    counted_desktop_ids.add(conv.conversation_id)
                model_calls += conv.model_calls
                total_input_tokens += conv.input_tokens
                total_cached_tokens += conv.cached_tokens
                total_output_tokens += conv.output_tokens
                for day_str, cnt in conv.daily_activity.items():
                    if cnt > 0:
                        daily_counts[day_str] += cnt
                        active_day_set.add(day_str)

        # 2. Merge Bridge SQLite sessions & events (excluding mirrored desktop rows to avoid double counting)
        bridge_sessions = await self._sessions.list_all_for_stats(
            workspace_id=workspace_id,
            include_archived=include_archived,
        )
        for ses in bridge_sessions:
            if ses.source == "desktop" or ses.sdk_conversation_id in counted_desktop_ids:
                continue
            ses_updated = _parse_iso_utc(ses.updated_at)
            if cutoff_dt is not None and (ses_updated is None or ses_updated < cutoff_dt):
                continue
            session_count += 1
            if ses_updated is not None:
                day_str = ses_updated.astimezone().date().isoformat()
                active_day_set.add(day_str)

        bridge_events = await self._events.list_activity_for_stats(
            workspace_id=workspace_id,
            include_archived=include_archived,
            since_iso=cutoff_iso,
            exclude_sources=("desktop",),
        )
        for ev in bridge_events:
            if ev.get("sdk_conversation_id") in counted_desktop_ids:
                continue
            ev_dt = _parse_iso_utc(str(ev.get("timestamp") or ""))
            day_str = ev_dt.astimezone().date().isoformat() if ev_dt else None
            ev_type = str(ev.get("type") or "")
            if ev_type == "run_started":
                model_calls += 1
                if day_str:
                    daily_counts[day_str] += 1
                    active_day_set.add(day_str)
            elif ev_type == "user_message":
                if day_str:
                    active_day_set.add(day_str)
                try:
                    payload = json.loads(str(ev.get("payload_json") or "{}"))
                    txt = str(payload.get("text") or "")
                    if txt:
                        total_input_tokens += max(1, len(txt) // 4)
                except json.JSONDecodeError:
                    pass
            elif ev_type == "block_finished":
                try:
                    payload = json.loads(str(ev.get("payload_json") or "{}"))
                    content = str(payload.get("content") or "")
                    if content:
                        total_output_tokens += max(1, len(content) // 4)
                except json.JSONDecodeError:
                    pass

        total_tokens = total_input_tokens + total_cached_tokens + total_output_tokens
        denom = total_input_tokens + total_cached_tokens
        cache_hit_pct = (
            max(0, min(100, int(round(100.0 * total_cached_tokens / denom))))
            if denom > 0
            else 0
        )
        hp_books = max(0, int(round(total_tokens / 100_000)))

        heatmap_26w = build_heatmap_26w(
            dict(daily_counts),
            today=ref_now.astimezone().date(),
        )

        default_model = self._settings.sdk.model_map.get(
            self._settings.sdk.default_model,
            self._settings.sdk.default_model,
        )
        network_mode = (
            "局域网直连 · TLS 加密"
            if self._settings.tls.enabled
            else "局域网直连"
        )

        return DashboardResponse(
            host_name=self._settings.host_name,
            adapter=adapter_label,
            online=True,
            network_mode=network_mode,
            active_runs=active_runs,
            pending_approvals=pending_approvals,
            default_model=default_model,
            quota_pools=pools,
            quota_details=details,
            models=models,
            heatmap_26w=heatmap_26w,
            stats=DashboardStatsDto(
                session_count=session_count,
                model_calls=model_calls,
                total_tokens=total_tokens,
                active_days=len(active_day_set),
                cache_hit_pct=cache_hit_pct,
                hp_books=hp_books,
            ),
        )
