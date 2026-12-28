#!/usr/bin/env bash
# Called only by scripts/with-staging-node.sh (real pinned disposable Node).
set -euo pipefail
ADB_BIN="$(command -v adb)"
# Bound the host transport too: iptables -w only bounds a guest lock, not adbd.
adb() { timeout --kill-after=5s "${LOOM_ADB_TIMEOUT:-30}s" "$ADB_BIN" "$@"; }
phase() { printf 'LoomShellStage: %s
' "$*"; }
PACKAGE=io.loom.next.telegrampreview
VERSION=0.0.1-alpha-telegram-preview
combined_gate="${LOOM_COMBINED_CANDIDATE:-false}"
case "$combined_gate" in
  true)
    [[ "${LOOM_EMULATOR_ONLY:-false}" == true ]] || { echo 'Combined candidate requires isolated emulator-only mode' >&2; exit 2; }
    PACKAGE=io.loom.next.callscandidate
    VERSION=0.0.1-alpha-telegram-calls-candidate ;;
  false) ;;
  *) echo 'Invalid combined candidate gate mode' >&2; exit 2 ;;
esac
LAUNCHER=org.telegram.ui.LaunchActivity
TEST=org.telegram.ui.LoomTelegramEndToEndTest#genuineTelegramLauncherAndBidirectionalDirectText
group_gate="${LOOM_GROUP_GATE:-false}"
forward_gate="${LOOM_FORWARD_GATE:-false}"
controls_gate="${LOOM_CONTROLS_GATE:-false}"
location_gate="${LOOM_LOCATION_GATE:-false}"
notification_gate="${LOOM_NOTIFICATION_GATE:-false}"
instrument_timeout=900s
case "$group_gate:$forward_gate:$controls_gate:$location_gate:$notification_gate" in
  true:false:false:false:false) TEST=org.telegram.ui.LoomTelegramGroupEndToEndTest#genuineGroupCreateAndBidirectionalMlsText ;;
  false:true:false:false:false) TEST=org.telegram.ui.LoomTelegramForwardEndToEndTest#genuineForwardToPinnedDirectTarget ;;
  false:false:true:false:false) TEST=org.telegram.ui.LoomTelegramDirectControlsEndToEndTest#genuineEncryptedDirectReactionEditDelete ;;
  false:false:false:true:false) TEST=org.telegram.ui.LoomTelegramLocationEndToEndTest#genuineStaticLocationPermissionAndPrivateViewer ;;
  false:false:false:false:true)
    # The consolidated universal APK is also tested only in a rooted disposable
    # API35 x86_64 emulator (verified below), with the same package and permissions.
    case "${LOOM_EMULATOR_ONLY:-false}:${LOOM_FULL_UI_SUITE:-false}" in
      true:false|false:true) ;;
      *) echo 'Notification gate requires rapid x86_64 or consolidated universal acceptance' >&2; exit 2 ;;
    esac
    TEST=org.telegram.ui.LoomTelegramNotificationEndToEndTest#genuineForegroundPrivateNotification
    instrument_timeout=600s ;;
  false:false:false:false:false) ;;
  *) echo 'Unknown or conflicting gate' >&2; exit 2 ;;
