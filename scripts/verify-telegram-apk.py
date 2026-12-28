#!/usr/bin/env python3
"""Fail-closed structural gate for actual Telegram-derived Loom Android APK."""
import argparse, io, json, os, re, struct, subprocess, sys, xml.etree.ElementTree as ET, zipfile

ANDROID = "{http://schemas.android.com/apk/res/android}"
REQUIRED_CLASSES = {
    "Lorg/telegram/ui/LaunchActivity;",
    "Lorg/telegram/ui/DialogsActivity;",
    "Lorg/telegram/ui/ChatActivity;",
    "Lorg/telegram/ui/SettingsActivity;",
    "Lorg/telegram/ui/NotificationsSettingsActivity;",
    "Lorg/telegram/loom/LoomPrivateNotificationHost;",
    "Lio/loom/next/session/PrivateMessageNotifications;",
    "Lorg/telegram/ui/ProfileActivity;",
    "Lorg/telegram/ui/PhotoViewer;",
    "Lorg/telegram/ui/Components/ChatAttachAlert;",
    "Lorg/telegram/ui/Components/ChatAttachAlertAudioLayout;",
    "Lorg/telegram/ui/LocationActivity;",
    "Lorg/telegram/ui/Adapters/LocationActivityAdapter;",
    "Lio/loom/next/session/ForegroundLocationSource;",
    "Lorg/telegram/ui/Cells/SharedAudioCell;",
    "Lorg/telegram/loom/LoomLocalMusicPicker;",
    "Lorg/telegram/ui/Components/ChatAvatarContainer;",
    "Lorg/telegram/ui/Cells/ChatActionCell;",
    "Lorg/telegram/ui/Components/chat/layouts/ChatActivitySideControlsButtonsLayout;",
    "Lorg/telegram/ui/LoginActivity;",
    "Lorg/telegram/ui/Components/ChatReplyContainer;",
    "Lorg/telegram/ui/ContactsActivity;",
    "Lorg/telegram/ui/Adapters/ContactsAdapter;",
    "Lorg/telegram/ui/Adapters/DialogsAdapter;",
    "Lorg/telegram/ui/ChatActivity$ChatActivityAdapter;",
    "Lorg/telegram/ui/ChangeNameActivity;",
    "Lorg/telegram/ui/ActionBar/DrawerLayoutContainer;",
    "Lorg/telegram/ui/Adapters/DrawerLayoutAdapter;",
    "Lorg/telegram/ui/Cells/DrawerActionCell;",
    "Lorg/telegram/ui/Components/FragmentFloatingButton;",
    "Lorg/telegram/messenger/LoomApplicationLoader;",
    "Lorg/telegram/ui/Components/RecyclerListView;",
    "Lorg/telegram/ui/Cells/DialogCell;",
    "Lorg/telegram/ui/Cells/ChatMessageCell;",
    "Lorg/telegram/ui/Components/ChatActivityEnterViewAnimatedIconView;",
    "Lorg/telegram/ui/Components/SeekBarWaveform;",
    "Lio/loom/next/session/VoicePreparation;",
    "Lio/loom/next/session/VoiceDraftController;",
    "Lio/loom/next/session/VoiceMessagePlayer;",
}
CREDS = {"APP_HASH","SAFETYNET_KEY","GOOGLE_AUTH_CLIENT_ID","HUAWEI_APP_ID"}
BAD_COMPONENT = re.compile(r"(firebase|gcm|fcm|cloudmessaging|telegram\.messenger\.(?:push|gcm|firebase)|huawei\.hms)",re.I)
BAD_RES = re.compile(r"(?:google_app_id|gcm_defaultSenderId|default_web_client_id|google_api_key|google_crash_reporting_api_key|firebase_database_url|google_storage_bucket)", re.I)
APK_MAX_MEMBER=512*1024*1024

def require(condition,message):
    if not condition: raise ValueError(message)

def tool(*command):
    result=subprocess.run(command,capture_output=True,check=True)
    return result.stdout.decode("utf-8",errors="strict")

