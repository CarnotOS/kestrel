#!/usr/bin/env bash
# Deploys CarnotOS Kestrel v0.6 stack onto a running rooted Android 15 device/simulator
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
SERIAL="${SERIAL:-emulator-5554}"

adb_s() { "${ADB}" -s "${SERIAL}" "$@"; }

echo "[carnot-deploy] Ensuring root on ${SERIAL}..."
adb_s root >/dev/null 2>&1 || true
sleep 1
adb_s wait-for-device

echo "[carnot-deploy] 1/5 Cleaning up any legacy prototype processes/packages..."
adb_s shell "pkill -x kestrel-memd 2>/dev/null || true; pkill -x carnot-memd 2>/dev/null || true"
adb_s shell "pm uninstall org.kestrel.launcher >/dev/null 2>&1 || true; pm uninstall org.kestrel.ime >/dev/null 2>&1 || true"
adb_s shell "rm -f /data/local/tmp/kestrel-memd /data/local/tmp/kestrel_memd_status.txt"

echo "[carnot-deploy] 2/5 Pushing & launching carnot-memd v0.6 (PSI + MGLRU + GMS-compliant compaction + FG core isolation)..."
adb_s push "${REPO_DIR}/daemons/carnot-memd/build/arm64-v8a/carnot-memd" /data/local/tmp/carnot-memd
adb_s shell "chmod 755 /data/local/tmp/carnot-memd"
adb_s shell "logcat -G 64K 2>/dev/null || true; sf=\$(pidof surfaceflinger 2>/dev/null); [ -n \"\$sf\" ] && renice -n -10 -p \$sf 2>/dev/null || true"
adb_s shell "nohup /data/local/tmp/carnot-memd --gms-compliant --compute-sched --grace 4 --swappiness 160 --ttl-ms 1500 </dev/null >/data/local/tmp/carnot_memd.log 2>&1 &"
sleep 1
adb_s shell "cat /data/local/tmp/carnot_memd.log"

echo "[carnot-deploy] 3/5 Installing, AOT-compiling & activating bare-metal Carnot Launcher + Carnot Keyboard..."
adb_s install -r -g "${REPO_DIR}/shell/carnot-launcher/build/carnot-launcher.apk" >/dev/null
adb_s install -r -g "${REPO_DIR}/shell/carnot-ime/build/carnot-ime.apk" >/dev/null
adb_s shell "cmd package compile -m speed -f org.carnot.launcher >/dev/null 2>&1 || true"
adb_s shell "cmd package compile -m speed -f org.carnot.ime >/dev/null 2>&1 || true"
adb_s shell "cmd package set-home-activity org.carnot.launcher/.CarnotLauncherActivity" || true
adb_s shell "ime enable org.carnot.ime/.CarnotImeService" || true
adb_s shell "ime set org.carnot.ime/.CarnotImeService" || true

echo "[carnot-deploy] 4/5 Applying CarnotOS userspace bloat diet & compositor/freezer policy..."
BLOAT_PKGS=(
    "com.google.android.apps.nexuslauncher"
    "com.android.launcher3"
    "com.google.android.inputmethod.latin"
    "com.google.android.gms"
    "com.google.android.gsf"
    "com.android.vending"
    "com.google.android.googlequicksearchbox"
    "com.google.android.apps.wellbeing"
    "com.google.android.as"
    "com.google.android.as.oss"
    "com.google.android.tts"
    "com.google.android.apps.maps"
    "com.google.android.youtube"
    "com.google.android.apps.photos"
    "com.google.android.apps.docs"
    "com.google.android.gm"
    "com.google.android.apps.safetyhub"
    "com.android.settings.intelligence"
    "com.google.android.settings.intelligence"
    "com.google.android.marvin.talkback"
    "com.google.android.projection.gearhead"
    "com.google.android.setupwizard"
    "com.google.android.partnersetup"
    "com.google.android.feedback"
    "com.google.android.onetimeinitializer"
    "com.google.android.configupdater"
    "com.google.android.gms.location.history"
    "com.google.android.apps.turbo"
    "com.android.dreams.basic"
    "com.android.dreams.phototable"
    "com.android.wallpaper.livepicker"
)
for pkg in "${BLOAT_PKGS[@]}"; do
    adb_s shell "pm disable-user --user 0 ${pkg} >/dev/null 2>&1 && am force-stop ${pkg} >/dev/null 2>&1 || true"
done

adb_s shell "
    settings put global disable_window_blurs 1
    settings put global window_animation_scale 0.25
    settings put global transition_animation_scale 0.25
    settings put global animator_duration_scale 0.25
    settings put global cached_apps_freezer enabled
    settings put secure screensaver_enabled 0
    settings put secure doze_enabled 0

    device_config put activity_manager use_freezer true
    device_config put activity_manager freeze_debounce_timeout 4000
    device_config put activity_manager max_cached_processes 12
    device_config put activity_manager bg_auto_restrict_abusive_apps true

    settings put global activity_starts_logging_enabled 0
    settings put global send_action_app_error 0
    settings put secure usage_stats_enabled 0

    setprop persist.sys.sf.disable_blurs 1
    setprop debug.hwui.skia_atrace_enabled false
"

echo "[carnot-deploy] 5/5 Launching CarnotOS Kestrel v0.6 Shell..."
adb_s shell "am start -n org.carnot.launcher/.CarnotLauncherActivity >/dev/null 2>&1 || true"
sleep 5
adb_s shell "cat /data/local/tmp/carnot_memd_status.txt 2>/dev/null || true"
echo "[carnot-deploy] CarnotOS Kestrel v0.6 ACTIVE."
