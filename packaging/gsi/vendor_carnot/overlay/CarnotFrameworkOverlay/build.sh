#!/usr/bin/env bash
# Zero-Gradle bare-metal RRO APK builder for CarnotFrameworkOverlay (<= 16 KiB)
# Compiles and signs a standalone testable Android 15 static framework overlay APK.
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "${DIR}/../../../../.." && pwd)"

if [ -z "${ANDROID_HOME:-}" ]; then
    if [ -n "${ANDROID_SDK_ROOT:-}" ]; then
        ANDROID_HOME="${ANDROID_SDK_ROOT}"
    elif [ -d "$HOME/Library/Android/sdk" ]; then
        ANDROID_HOME="$HOME/Library/Android/sdk"
    elif [ -d "$HOME/Android/Sdk" ]; then
        ANDROID_HOME="$HOME/Android/Sdk"
    else
        echo "[CarnotFrameworkOverlay] ERROR: ANDROID_HOME not found" >&2
        exit 1
    fi
fi

BUILD_TOOLS="${BUILD_TOOLS:-}"
if [ -z "${BUILD_TOOLS}" ]; then
    if [ -d "${ANDROID_HOME}/build-tools/35.0.0" ]; then
        BUILD_TOOLS="${ANDROID_HOME}/build-tools/35.0.0"
    else
        BUILD_TOOLS="$(ls -d "${ANDROID_HOME}"/build-tools/* 2>/dev/null | sort -V | tail -n 1)"
    fi
fi

PLATFORM_JAR="${PLATFORM_JAR:-}"
if [ -z "${PLATFORM_JAR}" ]; then
    if [ -f "${ANDROID_HOME}/platforms/android-35/android.jar" ]; then
        PLATFORM_JAR="${ANDROID_HOME}/platforms/android-35/android.jar"
    else
        PLATFORM_JAR="$(ls "${ANDROID_HOME}"/platforms/android-*/android.jar 2>/dev/null | sort -V | tail -n 1)"
    fi
fi

OUT="${DIR}/build"
rm -rf "${OUT}"
mkdir -p "${OUT}/res_compiled"

"${BUILD_TOOLS}/aapt2" compile \
    --dir "${DIR}/res" \
    -o "${OUT}/res_compiled/res.zip"

"${BUILD_TOOLS}/aapt2" link \
    -o "${OUT}/unsigned.apk" \
    -I "${PLATFORM_JAR}" \
    --manifest "${DIR}/AndroidManifest.xml" \
    --min-sdk-version 31 \
    --target-sdk-version 35 \
    --auto-add-overlay \
    "${OUT}/res_compiled/res.zip"

"${BUILD_TOOLS}/zipalign" -f 4 "${OUT}/unsigned.apk" "${OUT}/aligned.apk"

KEYSTORE="${REPO_DIR}/shell/carnot-debug.keystore"
if [ ! -f "${KEYSTORE}" ]; then
    keytool -genkeypair -v -keystore "${KEYSTORE}" -storepass carnot -keypass carnot \
        -alias carnot -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=CarnotOS,O=CarnotOS,C=US" >/dev/null 2>&1
fi

"${BUILD_TOOLS}/apksigner" sign \
    --min-sdk-version 31 \
    --v1-signing-enabled false \
    --ks "${KEYSTORE}" \
    --ks-key-alias carnot \
    --ks-pass pass:carnot \
    --key-pass pass:carnot \
    --out "${OUT}/CarnotFrameworkOverlay.apk" \
    "${OUT}/aligned.apk"

"${BUILD_TOOLS}/zipalign" -c 4 "${OUT}/CarnotFrameworkOverlay.apk"
"${BUILD_TOOLS}/apksigner" verify --verbose "${OUT}/CarnotFrameworkOverlay.apk" >/dev/null
ls -lh "${OUT}/CarnotFrameworkOverlay.apk"
