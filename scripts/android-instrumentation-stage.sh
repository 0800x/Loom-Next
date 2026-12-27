#!/usr/bin/env bash
# Called only by the disposable original Node harness from a running Android emulator.
set -euo pipefail
[[ "${LOOM_TEST_NODE_URL:-}" == https://127.0.0.1:17483 ]] || { echo "Refusing non-loopback staging URL" >&2; exit 1; }
[[ -f "${LOOM_TEST_NODE_CA:-}" ]] || exit 1
adb reverse tcp:17483 tcp:17483
cleanup(){ adb reverse --remove tcp:17483 >/dev/null 2>&1 || true; }
trap cleanup EXIT
cert="$(openssl x509 -in "$LOOM_TEST_NODE_CA" -outform DER | base64 -w0)"
./gradlew -p loom-android :app:connectedDebugAndroidTest --no-daemon --stacktrace \
  "-Pandroid.testInstrumentationRunnerArguments.loomTestNode=$LOOM_TEST_NODE_URL" \
  "-Pandroid.testInstrumentationRunnerArguments.loomTestCa=$cert"
