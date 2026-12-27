#!/usr/bin/env bash
# Actual production Java + unchanged pinned original Dart and disposable original Node.
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
original="$(cd -- "${1:?Usage: verify-dtn-legacy.sh /path/to/pinned-original-Loom}" && pwd)"
case "$(git -C "$original" rev-parse HEAD)" in
  0cc390fb33183b5c303e112efc2277dc07cd3a54|f8e6fe326bc33d8ec6da04e8b7a6225cd6849825) ;;
  *) echo 'Unexpected Loom server pin' >&2; exit 2 ;;
esac
: "${JAVA_HOME:?Set JAVA_HOME to full JDK}"
tmp="$(mktemp -d)"; trap 'rm -rf -- "$tmp"' EXIT
mkdir -p "$tmp/classes" "$tmp/jars" "$tmp/dart/lib" "$tmp/dart/loom_models/lib" "$tmp/dart/loom_protocol/lib/src"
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
mapfile -t sources < <(find "$root/loom-android/device-auth/src/main/java" "$root/loom-android/node-identity/src/main/java" "$root/loom-android/node-transport/src/main/java" "$root/loom-android/dtn-core/src/main/java" "$root/loom-android/dtn-legacy/src/main/java" "$root/loom-android/dtn-legacy/src/test/java" "$root/loom-android/dtn-legacy/host-test" -name '*.java' -print | sort)
for target in AccountApi ChatApi FederatedAddress RemoteTextPolicy; do sources+=("$root/loom-android/session-core/src/main/java/io/loom/next/session/$target.java"); done
"$JAVA_HOME/bin/javac" --release 17 -cp "$tmp/jars/*" -d "$tmp/classes" "${sources[@]}"
cp="$tmp/classes:$tmp/jars/*"
"$JAVA_HOME/bin/java" -cp "$cp" org.junit.runner.JUnitCore io.loom.next.auth.LegacyCapsuleCodecTest
"$JAVA_HOME/bin/java" -cp "$cp" io.loom.next.auth.LegacyCapsuleCodecTest > "$tmp/java.json"
# Copy unchanged original source; only minimal verification harness build configuration is generated.
for f in legacy_dtn_compatibility relay_sealing; do git -C "$original" show "HEAD:packages/loom_crypto_bridge/lib/src/$f.dart" > "$tmp/dart/lib/$f.dart"; done
while IFS= read -r f; do git -C "$original" show "HEAD:$f" > "$tmp/dart/loom_models/lib/${f##*/}"; done < <(git -C "$original" ls-tree -r --name-only HEAD packages/loom_models/lib)
for f in envelope_v2 envelope_v2_codec protocol_versions; do git -C "$original" show "HEAD:packages/loom_protocol/lib/src/$f.dart" > "$tmp/dart/loom_protocol/lib/src/$f.dart"; done
# Exact minimal harness dependencies (not modification of original Dart source).
cat > "$tmp/dart/pubspec.yaml" <<'YAML'
name: loom_dtn_legacy_interop
environment:
  sdk: '>=3.4.0 <4.0.0'
dependencies:
  cryptography: 2.9.0
  loom_models:
    path: loom_models
  loom_protocol:
    path: loom_protocol
YAML
for pkg in loom_models loom_protocol; do printf 'name: %s\nenvironment:\n  sdk: ">=3.4.0 <4.0.0"\n' "$pkg" > "$tmp/dart/$pkg/pubspec.yaml"; done
cp "$root/loom-android/dtn-legacy/tools/verify-original-legacy-dtn.dart" "$tmp/dart/lib/interop.dart"
(cd "$tmp/dart" && dart pub get && dart run lib/interop.dart "$tmp/java.json" "$tmp/dart.json")
"$JAVA_HOME/bin/java" -cp "$cp" io.loom.next.auth.LegacyCapsuleCodecTest "$tmp/dart.json"
bash "$root/scripts/with-staging-node.sh" "$original" "$JAVA_HOME/bin/java" -cp "$cp" org.junit.runner.JUnitCore io.loom.next.session.RealNodeLegacyDtnBridgeTest
