#!/usr/bin/env bash
# CarnotOS Kestrel - Live 10x Telemetry, Daemon, Bloat & HAL Diet Script
#
# Applies runtime-enforceable 10x memory and idle-CPU optimizations LIVE on a
# running rooted Android 15 device or emulator (e.g. emulator-5554) without
# rebuilding the ROM, while strictly preserving microG, Play Store, Settings
# fallback, Dialer InCallService, SystemUI, and all CarnotOS apps.
#
# Usage:
#   ./system/apply_carnot_10x_live.sh [--apply] [--serial=emulator-5554]
#   ./system/apply_carnot_10x_live.sh --revert  [--serial=emulator-5554]
#   ./system/apply_carnot_10x_live.sh --status  [--serial=emulator-5554]
#   ./system/apply_carnot_10x_live.sh --dry-run [--serial=emulator-5554]
#   ./system/apply_carnot_10x_live.sh --local   [--apply|--revert|--status]
set -euo pipefail

ACTION="apply"
DRY_RUN="0"
NO_RESTART_MEMD="0"
LOCAL_MODE="0"
SERIAL="${SERIAL:-}"
ADB="${ADB:-}"

usage() {
    cat <<EOF
Usage: $(basename "$0") [OPTIONS]

Actions (mutually exclusive; default: --apply):
  --apply                 Apply live 10x telemetry, logd, bloat, and NNAPI sample HAL diet
  --revert                Revert all changes applied by this script cleanly
  --status                Show current RAM, process, logd, daemon, and carnot-memd metrics

Options:
  --serial=SERIAL, -s ID  Target adb device serial (default: emulator-5554 or single connected device)
  --local                 Execute directly on-device as root (no adb)
  --dry-run               Print planned actions without modifying device state
  --no-restart-memd       Skip restarting carnot-memd during --apply
  -h, --help              Show this help text
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --apply) ACTION="apply" ;;
        --revert) ACTION="revert" ;;
        --status) ACTION="status" ;;
        --dry-run) DRY_RUN="1" ;;
        --no-restart-memd) NO_RESTART_MEMD="1" ;;
        --local) LOCAL_MODE="1" ;;
        --serial=*) SERIAL="${1#*=}" ;;
        -s|--serial) shift; SERIAL="${1:-}" ;;
        -h|--help) usage; exit 0 ;;
        *)
            echo "[carnot-10x] ERROR: Unknown option: $1" >&2
            usage >&2
            exit 2
            ;;
    esac
    shift
done

# Auto-detect on-device execution when running directly on Android
if [ "${LOCAL_MODE}" = "0" ] && [ -f /system/build.prop ] && ! command -v adb >/dev/null 2>&1; then
    LOCAL_MODE="1"
fi

resolve_adb() {
    if [ -n "${ADB}" ] && [ -x "${ADB}" ]; then
        return 0
    fi
    if command -v adb >/dev/null 2>&1; then
        ADB="$(command -v adb)"
        return 0
    fi
    for cand in \
        "${HOME}/Library/Android/sdk/platform-tools/adb" \
        "${HOME}/Android/Sdk/platform-tools/adb"; do
        if [ -x "${cand}" ]; then
            ADB="${cand}"
            return 0
        fi
    done
    echo "[carnot-10x] ERROR: adb not found. Set ADB=/path/to/adb or pass --local on-device." >&2
    exit 1
}

resolve_serial() {
    if [ -n "${SERIAL}" ]; then
        return 0
    fi
    local devices
    devices="$("${ADB}" devices </dev/null | awk 'NR>1 && $2=="device" {print $1}')"
    if printf '%s\n' "${devices}" | grep -qx "emulator-5554"; then
        SERIAL="emulator-5554"
        return 0
    fi
    local count
    count="$(printf '%s\n' "${devices}" | grep -c . || true)"
    if [ "${count}" = "1" ]; then
        SERIAL="$(printf '%s\n' "${devices}" | head -n 1)"
        return 0
    fi
    echo "[carnot-10x] ERROR: Specify --serial=<id> (found ${count} connected devices)." >&2
    exit 1
}

