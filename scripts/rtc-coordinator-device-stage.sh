#!/usr/bin/env bash
# Real original disposable Node + real Android native call coordinator.
set -euo pipefail
[[ "${LOOM_TEST_NODE_URL:-}" == 'https://127.0.0.1:17483' ]]
test -r "${LOOM_TEST_NODE_CA:?missing staging CA}"
adb shell getprop ro.build.version.sdk | tr -d '\r' | grep -Fx 35
adb shell getprop ro.product.cpu.abi | tr -d '\r' | grep -Fx x86_64
remote_ca="/data/local/tmp/loom-rtc-node-$$.crt"
cleanup(){ adb reverse --remove tcp:17483 >/dev/null 2>&1 || true; adb shell rm -f "$remote_ca" >/dev/null 2>&1 || true; }
trap cleanup EXIT
adb reverse tcp:17483 tcp:17483
adb push "$LOOM_TEST_NODE_CA" "$remote_ca" >/dev/null
adb shell chmod 644 "$remote_ca"
./gradlew -p loom-android/rtc-harness :rtc-direct:connectedDebugAndroidTest --no-daemon --stacktrace \
  -Pandroid.testInstrumentationRunnerArguments.class=io.loom.next.session.DirectCallCoordinatorNodeInstrumentedTest \
  -Pandroid.testInstrumentationRunnerArguments.loomTestNode="$LOOM_TEST_NODE_URL" \
  -Pandroid.testInstrumentationRunnerArguments.loomTestCa="$remote_ca"
python3 scripts/verify-rtc-coordinator.py --results loom-android/rtc-direct/build/outputs/androidTest-results/connected
