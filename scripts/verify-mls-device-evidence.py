#!/usr/bin/env python3
"""Fail closed unless actual isolated MLS Android and JVM tests exist and pass."""
import argparse
from pathlib import Path
import xml.etree.ElementTree as ET

UNIT = {"bindingScopeDistinct", "scopeRejectsDelimiter", "outboxDefensiveCopies",
        "pathInjectionRejected", "operationMismatchRejected", "oversizedRejected"}
DEVICE = {"testRestartExactOutboxAndMonotonicMembershipRollback",
          "testMissingKeyRefusesExistingStateAndOtherScopeIndependent",
          "testStaleScopeAndMissingOutboxFailClosed"}

def verify(directory, clazz, methods):
    files = sorted(directory.rglob("TEST-*.xml"))
    if not files:
        raise SystemExit(f"Missing test XML: {directory}")
    observed = {}
    for file in files:
        for case in ET.parse(file).iter("testcase"):
            if case.get("classname") != "io.loom.next.mls." + clazz:
                raise SystemExit(f"Unexpected testcase class in {file}")
            name = case.get("name", "")
            if name in observed:
                raise SystemExit(f"Duplicate execution: {clazz}.{name}")
            bad = any(case.find(tag) is not None for tag in ("error", "failure", "skipped"))
            if bad:
                raise SystemExit(f"Non-passing test: {clazz}.{name}")
            observed[name] = file
    if missing := methods - observed.keys():
        raise SystemExit(f"Missing {clazz} test(s): {', '.join(sorted(missing))}")
    print(f"{clazz}: {len(observed)} passed ({len(methods)} required)")

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("build", type=Path)
    args = parser.parse_args()
    verify(args.build / "test-results/testDebugUnitTest", "MlsCustodyInputTest", UNIT)
    verify(args.build / "outputs/androidTest-results/connected", "MlsCustodyTest", DEVICE)
    print("MLS_ANDROID_CUSTODY_JUNIT_PASS")

if __name__ == "__main__":
    main()
