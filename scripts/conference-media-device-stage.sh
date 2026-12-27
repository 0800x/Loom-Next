#!/usr/bin/env bash
# Isolated actual Android SFU/TURN fixture. No user APK or production endpoint.
set -euo pipefail
umask 077
: "${ANDROID_HOME:?}" "${LOOM_TEST_NODE_CA:?}" "${LOOM_TEST_NODE_URL:?}"
[[ "$LOOM_TEST_NODE_URL" == https://127.0.0.1:18483 ]]
apk="${1:?test APK}" evidence="${2:?evidence directory}"
[[ -f "$apk" ]];mkdir -p "$evidence"
aapt="$ANDROID_HOME/build-tools/36.0.0/aapt"
package="$("$aapt" dump badging "$apk" | sed -n "s/^package: name='\([^']*\)'.*/\1/p")"
[[ "$package" == io.loom.next.conference.test ]]
adb root >/dev/null;adb wait-for-device
adb shell getprop ro.build.version.sdk | tr -d '\r' | grep -Fx 35
adb shell getprop ro.product.cpu.abi | tr -d '\r' | grep -Fx x86_64
adb install -r -t "$apk" | grep -Fx Success
runner="$(adb shell pm list instrumentation | tr -d '\r' | sed -n "s/^instrumentation:\($package\/[^ ]*\) (target=$package)$/\1/p")"
[[ "$runner" == "$package/androidx.test.runner.AndroidJUnitRunner" ]]
app_uid="$(adb shell cmd package list packages -U "$package" | tr -d '\r' | sed -n "s/^package:$package uid:\([0-9][0-9]*\)$/\1/p")"
[[ "$app_uid" =~ ^[0-9]+$ ]]
adb shell pm clear "$package" | grep -Fx Success
chain_uid=LOOM_CONF_UID;chain_global=LOOM_CONF_GLOBAL
tmp="$(mktemp -d)"
cleanup(){
 result=$?;trap - EXIT INT TERM
 adb shell am force-stop "$package" >/dev/null 2>&1 || true
 for family in 4 6;do
  table=iptables;[[ "$family" == 4 ]]||table=ip6tables
  adb shell "$table" -w 5 -D OUTPUT -m owner --uid-owner "$app_uid" -j "$chain_uid$family" >/dev/null 2>&1 || true
  adb shell "$table" -w 5 -D OUTPUT -j "$chain_global$family" >/dev/null 2>&1 || true
  adb shell "$table" -w 5 -F "$chain_uid$family" >/dev/null 2>&1 || true
  adb shell "$table" -w 5 -X "$chain_uid$family" >/dev/null 2>&1 || true
  adb shell "$table" -w 5 -F "$chain_global$family" >/dev/null 2>&1 || true
  adb shell "$table" -w 5 -X "$chain_global$family" >/dev/null 2>&1 || true
 done
 adb reverse --remove tcp:18483 >/dev/null 2>&1 || true
 rm -rf "$tmp"
 exit "$result"
}
trap cleanup EXIT;trap 'exit 130' INT;trap 'exit 143' TERM
for family in 4 6;do
 table=iptables;[[ "$family" == 4 ]]||table=ip6tables
 adb shell "$table" -w 5 -N "$chain_uid$family"
 adb shell "$table" -w 5 -N "$chain_global$family"
 if [[ "$family" == 4 ]];then
  # Only actual reverse Node TCP and the single explicitly approved real
  # coturn UDP listener via emulator host alias. No direct SFU sockets.
  adb shell "$table" -w 5 -A "$chain_uid$family" -d 127.0.0.1/32 -p tcp --dport 18483 -j RETURN
  adb shell "$table" -w 5 -A "$chain_uid$family" -d 10.0.2.2/32 -p udp --dport 17882 -j RETURN
  adb shell "$table" -w 5 -A "$chain_global$family" -d 10.0.2.2/32 -p udp --dport 17882 -j ACCEPT
 fi
 adb shell "$table" -w 5 -A "$chain_uid$family" -j REJECT
 adb shell "$table" -w 5 -A "$chain_global$family" -o lo -j ACCEPT
 adb shell "$table" -w 5 -A "$chain_global$family" -j REJECT
 adb shell "$table" -w 5 -I OUTPUT 1 -j "$chain_global$family"
 adb shell "$table" -w 5 -I OUTPUT 1 -m owner --uid-owner "$app_uid" -j "$chain_uid$family"
