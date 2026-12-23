#!/usr/bin/env python3
"""
CarnotOS Scientific Systems Profiler & Stress Benchmark

Measures real ground-truth kernel, memory, ZRAM, PSI, compositor frame pacing
(gfxinfo), app launch latency, and multi-app survival count on a constrained
Android device/simulator.
"""

import argparse
import json
import os
import re
import subprocess
import time
from datetime import datetime, timezone

ADB = os.environ.get("ADB", os.path.expanduser("~/Library/Android/sdk/platform-tools/adb"))


def adb_shell(serial: str, cmd: str, timeout: int = 30) -> str:
    full = [ADB]
    if serial:
        full += ["-s", serial]
    full += ["shell", cmd]
    proc = subprocess.run(full, capture_output=True, text=True, timeout=timeout)
    return proc.stdout.strip()


def parse_proc_meminfo(raw: str) -> dict:
    out = {}
    for line in raw.splitlines():
        m = re.match(r"^(\S+):\s+(\d+)\s*kB", line)
        if m:
            out[m.group(1)] = int(m.group(2))
    return out


def parse_psi(raw: str) -> dict:
    res = {}
    for line in raw.splitlines():
        parts = line.split()
        if not parts:
            continue
        kind = parts[0]
        entry = {}
        for p in parts[1:]:
            if "=" in p:
                k, v = p.split("=", 1)
                entry[k] = float(v) if "." in v else int(v)
        res[kind] = entry
    return res


def get_zram_stats(serial: str) -> dict:
    mm_stat = adb_shell(serial, "cat /sys/block/zram0/mm_stat 2>/dev/null || true")
    comp_algo = adb_shell(serial, "cat /sys/block/zram0/comp_algorithm 2>/dev/null || true")
    disksize = adb_shell(serial, "cat /sys/block/zram0/disksize 2>/dev/null || true")
    recomp = adb_shell(serial, "cat /sys/block/zram0/recomp_algorithm 2>/dev/null || true")
    stats = {
        "comp_algorithm": comp_algo,
        "recomp_algorithm": recomp,
        "disksize_mb": round(int(disksize) / (1024 * 1024), 1) if disksize.isdigit() else 0.0,
    }
    if mm_stat:
        cols = mm_stat.split()
        if len(cols) >= 5:
            orig = int(cols[0])
            compr = int(cols[1])
            mem_used = int(cols[2])
            same_pages = int(cols[5]) if len(cols) > 5 else 0
            stats.update({
                "orig_data_mb": round(orig / (1024 * 1024), 2),
                "compr_data_mb": round(compr / (1024 * 1024), 2),
                "mem_used_total_mb": round(mem_used / (1024 * 1024), 2),
                "compression_ratio": round(orig / compr, 2) if compr > 0 else 0.0,
                "same_pages": same_pages,
            })
    return stats


def parse_dumpsys_meminfo(raw: str) -> dict:
    summary = {}
    processes = []
    in_pss = False
    for line in raw.splitlines():
        if "Total PSS by process:" in line:
            in_pss = True
            continue
        if in_pss:
            if not line.strip():
                in_pss = False
                continue
            m = re.match(r"^\s*([\d,]+)K:\s+(\S+)\s+\(pid\s+(\d+)(?:[^)]*)\)", line)
            if m:
                pss_kb = int(m.group(1).replace(",", ""))
                processes.append({
                    "name": m.group(2),
                    "pid": int(m.group(3)),
                    "pss_mb": round(pss_kb / 1024.0, 2),
                })

        for label, key in [
            ("Total RAM:", "total_ram_kb"),
            ("Free RAM:", "free_ram_kb"),
            ("Used RAM:", "used_ram_kb"),
            ("Lost RAM:", "lost_ram_kb"),
            ("ZRAM:", "zram_phys_kb"),
        ]:
            if line.strip().startswith(label):
                m = re.search(r"([\d,]+)K", line)
                if m:
                    summary[key] = int(m.group(1).replace(",", ""))

    categories = {}
    in_cat = False
    for line in raw.splitlines():
        if "Total PSS by category:" in line:
            in_cat = True
            continue
        if in_cat:
            if not line.strip():
                in_cat = False
                continue
            m = re.match(r"^\s*([\d,]+)K:\s+(.+)$", line)
            if m:
                categories[m.group(2).strip()] = round(int(m.group(1).replace(",", "")) / 1024.0, 2)

    return {
        "summary_mb": {k.replace("_kb", "_mb"): round(v / 1024.0, 2) for k, v in summary.items()},
        "categories_mb": categories,
        "process_count": len(processes),
        "top_processes": processes[:25],
        "all_processes": processes,
    }


