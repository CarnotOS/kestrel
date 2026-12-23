#!/usr/bin/env bash
# Zero-Gradle bare-metal APK build for Carnot SystemUI (<= 24 KB, macOS & Linux CI portable)
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"

BUILD_TOOLS="${ANDROID_HOME}/build-tools/35.0.0"
if [ ! -d "${BUILD_TOOLS}" ]; then
    BUILD_TOOLS="$(ls -d "${ANDROID_HOME}"/build-tools/* 2>/dev/null | tail -n 1 || true)"
fi
PLATFORM_JAR="${ANDROID_HOME}/platforms/android-35/android.jar"
if [ ! -f "${PLATFORM_JAR}" ]; then
    PLATFORM_JAR="$(ls "${ANDROID_HOME}"/platforms/android-*/android.jar 2>/dev/null | tail -n 1 || true)"
fi
if [ ! -x "${BUILD_TOOLS}/aapt2" ] || [ ! -f "${PLATFORM_JAR}" ]; then
    echo "Android SDK build-tools/platform jar not found under ${ANDROID_HOME}" >&2
    exit 1
fi

OUT="${DIR}/build"
rm -rf "${OUT}"
mkdir -p "${OUT}/classes" "${OUT}/dex"

"${BUILD_TOOLS}/aapt2" link \
    -o "${OUT}/unsigned.apk" \
    -I "${PLATFORM_JAR}" \
    --manifest "${DIR}/AndroidManifest.xml" \
    --min-sdk-version 29 \
    --target-sdk-version 35 \
    --auto-add-overlay

javac --release 11 \
    -classpath "${PLATFORM_JAR}" \
    -d "${OUT}/classes" \
    "${DIR}/src/org/carnot/sysui/CarnotNotificationListener.java" \
    "${DIR}/src/org/carnot/sysui/CarnotPanelActivity.java"

"${BUILD_TOOLS}/d8" \
    --release \
    --min-api 29 \
    --lib "${PLATFORM_JAR}" \
    --output "${OUT}/dex" \
    $(find "${OUT}/classes" -name '*.class')

(cd "${OUT}/dex" && zip -q -9 -u "${OUT}/unsigned.apk" classes.dex)
"${BUILD_TOOLS}/zipalign" -f 4 "${OUT}/unsigned.apk" "${OUT}/aligned.apk"

KEYSTORE="${DIR}/../../shell/carnot-debug.keystore"
if [ ! -f "${KEYSTORE}" ]; then
    mkdir -p "$(dirname "${KEYSTORE}")"
    keytool -genkeypair -v -keystore "${KEYSTORE}" -storepass carnot -keypass carnot \
        -alias carnot -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=CarnotOS,O=CarnotOS,C=US" >/dev/null 2>&1
fi

"${BUILD_TOOLS}/apksigner" sign \
    --min-sdk-version 29 \
    --v1-signing-enabled false \
    --ks "${KEYSTORE}" \
    --ks-key-alias carnot \
    --ks-pass pass:carnot \
    --key-pass pass:carnot \
    --out "${OUT}/carnot-sysui.apk" \
    "${OUT}/aligned.apk"

ls -lh "${OUT}/carnot-sysui.apk"
