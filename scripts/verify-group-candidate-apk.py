#!/usr/bin/env python3
"""Compare APK libs byte-for-byte to this run's generated original MLS x86_64 ELF."""
import sys, zipfile, hashlib
from pathlib import Path
apk, generated = sys.argv[1:]
with zipfile.ZipFile(apk) as z:
    names=[n for n in z.namelist() if n.rsplit("/", 1)[-1] in {"libloom_mls.so", "libloom_mls_jni.so"}]
    expected={"lib/x86_64/libloom_mls.so", "lib/x86_64/libloom_mls_jni.so"}
    assert len(names)==2 and set(names)==expected, "Wrong/missing/duplicate candidate ABI"
    for n in names:
        local=Path(generated) / "x86_64" / n.rsplit("/", 1)[-1]
        assert hashlib.sha256(z.read(n)).digest()==hashlib.sha256(local.read_bytes()).digest(), "Native library changed"
print("Exact generated x86_64 MLS JNI binaries present")
