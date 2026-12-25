"""One USB device per directory. CA private keys exist only while issuing."""
import argparse
import ipaddress
import os
import re
import subprocess
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization as ser
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import ExtendedKeyUsageOID as Usage, NameOID


def new_key():
    return ec.generate_private_key(ec.SECP256R1())


def parse_address(address):
    host, _, port = address.partition(":")
    if (not re.fullmatch(r"[0-9]{1,5}", port) or not 1 <= int(port) <= 65535
            or len(host) > 253 or not all(re.fullmatch(r"[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?", x)
                                         for x in host.split("."))):
        raise ValueError("Expected host:port")
    return host, int(port)


def issue(label, public, usage, host=None):
    now = datetime.now(timezone.utc)
    ca = new_key()
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Youpu " + label + " CA")])

    def builder(key):
        return (x509.CertificateBuilder().issuer_name(name).public_key(key)
                .serial_number(x509.random_serial_number()).not_valid_before(now - timedelta(minutes=10))
                .not_valid_after(now + timedelta(days=365)))

    root = (builder(ca.public_key()).subject_name(name)
            .add_extension(x509.BasicConstraints(True, 0), True)
            .add_extension(x509.KeyUsage(False, False, False, False, False, True, True, False, False), True)
            .add_extension(x509.SubjectKeyIdentifier.from_public_key(ca.public_key()), False)
            .sign(ca, hashes.SHA256()))
    leaf = (builder(public).subject_name(x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Youpu " + label)]))
            .add_extension(x509.BasicConstraints(False, None), True)
            .add_extension(x509.KeyUsage(True, False, False, False, False, False, False, False, False), True)
            .add_extension(x509.AuthorityKeyIdentifier.from_issuer_public_key(ca.public_key()), False)
            .add_extension(x509.ExtendedKeyUsage([usage]), False))
    if host:
        try:
            target = x509.IPAddress(ipaddress.ip_address(host))
        except ValueError:
            target = x509.DNSName(host)
        leaf = leaf.add_extension(x509.SubjectAlternativeName([target]), False)
    return root.public_bytes(ser.Encoding.PEM), leaf.sign(ca, hashes.SHA256()).public_bytes(ser.Encoding.PEM)


def private(key):
    return key.private_bytes(ser.Encoding.PEM, ser.PrivateFormat.PKCS8, ser.NoEncryption())


def provision(folder, endpoint, public):
    host, _ = parse_address(endpoint)
    if not isinstance(public, ec.EllipticCurvePublicKey) or not isinstance(public.curve, ec.SECP256R1):
        raise ValueError("Expected P-256 device key")
    server = new_key()
    ca, cert = issue("Server", server.public_key(), Usage.SERVER_AUTH, host)
    client_ca, client = issue("Phone", public, Usage.CLIENT_AUTH)
    folder.mkdir(mode=0o700, parents=True)
    for filename, data in {"ca.pem": ca, "server.pem": cert, "key.pem": private(server),
                           "client-ca.pem": client_ca, "client.pem": client, "endpoint.txt": endpoint.encode()}.items():
        (folder / filename).write_bytes(data)


def pair(folder, endpoint, port, linux):
    parse_address(endpoint)
    pkg = "cn.youpu.campus." + ("linuxprobe" if linux else "publicnet")

    def adb(*args, data=None):
        return subprocess.run(["adb", "-P", str(port), "-d", *args], input=data,
                              stdout=subprocess.PIPE, check=True, timeout=30).stdout

    component = pkg + "/cn.youpu.campus.MainActivity"
    adb("shell", "am", "force-stop", pkg)
    adb("shell", "am", "start", "-W", "-n", component, "--ez", "youpuCheck", "true")
    for _ in range(30):
        raw = adb("exec-out", "run-as", pkg, "cat", "no_backup/device.der")
        if raw.startswith(b"0"):
            break
        time.sleep(0.5)
    public = ser.load_der_public_key(raw)
    adb("shell", "am", "force-stop", pkg)
    if not folder.exists():
        provision(folder, endpoint, public)
    cert = x509.load_pem_x509_certificate((folder / "client.pem").read_bytes())
    if cert.public_key() != public or (folder / "endpoint.txt").read_text() != endpoint:
        raise ValueError("Existing pairing differs. Stop the server and use a new directory.")
    for file in ("client.pem", "ca.pem", "endpoint.txt"):
        content = (folder / file).read_bytes()
        adb("shell", "-T", "run-as", pkg, "tee", "no_backup/" + file, data=content)
        if adb("exec-out", "run-as", pkg, "cat", "no_backup/" + file) != content:
            raise RuntimeError("USB certificate transfer failed")
    print("Paired", pkg, "expires", cert.not_valid_after_utc.date())


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("folder", type=Path)
    parser.add_argument("endpoint")
    parser.add_argument("--adb-port", type=int, default=5037)
    parser.add_argument("--linux", action="store_true")
    args = parser.parse_args()
    os.umask(0o077)
    pair(args.folder, args.endpoint, args.adb_port, args.linux)
