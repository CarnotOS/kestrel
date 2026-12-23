#!/usr/bin/env python3
"""
Side-by-side Before vs. After Engineering Comparison for CarnotOS.
"""

import json
import sys


def fmt_delta(before, after, unit="", lower_is_better=True):
    if before is None or after is None:
        return "n/a"
    diff = after - before
    pct = (diff / before * 100.0) if before != 0 else 0.0
    sign = "+" if diff > 0 else ""
    good = (diff < 0) if lower_is_better else (diff > 0)
    marker = "IMPROVED" if (diff != 0 and good) else ("SAME" if diff == 0 else "REGRESSED")
    return f"{sign}{diff:.1f}{unit} ({sign}{pct:.1f}%) [{marker}]"


def load(path):
    with open(path) as f:
        return json.load(f)


def main():
    if len(sys.argv) < 3:
        print("Usage: compare.py <baseline.json> <carnot.json> [out.md]")
        sys.exit(1)

    b = load(sys.argv[1])
    a = load(sys.argv[2])
    b_label, a_label = b["meta"]["label"], a["meta"]["label"]
    rows = []

    def add(name, bv, av, unit=" MB", lower=True):
        rows.append((name, f"{bv}{unit}" if bv is not None else "n/a",
                     f"{av}{unit}" if av is not None else "n/a",
                     fmt_delta(bv, av, unit, lower)))

    bi_pm, ai_pm = b["idle"]["proc_meminfo_mb"], a["idle"]["proc_meminfo_mb"]
    bi_s, ai_s = b["idle"]["dumpsys_meminfo"]["summary_mb"], a["idle"]["dumpsys_meminfo"]["summary_mb"]
    bi_k, ai_k = b["idle"]["dumpsys_meminfo"]["key_resident_mb"], a["idle"]["dumpsys_meminfo"]["key_resident_mb"]

    add("Idle MemAvailable (Linux)", bi_pm["MemAvailable"], ai_pm["MemAvailable"], " MB", lower=False)
    add("Idle Used RAM (dumpsys)", bi_s.get("used_ram_mb"), ai_s.get("used_ram_mb"), " MB", lower=True)
    add("Idle Free RAM (dumpsys)", bi_s.get("free_ram_mb"), ai_s.get("free_ram_mb"), " MB", lower=False)
    add("Idle Process Count", b["idle"]["dumpsys_meminfo"]["process_count"], a["idle"]["dumpsys_meminfo"]["process_count"], "", lower=True)
    add("Kernel Slab", bi_pm["Slab"], ai_pm["Slab"], " MB", lower=True)
    add("system_server PSS", bi_k["system_server"], ai_k["system_server"], " MB", lower=True)
    add("SystemUI PSS", bi_k["systemui"], ai_k["systemui"], " MB", lower=True)
    add("Launcher PSS", bi_k["launcher"], ai_k["launcher"], " MB", lower=True)
    add("IME / Keyboard PSS", bi_k["ime_keyboard"], ai_k["ime_keyboard"], " MB", lower=True)
    add("GMS / Play Services PSS", bi_k["gms_total"], ai_k["gms_total"], " MB", lower=True)
    add("carnot-memd Daemon PSS", bi_k.get("carnot_memd", bi_k.get("kestrel_memd", 0.0)), ai_k.get("carnot_memd", 0.0), " MB", lower=True)
    add("ZRAM Compression Ratio", b["idle"]["zram"].get("compression_ratio", 0), a["idle"]["zram"].get("compression_ratio", 0), "x", lower=False)

    if b["idle"].get("smaps_rollup") or a["idle"].get("smaps_rollup"):
        bsr = b["idle"].get("smaps_rollup") or {}
        asr = a["idle"].get("smaps_rollup") or {}
        for key, title in [
            ("system_server", "system_server Phys DRAM (smaps_rollup)"),
            ("com.android.systemui", "SystemUI Phys DRAM (smaps_rollup)"),
            ("launcher", "Launcher Phys DRAM (smaps_rollup)"),
            ("ime", "IME Phys DRAM (smaps_rollup)"),
            ("gms_total", "GMS Total Phys DRAM (smaps_rollup)"),
            ("carnot-memd", "carnot-memd Phys DRAM (smaps_rollup)"),
        ]:
            bv = bsr.get(key, {}).get("dram_pss_mb") if key in bsr else None
            av = asr.get(key, {}).get("dram_pss_mb") if key in asr else None
            add(title, bv, av, " MB", lower=True)

    if b.get("workload") and a.get("workload"):
        bw, aw = b["workload"], a["workload"]
        add("Avg Cold Launch Latency", bw["avg_cold_launch_ms"], aw["avg_cold_launch_ms"], " ms", lower=True)
        add("Avg App Resume Latency", bw["avg_resume_ms"], aw["avg_resume_ms"], " ms", lower=True)
        add("Warm App Survival Rate", bw["survival_rate_pct"], aw["survival_rate_pct"], "%", lower=False)
        add("Worst p95 Frame Time", bw["max_p95_ms"], aw["max_p95_ms"], " ms", lower=True)
        add("Worst p99 Frame Time", bw["max_p99_ms"], aw["max_p99_ms"], " ms", lower=True)

    if b.get("post_stress") and a.get("post_stress"):
        bp_pm, ap_pm = b["post_stress"]["proc_meminfo_mb"], a["post_stress"]["proc_meminfo_mb"]
        add("Post-Stress MemAvailable", bp_pm["MemAvailable"], ap_pm["MemAvailable"], " MB", lower=False)
        add("Post-Stress ZRAM Phys Used", b["post_stress"]["zram"].get("mem_used_total_mb", 0), a["post_stress"]["zram"].get("mem_used_total_mb", 0), " MB", lower=True)

    bl_launcher = b["meta"]["default_launcher"].splitlines()[0]
    al_launcher = a["meta"]["default_launcher"].splitlines()[0]
    bl_gms = b["meta"].get("gms_play_mode", "enabled (inferred)" if bi_k.get("gms_total", 0) > 0 else "disabled (inferred)")
    al_gms = a["meta"].get("gms_play_mode", "enabled (inferred)" if ai_k.get("gms_total", 0) > 0 else "disabled (inferred)")
    lines = [
        f"# CarnotOS Benchmark Comparison: `{b_label}` vs `{a_label}`",
        "",
        f"- **Baseline:** `{b_label}` | Android {b['meta']['android_release']} | RAM {bi_pm['MemTotal']} MB | CPUs {b['meta']['cpus']} | GMS/Play `{bl_gms}` | Launcher `{bl_launcher}` | IME `{b['meta']['default_ime']}`",
        f"- **CarnotOS:** `{a_label}` | Android {a['meta']['android_release']} | RAM {ai_pm['MemTotal']} MB | CPUs {a['meta']['cpus']} | GMS/Play `{al_gms}` | Launcher `{al_launcher}` | IME `{a['meta']['default_ime']}`",
        "",
        f"| Metric | {b_label} | {a_label} | Delta |",
        "|---|---:|---:|---|",
    ]
    for name, bv, av, d in rows:
        lines.append(f"| {name} | {bv} | {av} | {d} |")

    md = "\n".join(lines) + "\n"
    print(md)
    if len(sys.argv) >= 4:
        with open(sys.argv[3], "w") as f:
            f.write(md)
        print(f"[compare] Wrote report -> {sys.argv[3]}")


if __name__ == "__main__":
    main()
