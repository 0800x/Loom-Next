#!/usr/bin/env bash
# Genuine production Java direct store and original Node. Android host adapters are TEST ONLY.
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
original="$(cd -- "${1:?Usage: verify-dtn-reconcile-host.sh /path/to/pinned-original-Loom}" && pwd)"
case "$(git -C "$original" rev-parse HEAD)" in
  0cc390fb33183b5c303e112efc2277dc07cd3a54|f8e6fe326bc33d8ec6da04e8b7a6225cd6849825) ;;
  *) echo 'Unexpected Loom server pin' >&2; exit 2 ;;
esac
: "${JAVA_HOME:?Set JAVA_HOME to full JDK}"
tmp="$(mktemp -d)"; trap 'rm -rf -- "$tmp"' EXIT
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
fetch org/xerial/sqlite-jdbc/3.46.1.3/sqlite-jdbc-3.46.1.3.jar 4a4832720a65eaf7f4d6fd7ede52087b994dc5633c076f9e994dc0c8b4b0b4fa
fetch org/slf4j/slf4j-api/2.0.16/slf4j-api-2.0.16.jar a12578dde1ba00bd9b816d388a0b879928d00bab3c83c240f7013bf4196c579a
mapfile -t sources < <(find "$root/loom-android/device-auth/src/main/java" "$root/loom-android/node-identity/src/main/java" "$root/loom-android/node-transport/src/main/java" "$root/loom-android/dtn-core/src/main/java" "$root/loom-android/dtn-legacy/src/main/java" "$root/loom-android/dtn-custody/src/main/java" "$root/native/loom_mls_jni/test/host-shims" -name '*.java' -print | sort)
for target in AccountApi ChatApi FederatedAddress RemoteTextPolicy EncryptedChatStore KeystoreVault LoomReplyBinding LoomContentProjection AccountEnrollment EnrollmentMutationBarrier DirectControlFold; do sources+=("$root/loom-android/session-core/src/main/java/io/loom/next/session/$target.java"); done
sources+=("$root/loom-android/app/src/androidTest/java/io/loom/next/session/EncryptedChatStoreTest.java" "$root/loom-android/session-core/src/androidTest/java/io/loom/next/session/EncryptedChatStoreLegacyTest.java" "$root/loom-android/session-core/host-test/io/loom/next/session/RealNodeDtnReconciliationTest.java" "$root/loom-android/dtn-coordinator/src/main/java/io/loom/next/session/DtnAcceptedMirrorCustody.java" "$root/loom-android/dtn-coordinator/host-test/io/loom/next/session/RealNodeAcceptedMirrorCustodyTest.java")
"$JAVA_HOME/bin/javac" --release 17 -cp "$tmp/jars/*" -d "$tmp/classes" "${sources[@]}"
cp="$tmp/classes:$tmp/jars/*:$root/loom-android/device-auth/src/main/resources"
"$JAVA_HOME/bin/java" -cp "$cp" org.junit.runner.JUnitCore io.loom.next.session.EncryptedChatStoreTest io.loom.next.session.EncryptedChatStoreLegacyTest
bash "$root/scripts/with-staging-node.sh" "$original" "$JAVA_HOME/bin/java" -cp "$cp" org.junit.runner.JUnitCore io.loom.next.session.RealNodeDtnReconciliationTest

echo "DTN_RECONCILIATION_REAL_NODE_PASS"
bash "$root/scripts/with-staging-node.sh" "$original" "$JAVA_HOME/bin/java" -cp "$cp" org.junit.runner.JUnitCore io.loom.next.session.RealNodeAcceptedMirrorCustodyTest
echo "DTN_ACCEPTED_CUSTODY_REAL_NODE_PASS"
