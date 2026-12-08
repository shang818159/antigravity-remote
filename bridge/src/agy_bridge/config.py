"""Configuration loading and validation for agy-bridge."""

from __future__ import annotations

import os
import socket
from pathlib import Path
from typing import Literal

import yaml
from pydantic import BaseModel, Field, field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


DEFAULT_READONLY_TOOLS: tuple[str, ...] = (
    "view_file",
    "read_file",
    "list_dir",
    "find_by_name",
    "grep_search",
    "view_file_outline",
    "view_code_item",
    "command_status",
)


class TlsConfig(BaseModel):
    enabled: bool = True
    cert_path: Path = Path("./data/bridge_cert.pem")
    key_path: Path = Path("./data/bridge_key.pem")
    extra_san_ips: list[str] = Field(default_factory=list)
    extra_san_dns: list[str] = Field(default_factory=list)


class PairingConfig(BaseModel):
    ttl_seconds: int = Field(default=300, ge=30, le=3600)
    max_failed_attempts: int = Field(default=5, ge=1, le=20)
    rate_limit_per_minute: int = Field(default=5, ge=1, le=60)


class ApprovalConfig(BaseModel):
    timeout_seconds: int = Field(default=300, ge=5, le=3600)
    readonly_tool_allowlist: list[str] = Field(
        default_factory=lambda: list(DEFAULT_READONLY_TOOLS)
    )


class LimitsConfig(BaseModel):
    git_diff_max_bytes: int = Field(default=131_072, ge=1024, le=262_144)
    tool_args_max_bytes: int = Field(default=4_096, ge=256, le=65_536)
    tool_output_max_bytes: int = Field(default=16_384, ge=256, le=131_072)
    ws_replay_limit: int = Field(default=200, ge=1, le=1000)


class SdkConfig(BaseModel):
    adapter: Literal["sdk", "mock", "agy_acp"] = "sdk"
    agy_bin: str | None = None
    default_model: str = "pro"
    enable_sandbox: bool = True
    save_dir: Path = Path("./data/sdk_sessions")
    model_map: dict[str, str] = Field(
        default_factory=lambda: {
            "pro": "gemini-2.5-pro",
            "flash": "gemini-2.5-flash",
        }
    )


class WorkspaceConfig(BaseModel):
    id: str
    name: str
    root_path: Path


class BridgeSettings(BaseSettings):
    model_config = SettingsConfigDict(
        env_prefix="AGY_BRIDGE_",
        env_nested_delimiter="__",
        extra="ignore",
    )

    host_name: str = Field(default_factory=socket.gethostname)
    bind_host: str = "0.0.0.0"
    port: int = Field(default=8765, ge=1, le=65535)
    data_dir: Path = Path("./data")
    db_path: Path | None = None
    desktop_antigravity_dir: Path | None = None
    desktop_control_enabled: bool = True
    desktop_poll_interval_seconds: float = Field(default=1.2, ge=0.05, le=30.0)

    tls: TlsConfig = Field(default_factory=TlsConfig)
    advertised_endpoints: list[str] = Field(default_factory=list)
    cors_allowed_origins: list[str] = Field(default_factory=list)
    pairing: PairingConfig = Field(default_factory=PairingConfig)
    approval: ApprovalConfig = Field(default_factory=ApprovalConfig)
    limits: LimitsConfig = Field(default_factory=LimitsConfig)
    sdk: SdkConfig = Field(default_factory=SdkConfig)
    workspaces: list[WorkspaceConfig] = Field(default_factory=list)

    @field_validator("cors_allowed_origins")
    @classmethod
    def forbid_wildcard_cors(cls, origins: list[str]) -> list[str]:
        for origin in origins:
            if origin.strip() == "*":
                raise ValueError("Wildcard CORS origin '*' is forbidden by protocol v1.1")
        return origins

    @property
    def resolved_db_path(self) -> Path:
        if self.db_path is not None:
            return self.db_path
        return self.data_dir / "bridge.db"


def load_settings(config_path: str | Path | None = None) -> BridgeSettings:
    """Load BridgeSettings from YAML file (if present) merged with env overrides."""
    path_str = str(config_path) if config_path is not None else os.environ.get("AGY_BRIDGE_CONFIG")
    raw: dict = {}
    base_dir = Path.cwd()
    if path_str:
        cfg_file = Path(path_str)
        if cfg_file.exists():
            base_dir = cfg_file.resolve().parent
            with cfg_file.open("r", encoding="utf-8") as fh:
                loaded = yaml.safe_load(fh)
                if isinstance(loaded, dict):
                    raw = loaded

    settings = BridgeSettings(**raw)

    # Resolve relative data/cert/save paths relative to config file directory when loaded from file
    if not settings.data_dir.is_absolute():
        settings.data_dir = (base_dir / settings.data_dir).resolve()
    if settings.db_path is not None and not settings.db_path.is_absolute():
        settings.db_path = (base_dir / settings.db_path).resolve()
    if (
        settings.desktop_antigravity_dir is not None
        and not settings.desktop_antigravity_dir.is_absolute()
    ):
        settings.desktop_antigravity_dir = (
            base_dir / settings.desktop_antigravity_dir
        ).resolve()
    if not settings.tls.cert_path.is_absolute():
        settings.tls.cert_path = (base_dir / settings.tls.cert_path).resolve()
    if not settings.tls.key_path.is_absolute():
        settings.tls.key_path = (base_dir / settings.tls.key_path).resolve()
    if not settings.sdk.save_dir.is_absolute():
        settings.sdk.save_dir = (base_dir / settings.sdk.save_dir).resolve()
    for ws in settings.workspaces:
        if not ws.root_path.is_absolute():
            ws.root_path = (base_dir / ws.root_path).resolve()

    return settings
