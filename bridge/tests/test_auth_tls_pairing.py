"""Tests for TLS ECDSA P-256 cert generation, health, pairing, rate limits, auth, and CORS."""

from __future__ import annotations

import datetime
import hashlib
import re

import pytest
from cryptography import x509
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi.testclient import TestClient
from pydantic import ValidationError
from starlette.websockets import WebSocketDisconnect

from agy_bridge.app import create_app
from agy_bridge.auth.tls import compute_cert_sha256, ensure_tls_certificate
from agy_bridge.auth.token import hash_token
from agy_bridge.config import BridgeSettings
from tests.conftest import make_test_settings, pair_and_get_headers


def test_tls_ecdsa_p256_cert_generation_and_fingerprint(tmp_path):
    cert_path = tmp_path / "cert.pem"
    key_path = tmp_path / "key.pem"

    mat1 = ensure_tls_certificate(cert_path, key_path, host_name="My-PC")
    assert cert_path.exists()
    assert key_path.exists()
    assert re.fullmatch(r"sha256:[0-9a-f]{64}", mat1.cert_sha256)

    cert = x509.load_pem_x509_certificate(cert_path.read_bytes())
    pub = cert.public_key()
    assert isinstance(pub, ec.EllipticCurvePublicKey)
    assert isinstance(pub.curve, ec.SECP256R1)

    expected = "sha256:" + hashlib.sha256(cert.public_bytes(serialization.Encoding.DER)).hexdigest().lower()
    assert mat1.cert_sha256 == expected
    assert compute_cert_sha256(cert_path.read_bytes()) == expected

    # Second call reuses existing cert/key without regenerating
    mat2 = ensure_tls_certificate(cert_path, key_path, host_name="My-PC")
    assert mat2.cert_sha256 == mat1.cert_sha256


def test_health_and_qr_payload_and_cors_hardening(bridge_client):
    client, app = bridge_client
    resp = client.get("/api/v1/health")
    assert resp.status_code == 200
    data = resp.json()
    assert data["status"] == "ok"
    assert data["host_name"] == "Test-PC"
    assert data["sdk_status"] == "mock"
    assert data["cert_sha256"].startswith("sha256:")
    assert len(data["cert_sha256"]) == len("sha256:") + 64

    qr = app.state.runtime.pairing_manager.current_qr_payload().model_dump()
    assert qr["v"] == 1
    assert qr["host_name"] == "Test-PC"
    assert all(ep.startswith("https://") for ep in qr["endpoints"])
    assert qr["cert_sha256"] == data["cert_sha256"]
    assert qr["pair_code"]
    assert qr["expires_at"].endswith("Z")

    # Wildcard CORS is forbidden at config validation time and absent in headers
    assert "access-control-allow-origin" not in {k.lower() for k in resp.headers.keys()}
    with pytest.raises(ValidationError):
        BridgeSettings(cors_allowed_origins=["*"])


def test_pairing_success_one_time_use_and_hashed_token_storage(bridge_client):
    client, app = bridge_client
    qr = app.state.runtime.pairing_manager.current_qr_payload()

    r1 = client.post(
        "/api/v1/pair",
        json={"pair_code": qr.pair_code, "device_name": "Pixel 9", "platform": "android"},
    )
    assert r1.status_code == 200
    body = r1.json()
    assert body["device_id"].startswith("dev_")
    assert body["access_token"].startswith("agy_tok_live_")
    assert body["host_name"] == "Test-PC"

    # Re-using the same pair code immediately fails with 401 PAIR_CODE_INVALID
    r2 = client.post(
        "/api/v1/pair",
        json={"pair_code": qr.pair_code, "device_name": "Other Phone", "platform": "android"},
    )
    assert r2.status_code == 401
    assert r2.json()["error"]["code"] == "PAIR_CODE_INVALID"

    # Verify token is stored ONLY as SHA-256 hash in SQLite (never plaintext)
    import sqlite3

    conn = sqlite3.connect(app.state.runtime.settings.resolved_db_path)
    row = conn.execute("SELECT token_hash FROM devices WHERE id = ?", (body["device_id"],)).fetchone()
    conn.close()
    assert row is not None
    assert row[0] == hash_token(body["access_token"])
    assert row[0] != body["access_token"]


