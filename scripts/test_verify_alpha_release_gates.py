import importlib.util
import pathlib
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("gate", pathlib.Path(__file__).with_name("verify-alpha-release-gates.py"))
gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gate)

class GateTest(unittest.TestCase):
    def test_exact_sha_and_tag_only(self):
        with patch.object(gate, "SHA", "a" * 40), patch.object(gate, "TAG", "v0.0.1-alpha"), patch.object(gate, "REPO", "owner/repo"):
            common = {"path": ".github/workflows/loom-next-ci.yml", "head_sha": gate.SHA, "head_repository": {"full_name":"owner/repo"},
                      "event": "push", "id": 1, "run_attempt": 1, "head_branch":gate.TAG}
            candidates = [dict(common, id=99, head_branch="develop"), dict(common,id=100,head_sha="b"*40), common]
            with patch.object(gate,"pages",return_value=candidates):
                self.assertEqual(gate.select_run("loom-next-ci.yml")["id"],1)
            with patch.object(gate,"pages",return_value=candidates[:2]):
                self.assertIsNone(gate.select_run("loom-next-ci.yml"))

    def test_case_must_exist_and_cannot_be_skipped(self):
        with self.assertRaises(RuntimeError):
            gate.require_case([], "Test", "run")
        with self.assertRaises(RuntimeError):
            gate.require_case([("Test","run",False)], "Test", "run")
        gate.require_case([("Test","run",True)], "Test", "run")

    def test_incomplete_or_failed_workflow_blocked(self):
        for status,conclusion in [("completed","failure"),("in_progress",None),("completed","cancelled")]:
            with self.assertRaises(RuntimeError):
                gate.verify_gate("loom-next-ci.yml",{"status":status,"conclusion":conclusion})

    def test_native_must_also_verify_unsigned_official_variant(self):
        run={"id":123,"run_attempt":1,"head_sha":"a"*40,"html_url":"https://github.com/actions/runs/123",
             "status":"completed","conclusion":"success"}
        job={"id":456,"name":"Native messenger tests and build","steps":[{"name":"Test, lint and build native messenger","status":"completed","conclusion":"success"},
            {"name":"Compute checksums","status":"completed","conclusion":"success"}]}
        with patch.object(gate,"successful_jobs",return_value=[job]):
            with self.assertRaises(RuntimeError):gate.verify_gate("loom-next-ci.yml",run)
            job["steps"].append({"name":"Verify unsigned release variant","status":"completed","conclusion":"success"})
            self.assertEqual(gate.verify_gate("loom-next-ci.yml",run)["jobs"],[456])

    def test_emulator_custody_is_not_end_to_end_proof(self):
        run={"id":123,"run_attempt":1,"head_sha":"a"*40,"html_url":"https://github.com/actions/runs/123",
             "status":"completed","conclusion":"success"}
        job={"id":456,"name":"custody","steps":[{"name":"API 35 Android Keystore and restart-tolerant enrollment",
             "status":"completed","conclusion":"success"}]}
        cases = [("io.loom.next.session.KeystoreEnrollmentTest","actualAndroidKeystoreRoundTripAndTamper",True),
                 ("io.loom.next.session.KeystoreEnrollmentTest","sameDeviceResumesAfterLostPublicationThenPersistsRefresh",True),
                 ("io.loom.next.session.KeystoreEnrollmentTest","incorrectUnconfirmedRestoreCanBeCorrectedWithoutReplacingConfirmedIdentity",True),
                 ("io.loom.next.session.KeystoreEnrollmentTest","definitiveRegistrationRejectionPreservesIdentityAndExplicitDeviceRecovery",True),
                 ("io.loom.next.session.EncryptedChatStoreTest","atomicQueueCursorReplayAndQuarantineSurviveReopen",True)]
        with patch.object(gate,"successful_jobs",return_value=[job]), patch.object(gate,"evidence_artifact",return_value=(789,cases)):
            with self.assertRaises(RuntimeError):
                gate.verify_gate("loom-next-android-device.yml",run)
            cases.append((gate.DEVICE_CONTROLLER_CLASS,"nativeOnboardingAndBidirectionalDirectText",True))
            evidence=gate.verify_gate("loom-next-android-device.yml",run)
            self.assertEqual(evidence["artifacts"],[789])

if __name__ == "__main__":
    unittest.main()
