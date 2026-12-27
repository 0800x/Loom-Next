#!/usr/bin/env python3
import importlib.util
import io
import unittest
import warnings
import zipfile
from pathlib import Path

spec = importlib.util.spec_from_file_location("derive_arm64", Path(__file__).with_name("derive-arm64-preview.py"))
arm64 = importlib.util.module_from_spec(spec)
spec.loader.exec_module(arm64)


def apk(items):
    result = io.BytesIO()
    with zipfile.ZipFile(result, "w") as archive:
        for name, value in items:
            archive.writestr(name, value)
    result.seek(0)
    return result


PAYLOAD = [("classes.dex", b"actual dex"), ("AndroidManifest.xml", b"manifest"),
           ("resources.arsc", b"resources"), ("lib/arm64-v8a/libmsg.so", b"arm64"),
           ("lib/x86_64/libmsg.so", b"x86"), ("META-INF/original.SF", b"sig"),
           ("META-INF/LICENSE", b"preserve licenses")]


class DeriveArm64(unittest.TestCase):
    def test_extract_and_verify(self):
        src, dst = apk(PAYLOAD), io.BytesIO()
        arm64.extract(src, dst)
        report = arm64.verify(src, dst)
        self.assertTrue(report["retainedEntryBytesIdentical"])
        self.assertEqual(report["targetAbis"], ["arm64-v8a"])
        with zipfile.ZipFile(dst) as z:
            self.assertNotIn("lib/x86_64/libmsg.so", z.namelist())
            self.assertNotIn("META-INF/original.SF", z.namelist())
            self.assertEqual(z.read("META-INF/LICENSE"), b"preserve licenses")

    def test_resigned_payload_allowed(self):
        target = [(n, v) for n,v in PAYLOAD if not n.startswith("lib/x86_64/") and not n.endswith(".SF")]
        target += [("META-INF/NEW.SF", b"new sig"), ("META-INF/NEW.RSA", b"cert")]
        self.assertTrue(arm64.verify(apk(PAYLOAD), apk(target))["retainedEntryBytesIdentical"])

    def test_tamper_dex_rejected(self):
        target = [(n, b"wrong" if n=="classes.dex" else v) for n,v in PAYLOAD if not n.startswith("lib/x86_64/")]
        with self.assertRaises(ValueError):
            arm64.verify(apk(PAYLOAD), apk(target))

    def test_missing_arm64_rejected(self):
        src = apk([(n,v) for n,v in PAYLOAD if not n.startswith("lib/arm64-v8a/")])
        with self.assertRaises(ValueError):
            arm64.extract(src, io.BytesIO())

    def test_duplicate_entry_rejected(self):
        with warnings.catch_warnings():
            warnings.simplefilter("ignore")
            src = apk(PAYLOAD + [("classes.dex", b"duplicate")])
        with self.assertRaises(ValueError):
            arm64.extract(src, io.BytesIO())


if __name__ == "__main__":
    unittest.main()
