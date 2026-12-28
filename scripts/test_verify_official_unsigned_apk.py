#!/usr/bin/env python3
"""Synthetic verifier fixtures, not Android execution."""
import contextlib, importlib.util, io, json, pathlib, struct, tempfile, unittest, zipfile
from unittest.mock import patch
ROOT=pathlib.Path(__file__).parent
def load(name,path):
    spec=importlib.util.spec_from_file_location(name,ROOT/path)
    m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m);return m
base=load('base','test_verify_telegram_apk.py')
official=load('official','verify-official-unsigned-apk.py')
def elf(machine,align=16384):
    b=bytearray(120);b[:6]=b'\x7fELF\x02\x01';struct.pack_into('<H',b,18,machine)
    struct.pack_into('<Q',b,32,64);struct.pack_into('<HH',b,54,56,1)
    struct.pack_into('<IIQQQQQQ',b,64,1,5,0,0,0,120,120,align)
    return bytes(b)
class Official(unittest.TestCase):
    def fixture(self,root,extra=None,dex=None,wrong_elf=False):
        apk=root/'sample.apk'
        with zipfile.ZipFile(apk,'w') as z:
            z.writestr('classes.dex',dex or base.fake_dex(sorted(base.gate.REQUIRED_CLASSES)))
            for abi,machine in official.MACHINES.items():
                for n in ('libtmessages.49.so','libtwidget.so'):
                    z.writestr(f'lib/{abi}/{n}',elf(machine,4096 if wrong_elf else 16384))
            for n,b in (extra or {}).items():z.writestr(n,b)
        return apk
    def test_exact_unsigned_dual_abi(self):
        with tempfile.TemporaryDirectory() as td:
            out=official.verify(self.fixture(pathlib.Path(td)))
            self.assertEqual(out['abis'],['arm64-v8a','x86_64']);self.assertFalse(out['runtimeAcceptanceVerified']);self.assertFalse(out['attributionClosureVerified'])
    def test_reject_signature_and_candidate_and_abi(self):
        for extra in ({'META-INF/CERT.RSA':b'x'},{'lib/x86_64/libloom_mls.so':elf(62)},{'lib/x86/libother.so':elf(3)}):
            with tempfile.TemporaryDirectory() as td,self.assertRaises(ValueError):official.verify(self.fixture(pathlib.Path(td),extra))
        with tempfile.TemporaryDirectory() as td,self.assertRaises(ValueError):official.verify(self.fixture(pathlib.Path(td),wrong_elf=True))
        with tempfile.TemporaryDirectory() as td,self.assertRaises(ValueError):
            official.verify(self.fixture(pathlib.Path(td),dex=base.fake_dex(sorted(base.gate.REQUIRED_CLASSES|official.FORBIDDEN_CLASSES))))
    def test_existing_signing_magic_rejected(self):
        with tempfile.TemporaryDirectory() as td:
            apk=self.fixture(pathlib.Path(td))
            with zipfile.ZipFile(apk) as z:start=z.start_dir
            b=bytearray(apk.read_bytes());b[start:start]=b'APK Sig Block 42'
            e=b.rfind(b'PK\x05\x06')
            struct.pack_into('<I',b,e+16,start+16)
            apk.write_bytes(b)
            with self.assertRaisesRegex(ValueError,'signing block'):official.verify(apk)
    def test_official_manifest_and_debug_rejection(self):
        gate=base.gate
        m=base.MANIFEST.replace('io.loom.next.telegrampreview','io.loom.next').replace('0.0.1-alpha-telegram-preview','0.0.1-alpha').replace(' android:debuggable="true"','').replace('android:versionName=', 'android:versionCode="39" android:versionName=')
        with tempfile.TemporaryDirectory() as td:
            d=pathlib.Path(td);apk=self.fixture(d);baseline=d/'baseline';baseline.write_text('\n'.join(f'{x} = "fake-baseline-value-{x}";' for x in gate.CREDS))
            argv=['verify','--official-release','--apk',str(apk),'--apkanalyzer','a','--aapt','a','--baseline-buildvars',str(baseline),'--package','io.loom.next','--version','0.0.1-alpha','--evidence',str(d/'evidence.json')]
            with patch.object(gate,'tool',side_effect=[m,'']),patch.object(gate.sys,'argv',argv),contextlib.redirect_stdout(io.StringIO()):gate.main()
            for bad in (m.replace('<application','<application android:debuggable="true"'),m.replace('<application','<application android:testOnly="true"'),m.replace('versionCode="39"','versionCode="3"')):
                with patch.object(gate,'tool',side_effect=[bad,'']),patch.object(gate.sys,'argv',argv),self.assertRaises(ValueError):gate.main()
if __name__=='__main__':unittest.main()
