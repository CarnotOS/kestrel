#!/usr/bin/env bash
# Creates the CarnotOS constrained low-end smartphone AVD (ARM64 Android 15)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

AVD_NAME="${AVD_NAME:-carnot-2g}"
SYS_IMG="${SYS_IMG:-system-images;android-35;google_apis;arm64-v8a}"
RAM_MB="${RAM_MB:-2048}"
CORES="${CORES:-2}"

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export ANDROID_SDK_ROOT="${ANDROID_HOME}"
export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-${REPO_DIR}/.avd}"
mkdir -p "${ANDROID_AVD_HOME}"

AVDMANAGER="${AVDMANAGER:-${ANDROID_HOME}/cmdline-tools/latest/bin/avdmanager}"

if [ -d "${ANDROID_AVD_HOME}/${AVD_NAME}.avd" ]; then
    echo "[carnot-sim] AVD '${AVD_NAME}' already exists. Re-applying low-end profile..."
else
    echo "[carnot-sim] Creating AVD '${AVD_NAME}' (${SYS_IMG}) in ${ANDROID_AVD_HOME}..."
    echo "no" | "${AVDMANAGER}" create avd \
        --name "${AVD_NAME}" \
        --package "${SYS_IMG}" \
        --force
fi

CFG="${ANDROID_AVD_HOME}/${AVD_NAME}.avd/config.ini"

set_cfg() {
    local key="$1" val="$2"
    if grep -q "^${key}=" "$CFG" 2>/dev/null; then
        sed -i '' "s|^${key}=.*|${key}=${val}|" "$CFG"
    else
        echo "${key}=${val}" >> "$CFG"
    fi
}

set_cfg "hw.ramSize" "${RAM_MB}"
set_cfg "hw.cpu.ncore" "${CORES}"
set_cfg "hw.lcd.width" "720"
set_cfg "hw.lcd.height" "1600"
set_cfg "hw.lcd.density" "320"
set_cfg "vm.heapSize" "192"
set_cfg "disk.dataPartition.size" "4096M"
set_cfg "hw.gpu.enabled" "yes"
set_cfg "hw.gpu.mode" "host"
set_cfg "hw.keyboard" "yes"
set_cfg "hw.mainKeys" "no"
set_cfg "showDeviceFrame" "no"

echo "[carnot-sim] Configured ${AVD_NAME}: RAM=${RAM_MB}MB, CORES=${CORES}, LCD=720x1600@320dpi"
