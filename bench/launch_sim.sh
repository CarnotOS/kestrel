#!/usr/bin/env bash
# Launches the constrained CarnotOS simulator and waits until ready with adb root.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

AVD_NAME="${AVD_NAME:-carnot-2g}"
RAM_MB="${RAM_MB:-2048}"
CORES="${CORES:-2}"
HEADLESS="${HEADLESS:-1}"
COLD_BOOT="${COLD_BOOT:-1}"
CARNOT_KERNEL="${CARNOT_KERNEL:-}"
PORT="${PORT:-5554}"

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export ANDROID_SDK_ROOT="${ANDROID_HOME}"
export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-${REPO_DIR}/.avd}"
EMULATOR="${ANDROID_HOME}/emulator/emulator"
ADB="${ANDROID_HOME}/platform-tools/adb"
SERIAL="emulator-${PORT}"

if "${ADB}" devices | grep -q "^${SERIAL}[[:space:]]*device"; then
    echo "[carnot-sim] ${SERIAL} is already running."
    exit 0
fi

ARGS=(
    -avd "${AVD_NAME}"
    -port "${PORT}"
    -memory "${RAM_MB}"
    -cores "${CORES}"
    -no-audio
    -no-boot-anim
    -gpu host
)
[ "${HEADLESS}" = "1" ] && ARGS+=(-no-window)
[ "${COLD_BOOT}" = "1" ] && ARGS+=(-no-snapshot-load -no-snapshot-save)
[ -n "${CARNOT_KERNEL}" ] && ARGS+=(-kernel "${CARNOT_KERNEL}")

LOG_FILE="/tmp/carnot-sim-${PORT}.log"
nohup "${EMULATOR}" "${ARGS[@]}" </dev/null >"${LOG_FILE}" 2>&1 &
echo "[carnot-sim] Starting ${AVD_NAME} (log=${LOG_FILE})..."

"${ADB}" -s "${SERIAL}" wait-for-device
for _ in $(seq 1 180); do
    BOOT=$("${ADB}" -s "${SERIAL}" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')
    [ "${BOOT}" = "1" ] && break
    sleep 1
done

sleep 4
"${ADB}" -s "${SERIAL}" root >/dev/null 2>&1 || true
sleep 2
"${ADB}" -s "${SERIAL}" wait-for-device
"${ADB}" -s "${SERIAL}" shell "wm dismiss-keyguard; input keyevent 82" >/dev/null 2>&1 || true
echo "[carnot-sim] READY: ${SERIAL}"
