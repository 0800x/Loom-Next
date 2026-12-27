#!/usr/bin/env python3
"""Isolate optional call code from default APK; exact candidate relocated native bytes."""
import argparse
import hashlib
import importlib.util
import pathlib
import re
import zipfile

ROOT = pathlib.Path(__file__).parent

def load(name):
    spec = importlib.util.spec_from_file_location(name, ROOT / (name + '.py'))
    module = importlib.util.module_from_spec(spec); spec.loader.exec_module(module); return module

genuine = load('verify-telegram-apk')
rtc = load('verify-rtc-native')
p = argparse.ArgumentParser()
p.add_argument('--apk', type=pathlib.Path, required=True)
p.add_argument('--mode', choices=['default', 'candidate'], required=True)
p.add_argument('--aar', type=pathlib.Path)
p.add_argument('--abi', choices=['x86_64', 'arm64-v8a'], action='append')
a = p.parse_args()
backend = {'Lorg/telegram/loom/LoomCallBackend;', 'Lio/loom/next/session/DirectCallCoordinator;', 'Lio/loom/next/session/DirectCallIceInspection;', 'Lio/loom/next/session/DirectCallSignalApi;', 'Lio/loom/next/rtc/DirectRtcPeer;', 'Llivekit/org/webrtc/PeerConnectionFactory;'}
facade = 'Lorg/telegram/loom/LoomCallFacade;'
ui = {'Lorg/telegram/ui/VoIPFragment;', 'Lorg/telegram/ui/Components/voip/VoIPWindowView;', 'Lorg/telegram/ui/Components/voip/AcceptDeclineView;', 'Lorg/telegram/ui/Components/voip/VoIPToggleButton;'}
with zipfile.ZipFile(a.apk) as apk:
    names = apk.namelist(); genuine.require(len(names)==len(set(names)), 'Duplicate APK entries')
    found = set()
    for name in names:
        if re.fullmatch(r'classes(?:[2-9]|[1-9][0-9]+)?\.dex', name): found.update(genuine.classes(apk.read(name)))
    libs = [n for n in names if n.startswith('lib/') and n.endswith('/'+rtc.LIB)]
    genuine.require(facade in found, 'Neutral call facade missing')
    if a.mode == 'default':
        genuine.require(not (backend & found) and not any(x.startswith('Llivekit/org/webrtc/') for x in found) and not libs, 'Default APK unexpectedly links optional call engine')
        print('Default APK excludes optional call engine and relocated native RTC'); raise SystemExit(0)
    genuine.require(backend|ui <= found, 'Candidate missing genuine UI/optional call engine classes')
    genuine.require(a.aar is not None and a.abi, 'Candidate requires exact RTC AAR and ABI set')
    genuine.require(hashlib.sha256(a.aar.read_bytes()).hexdigest()==rtc.HASH, 'Unexpected relocated WebRTC AAR')
    expected = {'lib/'+abi+'/'+rtc.LIB for abi in a.abi}
    genuine.require(len(libs)==len(expected) and set(libs)==expected, 'Wrong/missing/duplicate candidate RTC ABIs')
    with zipfile.ZipFile(a.aar) as aar:
        for abi in a.abi:
            actual=apk.read('lib/'+abi+'/'+rtc.LIB); original=aar.read('jni/'+abi+'/'+rtc.LIB)
            rtc.elf(actual,rtc.ABIS[abi]);genuine.require(hashlib.sha256(actual).digest()==hashlib.sha256(original).digest(),'Relocated native RTC bytes changed')
    # WSS trace loggers may disclose raw signaling. Retain only the pinned no-op provider (or SLF4J default no-op).
    forbidden={'Lorg/slf4j/simple/SimpleServiceProvider;','Lch/qos/logback/classic/spi/LogbackServiceProvider;','Lorg/apache/logging/slf4j/SLF4JServiceProvider;'}
    genuine.require(not (forbidden&found),'Unexpected trace-capable SLF4J provider')
    service='META-INF/services/org.slf4j.spi.SLF4JServiceProvider'
    if service in names:
        providers=[x.strip() for x in apk.read(service).decode('utf-8').splitlines() if x.strip() and not x.strip().startswith('#')]
        genuine.require(all(x=='org.slf4j.nop.NOPServiceProvider' for x in providers),'Unexpected registered SLF4J provider')
print('Genuine call candidate contains exact relocated native RTC and supported original UI classes')
