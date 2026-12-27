#!/usr/bin/env bash
# Exact original MLS Rust tests plus host JNI tests. No production Node.
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
: "${JAVA_HOME:?Set JAVA_HOME to a complete JDK (not JRE)}"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$root/native/loom_mls/target}"
test -f "$JAVA_HOME/include/jni.h"
test -f "$JAVA_HOME/include/linux/jni_md.h"
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
mkdir -p "$tmp/lib" "$tmp/classes"
manifest="$root/native/loom_mls/Cargo.toml"
cargo test --locked --manifest-path "$manifest"
cargo build --locked --manifest-path "$manifest"
cp "$CARGO_TARGET_DIR/debug/libloom_mls.so" "$tmp/lib/"
cc -std=c11 -O2 -Wall -Wextra -Werror -fPIC -shared -fvisibility=hidden -fstack-protector-strong \
  -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" "$root/native/loom_mls_jni/loom_mls_jni.c" \
  -L"$tmp/lib" -Wl,-rpath,'$ORIGIN' -Wl,--no-undefined -Wl,-soname,libloom_mls_jni.so -lloom_mls \
  -o "$tmp/lib/libloom_mls_jni.so"
"$JAVA_HOME/bin/javac" --release 17 -d "$tmp/classes" \
  "$root/loom-android/mls-native/src/main/java/io/loom/next/mls/NativeMlsBridge.java" \
  "$root/native/loom_mls_jni/test/NativeMlsBridgeDriver.java"
PATH="$JAVA_HOME/bin:$PATH" python3 "$root/native/loom_mls_jni/test/verify_native_bridge.py" \
  --library-dir "$tmp/lib" --classes "$tmp/classes"
