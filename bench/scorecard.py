#!/usr/bin/env python3
"""
CarnotOS Kestrel - Multi-Metric Recursive Optimization Scorecard & Ledger

Evaluates every optimization round against Stock Android 15 across real
hardware metrics (including /proc/<pid>/smaps_rollup physical DRAM vs SwapPss
and GMS/Play Store compliance state), computes per-metric speedup/reduction
multipliers (targeting 2x-10x toward the physical Carnot limit), and maintains
an auditable ledger.
"""

import argparse
import json
import os
import sys
from datetime import datetime, timezone


def load(path: str) -> dict:
    with open(path) as f:
        return json.load(f)


def ratio(base, cur, higher_is_better: bool):
    if base is None or cur is None or base == 0 or cur == 0:
        return None
    return (cur / base) if higher_is_better else (base / cur)


def extract_clean_scroll_metrics(rep: dict) -> dict:
    """
    Compute scroll frame metrics strictly across apps that actually rendered
    >= 30 frames (prevents GMS-disabled static dialogs with 7-8 frames from
    distorting aggregate jank percentages).
    """
    wl = rep.get("workload") or {}
    details = wl.get("launch_details") or []
    total_f = 0
    janky_f = 0
    p95s = []
    p99s = []
    cold_ms = []
    for d in details:
        if d.get("cold_launch_ms") is not None:
            cold_ms.append(d["cold_launch_ms"])
        g = d.get("gfxinfo") or {}
        if g.get("total_frames", 0) >= 30:
            total_f += g["total_frames"]
            janky_f += g.get("janky_frames", 0)
            if "p95_ms" in g:
                p95s.append(g["p95_ms"])
            if "p99_ms" in g:
                p99s.append(g["p99_ms"])
    return {
        "clean_scroll_jank_pct": round(100.0 * janky_f / total_f, 2) if total_f > 0 else None,
        "clean_scroll_p95_ms": max(p95s) if p95s else None,
        "clean_scroll_p99_ms": max(p99s) if p99s else None,
        "avg_cold_ms": wl.get("avg_cold_launch_ms"),
        "avg_resume_ms": wl.get("avg_resume_ms"),
        "survival_pct": wl.get("survival_rate_pct"),
    }


def detect_gms_mode(rep: dict) -> str:
    meta = rep.get("meta") or {}
    if "gms_play_mode" in meta:
        return meta["gms_play_mode"]
    if "gms_enabled" in meta:
        return "enabled" if meta["gms_enabled"] else "disabled"
    gms_mb = (
        (rep.get("idle") or {})
        .get("dumpsys_meminfo", {})
        .get("key_resident_mb", {})
        .get("gms_total", 0.0)
    )
    return "enabled (inferred)" if gms_mb and gms_mb > 0 else "disabled (inferred)"


def extract_physical_dram(rep: dict) -> dict:
    sr = (rep.get("idle") or {}).get("smaps_rollup")
    if not sr:
        return {}
    keys = [
        "system_server",
        "com.android.systemui",
        "launcher",
        "ime",
        "gms_total",
        "carnot-memd",
    ]
    out = {}
    for k in keys:
        entry = sr.get(k) or {}
        out[k] = {
            "dram_pss_mb": entry.get("dram_pss_mb", 0.0),
            "swap_pss_mb": entry.get("swap_pss_mb", 0.0),
            "total_pss_mb": entry.get("total_pss_mb", 0.0),
        }
    out["shell_plus_ime"] = {
        "dram_pss_mb": round(out["launcher"]["dram_pss_mb"] + out["ime"]["dram_pss_mb"], 2),
        "swap_pss_mb": round(out["launcher"]["swap_pss_mb"] + out["ime"]["swap_pss_mb"], 2),
        "total_pss_mb": round(out["launcher"]["total_pss_mb"] + out["ime"]["total_pss_mb"], 2),
    }
    return out


