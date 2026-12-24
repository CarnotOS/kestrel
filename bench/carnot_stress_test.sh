#!/usr/bin/env bash
# CarnotOS Kestrel - 6-Stage Real-World Budget Smartphone Stress & Torture Harness
#
# Runs a 6-stage torture test on emulator-5554 or any real Android phone over ADB:
#   Stage 1: Extreme RAM Cliff Survival (1.5 GB -> 1.12 GB -> 1.0 GB via mem_balloon)
#   Stage 2: 100-Cycle Rapid App-Switch & Hot-Resume Storm (under 1.5 GB eff. RAM)
#   Stage 3: Concurrent Memory Spike (384/512 MB) + 4-Thread CPU/I/O Storm + Live Scroll
#   Stage 4: Keyboard & Input Torture Under Pressure (CarnotIME pop-up/emoji/swipe)
#   Stage 5: 40-Combination Theme (A1..B4) x 64K Procedural Art Thrash & Leak Gate
#   Stage 6: Post-Torture Endurance & Clean Recovery (idle CPU, MemAvailable, 0 crashes)

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
METRICS_PY="${SCRIPT_DIR}/stress_metrics.py"
BALLOON_BIN="${SCRIPT_DIR}/mem_balloon"
BURNER_BIN="${SCRIPT_DIR}/stress_burner"
ADB="${ADB:-${HOME}/Library/Android/sdk/platform-tools/adb}"
if [ ! -x "${ADB}" ]; then
    ADB="$(command -v adb 2>/dev/null || echo adb)"
fi

MODE="full"
SERIAL=""
STAGES_CSV="1,2,3,4,5,6"
OUT_DIR=""
NO_BALLOON=0
STRICT=1
DRY_RUN=0
KEEP_LOGS=0

usage() {
    cat <<EOF
Usage: $(basename "$0") [OPTIONS]

Options:
  --quick                Fast ~5-minute CI/dev torture run
  --full                 Complete ~15-minute release-signoff torture run (default)
  --serial=<id>          Target ADB serial (default: emulator-5554 or sole device)
  --stages=<csv>         Comma-separated stages to run (default: 1,2,3,4,5,6)
  --out-dir=<path>       Output directory (default: results/stress-<timestamp>)
  --no-balloon           Skip mem_balloon (use native RAM on 2 GB Go hardware)
  --balloon-bin=<path>   Override mem_balloon binary path
  --strict               Exit non-zero if any hard gate fails (default: enabled)
  --no-strict            Always exit 0 after generating scorecard
  --dry-run              Print planned stages/commands without touching device
  --keep-logs            Preserve all raw logs even on PASS
  -h, --help             Show this help text
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --quick) MODE="quick" ;;
        --full) MODE="full" ;;
        --serial=*) SERIAL="${1#*=}" ;;
        --serial) shift; SERIAL="${1:-}" ;;
        --stages=*) STAGES_CSV="${1#*=}" ;;
        --stages) shift; STAGES_CSV="${1:-}" ;;
        --out-dir=*) OUT_DIR="${1#*=}" ;;
        --out-dir) shift; OUT_DIR="${1:-}" ;;
        --no-balloon) NO_BALLOON=1 ;;
        --balloon-bin=*) BALLOON_BIN="${1#*=}" ;;
        --strict) STRICT=1 ;;
        --no-strict) STRICT=0 ;;
        --dry-run) DRY_RUN=1 ;;
        --keep-logs) KEEP_LOGS=1 ;;
        -h|--help) usage; exit 0 ;;
        *)
            echo "[carnot-stress] ERROR: Unknown option: $1" >&2
            usage >&2
            exit 2
            ;;
    esac
    shift
done

if [ -z "${OUT_DIR}" ]; then
    OUT_DIR="${SCRIPT_DIR}/../results/stress-$(date +%Y%m%d-%H%M%S)"
fi

stage_enabled() {
    local n="$1"
    case ",${STAGES_CSV}," in
        *,"${n}",*) return 0 ;;
        *) return 1 ;;
    esac
}

log() {
    printf '[carnot-stress %s] %s\n' "$(date +%H:%M:%S)" "$*"
}

adb_cmd() {
    "${ADB}" -s "${SERIAL}" "$@" </dev/null
}

adb_sh() {
    "${ADB}" -s "${SERIAL}" shell "$@" </dev/null
}

# Mode-dependent counts
if [ "${MODE}" = "quick" ]; then
    S1_TIERS=("1.5GB:1536" "1.12GB:1147")
    S2_CYCLES=30
    S3_SPIKE_MB=384
    S3_SCROLLS_PER_APP=10
    S4_CYCLES=5
    S4_EMOJI_CYCLES=2
    S5_MAX_COMBOS=20
    S5_EXTRA_FLIPS=0
    S6_SETTLE_SEC=20
else
    S1_TIERS=("1.5GB:1536" "1.12GB:1147" "1.0GB:1024")
    S2_CYCLES=100
    S3_SPIKE_MB=512
    S3_SCROLLS_PER_APP=20
    S4_CYCLES=15
    S4_EMOJI_CYCLES=10
    S5_MAX_COMBOS=40
    S5_EXTRA_FLIPS=4
    S6_SETTLE_SEC=30
fi

if [ "${DRY_RUN}" = "1" ]; then
    echo "=== CarnotOS 6-Stage Stress & Torture Test (DRY-RUN) ==="
    echo "  mode        : ${MODE}"
    echo "  serial      : ${SERIAL:-auto-detect}"
    echo "  stages      : ${STAGES_CSV}"
    echo "  out_dir     : ${OUT_DIR}"
    echo "  no_balloon  : ${NO_BALLOON}"
    echo "  strict      : ${STRICT}"
    echo "  balloon_bin : ${BALLOON_BIN} ($( [ -x "${BALLOON_BIN}" ] && echo OK || echo MISSING ))"
    echo "  burner_bin  : ${BURNER_BIN} ($( [ -x "${BURNER_BIN}" ] && echo OK || echo MISSING ))"
    echo "  metrics_py  : ${METRICS_PY} ($( [ -x "${METRICS_PY}" ] && echo OK || echo MISSING ))"
    stage_enabled 1 && echo "  [Stage 1] RAM Cliff Survival: ${S1_TIERS[*]} (10 Carnot + WebView/microG/Calendar/Camera)"
    stage_enabled 2 && echo "  [Stage 2] Rapid App-Switch Storm: ${S2_CYCLES} cycles across 9 apps under 1.5 GB (HWUI+SF frame gates)"
    stage_enabled 3 && echo "  [Stage 3] Concurrent ${S3_SPIKE_MB} MB Spike + 4-Thread dex2oat_stress + ${S3_SCROLLS_PER_APP} scrolls/app"
    stage_enabled 4 && echo "  [Stage 4] CarnotIME Torture: ${S4_CYCLES} invoke cycles, ${S4_EMOJI_CYCLES} emoji+swipe passes (nav-safe bounds)"
    stage_enabled 5 && echo "  [Stage 5] Theme x 64K Art Thrash: ${S5_MAX_COMBOS} combos + ${S5_EXTRA_FLIPS} extra flips + PrivDirty+SwapPss/Dalvik/Binder leak gate"
    stage_enabled 6 && echo "  [Stage 6] Post-Torture Recovery: release balloon + ${S6_SETTLE_SEC}s settle + 10s idle CPU/crash audit"
    echo "[carnot-stress] DRY-RUN PASS (zero device mutations)"
    exit 0
fi

# Verify local helper binaries exist
for bin in "${BALLOON_BIN}" "${BURNER_BIN}" "${METRICS_PY}"; do
    if [ ! -x "${bin}" ]; then
        echo "[carnot-stress] ERROR: Missing executable helper: ${bin}" >&2
        echo "  Build native helpers with: make -C ${SCRIPT_DIR} all" >&2
        exit 1
    fi
done

# Auto-detect serial if omitted
if [ -z "${SERIAL}" ]; then
    if "${ADB}" devices </dev/null | grep -q "^emulator-5554[[:space:]]\+device"; then
        SERIAL="emulator-5554"
    else
        SERIAL="$("${ADB}" devices </dev/null | awk 'NR>1 && $2=="device" {print $1; exit}')"
    fi
fi
if [ -z "${SERIAL}" ]; then
    echo "[carnot-stress] ERROR: No online ADB device found." >&2
    exit 1
fi

mkdir -p "${OUT_DIR}/logs" "${OUT_DIR}/tmp"
RAW_JSON="${OUT_DIR}/raw_results.json"
echo '{}' > "${RAW_JSON}"
CUM_CRASH_LOG="${OUT_DIR}/logs/logcat_crash.txt"
: > "${CUM_CRASH_LOG}"

ORIG_STYLE="warm:color:waves"
ORIG_NIGHT="yes"
CLEANUP_ARMED=1

stop_balloon() {
    adb_sh "pkill -x carnot_balloon 2>/dev/null || true" || true
}

stop_burner() {
    adb_sh "pkill -x dex2oat_stress 2>/dev/null || true; rm -f /data/local/tmp/carnot_stress_io_*.bin" || true
}