def classify_key_process(name: str):
    if name in ("system", "system_server"):
        return "system_server"
    if "systemui" in name:
        return "com.android.systemui"
    if name in ("org.carnot.launcher", "com.google.android.apps.nexuslauncher", "com.android.launcher3"):
        return "launcher"
    if name == "org.carnot.ime" or "inputmethod" in name or "latin" in name:
        return "ime"
    if (
        "com.google.android.gms" in name
        or "com.google.process.gservices" in name
        or "com.google.process.gapps" in name
        or "com.android.vending" in name
    ):
        return "gms_total"
    if "carnot-memd" in name or "kestrel-memd" in name:
        return "carnot-memd"
    if name == "surfaceflinger" or name.endswith("/surfaceflinger"):
        return "surfaceflinger"
    if name == "org.carnot.nativeshell":
        return "org.carnot.nativeshell"
    return None


def collect_smaps_rollup(serial: str, all_procs: list) -> dict:
    """
    Read real Linux kernel /proc/<pid>/smaps_rollup for key system and shell processes.
    Note: Kernel smaps_rollup 'Pss' is physical DRAM PSS (excluding SwapPss),
    while 'SwapPss' is proportional memory currently compressed in ZRAM/swap.
    """
    pid_to_proc = {}
    for p in all_procs:
        bucket = classify_key_process(p["name"])
        if bucket:
            pid_to_proc[int(p["pid"])] = (bucket, p["name"])

    # Supplement with ps in case a native daemon or newly spawned process is absent from dumpsys
    ps_raw = adb_shell(serial, "ps -A -w -o PID,NAME 2>/dev/null || ps -A -o PID,NAME 2>/dev/null || true")
    for line in ps_raw.splitlines()[1:]:
        parts = line.split(None, 1)
        if len(parts) == 2 and parts[0].isdigit():
            pid = int(parts[0])
            name = parts[1].strip()
            bucket = classify_key_process(name)
            if bucket and pid not in pid_to_proc:
                pid_to_proc[pid] = (bucket, name)

    core_buckets = [
        "system_server",
        "com.android.systemui",
        "launcher",
        "ime",
        "gms_total",
        "carnot-memd",
        "surfaceflinger",
    ]
    buckets = {
        k: {
            "pids": [],
            "dram_pss_kb": 0,
            "swap_pss_kb": 0,
            "rss_kb": 0,
            "dram_pss_mb": 0.0,
            "swap_pss_mb": 0.0,
            "total_pss_mb": 0.0,
            "rss_mb": 0.0,
            "processes": [],
        }
        for k in core_buckets
    }

    if not pid_to_proc:
        return buckets

    pid_list = " ".join(str(pid) for pid in sorted(pid_to_proc.keys()))
    shell_cmd = (
        f"for pid in {pid_list}; do "
        "if [ -r /proc/$pid/smaps_rollup ]; then "
        "awk -v p=$pid '/^Pss:/{pss=$2} /^SwapPss:/{sw=$2} /^Rss:/{rss=$2} "
        "END{if(pss!=\"\") printf \"%s %d %d %d\\n\", p, pss+0, sw+0, rss+0}' "
        "/proc/$pid/smaps_rollup 2>/dev/null; "
        "fi; done"
    )
    raw = adb_shell(serial, shell_cmd, timeout=30)
    for line in raw.splitlines():
        parts = line.split()
        if len(parts) != 4 or not parts[0].isdigit():
            continue
        pid = int(parts[0])
        if pid not in pid_to_proc:
            continue
        bucket, pname = pid_to_proc[pid]
        dram_kb = int(parts[1])
        swap_kb = int(parts[2])
        rss_kb = int(parts[3])
        if bucket not in buckets:
            buckets[bucket] = {
                "pids": [],
                "dram_pss_kb": 0,
                "swap_pss_kb": 0,
                "rss_kb": 0,
                "dram_pss_mb": 0.0,
                "swap_pss_mb": 0.0,
                "total_pss_mb": 0.0,
                "rss_mb": 0.0,
                "processes": [],
            }
        entry = buckets[bucket]
        entry["pids"].append(pid)
        entry["dram_pss_kb"] += dram_kb
        entry["swap_pss_kb"] += swap_kb
        entry["rss_kb"] += rss_kb
        entry["processes"].append({
            "name": pname,
            "pid": pid,
            "dram_pss_kb": dram_kb,
            "swap_pss_kb": swap_kb,
            "rss_kb": rss_kb,
            "dram_pss_mb": round(dram_kb / 1024.0, 2),
            "swap_pss_mb": round(swap_kb / 1024.0, 2),
            "rss_mb": round(rss_kb / 1024.0, 2),
        })

    for entry in buckets.values():
        entry["dram_pss_mb"] = round(entry["dram_pss_kb"] / 1024.0, 2)
        entry["swap_pss_mb"] = round(entry["swap_pss_kb"] / 1024.0, 2)
        entry["total_pss_mb"] = round((entry["dram_pss_kb"] + entry["swap_pss_kb"]) / 1024.0, 2)
        entry["rss_mb"] = round(entry["rss_kb"] / 1024.0, 2)

    return buckets


