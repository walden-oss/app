#!/usr/bin/env python3

import base64
import hashlib
import os
import subprocess
import tempfile
from pathlib import Path


def checksums(files: list[Path]) -> str:
    entries = []
    for path in files:
        with path.open("rb") as apk:
            digest = hashlib.file_digest(apk, "sha256").hexdigest()
        entries.append(f"{digest}  {path.name}\n")
    return "".join(entries)


def sign() -> None:
    encoded_key = os.environ.pop("WALDEN_RELEASE_KEYSTORE_BASE64", "")
    if not encoded_key or not os.environ.get("WALDEN_RELEASE_KEYSTORE_PASSWORD"):
        raise SystemExit("Set WALDEN_RELEASE_KEYSTORE_BASE64 and WALDEN_RELEASE_KEYSTORE_PASSWORD in Actions Secrets.")

    source = Path("unsigned-dist")
    unsigned = sorted(source.glob("walden-*-release-unsigned.apk"))
    if len(unsigned) != 5 or checksums(unsigned) != (source / "SHA256SUMS").read_text():
        raise SystemExit("The five unsigned APKs must match their SHA256SUMS.")

    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "36.0.0"
    zipalign = tools / "zipalign"
    apksigner = tools / "apksigner"
    output = Path("dist")
    output.mkdir()
    signed = []

    with tempfile.TemporaryDirectory(dir=os.environ.get("RUNNER_TEMP")) as directory:
        temporary = Path(directory)
        key = temporary / "walden-release.p12"
        key.write_bytes(base64.b64decode(encoded_key, validate=True))
        key.chmod(0o600)
        aligned = temporary / "aligned.apk"
        for apk in unsigned:
            release = output / apk.name.replace("-release-unsigned.apk", "-release.apk")
            subprocess.run([zipalign, "-P", "16", "-f", "4", apk, aligned], check=True)
            subprocess.run([
                apksigner, "sign", "--ks", key, "--ks-type", "PKCS12", "--ks-key-alias", "walden",
                "--ks-pass", "env:WALDEN_RELEASE_KEYSTORE_PASSWORD", "--out", release, aligned,
            ], check=True)
            subprocess.run([apksigner, "verify", release], check=True)
            signed.append(release)
            print(f"Verified {release.name}", flush=True)

    (output / "SHA256SUMS").write_text(checksums(signed))


if __name__ == "__main__":
    sign()
