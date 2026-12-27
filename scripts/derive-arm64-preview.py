#!/usr/bin/env python3
"""Derive an ARM64-only APK payload from the already-tested genuine universal APK.

Never generate a signing key. The Actions caller zipaligns and signs with the
same *debug* signing certificate as the tested APK, then calls verify again.
The verification checks every retained entry byte-for-byte, not merely DEX.
"""
import argparse
import hashlib
import json
import re
import zipfile
from pathlib import PurePosixPath

SIGNATURE = re.compile(r"^META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC)|SIG-[^/]+)$", re.I)


def entries(archive):
    result = {}
    for item in archive.infolist():
        name = item.filename
        path = PurePosixPath(name)
        if name in result or path.is_absolute() or ".." in path.parts or "\\" in name:
            raise ValueError("Unsafe or duplicate APK entry")
        result[name] = item
    return result


def non_signature(name):
    return not SIGNATURE.fullmatch(name)


def native_abis(names):
    return {name.split("/")[1] for name in names
            if name.startswith("lib/") and not name.endswith("/") and len(name.split("/")) >= 3}


def expected_payload(names):
    if native_abis(names) != {"arm64-v8a", "x86_64"}:
        raise ValueError("Source must be the full verified two-ABI APK")
    return {name for name in names if non_signature(name) and not name.startswith("lib/x86_64/")}


def extract(source, unsigned):
    with zipfile.ZipFile(source) as src, zipfile.ZipFile(unsigned, "w", allowZip64=True) as dst:
        source_entries = entries(src)
        wanted = expected_payload(source_entries)
        for name, info in source_entries.items():
            if name in wanted:
                dst.writestr(info, src.read(info))


def digest(archive, item):
    h = hashlib.sha256()
    with archive.open(item) as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def verify(source, arm64):
    with zipfile.ZipFile(source) as src, zipfile.ZipFile(arm64) as dst:
        source_entries, target_entries = entries(src), entries(dst)
        wanted = expected_payload(source_entries)
        actual = {name for name in target_entries if non_signature(name)}
        if actual != wanted or native_abis(target_entries) != {"arm64-v8a"}:
            raise ValueError("ARM64 APK added, removed or contains unexpected non-signature payload")
        for name in sorted(wanted):
            if digest(src, source_entries[name]) != digest(dst, target_entries[name]):
                raise ValueError("ARM64 APK changed a retained payload entry")
        report = {"retainedEntryCount": len(wanted),
                  "arm64NativeEntries": sum(n.startswith("lib/arm64-v8a/") and not n.endswith("/") for n in wanted),
                  "retainedEntryBytesIdentical": True,
                  "sourceAbis": ["arm64-v8a", "x86_64"],
                  "targetAbis": ["arm64-v8a"],
                  "runtimeNote": "Universal APK passed genuine x86_64 emulator E2E; ARM64 hardware runtime not separately tested."}
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("mode", choices=["extract", "verify"])
    parser.add_argument("source")
    parser.add_argument("target")
    parser.add_argument("--evidence")
    args = parser.parse_args()
    if args.mode == "extract":
        extract(args.source, args.target)
    elif not args.evidence:
        parser.error("verify requires --evidence")
    else:
        report = verify(args.source, args.target)
        with open(args.evidence, "w", encoding="utf-8") as f:
            json.dump(report, f, indent=2)
            f.write("\n")
