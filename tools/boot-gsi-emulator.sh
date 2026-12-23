#!/usr/bin/env bash
# CarnotOS Kestrel - Non-Destructive Standalone Treble GSI Emulator Launcher
#
# Assembles an isolated temporary -sysdir (never modifying the Android SDK
# system-images directory in place) using tools/repack_super_gsi.py and launches
# Android Emulator 35+ with our compiled CarnotOS EROFS GSI and optional custom
# ARM64 kernel Image.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

GSI_PATH=""
KERNEL_PATH=""
SDK_PATH="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
SDK_SYSDIR=""
SYSDIR="/tmp/carnot-emulator-sysdir"
AVD_NAME="carnot-pixel"
PORT="5554"
MEMORY_MB="2560"
CORES="4"
GPU_MODE="host"
HEADLESS="0"
DRY_RUN="0"
WIPE_DATA="1"
SKIP_REPACK="0"

usage() {
    cat <<'EOF'
Usage: tools/boot-gsi-emulator.sh --gsi <path.img[.xz]> [options]

Options:
  --gsi <path>         Path to CarnotOS Treble GSI (.img or .img.xz)
  --kernel <path>      Optional custom ARM64 kernel Image (e.g. Image)
  --sdk <path>         Android SDK root (auto-detected if omitted)
  --sdk-sysdir <path>  Explicit read-only stock SDK system-image directory
  --sysdir <dir>       Temporary output sysdir (default: /tmp/carnot-emulator-sysdir)
  --avd <name>         AVD name under ANDROID_AVD_HOME (default: carnot-pixel)
  --port <num>         Emulator console port (default: 5554)
  --memory <mb>        Guest RAM in MiB (default: 2560)
  --cores <num>        Guest vCPU count (default: 4)
  --gpu <mode>         Emulator GPU mode (default: host)
  --headless           Run without a GUI window (-no-window)
  --no-wipe-data       Keep existing userdata partition instead of -wipe-data
  --skip-repack        Reuse an existing repacked --sysdir (verifies before boot)
  --dry-run            Validate inputs and print planned layout + emulator command
  -h, --help           Show this help text

Safety:
  NEVER modifies files inside <sdk>/system-images/. All repacking happens
  strictly inside --sysdir.
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --gsi)
            [ $# -ge 2 ] || { echo "ERROR: --gsi requires an argument" >&2; exit 1; }
            GSI_PATH="$2"; shift 2 ;;
        --kernel)
            [ $# -ge 2 ] || { echo "ERROR: --kernel requires an argument" >&2; exit 1; }
            KERNEL_PATH="$2"; shift 2 ;;
        --sdk)
            [ $# -ge 2 ] || { echo "ERROR: --sdk requires an argument" >&2; exit 1; }
            SDK_PATH="$2"; shift 2 ;;
        --sdk-sysdir)
            [ $# -ge 2 ] || { echo "ERROR: --sdk-sysdir requires an argument" >&2; exit 1; }
            SDK_SYSDIR="$2"; shift 2 ;;
        --sysdir)
            [ $# -ge 2 ] || { echo "ERROR: --sysdir requires an argument" >&2; exit 1; }
            SYSDIR="$2"; shift 2 ;;
        --avd)
            [ $# -ge 2 ] || { echo "ERROR: --avd requires an argument" >&2; exit 1; }
            AVD_NAME="$2"; shift 2 ;;
        --port)
            [ $# -ge 2 ] || { echo "ERROR: --port requires an argument" >&2; exit 1; }
            PORT="$2"; shift 2 ;;
        --memory)
            [ $# -ge 2 ] || { echo "ERROR: --memory requires an argument" >&2; exit 1; }
            MEMORY_MB="$2"; shift 2 ;;
        --cores)
            [ $# -ge 2 ] || { echo "ERROR: --cores requires an argument" >&2; exit 1; }
            CORES="$2"; shift 2 ;;
        --gpu)
            [ $# -ge 2 ] || { echo "ERROR: --gpu requires an argument" >&2; exit 1; }
            GPU_MODE="$2"; shift 2 ;;
        --headless)
            HEADLESS="1"; shift ;;
        --no-wipe-data)
            WIPE_DATA="0"; shift ;;
        --skip-repack)
            SKIP_REPACK="1"; shift ;;
        --dry-run)
            DRY_RUN="1"; shift ;;
        -h|--help)
            usage; exit 0 ;;
        *)
            echo "ERROR: Unknown option: $1" >&2
            usage >&2
            exit 1 ;;
    esac