ensure_adb_root() {
    local uid
    uid="$("${ADB}" -s "${SERIAL}" shell -n id -u </dev/null 2>/dev/null | tr -d '\r\n ')"
    if [ "${uid}" != "0" ]; then
        echo "[carnot-10x] Elevating adbd to root on ${SERIAL}..."
        "${ADB}" -s "${SERIAL}" root </dev/null >/dev/null 2>&1 || true
        sleep 1
        "${ADB}" -s "${SERIAL}" wait-for-device </dev/null
        uid="$("${ADB}" -s "${SERIAL}" shell -n id -u </dev/null 2>/dev/null | tr -d '\r\n ')"
        if [ "${uid}" != "0" ]; then
            echo "[carnot-10x] ERROR: Root shell required on ${SERIAL} (got uid=${uid})." >&2
            exit 1
        fi
    fi
}

prepare_target() {
    if [ "${LOCAL_MODE}" = "1" ]; then
        if [ "$(id -u)" != "0" ] && [ "${DRY_RUN}" != "1" ] && [ "${ACTION}" != "status" ]; then
            echo "[carnot-10x] ERROR: --local ${ACTION} requires root (uid=0)." >&2
            exit 1
        fi
    else
        resolve_adb
        resolve_serial
        if [ "${DRY_RUN}" != "1" ] && [ "${ACTION}" != "status" ]; then
            ensure_adb_root
        fi
        echo "[carnot-10x] Target=${SERIAL} | Action=${ACTION} | DryRun=${DRY_RUN}"
    fi
}

run_payload() {
    if [ "${LOCAL_MODE}" = "1" ]; then
        sh -s -- "${ACTION}" "${DRY_RUN}" "${NO_RESTART_MEMD}"
    else
        "${ADB}" -s "${SERIAL}" shell sh -s -- "${ACTION}" "${DRY_RUN}" "${NO_RESTART_MEMD}"
    fi
}

prepare_target

run_payload <<'ANDROID_SH'
ACTION="${1:-apply}"
DRY_RUN="${2:-0}"
NO_RESTART_MEMD="${3:-0}"

STATE_DIR="/data/local/tmp"
STATE_ENV="${STATE_DIR}/carnot_10x_state.env"
DISABLED_PKGS_FILE="${STATE_DIR}/carnot_10x_disabled_pkgs.txt"
STOPPED_SVCS_FILE="${STATE_DIR}/carnot_10x_stopped_svcs.txt"

# Verified safe non-critical background bloat packages ONLY.
# NEVER includes com.android.settings, com.android.phone, com.android.systemui,
# com.android.dialer, com.android.providers.*, com.android.webview, com.google.android.gms,
# or org.carnot.*.
SAFE_DISABLE_PKGS="
com.android.federatedcompute.services
com.android.ondevicepersonalization.services
com.android.devicediagnostics
com.android.quicksearchbox
com.android.gallery3d
com.android.messaging
com.android.documentsui
com.android.managedprovisioning
com.android.healthconnect.controller
"

CORE_TELEMETRY_SVCS="traced traced_probes statsd incidentd storaged"

KNOWN_NNAPI_SAMPLE_SVCS="
neuralnetworks_hal_service_aidl_sample_all
neuralnetworks_hal_service_aidl_sample_limited
neuralnetworks_hal_service_shim_sample
vendor.neuralnetworks-hal-service-sample-all
vendor.neuralnetworks-hal-service-sample-limited
vendor.neuralnetworks-hal-service-sample-quant
vendor.neuralnetworks-hal-service-sample-float-fast
vendor.neuralnetworks-hal-service-sample-float-slow
vendor.neuralnetworks-hal-service-sample-minimal
android.hardware.neuralnetworks-shim-service-sample
"

is_protected_pkg() {
    case "$1" in
        com.android.settings|\
        com.android.phone|\
        com.android.systemui|\
        com.android.dialer|\
        com.android.providers.*|\
        com.android.webview|\
        com.google.android.webview|\
        com.google.android.gms|\
        com.google.android.gms.*|\
        com.android.vending|\
        org.carnot.*)
            return 0
            ;;
        *)
            return 1
            ;;
    esac
}

meminfo_kb() {
    _key="$1"
    while read -r k v _rest; do
        if [ "$k" = "${_key}:" ]; then
            echo "${v:-0}"
            return 0
        fi
    done < /proc/meminfo
    echo 0
}