def get_gms_play_status(serial: str) -> dict:
    enabled = set(
        line.replace("package:", "").strip()
        for line in adb_shell(serial, "pm list packages -e").splitlines()
        if line.startswith("package:")
    )
    all_pkgs = set(
        line.replace("package:", "").strip()
        for line in adb_shell(serial, "pm list packages").splitlines()
        if line.startswith("package:")
    )
    gms_enabled = "com.google.android.gms" in enabled
    gsf_enabled = "com.google.android.gsf" in enabled
    play_enabled = "com.android.vending" in enabled
    if gms_enabled and play_enabled:
        mode = "enabled"
    elif gms_enabled or play_enabled or gsf_enabled:
        mode = "partial"
    else:
        mode = "disabled"
    return {
        "gms_installed": "com.google.android.gms" in all_pkgs,
        "gms_enabled": gms_enabled,
        "gsf_enabled": gsf_enabled,
        "play_store_enabled": play_enabled,
        "gms_play_mode": mode,
    }


def extract_key_resident_mb(all_procs: list) -> dict:
    buckets = {
        "system_server": 0.0,
        "systemui": 0.0,
        "launcher": 0.0,
        "ime_keyboard": 0.0,
        "gms_total": 0.0,
        "surfaceflinger": 0.0,
        "carnot_memd": 0.0,
        "webview_chrome": 0.0,
    }
    for p in all_procs:
        n = p["name"]
        mb = p["pss_mb"]
        if n == "system":
            buckets["system_server"] += mb
        elif "systemui" in n:
            buckets["systemui"] += mb
        elif n in ("org.carnot.launcher", "com.google.android.apps.nexuslauncher", "com.android.launcher3"):
            buckets["launcher"] += mb
        elif "inputmethod" in n or "carnot.ime" in n or "latin" in n:
            buckets["ime_keyboard"] += mb
        elif "com.google.android.gms" in n or "com.google.process.gservices" in n or "com.android.vending" in n:
            buckets["gms_total"] += mb
        elif "surfaceflinger" in n:
            buckets["surfaceflinger"] += mb
        elif "carnot-memd" in n or "kestrel-memd" in n:
            buckets["carnot_memd"] += mb
        elif "webview" in n or "chrome" in n:
            buckets["webview_chrome"] += mb
    return {k: round(v, 2) for k, v in buckets.items()}


