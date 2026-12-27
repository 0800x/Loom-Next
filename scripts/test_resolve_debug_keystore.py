#!/usr/bin/env python3
import importlib.util
import unittest
from pathlib import Path
spec=importlib.util.spec_from_file_location("resolve_debug_keystore",Path(__file__).with_name("resolve-debug-keystore.py"))
gate=importlib.util.module_from_spec(spec);spec.loader.exec_module(gate)
PATH="/runner/tmp/loom-preview-signing/loom-preview-debug.keystore"
HASH="ab"*32
REPORT="Variant: afatDebug\nConfig: debug\nStore: "+PATH+"\nAlias: AndroidDebugKey\nSHA-256: "+":".join(["AB"]*32)+"\n----------\nVariant: afatStandalone\nConfig: none\n"
SIG="Verifies\nSigner #1 certificate DN: C=US, O=Android, CN=Android Debug\nSigner #1 certificate SHA-256 digest: "+HASH+"\n"

class Resolve(unittest.TestCase):
    def test_exact_debug(self): self.assertEqual(PATH,gate.resolve(REPORT,SIG,PATH))
    def test_other_path_rejected(self):
        with self.assertRaises(ValueError): gate.resolve(REPORT,SIG,"/runner/release.keystore")
    def test_other_alias_rejected(self):
        with self.assertRaises(ValueError): gate.resolve(REPORT.replace("AndroidDebugKey","release"),SIG,PATH)
    def test_digest_mismatch_rejected(self):
        with self.assertRaises(ValueError): gate.resolve(REPORT,SIG.replace(HASH,"cd"*32),PATH)
    def test_wrong_variant_rejected(self):
        with self.assertRaises(ValueError): gate.resolve(REPORT.replace("afatDebug","otherDebug"),SIG,PATH)
    def test_multiple_signers_rejected(self):
        with self.assertRaises(ValueError): gate.resolve(REPORT,SIG+"Signer #2 certificate SHA-256 digest: "+HASH+"\n",PATH)
    def test_non_debug_dn_rejected(self):
        with self.assertRaises(ValueError): gate.resolve(REPORT,SIG.replace("Android Debug","Production"),PATH)

if __name__=="__main__": unittest.main()
