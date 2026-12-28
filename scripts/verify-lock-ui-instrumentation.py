#!/usr/bin/env python3
import importlib.util
from pathlib import Path
import sys
spec=importlib.util.spec_from_file_location('gate',Path(__file__).with_name('verify-telegram-instrumentation.py'))
gate=importlib.util.module_from_spec(spec);spec.loader.exec_module(gate)
gate.TEST_CLASS='org.telegram.ui.LoomTelegramAppLockEndToEndTest'
gate.TEST_METHOD='genuineDeviceCredentialAppLock'
gate.MARKERS=set('LoomLockGateLauncher LoomLockGateOptInSystemAuth LoomLockGateBackgroundOpaque LoomLockGateCancelWrongPin LoomLockGateVerifiedUnlock LoomLockGateRecreation LoomLockGateDisableAuthenticated'.split())
# The actual lock test sends one complete progress evidence bundle (status 1).
# The shared parser still requires the separate exact successful test completion.
gate.verify(Path(sys.argv[1]).read_text(), marker_status_code=1)
print('Exact genuine system credential app-lock evidence passed')
