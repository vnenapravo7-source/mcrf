"""Prepare short-lived LAN fixture certificates and pin the Android fixture document."""

import argparse
import base64
import hashlib
import json
import os
import ssl
import subprocess
from pathlib import Path


NAME = "xray-owned.fixture.test"
WORKSPACE = Path(__file__).resolve().parents[5]


def generate(lab, openssl):
    lab.mkdir()

    def run(*args):
        subprocess.run([openssl, *args], cwd=lab, check=True)

    run("ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", "ca.key")
    run("req", "-new", "-x509", "-key", "ca.key", "-days", "1", "-sha256", "-subj", "/CN=MCRF owned Xray fixture CA",
        "-addext", "basicConstraints=critical,CA:TRUE,pathlen:0",
        "-addext", "keyUsage=critical,keyCertSign,cRLSign", "-out", "ca.pem")
    run("ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", "leaf.key")
    run("req", "-new", "-key", "leaf.key", "-subj", f"/CN={NAME}", "-out", "leaf.csr")
    (lab / "leaf.ext").write_text(f"""basicConstraints=critical,CA:FALSE
keyUsage=critical,digitalSignature
extendedKeyUsage=serverAuth
subjectAltName=DNS:{NAME}
""", encoding="ascii")
    run("x509", "-req", "-in", "leaf.csr", "-CA", "ca.pem", "-CAkey", "ca.key", "-set_serial", "1",
        "-days", "1", "-sha256", "-extfile", "leaf.ext", "-out", "leaf.pem")
    run("verify", "-purpose", "sslserver", "-verify_hostname", NAME, "-CAfile", "ca.pem", "leaf.pem")


def add_trust(lab):
    descriptor = json.loads((lab / "peer.json").read_bytes())
    if set(descriptor) != {"schema", "address", "port", "id", "serverName", "leafSha256"} or descriptor["serverName"] != NAME:
        raise ValueError("Owned peer descriptor fields or certificate name differ")
    leaf = ssl.PEM_cert_to_DER_cert((lab / "leaf.pem").read_text(encoding="ascii"))
    if descriptor["leafSha256"] != hashlib.sha256(leaf).hexdigest():
        raise ValueError("Owned peer leaf fingerprint differs")
    ca = ssl.PEM_cert_to_DER_cert((lab / "ca.pem").read_text(encoding="ascii"))
    descriptor["privateCaDer"] = base64.b64encode(ca).decode("ascii")
    payload = json.dumps(descriptor, separators=(",", ":")).encode() + b"\n"
    path = lab / "xray-owned-traffic.json"
    with os.fdopen(os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_BINARY", 0), 0o600), "wb") as output:
        output.write(payload)
    print("fixturesha256=" + hashlib.sha256(payload).hexdigest())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("step", choices=("generate", "add-trust"))
    parser.add_argument("lab", type=Path)
    parser.add_argument("--openssl", type=Path)
    args = parser.parse_args()
    lab = args.lab.resolve()
    if lab.is_relative_to(WORKSPACE):
        raise SystemExit("Keep ephemeral keys and descriptor outside the canonical project")
    if args.step == "generate":
        generate(lab, args.openssl or "openssl")
    else:
        add_trust(lab)
