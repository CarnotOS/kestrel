#!/usr/bin/env python3
"""
CarnotOS Kestrel — Multi-Metric Recursive Optimization Scorecard & Ledger

Evaluates every optimization round against Stock Android 15 across 8 real
hardware metrics, computes per-metric speedup/reduction multipliers (targeting
2x-10x toward the physical Carnot limit), and maintains an auditable ledger.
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


def score_run(stock: dict, cand: dict) -> dict:
    s_pm, c_pm = stock["idle"]["proc_meminfo_mb"], cand["idle"]["proc_meminfo_mb"]
    s_ds, c_ds = stock["idle"]["dumpsys_meminfo"]["summary_mb"], cand["idle"]["dumpsys_meminfo"]["summary_mb"]
    s_kr, c_kr = stock["idle"]["dumpsys_meminfo"]["key_resident_mb"], cand["idle"]["dumpsys_meminfo"]["key_resident_mb"]
    s_wl, c_wl = extract_clean_scroll_metrics(stock), extract_clean_scroll_metrics(cand)

    s_shell_ime = round(s_kr["launcher"] + s_kr["ime_keyboard"], 2)
    c_shell_ime = round(c_kr["launcher"] + c_kr["ime_keyboard"], 2)

    s_zram_phys = stock.get("post_stress", stock["idle"])["zram"].get("mem_used_total_mb", 0.0)
    c_zram_phys = cand.get("post_stress", cand["idle"])["zram"].get("mem_used_total_mb", 0.0)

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
        "metrics": scored,
    }


def render_table(sc: dict) -> str:
    lines = [
        f"### Scorecard: `{sc['label']}` vs `{sc['baseline']}`  |  **Carnot Efficiency Index: `{sc['carnot_efficiency_index']}x`** (Warm Survival: `{sc['survival_pct']}%`)",
        "",
        "| Metric | Stock Baseline | Current | Factor (vs Stock) |",
        "|---|---:|---:|---:|",
    ]
    for m in sc["metrics"]:
        mult_s = f"**{m['multiplier']}x**" if m["multiplier"] is not None else "n/a"
        lines.append(f"| {m['metric']} | {m['stock']} | {m['current']} | {mult_s} |")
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
