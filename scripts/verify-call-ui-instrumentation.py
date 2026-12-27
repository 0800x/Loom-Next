#!/usr/bin/env python3
"""Exact real genuine direct call UI, authenticated native media and lifecycle gate."""
import importlib.util
from pathlib import Path
import sys
spec=importlib.util.spec_from_file_location('gate',Path(__file__).with_name('verify-telegram-instrumentation.py'))
gate=importlib.util.module_from_spec(spec);spec.loader.exec_module(gate)
gate.TEST_CLASS='org.telegram.ui.LoomTelegramCallEndToEndTest'
gate.TEST_METHOD='genuinePinnedDirectCallAndMediaConsent'
gate.MARKERS=set('LoomCallGateLauncher LoomCallGateExplicitPeerPin LoomCallGateExplicitIceApproval LoomCallGateActualVoIPWindow LoomCallGateVerifiedDtls LoomCallGateExplicitMicRtp LoomCallGateIncomingAcceptReject LoomCallGateForegroundDrain'.split())
gate.verify(Path(sys.argv[1]).read_text())
print('Exact genuine call UI and actual native RTP evidence passed')
