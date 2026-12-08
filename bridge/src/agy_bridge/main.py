"""CLI entrypoint for agy-bridge: serve HTTPS/WSS, render pairing QR, and revoke device tokens."""

from __future__ import annotations

import argparse
import asyncio
import json
import sys
from pathlib import Path

import uvicorn

from agy_bridge.app import create_app
from agy_bridge.auth.pairing import PairingManager, render_qr_ascii
from agy_bridge.auth.tls import discover_endpoints, ensure_tls_certificate
from agy_bridge.config import BridgeSettings, load_settings
from agy_bridge.storage.db import Database
from agy_bridge.storage.repositories import DeviceRepository
from agy_bridge.updater import UpdaterError, format_update_report, run_update


def _print_pairing_banner(settings: BridgeSettings, pairing: PairingManager) -> None:
    payload = pairing.current_qr_payload()
    qr_art = render_qr_ascii(payload)
    print("\n=== Antigravity Remote Bridge Pairing ===")
    print(f"Host:       {payload.host_name}")
    print(f"Endpoints:  {', '.join(payload.endpoints)}")
    print(f"Cert Pin:   {payload.cert_sha256}")
    print(f"Pair Code:  {payload.pair_code}")
    print(f"Expires At: {payload.expires_at}")
    print("\nScan QR in Antigravity Remote (or paste JSON below):\n")
    print(qr_art)
    print(json.dumps(payload.model_dump(), indent=2))
    print("=========================================\n")


def _cmd_serve(config_path: str | None) -> int:
    settings = load_settings(config_path)
    app = create_app(settings, issue_initial_pair_code=True)
    runtime = app.state.runtime
    _print_pairing_banner(settings, runtime.pairing_manager)

    ssl_kwargs: dict[str, str] = {}
    if runtime.tls is not None:
        ssl_kwargs["ssl_certfile"] = str(runtime.tls.cert_path)
        ssl_kwargs["ssl_keyfile"] = str(runtime.tls.key_path)

    # Uvicorn WebSocket transport heartbeat aligned with protocol v1.1 Section 6.2 (25s ping / 10s timeout)
    uvicorn.run(
        app,
        host=settings.bind_host,
        port=settings.port,
        ws_ping_interval=25.0,
        ws_ping_timeout=10.0,
        **ssl_kwargs,
    )
    return 0


def _cmd_pair_code(config_path: str | None) -> int:
    settings = load_settings(config_path)
    tls = ensure_tls_certificate(
        settings.tls.cert_path,
        settings.tls.key_path,
        host_name=settings.host_name,
        extra_san_ips=settings.tls.extra_san_ips,
        extra_san_dns=settings.tls.extra_san_dns,
    )
    endpoints = discover_endpoints(settings.port, settings.advertised_endpoints)
    pairing = PairingManager(
        host_name=settings.host_name,
        endpoints=endpoints,
        cert_sha256=tls.cert_sha256,
        ttl_seconds=settings.pairing.ttl_seconds,
        max_failed_attempts=settings.pairing.max_failed_attempts,
        rate_limit_per_minute=settings.pairing.rate_limit_per_minute,
    )
    pairing.issue_new_code()
    _print_pairing_banner(settings, pairing)
    return 0


async def _revoke_async(db_path: Path, device_id: str) -> bool:
    db = Database(db_path)
    await db.connect()
    try:
        repo = DeviceRepository(db)
        return await repo.revoke(device_id)
    finally:
        await db.close()


async def _list_devices_async(db_path: Path) -> None:
    db = Database(db_path)
    await db.connect()
    try:
        repo = DeviceRepository(db)
        devices = await repo.list_all()
        if not devices:
            print("No paired devices found.")
            return
        for d in devices:
            status = f"REVOKED ({d.revoked_at})" if d.revoked_at else "ACTIVE"
            print(f"{d.id}  {d.name} ({d.platform})  created={d.created_at}  status={status}")
    finally:
        await db.close()


def cli(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="agy-bridge", description="Antigravity Remote PC Bridge")
    sub = parser.add_subparsers(dest="command")

    p_serve = sub.add_parser("serve", help="Start the HTTPS/WSS bridge server")
    p_serve.add_argument("--config", "-c", default=None, help="Path to config.yaml")

    p_pair = sub.add_parser("pair-code", help="Generate and print a standalone pairing QR payload")
    p_pair.add_argument("--config", "-c", default=None, help="Path to config.yaml")

    p_revoke = sub.add_parser("revoke", help="Revoke a paired device token locally")
    p_revoke.add_argument("device_id", help="Device ID (e.g. dev_...)")
    p_revoke.add_argument("--config", "-c", default=None, help="Path to config.yaml")

    p_devices = sub.add_parser("devices", help="List paired devices stored in SQLite")
    p_devices.add_argument("--config", "-c", default=None, help="Path to config.yaml")

    p_update = sub.add_parser("update", help="Check for or install PC Bridge updates via Git")
    p_update.add_argument(
        "--check",
        action="store_true",
        help="Fetch remote refs and report update availability without modifying files",
    )
    p_update.add_argument(
        "--skip-install",
        action="store_true",
        help="Skip running `pip install --no-build-isolation -e <bridge_dir>` after pulling",
    )

    args = parser.parse_args(argv)
    cmd = args.command or "serve"
    cfg = getattr(args, "config", None)

    if cmd == "serve":
        return _cmd_serve(cfg)
    if cmd == "pair-code":
        return _cmd_pair_code(cfg)
    if cmd == "revoke":
        settings = load_settings(cfg)
        revoked = asyncio.run(_revoke_async(settings.resolved_db_path, args.device_id))
        if revoked:
            print(f"Revoked device: {args.device_id}")
            return 0
        print(f"Device not found or already revoked: {args.device_id}", file=sys.stderr)
        return 1
    if cmd == "devices":
        settings = load_settings(cfg)
        asyncio.run(_list_devices_async(settings.resolved_db_path))
        return 0
    if cmd == "update":
        try:
            report = run_update(
                check_only=bool(args.check),
                skip_install=bool(args.skip_install),
            )
        except UpdaterError as exc:
            print(f"Update error: {exc}", file=sys.stderr)
            return 1
        print(format_update_report(report))
        return 0
    return 0


if __name__ == "__main__":
    raise SystemExit(cli())
