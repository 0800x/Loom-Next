#!/usr/bin/env python3
"""Resolve only the explicit ephemeral afatDebug signer and match the actual APK."""
import argparse
import re
from pathlib import Path


def digest(value):
    value = value.replace(":", "").strip().lower()
    if not re.fullmatch(r"[0-9a-f]{64}", value):
        raise ValueError("Malformed public certificate SHA-256")
    return value


def resolve(report, signature, expected_store):
    variants=re.split(r"(?m)^\s*Variant:\s*",report)
    matches=[block for block in variants if block.splitlines() and block.splitlines()[0].strip()=="afatDebug"]
    if len(matches)!=1:
        raise ValueError("Missing or duplicate exact afatDebug signing report")
    block=matches[0]
    def get(label):
        values=re.findall(r"(?m)^\s*"+re.escape(label)+r":\s*(.+?)\s*$",block)
        if len(values)!=1:
            raise ValueError("Incomplete exact debug signing report")
        return values[0]
    if get("Config")!="debug" or get("Alias").lower()!="androiddebugkey":
        raise ValueError("Unexpected Gradle signing config/alias")
    store=Path(get("Store"))
    expected=Path(expected_store)
    if not store.is_absolute() or not expected.is_absolute() or store.resolve()!=expected.resolve() or store.name!="loom-preview-debug.keystore":
        raise ValueError("Unexpected signer path; refusing release/other keystore")
    certs=re.findall(r"(?m)^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]+)\s*$",signature)
    if len(certs)!=1 or digest(get("SHA-256"))!=digest(certs[0]):
        raise ValueError("Gradle debug cert differs from verified universal APK")
    dns=re.findall(r"(?m)^Signer #[0-9]+ certificate DN: (.+?)\s*$",signature)
    if len(dns)!=1 or "CN=Android Debug" not in dns[0]:
        raise ValueError("Not an Android Debug signer")
    return str(store)


if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("signing_report");p.add_argument("apk_signature");p.add_argument("--expected-store",required=True)
    a=p.parse_args()
    try:
        path=resolve(Path(a.signing_report).read_text(),Path(a.apk_signature).read_text(),a.expected_store)
        if not Path(path).is_file() or Path(path).stat().st_size==0:
            raise ValueError("Verified ephemeral debug key unavailable")
        print(path)  # consumed by caller; never sent to user or artifact
    except ValueError as e:
        p.exit(1,"Debug signing verification failed: "+str(e)+"\n")