def discover_test_apps(serial: str) -> list:
    candidates = [
        ("settings", "com.android.settings", "com.android.settings/.Settings"),
        ("contacts", "com.android.contacts", None),
        ("google_contacts", "com.google.android.contacts", None),
        ("dialer", "com.android.dialer", None),
        ("google_dialer", "com.google.android.dialer", None),
        ("messaging", "com.android.messaging", None),
        ("google_messaging", "com.google.android.apps.messaging", None),
        ("calendar", "com.android.calendar", None),
        ("google_calendar", "com.google.android.calendar", None),
        ("deskclock", "com.android.deskclock", None),
        ("google_deskclock", "com.google.android.deskclock", None),
        ("files", "com.android.documentsui", None),
        ("google_files", "com.google.android.documentsui", None),
    ]
    installed = set(
        line.replace("package:", "").strip()
        for line in adb_shell(serial, "pm list packages -e").splitlines()
        if line.startswith("package:")
    )
    selected = []
    seen_pkgs = set()
    for label, pkg, explicit in candidates:
        if pkg not in installed or pkg in seen_pkgs:
            continue
        comp = explicit
        if not comp:
            resolved = adb_shell(serial, f"cmd package resolve-activity --brief -c android.intent.category.LAUNCHER {pkg}")
            lines = [l.strip() for l in resolved.splitlines() if "/" in l]
            if lines:
                comp = lines[-1]
        if comp:
            selected.append({"label": label, "package": pkg, "component": comp})
            seen_pkgs.add(pkg)
        if len(selected) >= 6:
            break
    return selected


def get_pid(serial: str, pkg: str) -> int:
    out = adb_shell(serial, f"pidof {pkg} 2>/dev/null || true")
    parts = out.split()
    return int(parts[0]) if parts and parts[0].isdigit() else 0


def parse_gfxinfo(raw: str) -> dict:
    res = {}
    for pattern, key, cast in [
        (r"Total frames rendered:\s*(\d+)", "total_frames", int),
        (r"Janky frames:\s*(\d+)\s*\(([\d.]+)%\)", "janky_frames", int),
        (r"50th percentile:\s*(\d+)ms", "p50_ms", int),
        (r"90th percentile:\s*(\d+)ms", "p90_ms", int),
        (r"95th percentile:\s*(\d+)ms", "p95_ms", int),
        (r"99th percentile:\s*(\d+)ms", "p99_ms", int),
    ]:
        m = re.search(pattern, raw)
        if m:
            res[key] = cast(m.group(1))
            if key == "janky_frames" and m.lastindex and m.lastindex >= 2:
                res["jank_pct"] = float(m.group(2))
    return res


