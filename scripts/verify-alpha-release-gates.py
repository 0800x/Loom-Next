#!/usr/bin/env python3
"""Fail-closed evidence check for the release tag. Only reads GitHub Actions APIs."""
import datetime
import io
import json
import os
import pathlib
import subprocess
import sys
import time
import urllib.parse
import xml.etree.ElementTree as ET
import zipfile

REPO = os.environ.get("GITHUB_REPOSITORY", "")
SHA = os.environ.get("RELEASE_SHA", "")
TAG = os.environ.get("RELEASE_TAG", "")
BASE = f"repos/{REPO}"
GATES = {
    "loom-next-ci.yml": "native",
    "loom-next-real-node.yml": "node",
    "loom-next-android-device.yml": "device",
}
VERSIONS = {"0.10.18": "0cc390fb33183b5c303e112efc2277dc07cd3a54", "0.10.19": "f8e6fe326bc33d8ec6da04e8b7a6225cd6849825"}
REAL_TEST = ("io.loom.next.session.RealNodeIntegrationTest", "signedEnrollmentRefreshAndEncryptedRoundTrip")
# Class deliberately required: release blocked until an actual Android controller/thread/send test exists.
# Keep this exact class in agreement with the controller implementation, or update with the real test's class.
DEVICE_CONTROLLER_CLASS = "io.loom.next.session.LoomMessengerEndToEndTest"

def api(path, *, raw=False):
    data = subprocess.check_output(["gh", "api", "-H", "X-GitHub-Api-Version: 2022-11-28", path])
    return data if raw else json.loads(data)

def pages(path, key):
    sep = "&" if "?" in path else "?"
    result = []
    for page in range(1, 21):
        chunk = api(f"{path}{sep}per_page=100&page={page}")[key]
        result.extend(chunk)
        if len(chunk) < 100:
            return result
    raise RuntimeError("Too many evidence records; refusing a truncated check")

def select_run(filename):
    query = urllib.parse.urlencode({"head_sha": SHA, "event": "push"})
    runs = pages(f"{BASE}/actions/workflows/{filename}/runs?{query}", "workflow_runs")
    valid = [r for r in runs if r["head_sha"] == SHA and r["event"] == "push"
             and r.get("head_branch") == TAG
             and (r.get("head_repository") or {}).get("full_name") == REPO
             and r.get("path", "").split("@", 1)[0] == ".github/workflows/" + filename]
    if not valid:
        return None
    # Only accept runs triggered by pushing this exact tag.
    return max(valid, key=lambda r: (r["id"], r["run_attempt"]))

def successful_jobs(run):
    attempt = run["run_attempt"]
    jobs = pages(f"{BASE}/actions/runs/{run['id']}/attempts/{attempt}/jobs", "jobs")
    return [j for j in jobs if j.get("status") == "completed" and j.get("conclusion") == "success"]

def assert_steps(job, names):
    steps = job.get("steps", [])
    for name in names:
        matched = [s for s in steps if s.get("name") == name and s.get("conclusion") == "success"
                   and s.get("status") == "completed"]
        if len(matched) != 1:
            raise RuntimeError(f"Missing successful step {name!r} in {job['name']!r}")

def evidence_artifact(run, job, name):
    artifacts = pages(f"{BASE}/actions/runs/{run['id']}/artifacts", "artifacts")
    found = [a for a in artifacts if a["name"] == name and not a.get("expired")
             and a["created_at"] >= job["started_at"]]
    if len(found) != 1:
        raise RuntimeError(f"Missing unique current-attempt artifact {name} in run {run['id']}")
    artifact = found[0]
    if artifact.get("size_in_bytes", 0) > 40_000_000:
        raise RuntimeError("Evidence artifact exceeds size bound")
    # gh handles the authenticated API's temporary download.
    data = api(f"{BASE}/actions/artifacts/{artifact['id']}/zip", raw=True)
    if len(data) > 40_000_000:
        raise RuntimeError("Downloaded evidence exceeds size bound")
    cases = []
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        for member in archive.infolist():
            if not member.filename.lower().endswith(".xml") or member.file_size > 8_000_000:
                continue
            if "/TEST-" not in "/" + member.filename and not member.filename.endswith("test-result.xml"):
                continue
            root = ET.fromstring(archive.read(member))
            for case in root.iter("testcase"):
                success = all(case.find(k) is None for k in ("skipped", "failure", "error"))
                cases.append((case.get("classname", ""), case.get("name", ""), success))
    if not cases:
        raise RuntimeError("No readable JUnit test cases in evidence artifact")
    return artifact["id"], cases

