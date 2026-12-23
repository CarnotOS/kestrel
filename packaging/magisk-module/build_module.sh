#!/usr/bin/env bash
# Builds a flashable Magisk / KernelSU / APatch systemless module ZIP for real Android phones.
# Supports both arm64-v8a and armeabi-v7a (2 GB Go-class devices).
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "${SCRIPT_DIR}/../.." && pwd)"
DIST_DIR="${REPO_DIR}/dist"
STAGE="${DIST_DIR}/module_stage"
VERSION="${VERSION:-v0.7.0-kestrel}"
VERSION_CODE="${VERSION_CODE:-700}"
INCLUDE_CORE_APPS="${INCLUDE_CORE_APPS:-1}"

rm -rf "${STAGE}"
mkdir -p \
    "${STAGE}/META-INF/com/google/android" \
    "${STAGE}/bin/arm64-v8a" \
    "${STAGE}/bin/armeabi-v7a" \
    "${STAGE}/apks"

# Ensure binaries and APKs exist
if [ ! -f "${REPO_DIR}/daemons/carnot-memd/build/arm64-v8a/carnot-memd" ]; then
    make -C "${REPO_DIR}/daemons/carnot-memd" all
fi
if [ ! -f "${REPO_DIR}/shell/carnot-launcher/build/carnot-launcher.apk" ]; then
    "${REPO_DIR}/shell/carnot-launcher/build.sh"
fi
if [ ! -f "${REPO_DIR}/shell/carnot-ime/build/carnot-ime.apk" ]; then
    "${REPO_DIR}/shell/carnot-ime/build.sh"
fi

cp "${REPO_DIR}/daemons/carnot-memd/build/arm64-v8a/carnot-memd" "${STAGE}/bin/arm64-v8a/carnot-memd"
cp "${REPO_DIR}/daemons/carnot-memd/build/armeabi-v7a/carnot-memd" "${STAGE}/bin/armeabi-v7a/carnot-memd"
cp "${REPO_DIR}/shell/carnot-launcher/build/carnot-launcher.apk" "${STAGE}/apks/CarnotLauncher.apk"
cp "${REPO_DIR}/shell/carnot-ime/build/carnot-ime.apk" "${STAGE}/apks/CarnotIME.apk"

# Optional Stage 3 Carnot Core Apps suite + CarnotSystemUI companion (set INCLUDE_CORE_APPS=0 to omit)
if [ "${INCLUDE_CORE_APPS}" = "1" ]; then
    for pair in \
        "apps/carnot-files/build/carnot-files.apk:CarnotFiles.apk" \
        "apps/carnot-clock/build/carnot-clock.apk:CarnotClock.apk" \
        "apps/carnot-calc/build/carnot-calc.apk:CarnotCalc.apk" \
        "apps/carnot-sysui/build/carnot-sysui.apk:CarnotSystemUI.apk"; do
        src="${REPO_DIR}/${pair%%:*}"
        dst="${pair#*:}"
        if [ -f "${src}" ]; then
            cp "${src}" "${STAGE}/apks/${dst}"
        fi
    done
fi

cat > "${STAGE}/module.prop" <<EOF
id=carnot_kestrel
name=CarnotOS Kestrel Engine
version=${VERSION}
versionCode=${VERSION_CODE}
author=CarnotOS Project
description=CarnotOS Kestrel v0.7 Play-Store-compliant compute + memory engine (carnot-memd: PSI, MGLRU, ZRAM multi-comp, GMS compaction & FG core isolation) + bare-metal Carnot Launcher, Keyboard & Core Apps suite.
EOF

cat > "${STAGE}/META-INF/com/google/android/update-binary" <<'EOF'
#!/sbin/sh
umask 022
ui_print() { echo "$1"; }
require_new_magisk() {
  ui_print "*******************************"
  ui_print " Please install Magisk v20.4+! "
  ui_print "*******************************"
  exit 1
}
OUTFD=$2
ZIPFILE=$3
mount /data 2>/dev/null
[ -f /data/adb/magisk/util_functions.sh ] || require_new_magisk
. /data/adb/magisk/util_functions.sh
[ $MAGISK_VER_CODE -lt 20400 ] && require_new_magisk
install_module
exit 0
EOF

cat > "${STAGE}/META-INF/com/google/android/updater-script" <<'EOF'
#MAGISK
EOF

cat > "${STAGE}/customize.sh" <<'EOF'
#!/system/bin/sh
ui_print "========================================="
ui_print "  CarnotOS Kestrel (Magisk / KernelSU)   "
ui_print "========================================="

ABI="$(getprop ro.product.cpu.abi)"
ui_print "- Detected device ABI: ${ABI}"

mkdir -p "${MODPATH}/system/bin"
case "${ABI}" in
  arm64*)
    cp "${MODPATH}/bin/arm64-v8a/carnot-memd" "${MODPATH}/system/bin/carnot-memd"
    ui_print "- Installed arm64-v8a carnot-memd"
    ;;
  armeabi*)
    cp "${MODPATH}/bin/armeabi-v7a/carnot-memd" "${MODPATH}/system/bin/carnot-memd"
    ui_print "- Installed armeabi-v7a carnot-memd"
    ;;
  *)
    abort "! Unsupported ABI: ${ABI} (requires arm64-v8a or armeabi-v7a)"
    ;;
