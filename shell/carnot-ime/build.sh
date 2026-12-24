#!/usr/bin/env bash
# Zero-Gradle bare-metal APK build for Carnot Keyboard (~12 KB)
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
BUILD_TOOLS="${ANDROID_HOME}/build-tools/35.0.0"
PLATFORM_JAR="${ANDROID_HOME}/platforms/android-35/android.jar"

OUT="${DIR}/build"
rm -rf "${OUT}"
mkdir -p "${OUT}/res_compiled" "${OUT}/classes" "${OUT}/dex"

"${BUILD_TOOLS}/aapt2" compile \
    --dir "${DIR}/res" \
    -o "${OUT}/res_compiled/res.zip"

"${BUILD_TOOLS}/aapt2" link \
    -o "${OUT}/unsigned.apk" \
    -I "${PLATFORM_JAR}" \
    --manifest "${DIR}/AndroidManifest.xml" \
    --min-sdk-version 29 \
    --target-sdk-version 35 \
    --auto-add-overlay \
    "${OUT}/res_compiled/res.zip"

javac --release 11 \
    -classpath "${PLATFORM_JAR}" \
    -d "${OUT}/classes" \
    "${DIR}/src/org/carnot/ime/CarnotImeService.java"

"${BUILD_TOOLS}/d8" \
    --release \
    --min-api 29 \
    --lib "${PLATFORM_JAR}" \
    --output "${OUT}/dex" \
    $(find "${OUT}/classes" -name '*.class')

(cd "${OUT}/dex" && zip -q -9 -u "${OUT}/unsigned.apk" classes.dex)
"${BUILD_TOOLS}/zipalign" -z -f 4 "${OUT}/unsigned.apk" "${OUT}/aligned.apk"

KEYSTORE="${DIR}/../carnot-debug.keystore"
if [ ! -f "${KEYSTORE}" ]; then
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
    --out "${OUT}/carnot-ime.apk" \
    "${OUT}/aligned.apk"

ls -lh "${OUT}/carnot-ime.apk"
