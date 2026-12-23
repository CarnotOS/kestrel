#!/usr/bin/env bash
# Zero-Gradle, Zero-Java, Pure C11 ANativeActivity APK build for Carnot Native Shell
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
BUILD_TOOLS="${ANDROID_HOME}/build-tools/35.0.0"
PLATFORM_JAR="${ANDROID_HOME}/platforms/android-35/android.jar"

if [ -z "${HOST_TAG:-}" ]; then
    case "$(uname -s)" in
        Darwin) HOST_TAG="darwin-x86_64" ;;
        Linux)  HOST_TAG="linux-x86_64" ;;
        *)      echo "Unsupported host OS: $(uname -s) (override via HOST_TAG)" >&2; exit 1 ;;
    esac
fi

NDK="${NDK_ROOT:-${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}}"
if [ -z "${NDK}" ]; then
    NDK="$(ls -d "${ANDROID_HOME}"/ndk/28.* 2>/dev/null | head -n 1 || true)"
fi
if [ -z "${NDK}" ] || [ ! -d "${NDK}" ]; then
    echo "Android NDK 28 not found under ${ANDROID_HOME}/ndk/28.* (set NDK_ROOT or ANDROID_NDK_HOME)" >&2
    exit 1
fi

TOOLCHAIN="${NDK}/toolchains/llvm/prebuilt/${HOST_TAG}/bin"
CC="${TOOLCHAIN}/aarch64-linux-android29-clang"

OUT="${DIR}/build"
rm -rf "${OUT}"
mkdir -p "${OUT}/stage/lib/arm64-v8a"

# 1. Compile pure C11 arm64-v8a shared library (-Os -flto -s, 16KB page-aligned)
"${CC}" \
    -std=c11 -Os -flto -s -fPIC -shared \
    -Wall -Wextra -Werror \
    -ffunction-sections -fdata-sections -fvisibility=hidden \
    -Wl,--gc-sections -Wl,-z,max-page-size=16384 \
    "${DIR}/src/carnot_native_shell.c" \
    -landroid -llog \
    -o "${OUT}/stage/lib/arm64-v8a/libcarnot_native_shell.so"

# 2. Link AndroidManifest.xml with aapt2 (no classes.dex; android:hasCode="false")
"${BUILD_TOOLS}/aapt2" link \
    -o "${OUT}/unsigned.apk" \
    -I "${PLATFORM_JAR}" \
    --manifest "${DIR}/AndroidManifest.xml" \
    --min-sdk-version 29 \
    --target-sdk-version 35 \
    --auto-add-overlay

# 3. Store arm64-v8a .so uncompressed for direct mmap (extractNativeLibs="false")
(cd "${OUT}/stage" && zip -q -0 -u "${OUT}/unsigned.apk" lib/arm64-v8a/libcarnot_native_shell.so)

# 4. Align uncompressed .so to 16 KB boundary (Android 15 4KB/16KB page-size compliant)
"${BUILD_TOOLS}/zipalign" -P 16 -f 4 "${OUT}/unsigned.apk" "${OUT}/aligned.apk"

KEYSTORE="${DIR}/../carnot-debug.keystore"
if [ ! -f "${KEYSTORE}" ]; then
    keytool -genkeypair -v -keystore "${KEYSTORE}" -storepass carnot -keypass carnot \
        -alias carnot -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=CarnotOS,O=CarnotOS,C=US" >/dev/null 2>&1
fi

# 5. Sign APK with apksigner (v2/v3; minSdk=29 preserves 16KB zipalign offsets)
"${BUILD_TOOLS}/apksigner" sign \
    --min-sdk-version 29 \
    --v1-signing-enabled false \
    --ks "${KEYSTORE}" \
    --ks-key-alias carnot \
    --ks-pass pass:carnot \
    --key-pass pass:carnot \
    --out "${OUT}/carnot-native-shell.apk" \
    "${OUT}/aligned.apk"

ls -lh "${OUT}/carnot-native-shell.apk" "${OUT}/stage/lib/arm64-v8a/libcarnot_native_shell.so"
