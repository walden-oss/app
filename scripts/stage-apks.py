#!/usr/bin/env python3

import hashlib
import json
import re
import shutil
import subprocess
import sys
from pathlib import Path
from zipfile import ZipFile


ELF_ABIS = {
    "arm64-v8a": (2, 183),
    "armeabi-v7a": (1, 40),
    "x86": (1, 3),
    "x86_64": (2, 62),
}
REQUIRED_LIBRARIES = {
    "libworkspace_proot.so",
    "libworkspace_proot_probe.so",
    "libworkspace_proot_loader.so",
    "libworkspace_archive_links.so",
    "libworkspace_pty.so",
    "libworkspace_terminal.so",
    "libworkspace_display.so",
    "libworkspace_wayland.so",
}


def verify_apk(path: Path, target: str) -> None:
    expected = set(ELF_ABIS) if target == "universal" else {target}
    installed = {abi: set() for abi in expected}
    with ZipFile(path) as archive:
        for name in archive.namelist():
            parts = name.split("/")
            if len(parts) != 3 or parts[0] != "lib" or not parts[2].endswith(".so"):
                continue
            _, abi, library = parts
            if abi not in installed:
                raise ValueError(f"{path.name} unexpectedly contains {abi} libraries")
            with archive.open(name) as elf:
                header = elf.read(20)
            bits, machine = ELF_ABIS[abi]
            if header[:6] != b"\x7fELF" + bytes((bits, 1)) or int.from_bytes(header[18:20], "little") != machine:
                raise ValueError(f"{path.name} contains an invalid {abi} ELF file at {name}")
            installed[abi].add(library)
    for abi, libraries in installed.items():
        missing = REQUIRED_LIBRARIES - libraries
        if missing:
            raise ValueError(f"{path.name} is missing {abi} libraries: {', '.join(sorted(missing))}")


def stage(variant: str) -> None:
    source = Path("app/build/outputs/apk") / variant
    outputs = json.loads((source / "output-metadata.json").read_text())["elements"]
    targets = {}
    versions = set()
    for output in outputs:
        filters = output["filters"]
        if len(filters) > 1 or any(entry["filterType"] != "ABI" for entry in filters):
            raise ValueError(f"Unexpected APK filters: {filters}")
        target = filters[0]["value"] if filters else "universal"
        if target in targets:
            raise ValueError(f"Duplicate APK target: {target}")
        targets[target] = source / output["outputFile"]
        versions.add(output["versionName"])
    if set(targets) != set(ELF_ABIS) | {"universal"}:
        raise ValueError(f"Unexpected APK targets: {', '.join(sorted(targets))}")
    if len(versions) != 1:
        raise ValueError("APK version names differ")
    version = versions.pop()
    if not re.fullmatch(r"[0-9A-Za-z.+-]+", version):
        raise ValueError(f"Invalid version name: {version}")
    sha = subprocess.check_output(["git", "rev-parse", "--short=8", "HEAD"], text=True).strip()
    suffix = "debug" if variant == "debug" else "release-unsigned"
    destination = Path("dist")
    destination.mkdir(exist_ok=True)
    checksums = []
    for target, path in sorted(targets.items()):
        verify_apk(path, target)
        name = f"walden-{version}-{sha}-{target}-{suffix}.apk"
        copied = destination / name
        shutil.copyfile(path, copied)
        with copied.open("rb") as apk:
            digest = hashlib.file_digest(apk, "sha256").hexdigest()
        checksums.append(f"{digest}  {name}\n")
        print(name)
    (destination / "SHA256SUMS").write_text("".join(checksums))


if __name__ == "__main__":
    if len(sys.argv) != 2 or sys.argv[1] not in {"debug", "release"}:
        raise SystemExit("Usage: stage-apks.py debug|release")
    stage(sys.argv[1])