esac
[[ "${LOOM_TEST_NODE_URL:-}" == https://127.0.0.1:17483 ]] || { echo 'Refuse non-loopback staging URL' >&2; exit 1; }
[[ -f "${LOOM_TEST_NODE_CA:-}" && $# -eq 3 ]] || { echo 'Usage: stage APK TEST_APK EVIDENCE_DIR' >&2; exit 1; }
apk="$1"; tests="$2"; evidence="$3"
mkdir -p "$evidence"
[[ -s "$apk" && -s "$tests" ]]
apkanalyzer="$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
if [[ "$notification_gate" == true || "$combined_gate" == true ]]; then
  # Reconfirm exact application and requested permission on the unchanged APK.
  # The upstream structural gate and the same-SHA checks are also mandatory.
  "$apkanalyzer" manifest print "$apk" | python3 -c '
import sys,xml.etree.ElementTree as ET
m=ET.fromstring(sys.stdin.read());a="{http://schemas.android.com/apk/res/android}"
assert m.get("package")==sys.argv[1], "Wrong preview application"
assert m.get(a+"versionName")==sys.argv[2], "Wrong preview version"
app=m.find("application");assert app is not None and app.get(a+"allowBackup")=="false" and app.get(a+"usesCleartextTraffic")=="false"
permissions=[n.get(a+"name") for n in m if n.tag.startswith("uses-permission")]
assert permissions.count("android.permission.POST_NOTIFICATIONS")==1, "Missing/duplicate notification runtime permission"
assert not any(p and (p.startswith("android.permission.FOREGROUND_SERVICE") or p in {"android.permission.WAKE_LOCK","android.permission.RECEIVE_BOOT_COMPLETED","android.permission.ACCESS_BACKGROUND_LOCATION"}) for p in permissions), "Unexpected background service or location permission"
print("Exact genuine preview foreground-only notification manifest verified")' "$PACKAGE" "$VERSION" | tee "$evidence/notification-manifest.txt"
fi
# Validate the actual instrumentation targets the exact APK, not the rejected standalone app.
runner="$("$apkanalyzer" manifest print "$tests" | python3 -c '
import sys,xml.etree.ElementTree as ET
x=ET.fromstring(sys.stdin.read());a="{http://schemas.android.com/apk/res/android}"
tests=x.findall("instrumentation")
assert len(tests)==1 and tests[0].get(a+"targetPackage")==sys.argv[1]
name=tests[0].get(a+"name")
assert name=="androidx.test.runner.AndroidJUnitRunner"
print(x.get("package")+"/"+name)
' "$PACKAGE")"
# Hosted emulator adbd occasionally closes immediately after boot. Retry only
# provisioning, before installing/launching the APK; root is still mandatory.
phase emulator-root-provisioning
rooted=false
for attempt in 1 2 3 4 5; do
  timeout --kill-after=5s 45s "$ADB_BIN" wait-for-device || true
  timeout --kill-after=5s 30s "$ADB_BIN" root || true
  if timeout --kill-after=5s 45s "$ADB_BIN" wait-for-device && [[ "$(timeout --kill-after=5s 10s "$ADB_BIN" shell id -u 2>/dev/null | tr -d '\r')" == 0 ]]; then
    rooted=true
    break
  fi
  sleep 3
done
if [[ "$rooted" != true ]]; then
  adb devices -l > "$evidence/adb-provisioning.txt" 2>&1 || true
  echo 'Rooted disposable emulator required for network isolation' >&2
  exit 1
fi
if [[ "$notification_gate" == true || "$combined_gate" == true ]]; then
  phase exact-disposable-emulator
  serial="$(adb get-serialno | tr -d '\r')"
  [[ "$serial" =~ ^emulator-[0-9]+$ ]]
  [[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
  [[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" == 35 ]]
  [[ "$(adb shell getprop ro.product.cpu.abi | tr -d '\r')" == x86_64 ]]
fi
adb shell am force-stop "$PACKAGE" || true
phase install-application; LOOM_ADB_TIMEOUT=240 adb install -r -t "$apk"
phase install-instrumentation; LOOM_ADB_TIMEOUT=120 adb install -r -t "$tests"
app_uid="$(adb shell cmd package list packages -U "$PACKAGE" | tr -d '\r' | awk -v p="package:$PACKAGE" '$1==p && $2 ~ /^uid:[0-9]+$/ {sub(/^uid:/,"",$2);print $2}')"
[[ "$app_uid" =~ ^[0-9]+$ && "$app_uid" -ge 10000 ]] || { echo 'Exact non-system app UID unavailable' >&2; exit 1; }
echo "App UID: $app_uid"
# Device firewall: app UID is allowed only the real disposable Node IPv4 loopback
# TCP port. Reject rather than merely detect every other app IP packet, and
# additionally reject all non-loopback guest egress (including system resolvers).
# No host firewall changes. Guest is a disposable CI emulator.
gps_pid=""
cleanup() {
  result=$?
  trap - EXIT INT TERM
  LOOM_ADB_TIMEOUT=8
  phase "device-cleanup-exit=$result"
  if [[ -n "$gps_pid" ]] && jobs -pr | grep -Fxq "$gps_pid"; then kill -TERM "$gps_pid" 2>/dev/null || true; wait "$gps_pid" 2>/dev/null || true; fi
  if [[ "$result" -ne 0 ]]; then
    # Crash buffer only, from this disposable emulator. Preserve a concrete
    # startup/renderer stack trace without dumping unrelated/logged UI content.
    adb logcat -d -b crash -v threadtime -t 500 > "$evidence/android-crash.txt" 2>&1 || true
    adb shell dumpsys activity exit-info "$PACKAGE" > "$evidence/android-exit-info.txt" 2>&1 || true
    adb shell iptables -w 5 -vnx -L LOOM_CI_UID4 > "$evidence/failure-uid4-counters.txt" 2>&1 || true
    adb shell ip6tables -w 5 -vnx -L LOOM_CI_UID6 > "$evidence/failure-uid6-counters.txt" 2>&1 || true
  fi
  adb shell am force-stop "$PACKAGE" >/dev/null 2>&1 || true
  adb shell iptables -w 5 -D OUTPUT -m owner --uid-owner "$app_uid" -j LOOM_CI_UID4 >/dev/null 2>&1 || true
  adb shell iptables -w 5 -D OUTPUT -j LOOM_CI_GLOBAL4 >/dev/null 2>&1 || true
  adb shell iptables -w 5 -F LOOM_CI_UID4 >/dev/null 2>&1 || true
  adb shell iptables -w 5 -X LOOM_CI_UID4 >/dev/null 2>&1 || true
  adb shell iptables -w 5 -F LOOM_CI_GLOBAL4 >/dev/null 2>&1 || true
  adb shell iptables -w 5 -X LOOM_CI_GLOBAL4 >/dev/null 2>&1 || true
  adb shell ip6tables -w 5 -D OUTPUT -m owner --uid-owner "$app_uid" -j LOOM_CI_UID6 >/dev/null 2>&1 || true
  adb shell ip6tables -w 5 -D OUTPUT -j LOOM_CI_GLOBAL6 >/dev/null 2>&1 || true
  adb shell ip6tables -w 5 -F LOOM_CI_UID6 >/dev/null 2>&1 || true
  adb shell ip6tables -w 5 -X LOOM_CI_UID6 >/dev/null 2>&1 || true
  adb shell ip6tables -w 5 -F LOOM_CI_GLOBAL6 >/dev/null 2>&1 || true
  adb shell ip6tables -w 5 -X LOOM_CI_GLOBAL6 >/dev/null 2>&1 || true
  adb reverse --remove tcp:17483 >/dev/null 2>&1 || true
  exit "$result"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
phase firewall-install
adb shell iptables -w 5 -N LOOM_CI_UID4
adb shell iptables -w 5 -N LOOM_CI_GLOBAL4
adb shell ip6tables -w 5 -N LOOM_CI_UID6
adb shell ip6tables -w 5 -N LOOM_CI_GLOBAL6
adb shell iptables -w 5 -A LOOM_CI_UID4 -d 127.0.0.1/32 -p tcp --dport 17483 -j RETURN
adb shell iptables -w 5 -A LOOM_CI_UID4 -j REJECT
adb shell ip6tables -w 5 -A LOOM_CI_UID6 -j REJECT
adb shell iptables -w 5 -A LOOM_CI_GLOBAL4 -o lo -j ACCEPT
adb shell iptables -w 5 -A LOOM_CI_GLOBAL4 -j REJECT
adb shell ip6tables -w 5 -A LOOM_CI_GLOBAL6 -o lo -j ACCEPT
adb shell ip6tables -w 5 -A LOOM_CI_GLOBAL6 -j REJECT
adb shell iptables -w 5 -I OUTPUT 1 -j LOOM_CI_GLOBAL4
adb shell ip6tables -w 5 -I OUTPUT 1 -j LOOM_CI_GLOBAL6
adb shell iptables -w 5 -I OUTPUT 1 -m owner --uid-owner "$app_uid" -j LOOM_CI_UID4
adb shell ip6tables -w 5 -I OUTPUT 1 -m owner --uid-owner "$app_uid" -j LOOM_CI_UID6
adb reverse tcp:17483 tcp:17483
# Record and validate packet counters rather than infer egress from log messages.
counters(){
  prefix="$1"
  # Check the firewall is still first in OUTPUT after Android network-state changes.
  adb shell iptables -w 5 -S OUTPUT | tr -d '\r' > "$evidence/$prefix-output4.txt"
  adb shell ip6tables -w 5 -S OUTPUT | tr -d '\r' > "$evidence/$prefix-output6.txt"
  python3 - "$evidence/$prefix-output4.txt" "$evidence/$prefix-output6.txt" "$app_uid" <<'PYRULE'
import sys
a,b,uid=sys.argv[1:]
for path,family in [(a,"4"),(b,"6")]:
    rules=[line.strip() for line in open(path) if line.startswith("-A OUTPUT ")]
    assert len(rules)>=2 and "--uid-owner "+uid in rules[0] and "-j LOOM_CI_UID"+family in rules[0], "Per-UID firewall no longer first"
    assert rules[1]=="-A OUTPUT -j LOOM_CI_GLOBAL"+family, "Global egress firewall no longer second"
PYRULE
  adb shell iptables -w 5 -L LOOM_CI_UID4 -n -v -x | tr -d '\r' > "$evidence/$prefix-ipv4.txt"
  adb shell ip6tables -w 5 -L LOOM_CI_UID6 -n -v -x | tr -d '\r' > "$evidence/$prefix-ipv6.txt"
  python3 - "$evidence/$prefix-ipv4.txt" "$evidence/$prefix-ipv6.txt" "$prefix" <<'PY'
import sys
a,b,phase=sys.argv[1:]
def rule(file,target):
    lines=[x.split() for x in open(file) if len(x.split())>3 and x.split()[2]==target]
    assert len(lines)==1, "Missing exact network firewall rule"
    return int(lines[0][0])
assert rule(a,"REJECT")==0 and rule(b,"REJECT")==0, "Off-node app IP packets were attempted"
allowed=rule(a,"RETURN")
if phase=="coldstart": assert allowed==0, "Cold start unexpectedly contacted even the test Node before user selection"
elif phase=="e2e": assert allowed>0, "No real Node TCP packets observed during E2E"
print(phase,"Node packets",allowed,"off-node app packets",0)
PY
}
phase coldstart-clear; adb shell pm clear "$PACKAGE" | grep -Fx 'Success'
timeout --kill-after=10s 60s "$ADB_BIN" shell am start -W -n "$PACKAGE/$LAUNCHER" | tee "$evidence/coldstart-launch.txt"
grep -Fx 'Status: ok' "$evidence/coldstart-launch.txt"
sleep 20
adb shell dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity|ResumedActivity' > "$evidence/coldstart-resumed.txt"
grep -F "$PACKAGE/$LAUNCHER" "$evidence/coldstart-resumed.txt"
adb shell pidof "$PACKAGE" | grep -E '[0-9]+'
adb shell am force-stop "$PACKAGE"
counters coldstart
adb shell pm clear "$PACKAGE" | grep -Fx 'Success'
if [[ "$notification_gate" == true ]]; then
  phase notification-permission-preflight
  # Fresh disposable emulator, never grant permission from shell; the genuine
  # Settings gesture and actual Android permission dialog must do that.
  adb shell dumpsys package "$PACKAGE" | tr -d '\r' | grep -E '^[[:space:]]*android\.permission\.POST_NOTIFICATIONS: granted=false(,|$)' | tee "$evidence/permission-before.txt"
fi
# Real emulator GPS HAL only: no app mock provider, testing API, shell permission grant,
# user device or guessed location. Repeated synthetic updates ensure a fresh fix AFTER
# explicit foreground user consent and each one-shot request. Never print coordinates.
if [[ "$location_gate" == true ]]; then
  phase synthetic-avd-gps-start
  serial="$(adb get-serialno | tr -d '\r')"
  [[ "$serial" =~ ^emulator-[0-9]+$ ]]
  [[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
  adb shell cmd location set-location-enabled true --user 0
  adb shell cmd location is-location-enabled --user 0 | tr -d '\r' | grep -Fx true
  feed_fix(){ timeout --kill-after=3s 8s "$ADB_BIN" -s "$serial" emu geo fix -123.456789 12.345678 0 8 | tr -d '\r' | grep -Fxq OK; }
  feed_fix
  ( trap 'exit 0' TERM INT; while feed_fix; do sleep 1; done; echo 'Synthetic AVD GPS feed stopped unexpectedly' >&2; exit 1 ) &
  gps_pid=$!
fi
phase exact-instrumentation-start
combined_args=()
if [[ "$combined_gate" == true ]]; then combined_args=(-e loomCombinedCandidate true); fi
cert="$(openssl x509 -in "$LOOM_TEST_NODE_CA" -outform DER | base64 -w0)"
# Refuse a missing or skipped test. Exact method and OK result are required.
timeout --kill-after=20s "$instrument_timeout" "$ADB_BIN" shell am instrument -w -r -e class "$TEST" -e loomTestNode "$LOOM_TEST_NODE_URL" -e loomTestCa "$cert" "${combined_args[@]}" "$runner"   | tr -d '\r' | tee "$evidence/instrumentation.txt"
# Parse raw runner status bundles, not the optional human-readable summary.
# This requires the exact sole started/completed test, final code -1 and
# all required explicit genuine E2E PASS markers. No test waiver.
phase exact-instrumentation-result-verification
if [[ "$group_gate" == true ]]; then
  python3 scripts/verify-group-ui-instrumentation.py "$evidence/instrumentation.txt"
elif [[ "$forward_gate" == true ]]; then
  python3 scripts/verify-forward-ui-instrumentation.py "$evidence/instrumentation.txt"
elif [[ "$controls_gate" == true ]]; then
  python3 scripts/verify-direct-controls-ui-instrumentation.py "$evidence/instrumentation.txt"
elif [[ "$location_gate" == true ]]; then
  [[ -n "$gps_pid" ]] && jobs -pr | grep -Fxq "$gps_pid"
  python3 scripts/verify-location-ui-instrumentation.py "$evidence/instrumentation.txt"
elif [[ "$notification_gate" == true ]]; then
  python3 scripts/verify-notification-ui-instrumentation.py "$evidence/instrumentation.txt"
  # The user-flow fixture toggles the app preference off at the end; the OS
  # grant itself must remain proved, never fabricated by the stage script.
  adb shell dumpsys package "$PACKAGE" | tr -d '\r' | grep -E '^[[:space:]]*android\.permission\.POST_NOTIFICATIONS: granted=true(,|$)' | tee "$evidence/permission-after.txt"
else
  python3 scripts/verify-telegram-instrumentation.py "$evidence/instrumentation.txt"
  # Only successful synthetic disposable test screens. The instrumented view
  # evidence binds each authentic PNG to actual upstream fragment/header bounds.
  phase extract-authenticated-visual-evidence
  for role in setup account contacts dialogs chat drawer settings; do
    for suffix in png json; do
      f="loom-ci-$role.$suffix"
      adb exec-out run-as "$PACKAGE" cat "files/$f" > "$evidence/$f"
    done
  done
  python3 scripts/verify-telegram-visuals.py "$evidence" --output "$evidence/visual-validation.json"
fi
adb shell am force-stop "$PACKAGE"
counters e2e
echo 'Actual Telegram launcher, fragments, cold-start and isolated Node E2E passed.'