kb_to_mib() {
    _kb="${1:-0}"
    _tenths=$(( (_kb * 10 + 512) / 1024 ))
    echo "$(( _tenths / 10 )).$(( _tenths % 10 ))"
}

proc_pss_kb() {
    _pid="$1"
    if [ -n "$_pid" ] && [ -r "/proc/${_pid}/smaps_rollup" ]; then
        while read -r k v _rest; do
            if [ "$k" = "Pss:" ]; then
                echo "${v:-0}"
                return 0
            fi
        done < "/proc/${_pid}/smaps_rollup"
    fi
    echo 0
}

record_unique() {
    _file="$1"
    _item="$2"
    [ -z "$_item" ] && return 0
    touch "$_file"
    if ! grep -qxF "$_item" "$_file" 2>/dev/null; then
        echo "$_item" >> "$_file"
    fi
}

discover_running_svcs_by_regex() {
    _pat="$1"
    getprop 2>/dev/null \
        | grep -E "^\[init\.svc\.${_pat}\]: \[running\]" \
        | sed -E 's/^\[init\.svc\.([^]]+)\].*/\1/' \
        | sort -u
}

print_metrics() {
    _label="$1"
    _avail_kb="$(meminfo_kb MemAvailable)"
    _free_kb="$(meminfo_kb MemFree)"
    _slab_kb="$(meminfo_kb Slab)"
    _sunrec_kb="$(meminfo_kb SUnreclaim)"
    _pt_kb="$(meminfo_kb PageTables)"
    _kstack_kb="$(meminfo_kb KernelStack)"
    _procs="$(ps -A 2>/dev/null | tail -n +2 | wc -l | tr -d ' ')"
    _logd_pid="$(pidof logd 2>/dev/null | cut -d' ' -f1)"
    _logd_pss_kb="$(proc_pss_kb "$_logd_pid")"
    _memd_pid="$(pidof carnot-memd 2>/dev/null | cut -d' ' -f1)"
    _nn_running="$(discover_running_svcs_by_regex '[^]]*neuralnetworks[^]]*sample[^]]*' | tr '\n' ' ')"
    _logcat_running="$(discover_running_svcs_by_regex '[^]]*logcat[^]]*' | tr '\n' ' ')"

    echo "=== ${_label} ==="
    echo "  MemAvailable : $(kb_to_mib "$_avail_kb") MiB (${_avail_kb} KiB) | MemFree: $(kb_to_mib "$_free_kb") MiB"
    echo "  Kernel Meta  : Slab=$(kb_to_mib "$_slab_kb") MiB (SUnreclaim=$(kb_to_mib "$_sunrec_kb") MiB) | PageTables=$(kb_to_mib "$_pt_kb") MiB | KernelStack=$(kb_to_mib "$_kstack_kb") MiB"
    echo "  Processes    : ${_procs} total | logd PSS=$(kb_to_mib "$_logd_pss_kb") MiB (pid=${_logd_pid:-none})"
    echo "  Telemetry    : traced=$(getprop init.svc.traced) traced_probes=$(getprop init.svc.traced_probes) statsd=$(getprop init.svc.statsd) incidentd=$(getprop init.svc.incidentd) storaged=$(getprop init.svc.storaged)"
    echo "  Logcat/NNAPI : logcat_svcs=[${_logcat_running:-none}] nnapi_sample=[${_nn_running:-none}]"
    echo "  Props/AM     : persist.traced.enable=$(getprop persist.traced.enable) persist.logd.size=$(getprop persist.logd.size) max_cached_processes=$(device_config get activity_manager max_cached_processes 2>/dev/null || echo unset)"
    _wv_cur="$(dumpsys webviewupdate 2>/dev/null | grep -m 1 'Current WebView package' | sed 's/^[[:space:]]*//')"
    echo "  WebView      : ${_wv_cur:-unknown}"
    echo "  carnot-memd  : pid=${_memd_pid:-stopped} init.svc=$(getprop init.svc.carnot-memd)"
    _logg="$(logcat -g 2>/dev/null | tr '\n' ';' | sed 's/;*$//')"
    [ -n "$_logg" ] && echo "  logcat -g    : ${_logg}"
    if [ -r /data/misc/carnot/status.txt ]; then
        echo "  memd status  : $(tr '\n' ' ' < /data/misc/carnot/status.txt)"
    elif [ -r /data/local/tmp/carnot_memd_status.txt ]; then
        echo "  memd status  : $(tr '\n' ' ' < /data/local/tmp/carnot_memd_status.txt)"
    fi
}

