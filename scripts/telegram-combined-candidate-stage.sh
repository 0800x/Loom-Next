#!/usr/bin/env bash
# Internal only. Called in a fresh emulator step after the one sealed build.
set -euo pipefail
[[ $# == 3 ]] || exit 2
stage="$1"; upstream="$(realpath "$2")"; sealed="$(realpath "$3")"
[[ "$sealed" == "$GITHUB_WORKSPACE/combined-evidence" ]] || exit 2
[[ "$(git -C "$GITHUB_WORKSPACE" rev-parse HEAD)" == "$GITHUB_SHA" ]]
[[ "$(git -C "$upstream" rev-parse HEAD)" == 0cc390fb33183b5c303e112efc2277dc07cd3a54 ]]
(cd "$sealed" && sha256sum --strict -c SHA256SUMS)
export LOOM_EMULATOR_ONLY=true LOOM_COMBINED_CANDIDATE=true
export LOOM_GROUP_GATE=false LOOM_FORWARD_GATE=false LOOM_CONTROLS_GATE=false LOOM_LOCATION_GATE=false LOOM_NOTIFICATION_GATE=false
runner=scripts/with-staging-node.sh
device=scripts/telegram-native-device-stage.sh
case "$stage" in
 direct) ;;
 forward) export LOOM_FORWARD_GATE=true ;;
 controls) export LOOM_CONTROLS_GATE=true ;;
 location) export LOOM_LOCATION_GATE=true ;;
 notifications-wallpaper) export LOOM_NOTIFICATION_GATE=true ;;
 group) export LOOM_GROUP_GATE=true ;;
 call) runner=scripts/with-staging-call-node.sh; device=scripts/telegram-call-candidate-device-stage.sh ;;
 *) echo 'Unknown combined candidate stage' >&2; exit 2 ;;
esac
# Refuse an attached real phone, wrong API or previously installed candidate.
serial="$(timeout 20s adb get-serialno | tr -d '\r')"
[[ "$serial" =~ ^emulator-[0-9]+$ ]]
[[ "$(timeout 20s adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 || "$(timeout 20s adb shell getprop ro.boot.qemu | tr -d '\r')" == 1 ]]
[[ "$(timeout 20s adb shell getprop ro.build.version.sdk | tr -d '\r')" == 35 ]]
[[ "$(timeout 20s adb shell getprop ro.product.cpu.abi | tr -d '\r')" == x86_64 ]]
packages="$(timeout 20s adb shell pm list packages | tr -d '\r')"
! grep -Fxq 'package:io.loom.next.callscandidate' <<< "$packages"
! grep -Fxq 'package:io.loom.next.callscandidate.test' <<< "$packages"
mkdir "$sealed/$stage"
result=0
timeout --kill-after=25s 1500s bash "$runner" "$upstream" bash "$device" "$sealed/candidate.apk" "$sealed/candidate-test.apk" "$sealed/$stage" || result=$?
# Check source and same immutable APK/test even on failed stage.
[[ "$(git -C "$GITHUB_WORKSPACE" rev-parse HEAD)" == "$GITHUB_SHA" ]]
(cd "$sealed" && sha256sum --strict -c SHA256SUMS)
(( result == 0 )) || exit "$result"
printf '%s\n' "$stage" > "$sealed/$stage/PASS"
