#!/usr/bin/env bash
# CarnotOS Kestrel - 100% Read-Only USB Smartphone Compatibility Checker
#
# Probes a connected Android device over USB adb using strictly read-only
# commands (getprop, /proc/meminfo, uname, pm path, df, gsi_tool status).
# NEVER modifies settings, installs packages, unlocks bootloaders, or writes
# anything to the connected phone.
set -euo pipefail

SERIAL=""
ADB_BIN="${ADB:-}"

usage() {
    cat <<'EOF'
Usage: tools/check-device.sh [-s|--serial <adb-serial>] [--adb <path>]

Strictly read-only USB adb compatibility checker for CarnotOS Kestrel.
Inspects hardware, RAM tier, Project Treble / VNDK / API level, ABI and
GSI target (treble_arm64_bvN vs treble_a64_bvN), A/B dynamic partitions,
bootloader lock status, and Dynamic System Updates (DSU) readiness.
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        -s|--serial)
            [ $# -ge 2 ] || { echo "ERROR: --serial requires a value" >&2; exit 1; }
            SERIAL="$2"; shift 2 ;;
        --adb)
            [ $# -ge 2 ] || { echo "ERROR: --adb requires a path" >&2; exit 1; }
            ADB_BIN="$2"; shift 2 ;;
        -h|--help)
            usage; exit 0 ;;
        *)
            echo "ERROR: Unknown option: $1" >&2
            usage >&2
            exit 1 ;;
    esac
done

# Auto-detect adb
if [ -z "${ADB_BIN}" ]; then
    if command -v adb >/dev/null 2>&1; then
        ADB_BIN="$(command -v adb)"
    elif [ -x "${HOME}/Library/Android/sdk/platform-tools/adb" ]; then
        ADB_BIN="${HOME}/Library/Android/sdk/platform-tools/adb"
    elif [ -x "${HOME}/Android/Sdk/platform-tools/adb" ]; then
        ADB_BIN="${HOME}/Android/Sdk/platform-tools/adb"
    else
        echo "ERROR: adb not found. Install Android platform-tools or pass --adb <path>." >&2
        exit 1
    fi
fi

ADB_CMD=("${ADB_BIN}")
[ -n "${SERIAL}" ] && ADB_CMD+=(-s "${SERIAL}")

# Verify a single reachable device (read-only)
STATE=$("${ADB_CMD[@]}" get-state 2>/dev/null | tr -d '\r' || true)
if [ "${STATE}" != "device" ]; then
    echo "ERROR: No ready adb device found (state='${STATE:-none}')." >&2
    echo "Connected devices:" >&2
    "${ADB_BIN}" devices -l >&2 || true
    echo "Tip: Enable USB Debugging on the phone, accept the RSA prompt, or pass -s <serial>." >&2
    exit 1
fi

adb_ro() {
    "${ADB_CMD[@]}" shell "$1" 2>/dev/null | tr -d '\r' || true
}

prop() {
    local v
    v=$(adb_ro "getprop $1")
    printf '%s' "${v}"
}

# Collect strictly read-only properties
BRAND=$(prop ro.product.brand)
MANUFACTURER=$(prop ro.product.manufacturer)
MODEL=$(prop ro.product.model)
DEVICE=$(prop ro.product.device)
HARDWARE=$(prop ro.hardware)
PLATFORM=$(prop ro.board.platform)
SOC_MODEL=$(prop ro.soc.model)
[ -z "${SOC_MODEL}" ] && SOC_MODEL=$(prop ro.hardware.chipname)
ANDROID_REL=$(prop ro.build.version.release)
ANDROID_SDK=$(prop ro.build.version.sdk)
KERNEL_REL=$(adb_ro "uname -r")
KERNEL_ARCH=$(adb_ro "uname -m")

MEM_TOTAL_KB=$(adb_ro "awk '/^MemTotal:/{print \$2}' /proc/meminfo")
MEM_AVAIL_KB=$(adb_ro "awk '/^MemAvailable:/{print \$2}' /proc/meminfo")
MEM_TOTAL_MB=$(( ${MEM_TOTAL_KB:-0} / 1024 ))
MEM_AVAIL_MB=$(( ${MEM_AVAIL_KB:-0} / 1024 ))

TREBLE=$(prop ro.treble.enabled)
VNDK=$(prop ro.vndk.version)
BOARD_API=$(prop ro.board.api_level)
FIRST_API=$(prop ro.board.first_api_level)
[ -z "${FIRST_API}" ] && FIRST_API=$(prop ro.product.first_api_level)
VENDOR_SDK=$(prop ro.vendor.build.version.sdk)

CPU_ABI=$(prop ro.product.cpu.abi)
CPU_ABILIST=$(prop ro.product.cpu.abilist)
CPU_ABILIST64=$(prop ro.product.cpu.abilist64)
ZYGOTE=$(prop ro.zygote)
AB_UPDATE=$(prop ro.build.ab_update)
SLOT_SUFFIX=$(prop ro.boot.slot_suffix)
DYN_PARTS=$(prop ro.boot.dynamic_partitions)
SUPER_PART=$(prop ro.boot.super_partition)
SAR=$(prop ro.build.system_root_image)

