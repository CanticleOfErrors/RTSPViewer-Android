#!/bin/sh
# Rebuild the bundled JNI bridge and its TCP/IP stack from the upstream release.
set -eu
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the Android NDK r28c directory}"
dest=$(cd "$(dirname "$0")" && pwd)/src/main/jniLibs
scratch=$(mktemp -d)
trap 'rm -rf "$scratch"' EXIT
cd "$scratch"
curl --fail --location --silent --show-error \
  https://github.com/heiher/hev-socks5-tunnel/releases/download/2.20.0/hev-socks5-tunnel-2.20.0.tar.xz -o tunnel.tar.xz
echo 'bc2ce746a0beeb71030d3ffe299f5a9d48e2895902d3883c2cac1a551ee128e9  tunnel.tar.xz' | sha256sum -c -
mkdir jni
tar -xJf tunnel.tar.xz --strip-components=1 -C jni
"$ANDROID_NDK_HOME/ndk-build" APP_PLATFORM=android-23 -j4
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
    mkdir -p "$dest/$abi"
    cp "libs/$abi/libhev-socks5-tunnel.so" "$dest/$abi/"
done
