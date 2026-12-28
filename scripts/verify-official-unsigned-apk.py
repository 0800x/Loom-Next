#!/usr/bin/env python3
"""Exact official unsigned APK structural checks; no runtime or notice closure claim."""
import argparse, hashlib, importlib.util, json, pathlib, re, struct, zipfile

spec=importlib.util.spec_from_file_location('genuine',pathlib.Path(__file__).with_name('verify-telegram-apk.py'))
gate=importlib.util.module_from_spec(spec);spec.loader.exec_module(gate)
MACHINES={'arm64-v8a':183,'x86_64':62}
FORBIDDEN_CLASSES={'Lorg/telegram/loom/LoomGroupBackend;','Lorg/telegram/loom/LoomCallBackend;',
                   'Lorg/telegram/loom/LoomAppLockBackend;','Lio/loom/next/session/LoomGroupCoordinator;',
                   'Lio/loom/next/session/DirectCallCoordinator;','Lio/loom/next/mls/NativeMlsBridge;'}
FORBIDDEN_LIBS={'libloom_mls.so','libloom_mls_jni.so','liblkjingle_peerconnection_so.so','liblivekit_ffi.so'}
def verify(apk):
    with zipfile.ZipFile(apk) as z, apk.open('rb') as raw:
        names=z.namelist()
        gate.require(len(names)==len(set(names)), 'Duplicate APK member')
        gate.require(not any(re.fullmatch(r'META-INF/[^/]+\.(?:SF|RSA|DSA|EC)',n,re.I) for n in names),'Existing v1 signature material')
        gate.require(z.start_dir>=16,'Invalid ZIP central directory')
        raw.seek(z.start_dir-16)
        gate.require(raw.read(16)!=b'APK Sig Block 42','Existing APK signing block')
        found=set();libs=[]
        for n in names:
            if re.fullmatch(r'classes(?:[2-9]|[1-9][0-9]+)?\.dex',n):
                found.update(gate.classes(z.read(n)))
            if re.fullmatch(r'lib/[^/]+/[^/]+\.so',n):
                _,abi,name=n.split('/')
                gate.require(abi in MACHINES and name not in FORBIDDEN_LIBS,'Unexpected release native library/ABI')
                b=z.read(n)
                gate.require(len(b)>=64 and b[:6]==b'\x7fELF\x02\x01' and struct.unpack_from('<H',b,18)[0]==MACHINES[abi],'Wrong ELF architecture')
                # 64-bit ELF PT_LOAD segment alignment (16 KiB page support).
                phoff=struct.unpack_from('<Q',b,32)[0]
                entsize,phnum=struct.unpack_from('<HH',b,54)
                gate.require(entsize==56 and 0<phnum<1024 and phoff+entsize*phnum<=len(b),'Malformed ELF program headers')
                loads=[]
                for i in range(phnum):
                    off=phoff+i*entsize
                    kind,_,offset,vaddr,_,_,_,align=struct.unpack_from('<IIQQQQQQ',b,off)
                    if kind==1:
                        gate.require(align>=16384 and offset%16384==vaddr%16384,'Native library lacks 16 KiB load alignment')
                        loads.append(align)
                gate.require(loads,'Missing ELF load segment')
                libs.append({'path':n,'sha256':hashlib.sha256(b).hexdigest(),'bytes':len(b),'minLoadAlignment':min(loads)})
        gate.require(not FORBIDDEN_CLASSES&found and not any(c.startswith(('Llivekit/org/webrtc/','Lio/livekit/android/')) for c in found),'Optional candidate engine in official APK')
        gate.require({x['path'].split('/')[1] for x in libs}==set(MACHINES),'Wrong official ABI set')
        expected={f'lib/{abi}/{name}' for abi in MACHINES for name in ('libtmessages.49.so','libtwidget.so')}
        gate.require(expected<={x['path'] for x in libs},'Missing original genuine native components')
        # All ZIP payload hashes bind the later temporary test signer and final
        # signing operation to identical application contents.
        entries={}
        for member in z.infolist():
            if member.is_dir():continue
            gate.require(member.file_size<=gate.APK_MAX_MEMBER,'APK entry too large')
            h=hashlib.sha256()
            with z.open(member) as f:
                for block in iter(lambda:f.read(1024*1024),b''):h.update(block)
            entries[member.filename]=h.hexdigest()
        return {'unsignedApkSha256':hashlib.sha256(apk.read_bytes()).hexdigest(),'abis':sorted(MACHINES),
                'nativeLibraries':sorted(libs,key=lambda x:x['path']),'entrySha256':entries,
                'candidateEnginesAbsent':True,'attributionClosureVerified':False,'runtimeAcceptanceVerified':False}

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('apk',type=pathlib.Path);p.add_argument('evidence',type=pathlib.Path)
    a=p.parse_args();a.evidence.write_text(json.dumps(verify(a.apk),indent=2,sort_keys=True)+'\n')
    print('Official unsigned APK signature absence, genuine dual ABI and candidate exclusion structural checks passed')
