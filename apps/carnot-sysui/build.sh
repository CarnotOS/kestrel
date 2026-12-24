#!/usr/bin/env bash
# Zero-Gradle bare-metal APK build for Carnot SystemUI (<= 28 KB, macOS & Linux CI portable)
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

if [ -z "${ANDROID_HOME:-}" ]; then
    if [ -n "${ANDROID_SDK_ROOT:-}" ] && [ -d "${ANDROID_SDK_ROOT}" ]; then
        ANDROID_HOME="${ANDROID_SDK_ROOT}"
    elif [ -d "${HOME}/Library/Android/sdk" ]; then
        ANDROID_HOME="${HOME}/Library/Android/sdk"
    elif [ -d "${HOME}/Android/Sdk" ]; then
        ANDROID_HOME="${HOME}/Android/Sdk"
    elif [ -d "/usr/local/lib/android/sdk" ]; then
        ANDROID_HOME="/usr/local/lib/android/sdk"
    elif [ -d "/opt/android-sdk" ]; then
        ANDROID_HOME="/opt/android-sdk"
    else
        echo "ERROR: Android SDK not found. Set ANDROID_HOME or ANDROID_SDK_ROOT." >&2
        exit 1
    fi
fi

if [ -d "${ANDROID_HOME}/build-tools/35.0.0" ]; then
    BUILD_TOOLS="${ANDROID_HOME}/build-tools/35.0.0"
else
    BT_VER="$(ls -1 "${ANDROID_HOME}/build-tools" 2>/dev/null | sort -t. -k1,1n -k2,2n -k3,3n | tail -n 1 || true)"
    if [ -z "${BT_VER}" ] || [ ! -d "${ANDROID_HOME}/build-tools/${BT_VER}" ]; then
        echo "ERROR: No Android build-tools found under ${ANDROID_HOME}/build-tools" >&2
        exit 1
    fi
    BUILD_TOOLS="${ANDROID_HOME}/build-tools/${BT_VER}"
fi

if [ -f "${ANDROID_HOME}/platforms/android-35/android.jar" ]; then
    PLATFORM_JAR="${ANDROID_HOME}/platforms/android-35/android.jar"
else
    PLAT_VER="$(ls -1 "${ANDROID_HOME}/platforms" 2>/dev/null | sed -n 's/^android-\([0-9][0-9]*\)$/\1/p' | sort -n | tail -n 1 || true)"
    if [ -z "${PLAT_VER}" ] || [ ! -f "${ANDROID_HOME}/platforms/android-${PLAT_VER}/android.jar" ]; then
        echo "ERROR: No Android platform android.jar found under ${ANDROID_HOME}/platforms" >&2
        exit 1
    fi
    PLATFORM_JAR="${ANDROID_HOME}/platforms/android-${PLAT_VER}/android.jar"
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

javac -g:none --release 11 \
    -classpath "${PLATFORM_JAR}" \
    -d "${OUT}/classes" \
    "${DIR}/src/org/carnot/sysui/CarnotNotificationListener.java" \
    "${DIR}/src/org/carnot/sysui/CarnotPanelActivity.java"

CLASSES=()
while IFS= read -r -d '' f; do
    CLASSES+=("$f")
done < <(find "${OUT}/classes" -name '*.class' -print0)

"${BUILD_TOOLS}/d8" \
    --release \
    --min-api 29 \
    --lib "${PLATFORM_JAR}" \
    --output "${OUT}/dex" \
    "${CLASSES[@]}"

(cd "${OUT}/dex" && zip -q -9 -u "${OUT}/unsigned.apk" classes.dex)
"${BUILD_TOOLS}/zipalign" -f 4 "${OUT}/unsigned.apk" "${OUT}/aligned.apk"

KEYSTORE="${CARNOT_KEYSTORE:-}"
if [ -z "${KEYSTORE}" ]; then
    if [ -f "${DIR}/../../shell/carnot-debug.keystore" ]; then
        KEYSTORE="${DIR}/../../shell/carnot-debug.keystore"
    else
        KEYSTORE="${OUT}/carnot-debug.keystore"
    fi
fi
if [ ! -f "${KEYSTORE}" ]; then
    keytool -genkeypair -v -keystore "${KEYSTORE}" -storepass carnot -keypass carnot \
        -alias carnot -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=CarnotOS,O=CarnotOS,C=US" >/dev/null 2>&1
fi

APK="${OUT}/carnot-sysui.apk"
"${BUILD_TOOLS}/apksigner" sign \
    --min-sdk-version 29 \
    --v1-signing-enabled false \
    --ks "${KEYSTORE}" \
    --ks-key-alias carnot \
    --ks-pass pass:carnot \
    --key-pass pass:carnot \
    --out "${APK}" \
    "${OUT}/aligned.apk"

"${BUILD_TOOLS}/zipalign" -c 4 "${APK}"
"${BUILD_TOOLS}/apksigner" verify "${APK}"
BYTES="$(wc -c < "${APK}" | tr -d ' ')"
echo "Built ${APK} (${BYTES} bytes)"
if [ "${BYTES}" -gt 28672 ]; then
    echo "ERROR: ${APK} exceeds 28 KB budget (${BYTES} > 28672)" >&2
    exit 1
fi