FLASH_LOCKED=$(prop ro.boot.flash.locked)
VBOOT_STATE=$(prop ro.boot.verifiedbootstate)
OEM_UNLOCK_ALLOWED=$(prop sys.oem_unlock_allowed)

DYNSYS_PKG=$(adb_ro "pm path com.android.dynsystem")
DSU_FFLAG=$(prop persist.sys.fflag.override.settings_dynamic_system)
GSI_TOOL_STATUS=$(adb_ro "gsi_tool status")
DATA_AVAIL_KB=$(adb_ro "df -k /data | awk 'NR==2{print \$4}'")
DATA_AVAIL_GB=$(awk "BEGIN{printf \"%.1f\", ${DATA_AVAIL_KB:-0}/1048576}")

# Classify RAM tier
if [ "${MEM_TOTAL_MB}" -le 2300 ]; then
    RAM_TIER="2 GB class (Maximum CarnotOS Kestrel impact)"
elif [ "${MEM_TOTAL_MB}" -le 3300 ]; then
    RAM_TIER="3 GB class (High CarnotOS Kestrel impact)"
elif [ "${MEM_TOTAL_MB}" -le 4500 ]; then
    RAM_TIER="4 GB class (Strong CarnotOS Kestrel impact)"
else
    RAM_TIER="${MEM_TOTAL_MB} MiB class (Lean daily-driver profile)"
fi

# Determine recommended Treble GSI target
GSI_TARGET="unsupported"
GSI_ASSET="none"
GSI_REASON=""
if [ "${TREBLE}" != "true" ]; then
    GSI_TARGET="unsupported (no Project Treble)"
    GSI_REASON="ro.treble.enabled is '${TREBLE:-unset}'"
elif [ "${KERNEL_ARCH}" = "aarch64" ]; then
    if [ "${CPU_ABI}" = "arm64-v8a" ] || [ -n "${CPU_ABILIST64}" ]; then
        GSI_TARGET="treble_arm64_bvN"
        GSI_ASSET="carnot-kestrel-treble_arm64_bvN-vanilla.img.xz"
        GSI_REASON="64-bit ARM64 kernel + 64-bit userspace (${CPU_ABI})"
    else
        GSI_TARGET="treble_a64_bvN"
        GSI_ASSET="carnot-kestrel-treble_a64_bvN-vanilla.img.xz"
        GSI_REASON="64-bit ARM64 kernel + 32-bit binder64 userspace (${CPU_ABI}, zygote=${ZYGOTE:-unknown})"
    fi
else
    GSI_TARGET="unsupported (32-bit ${KERNEL_ARCH:-unknown} kernel)"
    GSI_REASON="CarnotOS GSI requires a 64-bit ARM64 kernel (aarch64)"
fi

# Bootloader summary
BOOTLOADER_STATUS="Unknown"
BOOTLOADER_UNLOCKED="0"
if [ "${FLASH_LOCKED}" = "0" ] || [ "${VBOOT_STATE}" = "orange" ]; then
    BOOTLOADER_STATUS="UNLOCKED (flash.locked=${FLASH_LOCKED:-?}, verifiedbootstate=${VBOOT_STATE:-?})"
    BOOTLOADER_UNLOCKED="1"
elif [ "${FLASH_LOCKED}" = "1" ] || [ "${VBOOT_STATE}" = "green" ]; then
    BOOTLOADER_STATUS="LOCKED (flash.locked=${FLASH_LOCKED:-?}, verifiedbootstate=${VBOOT_STATE:-?})"
fi

# DSU readiness
DSU_PKG_READY="no"
[ -n "${DYNSYS_PKG}" ] && DSU_PKG_READY="yes"
DSU_READY="no"
DSU_NOTES=""
if [ "${TREBLE}" = "true" ] && [ "${DSU_PKG_READY}" = "yes" ] && [ "${ANDROID_SDK:-0}" -ge 29 ]; then
    if [ "${BOOTLOADER_UNLOCKED}" = "1" ]; then
        if [ "${DATA_AVAIL_KB:-0}" -ge 4194304 ]; then
            DSU_READY="yes"
            DSU_NOTES="Treble + com.android.dynsystem + unlocked bootloader + ${DATA_AVAIL_GB} GiB free /data"
        else
            DSU_READY="low-space"
            DSU_NOTES="Free up /data storage to >= 4.0 GiB (currently ${DATA_AVAIL_GB} GiB)"
        fi
    else
        DSU_READY="needs-unlock"
        DSU_NOTES="com.android.dynsystem is installed, but custom unsigned GSIs require an unlocked bootloader"
    fi
else
    DSU_NOTES="Requires Android 10+ (SDK >= 29), Project Treble, and com.android.dynsystem"
fi