def run_app_workload(serial: str, apps: list) -> dict:
    print(f"[profiler] Workload apps ({len(apps)}): {[a['package'] for a in apps]}")
    for a in apps:
        adb_shell(serial, f"am force-stop {a['package']}")
    time.sleep(2)

    launch_results = []
    initial_pids = {}

    for a in apps:
        pkg = a["package"]
        comp = a["component"]
        adb_shell(serial, f"dumpsys gfxinfo {pkg} reset >/dev/null 2>&1 || true")
        out = adb_shell(serial, f"am start -W -n {comp}")
        total_ms = None
        for line in out.splitlines():
            if "TotalTime:" in line:
                m = re.search(r"(\d+)", line)
                if m:
                    total_ms = int(m.group(1))
        time.sleep(1.5)
        for _ in range(2):
            adb_shell(serial, "input swipe 360 1200 360 350 180")
            time.sleep(0.35)
            adb_shell(serial, "input swipe 360 350 360 1200 180")
            time.sleep(0.35)

        gfx = parse_gfxinfo(adb_shell(serial, f"dumpsys gfxinfo {pkg}"))
        pid = get_pid(serial, pkg)
        initial_pids[pkg] = pid
        launch_results.append({
            "label": a["label"],
            "package": pkg,
            "cold_launch_ms": total_ms,
            "pid_after_launch": pid,
            "gfxinfo": gfx,
        })
        print(f"  -> {a['label']:16s}: cold={total_ms}ms  pid={pid}  gfx={gfx}")

    t0 = time.monotonic()
    adb_shell(serial, "input keyevent KEYCODE_HOME")
    time.sleep(1.0)
    home_ms = round((time.monotonic() - t0 - 1.0) * 1000, 1)

    survived = 0
    survival_details = []
    for a in apps:
        pkg = a["package"]
        comp = a["component"]
        pid_before = get_pid(serial, pkg)
        out = adb_shell(serial, f"am start -W -n {comp}")
        resume_ms = None
        for line in out.splitlines():
            if "TotalTime:" in line:
                m = re.search(r"(\d+)", line)
                if m:
                    resume_ms = int(m.group(1))
        time.sleep(0.8)
        pid_after = get_pid(serial, pkg)
        alive = (initial_pids.get(pkg, 0) != 0) and (pid_before == initial_pids.get(pkg)) and (pid_after == initial_pids.get(pkg))
        if alive:
            survived += 1
        survival_details.append({
            "package": pkg,
            "initial_pid": initial_pids.get(pkg),
            "pid_before_resume": pid_before,
            "pid_after_resume": pid_after,
            "survived_warm": alive,
            "resume_ms": resume_ms,
        })
        print(f"  <- switch {a['label']:12s}: survived={alive}  resume={resume_ms}ms")

    adb_shell(serial, "input keyevent KEYCODE_HOME")
    time.sleep(2.0)

    cold_times = [r["cold_launch_ms"] for r in launch_results if r["cold_launch_ms"] is not None]
    resume_times = [r["resume_ms"] for r in survival_details if r["resume_ms"] is not None]
    total_frames = sum(r["gfxinfo"].get("total_frames", 0) for r in launch_results)
    janky_frames = sum(r["gfxinfo"].get("janky_frames", 0) for r in launch_results)
    p95_list = [r["gfxinfo"]["p95_ms"] for r in launch_results if "p95_ms" in r["gfxinfo"]]
    p99_list = [r["gfxinfo"]["p99_ms"] for r in launch_results if "p99_ms" in r["gfxinfo"]]

    return {
        "apps_tested": len(apps),
        "avg_cold_launch_ms": round(sum(cold_times) / len(cold_times), 1) if cold_times else None,
        "avg_resume_ms": round(sum(resume_times) / len(resume_times), 1) if resume_times else None,
        "apps_survived_warm": survived,
        "survival_rate_pct": round(100.0 * survived / len(apps), 1) if apps else 0.0,
        "total_frames": total_frames,
        "janky_frames": janky_frames,
        "aggregate_jank_pct": round(100.0 * janky_frames / total_frames, 2) if total_frames > 0 else 0.0,
        "max_p95_ms": max(p95_list) if p95_list else None,
        "max_p99_ms": max(p99_list) if p99_list else None,
        "home_dispatch_ms": home_ms,
        "launch_details": launch_results,
        "survival_details": survival_details,
    }


