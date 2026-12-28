#!/usr/bin/env bash
# Disposable hosted CI only. No APK, signer, Gradle state or workspace data is cached.
set -euo pipefail
: "${GITHUB_OUTPUT:?}" "${GITHUB_ENV:?}" "${RUNNER_TEMP:?}" "${ANDROID_HOME:?}" "${LOOM_EMULATOR_ONLY:?}"
if [[ "$LOOM_EMULATOR_ONLY" != true && "$LOOM_EMULATOR_ONLY" != false ]]; then exit 2; fi
# Absence of the optional accelerator is not a reason to skip the actual build.
if [[ ! -x /usr/bin/ccache ]]; then
  if ! timeout 90s sudo apt-get -q update || ! timeout 90s sudo apt-get -q install -y --no-install-recommends ccache; then
    echo 'Optional compiler cache unavailable; using exact uncached build'
    printf 'enabled=false\n' >> "$GITHUB_OUTPUT"
    printf 'LOOM_NATIVE_CCACHE=false\n' >> "$GITHUB_ENV"
    exit 0
  fi
fi
[[ -x /usr/bin/ccache ]]
# Recursive checkout must match its pinned gitlinks before cache use.
git submodule status --recursive | awk '/^[-+U]/{bad=1} END{exit bad}'
ndk="$ANDROID_HOME/ndk/27.2.12479018"
cmake="$ANDROID_HOME/cmake/3.22.1/bin/cmake"
clang="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/clang"
[[ -x "$clang" && -x "$cmake" && -f "$ndk/source.properties" ]]
# Compiler content and preprocessed source are independently hashed by ccache.
# Exact tree (including pinned submodules), build configuration, ABI and toolchain
# also namespace the GitHub cache. No prefix/fallback cache restore is permitted.
identity="$({
  printf 'loom-ccache-v1\nmode=%s\nrunner=%s/%s\n' "$LOOM_EMULATOR_ONLY" "${RUNNER_OS:-unknown}" "${RUNNER_ARCH:-unknown}"
  for path in TMessagesProj/jni TMessagesProj/build.gradle build.gradle settings.gradle gradle.properties gradle/wrapper/gradle-wrapper.properties; do
    object="$(git rev-parse --verify "HEAD:$path")" || exit 3
    [[ "$object" =~ ^[0-9a-f]{40,64}$ ]] || exit 3
    printf '%s %s\n' "$path" "$object"
  done
  /usr/bin/ccache --version
  sha256sum "$clang" "$cmake" "$ndk/source.properties"
} | sha256sum | cut -d' ' -f1)"
[[ "$identity" =~ ^[0-9a-f]{64}$ ]]
cache="$RUNNER_TEMP/loom-native-compiler-cache"
config="$RUNNER_TEMP/loom-native-ccache.conf"
[[ ! -e "$cache" && ! -e "$config" ]]
umask 077
mkdir -p "$cache"
# Preprocessor mode, compiler binary content, no sloppiness, no remote storage.
printf 'cache_dir = %s\ncompiler_check = content\ndirect_mode = false\ndepend_mode = false\ncompression = true\nmax_size = 2G\nhard_link = false\nfile_clone = false\nremote_storage =\nsloppiness =\n' "$cache" > "$config"
configuration="$(CCACHE_CONFIGPATH="$config" CCACHE_DIR="$cache" /usr/bin/ccache --show-config | sed -E 's/^\([^)]*\) //;s/[[:space:]]+$//')"
for exact in 'compiler_check = content' 'direct_mode = false' 'depend_mode = false' 'hard_link = false' 'file_clone = false' 'remote_storage =' 'sloppiness ='; do
  grep -Fxq -- "$exact" <<< "$configuration" || { echo 'Strict native compiler cache configuration mismatch' >&2; exit 3; }
done
printf 'CCACHE_CONFIGPATH=%s\nCCACHE_DIR=%s\nLOOM_NATIVE_CCACHE=true\n' "$config" "$cache" >> "$GITHUB_ENV"
printf 'enabled=true\nkey=loom-android-native-%s\n' "$identity" >> "$GITHUB_OUTPUT"