done

# Auto-detect Android SDK root
if [ -z "${SDK_PATH}" ]; then
    if [ -d "${HOME}/Library/Android/sdk" ]; then
        SDK_PATH="${HOME}/Library/Android/sdk"
    elif [ -d "${HOME}/Android/Sdk" ]; then
        SDK_PATH="${HOME}/Android/Sdk"
    else
        echo "ERROR: Android SDK not found. Set ANDROID_HOME or pass --sdk <path>." >&2
        exit 1
    fi
fi

# Guard against writing inside SDK system-images
case "${SYSDIR}" in
    "${SDK_PATH}/system-images"*|"${SDK_PATH}/system-images/"*)
        echo "ERROR: Refusing to use --sysdir inside SDK system-images: ${SYSDIR}" >&2
        exit 1 ;;
esac

export ANDROID_HOME="${SDK_PATH}"
export ANDROID_SDK_ROOT="${SDK_PATH}"
if [ -z "${ANDROID_AVD_HOME:-}" ] && [ -d "${REPO_DIR}/.avd" ]; then
    export ANDROID_AVD_HOME="${REPO_DIR}/.avd"
fi

EMULATOR_BIN="${SDK_PATH}/emulator/emulator"
REPACK_PY="${SCRIPT_DIR}/repack_super_gsi.py"

if [ ! -f "${REPACK_PY}" ]; then
    echo "ERROR: Missing ${REPACK_PY}" >&2
    exit 1
fi

if [ "${SKIP_REPACK}" = "1" ]; then
    python3 "${REPACK_PY}" --verify-only --sysdir "${SYSDIR}"
else
    if [ -z "${GSI_PATH}" ]; then
        echo "ERROR: --gsi <path.img[.xz]> is required (or pass --skip-repack)." >&2
        usage >&2
        exit 1
    fi
    REPACK_ARGS=(--gsi "${GSI_PATH}" --sdk "${SDK_PATH}" --sysdir "${SYSDIR}")
    [ -n "${SDK_SYSDIR}" ] && REPACK_ARGS+=(--sdk-sysdir "${SDK_SYSDIR}")
    [ -n "${KERNEL_PATH}" ] && REPACK_ARGS+=(--kernel "${KERNEL_PATH}")
    [ "${DRY_RUN}" = "1" ] && REPACK_ARGS+=(--dry-run)
    python3 "${REPACK_PY}" "${REPACK_ARGS[@]}"
fi

EMU_ARGS=(
    -avd "${AVD_NAME}"
    -port "${PORT}"
    -sysdir "${SYSDIR}"
    -memory "${MEMORY_MB}"
    -cores "${CORES}"
    -gpu "${GPU_MODE}"
    -no-audio
    -no-boot-anim
    -no-snapshot-load
    -no-snapshot-save
)
[ -n "${KERNEL_PATH}" ] && EMU_ARGS+=(-kernel "${KERNEL_PATH}")
[ "${WIPE_DATA}" = "1" ] && EMU_ARGS+=(-wipe-data)
[ "${HEADLESS}" = "1" ] && EMU_ARGS+=(-no-window)

if [ "${DRY_RUN}" = "1" ]; then
    echo "[boot-gsi-emulator] DRY-RUN command:"
    printf '  ANDROID_HOME=%q ANDROID_AVD_HOME=%q %q' "${ANDROID_HOME}" "${ANDROID_AVD_HOME:-$HOME/.android/avd}" "${EMULATOR_BIN}"
    for arg in "${EMU_ARGS[@]}"; do
        printf ' %q' "${arg}"
    done
    printf '\n'
    exit 0
fi

if [ ! -x "${EMULATOR_BIN}" ]; then
    echo "ERROR: Android emulator binary not executable: ${EMULATOR_BIN}" >&2
    exit 1
fi

echo "[boot-gsi-emulator] Launching CarnotOS standalone GSI on emulator-${PORT} (avd=${AVD_NAME}, headless=${HEADLESS})..."
exec "${EMULATOR_BIN}" "${EMU_ARGS[@]}"
