#!/usr/bin/env bash
# Isolated actual Android MLS dependency, never links Telegram native library
# or starts its network services. No user/public APK generated here.
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the exact installed NDK}"
abi="${1:?Usage: build-mls-native-android.sh arm64-v8a|x86_64 [output-dir]}"
case "$abi" in
  arm64-v8a) rust_target=aarch64-linux-android; clang_target=aarch64-linux-android24; machine=AArch64 ;;
  x86_64) rust_target=x86_64-linux-android; clang_target=x86_64-linux-android24; machine='Advanced Micro Devices X86-64' ;;
  *) echo "Unsupported engineering ABI" >&2; exit 2 ;;
esac
out="${2:-$root/loom-android/mls-native/build/generated/loomMls/jniLibs}"
mkdir -p "$out"; out="$(cd -- "$out" && pwd)"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$root/native/loom_mls/target}"
cargo ndk --version | grep -F '4.1.2'
rustup target list --installed | grep -Fx "$rust_target"
grep -E '^Pkg.Revision[[:space:]]*=[[:space:]]*28\.2\.13676358$' "$ANDROID_NDK_HOME/source.properties"
export RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384"
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
manifest="$root/native/loom_mls/Cargo.toml"
(
  cd -- "$root/native/loom_mls"
  cargo ndk -t "$abi" -P 24 -o "$tmp" build --manifest-path "$manifest" --release --locked
)
dir="$tmp/$abi"
test -s "$dir/libloom_mls.so"
bin="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
"$bin/$clang_target-clang" -std=c11 -O2 -Wall -Wextra -Werror -fPIC -shared -fvisibility=hidden -fstack-protector-strong \
  "$root/native/loom_mls_jni/loom_mls_jni.c" -L"$dir" -lloom_mls \
  -Wl,--no-undefined -Wl,-soname,libloom_mls_jni.so \
  -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 \
  -o "$dir/libloom_mls_jni.so"
for lib in "$dir/libloom_mls.so" "$dir/libloom_mls_jni.so"; do
  "$bin/llvm-readelf" -h "$lib" | grep -F "$machine"
  "$bin/llvm-readelf" -lW "$lib" | python3 -c 'import sys; lines=[l.split() for l in sys.stdin if l.lstrip().startswith("LOAD ")]; assert lines and all(int(l[-1],16)>=16384 and int(l[1],16)%16384==int(l[2],16)%16384 for l in lines), "ELF load alignment"'
done
"$bin/llvm-nm" -D --defined-only "$dir/libloom_mls.so" | awk '{print $NF}' > "$tmp/core.exports"
grep -Fx loom_mls_request "$tmp/core.exports"
grep -Fx loom_mls_release "$tmp/core.exports"
"$bin/llvm-nm" -D --defined-only "$dir/libloom_mls_jni.so" | awk '{print $NF}' > "$tmp/jni.exports"
grep -Fx Java_io_loom_next_mls_NativeMlsBridge_requestNative "$tmp/jni.exports"
"$bin/llvm-readelf" -d "$dir/libloom_mls_jni.so" | grep -E 'NEEDED.*\[libloom_mls\.so\]'
mkdir -p "$out/$abi"
install -m 755 "$dir/libloom_mls.so" "$dir/libloom_mls_jni.so" "$out/$abi/"
(cd "$out/$abi" && sha256sum libloom_mls.so libloom_mls_jni.so)
