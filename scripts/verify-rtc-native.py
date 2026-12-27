#!/usr/bin/env python3
"""Check exact AAR-native bytes in the isolated test APK(s) and real JUnit result."""
import argparse, hashlib, pathlib, struct, zipfile, xml.etree.ElementTree as ET
HASH = "7f397209478d71e922b8d7458449899bf1e205ac11dead655d5807468878cd55"
LIB = "liblkjingle_peerconnection_so.so"
ABIS = {"arm64-v8a":183, "x86_64":62}
TEST = "io.loom.next.rtc.DirectRtcNativeInstrumentedTest"
METHOD = "actualLocalNativeDtlsSctpAndAuthorizationRevocation"
def require(v, msg):
    if not v: raise SystemExit(msg)
def elf(data, machine):
    require(data[:6] == b"\x7fELF\x02\x01", "Not little-endian ELF64")
    require(struct.unpack_from("<H",data,18)[0] == machine, "Wrong ELF machine")
    off=struct.unpack_from("<Q",data,32)[0]; size,num=struct.unpack_from("<HH",data,54)
    loads=0
    for i in range(num):
        row=struct.unpack_from("<IIQQQQQQ",data,off+i*size)
        if row[0]==1:
            loads+=1
            require(row[-1]>=16384 and row[2]%16384==row[3]%16384,"Incorrect ELF page alignment")
    require(loads>0,"No ELF LOAD segments")
def main():
    p=argparse.ArgumentParser();p.add_argument("--aar",type=pathlib.Path);p.add_argument("--apk-dir",type=pathlib.Path);p.add_argument("--results",type=pathlib.Path);a=p.parse_args()
    if a.aar:
        require(hashlib.sha256(a.aar.read_bytes()).hexdigest()==HASH,"Unexpected WebRTC AAR")
        expected={}
        with zipfile.ZipFile(a.aar) as z:
            for abi,machine in ABIS.items():
                b=z.read(f"jni/{abi}/{LIB}");elf(b,machine);expected[abi]=hashlib.sha256(b).digest()
        require(a.apk_dir is not None,"Missing APK directory")
        found=set()
        for apk in a.apk_dir.rglob("*.apk"):
            with zipfile.ZipFile(apk) as z:
                libs=[n for n in z.namelist() if n.startswith("lib/") and n.endswith(".so")]
                require(not any("tmessages" in n.lower() or "tgvoip" in n.lower() for n in libs),"Telegram native code in isolated test APK")
                for name in libs:
                    if not name.endswith("/"+LIB):continue
                    abi=name.split("/")[1]
                    require(abi in expected,"Unexpected RTC ABI")
                    data=z.read(name);elf(data,ABIS[abi]);require(hashlib.sha256(data).digest()==expected[abi],"AAR native bytes changed")
                    found.add(abi)
        require(found==set(ABIS),"Both approved RTC native ABIs not packaged")
        print("Exact WebRTC AAR and ARM64/x86_64 ELF bytes verified")
    if a.results:
        cases=[]
        for f in a.results.rglob("*.xml"):
            for node in ET.parse(f).iter("testcase"):
                if node.get("classname")==TEST and node.get("name")==METHOD:cases.append(node)
        require(len(cases)==1,"Exact Android native RTC test missing or duplicate")
        require(not any(cases[0].find(k) is not None for k in ("failure","error","skipped")),"Android native RTC test did not pass")
        print("Actual Android native RTC test passed")
if __name__=="__main__":main()
