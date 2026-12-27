#!/usr/bin/env python3
"""Reuse fail-closed AndroidJUnitRunner parser; no direct gate waiver."""
import importlib.util
from pathlib import Path
import sys
spec=importlib.util.spec_from_file_location("gate",Path(__file__).with_name("verify-telegram-instrumentation.py"))
gate=importlib.util.module_from_spec(spec);spec.loader.exec_module(gate)
gate.TEST_CLASS="org.telegram.ui.LoomTelegramGroupEndToEndTest"
gate.TEST_METHOD="genuineGroupCreateAndBidirectionalMlsText"
gate.MARKERS=set("LoomGroupGateLauncher LoomGroupGateExplicitDevicePin LoomGroupGateSelector LoomGroupGateFinal LoomGroupGateActualMlsWelcome LoomGroupGateBidirectionalText LoomGroupGateRestart LoomGroupGateTypedChat LoomGroupGateActualRoster LoomGroupGateCancelRemovalUnchanged LoomGroupGateExplicitRemoval LoomGroupGateRemovedDeviceCannotSend".split())
gate.verify(Path(sys.argv[1]).read_text())
print("Exact genuine group UI, explicit pin, real MLS and restart markers passed")