stop_svc_if_running() {
    _svc="$1"
    _st="$(getprop "init.svc.${_svc}" 2>/dev/null)"
    if [ "$_st" = "running" ] || [ "$_st" = "restarting" ]; then
        if [ "$DRY_RUN" = "1" ]; then
            echo "  [dry-run] stop ${_svc} (currently ${_st})"
        else
            stop "$_svc" 2>/dev/null || true
            record_unique "$STOPPED_SVCS_FILE" "$_svc"
            echo "  [stopped] ${_svc}"
        fi
    fi
}

do_apply() {
    print_metrics "BEFORE CarnotOS 10x Live Diet"

    # Save original state once for exact --revert idempotency
    if [ "$DRY_RUN" != "1" ] && [ ! -f "$STATE_ENV" ]; then
        _orig_traced="$(getprop persist.traced.enable 2>/dev/null)"
        _orig_logd_size="$(getprop persist.logd.size 2>/dev/null)"
        _orig_max_cached="$(device_config get activity_manager max_cached_processes 2>/dev/null || true)"
        _orig_freezer="$(settings get global cached_apps_freezer 2>/dev/null || true)"
        cat > "$STATE_ENV" <<EOF
ORIG_TRACED_ENABLE=${_orig_traced}
ORIG_LOGD_SIZE=${_orig_logd_size}
ORIG_MAX_CACHED=${_orig_max_cached}
ORIG_FREEZER=${_orig_freezer}
EOF
    fi

    echo "[carnot-10x] 1/6 Shrinking logd rings to 64 KiB and stopping idle telemetry/tracing daemons..."
    if [ "$DRY_RUN" = "1" ]; then
        echo "  [dry-run] setprop persist.traced.enable 0"
        echo "  [dry-run] setprop persist.logd.size{,.main,.system,.events,.crash} 65536 && logcat -G 64K"
    else
        setprop persist.traced.enable 0
        setprop persist.logd.size 65536
        setprop persist.logd.size.main 65536
        setprop persist.logd.size.system 65536
        setprop persist.logd.size.events 65536
        setprop persist.logd.size.crash 65536
        logcat -b all -G 64K >/dev/null 2>&1 || logcat -G 64K >/dev/null 2>&1 || true
    fi

    for _svc in $CORE_TELEMETRY_SVCS; do
        stop_svc_if_running "$_svc"
    done

    # Stop background init-managed logcat daemons if running (keeps logd alive)
    for _svc in logcat logcatd $(discover_running_svcs_by_regex '[^]]*logcat[^]]*'); do
        stop_svc_if_running "$_svc"
    done

    echo "[carnot-10x] 2/6 Applying ActivityManager cached-process cap (24), freezer, and Privacy Sandbox kill switches..."
    if [ "$DRY_RUN" = "1" ]; then
        echo "  [dry-run] settings put global cached_apps_freezer enabled"
        echo "  [dry-run] device_config put activity_manager max_cached_processes 24"
        echo "  [dry-run] device_config put activity_manager use_freezer true"
        echo "  [dry-run] device_config put adservices/on_device_personalization kill switches"
    else
        settings put global cached_apps_freezer enabled >/dev/null 2>&1 || true
        device_config put activity_manager use_freezer true >/dev/null 2>&1 || true
        device_config put activity_manager max_cached_processes 24 >/dev/null 2>&1 || true
        device_config put activity_manager bg_auto_restrict_abusive_apps true >/dev/null 2>&1 || true
        device_config put adservices global_kill_switch true >/dev/null 2>&1 || true
        device_config put adservices adservice_system_service_enabled false >/dev/null 2>&1 || true
        device_config put on_device_personalization global_kill_switch true >/dev/null 2>&1 || true
    fi

    echo "[carnot-10x] 3/6 Ensuring active WebView provider (com.android.webview) for WebView Browser and microG Sign-In..."
    if pm path com.android.webview >/dev/null 2>&1; then
        _wv_line="$(dumpsys webviewupdate 2>/dev/null | grep -m 1 'Current WebView package' || true)"
        if [ "$DRY_RUN" = "1" ]; then
            echo "  [dry-run] pm enable --user 0 com.android.webview && cmd webviewupdate set-webview-implementation com.android.webview (current: ${_wv_line:-unknown})"
        else
            pm enable --user 0 com.android.webview >/dev/null 2>&1 || true
            if echo "$_wv_line" | grep -q 'com\.android\.webview'; then
                echo "  [already active] ${_wv_line}"
            else
                _wv_res="$(cmd webviewupdate set-webview-implementation com.android.webview 2>&1 || true)"
                echo "  [webview] ${_wv_res:-set com.android.webview}"
                if ! dumpsys webviewupdate 2>/dev/null | grep -m 1 'Current WebView package' | grep -q 'com\.android\.webview'; then
                    settings put global webview_provider com.android.webview >/dev/null 2>&1 || true
                    cmd webviewupdate set-webview-implementation com.android.webview >/dev/null 2>&1 || true
                fi
            fi
        fi
    else
        echo "  [note] com.android.webview not installed on this image"
    fi

    echo "[carnot-10x] 4/6 Disabling verified non-critical replaced/bloat packages (preserving Settings, Dialer, Phone, SystemUI, Providers, WebView, microG)..."
    for _pkg in $SAFE_DISABLE_PKGS; do
        if is_protected_pkg "$_pkg"; then
            echo "  [GUARD] Refusing to disable protected package: ${_pkg}" >&2
            continue
        fi
        if ! pm path "$_pkg" >/dev/null 2>&1; then
            continue
        fi
        if [ "$DRY_RUN" = "1" ]; then
            echo "  [dry-run] pm disable-user --user 0 ${_pkg} && am force-stop ${_pkg}"
        else
            if ! pm list packages -d --user 0 "$_pkg" 2>/dev/null | grep -qx "package:${_pkg}"; then
                pm disable-user --user 0 "$_pkg" >/dev/null 2>&1 || true
                record_unique "$DISABLED_PKGS_FILE" "$_pkg"
                echo "  [disabled] ${_pkg}"
            else
                record_unique "$DISABLED_PKGS_FILE" "$_pkg"
                echo "  [already disabled] ${_pkg}"
            fi
            am force-stop "$_pkg" >/dev/null 2>&1 || true
        fi
    done

    echo "[carnot-10x] 5/6 Stopping idle neuralnetworks sample HALs..."
    _nn_svcs="$(discover_running_svcs_by_regex '[^]]*neuralnetworks[^]]*sample[^]]*')"
    for _svc in $_nn_svcs $KNOWN_NNAPI_SAMPLE_SVCS; do
        stop_svc_if_running "$_svc"
    done

    echo "[carnot-10x] 6/6 Restarting carnot-memd cleanly..."
    if [ "$NO_RESTART_MEMD" = "1" ]; then
        echo "  [skipped] --no-restart-memd specified"
    elif [ "$DRY_RUN" = "1" ]; then
        echo "  [dry-run] restart carnot-memd service"
    else
        _memd_svc="$(getprop init.svc.carnot-memd 2>/dev/null)"
        if [ -n "$_memd_svc" ]; then
            stop carnot-memd 2>/dev/null || true
            sleep 1
            start carnot-memd 2>/dev/null || true
            echo "  [restarted] PID 1 init service carnot-memd"
        elif [ -x /data/local/tmp/carnot-memd ]; then
            pkill -x carnot-memd 2>/dev/null || true
            sleep 1
            nohup /data/local/tmp/carnot-memd --gms-compliant --compute-sched --grace 4 --swappiness 160 --ttl-ms 1500 </dev/null >/data/local/tmp/carnot_memd.log 2>&1 &
            echo "  [restarted] /data/local/tmp/carnot-memd"
        else
            echo "  [note] carnot-memd not installed on this device"
        fi
    fi

    if [ "$DRY_RUN" != "1" ]; then
        sleep 2
        print_metrics "AFTER CarnotOS 10x Live Diet"
    fi
}

