#!/usr/bin/env python3
"""Check exact candidate instrumentation and optional MLS/RTC/lock inclusion."""
import argparse, importlib.util, pathlib, re, subprocess, xml.etree.ElementTree as ET, zipfile

spec=importlib.util.spec_from_file_location('genuine',pathlib.Path(__file__).with_name('verify-telegram-apk.py'))
gate=importlib.util.module_from_spec(spec); spec.loader.exec_module(gate)
p=argparse.ArgumentParser()
p.add_argument('apk',type=pathlib.Path); p.add_argument('test_apk',type=pathlib.Path)
p.add_argument('--apkanalyzer',required=True)
a=p.parse_args()
def inspect(apk):
    with zipfile.ZipFile(apk) as z:
        names=z.namelist()
        gate.require(len(names)==len(set(names)), 'Duplicate APK member')
        out=set()
        for name in names:
            if re.fullmatch(r'classes(?:[2-9]|[1-9][0-9]+)?\.dex',name):
                out.update(gate.classes(z.read(name)))
        abis={n.split('/')[1] for n in names if re.fullmatch(r'lib/[^/]+/[^/]+\.so',n)}
        return out,abis
main,abis=inspect(a.apk)
tests,test_abis=inspect(a.test_apk)
gate.require(abis=={'x86_64'} and test_abis<=abis,'Wrong combined candidate ABI')
required={'Lorg/telegram/loom/LoomGroupBackend;','Lio/loom/next/session/LoomGroupCoordinator;',
          'Lio/loom/next/mls/NativeMlsBridge;','Lorg/telegram/loom/LoomCallBackend;',
          'Lio/loom/next/session/DirectCallCoordinator;','Llivekit/org/webrtc/PeerConnectionFactory;'}
gate.require(required<=main,'Missing actual MLS or RTC backend classes')
gate.require('Lorg/telegram/loom/LoomAppLockBackend;' not in main,'Incompatible lock candidate backend')
test_names=['LoomTelegramEndToEndTest','LoomTelegramForwardEndToEndTest','LoomTelegramDirectControlsEndToEndTest',
            'LoomTelegramLocationEndToEndTest','LoomTelegramNotificationEndToEndTest','LoomTelegramGroupEndToEndTest',
            'LoomTelegramCallEndToEndTest']
gate.require(all('Lorg/telegram/ui/'+n+';' in tests for n in test_names),'Missing exact test DEX classes')
xml=ET.fromstring(subprocess.check_output([a.apkanalyzer,'manifest','print',str(a.test_apk)]))
ns='{http://schemas.android.com/apk/res/android}'
instrumentation=xml.findall('instrumentation')
gate.require(len(instrumentation)==1 and instrumentation[0].get(ns+'targetPackage')=='io.loom.next.callscandidate'
             and instrumentation[0].get(ns+'name')=='androidx.test.runner.AndroidJUnitRunner'
             and xml.get('package')=='io.loom.next.callscandidate.test','Wrong exact instrumentation target')
print('Exact combined app + test ABI, DEX backend and instrumentation target verified.')