start_balloon_for_target_mib() {
    local target_mib="$1"
    stop_balloon
    if [ "${NO_BALLOON}" = "1" ]; then
        log "Balloon skipped (--no-balloon; native RAM = ${MEM_TOTAL_MIB} MiB)"
        return 0
    fi
    local lock_mb
    lock_mb="$(python3 -c "print(max(0, int(round(${MEM_TOTAL_MIB} - ${target_mib}))))")"
    if [ "${lock_mb}" -le 64 ]; then
        log "Balloon not needed for target ${target_mib} MiB (MemTotal=${MEM_TOTAL_MIB} MiB)"
        return 0
    fi
    adb_sh "nohup /data/local/tmp/carnot_balloon ${lock_mb} >/data/local/tmp/carnot_stress_balloon.log 2>&1 &"
    sleep 2
    local bpid
    bpid="$(adb_sh "pidof carnot_balloon 2>/dev/null || true" | tr -d '\r')"
    log "carnot_balloon active: locked ${lock_mb} MiB (target eff ~${target_mib} MiB, pid=${bpid:-unknown})"
}

cleanup() {
    if [ "${CLEANUP_ARMED}" != "1" ]; then
        return
    fi
    CLEANUP_ARMED=0
    log "Running trap cleanup: stopping stressors, removing temp files, restoring theme..."
    stop_burner
    stop_balloon
    adb_sh "rm -f /data/local/tmp/carnot_stress_*.log /data/local/tmp/carnot_stress_*.xml /data/local/tmp/carnot_stress_io_*.bin" || true
    adb_sh "settings put system carnot_visual_style ${ORIG_STYLE:-warm:color:waves}" || true
    adb_sh "cmd uimode night ${ORIG_NIGHT:-yes}" >/dev/null 2>&1 || true
    adb_sh "am broadcast -a org.carnot.ACTION_THEME_CHANGED" >/dev/null 2>&1 || true
    adb_sh "am start -n org.carnot.launcher/.CarnotLauncherActivity" >/dev/null 2>&1 || true
}
trap cleanup EXIT INT TERM

# --- Helpers for JSON state & device telemetry ---

json_set() {
    local key="$1"
    local val_json="$2"
    python3 - "${RAW_JSON}" "${key}" "${val_json}" <<'PY'
import json, sys
path, key, raw_val = sys.argv[1:4]
doc = json.loads(open(path, encoding="utf-8").read())
doc[key] = json.loads(raw_val)
open(path, "w", encoding="utf-8").write(json.dumps(doc, indent=2) + "\n")
PY
}

get_memd_status_file() {
    adb_sh "if [ -r /data/misc/carnot/status.txt ]; then echo /data/misc/carnot/status.txt; elif [ -r /data/local/tmp/carnot_memd_status.txt ]; then echo /data/local/tmp/carnot_memd_status.txt; else echo ''; fi" | tr -d '\r'
}

read_memd_field() {
    local field="$1"
    local def="${2:-0}"
    if [ -z "${MEMD_STATUS_FILE}" ]; then
        echo "${def}"
        return
    fi
    local v
    v="$(adb_sh "grep -m1 '^${field}=' '${MEMD_STATUS_FILE}' 2>/dev/null | cut -d= -f2" | tr -d '\r')"
    echo "${v:-${def}}"
}

get_pid() {
    local proc="$1"
    adb_sh "pidof '${proc}' 2>/dev/null | awk '{print \$1}'" | tr -d '\r'
}

sample_smaps_json() {
    local pid="$1"
    local tmpf="${OUT_DIR}/tmp/smaps_${pid}.txt"
    if [ -z "${pid}" ]; then
        echo '{"pss_kb":0,"swappss_kb":0,"priv_dirty_kb":0,"priv_clean_kb":0,"phys_mib":0,"swap_mib":0,"total_pss_mib":0,"priv_dirty_mib":0,"priv_clean_mib":0,"dirty_plus_swap_mib":0}'
        return
    fi
    adb_sh "cat /proc/${pid}/smaps_rollup 2>/dev/null || true" > "${tmpf}"
    python3 "${METRICS_PY}" parse-smaps "${tmpf}"
}

count_crash_file() {
    local crash_file="$1"
    python3 - "${crash_file}" "${OUT_DIR}/logs/external_warnings.txt" <<'PY'
import re, sys
raw = open(sys.argv[1], errors="replace").read()
blocks = re.split(r"(?=--------- beginning of|FATAL EXCEPTION:|\*\*\* \*\*\* \*\*\*)", raw)
carnot_crashes = 0
ext_warns = []
for b in blocks:
    if ("FATAL EXCEPTION:" not in b) and ("*** *** ***" not in b):
        continue
    if "me.phh.treble.app" in b:
        ext_warns.append(b.strip()[:300])
        continue
    carnot_crashes += 1
if ext_warns:
    with open(sys.argv[2], "a", encoding="utf-8") as wf:
        wf.write("\n---\n".join(ext_warns) + "\n")
print(carnot_crashes)
PY
}

# Flush any stray crashes between stages into CUM_CRASH_LOG and clear crash ring buffer
reset_stage_crashes() {
    local stage_tag="$1"
    local stray_file="${OUT_DIR}/tmp/pre_${stage_tag}_crash.txt"
    adb_sh "logcat -b crash -d 2>/dev/null || true" > "${stray_file}"
    if grep -qE "FATAL EXCEPTION:|\*\*\* \*\*\* \*\*\*" "${stray_file}" 2>/dev/null; then
        printf '\n=== PRE-%s ===\n' "${stage_tag}" >> "${CUM_CRASH_LOG}"
        cat "${stray_file}" >> "${CUM_CRASH_LOG}"
    fi
    adb_sh "logcat -b crash -c 2>/dev/null || true"
}

# Capture ONLY this stage's crashes, archive into CUM_CRASH_LOG, then clear crash ring buffer
capture_stage_crashes() {
    local stage_tag="$1"
    local crash_file="$2"
    adb_sh "logcat -b crash -d 2>/dev/null || true" > "${crash_file}"
    if [ -s "${crash_file}" ]; then
        printf '\n=== %s ===\n' "${stage_tag}" >> "${CUM_CRASH_LOG}"
        cat "${crash_file}" >> "${CUM_CRASH_LOG}"
    fi
    adb_sh "logcat -b crash -c 2>/dev/null || true"
    count_crash_file "${crash_file}"
}

get_anr_count_raw() {
    adb_sh "ls -1 /data/anr 2>/dev/null | wc -l" | tr -d ' \r'
}

count_anrs() {
    local base_cnt="$1"
    local cur_cnt
    cur_cnt="$(get_anr_count_raw)"
    python3 -c "print(max(0, int('${cur_cnt:-0}') - int('${base_cnt:-0}')))"
}

resolve_first_component() {
    for cand in "$@"; do
        local pkg="${cand%%/*}"
        if adb_sh "pm path '${pkg}' >/dev/null 2>&1 && echo OK" | grep -q "OK"; then
            echo "${cand}"
            return 0
        fi
    done
    echo ""
}

# Capture SurfaceFlinger --latency for active BLAST/Activity layers matching pkg or act_short
capture_sf_layers() {
    local pkg="$1"
    local act_short="$2"
    local out_file="$3"
    : > "${out_file}"
    local layers
    layers="$(adb_sh "dumpsys SurfaceFlinger --list 2>/dev/null || true" | tr -d '\r' | grep -E "(${pkg}|VRI\[${act_short}\])" | head -n 6 || true)"
    while IFS= read -r layer; do
        [ -z "${layer}" ] && continue
        local safe_layer="${layer//\'/}"
        printf '=== LAYER: %s ===\n' "${safe_layer}" >> "${out_file}"
        adb_sh "dumpsys SurfaceFlinger --latency '${safe_layer}' 2>/dev/null || true" | tr -d '\r' >> "${out_file}"
    done <<< "${layers}"
}

# Dismiss CarnotIME cleanly ONLY when mInputShown=true, polling until hidden
dismiss_ime_cleanly() {
    adb_sh '
        if dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; then
            input keyevent KEYCODE_BACK
            i=0
            while [ $i -lt 35 ]; do
                if ! dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; then
                    break
                fi
                sleep 0.025
                i=$((i+1))
            done
            if dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; then
                input keyevent 111
                i=0
                while [ $i -lt 15 ]; do
                    if ! dumpsys input_method 2>/dev/null | grep -q "mInputShown=true"; then
                        break
                    fi
                    sleep 0.025
                    i=$((i+1))
                done
            fi
        fi
    ' >/dev/null 2>&1 || true
}

# --- 0. Pre-Flight Setup & Baseline ---

log "Connecting to ${SERIAL} (mode=${MODE}, stages=${STAGES_CSV}, out=${OUT_DIR})..."
adb_cmd wait-for-device
if [ "$(adb_sh "id -u" | tr -d '\r')" != "0" ]; then
    adb_cmd root >/dev/null 2>&1 || true
    sleep 1
    adb_cmd wait-for-device
fi

# Push native helpers under exact <=14-char names for clean `pkill -x`
adb_cmd push "${BALLOON_BIN}" /data/local/tmp/carnot_balloon >/dev/null
adb_cmd push "${BURNER_BIN}" /data/local/tmp/dex2oat_stress >/dev/null
adb_sh "chmod 755 /data/local/tmp/carnot_balloon /data/local/tmp/dex2oat_stress"

# Capture device metadata & baseline
UNAME_STR="$(adb_sh "uname -a" | tr -d '\r')"
FP_STR="$(adb_sh "getprop ro.build.fingerprint" | tr -d '\r')"
CPU_COUNT="$(adb_sh "nproc" | tr -d '\r')"
SCREEN_RAW="$(adb_sh "wm size" | grep -oE '[0-9]+x[0-9]+' | tail -n1 | tr -d '\r')"
SCREEN_W="${SCREEN_RAW%x*}"
SCREEN_H="${SCREEN_RAW#*x}"
SCREEN_W="${SCREEN_W:-1080}"
SCREEN_H="${SCREEN_H:-2220}"
SCREEN_DPI="$(adb_sh "wm density 2>/dev/null | grep -oE '[0-9]+' | tail -n1" | tr -d '\r')"
SCREEN_DPI="${SCREEN_DPI:-440}"

