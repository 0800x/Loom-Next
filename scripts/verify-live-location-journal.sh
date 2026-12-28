#!/usr/bin/env bash
# Real original Node and actual production live journal; desktop-only Android
# KeyStore/AtomicFile adapters and synthetic private measurements. No app activation.
set -euo pipefail
umask 077
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
original="$(cd -- "${1:?Usage: verify-live-location-journal.sh /path/to/pinned-original-Loom}" && pwd)"
case "$(git -C "$original" rev-parse HEAD)" in 0cc390fb33183b5c303e112efc2277dc07cd3a54|f8e6fe326bc33d8ec6da04e8b7a6225cd6849825) ;; *) echo 'Unexpected Loom server pin' >&2; exit 2;; esac
: "${JAVA_HOME:?Set JAVA_HOME to full JDK}"
: "${ANDROID_HOME:?Install official Android SDK platform 36}"
android_jar="$ANDROID_HOME/platforms/android-36/android.jar"
[[ -s "$android_jar" ]] || { echo 'Missing official Android API 36 jar' >&2; exit 2; }
tmp="$(mktemp -d)"; trap 'rm -rf -- "$tmp"' EXIT
mkdir -p "$tmp/classes" "$tmp/jars"
fetch(){ local path="$1" digest="$2" file="$tmp/jars/${1##*/}"; curl --proto '=https' --tlsv1.2 --fail --silent --show-error --location --retry 2 --max-time 120 "https://repo.maven.apache.org/maven2/$path" --output "$file"; printf '%s  %s\n' "$digest" "$file" | sha256sum -c -; }
fetch org/json/json/20250107/json-20250107.jar 85d4c1ab192d3117fd02c7fff1ec0fe63ade45cf56def7fe950ef060cf06e99f
fetch org/bouncycastle/bcprov-jdk15to18/1.87/bcprov-jdk15to18-1.87.jar 0f1ae1e90adbdf1804f53c5bd3b5e43085ae367c0bd82f1035911a810d9e796d
fetch junit/junit/4.13.2/junit-4.13.2.jar 8e495b634469d64fb8acfa3495a065cbacc8a0fff55ce1e31007be4c16dc57d3
fetch org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar 66fdef91e9739348df7a096aa384a5685f4e875584cce89386a7a47251c4d8e9
src="$root/loom-android/session-core/src/main/java/io/loom/next/session"
mapfile -t pure < <(find "$root/loom-android/device-auth/src/main/java" "$root/loom-android/node-identity/src/main/java" "$root/loom-android/node-transport/src/main/java" -name '*.java' -print | sort)
"$JAVA_HOME/bin/javac" --release 17 -cp "$tmp/jars/*" -d "$tmp/classes" "${pure[@]}"
# Compile the actual GPS source against official Android APIs BEFORE host Context
# shims shadow Android classes. The fixture never invokes the real sensor path.
"$JAVA_HOME/bin/javac" --release 17 -cp "$tmp/classes:$tmp/jars/*:$android_jar" -d "$tmp/classes" "$src/ForegroundLocationSource.java"
mapfile -t shims < <(find "$root/native/loom_mls_jni/test/host-shims" "$root/loom-android/dtn-recipient/host-test-shims" -name '*.java' -print | sort)
core=(); for target in AccountApi ChatApi ProfileApi EncryptedChatStore KeystoreVault LoomReplyBinding LoomContentProjection DirectControlFold FederatedAddress RemoteTextPolicy LocationFold ForegroundLiveLocation; do core+=("$src/$target.java"); done
"$JAVA_HOME/bin/javac" --release 17 -cp "$tmp/classes:$tmp/jars/*:$android_jar" -d "$tmp/classes" "${shims[@]}" "${core[@]}" "$root/loom-android/session-core/host-test/io/loom/next/session/RealNodeLiveLocationJournalTest.java"
timeout --kill-after=5s 240s bash "$root/scripts/with-staging-node.sh" "$original" "$JAVA_HOME/bin/java" -cp "$tmp/classes:$tmp/jars/*:$android_jar" org.junit.runner.JUnitCore io.loom.next.session.RealNodeLiveLocationJournalTest
printf '%s\n' ACTUAL_LIVE_LOCATION_JOURNAL_DURABLE_STOP_PASS