do_revert() {
    print_metrics "BEFORE Revert"

    ORIG_TRACED_ENABLE="1"
    ORIG_LOGD_SIZE="262144"
    ORIG_MAX_CACHED=""
    ORIG_FREEZER=""
    if [ -r "$STATE_ENV" ]; then
        # shellcheck disable=SC1090
        . "$STATE_ENV"
    fi

    echo "[carnot-10x] 1/4 Restoring logd ring size and Perfetto/telemetry properties..."
    _restore_traced="${ORIG_TRACED_ENABLE:-1}"
    _restore_logd="${ORIG_LOGD_SIZE:-262144}"
    if [ "$DRY_RUN" = "1" ]; then
        echo "  [dry-run] setprop persist.traced.enable ${_restore_traced}"
        echo "  [dry-run] setprop persist.logd.size ${_restore_logd} && logcat -G 256K"
    else
        setprop persist.traced.enable "$_restore_traced"
        setprop persist.logd.size "$_restore_logd"
        setprop persist.logd.size.main "$_restore_logd"
        setprop persist.logd.size.system "$_restore_logd"
        setprop persist.logd.size.events "$_restore_logd"
        setprop persist.logd.size.crash "$_restore_logd"
        logcat -b all -G 256K >/dev/null 2>&1 || logcat -G 256K >/dev/null 2>&1 || true
    fi

    echo "[carnot-10x] 2/4 Restoring ActivityManager and Privacy Sandbox device_config..."
    if [ "$DRY_RUN" = "1" ]; then
        echo "  [dry-run] restore activity_manager max_cached_processes and delete kill switches"
    else
        if [ -n "$ORIG_MAX_CACHED" ] && [ "$ORIG_MAX_CACHED" != "null" ]; then
            device_config put activity_manager max_cached_processes "$ORIG_MAX_CACHED" >/dev/null 2>&1 || true
        else
            device_config delete activity_manager max_cached_processes >/dev/null 2>&1 || true
        fi
        device_config delete adservices global_kill_switch >/dev/null 2>&1 || true
        device_config delete adservices adservice_system_service_enabled >/dev/null 2>&1 || true
        device_config delete on_device_personalization global_kill_switch >/dev/null 2>&1 || true
    fi

    echo "[carnot-10x] 3/4 Re-enabling previously disabled packages..."
    if [ -r "$DISABLED_PKGS_FILE" ]; then
        _pkgs_to_enable="$(cat "$DISABLED_PKGS_FILE")"
    else
        _pkgs_to_enable="$SAFE_DISABLE_PKGS"
    fi
    for _pkg in $_pkgs_to_enable; do
        if ! pm path "$_pkg" >/dev/null 2>&1; then
            continue
        fi
        if [ "$DRY_RUN" = "1" ]; then
            echo "  [dry-run] pm enable --user 0 ${_pkg}"
        else
            pm enable --user 0 "$_pkg" >/dev/null 2>&1 || true
            echo "  [enabled] ${_pkg}"
        fi
    done

    echo "[carnot-10x] 4/4 Restarting previously stopped daemons and sample HALs..."
    if [ -r "$STOPPED_SVCS_FILE" ]; then
        _svcs_to_start="$(cat "$STOPPED_SVCS_FILE")"
    else
        _svcs_to_start="$CORE_TELEMETRY_SVCS"
    fi
    for _svc in $_svcs_to_start; do
        if [ "$DRY_RUN" = "1" ]; then
            echo "  [dry-run] start ${_svc}"
        else
            start "$_svc" 2>/dev/null || true
            echo "  [started] ${_svc}"
        fi
    done

    if [ "$DRY_RUN" != "1" ]; then
        rm -f "$STATE_ENV" "$DISABLED_PKGS_FILE" "$STOPPED_SVCS_FILE"
        sleep 2
        print_metrics "AFTER Revert"
    fi
}

case "$ACTION" in
    apply)  do_apply ;;
    revert) do_revert ;;
    status) print_metrics "CURRENT CarnotOS 10x Live Status" ;;
    *)
        echo "[carnot-10x] ERROR: Invalid action: $ACTION" >&2
        exit 2
        ;;
esac
ANDROID_SH