adb_sh "cat /proc/meminfo" > "${OUT_DIR}/tmp/meminfo_base.txt"
MEM_BASE_JSON="$(python3 "${METRICS_PY}" parse-meminfo "${OUT_DIR}/tmp/meminfo_base.txt")"
MEM_TOTAL_MIB="$(python3 -c "import json; print(json.loads('${MEM_BASE_JSON}')['mem_total_mib'])")"
MEM_AVAIL_BASE_MIB="$(python3 -c "import json; print(json.loads('${MEM_BASE_JSON}')['mem_avail_mib'])")"

MEMD_STATUS_FILE="$(get_memd_status_file)"
MEMD_PID_INIT="$(get_pid carnot-memd)"
ORIG_STYLE="$(adb_sh "settings get system carnot_visual_style 2>/dev/null" | tr -d '\r')"
if [ -z "${ORIG_STYLE}" ] || [ "${ORIG_STYLE}" = "null" ]; then
    ORIG_STYLE="warm:color:waves"
fi
NIGHT_RAW="$(adb_sh "cmd uimode night 2>/dev/null" | tr -d '\r')"
if echo "${NIGHT_RAW}" | grep -qi "no"; then
    ORIG_NIGHT="no"
else
    ORIG_NIGHT="yes"
fi

# Keep screen awake & unlocked
adb_sh "input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard" >/dev/null 2>&1 || true
adb_sh "am start -n org.carnot.launcher/.CarnotLauncherActivity" >/dev/null 2>&1 || true
sleep 1

# Clear crash log & record ANR / dmesg baselines
adb_sh "logcat -b crash -c 2>/dev/null || true"
ANR_BASE_COUNT="$(get_anr_count_raw)"
DMESG_BASE_LINES="$(adb_sh "dmesg 2>/dev/null | wc -l" | tr -d ' \r')"
if [ -n "${MEMD_STATUS_FILE}" ]; then
    adb_sh "cat '${MEMD_STATUS_FILE}'" > "${OUT_DIR}/logs/memd_status_before.txt" || true
fi

# Auto-discover optional external / HWUI apps
BROWSER_COMP="$(resolve_first_component \
    "org.chromium.webview_shell/.WebViewBrowserActivity" \
    "com.android.browser/.BrowserActivity" \
    "org.mozilla.firefox/.App" \
    "com.android.chrome/com.google.android.apps.chrome.Main")"
AOSP_SETTINGS_COMP="$(resolve_first_component "com.android.settings/.Settings")"
MICROG_COMP="$(resolve_first_component \
    "com.google.android.gms/org.microg.gms.ui.SettingsActivity" \
    "org.microg.gms/.ui.SettingsActivity")"
CALENDAR_COMP="$(resolve_first_component \
    "com.android.calendar/.AllInOneActivity" \
    "com.google.android.calendar/com.android.calendar.AllInOneActivity")"
CAMERA_AVAIL="$(adb_sh "cmd package resolve-activity --brief -a android.media.action.STILL_IMAGE_CAMERA 2>/dev/null | tail -n1" | tr -d '\r')"
if ! echo "${CAMERA_AVAIL}" | grep -q "/"; then
    CAMERA_AVAIL=""
fi

META_JSON="$(python3 - "${SERIAL}" "${UNAME_STR}" "${FP_STR}" "${MEM_TOTAL_MIB}" "${MEM_AVAIL_BASE_MIB}" "${CPU_COUNT}" "${SCREEN_W}x${SCREEN_H}" "${SCREEN_DPI}" "${MEMD_PID_INIT}" "${ORIG_STYLE}" "${ORIG_NIGHT}" <<'PY'
import json, sys
print(json.dumps({
    "serial": sys.argv[1],
    "uname": sys.argv[2],
    "fingerprint": sys.argv[3],
    "mem_total_mib": float(sys.argv[4]),
    "mem_avail_base_mib": float(sys.argv[5]),
    "cpu_count": int(sys.argv[6] or 1),
    "screen_size": sys.argv[7],
    "screen_dpi": int(sys.argv[8] or 440),
    "memd_pid_init": sys.argv[9],
    "orig_style": sys.argv[10],
    "orig_night": sys.argv[11],
}))
PY
)"
json_set "meta" "${META_JSON}"
log "Baseline ready: MemTotal=${MEM_TOTAL_MIB} MiB, MemAvail=${MEM_AVAIL_BASE_MIB} MiB, CPUs=${CPU_COUNT}, Screen=${SCREEN_W}x${SCREEN_H}@${SCREEN_DPI}dpi, memd_pid=${MEMD_PID_INIT}"

# Ensure CarnotIME is selected and warm
adb_sh "ime enable org.carnot.ime/.CarnotImeService >/dev/null 2>&1 || true; ime set org.carnot.ime/.CarnotImeService >/dev/null 2>&1 || true"
adb_sh "uiautomator dump /data/local/tmp/carnot_stress_ui.xml >/dev/null 2>&1 || true; cat /data/local/tmp/carnot_stress_ui.xml 2>/dev/null || true" > "${OUT_DIR}/tmp/launcher_ui.xml"
read -r EDIT_X EDIT_Y <<< "$(python3 "${METRICS_PY}" find-edittext "${OUT_DIR}/tmp/launcher_ui.xml" "${SCREEN_W}" "${SCREEN_H}")"
adb_sh "input tap ${EDIT_X} ${EDIT_Y}" >/dev/null 2>&1 || true
sleep 1
dismiss_ime_cleanly
sleep 0.4

# ==============================================================================
# STAGE 1: Extreme RAM Cliff Survival (1.5 GB -> 1.12 GB -> 1.0 GB)
# ==============================================================================
if stage_enabled 1; then
    log "=== STAGE 1: Extreme RAM Cliff Survival (${S1_TIERS[*]}) ==="
    reset_stage_crashes "stage1"
    S1_ANR_BASE="$(get_anr_count_raw)"
    S1_TIERS_JSON="[]"
    CARNOT_UTILS=(
        "org.carnot.files/.CarnotFilesActivity"
        "org.carnot.clock/.CarnotClockActivity"
        "org.carnot.calc/.CarnotCalcActivity"
        "org.carnot.settings/.CarnotSettingsActivity"
        "org.carnot.gallery/.CarnotGalleryActivity"
        "org.carnot.messages/.CarnotMessagesActivity"
        "org.carnot.phone/.CarnotPhoneActivity"
    )
    for tier_spec in "${S1_TIERS[@]}"; do
        tier_label="${tier_spec%%:*}"
        tier_mib="${tier_spec##*:}"
        log "  [Stage 1] Entering tier ${tier_label} (target eff RAM ~${tier_mib} MiB)..."
        start_balloon_for_target_mib "${tier_mib}"
        sleep 2

        # Launch all 10 Carnot apps + external workload apps
        for comp in "org.carnot.launcher/.CarnotLauncherActivity" "org.carnot.sysui/.CarnotPanelActivity" "${CARNOT_UTILS[@]}"; do
            adb_sh "am start -W -n '${comp}'" >/dev/null 2>&1 || true
            sleep 0.8
        done
        for opt_comp in "${BROWSER_COMP}" "${MICROG_COMP}" "${CALENDAR_COMP}" "${CAMERA_AVAIL}"; do
            if [ -n "${opt_comp}" ]; then
                adb_sh "am start -W -n '${opt_comp}'" >/dev/null 2>&1 || true
                sleep 1.0
            fi
        done

        # Return Home, trigger CarnotIME check + ZSTD idle recompression
        adb_sh "am start -n org.carnot.launcher/.CarnotLauncherActivity" >/dev/null 2>&1 || true
        sleep 1
        if [ -n "${MEMD_PID_INIT}" ]; then
            adb_sh "kill -USR1 ${MEMD_PID_INIT} 2>/dev/null || true"
        fi
        sleep 2

        # Measure PSI full recovery time (seconds until full avg10 < 1.0, max 15s) via /proc/uptime
        PSI_REC="$(adb_sh '
            t0=$(awk "{printf \"%d\", \$1*1000}" /proc/uptime)
            i=0
            while [ $i -lt 30 ]; do
                val=$(awk "/^full / {for(j=1;j<=NF;j++) if(\$j~/^avg10=/) {sub(/^avg10=/,\"\",\$j); print \$j}}" /proc/pressure/memory 2>/dev/null)
                ok=$(awk -v v="${val:-0}" "BEGIN{print (v+0 < 1.0) ? 1 : 0}")
                if [ "$ok" = "1" ]; then break; fi
                sleep 0.5
                i=$((i+1))
            done
            t1=$(awk "{printf \"%d\", \$1*1000}" /proc/uptime)
            awk -v a="$t0" -v b="$t1" "BEGIN{printf \"%.2f\", (b-a)/1000.0}"
        ' | tr -d '\r')"

        # Check survival of core processes and 7 Carnot utility apps
        L_ALIVE=0; [ -n "$(get_pid org.carnot.launcher)" ] && L_ALIVE=1
        I_ALIVE=0; [ -n "$(get_pid org.carnot.ime)" ] && I_ALIVE=1
        M_PID_NOW="$(get_pid carnot-memd)"
        M_SAME=0; [ -n "${M_PID_NOW}" ] && [ "${M_PID_NOW}" = "${MEMD_PID_INIT}" ] && M_SAME=1

        WARM_CNT=0
        for comp in "${CARNOT_UTILS[@]}"; do
            pkg="${comp%%/*}"
            if [ -n "$(get_pid "${pkg}")" ]; then
                WARM_CNT=$((WARM_CNT + 1))
            fi
        done

        ZRAM_LINE="$(adb_sh "cat /sys/block/zram0/mm_stat 2>/dev/null || true" | tr -d '\r')"
        ZRAM_JSON="$(python3 "${METRICS_PY}" parse-zram "${ZRAM_LINE}")"
        ZRECOMP_AVAIL="$(read_memd_field zram_recomp_avail 0)"

        S1_TIERS_JSON="$(python3 - "${S1_TIERS_JSON}" "${tier_label}" "${L_ALIVE}" "${I_ALIVE}" "${M_SAME}" "${WARM_CNT}" "${#CARNOT_UTILS[@]}" "${ZRAM_JSON}" "${ZRECOMP_AVAIL}" "${PSI_REC:-0}" <<'PY'
import json, sys
arr = json.loads(sys.argv[1])
zr = json.loads(sys.argv[8])
arr.append({
    "label": sys.argv[2],
    "launcher_alive": sys.argv[3] == "1",
    "ime_alive": sys.argv[4] == "1",
    "memd_pid_unchanged": sys.argv[5] == "1",
    "carnot_warm_count": int(sys.argv[6]),
    "carnot_total_count": int(sys.argv[7]),
    "zram_orig_mib": zr["orig_mib"],
    "zram_mem_used_mib": zr["mem_used_mib"],
    "zram_raw_ratio": zr["raw_ratio"],
    "zram_eff_ratio": zr["eff_ratio"],
    "zram_recomp_avail": sys.argv[9] == "1",
    "psi_recovery_sec": float(sys.argv[10]),
})
print(json.dumps(arr))
PY
)"
        log "  [Stage 1] ${tier_label}: Launcher=${L_ALIVE} IME=${I_ALIVE} memd_same=${M_SAME} warm=${WARM_CNT}/${#CARNOT_UTILS[@]} zram=${ZRAM_JSON} psi_rec=${PSI_REC}s"
    done

    S1_CRASHES="$(capture_stage_crashes stage1 "${OUT_DIR}/logs/stage1_crash.txt")"
    S1_ANRS="$(count_anrs "${S1_ANR_BASE}")"
    S1_JSON="$(python3 - "${S1_TIERS_JSON}" "${S1_CRASHES}" "${S1_ANRS}" <<'PY'