esac

chmod 0755 "${MODPATH}/system/bin/carnot-memd"
chmod 0755 "${MODPATH}/post-fs-data.sh" "${MODPATH}/service.sh"
rm -rf "${MODPATH}/bin"

ui_print "- Installing Carnot Launcher & Carnot Keyboard APKs..."
pm install -r -g "${MODPATH}/apks/CarnotLauncher.apk" >/dev/null 2>&1 || true
pm install -r -g "${MODPATH}/apks/CarnotIME.apk" >/dev/null 2>&1 || true
for extra_apk in CarnotFiles.apk CarnotClock.apk CarnotCalc.apk CarnotSystemUI.apk; do
  if [ -f "${MODPATH}/apks/${extra_apk}" ]; then
    ui_print "- Installing optional ${extra_apk}..."
    pm install -r -g "${MODPATH}/apks/${extra_apk}" >/dev/null 2>&1 || true
  fi
done
appops set org.carnot.files MANAGE_EXTERNAL_STORAGE allow >/dev/null 2>&1 || true
cmd notification allow_listener org.carnot.sysui/org.carnot.sysui.CarnotNotificationListener >/dev/null 2>&1 || true
ui_print "- Done! Reboot to activate CarnotOS Kestrel."
EOF

cat > "${STAGE}/system.prop" <<'EOF'
persist.sys.sf.disable_blurs=1
ro.surface_flinger.supports_background_blur=0
ro.hwui.texture_cache_size=24
ro.hwui.layer_cache_size=16
ro.hwui.r_buffer_cache_size=4
ro.hwui.path_cache_size=8
ro.hwui.gradient_cache_size=1
ro.hwui.drop_shadow_cache_size=2
EOF

cat > "${STAGE}/post-fs-data.sh" <<'EOF'
#!/system/bin/sh
# Early kernel VM physics before userspace memory pressure builds
[ -w /sys/kernel/mm/lru_gen/enabled ] && echo 7 > /sys/kernel/mm/lru_gen/enabled 2>/dev/null
[ -w /sys/kernel/mm/lru_gen/min_ttl_ms ] && echo 1500 > /sys/kernel/mm/lru_gen/min_ttl_ms 2>/dev/null
[ -w /proc/sys/vm/page-cluster ] && echo 0 > /proc/sys/vm/page-cluster 2>/dev/null
[ -w /proc/sys/vm/swappiness ] && (echo 160 > /proc/sys/vm/swappiness 2>/dev/null || echo 100 > /proc/sys/vm/swappiness 2>/dev/null)
[ -w /proc/sys/vm/vfs_cache_pressure ] && echo 70 > /proc/sys/vm/vfs_cache_pressure 2>/dev/null
[ -w /proc/sys/vm/watermark_scale_factor ] && echo 150 > /proc/sys/vm/watermark_scale_factor 2>/dev/null
EOF

cat > "${STAGE}/service.sh" <<'EOF'
#!/system/bin/sh
MODDIR="${0%/*}"
while [ "$(getprop sys.boot_completed)" != "1" ]; do
    sleep 2
done
sleep 5

# Compositor & ActivityManager freezer policy
settings put global disable_window_blurs 1 2>/dev/null
settings put global window_animation_scale 0.25 2>/dev/null
settings put global transition_animation_scale 0.25 2>/dev/null
settings put global animator_duration_scale 0.25 2>/dev/null
settings put global cached_apps_freezer enabled 2>/dev/null
device_config put activity_manager use_freezer true 2>/dev/null
device_config put activity_manager freeze_debounce_timeout 4000 2>/dev/null

# Shrink logd ring buffer, boost SurfaceFlinger frame-pacing priority, compile tiny Carnot shell/IME to native ARM
logcat -G 64K 2>/dev/null || true
sf_pid="$(pidof surfaceflinger 2>/dev/null)"
[ -n "${sf_pid}" ] && renice -n -10 -p "${sf_pid}" 2>/dev/null || true
cmd package compile -m speed -f org.carnot.launcher >/dev/null 2>&1 || true
cmd package compile -m speed -f org.carnot.ime >/dev/null 2>&1 || true

# Launch persistent carnot-memd v0.7 daemon (Play-compliant GMS compaction + FG core isolation + ZRAM multi-comp)
pkill -x carnot-memd 2>/dev/null || true
nohup "${MODDIR}/system/bin/carnot-memd" --gms-compliant --compute-sched --grace 4 --swappiness 160 --ttl-ms 1500 </dev/null >/data/local/tmp/carnot_memd.log 2>&1 &
EOF

OUT_ZIP="${DIST_DIR}/carnot-kestrel-module.zip"
rm -f "${OUT_ZIP}"
(cd "${STAGE}" && zip -rq9 "${OUT_ZIP}" .)
rm -rf "${STAGE}"
ls -lh "${OUT_ZIP}"