echo "========================================================================"
echo "  CarnotOS Kestrel - Read-Only Device Compatibility Report"
echo "========================================================================"
echo ""
echo "[1] Device & Hardware"
echo "  Brand / Model      : ${BRAND:-?} ${MODEL:-?} (${MANUFACTURER:-?}, codename: ${DEVICE:-?})"
echo "  SoC / Hardware     : ${SOC_MODEL:-${PLATFORM:-?}} (ro.hardware=${HARDWARE:-?}, platform=${PLATFORM:-?})"
echo "  RAM                : ${MEM_TOTAL_MB} MiB total, ${MEM_AVAIL_MB} MiB available -> ${RAM_TIER}"
echo "  Android / Kernel   : Android ${ANDROID_REL:-?} (API ${ANDROID_SDK:-?}) | Linux ${KERNEL_REL:-?} (${KERNEL_ARCH:-?})"
echo ""
echo "[2] Project Treble, VNDK & Partitions"
echo "  ro.treble.enabled  : ${TREBLE:-unset}"
echo "  VNDK / Board API   : vndk=${VNDK:-unset} | board_api=${BOARD_API:-unset} | first_api=${FIRST_API:-unset} | vendor_sdk=${VENDOR_SDK:-unset}"
echo "  ABI / Zygote       : primary=${CPU_ABI:-?} | list=${CPU_ABILIST:-?} | zygote=${ZYGOTE:-unset}"
echo "  Partition Layout   : ab_update=${AB_UPDATE:-false} (slot=${SLOT_SUFFIX:-none}) | dynamic_partitions=${DYN_PARTS:-false} (super=${SUPER_PART:-none}) | system_as_root=${SAR:-unset}"
echo "  GSI Recommendation : ${GSI_TARGET}"
echo "    Asset            : ${GSI_ASSET}"
echo "    Rationale        : ${GSI_REASON}"
echo ""
echo "[3] Bootloader & Dynamic System Updates (DSU)"
echo "  Bootloader State   : ${BOOTLOADER_STATUS}"
echo "  OEM Unlock Toggle  : sys.oem_unlock_allowed=${OEM_UNLOCK_ALLOWED:-unset}"
echo "  DSU Service        : com.android.dynsystem=${DSU_PKG_READY} (fflag=${DSU_FFLAG:-unset})"
echo "  /data Free Space   : ${DATA_AVAIL_GB} GiB"
echo "  gsi_tool status    : ${GSI_TOOL_STATUS:-unavailable (requires shell/root permission on some OEMs)}"
echo "  DSU Trial Ready    : ${DSU_READY} (${DSU_NOTES})"
echo ""
echo "[4] Recommended Way to Try CarnotOS Kestrel on This Device"
echo "  Option A - Zero-Unlock Bare-Metal OLED App Suite (Works RIGHT NOW, zero risk):"
echo "    Install CarnotLauncher, CarnotIME, CarnotSystemUI, CarnotFiles, CarnotClock, CarnotCalc"
echo "    via 'adb install' without unlocking the bootloader or wiping user data."
if [ "${GSI_TARGET}" = "treble_arm64_bvN" ] || [ "${GSI_TARGET}" = "treble_a64_bvN" ]; then
    if [ "${DSU_READY}" = "yes" ]; then
        echo "  Option B - Non-Destructive DSU Trial (RECOMMENDED FIRST FOR FULL OS):"
        echo "    Dual-boot ${GSI_ASSET} via DSU Sideloader / 'am start-activity -n com.android.dynsystem/...'"
        echo "    Stock Android stays untouched; a normal reboot restores your original OS."
    else
        echo "  Option B - Non-Destructive DSU Trial (Status: ${DSU_READY}):"
        echo "    ${DSU_NOTES}"
    fi
    if [ "${BOOTLOADER_UNLOCKED}" = "1" ]; then
        if [ "${DYN_PARTS}" = "true" ]; then
            echo "  Option C - Full Standalone GSI Flash (fastbootd / dynamic super):"
            echo "    1. Download & decompress ${GSI_ASSET}"
            echo "    2. adb reboot fastboot"
            echo "    3. fastboot erase system && fastboot flash system carnot-kestrel-${GSI_TARGET}-vanilla.img"
            echo "    4. fastboot -w && fastboot reboot  (backup data first!)"
        else
            echo "  Option C - Full Standalone GSI Flash (classic fastboot):"
            echo "    1. Download & decompress ${GSI_ASSET}"
            echo "    2. adb reboot bootloader"
            echo "    3. fastboot flash system carnot-kestrel-${GSI_TARGET}-vanilla.img && fastboot -w && fastboot reboot"
        fi
    else
        echo "  Option C - Full Standalone GSI Flash:"
        echo "    Requires unlocking the bootloader first (note: unlocking wipes /data; back up first)."
    fi
else
    echo "  Note: Standalone Treble GSI flashing is not applicable (${GSI_TARGET})."
    echo "        Use Option A (APK suite) or Magisk/KernelSU carnot-kestrel-module.zip if rooted."
fi
echo ""
echo "Check complete (strictly read-only; nothing on the device was modified)."