import json, sys
print(json.dumps({"ran": True, "tiers": json.loads(sys.argv[1]), "fg_crashes": int(sys.argv[2]), "anrs": int(sys.argv[3])}))
PY
)"
    json_set "stage1" "${S1_JSON}"
fi

# ==============================================================================
# STAGE 2: 100-Cycle Rapid App-Switch & Hot-Resume Storm (under 1.5 GB eff. RAM)
# ==============================================================================
if stage_enabled 2; then
    log "=== STAGE 2: ${S2_CYCLES}-Cycle Rapid App-Switch Storm (1.5 GB eff. RAM) ==="
    reset_stage_crashes "stage2"
    start_balloon_for_target_mib 1536
    sleep 2

    S2_APPS=(
        "org.carnot.launcher/.CarnotLauncherActivity"
        "org.carnot.settings/.CarnotSettingsActivity"
        "org.carnot.gallery/.CarnotGalleryActivity"
        "org.carnot.messages/.CarnotMessagesActivity"
        "org.carnot.phone/.CarnotPhoneActivity"
        "org.carnot.calc/.CarnotCalcActivity"
        "org.carnot.clock/.CarnotClockActivity"
        "org.carnot.files/.CarnotFilesActivity"
    )
    S2_HWUI_COMP=""
    if [ -n "${BROWSER_COMP}" ]; then
        S2_APPS+=("${BROWSER_COMP}")
        S2_HWUI_COMP="${BROWSER_COMP}"
    elif [ -n "${AOSP_SETTINGS_COMP}" ]; then
        S2_APPS+=("${AOSP_SETTINGS_COMP}")
        S2_HWUI_COMP="${AOSP_SETTINGS_COMP}"
    else
        S2_APPS+=("org.carnot.sysui/.CarnotPanelActivity")
    fi

    # Warm all apps once (giving HWUI/WebView time to finish async EGL/shader init before Cycle 1)
    for comp in "${S2_APPS[@]}"; do
        adb_sh "am start -W -n '${comp}'" >/dev/null 2>&1 || true
        if [ "${comp}" = "${S2_HWUI_COMP}" ]; then
            sleep 2.5
            adb_sh "input swipe $((SCREEN_W / 2)) $((SCREEN_H * 70 / 100)) $((SCREEN_W / 2)) $((SCREEN_H * 40 / 100)) 180" >/dev/null 2>&1 || true
            sleep 0.5
        else
            sleep 0.5
        fi
    done

    # Reset gfxinfo for ALL Stage 2 target packages right before Cycle 1 so pre-Stage-2 cold init frames never pollute steady-state p99
    for comp in "${S2_APPS[@]}" "${AOSP_SETTINGS_COMP}"; do
        [ -z "${comp}" ] && continue
        pkg="${comp%%/*}"
        adb_sh "dumpsys gfxinfo '${pkg}' reset" >/dev/null 2>&1 || true
    done
    adb_sh "dumpsys SurfaceFlinger --latency-clear" >/dev/null 2>&1 || true

    S2_CSV="${OUT_DIR}/stage2_switches.csv"
    echo "cycle,pkg,launch_state,total_time_ms" > "${S2_CSV}"
    S2_GFX_DIR="${OUT_DIR}/tmp/s2_gfx"
    S2_SF_DIR="${OUT_DIR}/tmp/s2_sf"
    mkdir -p "${S2_GFX_DIR}" "${S2_SF_DIR}"

    NUM_APPS="${#S2_APPS[@]}"
    PREV_IDX=-1
    SWIPE_X=$((SCREEN_W / 2))
    SWIPE_Y1=$((SCREEN_H * 76 / 100))
    SWIPE_Y2=$((SCREEN_H * 36 / 100))

    for ((c = 1; c <= S2_CYCLES; c++)); do
        idx=$(((c * 7 + 3) % NUM_APPS))
        if [ "${idx}" -eq "${PREV_IDX}" ]; then
            idx=$(((idx + 1) % NUM_APPS))
        fi
        PREV_IDX="${idx}"
        comp="${S2_APPS[${idx}]}"
        pkg="${comp%%/*}"
        act_short="${comp##*.}"

        out="$(adb_sh "am start -W -n '${comp}'" 2>/dev/null | tr -d '\r' || true)"
        t_ms="$(echo "${out}" | awk -F': ' '/^TotalTime:/ {print $2; exit}')"
        l_state="$(echo "${out}" | awk -F': ' '/^LaunchState:/ {print $2; exit}')"
        t_ms="${t_ms:-0}"
        l_state="${l_state:-HOT}"
        echo "${c},${pkg},${l_state},${t_ms}" >> "${S2_CSV}"

        if [ $((c % 10)) -eq 0 ]; then
            adb_sh "dumpsys SurfaceFlinger --latency-clear" >/dev/null 2>&1 || true
            adb_sh "input swipe ${SWIPE_X} ${SWIPE_Y1} ${SWIPE_X} ${SWIPE_Y2} 200" >/dev/null 2>&1 || true
            sleep 0.22
            adb_sh "input swipe ${SWIPE_X} ${SWIPE_Y2} ${SWIPE_X} ${SWIPE_Y1} 200" >/dev/null 2>&1 || true
            sleep 0.15
            adb_sh "dumpsys gfxinfo '${pkg}' 2>/dev/null || true" > "${S2_GFX_DIR}/${pkg}_c${c}.txt"
            capture_sf_layers "${pkg}" "${act_short}" "${S2_SF_DIR}/${pkg}_c${c}.txt"
            log "  [Stage 2] Progress ${c}/${S2_CYCLES} (last=${pkg} ${l_state} ${t_ms}ms)"
        fi
        sleep 0.22
    done

    # Guarantee active steady-state scroll frame captures on HWUI apps + CarnotSettings under 1.5 GB pressure
    for ensure_comp in "${S2_HWUI_COMP}" "${AOSP_SETTINGS_COMP}" "org.carnot.settings/.CarnotSettingsActivity"; do
        [ -z "${ensure_comp}" ] && continue
        epkg="${ensure_comp%%/*}"
        [ -f "${S2_GFX_DIR}/${epkg}_scroll.txt" ] && continue
        eact="${ensure_comp##*.}"
        adb_sh "am start -W -n '${ensure_comp}'" >/dev/null 2>&1 || true
        sleep 0.8
        # Reset gfxinfo immediately before the scroll pass so non-scroll activity resume transitions never pollute scroll p99/jank
        adb_sh "dumpsys gfxinfo '${epkg}' reset" >/dev/null 2>&1 || true
        adb_sh "dumpsys SurfaceFlinger --latency-clear" >/dev/null 2>&1 || true
        for ((es = 1; es <= 4; es++)); do
            if [ $((es % 2)) -eq 1 ]; then
                adb_sh "input swipe ${SWIPE_X} ${SWIPE_Y1} ${SWIPE_X} ${SWIPE_Y2} 200" >/dev/null 2>&1 || true
            else
                adb_sh "input swipe ${SWIPE_X} ${SWIPE_Y2} ${SWIPE_X} ${SWIPE_Y1} 200" >/dev/null 2>&1 || true
            fi
            sleep 0.22
        done
        adb_sh "dumpsys gfxinfo '${epkg}' 2>/dev/null || true" > "${S2_GFX_DIR}/${epkg}_scroll.txt"
        capture_sf_layers "${epkg}" "${eact}" "${S2_SF_DIR}/${epkg}_scroll.txt"
    done

    # Final gfxinfo snapshot across all rotated apps
    for comp in "${S2_APPS[@]}"; do
        pkg="${comp%%/*}"
        adb_sh "dumpsys gfxinfo '${pkg}' 2>/dev/null || true" > "${S2_GFX_DIR}/${pkg}_final.txt"
    done
    S2_CRASHES="$(capture_stage_crashes stage2 "${OUT_DIR}/logs/stage2_crash.txt")"

    S2_JSON="$(python3 - "${S2_CSV}" "${S2_GFX_DIR}" "${S2_SF_DIR}" "${S2_CRASHES}" "${METRICS_PY}" <<'PY'
