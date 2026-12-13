"""Run the mailbox over pinned HTTPS on the selected laptop Wi-Fi interface."""

import argparse
from datetime import datetime, timedelta, timezone
import ipaddress
import os
from pathlib import Path
import secrets

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import NameOID
import uvicorn

from backend.mailbox import create_app


def certificate(state, host):
    cert_path = state / "mailbox-cert.pem"
    key_path = state / "mailbox-key.pem"
    now = datetime.now(timezone.utc)
    if cert_path.exists() and key_path.exists():
        cert = x509.load_pem_x509_certificate(cert_path.read_bytes())
        addresses = cert.extensions.get_extension_for_class(x509.SubjectAlternativeName)
        if host in addresses.value.get_values_for_type(x509.IPAddress) and cert.not_valid_after_utc > now:
            return cert_path, key_path, cert
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "V-Sense Guardian pilot")])
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
            .serial_number(x509.random_serial_number()).not_valid_before(now - timedelta(minutes=5))
            .not_valid_after(now + timedelta(days=365))
            .add_extension(x509.SubjectAlternativeName([x509.IPAddress(host)]), critical=False)
            .sign(key, hashes.SHA256()))
    key_path.write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                          serialization.NoEncryption()))
    key_path.chmod(0o600)
    cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    return cert_path, key_path, cert


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", required=True)
    parser.add_argument("--port", type=int, default=8767)
    parser.add_argument("--state", type=Path, default=Path("backend/state"))
    args = parser.parse_args()
    host = ipaddress.IPv4Address(args.host)
    if not host.is_loopback and not any(host in ipaddress.ip_network(prefix) for prefix in
                                        ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")):
        parser.error("Use an assigned private Wi-Fi address for the laptop pilot.")
    args.state.mkdir(parents=True, exist_ok=True)
    enrollment_file = args.state / "enrollment-code.txt"
    if not enrollment_file.exists():
        enrollment_file.write_text(secrets.token_urlsafe(24), encoding="utf-8")
        enrollment_file.chmod(0o600)
    cert_path, key_path, cert = certificate(args.state, host)
    pin = cert.fingerprint(hashes.SHA256()).hex()
    (args.state / "connection.txt").write_text(
        f"Address: https://{host}:{args.port}\nCertificate SHA-256: {pin}\n", encoding="utf-8")
    print(f"Guardian mailbox HTTPS: https://{host}:{args.port}", flush=True)
    print(f"Connection information: {args.state / 'connection.txt'}", flush=True)
    database_file = args.state / "postgres-url.txt"
    database_url = os.getenv("VSENSE_MAILBOX_DATABASE_URL") or (
        database_file.read_text().strip() if database_file.exists() else None
    )
    app = create_app(database_url=database_url, database_path=args.state / "mailbox.sqlite3",
                     enrollment_key=os.getenv("VSENSE_MAILBOX_ENROLLMENT") or enrollment_file.read_text().strip())
    uvicorn.run(app, host=str(host), port=args.port, ssl_certfile=str(cert_path), ssl_keyfile=str(key_path),
                access_log=False, proxy_headers=False)


if __name__ == "__main__":
    main()
