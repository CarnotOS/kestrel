#!/usr/bin/env bash
# CarnotOS Kestrel v0.7 - Real-Phone USB Installer (Works on BOTH non-root & rooted Android 10-15 phones!)
#
# Non-root mode (works on locked-bootloader budget phones):
#   - Installs CarnotLauncher (16 KB) & CarnotIME (16 KB)
#   - Optional --core-apps: also installs CarnotFiles, CarnotClock, CarnotCalc & CarnotSystemUI (~16-20 KB each)
#   - Activates Carnot Keyboard & sets default Home Launcher
#   - Disables real-time compositor blurs & trims sluggish animations
#   - Optionally trims safe non-essential preinstalled bloat (--debloat)
#
# Root mode (auto-detected via `adb root` or `su`):
#   - Also pushes ABI-matched carnot-memd v0.7 (arm64-v8a or armeabi-v7a)
#   - Applies kernel MGLRU + ZRAM + PSI + Play-compliant GMS compaction + FG core isolation
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
ADB="${ADB:-$(command -v adb || echo "$HOME/Library/Android/sdk/platform-tools/adb")}"
DEBLOAT=0
CORE_APPS=0
SERIAL_ARGS=()

for arg in "$@"; do
    case "$arg" in
        --debloat) DEBLOAT=1 ;;
        --core-apps|--with-core-apps) CORE_APPS=1 ;;
        --serial=*) SERIAL_ARGS=(-s "${arg#--serial=}") ;;
    esac
done

adb_run() { "${ADB}" "${SERIAL_ARGS[@]}" "$@"; }

echo "[carnot-usb] Waiting for connected Android phone over USB ADB..."
adb_run wait-for-device

MODEL="$(adb_run shell getprop ro.product.model | tr -d '\r')"
ABI="$(adb_run shell getprop ro.product.cpu.abi | tr -d '\r')"
SDK="$(adb_run shell getprop ro.build.version.sdk | tr -d '\r')"
RAM_KB="$(adb_run shell "awk '/MemTotal/{print \$2}' /proc/meminfo" | tr -d '\r')"
RAM_MB="$((RAM_KB / 1024))"

echo "[carnot-usb] Detected: ${MODEL} | Android API ${SDK} | ABI=${ABI} | RAM=${RAM_MB} MB"

# 1. Install bare-metal Launcher & Keyboard (works on ANY Android phone, root not required!)
echo "[carnot-usb] Installing Carnot Launcher & Carnot Keyboard..."
adb_run install -r "${REPO_DIR}/shell/carnot-launcher/build/carnot-launcher.apk"
adb_run install -r "${REPO_DIR}/shell/carnot-ime/build/carnot-ime.apk"

# 1b. Optional Stage 3 Carnot Core Apps suite (--core-apps)
if [ "${CORE_APPS}" = "1" ]; then
    echo "[carnot-usb] Installing optional Carnot Core Apps suite (Files, Clock, Calc, SystemUI)..."
    for apk in \
        "${REPO_DIR}/apps/carnot-files/build/carnot-files.apk" \
        "${REPO_DIR}/apps/carnot-clock/build/carnot-clock.apk" \
        "${REPO_DIR}/apps/carnot-calc/build/carnot-calc.apk" \
        "${REPO_DIR}/apps/carnot-sysui/build/carnot-sysui.apk"; do
        if [ -f "${apk}" ]; then
            adb_run install -r "${apk}"
        fi
    done
    adb_run shell "appops set org.carnot.files MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1 || true"
    adb_run shell "cmd notification allow_listener org.carnot.sysui/org.carnot.sysui.CarnotNotificationListener >/dev/null 2>&1 || true"
fi

echo "[carnot-usb] Activating Carnot Keyboard & compositor optimizations..."
adb_run shell "ime enable org.carnot.ime/.CarnotImeService" || true
adb_run shell "ime set org.carnot.ime/.CarnotImeService" || true
adb_run shell "cmd package set-home-activity org.carnot.launcher/.CarnotLauncherActivity" || true
adb_run shell "
    settings put global disable_window_blurs 1
    settings put global window_animation_scale 0.25
    settings put global transition_animation_scale 0.25
    settings put global animator_duration_scale 0.25
    settings put global cached_apps_freezer enabled