import csv, importlib.util, json, os, sys
spec = importlib.util.spec_from_file_location("sm", sys.argv[5])
sm = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sm)

lats = []
cold = 0
stalls = 0
carnot_total = 0
with open(sys.argv[1], encoding="utf-8") as f:
    for row in csv.DictReader(f):
        t = float(row["total_time_ms"] or 0)
        if t > 0:
            lats.append(t)
        if t > 1000:
            stalls += 1
        if row["pkg"].startswith("org.carnot."):
            carnot_total += 1
            if row["launch_state"].upper() == "COLD":
                cold += 1

# Evaluate steady-state scroll captures (*_scroll.txt) so non-scroll resume transitions never pollute scroll jank/p99
gfx_by_pkg = {}
for fn in sorted(os.listdir(sys.argv[2])):
    if not fn.endswith("_scroll.txt"):
        continue
    pkg = fn[:-len("_scroll.txt")]
    g = sm.parse_gfxinfo(open(os.path.join(sys.argv[2], fn), errors="replace").read())
    prev = gfx_by_pkg.get(pkg)
    if prev is None or g["total_frames"] > prev["total_frames"]:
        gfx_by_pkg[pkg] = g

# Keep SurfaceFlinger BLAST latency scroll captures (*_scroll.txt) for hardwareAccelerated=false apps
sf_by_pkg = {}
for fn in sorted(os.listdir(sys.argv[3])):
    if not fn.endswith("_scroll.txt"):
        continue
    pkg = fn[:-len("_scroll.txt")]
    sf = sm.parse_sf_latency_multi(open(os.path.join(sys.argv[3], fn), errors="replace").read())
    prev = sf_by_pkg.get(pkg)
    if prev is None or int(sf["total_frames"]) > int(prev["total_frames"]):
        sf_by_pkg[pkg] = sf

hwui_frames = 0
sf_frames = 0
tot_f = 0
jank_f = 0
max_p99 = 0.0
fallback_p99 = 0.0
all_pkgs = sorted(set(gfx_by_pkg.keys()) | set(sf_by_pkg.keys()))
for pkg in all_pkgs:
    g = gfx_by_pkg.get(pkg, {"total_frames": 0, "janky_frames": 0, "p99_ms": 0.0})
    if g["total_frames"] > 0:
        hwui_frames += g["total_frames"]
        tot_f += g["total_frames"]
        jank_f += g["janky_frames"]
        if g["p99_ms"] > fallback_p99:
            fallback_p99 = g["p99_ms"]
        if g["total_frames"] >= 5 and g["p99_ms"] > max_p99:
            max_p99 = g["p99_ms"]
    else:
        sf = sf_by_pkg.get(pkg, {"total_frames": 0, "janky_frames": 0, "p99_ms": 0.0})
        tf = int(sf["total_frames"])
        if tf > 0:
            sf_frames += tf
            tot_f += tf
            jank_f += int(sf["janky_frames"])
            if float(sf["p99_ms"]) > fallback_p99:
                fallback_p99 = float(sf["p99_ms"])
            if tf >= 5 and float(sf["p99_ms"]) > max_p99:
                max_p99 = float(sf["p99_ms"])
if max_p99 == 0.0 and fallback_p99 > 0.0:
    max_p99 = fallback_p99

if hwui_frames > 0 and sf_frames > 0:
    src = "gfxinfo+sf"
elif hwui_frames > 0:
    src = "gfxinfo"
elif sf_frames > 0:
    src = "surfaceflinger"
else:
    src = "none"

jank_pct = round(100.0 * jank_f / tot_f, 2) if tot_f > 0 else 0.0
cold_pct = round(100.0 * cold / max(1, carnot_total), 2)
print(json.dumps({
    "ran": True,
    "latencies_ms": lats,
    "cold_relaunch_pct": cold_pct,
    "hwui_frames": hwui_frames,
    "sf_frames": sf_frames,
    "total_frames": tot_f,
    "janky_frames": jank_f,
    "jank_pct": jank_pct,
    "frame_p99_ms": round(max_p99, 1),
    "frame_source": src,
    "freezer_stalls": stalls,
    "crashes": int(sys.argv[4]),
}))
PY
)"
    json_set "stage2" "${S2_JSON}"
    log "  [Stage 2] Complete."
fi

# ==============================================================================
# STAGE 3: Concurrent Memory Spike + 4-Thread CPU/I/O Storm + Live Scroll
# ==============================================================================
if stage_enabled 3; then
    log "=== STAGE 3: Concurrent ${S3_SPIKE_MB} MB Spike + 4-Thread dex2oat_stress + Live Scroll ==="
    reset_stage_crashes "stage3"
    start_balloon_for_target_mib 1536
    sleep 1

    # Launch realistic background compute + I/O + dirty anon storm
    adb_sh "nohup /data/local/tmp/dex2oat_stress --threads 4 --mem-mb ${S3_SPIKE_MB} --io-mb 16 --io-dir /data/local/tmp --duration-sec 140 --oom-adj 200 >/data/local/tmp/carnot_stress_burner.log 2>&1 &"
    sleep 3
    if [ -n "${MEMD_PID_INIT}" ]; then
        adb_sh "kill -USR1 ${MEMD_PID_INIT} 2>/dev/null || true"
    fi
    sleep 1

    S3_SCROLL_APPS=(
        "org.carnot.settings/.CarnotSettingsActivity"
        "org.carnot.files/.CarnotFilesActivity"
        "org.carnot.launcher/.CarnotLauncherActivity"
    )
    if [ -n "${AOSP_SETTINGS_COMP}" ]; then
        S3_SCROLL_APPS+=("${AOSP_SETTINGS_COMP}")
    elif [ -n "${BROWSER_COMP}" ]; then
        S3_SCROLL_APPS+=("${BROWSER_COMP}")
    fi

    S3_GFX_DIR="${OUT_DIR}/tmp/s3_gfx"
    S3_SF_DIR="${OUT_DIR}/tmp/s3_sf"
    mkdir -p "${S3_GFX_DIR}" "${S3_SF_DIR}"

    SWIPE_X=$((SCREEN_W / 2))
    SWIPE_Y1=$((SCREEN_H * 78 / 100))
    SWIPE_Y2=$((SCREEN_H * 36 / 100))

    FG_BEST_NICE=0
    FG_BOOSTED_MAX=0
    BG_THROTTLED_FLAG=0

    for comp in "${S3_SCROLL_APPS[@]}"; do
        pkg="${comp%%/*}"
        act_short="${comp##*.}"
        adb_sh "am start -W -n '${comp}'" >/dev/null 2>&1 || true
        sleep 1
        if [ -n "${MEMD_PID_INIT}" ]; then
            adb_sh "kill -USR1 ${MEMD_PID_INIT} 2>/dev/null || true"
        fi
        sleep 1
        adb_sh "dumpsys gfxinfo '${pkg}' reset" >/dev/null 2>&1 || true
        adb_sh "dumpsys SurfaceFlinger --latency-clear" >/dev/null 2>&1 || true
        capture_sf_layers "${pkg}" "${act_short}" "${S3_SF_DIR}/${pkg}.before"
        sf_min_ns="$(python3 "${METRICS_PY}" parse-sf-latency "${S3_SF_DIR}/${pkg}.before" | python3 -c "import json,sys; print(json.load(sys.stdin).get('max_actual_ns', 0))")"
        echo "${sf_min_ns:-0}" > "${S3_SF_DIR}/${pkg}.min_ns"

        for ((s = 1; s <= S3_SCROLLS_PER_APP; s++)); do
            if [ $((s % 2)) -eq 1 ]; then
                adb_sh "input swipe ${SWIPE_X} ${SWIPE_Y1} ${SWIPE_X} ${SWIPE_Y2} 200" >/dev/null 2>&1 || true
            else
                adb_sh "input swipe ${SWIPE_X} ${SWIPE_Y2} ${SWIPE_X} ${SWIPE_Y1} 200" >/dev/null 2>&1 || true
            fi
            sleep 0.22
        done

        # Sample scheduler state live mid-storm via /proc/<pid>/stat (100% Toybox-safe)
        fg_pid="$(get_pid "${pkg}")"
        if [ -n "${fg_pid}" ]; then
            adb_sh "cat /proc/${fg_pid}/stat 2>/dev/null || true" > "${OUT_DIR}/tmp/s3_fgstat.txt"
            ni="$(python3 "${METRICS_PY}" parse-nice "${OUT_DIR}/tmp/s3_fgstat.txt")"
            if [ -n "${ni}" ] && [ "${ni}" -lt "${FG_BEST_NICE}" ] 2>/dev/null; then
                FG_BEST_NICE="${ni}"
            fi
        fi
        fb="$(read_memd_field fg_boosted_threads 0)"
        if [ "${fb:-0}" -gt "${FG_BOOSTED_MAX}" ] 2>/dev/null; then
            FG_BOOSTED_MAX="${fb}"
        fi

        bg_pid="$(get_pid dex2oat_stress)"
        if [ -n "${bg_pid}" ]; then
            adb_sh "cat /proc/${bg_pid}/stat 2>/dev/null || true" > "${OUT_DIR}/tmp/s3_bgstat.txt"
            bg_ni="$(python3 "${METRICS_PY}" parse-nice "${OUT_DIR}/tmp/s3_bgstat.txt")"
            bg_thr="$(read_memd_field bg_throttled_procs 0)"
            if { [ -n "${bg_ni}" ] && [ "${bg_ni}" -ge 10 ] 2>/dev/null; } || [ "${bg_thr:-0}" -ge 1 ] 2>/dev/null; then
                BG_THROTTLED_FLAG=1
            fi
        fi

        adb_sh "dumpsys gfxinfo '${pkg}' 2>/dev/null || true" > "${S3_GFX_DIR}/${pkg}.txt"
        capture_sf_layers "${pkg}" "${act_short}" "${S3_SF_DIR}/${pkg}.txt"
    done

    stop_burner

    # Verify core survival post-storm
    S3_OOM_KILLS=0
    for core_p in org.carnot.launcher org.carnot.ime carnot-memd; do
        if [ -z "$(get_pid "${core_p}")" ]; then
            S3_OOM_KILLS=$((S3_OOM_KILLS + 1))
        fi
    done
    S3_CRASHES="$(capture_stage_crashes stage3 "${OUT_DIR}/logs/stage3_crash.txt")"

    S3_JSON="$(python3 - "${S3_GFX_DIR}" "${S3_SF_DIR}" "${FG_BOOSTED_MAX}" "${FG_BEST_NICE}" "${BG_THROTTLED_FLAG}" "${S3_OOM_KILLS}" "${S3_CRASHES}" "${METRICS_PY}" <<'PY'