def score_run(stock: dict, cand: dict) -> dict:
    s_pm, c_pm = stock["idle"]["proc_meminfo_mb"], cand["idle"]["proc_meminfo_mb"]
    s_ds, c_ds = stock["idle"]["dumpsys_meminfo"]["summary_mb"], cand["idle"]["dumpsys_meminfo"]["summary_mb"]
    s_kr, c_kr = stock["idle"]["dumpsys_meminfo"]["key_resident_mb"], cand["idle"]["dumpsys_meminfo"]["key_resident_mb"]
    s_wl, c_wl = extract_clean_scroll_metrics(stock), extract_clean_scroll_metrics(cand)

    s_shell_ime = round(s_kr["launcher"] + s_kr["ime_keyboard"], 2)
    c_shell_ime = round(c_kr["launcher"] + c_kr["ime_keyboard"], 2)

    s_zram_phys = (stock.get("post_stress") or stock["idle"])["zram"].get("mem_used_total_mb", 0.0)
    c_zram_phys = (cand.get("post_stress") or cand["idle"])["zram"].get("mem_used_total_mb", 0.0)

    metrics = [
        ("Idle MemAvailable (MB)", s_pm["MemAvailable"], c_pm["MemAvailable"], True),
        ("Idle Used RAM (MB)", s_ds.get("used_ram_mb"), c_ds.get("used_ram_mb"), False),
        ("Shell + Keyboard PSS (MB)", s_shell_ime, c_shell_ime, False),
        ("SystemUI PSS (MB)", s_kr["systemui"], c_kr["systemui"], False),
        ("Avg Cold Launch (ms)", s_wl["avg_cold_ms"], c_wl["avg_cold_ms"], False),
        ("Avg App Resume (ms)", s_wl["avg_resume_ms"], c_wl["avg_resume_ms"], False),
        ("Clean Scroll Jank (%)", s_wl["clean_scroll_jank_pct"], c_wl["clean_scroll_jank_pct"], False),
        ("Clean Scroll p99 (ms)", s_wl["clean_scroll_p99_ms"], c_wl["clean_scroll_p99_ms"], False),
        ("Post-Stress ZRAM Phys (MB)", s_zram_phys, c_zram_phys, False),
    ]

    scored = []
    factors = []
    for name, bv, av, hib in metrics:
        mult = ratio(bv, av, hib)
        if mult is not None:
            factors.append(mult)
        scored.append({
            "metric": name,
            "stock": bv,
            "current": av,
            "multiplier": round(mult, 2) if mult is not None else None,
        })

    # Geometric mean of all improvement multipliers = Carnot Efficiency Index (CEI)
    cei = 1.0
    if factors:
        prod = 1.0
        for f in factors:
            prod *= max(0.01, f)
        cei = round(prod ** (1.0 / len(factors)), 2)

    return {
        "label": cand["meta"]["label"],
        "baseline": stock["meta"]["label"],
        "timestamp_utc": datetime.now(timezone.utc).isoformat(),
        "carnot_efficiency_index": cei,
        "survival_pct": c_wl["survival_pct"],
        "gms_play_mode": {
            "baseline": detect_gms_mode(stock),
            "current": detect_gms_mode(cand),
        },
        "physical_dram_mb": {
            "baseline": extract_physical_dram(stock),
            "current": extract_physical_dram(cand),
        },
        "metrics": scored,
    }


def render_table(sc: dict) -> str:
    gms = sc.get("gms_play_mode") or {}
    gms_tag = ""
    if gms:
        gms_tag = f"  |  GMS/Play: `{gms.get('current', 'unknown')}` (baseline: `{gms.get('baseline', 'unknown')}`)"
    lines = [
        f"### Scorecard: `{sc['label']}` vs `{sc['baseline']}`  |  **Carnot Efficiency Index: `{sc['carnot_efficiency_index']}x`** (Warm Survival: `{sc['survival_pct']}%`){gms_tag}",
        "",
        "| Metric | Stock Baseline | Current | Factor (vs Stock) |",
        "|---|---:|---:|---:|",
    ]
    for m in sc["metrics"]:
        mult_s = f"**{m['multiplier']}x**" if m["multiplier"] is not None else "n/a"
        lines.append(f"| {m['metric']} | {m['stock']} | {m['current']} | {mult_s} |")

    pd = sc.get("physical_dram_mb") or {}
    cur_pd = pd.get("current") or {}
    base_pd = pd.get("baseline") or {}
    if cur_pd or base_pd:
        lines += [
            "",
            "#### Physical DRAM Breakdown (`/proc/<pid>/smaps_rollup`, Pss excluding SwapPss)",
            "",
            "| Process | Baseline Phys DRAM (SwapPss) | Current Phys DRAM (SwapPss) |",
            "|---|---:|---:|",
        ]
        order = [
            ("system_server", "system_server"),
            ("com.android.systemui", "com.android.systemui"),
            ("launcher", "launcher"),
            ("ime", "ime"),
            ("shell_plus_ime", "shell + ime"),
            ("gms_total", "gms_total"),
            ("carnot-memd", "carnot-memd"),
        ]
        def _fmt_pd(d, key):
            if not d or key not in d:
                return "n/a"
            e = d[key]
            return f"{e['dram_pss_mb']} MB ({e['swap_pss_mb']} MB swap)"
        for key, label in order:
            lines.append(f"| `{label}` | {_fmt_pd(base_pd, key)} | {_fmt_pd(cur_pd, key)} |")
    return "\n".join(lines) + "\n"


def main():
    ap = argparse.ArgumentParser(description="CarnotOS Multi-Metric Scorecard")
    ap.add_argument("--baseline", required=True)
    ap.add_argument("--current", required=True)
    ap.add_argument("--ledger", help="Optional JSONL ledger to append this round")
    ap.add_argument("--round-note", default="", help="Short note describing the optimization hypothesis")
    args = ap.parse_args()

    sc = score_run(load(args.baseline), load(args.current))
    if args.round_note:
        sc["note"] = args.round_note
    print(render_table(sc))

    if args.ledger:
        os.makedirs(os.path.dirname(os.path.abspath(args.ledger)), exist_ok=True)
        with open(args.ledger, "a") as f:
            f.write(json.dumps(sc) + "\n")
        print(f"[scorecard] Appended round to {args.ledger}")


if __name__ == "__main__":
    main()