def require_case(cases, cls, method=None):
    matched = [c for c in cases if c[0] == cls and (method is None or c[1] == method)]
    if not matched or not all(c[2] for c in matched):
        raise RuntimeError(f"Required test absent/skipped/failed: {cls}.{method or '*'}")

def verify_gate(filename, run):
    if run["status"] != "completed" or run["conclusion"] != "success":
        raise RuntimeError(f"{filename} did not complete successfully")
    jobs = successful_jobs(run)
    record = {"workflow": filename, "id": run["id"], "attempt": run["run_attempt"], "head_sha": run["head_sha"],
              "url": run["html_url"], "jobs": [], "artifacts": []}
    if GATES[filename] == "native":
        required = [j for j in jobs if j["name"] in ("Native node probe tests and build", "Native messenger tests and build")]
        if len(required) != 1:
            raise RuntimeError("Native build/test job missing or not successful")
        # Accept the verified development workflow's current step name or its renamed native counterpart.
        step_names = {s["name"] for s in required[0].get("steps", [])}
        step = "Test, lint and build experimental probe" if "Test, lint and build experimental probe" in step_names else "Test, lint and build native messenger"
        assert_steps(required[0], [step, "Verify unsigned release variant", "Compute checksums"])
        record["jobs"].append(required[0]["id"])
    elif GATES[filename] == "node":
        for version, revision in VERSIONS.items():
            required = [j for j in jobs if j["name"] == f"integration ({version}, {revision})"]
            if len(required) != 1:
                raise RuntimeError(f"Real Node matrix job {version} missing or not successful")
            job = required[0]
            assert_steps(job, ["Test release-candidate Java code against actual Loom server"])
            artifact, cases = evidence_artifact(run, job, "real-node-test-reports-" + version)
            require_case(cases, *REAL_TEST)
            record["jobs"].append(job["id"])
            record["artifacts"].append(artifact)
    elif GATES[filename] == "device":
        required = [j for j in jobs if j["name"] == "custody"]
        if len(required) != 1:
            raise RuntimeError("Android emulator custody job missing or not successful")
        job = required[0]
        assert_steps(job, ["API 35 Android Keystore and restart-tolerant enrollment"])
        artifact, cases = evidence_artifact(run, job, "android-custody-instrumented-results")
        require_case(cases, "io.loom.next.session.KeystoreEnrollmentTest", "actualAndroidKeystoreRoundTripAndTamper")
        require_case(cases, "io.loom.next.session.KeystoreEnrollmentTest", "sameDeviceResumesAfterLostPublicationThenPersistsRefresh")
        require_case(cases, "io.loom.next.session.KeystoreEnrollmentTest", "incorrectUnconfirmedRestoreCanBeCorrectedWithoutReplacingConfirmedIdentity")
        require_case(cases, "io.loom.next.session.KeystoreEnrollmentTest", "definitiveRegistrationRejectionPreservesIdentityAndExplicitDeviceRecovery")
        require_case(cases, "io.loom.next.session.EncryptedChatStoreTest", "atomicQueueCursorReplayAndQuarantineSurviveReopen")
        require_case(cases, DEVICE_CONTROLLER_CLASS, "nativeOnboardingAndBidirectionalDirectText")
        record["jobs"].append(job["id"])
        record["artifacts"].append(artifact)
    return record

def main():
    if not REPO or len(SHA) != 40 or TAG != "v0.0.1-alpha":
        raise RuntimeError("Invalid repository, SHA or explicit first-alpha tag")
    # The companion workflows also trigger on this tag. Wait for latest exact-SHA runs to settle.
    deadline = time.monotonic() + 55 * 60
    while True:
        candidates = {name: select_run(name) for name in GATES}
        if all(r and r["status"] == "completed" for r in candidates.values()):
            break
        if time.monotonic() >= deadline:
            raise RuntimeError("Timed out waiting for all exact-SHA release gates")
        print("Waiting on exact-SHA checks:", ", ".join(f"{n}:{r['status'] if r else 'missing'}" for n,r in candidates.items()), flush=True)
        time.sleep(20)
    evidence = [verify_gate(name, r) for name,r in candidates.items()]
    output = {"tag": TAG, "head_sha": SHA, "verified_at": datetime.datetime.now(datetime.timezone.utc).isoformat(),
              "gates": evidence}
    pathlib.Path("release-gates.json").write_text(json.dumps(output,indent=2)+"\n",encoding="utf-8")
    print(json.dumps(output,indent=2))

if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        print("Release gate blocked:", error, file=sys.stderr)
        sys.exit(1)