import importlib.util, json, os, sys
spec = importlib.util.spec_from_file_location("sm", sys.argv[8])
sm = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sm)

hwui_frames = 0
sf_frames = 0
tot_f = 0
jank_f = 0
max_p99 = 0.0
fallback_p99 = 0.0

for fn in sorted(os.listdir(sys.argv[1])):
    if not fn.endswith(".txt"):
        continue
    pkg = fn[:-4]
    g = sm.parse_gfxinfo(open(os.path.join(sys.argv[1], fn), errors="replace").read())
    if g["total_frames"] > 0:
        hwui_frames += g["total_frames"]
        tot_f += g["total_frames"]
        jank_f += g["janky_frames"]
        if g["p99_ms"] > fallback_p99:
            fallback_p99 = g["p99_ms"]
        if g["total_frames"] >= 5 and g["p99_ms"] > max_p99:
            max_p99 = g["p99_ms"]
    else:
        sf_path = os.path.join(sys.argv[2], f"{pkg}.txt")
        min_path = os.path.join(sys.argv[2], f"{pkg}.min_ns")
        min_ns = 0
        if os.path.exists(min_path):
            try:
                min_ns = int(open(min_path).read().strip() or 0)
            except ValueError:
                min_ns = 0
        if os.path.exists(sf_path):
            sf = sm.parse_sf_latency_multi(open(sf_path, errors="replace").read(), min_actual_ns=min_ns)
            tf = int(sf["total_frames"])
            if tf > 0:
                sf_frames += tf
                tot_f += tf
                jank_f += int(sf["janky_frames"])
                if float(sf["p99_ms"]) > fallback_p99:
                    fallback_p99 = float(sf["p99_ms"])
                if tf >= 5 and float(sf["p99_ms"]) > max_p99:
                    max_p99 = float(sf["p99_ms"])
if max_p99 == 0.0 and fallback_p99 > 0.0:
    max_p99 = fallback_p99

if hwui_frames > 0 and sf_frames > 0:
    src = "gfxinfo+sf"
elif hwui_frames > 0:
    src = "gfxinfo"
elif sf_frames > 0:
    src = "surfaceflinger"
else:
    src = "none"

jank_pct = round(100.0 * jank_f / tot_f, 2) if tot_f > 0 else 0.0
print(json.dumps({
    "ran": True,
    "scroll_hwui_frames": hwui_frames,
    "scroll_sf_frames": sf_frames,
    "scroll_total_frames": tot_f,
    "scroll_jank_pct": jank_pct,
    "scroll_p99_ms": round(max_p99, 1),
    "frame_source": src,
    "fg_boosted_threads": int(sys.argv[3]),
    "fg_nice": int(sys.argv[4]),
    "bg_throttled": sys.argv[5] == "1",
    "core_oom_kills": int(sys.argv[6]),
    "crashes": int(sys.argv[7]),
}))
PY
)"
    json_set "stage3" "${S3_JSON}"
    log "  [Stage 3] Complete: fg_boosted=${FG_BOOSTED_MAX}, fg_nice=${FG_BEST_NICE}, bg_throttled=${BG_THROTTLED_FLAG}, oom_kills=${S3_OOM_KILLS}, crashes=${S3_CRASHES}"
fi

# ==============================================================================
# STAGE 4: Keyboard & Input Torture Under Pressure (1.5 GB eff. RAM)
# ==============================================================================
if stage_enabled 4; then
    log "=== STAGE 4: CarnotIME Torture (${S4_CYCLES} cycles, ${S4_EMOJI_CYCLES} emoji/swipe passes) ==="
    reset_stage_crashes "stage4"
    start_balloon_for_target_mib 1536
    sleep 1

    adb_sh "am start -W -n org.carnot.launcher/.CarnotLauncherActivity" >/dev/null 2>&1 || true
    sleep 1
    dismiss_ime_cleanly
    adb_sh "uiautomator dump /data/local/tmp/carnot_stress_ui.xml >/dev/null 2>&1 || true; cat /data/local/tmp/carnot_stress_ui.xml 2>/dev/null || true" > "${OUT_DIR}/tmp/s4_ui.xml"
    read -r EDIT_X EDIT_Y <<< "$(python3 "${METRICS_PY}" find-edittext "${OUT_DIR}/tmp/s4_ui.xml" "${SCREEN_W}" "${SCREEN_H}")"

    # Trigger once so CarnotIME PID is established and clear any pre-existing search text
    adb_sh "input tap ${EDIT_X} ${EDIT_Y}" >/dev/null 2>&1 || true
    sleep 0.6
    adb_sh "input keyevent 123 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67" >/dev/null 2>&1 || true
    IME_PID_START="$(get_pid org.carnot.ime)"
    adb_sh "dumpsys window windows 2>/dev/null || true" > "${OUT_DIR}/tmp/s4_win.txt"
    IME_COORDS_JSON="$(python3 "${METRICS_PY}" calc-ime-coords "${OUT_DIR}/tmp/s4_win.txt" "${SCREEN_W}" "${SCREEN_H}" "${SCREEN_DPI}")"
    read -r EMOJI_X ABC_X BOT_Y CELL_X1 CELL_X2 CELL_Y1 CELL_Y2 SP_X1 SP_X2 NAV_TOP <<< "$(python3 -c "