def test_pairing_five_failures_invalidate_code(tmp_path):
    # Raise per-IP rate limit above 5 so we specifically verify 5-failure code invalidation
    settings = make_test_settings(tmp_path, rate_limit_per_minute=20, max_failed_attempts=5)
    app = create_app(settings)
    with TestClient(app) as client:
        real_code = app.state.runtime.pairing_manager.current_qr_payload().pair_code
        for i in range(5):
            r = client.post(
                "/api/v1/pair",
                json={"pair_code": "AAAA-BBBB-CCCC", "device_name": f"Bad {i}", "platform": "android"},
            )
            assert r.status_code == 401
            assert r.json()["error"]["code"] == "PAIR_CODE_INVALID"

        # 6th attempt using the REAL code must still fail because code was invalidated after 5 fails
        r_real = client.post(
            "/api/v1/pair",
            json={"pair_code": real_code, "device_name": "Legit", "platform": "android"},
        )
        assert r_real.status_code == 401
        assert r_real.json()["error"]["code"] == "PAIR_CODE_INVALID"


def test_pairing_rate_limit_and_expiry(tmp_path):
    settings = make_test_settings(tmp_path, rate_limit_per_minute=5, max_failed_attempts=10)
    app = create_app(settings)
    with TestClient(app) as client:
        for _ in range(5):
            r = client.post(
                "/api/v1/pair",
                json={"pair_code": "ZZZZ-YYYY-XXXX", "device_name": "Bot", "platform": "android"},
            )
            assert r.status_code == 401

        r_limited = client.post(
            "/api/v1/pair",
            json={"pair_code": "ZZZZ-YYYY-XXXX", "device_name": "Bot", "platform": "android"},
        )
        assert r_limited.status_code == 429
        assert r_limited.json()["error"]["code"] == "PAIR_RATE_LIMITED"

    # Test 410 PAIR_CODE_EXPIRED
    settings2 = make_test_settings(tmp_path / "exp", rate_limit_per_minute=10)
    app2 = create_app(settings2)
    with TestClient(app2) as client2:
        active = app2.state.runtime.pairing_manager.active_code
        assert active is not None
        active.expires_at = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(seconds=5)
        r_exp = client2.post(
            "/api/v1/pair",
            json={"pair_code": active.code, "device_name": "Late", "platform": "android"},
        )
        assert r_exp.status_code == 410
        assert r_exp.json()["error"]["code"] == "PAIR_CODE_EXPIRED"


def test_auth_rejection_and_device_revocation(bridge_client):
    client, app = bridge_client

    # Missing header -> 401
    r = client.get("/api/v1/workspaces")
    assert r.status_code == 401
    assert r.json()["error"]["code"] == "UNAUTHORIZED"

    # Bad bearer -> 401
    r_bad = client.get("/api/v1/workspaces", headers={"Authorization": "Bearer fake_token"})
    assert r_bad.status_code == 401
    assert r_bad.json()["error"]["code"] == "UNAUTHORIZED"

    # WS without Authorization header -> rejected
    with pytest.raises((WebSocketDisconnect, Exception)):
        with client.websocket_connect("/ws/v1/stream"):
            pass

    # Pair, verify access works, then revoke and verify access denied
    headers, device_id = pair_and_get_headers(client, app)
    assert client.get("/api/v1/workspaces", headers=headers).status_code == 200

    import asyncio

    revoked = asyncio.run(app.state.runtime.token_service.revoke_device(device_id))
    assert revoked is True
    assert client.get("/api/v1/workspaces", headers=headers).status_code == 401
