"""Self-signed ECDSA P-256 TLS certificate generation and SHA-256 fingerprint pinning."""

from __future__ import annotations

import datetime
import hashlib
import ipaddress
import os
import socket
from dataclasses import dataclass
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import ExtendedKeyUsageOID, NameOID


TAILSCALE_CGNAT = ipaddress.IPv4Network("100.64.0.0/10")


@dataclass(slots=True)
class TlsMaterial:
    cert_path: Path
    key_path: Path
    cert_sha256: str  # Format: "sha256:<64 lowercase hex>"


def compute_cert_sha256(cert_pem_bytes: bytes) -> str:
    """Compute leaf certificate SHA-256 fingerprint over DER bytes (`sha256:<hex>`)."""
    cert = x509.load_pem_x509_certificate(cert_pem_bytes)
    der = cert.public_bytes(serialization.Encoding.DER)
    digest = hashlib.sha256(der).hexdigest().lower()
    return f"sha256:{digest}"


def detect_local_ipv4_addresses() -> list[str]:
    """Detect local non-loopback IPv4 addresses, prioritizing Tailscale (100.64.0.0/10) before LAN."""
    found: set[str] = set()

    # Best-effort primary outbound interface IP
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("8.8.8.8", 80))
            ip = s.getsockname()[0]
            if ip and not ip.startswith("127."):
                found.add(ip)
    except OSError:
        pass

    # Hostname resolution for additional interfaces (including Tailscale virtual adapter)
    try:
        hostname = socket.gethostname()
        for info in socket.getaddrinfo(hostname, None, socket.AF_INET):
            ip = info[4][0]
            if ip and not ip.startswith("127.") and not ip.startswith("169.254."):
                found.add(ip)
    except OSError:
        pass

    tailscale_ips: list[str] = []
    lan_ips: list[str] = []
    for ip_str in sorted(found):
        try:
            addr = ipaddress.IPv4Address(ip_str)
        except ValueError:
            continue
        if addr in TAILSCALE_CGNAT:
            tailscale_ips.append(ip_str)
        else:
            lan_ips.append(ip_str)

    return tailscale_ips + lan_ips


def discover_endpoints(port: int, advertised_endpoints: list[str] | None = None) -> list[str]:
    """Build prioritized HTTPS endpoint list for the pairing QR payload."""
    if advertised_endpoints:
        cleaned: list[str] = []
        for ep in advertised_endpoints:
            ep = ep.strip().rstrip("/")
            if not ep.startswith("https://"):
                raise ValueError(f"Endpoint must use https:// (cleartext HTTP forbidden): {ep}")
            cleaned.append(ep)
        return cleaned

    ips = detect_local_ipv4_addresses()
    if not ips:
        return [f"https://127.0.0.1:{port}"]
    return [f"https://{ip}:{port}" for ip in ips]


def ensure_tls_certificate(
    cert_path: Path,
    key_path: Path,
    *,
    host_name: str,
    extra_san_ips: list[str] | None = None,
    extra_san_dns: list[str] | None = None,
    validity_days: int = 825,
) -> TlsMaterial:
    """Load existing TLS cert/key or auto-generate a self-signed ECDSA P-256 pair."""
    if cert_path.exists() and key_path.exists():
        cert_pem = cert_path.read_bytes()
        return TlsMaterial(
            cert_path=cert_path,
            key_path=key_path,
            cert_sha256=compute_cert_sha256(cert_pem),
        )

    cert_path.parent.mkdir(parents=True, exist_ok=True)
    key_path.parent.mkdir(parents=True, exist_ok=True)

    private_key = ec.generate_private_key(ec.SECP256R1())
    now = datetime.datetime.now(datetime.timezone.utc)

    subject = issuer = x509.Name(
        [
            x509.NameAttribute(NameOID.COMMON_NAME, host_name or "agy-bridge"),
            x509.NameAttribute(NameOID.ORGANIZATION_NAME, "Antigravity Remote Bridge"),
        ]
    )

    san_entries: list[x509.GeneralName] = []
    seen_dns: set[str] = set()
    seen_ips: set[str] = set()

    for dns in ["localhost", host_name, socket.gethostname(), *(extra_san_dns or [])]:
        dns_clean = (dns or "").strip()
        if dns_clean and dns_clean not in seen_dns:
            seen_dns.add(dns_clean)
            san_entries.append(x509.DNSName(dns_clean))

    for ip_str in ["127.0.0.1", "::1", *detect_local_ipv4_addresses(), *(extra_san_ips or [])]:
        ip_clean = (ip_str or "").strip()
        if ip_clean and ip_clean not in seen_ips:
            try:
                san_entries.append(x509.IPAddress(ipaddress.ip_address(ip_clean)))
                seen_ips.add(ip_clean)
            except ValueError:
                continue

    cert = (
        x509.CertificateBuilder()
        .subject_name(subject)
        .issuer_name(issuer)
        .public_key(private_key.public_key())
        .serial_number(x509.random_serial_number())
        .not_valid_before(now - datetime.timedelta(minutes=5))
        .not_valid_after(now + datetime.timedelta(days=validity_days))
        .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
        .add_extension(
            x509.KeyUsage(
                digital_signature=True,
                key_encipherment=False,
                content_commitment=False,
                data_encipherment=False,
                key_agreement=False,
                key_cert_sign=False,
                crl_sign=False,
                encipher_only=False,
                decipher_only=False,
            ),
            critical=True,
        )
        .add_extension(
            x509.ExtendedKeyUsage([ExtendedKeyUsageOID.SERVER_AUTH]),
            critical=False,
        )
        .add_extension(x509.SubjectAlternativeName(san_entries), critical=False)
        .sign(private_key=private_key, algorithm=hashes.SHA256())
    )

    cert_pem = cert.public_bytes(serialization.Encoding.PEM)
    key_pem = private_key.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    )

    cert_path.write_bytes(cert_pem)
    key_path.write_bytes(key_pem)
    try:
        os.chmod(key_path, 0o600)
    except OSError:
        pass

    return TlsMaterial(
        cert_path=cert_path,
        key_path=key_path,
        cert_sha256=compute_cert_sha256(cert_pem),
    )