" || true

# 2. Optional safe user-0 debloat (reversible via `pm enable`, never touches core apps or GMS unless requested)
if [ "${DEBLOAT}" = "1" ]; then
    echo "[carnot-usb] Applying reversible user-0 bloat trim..."
    SAFE_BLOAT=(
        "com.google.android.apps.wellbeing"
        "com.google.android.feedback"
        "com.google.android.marvin.talkback"
        "com.android.dreams.basic"
        "com.android.dreams.phototable"
        "com.android.wallpaper.livepicker"
        "com.google.android.googlequicksearchbox"
        "com.google.android.tts"
    )
    for pkg in "${SAFE_BLOAT[@]}"; do
        adb_run shell "pm disable-user --user 0 ${pkg} >/dev/null 2>&1 || true"
    done
fi

# 3. Check for root access to deploy native carnot-memd daemon
HAS_ROOT=0
if adb_run shell "id -u" 2>/dev/null | tr -d '\r' | grep -qx "0"; then
    HAS_ROOT=1
elif adb_run shell "su -c id -u" 2>/dev/null | tr -d '\r' | grep -qx "0"; then
    HAS_ROOT=2
fi

if [ "${HAS_ROOT}" != "0" ]; then
    BIN_PATH=""
    case "${ABI}" in
        arm64*)   BIN_PATH="${REPO_DIR}/daemons/carnot-memd/build/arm64-v8a/carnot-memd" ;;
        armeabi*) BIN_PATH="${REPO_DIR}/daemons/carnot-memd/build/armeabi-v7a/carnot-memd" ;;
    esac
    if [ -n "${BIN_PATH}" ] && [ -f "${BIN_PATH}" ]; then
        echo "[carnot-usb] Root detected! Deploying carnot-memd (${ABI})..."
        adb_run push "${BIN_PATH}" /data/local/tmp/carnot-memd
        if [ "${HAS_ROOT}" = "1" ]; then
            adb_run shell "chmod 755 /data/local/tmp/carnot-memd; logcat -G 64K 2>/dev/null || true; sf=\$(pidof surfaceflinger 2>/dev/null); [ -n \"\$sf\" ] && renice -n -10 -p \$sf 2>/dev/null || true; cmd package compile -m speed -f org.carnot.launcher >/dev/null 2>&1 || true; cmd package compile -m speed -f org.carnot.ime >/dev/null 2>&1 || true; pkill -x carnot-memd 2>/dev/null || true; nohup /data/local/tmp/carnot-memd --gms-compliant --compute-sched --grace 4 --swappiness 160 --ttl-ms 1500 </dev/null >/data/local/tmp/carnot_memd.log 2>&1 &"
        else
            adb_run shell "su -c 'chmod 755 /data/local/tmp/carnot-memd; logcat -G 64K 2>/dev/null || true; pkill -x carnot-memd 2>/dev/null || true; nohup /data/local/tmp/carnot-memd --gms-compliant --compute-sched --grace 4 --swappiness 160 --ttl-ms 1500 </dev/null >/data/local/tmp/carnot_memd.log 2>&1 &'"
        fi
        sleep 2
        adb_run shell "cat /data/local/tmp/carnot_memd_status.txt 2>/dev/null || true"
    fi
else
    echo "[carnot-usb] Non-root phone detected: Launcher, Keyboard, and compositor trims active."
    echo "             For persistent kernel-level carnot-memd, flash dist/carnot-kestrel-module.zip in Magisk/KernelSU."
fi

adb_run shell "am start -n org.carnot.launcher/.CarnotLauncherActivity >/dev/null 2>&1 || true"
echo "[carnot-usb] CarnotOS Kestrel installed on ${MODEL}!"
