"""One-time pairing code lifecycle, anti-brute-force rate limiting, and QR rendering."""

from __future__ import annotations

import asyncio
import datetime
import io
import secrets
import time
from collections import deque
from dataclasses import dataclass

import qrcode

from agy_bridge.schemas.common import BridgeError, ErrorCode
from agy_bridge.schemas.rest import PairingQrPayload


PAIR_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"


def generate_pair_code() -> str:
    """Generate a human-readable high-entropy pairing code like A7K9-M2P4-X8Q1."""
    groups = ["".join(secrets.choice(PAIR_ALPHABET) for _ in range(4)) for _ in range(3)]
    return "-".join(groups)


@dataclass
class ActivePairCode:
    code: str
    expires_at: datetime.datetime
    failed_attempts: int = 0
    used: bool = False
    invalidated: bool = False

    @property
    def expires_at_iso(self) -> str:
        return self.expires_at.isoformat(timespec="seconds").replace("+00:00", "Z")


class PairingManager:
    """Manages one-time pairing codes with IP rate limiting and 5-failure invalidation."""

    def __init__(
        self,
        *,
        host_name: str,
        endpoints: list[str],
        cert_sha256: str,
        ttl_seconds: int = 300,
        max_failed_attempts: int = 5,
        rate_limit_per_minute: int = 5,
    ) -> None:
        self.host_name = host_name
        self.endpoints = list(endpoints)
        self.cert_sha256 = cert_sha256
        self.ttl_seconds = ttl_seconds
        self.max_failed_attempts = max_failed_attempts
        self.rate_limit_per_minute = rate_limit_per_minute

        self._lock = asyncio.Lock()
        self._active: ActivePairCode | None = None
        self._ip_requests: dict[str, deque[float]] = {}

    def issue_new_code(self) -> PairingQrPayload:
        """Create a fresh one-time pairing code and return the v1.1 QR payload."""
        now = datetime.datetime.now(datetime.timezone.utc)
        expires_at = now + datetime.timedelta(seconds=self.ttl_seconds)
        code = generate_pair_code()
        self._active = ActivePairCode(code=code, expires_at=expires_at)
        return self.current_qr_payload()

    def current_qr_payload(self) -> PairingQrPayload:
        if self._active is None:
            return self.issue_new_code()
        return PairingQrPayload(
            v=1,
            host_name=self.host_name,
            endpoints=self.endpoints,
            cert_sha256=self.cert_sha256,
            pair_code=self._active.code,
            expires_at=self._active.expires_at_iso,
        )

    @property
    def active_code(self) -> ActivePairCode | None:
        return self._active

    def _check_rate_limit(self, client_ip: str) -> None:
        now = time.monotonic()
        window_start = now - 60.0
        bucket = self._ip_requests.setdefault(client_ip, deque())
        while bucket and bucket[0] < window_start:
            bucket.popleft()
        if len(bucket) >= self.rate_limit_per_minute:
            raise BridgeError(
                429,
                ErrorCode.PAIR_RATE_LIMITED,
                "Too many pairing attempts from this IP; please wait a minute",
                {"limit_per_minute": self.rate_limit_per_minute},
            )
        bucket.append(now)

    async def verify_and_consume(self, pair_code: str, *, client_ip: str) -> None:
        """Validate pair_code atomically, enforcing IP rate limits, TTL, and 5-failure invalidation."""
        async with self._lock:
            self._check_rate_limit(client_ip)

            active = self._active
            if active is None:
                raise BridgeError(
                    401,
                    ErrorCode.PAIR_CODE_INVALID,
                    "No active pairing code available; generate one on the PC host",
                )

            now = datetime.datetime.now(datetime.timezone.utc)
            if now > active.expires_at:
                active.invalidated = True
                raise BridgeError(
                    410,
                    ErrorCode.PAIR_CODE_EXPIRED,
                    "Pairing code has expired; generate a new code on the PC host",
                )

            if active.used or active.invalidated:
                raise BridgeError(
                    401,
                    ErrorCode.PAIR_CODE_INVALID,
                    "Pairing code has already been used or invalidated",
                )

            submitted = pair_code.strip().upper()
            if not secrets.compare_digest(submitted, active.code):
                active.failed_attempts += 1
                remaining = max(0, self.max_failed_attempts - active.failed_attempts)
                if active.failed_attempts >= self.max_failed_attempts:
                    active.invalidated = True
                raise BridgeError(
                    401,
                    ErrorCode.PAIR_CODE_INVALID,
                    "Invalid pairing code",
                    {"remaining_attempts": remaining},
                )

            # Valid one-time code -> mark consumed immediately
            active.used = True
            active.invalidated = True


def render_qr_ascii(payload: PairingQrPayload) -> str:
    """Render the PairingQrPayload JSON as an ASCII QR code for terminal output."""
    qr = qrcode.QRCode(border=1)
    qr.add_data(payload.model_dump_json())
    qr.make(fit=True)
    buf = io.StringIO()
    qr.print_ascii(out=buf, invert=True)
    return buf.getvalue()