def classes(dex):
    require(len(dex)>=112 and dex[:4]==b"dex\n","Invalid classes DEX header")
    def u32(off):
        require(0<=off<=len(dex)-4,"DEX offset out of range")
        return struct.unpack_from("<I",dex,off)[0]
    strings_n,strings_off=u32(56),u32(60)
    types_n,types_off=u32(64),u32(68)
    classes_n,classes_off=u32(96),u32(100)
    require(strings_n<=len(dex)//4 and strings_off+strings_n*4<=len(dex),"Invalid DEX string table")
    require(types_n<=len(dex)//4 and types_off+types_n*4<=len(dex),"Invalid DEX type table")
    require(classes_n<=len(dex)//32 and classes_off+classes_n*32<=len(dex),"Invalid DEX class table")
    for pos in range(classes_n):
        type_index=u32(classes_off+32*pos)
        require(type_index<types_n,"Invalid DEX class type")
        string_index=u32(types_off+4*type_index)
        require(string_index<strings_n,"Invalid DEX class descriptor")
        start=u32(strings_off+4*string_index)
        # Each DEX descriptor is ASCII; the ULEB128 length prefix is at most 5 bytes.
        for _ in range(5):
            require(start<len(dex),"Invalid DEX descriptor offset")
            length_byte=dex[start];start+=1
            if length_byte<128:break
        else: raise ValueError("Invalid DEX descriptor length")
        end=dex.find(b"\x00",start,min(start+4096,len(dex)))
        require(end>start,"Invalid DEX descriptor")
        try: yield dex[start:end].decode("ascii")
        except UnicodeDecodeError: continue # Only required ASCII class names are used.

def component_name(name,package):
    if not name:return ""
    return package+name if name.startswith(".") else package+"."+name if "." not in name else name

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--apk",required=True)
    parser.add_argument("--apkanalyzer",required=True)
    parser.add_argument("--aapt",required=True)
    parser.add_argument("--baseline-buildvars",required=True,help="Exact upstream source, never stored in evidence")
    parser.add_argument("--package",default="io.loom.next.telegrampreview")
    parser.add_argument("--launcher",default="org.telegram.ui.LaunchActivity")
    parser.add_argument("--application",default="org.telegram.messenger.LoomApplicationLoader")
    parser.add_argument("--version",required=True)
    parser.add_argument("--official-release",action="store_true",help="Only exact non-debug official alpha; preview default unchanged")
    parser.add_argument("--evidence",required=True)
    args=parser.parse_args()
    manifest=ET.fromstring(tool(args.apkanalyzer,"manifest","print",args.apk))
    app=manifest.find("application");require(app is not None,"Missing application")
    attr=lambda node,name:node.get(ANDROID+name)
    require(manifest.get("package")==args.package,"Unexpected application ID")
    require(attr(manifest,"versionName")==args.version,"Unexpected preview version")
    require(component_name(attr(app,"name"),args.package)==args.application,"Wrong Application class")
    require(attr(app,"allowBackup")=="false" and not attr(app,"backupAgent"),"Backup must be explicitly disabled")
    require(attr(app,"usesCleartextTraffic")=="false","Cleartext must be explicitly disabled")
    require(attr(app,"sharedUserId") is None and attr(manifest,"sharedUserId") is None,"Shared UID forbidden")
    if args.official_release:
        require(args.package=="io.loom.next" and args.version=="0.0.1-alpha","Wrong official package/version")
        require(attr(manifest,"versionCode") in ("39","0x27"),"Wrong official afat versionCode")
        require(attr(app,"debuggable") in (None,"false"),"Official APK must not be debuggable")
        require(attr(app,"testOnly") in (None,"false"),"Official APK must not be test-only")
        require(not app.findall("profileable"),"Official APK must not be profileable")
        require(attr(app,"restoreAnyVersion") in (None,"false"),"Official APK must not restore arbitrary versions")
    else:
        require(attr(app,"debuggable")=="true","Expected distinct preview debug APK")
    require(attr(app,"networkSecurityConfig") is None,"Preview must not override platform trust (test trust stays in instrumentation)")
    permission_names=[attr(x,"name") for x in manifest if x.tag.startswith("uses-permission")]
    require("android.permission.INTERNET" in permission_names,"Loom Node requires INTERNET")
    require("android.permission.RECORD_AUDIO" in permission_names,"Actual voice capture requires microphone permission")
    require(permission_names.count("android.permission.READ_MEDIA_AUDIO")==1,"Actual scoped MediaStore Music requires one audio-only permission")
    storage=[x for x in manifest if x.tag.startswith("uses-permission") and attr(x,"name")=="android.permission.READ_EXTERNAL_STORAGE"]
    require(len(storage)==1 and attr(storage[0],"maxSdkVersion") in ("32","0x20"),"Legacy audio access must end at SDK32")
    require(permission_names.count("android.permission.ACCESS_COARSE_LOCATION")==1 and permission_names.count("android.permission.ACCESS_FINE_LOCATION")==1,"Explicit foreground GPS requires precise and coarse permissions")
    allowed_permissions={"android.permission.ACCESS_COARSE_LOCATION","android.permission.ACCESS_FINE_LOCATION","android.permission.INTERNET","android.permission.ACCESS_NETWORK_STATE","android.permission.RECORD_AUDIO","android.permission.READ_MEDIA_AUDIO","android.permission.READ_EXTERNAL_STORAGE"}
    if args.package == "io.loom.next.lockcandidate" and args.version == "0.0.1-alpha-telegram-lock-candidate":
        require(permission_names.count("android.permission.USE_BIOMETRIC")==1,"Internal app-lock requires system biometric permission")
        allowed_permissions.add("android.permission.USE_BIOMETRIC")
    require(permission_names.count("android.permission.POST_NOTIFICATIONS")==1,"Private foreground notifications require explicit system permission")
    allowed_permissions.add("android.permission.POST_NOTIFICATIONS")
    # AndroidX may generate a package-local dynamic receiver guard. It is safe
    # only if the same manifest declares it as signature-protected.
    self_permission=args.package+".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
    if any(attr(x,"name")==self_permission and attr(x,"protectionLevel") in ("signature","0x2","2") for x in manifest.findall("permission")):
        allowed_permissions.add(self_permission)
    require(all(p in allowed_permissions for p in permission_names),"Unexpected Android permission(s)")
    exported=[]
    launcher=[]
    for node in app:
        if node.tag in {"activity","activity-alias","service","receiver","provider"}:
            name=component_name(attr(node,"name"),args.package)
            require(name and not BAD_COMPONENT.search(name),"Forbidden push/FCM/Telegram component")
            # Android providers have implicit export defaults on legacy target SDKs.
            require(attr(node,"exported") in ("true","false"),"Every component must explicitly declare exported")
            if attr(node,"exported")=="true": exported.append((node.tag,name))
            for intent in node.findall("intent-filter"):
                acts={attr(x,"name") for x in intent.findall("action")}
                cats={attr(x,"name") for x in intent.findall("category")}
                if "android.intent.action.MAIN" in acts and "android.intent.category.LAUNCHER" in cats:
                    launcher.append((node.tag,name))
        if node.tag=="meta-data":
            require(not BAD_COMPONENT.search(attr(node,"name") or ""),"Forbidden automatic Firebase metadata")
    require(launcher==[("activity",args.launcher)],"Launcher is not the genuine Telegram LaunchActivity")
    require(exported==[("activity",args.launcher)],"Unexpected exported Android component")
    require(not BAD_RES.search(tool(args.aapt,"dump","resources",args.apk)),"FCM/Google credentials resources present")
    with open(args.baseline_buildvars,encoding="utf-8") as source:
        baseline=source.read()
    secrets=[]
    for name in sorted(CREDS):
        match=re.search(r"\b"+name+r"\s*=\s*\"([^\"]+)\"",baseline)
        require(match is not None,"Pinned baseline credential declaration missing: "+name)
        secrets.append((name,match.group(1).encode("utf-8"),match.group(1).encode("utf-16le")))
    found_classes=set()
    with zipfile.ZipFile(args.apk) as apk:
        names=apk.namelist()
        require(len(names)==len(set(names)),"Duplicate APK ZIP entries")
        for member in apk.infolist():
            if member.is_dir():continue
            require(member.file_size<=APK_MAX_MEMBER,"APK member exceeds scanner bound")
            if re.fullmatch(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex",member.filename):
                dex=apk.read(member);found_classes.update(classes(dex))
                for label,utf8,utf16 in secrets:
                    require(utf8 not in dex and utf16 not in dex,"Original Telegram credential bundled: "+label)
            else:
                # Stream all other APK payloads; do not print secret bytes.
                max_len=max(len(u16) for _,_,u16 in secrets);tail=b""
                with apk.open(member) as f:
                    while True:
                        block=f.read(1024*1024)
                        if not block:break
                        scan=tail+block
                        for label,utf8,utf16 in secrets:
                            require(utf8 not in scan and utf16 not in scan,"Original Telegram credential bundled: "+label)
                        tail=scan[-max_len:]
    # These original standalone Google voice verification classes and opaque
    # embedded AAR are not needed by the genuine Loom variant.
    require(not any(c.startswith("Lcom/google/android/search/verification/") or
                    c in {"Lorg/telegram/messenger/GoogleVoiceClientActivity;", "Lorg/telegram/messenger/GoogleVoiceClientService;"}
                    for c in found_classes), "Opaque Google search-action verification classes bundled")
    missing=REQUIRED_CLASSES-found_classes
    require(not missing,"Missing actual upstream classes: "+", ".join(sorted(missing)))
    evidence={"apk":os.path.basename(args.apk),"package":args.package,"launcher":args.launcher,"application":args.application,
        "version":args.version,"officialRelease":args.official_release,"classes":sorted(REQUIRED_CLASSES),"permissions":sorted(permission_names),"exported":exported,
        "allowBackup":False,"usesCleartextTraffic":False,"knownOriginalCredentialsAbsent":True,"firebaseCredentialResourcesAbsent":True,
        "note":"Structural only. Runtime launcher, actual fragment use and egress must pass independent gates."}
    with open(args.evidence,"w",encoding="utf-8") as file:json.dump(evidence,file,indent=2)
    print("Genuine Telegram APK structural gate passed")

if __name__=="__main__":
    try:main()
    except (ValueError,ET.ParseError,zipfile.BadZipFile,subprocess.CalledProcessError) as e:
        print("Telegram APK gate failed: "+str(e),file=sys.stderr);sys.exit(1)
