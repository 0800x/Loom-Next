#!/usr/bin/env python3
import importlib.util
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
spec=importlib.util.spec_from_file_location("verify_instrumentation",Path(__file__).with_name("verify-telegram-instrumentation.py"))
gate=importlib.util.module_from_spec(spec);spec.loader.exec_module(gate)


def bundle(fields, code):
    return "".join("INSTRUMENTATION_STATUS: "+k+"="+v+"\n" for k,v in fields.items())+"INSTRUMENTATION_STATUS_CODE: "+str(code)+"\n"


IDENTITY={"class":gate.TEST_CLASS,"test":gate.TEST_METHOD,"numtests":"1","current":"1"}
GOOD=bundle(IDENTITY,1)+bundle({m:"pass" for m in gate.MARKERS},0)+bundle(IDENTITY,0)+"INSTRUMENTATION_CODE: -1\n"


class VerifyInstrumentation(unittest.TestCase):
    def test_raw_success_without_pretty_summary(self): self.assertTrue(gate.verify(GOOD))
    def test_pretty_summary_not_needed(self): self.assertTrue(gate.verify(GOOD+"OK (1 test)\n"))
    def test_terse_status_rejected(self):
        with self.assertRaises(ValueError): gate.verify(bundle({m:"pass" for m in gate.MARKERS},0)+"OK (1 test)\n")
    def test_wrong_identity_rejected(self):
        with self.assertRaises(ValueError): gate.verify(GOOD.replace(gate.TEST_METHOD,"anotherTest"))
    def test_missing_marker_rejected(self):
        with self.assertRaises(ValueError): gate.verify(GOOD.replace("LoomGateRestart=pass","LoomGateRestart=fail"))
    def test_missing_original_emoji_picker_marker_rejected(self):
        with self.assertRaises(ValueError): gate.verify(GOOD.replace("INSTRUMENTATION_STATUS: LoomGateOriginalEmojiPicker=pass\n",""))
    def test_failed_original_emoji_picker_marker_rejected(self):
        with self.assertRaises(ValueError): gate.verify(GOOD.replace("LoomGateOriginalEmojiPicker=pass","LoomGateOriginalEmojiPicker=fail"))
    def test_skip_rejected(self):
        with self.assertRaises(ValueError): gate.verify(GOOD.replace("INSTRUMENTATION_STATUS_CODE: 0","INSTRUMENTATION_STATUS_CODE: -3",1))
    def test_extra_test_rejected(self):
        with self.assertRaises(ValueError): gate.verify(GOOD.replace("numtests=1","numtests=2"))
    def test_missing_final_code_rejected(self):
        with self.assertRaises(ValueError): gate.verify(GOOD.replace("INSTRUMENTATION_CODE: -1",""))
    def test_duplicate_completion_rejected(self):
        with self.assertRaises(ValueError): gate.verify(GOOD.replace("INSTRUMENTATION_CODE: -1",bundle(IDENTITY,0)+"INSTRUMENTATION_CODE: -1"))


LOCK_IDENTITY={"class":"org.telegram.ui.LoomTelegramAppLockEndToEndTest","test":"genuineDeviceCredentialAppLock","numtests":"1","current":"1"}
LOCK_MARKERS=set("LoomLockGateLauncher LoomLockGateOptInSystemAuth LoomLockGateBackgroundOpaque LoomLockGateCancelWrongPin LoomLockGateVerifiedUnlock LoomLockGateRecreation LoomLockGateDisableAuthenticated".split())
LOCK_START=bundle(LOCK_IDENTITY,1)
LOCK_FINISH=bundle(LOCK_IDENTITY,0)
LOCK_PROGRESS=bundle({"LoomLockStage":"authenticated-disable"},1)
LOCK_EVIDENCE=bundle({m:"pass" for m in LOCK_MARKERS},1)
FINAL="INSTRUMENTATION_CODE: -1\n"
LOCK_GOOD=LOCK_START+LOCK_PROGRESS+LOCK_EVIDENCE+LOCK_FINISH+"OK (1 test)\n"+FINAL


class VerifyLockInstrumentation(unittest.TestCase):
    def run_lock(self, raw):
        with tempfile.TemporaryDirectory() as d:
            f=Path(d)/"instrumentation.txt"
            f.write_text(raw)
            return subprocess.run([sys.executable,str(Path(__file__).with_name("verify-lock-ui-instrumentation.py")),str(f)],capture_output=True,text=True)

    def test_exact_progress_bundle_and_independent_runner_success(self):
        result=self.run_lock(LOCK_GOOD)
        self.assertEqual(result.returncode,0,result.stderr)

    def test_default_gate_still_rejects_status_one_markers(self):
        with self.assertRaises(ValueError):
            gate.verify(bundle(IDENTITY,1)+bundle({m:"pass" for m in gate.MARKERS},1)+bundle(IDENTITY,0)+FINAL)

    def test_lock_rejects_missing_or_unsuccessful_evidence(self):
        invalid={
            "missing-marker":LOCK_GOOD.replace("INSTRUMENTATION_STATUS: LoomLockGateVerifiedUnlock=pass\n",""),
            "failed-marker":LOCK_GOOD.replace("LoomLockGateVerifiedUnlock=pass","LoomLockGateVerifiedUnlock=fail"),
            "wrong-marker-code":LOCK_GOOD.replace(LOCK_EVIDENCE,bundle({m:"pass" for m in LOCK_MARKERS},0)),
            "duplicate-marker-bundle":LOCK_GOOD.replace(LOCK_EVIDENCE,LOCK_EVIDENCE+LOCK_EVIDENCE),
            "no-independent-finish":LOCK_GOOD.replace(LOCK_FINISH,""),
            "no-start":LOCK_GOOD.replace(LOCK_START,""),
            "evidence-before-start":LOCK_EVIDENCE+LOCK_START+LOCK_FINISH+FINAL,
            "evidence-after-finish":LOCK_START+LOCK_FINISH+LOCK_EVIDENCE+FINAL,
            "wrong-identity":LOCK_GOOD.replace(LOCK_IDENTITY["test"],"anotherTest"),
            "skipped-test":LOCK_GOOD.replace(LOCK_FINISH,bundle(LOCK_IDENTITY,-3)),
            "failed-final":LOCK_GOOD.replace(FINAL,"INSTRUMENTATION_CODE: 0\n"),
            "missing-final":LOCK_GOOD.replace(FINAL,""),
            "premature-final":LOCK_START+FINAL+LOCK_EVIDENCE+LOCK_FINISH,
            "duplicate-finish":LOCK_GOOD.replace(LOCK_FINISH,LOCK_FINISH+LOCK_FINISH),
        }
        for name,raw in invalid.items():
            with self.subTest(name=name):
                self.assertNotEqual(self.run_lock(raw).returncode,0)


if __name__=="__main__": unittest.main()