done
adb reverse tcp:18483 tcp:18483
cert="$(openssl x509 -in "$LOOM_TEST_NODE_CA" -outform DER | base64 -w0)"
# Keep raw instrument output private; only parsed marker counts and safe stage
# evidence are retained. The app has no capture permission and SDK logging OFF.
set +e
timeout --signal=TERM --kill-after=10s 240s adb shell am instrument -w -r -e class io.loom.next.conference.RealConferenceMediaInstrumentedTest -e loomTestNode "$LOOM_TEST_NODE_URL" -e loomTestCa "$cert" "$runner" >"$tmp/raw.txt" 2>&1
rc=$?
set -e
if ((rc!=0));then echo "Android conference instrumentation process failed ($rc)" >&2;exit 1;fi
for family in 4 6;do
 table=iptables;[[ "$family" == 4 ]]||table=ip6tables
 adb shell "$table" -w 5 -S OUTPUT | tr -d '\r' > "$tmp/output$family.txt"
 adb shell "$table" -w 5 -L "$chain_uid$family" -n -v -x | tr -d '\r' > "$tmp/ipv$family.txt"
done
python3 - "$tmp" "$evidence" "$app_uid" <<'PY'
import pathlib,sys,re,json
root=pathlib.Path(sys.argv[1]);out=pathlib.Path(sys.argv[2]);uid=sys.argv[3]
raw=(root/'raw.txt').read_text(errors='replace')
markers=['LoomConferenceActualSfu','LoomConferenceActualTurn','LoomConferenceMlsExporter','LoomConferenceGcmSyntheticPcm','LoomConferenceGrantRevoked','LoomConferenceDrain','LoomConferenceNoHardwareCapture']
# Raw Android runner status: exact single method, success 0, instrumentation
# completion -1, all actual markers, no skipped/failure. No pretty summary needed.
assert 'INSTRUMENTATION_STATUS: class=io.loom.next.conference.RealConferenceMediaInstrumentedTest' in raw
assert 'INSTRUMENTATION_STATUS: test=actualOriginalMlsSfuTurnEncryptedSyntheticPcmAndDrain' in raw
assert 'INSTRUMENTATION_STATUS: numtests=1' in raw
cases=[];block={}
for line in raw.splitlines():
    if line.startswith('INSTRUMENTATION_STATUS: '):
        key,sep,value=line[len('INSTRUMENTATION_STATUS: '):].partition('=')
        if sep:block[key]=value
    elif line.startswith('INSTRUMENTATION_STATUS_CODE: '):
        code=int(line.split(':',1)[1])
        if block.get('class')=='io.loom.next.conference.RealConferenceMediaInstrumentedTest' and block.get('test')=='actualOriginalMlsSfuTurnEncryptedSyntheticPcmAndDrain':cases.append(code)
        block={}
assert cases==[1,0], 'Exact sole real method start/success missing'
assert re.search(r'^INSTRUMENTATION_CODE: -1\s*$',raw,re.M)
assert not re.search(r'^INSTRUMENTATION_STATUS_CODE: -(?:[1-9]\d*)\s*$',raw,re.M)
assert all(raw.count('INSTRUMENTATION_STATUS: '+k+'=pass')==1 for k in markers)
counts={}
for family in ('4','6'):
    rules=[x.strip() for x in (root/f'output{family}.txt').read_text().splitlines() if x.startswith('-A OUTPUT ')]
    assert len(rules)>=2 and '--uid-owner '+uid in rules[0] and '-j LOOM_CONF_UID'+family in rules[0]
    assert rules[1]=='-A OUTPUT -j LOOM_CONF_GLOBAL'+family
    rows=[x.split() for x in (root/f'ipv{family}.txt').read_text().splitlines() if len(x.split())>3]
    accepted=[int(x[0]) for x in rows if x[2]=='RETURN'];blocked=[int(x[0]) for x in rows if x[2]=='REJECT']
    assert blocked==[0], 'Unauthorized guest application traffic attempted'
    if family=='4':assert len(accepted)==2 and all(n>0 for n in accepted)
    else:assert not accepted
    counts[family]=accepted
summary={'class':'io.loom.next.conference.RealConferenceMediaInstrumentedTest','method':'actualOriginalMlsSfuTurnEncryptedSyntheticPcmAndDrain','result':'pass','markers':{k:'pass' for k in markers},'NodeTcpPackets':counts['4'][0],'TurnUdpPackets':counts['4'][1],'offScopePackets':0}
(out/'conference-media-evidence.json').write_text(json.dumps(summary,indent=2)+'\n')
print(json.dumps(summary))
PY