def collect_snapshot(serial: str) -> dict:
    proc_mem = parse_proc_meminfo(adb_shell(serial, "cat /proc/meminfo"))
    meminfo = parse_dumpsys_meminfo(adb_shell(serial, "dumpsys meminfo", timeout=45))
    smaps_rollup = collect_smaps_rollup(serial, meminfo["all_processes"])
    zram = get_zram_stats(serial)
    psi_mem = parse_psi(adb_shell(serial, "cat /proc/pressure/memory 2>/dev/null || true"))
    psi_cpu = parse_psi(adb_shell(serial, "cat /proc/pressure/cpu 2>/dev/null || true"))
    psi_io = parse_psi(adb_shell(serial, "cat /proc/pressure/io 2>/dev/null || true"))

    frozen_count_str = adb_shell(
        serial,
        "grep -rl '^1$' /sys/fs/cgroup/uid_*/pid_*/cgroup.freeze /sys/fs/cgroup/uid_*/cgroup.freeze 2>/dev/null | wc -l",
    )
    frozen_count = int(frozen_count_str.strip()) if frozen_count_str.strip().isdigit() else 0
    carnot_state = adb_shell(serial, "cat /data/local/tmp/carnot_memd_status.txt 2>/dev/null || true")

    return {
        "proc_meminfo_mb": {
            "MemTotal": round(proc_mem.get("MemTotal", 0) / 1024.0, 2),
            "MemFree": round(proc_mem.get("MemFree", 0) / 1024.0, 2),
            "MemAvailable": round(proc_mem.get("MemAvailable", 0) / 1024.0, 2),
            "Cached": round(proc_mem.get("Cached", 0) / 1024.0, 2),
            "Slab": round(proc_mem.get("Slab", 0) / 1024.0, 2),
            "SReclaimable": round(proc_mem.get("SReclaimable", 0) / 1024.0, 2),
            "SUnreclaim": round(proc_mem.get("SUnreclaim", 0) / 1024.0, 2),
            "PageTables": round(proc_mem.get("PageTables", 0) / 1024.0, 2),
            "SwapTotal": round(proc_mem.get("SwapTotal", 0) / 1024.0, 2),
            "SwapUsed": round((proc_mem.get("SwapTotal", 0) - proc_mem.get("SwapFree", 0)) / 1024.0, 2),
        },
        "dumpsys_meminfo": {
            "summary_mb": meminfo["summary_mb"],
            "categories_mb": meminfo["categories_mb"],
            "process_count": meminfo["process_count"],
            "key_resident_mb": extract_key_resident_mb(meminfo["all_processes"]),
            "top_processes": meminfo["top_processes"],
        },
        "smaps_rollup": smaps_rollup,
        "zram": zram,
        "psi": {"memory": psi_mem, "cpu": psi_cpu, "io": psi_io},
        "frozen_cgroups": frozen_count,
        "carnot_memd_status": carnot_state,
    }


