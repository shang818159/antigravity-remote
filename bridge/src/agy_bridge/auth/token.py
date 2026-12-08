"""Bearer token generation, SHA-256 hashing, and verification."""

from __future__ import annotations

import hashlib
import secrets
import uuid

from agy_bridge.schemas.common import BridgeError, ErrorCode
from agy_bridge.storage.repositories import DeviceRecord, DeviceRepository


def generate_device_id() -> str:
    return f"dev_{uuid.uuid4().hex[:16]}"


def generate_access_token() -> str:
    return f"agy_tok_live_{secrets.token_urlsafe(32)}"


def hash_token(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def extract_bearer_token(authorization_header: str | None) -> str:
    if not authorization_header:
        raise BridgeError(401, ErrorCode.UNAUTHORIZED, "Missing Authorization header")
    parts = authorization_header.strip().split(" ", 1)
    if len(parts) != 2 or parts[0].lower() != "bearer" or not parts[1].strip():
        raise BridgeError(
            401,
            ErrorCode.UNAUTHORIZED,
            "Invalid Authorization header format; expected Bearer <token>",
        )
    return parts[1].strip()


class TokenService:
    def __init__(self, device_repo: DeviceRepository) -> None:
        self._devices = device_repo

    async def issue_device_token(
        self,
        *,
        device_name: str,
        platform: str,
    ) -> tuple[DeviceRecord, str]:
        device_id = generate_device_id()
        plaintext_token = generate_access_token()
        token_hash = hash_token(plaintext_token)
        record = await self._devices.create(
            device_id=device_id,
            name=device_name,
            platform=platform,
            token_hash=token_hash,
        )
        return record, plaintext_token

    async def verify_authorization(self, authorization_header: str | None) -> DeviceRecord:
        token = extract_bearer_token(authorization_header)
        device = await self._devices.get_active_by_token_hash(hash_token(token))
        if device is None:
            raise BridgeError(401, ErrorCode.UNAUTHORIZED, "Invalid or revoked access token")
        return device

    async def revoke_device(self, device_id: str) -> bool:
        return await self._devices.revoke(device_id)
