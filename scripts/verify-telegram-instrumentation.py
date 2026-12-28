#!/usr/bin/env python3
"""Fail-closed parser for raw AndroidJUnitRunner output, independent of pretty formatting."""
import argparse
import re

TEST_CLASS = "org.telegram.ui.LoomTelegramEndToEndTest"
TEST_METHOD = "genuineTelegramLauncherAndBidirectionalDirectText"
MARKERS = set("LoomGateLaunchActivity LoomGateDialogsActivity LoomGateChatActivity LoomGateNoTelegramCredentials LoomGateEncryptedRoundtrip LoomGateRestart LoomGateFileAttachmentRoundtrip LoomGateRecoveryLater LoomGateVisualLayout LoomGateOwnProfileUpdate LoomGateAuthenticatedReply LoomGateContactsAdapter LoomGateLoginActivity LoomGatePeerProfile LoomGateChatFidelity LoomGateAuthenticatedPhotoRoundtrip LoomGateAuthenticatedVoiceRoundtrip LoomGateAuthenticatedMusicRoundtrip LoomGateAuthenticatedVideoRoundtrip LoomGateOriginalEmojiPicker".split())


def verify(raw):
    if re.search(r"FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed", raw):
        raise ValueError("Instrumentation reported failure")
    pending, bundles, final_codes = {}, [], []
    for line in raw.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: "):
            key, sep, value = line[len("INSTRUMENTATION_STATUS: "):].partition("=")
            if sep:
                if key in pending:
                    raise ValueError("Duplicate instrumentation status field")
                pending[key] = value.strip()
        elif line.startswith("INSTRUMENTATION_STATUS_CODE: "):
            code = int(line.split(":", 1)[1].strip())
            bundles.append((code, pending))
            pending = {}
        elif line.startswith("INSTRUMENTATION_CODE: "):
            final_codes.append(int(line.split(":", 1)[1].strip()))
    if pending or final_codes != [-1]:
        raise ValueError("Missing complete raw successful instrument result")
    starts = finishes = marker_bundles = 0
    saw_numtests = False
    for code, bundle in bundles:
        if code < 0:
            raise ValueError("Failed/skipped/assumption test status")
        if "numtests" in bundle:
            if bundle["numtests"] != "1":
                raise ValueError("Expected exactly one instrumented test")
            saw_numtests = True
        if "current" in bundle and bundle["current"] != "1":
            raise ValueError("Unexpected test index")
        marked = MARKERS & bundle.keys()
        if marked:
            if code != 0 or marked != MARKERS or any(bundle[m] != "pass" for m in MARKERS):
                raise ValueError("Missing or incomplete explicit genuine E2E markers")
            marker_bundles += 1
        if "class" in bundle or "test" in bundle:
            if bundle.get("class") != TEST_CLASS or bundle.get("test") != TEST_METHOD:
                raise ValueError("Unexpected instrumented test identity")
            if not marked:
                if code == 1: starts += 1
                elif code == 0: finishes += 1
                else: raise ValueError("Unexpected AndroidJUnitRunner test status")
    if not saw_numtests or starts != 1 or finishes != 1 or marker_bundles != 1:
        raise ValueError("Expected one exact started and successfully completed test with all genuine markers")
    return True


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("raw_output")
    args = parser.parse_args()
    with open(args.raw_output, encoding="utf-8") as f:
        verify(f.read())
    print("Exact genuine AndroidJUnitRunner test, all required E2E markers and final result passed")
