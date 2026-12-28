#!/usr/bin/env python3
"""Synthetic fixture tests for acceptance gate, NOT an Android runtime test."""
import contextlib, io, json, os, struct, tempfile, unittest, zipfile
from pathlib import Path
from unittest.mock import patch
import importlib.util
spec=importlib.util.spec_from_file_location("verify_telegram_apk", Path(__file__).with_name("verify-telegram-apk.py"))
gate=importlib.util.module_from_spec(spec); spec.loader.exec_module(gate)

def fake_dex(names,tail=b""):
    data=bytearray(112)
    data[:8]=b"dex\n035\0"
    n=len(names)
    strings=112; types=strings+n*4; classes=types+n*4
    data.extend(b"\0"*(4*n+4*n+32*n))
    for k,name in enumerate(names):
        raw=name.encode("ascii")
        assert len(raw)<128
        struct.pack_into("<I",data,strings+4*k,len(data))
        struct.pack_into("<I",data,types+4*k,k)
        struct.pack_into("<I",data,classes+32*k,k)
        data.extend(bytes([len(raw)])+raw+b"\0")
    for off,value in [(56,n),(60,strings),(64,n),(68,types),(96,n),(100,classes)]:
        struct.pack_into("<I",data,off,value)
    data.extend(tail)
    return data

MANIFEST='''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
 package="io.loom.next.telegrampreview" android:versionName="0.0.1-alpha-telegram-preview">
 <uses-permission android:name="android.permission.INTERNET"/>
 <uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
 <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
 <uses-permission android:name="android.permission.RECORD_AUDIO"/>
 <uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION"/>
 <uses-permission android:name="android.permission.ACCESS_FINE_LOCATION"/>
 <uses-permission android:name="android.permission.READ_MEDIA_AUDIO"/>
 <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32"/>
 <application android:name="org.telegram.messenger.LoomApplicationLoader" android:allowBackup="false"
 android:usesCleartextTraffic="false" android:debuggable="true">
 <activity android:name="org.telegram.ui.LaunchActivity" android:exported="true">
 <intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
 </activity></application></manifest>'''

