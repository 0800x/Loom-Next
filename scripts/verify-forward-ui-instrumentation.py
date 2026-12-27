#!/usr/bin/env python3
"""Independent exact raw AndroidJUnitRunner gate; cannot count as direct/visual acceptance."""
import importlib.util
from pathlib import Path
import sys
spec=importlib.util.spec_from_file_location("gate",Path(__file__).with_name("verify-telegram-instrumentation.py"))
gate=importlib.util.module_from_spec(spec);spec.loader.exec_module(gate)
gate.TEST_CLASS="org.telegram.ui.LoomTelegramForwardEndToEndTest"
gate.TEST_METHOD="genuineForwardToPinnedDirectTarget"
gate.MARKERS=set("LoomForwardGateLauncher LoomForwardGateVerifiedBothPeers LoomForwardGateOriginalSelector LoomForwardGateCancelNoSend LoomForwardGateExplicitPositive LoomForwardGateAuthenticatedRecipient LoomForwardGateNoSourceAttributionReplyMedia LoomForwardGateMarkerRestart".split())
gate.verify(Path(sys.argv[1]).read_text())
print("Exact independent actual forward UI gate passed")
