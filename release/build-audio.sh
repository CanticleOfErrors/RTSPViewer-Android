#!/bin/sh
set -eu
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to Android NDK r28c}"
: "${LIBVLC_AAR:?Set LIBVLC_AAR to libvlc-all-3.7.7.aar}"
expected=b48dab96e0e90e34cce3861963500c144a5aadb1b249d501d6a4b104d849e61b
actual=$(sha256sum "$LIBVLC_AAR")
[ "${actual%% *}" = "$expected" ] || { echo "Expected the LibVLC 3.7.7 AAR" >&2; exit 1; }
root=$(cd "$(dirname "$0")" && pwd)
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
for pair in armeabi-v7a:armv7a-linux-androideabi arm64-v8a:aarch64-linux-android x86:i686-linux-android x86_64:x86_64-linux-android; do
    abi=${pair%:*}
    target=${pair#*:}
    unzip -p "$LIBVLC_AAR" "jni/$abi/libvlc.so" > "$scratch/libvlc.so"
    "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/${target}23-clang" \
        -fPIC -shared -O2 -Wall -Wextra -Werror -fvisibility=hidden -Wl,-z,defs,-z,max-page-size=16384 \
        "$root/src/main/c/wall-audio.c" -L"$scratch" -lvlc -o "$root/src/main/jniLibs/$abi/libwall-audio.so"
done
