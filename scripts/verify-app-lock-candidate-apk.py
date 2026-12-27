#!/usr/bin/env python3
import importlib.util,sys,zipfile,re
from pathlib import Path
spec=importlib.util.spec_from_file_location('gate',Path(__file__).with_name('verify-telegram-apk.py'))
gate=importlib.util.module_from_spec(spec);spec.loader.exec_module(gate)
assert len(sys.argv)==2
with zipfile.ZipFile(sys.argv[1]) as apk:
    classes=set()
    for member in apk.namelist():
        if re.fullmatch(r'classes(?:[2-9]|[1-9][0-9]+)?\.dex',member):classes.update(gate.classes(apk.read(member)))
    required={'Lorg/telegram/loom/LoomAppLockFacade;','Lorg/telegram/loom/LoomAppLockBackend;','Lorg/telegram/loom/SystemLockAuthenticator;','Lorg/telegram/loom/AppLockGate;','Lorg/telegram/ui/Components/PasscodeView;'}
    assert required<=classes, 'Actual lock candidate classes missing'
    assert not any(c.startswith(('Lorg/telegram/loom/LoomCallBackend;','Lorg/telegram/loom/LoomGroupBackend;','Lio/loom/next/rtc/','Lio/loom/next/mls/')) for c in classes), 'Optional call/group backend linked into direct-only gate'
print('Actual direct-only lock backend and original PasscodeView present')
