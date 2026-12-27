#!/usr/bin/env bash
# Disposable real original Node + genuine call UI. Guest-only firewall allows
# actual reciprocal RTC on local interface and test Node loopback, nothing else.
set -euo pipefail
ADB_BIN="$(command -v adb)"
# Bound the host transport too: iptables -w only bounds a guest lock, not adbd.
adb() { timeout --kill-after=5s "${LOOM_ADB_TIMEOUT:-30}s" "$ADB_BIN" "$@"; }
phase() { printf 'LoomShellStage: %s
' "$*"; }
PACKAGE=io.loom.next.callscandidate
LAUNCHER=org.telegram.ui.LaunchActivity
TEST=org.telegram.ui.LoomTelegramCallEndToEndTest#genuinePinnedDirectCallAndMediaConsent
[[ "${LOOM_TEST_NODE_URL:-}" == https://127.0.0.1:17483 && -r "${LOOM_TEST_NODE_CA:-}" && $# -eq 3 ]] || { echo 'Refuse non-disposable call target' >&2; exit 1; }
apk="$1"; tests="$2"; evidence="$3";mkdir -p "$evidence"
runner="$("$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer" manifest print "$tests" | python3 -c '
import sys,xml.etree.ElementTree as ET
x=ET.fromstring(sys.stdin.read());a="{http://schemas.android.com/apk/res/android}";i=x.findall("instrumentation")
assert len(i)==1 and i[0].get(a+"targetPackage")=="io.loom.next.callscandidate"
assert i[0].get(a+"name")=="androidx.test.runner.AndroidJUnitRunner"
print(x.get("package")+"/"+i[0].get(a+"name"))')"
phase emulator-root-provisioning
rooted=false
for attempt in 1 2 3 4 5; do
  timeout --kill-after=5s 45s "$ADB_BIN" wait-for-device || true; timeout --kill-after=5s 30s "$ADB_BIN" root || true
  if timeout --kill-after=5s 45s "$ADB_BIN" wait-for-device && [[ "$(timeout --kill-after=5s 10s "$ADB_BIN" shell id -u 2>/dev/null | tr -d '\r')" == 0 ]]; then rooted=true;break;fi
  sleep 3
done
[[ "$rooted" == true ]] || { echo 'Rooted disposable emulator required' >&2; exit 1; }
adb shell getprop ro.build.version.sdk | tr -d '\r' | grep -Fx 35
adb shell getprop ro.product.cpu.abi | tr -d '\r' | grep -Fx x86_64
phase install-application; LOOM_ADB_TIMEOUT=240 adb install -r -t "$apk";phase install-instrumentation; LOOM_ADB_TIMEOUT=120 adb install -r -t "$tests"
app_uid="$(adb shell cmd package list packages -U "$PACKAGE" | tr -d '\r' | awk -v p="package:$PACKAGE" '$1==p && $2 ~ /^uid:[0-9]+$/ {sub(/^uid:/,"",$2);print $2}')"
[[ "$app_uid" =~ ^[0-9]+$ && "$app_uid" -ge 10000 ]]
cleanup(){
 result=$?;trap - EXIT INT TERM
 LOOM_ADB_TIMEOUT=8
 phase "device-cleanup-exit=$result"
 adb shell am force-stop "$PACKAGE" >/dev/null 2>&1 || true
 if [[ "$result" -ne 0 ]];then adb logcat -d -b crash -v threadtime -t 500 > "$evidence/android-crash.txt" 2>&1 || true;fi
 for family in 4 6;do
  table=iptables;[[ "$family" == 4 ]]||table=ip6tables
  adb shell "$table" -w 5 -D OUTPUT -m owner --uid-owner "$app_uid" -j LOOM_CALL_UID$family >/dev/null 2>&1 || true
  adb shell "$table" -w 5 -D OUTPUT -j LOOM_CALL_GLOBAL$family >/dev/null 2>&1 || true
  adb shell "$table" -w 5 -F LOOM_CALL_UID$family >/dev/null 2>&1 || true
  adb shell "$table" -w 5 -X LOOM_CALL_UID$family >/dev/null 2>&1 || true
  adb shell "$table" -w 5 -F LOOM_CALL_GLOBAL$family >/dev/null 2>&1 || true
  adb shell "$table" -w 5 -X LOOM_CALL_GLOBAL$family >/dev/null 2>&1 || true
 done
 adb reverse --remove tcp:17483 >/dev/null 2>&1 || true
 exit "$result"
}
trap cleanup EXIT;trap 'exit 130' INT;trap 'exit 143' TERM
phase firewall-install
for family in 4 6;do
 table=iptables;[[ "$family" == 4 ]]||table=ip6tables
 adb shell "$table" -w 5 -N LOOM_CALL_UID$family
 adb shell "$table" -w 5 -N LOOM_CALL_GLOBAL$family
 if [[ "$family" == 4 ]];then adb shell "$table" -w 5 -A LOOM_CALL_UID4 -d 127.0.0.1/32 -p tcp --dport 17483 -j RETURN;fi
 # Actual native ICE uses an address on this same emulator. On Linux the local
 # routing table selects lo for packets destined to its own interface address.
 adb shell "$table" -w 5 -A LOOM_CALL_UID$family -o lo -j RETURN
 adb shell "$table" -w 5 -A LOOM_CALL_UID$family -j REJECT
 adb shell "$table" -w 5 -A LOOM_CALL_GLOBAL$family -o lo -j ACCEPT
 adb shell "$table" -w 5 -A LOOM_CALL_GLOBAL$family -j REJECT
 adb shell "$table" -w 5 -I OUTPUT 1 -j LOOM_CALL_GLOBAL$family
 adb shell "$table" -w 5 -I OUTPUT 1 -m owner --uid-owner "$app_uid" -j LOOM_CALL_UID$family
done
adb reverse tcp:17483 tcp:17483
counters(){
 local phase="$1"
 for family in 4 6;do
  table=iptables;[[ "$family" == 4 ]]||table=ip6tables
  adb shell "$table" -w 5 -S OUTPUT | tr -d '\r' > "$evidence/$phase-output$family.txt"
  adb shell "$table" -w 5 -L LOOM_CALL_UID$family -n -v -x | tr -d '\r' > "$evidence/$phase-ipv$family.txt"
 done
 python3 - "$evidence" "$phase" "$app_uid" <<'PY'
import sys,pathlib
root=pathlib.Path(sys.argv[1]);phase,uid=sys.argv[2:]
for family in ('4','6'):
    rules=[x.strip() for x in (root/f'{phase}-output{family}.txt').read_text().splitlines() if x.startswith('-A OUTPUT ')]
    assert len(rules)>=2 and '--uid-owner '+uid in rules[0] and '-j LOOM_CALL_UID'+family in rules[0], 'UID isolation not first'
    assert rules[1]=='-A OUTPUT -j LOOM_CALL_GLOBAL'+family, 'Global egress isolation not second'
def counts(family):
    rows=[x.split() for x in (root/f'{phase}-ipv{family}.txt').read_text().splitlines() if len(x.split())>3]
    allowed=[int(x[0]) for x in rows if x[2]=='RETURN'];blocked=[int(x[0]) for x in rows if x[2]=='REJECT']
    assert len(blocked)==1 and blocked[0]==0, 'Unauthorized off-loopback application packet attempted'
    return allowed
v4,v6=counts('4'),counts('6');assert len(v4)==2 and len(v6)==1
if phase=='coldstart':assert sum(v4+v6)==0,'Cold start unexpectedly initiated network/RTC'
else:assert v4[0]>0 and v4[1]+v6[0]>0,'Missing real Node and local native RTC packets'
print(phase,'Node TCP packets',v4[0],'local RTC/loopback packets',v4[1]+v6[0],'off-loopback app packets',0)
PY
}
phase coldstart-clear; adb shell pm clear "$PACKAGE" | grep -Fx Success
timeout --kill-after=10s 60s "$ADB_BIN" shell am start -W -n "$PACKAGE/$LAUNCHER" | tee "$evidence/coldstart-launch.txt"
grep -Fx 'Status: ok' "$evidence/coldstart-launch.txt";sleep 15
adb shell dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity|ResumedActivity' > "$evidence/coldstart-resumed.txt"
grep -F "$PACKAGE/$LAUNCHER" "$evidence/coldstart-resumed.txt"
adb shell am force-stop "$PACKAGE";counters coldstart;adb shell pm clear "$PACKAGE" | grep -Fx Success
phase exact-instrumentation-start
cert="$(openssl x509 -in "$LOOM_TEST_NODE_CA" -outform DER | base64 -w0)"
timeout --kill-after=20s 900s "$ADB_BIN" shell am instrument -w -r -e class "$TEST" -e loomTestNode "$LOOM_TEST_NODE_URL" -e loomTestCa "$cert" "$runner" | tr -d '\r' | tee "$evidence/instrumentation.txt"
phase exact-instrumentation-result-verification
python3 scripts/verify-call-ui-instrumentation.py "$evidence/instrumentation.txt"
adb shell am force-stop "$PACKAGE";counters e2e