class GateTests(unittest.TestCase):
    def run_fixture(self,manifest=MANIFEST,dex=None,assets=None,res=""):
        with tempfile.TemporaryDirectory() as tmp:
            d=Path(tmp);apk=d/"fixture.apk";baseline=d/"old.txt";evidence=d/"pass.json"
            baseline.write_text("\n".join(f'{x} = "fake-baseline-value-{x}";' for x in gate.CREDS),encoding="utf-8")
            with zipfile.ZipFile(apk,"w") as z:
                z.writestr("classes.dex",dex if dex is not None else fake_dex(sorted(gate.REQUIRED_CLASSES)))
                for name,payload in (assets or {}).items():z.writestr(name,payload)
            argv=["verify","--apk",str(apk),"--apkanalyzer","unused-1","--aapt","unused-2",
                "--baseline-buildvars",str(baseline),"--version","0.0.1-alpha-telegram-preview","--evidence",str(evidence)]
            with patch.object(gate,"tool",side_effect=[manifest,res]),patch.object(gate.sys,"argv",argv),contextlib.redirect_stdout(io.StringIO()):
                gate.main()
            return json.loads(evidence.read_text())
    def test_exact_good_structure(self):
        result=self.run_fixture()
        self.assertEqual(result["launcher"],"org.telegram.ui.LaunchActivity")
        self.assertEqual(result["classes"],sorted(gate.REQUIRED_CLASSES))
    def test_standalone_launcher_rejected(self):
        with self.assertRaisesRegex(ValueError,"Launcher"):
            self.run_fixture(MANIFEST.replace("org.telegram.ui.LaunchActivity","io.loom.next.bootstrap.NodeActivity"))
    def test_missing_original_chat_class_rejected(self):
        with self.assertRaisesRegex(ValueError,"Missing actual upstream classes"):
            self.run_fixture(dex=fake_dex(sorted(gate.REQUIRED_CLASSES-{"Lorg/telegram/ui/ChatActivity;"})))
    def test_cleartext_and_backup_rejected(self):
        for field in ("allowBackup","usesCleartextTraffic"):
            with self.assertRaises(ValueError):self.run_fixture(MANIFEST.replace(field+'="false"',field+'="true"'))
    def test_original_credentials_any_payload_rejected(self):
        with self.assertRaisesRegex(ValueError,"credential bundled"):
            self.run_fixture(dex=fake_dex(sorted(gate.REQUIRED_CLASSES),b"fake-baseline-value-APP_HASH"))
        with self.assertRaisesRegex(ValueError,"credential bundled"):
            self.run_fixture(assets={"lib/x86_64/native.so":"fake-baseline-value-GOOGLE_AUTH_CLIENT_ID".encode("utf-16le")})
    def test_firebase_init_or_project_resource_rejected(self):
        with self.assertRaisesRegex(ValueError,"Forbidden push"):
            self.run_fixture(MANIFEST.replace("</application>",'<provider android:name="com.google.firebase.provider.FirebaseInitProvider" android:exported="false"/></application>'))
        with self.assertRaisesRegex(ValueError,"credential.*resources"):
            self.run_fixture(res="resource string/google_app_id")
    def test_extra_export_rejected(self):
        with self.assertRaisesRegex(ValueError,"Unexpected exported"):
            self.run_fixture(MANIFEST.replace("</application>",'<activity android:name="some.OtherActivity" android:exported="true"/></application>'))
    def test_signature_only_receiver_permission(self):
        perm="io.loom.next.telegrampreview.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        manifest=MANIFEST.replace("<application",f'<permission android:name="{perm}" android:protectionLevel="signature" /><uses-permission android:name="{perm}"/><application')
        self.assertIn(perm,self.run_fixture(manifest)["permissions"])
        with self.assertRaisesRegex(ValueError,"Unexpected Android permission"):
            self.run_fixture(manifest.replace('protectionLevel="signature"', 'protectionLevel="normal"'))
    def test_only_legacy_bounded_audio_permissions(self):
        for manifest in (MANIFEST.replace(' android:maxSdkVersion="32"',''),MANIFEST.replace('android:maxSdkVersion="32"','android:maxSdkVersion="33"'),MANIFEST.replace('android.permission.READ_MEDIA_AUDIO','android.permission.READ_MEDIA_IMAGES'),MANIFEST.replace('<application','<uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE"/><application')):
            with self.assertRaises(ValueError):self.run_fixture(manifest)
    def test_private_notification_permission_without_background_service(self):
        self.assertIn("android.permission.POST_NOTIFICATIONS",self.run_fixture(MANIFEST)["permissions"])
        for p in ("android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_DATA_SYNC", "android.permission.WAKE_LOCK", "android.permission.RECEIVE_BOOT_COMPLETED"):
            with self.assertRaisesRegex(ValueError,"Unexpected Android permission"):self.run_fixture(MANIFEST.replace("<application",f'<uses-permission android:name="{p}"/><application'))
        with self.assertRaises(ValueError):self.run_fixture(MANIFEST.replace('<uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>',''))
    def test_foreground_location_only(self):
        with self.assertRaises(ValueError):self.run_fixture(MANIFEST.replace("<application",'<uses-permission android:name="android.permission.ACCESS_BACKGROUND_LOCATION"/><application'))
        with self.assertRaises(ValueError):self.run_fixture(MANIFEST.replace('<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION"/>', ""))
    def test_opaque_google_voice_verification_rejected(self):
        for extra in ("Lcom/google/android/search/verification/client/SearchActionVerificationClientActivity;",
                      "Lorg/telegram/messenger/GoogleVoiceClientService;"):
            with self.assertRaisesRegex(ValueError,"Opaque Google search-action verification"):
                self.run_fixture(dex=fake_dex(sorted(gate.REQUIRED_CLASSES | {extra})))
    def test_malformed_dex_rejected(self):
        with self.assertRaisesRegex(ValueError,"Invalid classes DEX"):
            self.run_fixture(dex=b"not a dex")

if __name__=="__main__":unittest.main()