def main():
    parser = argparse.ArgumentParser(description="CarnotOS Systems Profiler")
    parser.add_argument("--serial", default="emulator-5554")
    parser.add_argument("--label", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--clean-idle", action="store_true", help="Force-stop prior workload apps before idle snapshot")
    parser.add_argument("--skip-workload", action="store_true")
    args = parser.parse_args()

    print(f"[profiler] Collecting device metadata on {args.serial} ({args.label})...")
    apps = discover_test_apps(args.serial)

    if args.clean_idle:
        for a in apps:
            adb_shell(args.serial, f"am force-stop {a['package']}")
        time.sleep(3)

    gms_status = get_gms_play_status(args.serial)
    meta = {
        "label": args.label,
        "timestamp_utc": datetime.now(timezone.utc).isoformat(),
        "kernel": adb_shell(args.serial, "uname -a"),
        "android_release": adb_shell(args.serial, "getprop ro.build.version.release"),
        "build_fingerprint": adb_shell(args.serial, "getprop ro.build.fingerprint"),
        "low_ram_prop": adb_shell(args.serial, "getprop ro.config.low_ram"),
        "cpus": adb_shell(args.serial, "nproc"),
        "wm_size": adb_shell(args.serial, "wm size"),
        "default_launcher": adb_shell(args.serial, "cmd shortcut get-default-launcher 2>/dev/null || true"),
        "default_ime": adb_shell(args.serial, "settings get secure default_input_method"),
        "gms_enabled": gms_status["gms_enabled"],
        "gsf_enabled": gms_status["gsf_enabled"],
        "play_store_enabled": gms_status["play_store_enabled"],
        "gms_play_mode": gms_status["gms_play_mode"],
        "gms_status": gms_status,
        "sysctls": {
            "swappiness": adb_shell(args.serial, "cat /proc/sys/vm/swappiness 2>/dev/null || true"),
            "page_cluster": adb_shell(args.serial, "cat /proc/sys/vm/page-cluster 2>/dev/null || true"),
            "vfs_cache_pressure": adb_shell(args.serial, "cat /proc/sys/vm/vfs_cache_pressure 2>/dev/null || true"),
            "lru_gen_enabled": adb_shell(args.serial, "cat /sys/kernel/mm/lru_gen/enabled 2>/dev/null || true"),
            "lru_gen_min_ttl_ms": adb_shell(args.serial, "cat /sys/kernel/mm/lru_gen/min_ttl_ms 2>/dev/null || true"),
        },
    }

    print("[profiler] Capturing IDLE snapshot...")
    adb_shell(args.serial, "input keyevent KEYCODE_HOME")
    time.sleep(3)
    idle = collect_snapshot(args.serial)

    workload = None
    post_stress = None
    if not args.skip_workload:
        print("[profiler] Running multi-app stress & survival workload...")
        workload = run_app_workload(args.serial, apps)
        print("[profiler] Capturing POST-STRESS snapshot...")
        post_stress = collect_snapshot(args.serial)

    report = {
        "meta": meta,
        "idle": idle,
        "workload": workload,
        "post_stress": post_stress,
    }
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "w") as f:
        json.dump(report, f, indent=2)

    print(f"\n[profiler] Saved report -> {args.out}")
    s = idle["dumpsys_meminfo"]["summary_mb"]
    pm = idle["proc_meminfo_mb"]
    kr = idle["dumpsys_meminfo"]["key_resident_mb"]
    sr = idle.get("smaps_rollup", {})
    print(f"  GMS / Play Store  : mode={meta['gms_play_mode']} (gms={meta['gms_enabled']}, gsf={meta['gsf_enabled']}, play={meta['play_store_enabled']})")
    print(f"  IDLE MemAvailable : {pm['MemAvailable']:.1f} MB / {pm['MemTotal']:.1f} MB")
    print(f"  IDLE Used RAM     : {s.get('used_ram_mb', 0):.1f} MB | Free RAM: {s.get('free_ram_mb', 0):.1f} MB | Processes: {idle['dumpsys_meminfo']['process_count']}")
    print(f"  IDLE Key Resident : sys_server={kr['system_server']}MB  sysui={kr['systemui']}MB  launcher={kr['launcher']}MB  ime={kr['ime_keyboard']}MB  gms={kr['gms_total']}MB  carnot_memd={kr['carnot_memd']}MB")
    if sr:
        def _fmt_sr(k):
            e = sr.get(k, {})
            return f"{e.get('dram_pss_mb', 0.0)}MB(+{e.get('swap_pss_mb', 0.0)}MB sw)"
        print(
            "  IDLE Phys DRAM    : "
            f"sys_server={_fmt_sr('system_server')}  "
            f"sysui={_fmt_sr('com.android.systemui')}  "
            f"launcher={_fmt_sr('launcher')}  "
            f"ime={_fmt_sr('ime')}  "
            f"gms={_fmt_sr('gms_total')}  "
            f"carnot_memd={_fmt_sr('carnot-memd')}"
        )
    if workload:
        print(f"  WORKLOAD          : avg_cold={workload['avg_cold_launch_ms']}ms  avg_resume={workload['avg_resume_ms']}ms  survived={workload['apps_survived_warm']}/{workload['apps_tested']} ({workload['survival_rate_pct']}%)  jank={workload['aggregate_jank_pct']}%  p95={workload['max_p95_ms']}ms  p99={workload['max_p99_ms']}ms")


if __name__ == "__main__":
    main()