import json
c = json.loads('''${IME_COORDS_JSON}''')
print(c['emoji_x'], c['abc_x'], c['bot_y'], c['cell_x1'], c['cell_x2'], c['cell_y1'], c['cell_y2'], c['sp_x1'], c['sp_x2'], c['nav_top'])
")"
    log "  [Stage 4] EditText=(${EDIT_X},${EDIT_Y}) IME_BOT_Y=${BOT_Y} (< nav_top=${NAV_TOP}) EMOJI=(${EMOJI_X},${BOT_Y}) ABC=(${ABC_X},${BOT_Y})"

    S4_POPUPS="[]"
    DROPPED_TAPS=0
    for ((k = 1; k <= S4_CYCLES; k++)); do
        # Keep focus strictly inside CarnotLauncher's EditText on every cycle
        if ! adb_sh "dumpsys activity activities 2>/dev/null | grep -E 'mResumedActivity|topResumedActivity' | head -n 4" | grep -q "org.carnot.launcher"; then
            adb_sh "am start -W -n org.carnot.launcher/.CarnotLauncherActivity" >/dev/null 2>&1 || true
            sleep 0.6
            adb_sh "uiautomator dump /data/local/tmp/carnot_stress_ui.xml >/dev/null 2>&1 || true; cat /data/local/tmp/carnot_stress_ui.xml 2>/dev/null || true" > "${OUT_DIR}/tmp/s4_ui.xml"
            read -r EDIT_X EDIT_Y <<< "$(python3 "${METRICS_PY}" find-edittext "${OUT_DIR}/tmp/s4_ui.xml" "${SCREEN_W}" "${SCREEN_H}")"
        fi

        # Dismiss IME cleanly ONLY if shown, and wait until mInputShown=false before timing
        dismiss_ime_cleanly
        sleep 0.15

        # Measure true on-device IME show latency via /proc/uptime (Toybox-safe, zero ADB jitter)
        pop_ms="$(adb_sh "
            t0=\$(awk '{printf \"%d\", \$1*1000}' /proc/uptime)
            input tap ${EDIT_X} ${EDIT_Y}
            i=0
            while [ \$i -lt 60 ]; do
                if dumpsys input_method 2>/dev/null | grep -q 'mInputShown=true'; then
                    break
                fi
                sleep 0.015
                i=\$((i+1))
            done
            t1=\$(awk '{printf \"%d\", \$1*1000}' /proc/uptime)
            echo \$((t1 - t0))
        " | tr -d '\r')"
        pop_ms="${pop_ms:-200}"
        S4_POPUPS="$(python3 -c "import json; a=json.loads('${S4_POPUPS}'); a.append(float('${pop_ms}')); print(json.dumps(a))")"

        # Type deterministic burst and verify character fidelity inside CarnotLauncher
        adb_sh "input text carnot10x" >/dev/null 2>&1 || true
        if [ "${k}" -le 3 ] || [ "${k}" -eq "${S4_CYCLES}" ]; then
            adb_sh "uiautomator dump /data/local/tmp/carnot_stress_ui.xml >/dev/null 2>&1 || true; cat /data/local/tmp/carnot_stress_ui.xml 2>/dev/null || true" > "${OUT_DIR}/tmp/s4_check.xml"
            if ! grep -q "org.carnot.launcher" "${OUT_DIR}/tmp/s4_check.xml" || ! grep -q "carnot10x" "${OUT_DIR}/tmp/s4_check.xml"; then
                DROPPED_TAPS=$((DROPPED_TAPS + 1))
            fi
        fi

        # Exercise 40-emoji page toggle + spacebar cursor swipe strictly inside CarnotIME key area
        if [ "${k}" -le "${S4_EMOJI_CYCLES}" ]; then
            if adb_sh "dumpsys input_method 2>/dev/null | grep -q 'mInputShown=true' && echo OK" | grep -q "OK"; then
                adb_sh "input tap ${EMOJI_X} ${BOT_Y}" >/dev/null 2>&1 || true
                sleep 0.12
                adb_sh "input tap ${CELL_X1} ${CELL_Y1}; input tap ${CELL_X2} ${CELL_Y2}; input tap ${ABC_X} ${BOT_Y}" >/dev/null 2>&1 || true
                sleep 0.12
                adb_sh "input swipe ${SP_X1} ${BOT_Y} ${SP_X2} ${BOT_Y} 180; input swipe ${SP_X2} ${BOT_Y} ${SP_X1} ${BOT_Y} 180" >/dev/null 2>&1 || true
            fi
        fi

        # Clear EditText cleanly via KEYCODE_MOVE_END + KEYCODE_DEL burst
        adb_sh "input keyevent 123 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67 67" >/dev/null 2>&1 || true
    done

    IME_ACTIVE_JSON="$(sample_smaps_json "${IME_PID_START}")"
    dismiss_ime_cleanly
    sleep 1
    # Dispatch Android window-hide trim lifecycle (HIDDEN -> TRIM_MEMORY_UI_HIDDEN) + 2s settle
    adb_sh "am send-trim-memory org.carnot.ime HIDDEN 2>/dev/null || am send-trim-memory org.carnot.ime UI_HIDDEN 2>/dev/null || true"
    sleep 2
    IME_PID_END="$(get_pid org.carnot.ime)"
    IME_HIDDEN_JSON="$(sample_smaps_json "${IME_PID_END}")"
    IME_PID_OK=0
    if [ -n "${IME_PID_START}" ] && [ "${IME_PID_START}" = "${IME_PID_END}" ]; then
        IME_PID_OK=1
    fi
    S4_CRASHES="$(capture_stage_crashes stage4 "${OUT_DIR}/logs/stage4_crash.txt")"

    S4_JSON="$(python3 - "${S4_POPUPS}" "${IME_PID_OK}" "${DROPPED_TAPS}" "${IME_ACTIVE_JSON}" "${IME_HIDDEN_JSON}" "${S4_CRASHES}" <<'PY'
import json, sys
act = json.loads(sys.argv[4])
hid = json.loads(sys.argv[5])
print(json.dumps({
    "ran": True,
    "popup_ms": json.loads(sys.argv[1]),
    "ime_pid_unchanged": sys.argv[2] == "1",
    "dropped_taps": int(sys.argv[3]),
    "ime_active_phys_mib": act["phys_mib"],
    "ime_hidden_phys_mib": hid["phys_mib"],
    "ime_hidden_priv_dirty_mib": hid["priv_dirty_mib"],
    "crashes": int(sys.argv[6]),
}))
PY
)"
    json_set "stage4" "${S4_JSON}"
    log "  [Stage 4] Complete: ime_pid_ok=${IME_PID_OK}, dropped=${DROPPED_TAPS}, crashes=${S4_CRASHES}"
fi

# ==============================================================================
# STAGE 5: 40-Combination Theme x 64K Procedural Art Thrash & Memory Leak Gate
# ==============================================================================
if stage_enabled 5; then
    log "=== STAGE 5: ${S5_MAX_COMBOS}-Combo Theme x 64K Art Thrash & Memory Leak Gate ==="
    reset_stage_crashes "stage5"
    S5_REC_BASE="$(adb_sh "logcat -b main -d 2>/dev/null | grep -ic 'recycled bitmap' || true" | tr -d ' \r')"
    S5_REC_BASE="${S5_REC_BASE:-0}"

    adb_sh "am start -W -n org.carnot.launcher/.CarnotLauncherActivity" >/dev/null 2>&1 || true
    sleep 3
    LPID="$(get_pid org.carnot.launcher)"
    if [ -n "${LPID}" ]; then
        adb_sh "kill -10 ${LPID} 2>/dev/null || true"
    fi
    sleep 2

    L_SMAPS_BEFORE="$(sample_smaps_json "${LPID}")"
    adb_sh "dumpsys meminfo org.carnot.launcher 2>/dev/null || true" > "${OUT_DIR}/tmp/s5_mem_before.txt"
    L_MEM_BEFORE="$(python3 "${METRICS_PY}" parse-meminfo-detail "${OUT_DIR}/tmp/s5_mem_before.txt")"

    S5_CSV="${OUT_DIR}/stage5_themes.csv"
    echo "step,night,style,launcher_dirty_swap_mib,launcher_total_pss_mib" > "${S5_CSV}"
    STEP=0
    for night in yes no; do
        for tone in warm cool; do
            for chroma in color mono; do
                for art in waves contour horizon dots clean; do
                    if [ "${STEP}" -ge "${S5_MAX_COMBOS}" ]; then
                        break 4
                    fi
                    STEP=$((STEP + 1))
                    style="${tone}:${chroma}:${art}"
                    adb_sh "settings put system carnot_visual_style '${style}'; cmd uimode night '${night}' >/dev/null 2>&1; am broadcast -a org.carnot.ACTION_THEME_CHANGED >/dev/null 2>&1"
                    sleep 0.25

                    # Exercise onStop() bitmap recycle + onResume() rebuild every 8 combos
                    if [ $((STEP % 8)) -eq 0 ]; then
                        adb_sh "am start -W -n org.carnot.settings/.CarnotSettingsActivity >/dev/null 2>&1; sleep 0.4; am start -W -n org.carnot.launcher/.CarnotLauncherActivity >/dev/null 2>&1"
                        sleep 0.3
                        cur_sm="$(sample_smaps_json "$(get_pid org.carnot.launcher)")"
                        cur_vals="$(python3 -c "import json; d=json.loads('${cur_sm}'); print(f\"{d['dirty_plus_swap_mib']},{d['total_pss_mib']}\")")"
                        echo "${STEP},${night},${style},${cur_vals}" >> "${S5_CSV}"
                    fi
                done
            done
        done
    done

    for ((f = 1; f <= S5_EXTRA_FLIPS; f++)); do
        nf="$( [ $((f % 2)) -eq 1 ] && echo no || echo yes )"
        adb_sh "cmd uimode night '${nf}' >/dev/null 2>&1; am broadcast -a org.carnot.ACTION_THEME_CHANGED >/dev/null 2>&1"
        sleep 0.3
    done

    # Restore original style & settle for Scudo 250ms release + GC
    adb_sh "settings put system carnot_visual_style '${ORIG_STYLE}'; cmd uimode night '${ORIG_NIGHT}' >/dev/null 2>&1; am broadcast -a org.carnot.ACTION_THEME_CHANGED >/dev/null 2>&1"
    sleep 6
    LPID_AFTER="$(get_pid org.carnot.launcher)"
    if [ -n "${LPID_AFTER}" ]; then
        adb_sh "kill -10 ${LPID_AFTER} 2>/dev/null || true"
    fi
    sleep 2

    L_SMAPS_AFTER="$(sample_smaps_json "${LPID_AFTER}")"
    adb_sh "dumpsys meminfo org.carnot.launcher 2>/dev/null || true" > "${OUT_DIR}/tmp/s5_mem_after.txt"
    L_MEM_AFTER="$(python3 "${METRICS_PY}" parse-meminfo-detail "${OUT_DIR}/tmp/s5_mem_after.txt")"
    adb_sh "dumpsys gfxinfo org.carnot.launcher 2>/dev/null || true" > "${OUT_DIR}/tmp/s5_gfx_after.txt"
    L_GFX_AFTER="$(python3 "${METRICS_PY}" parse-gfxinfo "${OUT_DIR}/tmp/s5_gfx_after.txt")"

    # Settle 5s after GC/dumpsys before 10-second 0-FPS idle CPU sample
    sleep 5
    adb_sh "cat /proc/stat" > "${OUT_DIR}/tmp/s5_stat1.txt"
    adb_sh "cat /proc/${LPID_AFTER}/stat 2>/dev/null || true" > "${OUT_DIR}/tmp/s5_pstat1.txt"
    sleep 10
    adb_sh "cat /proc/stat" > "${OUT_DIR}/tmp/s5_stat2.txt"
    adb_sh "cat /proc/${LPID_AFTER}/stat 2>/dev/null || true" > "${OUT_DIR}/tmp/s5_pstat2.txt"
    L_CPU_JSON="$(python3 "${METRICS_PY}" parse-proc-cpu "${OUT_DIR}/tmp/s5_stat1.txt" "${OUT_DIR}/tmp/s5_stat2.txt" "${OUT_DIR}/tmp/s5_pstat1.txt" "${OUT_DIR}/tmp/s5_pstat2.txt" 10.0)"

    S5_CRASHES="$(capture_stage_crashes stage5 "${OUT_DIR}/logs/stage5_crash.txt")"
    S5_REC_AFTER="$(adb_sh "logcat -b main -d 2>/dev/null | grep -ic 'recycled bitmap' || true" | tr -d ' \r')"
    REC_ERR="$(python3 -c "print(max(0, int('${S5_REC_AFTER:-0}') - int('${S5_REC_BASE:-0}')))")"

    S5_JSON="$(python3 - "${STEP}" "${L_SMAPS_BEFORE}" "${L_SMAPS_AFTER}" "${L_MEM_BEFORE}" "${L_MEM_AFTER}" "${L_GFX_AFTER}" "${L_CPU_JSON}" "${S5_CRASHES}" "${REC_ERR:-0}" <<'PY'
