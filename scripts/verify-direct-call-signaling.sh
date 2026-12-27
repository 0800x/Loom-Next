#!/usr/bin/env bash
# Host-only actual signed WSS and HTTP through disposable original Nodes.
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
node="$(cd -- "${1:?Usage: verify-direct-call-signaling.sh /path/to/locked-original-Loom}" && pwd)"
: "${JAVA_HOME:?Set JAVA_HOME to full JDK}"
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
mkdir -p "$tmp/classes" "$tmp/jars"
fetch() {
  local path="$1" digest="$2" file="$tmp/jars/${1##*/}"
  curl --proto '=https' --tlsv1.2 --fail --silent --show-error --location --retry 2 --max-time 120 \
    "https://repo.maven.apache.org/maven2/$path" --output "$file"
  printf '%s  %s\n' "$digest" "$file" | sha256sum -c -
}
fetch org/json/json/20250107/json-20250107.jar 85d4c1ab192d3117fd02c7fff1ec0fe63ade45cf56def7fe950ef060cf06e99f
fetch org/bouncycastle/bcprov-jdk15to18/1.87/bcprov-jdk15to18-1.87.jar 0f1ae1e90adbdf1804f53c5bd3b5e43085ae367c0bd82f1035911a810d9e796d
fetch junit/junit/4.13.2/junit-4.13.2.jar 8e495b634469d64fb8acfa3495a065cbacc8a0fff55ce1e31007be4c16dc57d3
fetch org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar 66fdef91e9739348df7a096aa384a5685f4e875584cce89386a7a47251c4d8e9
fetch org/java-websocket/Java-WebSocket/1.6.0/Java-WebSocket-1.6.0.jar eae29213e4f16515639c28957200f011b3967fffcada1962cf0255d24919c22f
fetch org/slf4j/slf4j-api/2.0.13/slf4j-api-2.0.13.jar e7c2a48e8515ba1f49fa637d57b4e2f590b3f5bd97407ac699c3aa5efb1204a9
fetch org/slf4j/slf4j-nop/2.0.13/slf4j-nop-2.0.13.jar 8962a107b4a8bdf80b6c17e470cd3614ad3329643833ff5cf0c60c7dce9deaac
mapfile -t sources < <(find "$root/loom-android/device-auth/src/main/java" "$root/loom-android/node-identity/src/main/java" "$root/loom-android/node-transport/src/main/java" -name '*.java' -print | sort)
for class in AccountApi ChatApi FederatedAddress RemoteTextPolicy GroupApi; do sources+=("$root/loom-android/session-core/src/main/java/io/loom/next/session/$class.java"); done
for class in DirectCallSignalApi CallVerification; do sources+=("$root/loom-android/call-signaling/src/main/java/io/loom/next/session/$class.java"); done
sources+=("$root/native/call-signaling/test/RealNodeDirectCallSignalTest.java" "$root/native/call-signaling/test/CallVerificationTest.java")
"$JAVA_HOME/bin/javac" --release 17 -cp "$tmp/jars/*" -d "$tmp/classes" "${sources[@]}"
cp="$tmp/classes:$tmp/jars/*"
"$JAVA_HOME/bin/java" -cp "$cp" org.junit.runner.JUnitCore io.loom.next.session.CallVerificationTest
bash "$root/scripts/with-staging-call-node.sh" "$node" "$JAVA_HOME/bin/java" -cp "$cp" org.junit.runner.JUnitCore io.loom.next.session.RealNodeDirectCallSignalTest
