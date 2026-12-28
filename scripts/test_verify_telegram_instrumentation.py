#!/usr/bin/env python3
import importlib.util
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


if __name__=="__main__": unittest.main()