import json, sys
sb = json.loads(sys.argv[2])
sa = json.loads(sys.argv[3])
mb = json.loads(sys.argv[4])
ma = json.loads(sys.argv[5])
gx = json.loads(sys.argv[6])
cpu = json.loads(sys.argv[7])

dirty_b = sb["dirty_plus_swap_mib"] if sb.get("dirty_plus_swap_mib", 0) > 0 else mb["total_dirty_plus_swap_mib"]
dirty_a = sa["dirty_plus_swap_mib"] if sa.get("dirty_plus_swap_mib", 0) > 0 else ma["total_dirty_plus_swap_mib"]

print(json.dumps({
    "ran": True,
    "combos_tested": int(sys.argv[1]),
    "launcher_dirty_swap_before_mib": dirty_b,
    "launcher_dirty_swap_after_mib": dirty_a,
    "launcher_total_pss_before_mib": sb["total_pss_mib"],
    "launcher_total_pss_after_mib": sa["total_pss_mib"],
    "launcher_native_before_mib": mb["native_dirty_plus_swap_mib"],
    "launcher_native_after_mib": ma["native_dirty_plus_swap_mib"],
    "launcher_dalvik_alloc_before_mib": mb["dalvik_heap_alloc_mib"],
    "launcher_dalvik_alloc_after_mib": ma["dalvik_heap_alloc_mib"],
    "local_binders_before": mb["local_binders"],
    "local_binders_after": ma["local_binders"],
    "views_after": gx["views"],
    "view_roots_after": gx["view_roots"],
    "launcher_idle_cpu_pct": cpu["proc_cpu_pct"],
    "crashes": int(sys.argv[8]),
    "recycled_bitmap_errors": int(sys.argv[9]),
}))
PY
)"
    json_set "stage5" "${S5_JSON}"
    log "  [Stage 5] Complete (${STEP} combos tested, crashes=${S5_CRASHES})."
fi

# ==============================================================================
# STAGE 6: Post-Torture Endurance & Clean Recovery
# ==============================================================================
if stage_enabled 6; then
    log "=== STAGE 6: Post-Torture Recovery (releasing balloon + ${S6_SETTLE_SEC}s settle) ==="
    reset_stage_crashes "stage6"
    S6_ANR_BASE="$(get_anr_count_raw)"
    stop_burner
    stop_balloon
    adb_sh "rm -f /data/local/tmp/carnot_stress_io_*.bin" || true
    adb_sh "am start -W -n org.carnot.launcher/.CarnotLauncherActivity" >/dev/null 2>&1 || true
    sleep "${S6_SETTLE_SEC}"

    MEMD_PID_END="$(get_pid carnot-memd)"
    MEMD_PID_OK=0
    if [ -n "${MEMD_PID_INIT}" ] && [ "${MEMD_PID_INIT}" = "${MEMD_PID_END}" ]; then
        MEMD_PID_OK=1
    fi
    MEMD_IDLE_POLL="$(read_memd_field idle_poll_ms 0)"
    if [ -n "${MEMD_STATUS_FILE}" ]; then
        adb_sh "cat '${MEMD_STATUS_FILE}'" > "${OUT_DIR}/logs/memd_status_after.txt" || true
    fi

    # 10-second steady idle window
    adb_sh "cat /proc/stat" > "${OUT_DIR}/tmp/s6_stat1.txt"
    adb_sh "cat /proc/${MEMD_PID_END}/stat 2>/dev/null || true" > "${OUT_DIR}/tmp/s6_mstat1.txt"
    sleep 10
    adb_sh "cat /proc/stat" > "${OUT_DIR}/tmp/s6_stat2.txt"
    adb_sh "cat /proc/${MEMD_PID_END}/stat 2>/dev/null || true" > "${OUT_DIR}/tmp/s6_mstat2.txt"
    S6_CPU_JSON="$(python3 "${METRICS_PY}" parse-proc-cpu "${OUT_DIR}/tmp/s6_stat1.txt" "${OUT_DIR}/tmp/s6_stat2.txt" "${OUT_DIR}/tmp/s6_mstat1.txt" "${OUT_DIR}/tmp/s6_mstat2.txt" 10.0)"

    adb_sh "cat /proc/meminfo" > "${OUT_DIR}/tmp/meminfo_after.txt"
    MEM_AFTER_JSON="$(python3 "${METRICS_PY}" parse-meminfo "${OUT_DIR}/tmp/meminfo_after.txt")"

    ZOMBIE_CNT="$(adb_sh "grep -l '^State:[[:space:]]*Z' /proc/[0-9]*/status 2>/dev/null | wc -l" | tr -d ' \r')"
    S6_CRASHES="$(capture_stage_crashes stage6 "${OUT_DIR}/logs/stage6_crash.txt")"
    CUM_CRASHES="$(count_crash_file "${CUM_CRASH_LOG}")"
    S6_ANRS="$(count_anrs "${S6_ANR_BASE}")"
    TOTAL_ANRS="$(count_anrs "${ANR_BASE_COUNT}")"

    adb_sh "dmesg 2>/dev/null | tail -n +$((DMESG_BASE_LINES + 1))" > "${OUT_DIR}/logs/dmesg_delta.txt" || true
    OOPS_CNT="$(grep -cE "Oops|BUG:|Kernel panic|hung_task|Call Trace|Out of memory: Killed process .*carnot" "${OUT_DIR}/logs/dmesg_delta.txt" || true)"

    S6_JSON="$(python3 - "${S6_CPU_JSON}" "${MEMD_PID_OK}" "${MEMD_IDLE_POLL}" "${MEM_AVAIL_BASE_MIB}" "${MEM_AFTER_JSON}" "${ZOMBIE_CNT:-0}" "${S6_CRASHES}" "${CUM_CRASHES}" "${S6_ANRS}" "${TOTAL_ANRS}" "${OOPS_CNT:-0}" <<'PY'
import json, sys
cpu = json.loads(sys.argv[1])
ma = json.loads(sys.argv[5])
print(json.dumps({
    "ran": True,
    "memd_idle_cpu_pct": cpu["proc_cpu_pct"],
    "sys_idle_busy_pct": cpu["sys_busy_pct"],
    "memd_pid_unchanged": sys.argv[2] == "1",
    "memd_idle_poll_ms": int(sys.argv[3] or 0),
    "mem_avail_before_mib": float(sys.argv[4]),
    "mem_avail_after_mib": ma["mem_avail_mib"],
    "zombie_count": int(sys.argv[6]),
    "stage6_crashes": int(sys.argv[7]),
    "cumulative_crashes": int(sys.argv[8]),
    "stage6_anrs": int(sys.argv[9]),
    "total_anrs": int(sys.argv[10]),
    "kernel_oops_count": int(sys.argv[11]),
}))
PY
)"
    json_set "stage6" "${S6_JSON}"
    log "  [Stage 6] Complete."
fi

# ==============================================================================
# Evaluate All Gates & Emit stress_summary.json + stress_scorecard.md
# ==============================================================================
STRICT_ARG=()
if [ "${STRICT}" = "1" ]; then
    STRICT_ARG=(--strict)
fi

log "Evaluating all hard release gates..."
set +e
python3 "${METRICS_PY}" evaluate \
    --input-json "${RAW_JSON}" \
    --mode "${MODE}" \
    --out-json "${OUT_DIR}/stress_summary.json" \
    --out-md "${OUT_DIR}/stress_scorecard.md" \
    "${STRICT_ARG[@]}"
EVAL_RC=$?
set -e

log "Artifacts written to: ${OUT_DIR}/stress_summary.json and ${OUT_DIR}/stress_scorecard.md"
exit "${EVAL_RC}"
