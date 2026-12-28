#!/usr/bin/env bash
# Genuine original native engine + production GroupApi, custody & worker, real isolated Node.
# Desktop SQLite/JCE shims are TEST ONLY; Android Keystore/device acceptance is separate.
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
node="$(cd -- "${1:?Usage: verify-mls-durable-worker.sh /path/to/pinned-original-Loom}" && pwd)"
case "$(git -C "$node" rev-parse HEAD)" in
  0cc390fb33183b5c303e112efc2277dc07cd3a54|f8e6fe326bc33d8ec6da04e8b7a6225cd6849825) ;;
  *) echo 'Unexpected Loom server pin' >&2; exit 2 ;;
esac
: "${JAVA_HOME:?Set JAVA_HOME to full JDK}"
tmp="$(mktemp -d)"; trap 'rm -rf -- "$tmp"' EXIT
mkdir -p "$tmp/lib" "$tmp/classes" "$tmp/jars"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$root/native/loom_mls/target}"
cargo build --locked --manifest-path "$root/native/loom_mls/Cargo.toml"
cp "$CARGO_TARGET_DIR/debug/libloom_mls.so" "$tmp/lib/"
cc -std=c11 -O2 -Wall -Wextra -Werror -fPIC -shared -fvisibility=hidden -fstack-protector-strong \
  -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" "$root/native/loom_mls_jni/loom_mls_jni.c" \
  -L"$tmp/lib" -Wl,-rpath,'$ORIGIN' -Wl,--no-undefined -Wl,-soname,libloom_mls_jni.so -lloom_mls -o "$tmp/lib/libloom_mls_jni.so"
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
mapfile -t sources < <(find "$root/loom-android/device-auth/src/main/java" "$root/loom-android/node-identity/src/main/java" "$root/loom-android/node-transport/src/main/java" "$root/loom-android/mls-native/src/main/java" "$root/loom-android/group-session/src/main/java" "$root/native/loom_mls_jni/test/host-shims" -name '*.java' -print | sort)
for class in AccountApi ChatApi FederatedAddress RemoteTextPolicy GroupApi GroupConferenceApi AccountEnrollment KeystoreVault EnrollmentMutationBarrier EncryptedChatStore LoomReplyBinding LoomContentProjection DirectControlFold; do sources+=("$root/loom-android/session-core/src/main/java/io/loom/next/session/$class.java"); done
sources+=("$root/loom-android/mls-native/src/test/java/io/loom/next/mls/MlsCustodyInputTest.java"
         "$root/loom-android/mls-native/src/androidTest/java/io/loom/next/mls/MlsCustodyTest.java"
         "$root/native/loom_mls_jni/test/RealNodeDurableGroupWorkerTest.java"
         "$root/native/loom_mls_jni/test/RealNodeGroupCoordinatorTest.java"
         "$root/native/loom_mls_jni/test/RealNodeGroupMembershipTest.java"
         "$root/native/loom_mls_jni/test/RealNodeGroupRosterCoordinatorTest.java"
         "$root/native/loom_mls_jni/test/EnrollmentOsLockTest.java"
         "$root/loom-android/app/src/androidTest/java/io/loom/next/session/KeystoreEnrollmentTest.java")
"$JAVA_HOME/bin/javac" --release 17 -cp "$tmp/jars/*" -d "$tmp/classes" "${sources[@]}"
cp="$tmp/classes:$root/loom-android/device-auth/src/main/resources:$tmp/jars/*"
"$JAVA_HOME/bin/java" -Xcheck:jni -Djava.library.path="$tmp/lib" -cp "$cp" org.junit.runner.JUnitCore io.loom.next.mls.MlsCustodyInputTest io.loom.next.mls.MlsCustodyTest io.loom.next.session.KeystoreEnrollmentTest io.loom.next.session.EnrollmentOsLockTest
# Separate disposable real Node for each suite: original crypto challenge quota is
# 120/min per IP. Never weaken the original server or client authentication to pass tests.
for suite in RealNodeDurableGroupWorkerTest RealNodeGroupCoordinatorTest RealNodeGroupMembershipTest RealNodeGroupRosterCoordinatorTest; do
  bash "$root/scripts/with-staging-node.sh" "$node" "$JAVA_HOME/bin/java" -Xcheck:jni -Djava.library.path="$tmp/lib" -cp "$cp" org.junit.runner.JUnitCore "io.loom.next.session.$suite"
done
