#!/usr/bin/env python3
import importlib.util,sys
from pathlib import Path
spec=importlib.util.spec_from_file_location('gate',Path(__file__).with_name('verify-telegram-instrumentation.py'))
gate=importlib.util.module_from_spec(spec);spec.loader.exec_module(gate)
gate.TEST_CLASS='org.telegram.ui.LoomTelegramNotificationEndToEndTest'
gate.TEST_METHOD='genuineForegroundPrivateNotification'
gate.MARKERS={'LoomNotificationGateForegroundPrivate','LoomWallpaperGateLocalSelection'}
gate.verify(Path(sys.argv[1]).read_text())
print('Exact genuine private notification, Android permission, immutable inbox and durable local wallpaper runtime gate passed')
