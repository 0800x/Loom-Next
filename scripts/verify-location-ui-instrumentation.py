#!/usr/bin/env python3
"""Independent exact raw AndroidJUnitRunner gate; cannot count as direct/other UI acceptance."""
import importlib.util
from pathlib import Path
import sys
spec=importlib.util.spec_from_file_location("gate",Path(__file__).with_name("verify-telegram-instrumentation.py"))
gate=importlib.util.module_from_spec(spec);spec.loader.exec_module(gate)
gate.TEST_CLASS="org.telegram.ui.LoomTelegramLocationEndToEndTest"
gate.TEST_METHOD="genuineStaticLocationPermissionAndPrivateViewer"
gate.MARKERS=set("LoomLocationGateLauncher LoomLocationGateVerifiedPeer LoomLocationGateExplicitForegroundPermission LoomLocationGateCancelNoSend LoomLocationGateActualGpsFix LoomLocationGateAuthenticatedStaticContent LoomLocationGateNoLiveControl LoomLocationGatePrivateIncomingViewer LoomLocationGateCancelExternalMaps LoomLocationGateExplicitInterceptedMaps LoomLocationGateDeletedViewer LoomLocationGateIncomingLiveFold LoomLocationGateLiveAnchorDeleted LoomLocationGateRestart".split())
gate.verify(Path(sys.argv[1]).read_text())
print("Exact independent actual static location UI gate passed")
