#!/usr/bin/env python3
"""
CarnotOS Kestrel - 6-Stage Stress & Torture Test Metrics Evaluator

Pure Python 3 stdlib CLI used by bench/carnot_stress_test.sh to:
  - Parse Linux procfs (/proc/meminfo, /proc/<pid>/smaps_rollup, /proc/stat,
    /proc/<pid>/stat, /sys/block/zram0/mm_stat, /proc/pressure/memory)
  - Parse Android dumpsys gfxinfo (HWUI frames + Android 15 view counts),
    dumpsys SurfaceFlinger --latency (CPU-Canvas BLAST frame pacing),
    dumpsys meminfo detail (Private_Dirty + SwapPss, Dalvik Alloc, Local Binders),
    uiautomator EditText bounds, and exact CarnotIME window/key coordinates
  - Compute exact p50/p95/p99 percentiles across Stage 2/3/4/5 traces
  - Evaluate all 6 Stage PASS/FAIL hard release gates (never fake-passing on 0 frames or -1 views)
  - Emit machine-readable stress_summary.json and zero-em-dash stress_scorecard.md
  - Run built-in --self-test covering positive and negative fault-injection cases
"""

from __future__ import annotations

import argparse
import json
import math
import re
import sys
from datetime import datetime, timezone
from pathlib import Path
from typing import Dict, List, Tuple


INT64_MAX = 9223372036854775807


def percentile(values: List[float], pct: float) -> float:
    if not values:
        return 0.0
    s = sorted(values)
    if len(s) == 1:
        return float(s[0])
    rank = (pct / 100.0) * (len(s) - 1)
    lo = int(math.floor(rank))
    hi = int(math.ceil(rank))
    if lo == hi:
        return float(s[lo])
    frac = rank - lo
    return float(s[lo] + (s[hi] - s[lo]) * frac)


def parse_smaps_rollup(raw: str) -> Dict[str, float]:
    out = {
        "pss_kb": 0.0,
        "swappss_kb": 0.0,
        "priv_dirty_kb": 0.0,
        "priv_clean_kb": 0.0,
        "anon_kb": 0.0,
        "rss_kb": 0.0,
    }
    mapping = {
        "Pss:": "pss_kb",
        "SwapPss:": "swappss_kb",
        "Private_Dirty:": "priv_dirty_kb",
        "Private_Clean:": "priv_clean_kb",
        "Anonymous:": "anon_kb",
        "Rss:": "rss_kb",
    }
    for line in raw.splitlines():
        parts = line.split()
        if len(parts) >= 2 and parts[0] in mapping:
            try:
                out[mapping[parts[0]]] = float(parts[1])
            except ValueError:
                pass
    out["phys_mib"] = round(out["pss_kb"] / 1024.0, 2)
    out["swap_mib"] = round(out["swappss_kb"] / 1024.0, 2)
    out["total_pss_mib"] = round((out["pss_kb"] + out["swappss_kb"]) / 1024.0, 2)
    out["priv_dirty_mib"] = round(out["priv_dirty_kb"] / 1024.0, 2)
    out["priv_clean_mib"] = round(out["priv_clean_kb"] / 1024.0, 2)
    out["dirty_plus_swap_mib"] = round((out["priv_dirty_kb"] + out["swappss_kb"]) / 1024.0, 2)
    return out


def parse_meminfo(raw: str) -> Dict[str, float]:
    kb: Dict[str, int] = {}
    for line in raw.splitlines():
        m = re.match(r"^(\S+):\s+(\d+)\s*kB", line)
        if m:
            kb[m.group(1)] = int(m.group(2))
    return {
        "mem_total_mib": round(kb.get("MemTotal", 0) / 1024.0, 2),
        "mem_avail_mib": round(kb.get("MemAvailable", 0) / 1024.0, 2),
        "slab_mib": round(kb.get("Slab", 0) / 1024.0, 2),
        "sunreclaim_mib": round(kb.get("SUnreclaim", 0) / 1024.0, 2),
        "pagetables_mib": round(kb.get("PageTables", 0) / 1024.0, 2),
        "kernelstack_mib": round(kb.get("KernelStack", 0) / 1024.0, 2),
    }


def parse_dumpsys_meminfo_detail(raw: str) -> Dict[str, object]:
    """Parse Android 15 `dumpsys meminfo <pkg>` rows + Objects table."""
    out: Dict[str, object] = {
        "native_pss_mib": 0.0,
        "native_priv_dirty_mib": 0.0,
        "native_swappss_mib": 0.0,
        "native_dirty_plus_swap_mib": 0.0,
        "native_heap_alloc_mib": 0.0,
        "dalvik_pss_mib": 0.0,
        "dalvik_priv_dirty_mib": 0.0,
        "dalvik_swappss_mib": 0.0,
        "dalvik_heap_alloc_mib": 0.0,
        "total_pss_mib": 0.0,
        "total_priv_dirty_mib": 0.0,
        "total_priv_clean_mib": 0.0,
        "total_swappss_mib": 0.0,
        "total_dirty_plus_swap_mib": 0.0,
        "views": -1,
        "view_roots": -1,
        "local_binders": -1,
        "proxy_binders": -1,
        "activities": -1,
    }

    def row_nums(label: str) -> List[int]:
        m = re.search(rf"^\s*{re.escape(label)}\s+([\d\s]+)$", raw, re.MULTILINE)
        if not m:
            return []
        return [int(x) for x in m.group(1).split()]

    nat = row_nums("Native Heap")
    if len(nat) >= 4:
        out["native_pss_mib"] = round(nat[0] / 1024.0, 2)
        out["native_priv_dirty_mib"] = round(nat[1] / 1024.0, 2)
        out["native_swappss_mib"] = round(nat[3] / 1024.0, 2)
        out["native_dirty_plus_swap_mib"] = round((nat[1] + nat[3]) / 1024.0, 2)
        if len(nat) >= 7:
            out["native_heap_alloc_mib"] = round(nat[6] / 1024.0, 2)

    dal = row_nums("Dalvik Heap")
    if len(dal) >= 4:
        out["dalvik_pss_mib"] = round(dal[0] / 1024.0, 2)
        out["dalvik_priv_dirty_mib"] = round(dal[1] / 1024.0, 2)
        out["dalvik_swappss_mib"] = round(dal[3] / 1024.0, 2)
        if len(dal) >= 7:
            out["dalvik_heap_alloc_mib"] = round(dal[6] / 1024.0, 2)

    tot = row_nums("TOTAL")
    if len(tot) >= 4:
        out["total_pss_mib"] = round((tot[0] + tot[3]) / 1024.0, 2)
        out["total_priv_dirty_mib"] = round(tot[1] / 1024.0, 2)
        out["total_priv_clean_mib"] = round(tot[2] / 1024.0, 2)
        out["total_swappss_mib"] = round(tot[3] / 1024.0, 2)
        out["total_dirty_plus_swap_mib"] = round((tot[1] + tot[3]) / 1024.0, 2)

    obj_patterns = [
        (r"\bViews\s*:\s*(\d+)", "views"),
        (r"\bViewRootImpl\s*:\s*(\d+)", "view_roots"),
        (r"\bLocal Binders\s*:\s*(\d+)", "local_binders"),
        (r"\bProxy Binders\s*:\s*(\d+)", "proxy_binders"),
        (r"\bActivities\s*:\s*(\d+)", "activities"),
    ]
    for pat, key in obj_patterns:
        m = re.search(pat, raw)
        if m:
            out[key] = int(m.group(1))
    return out


def parse_dumpsys_native_heap_mib(raw: str) -> float:
    return float(parse_dumpsys_meminfo_detail(raw)["native_pss_mib"])


def parse_zram_mm_stat(raw: str) -> Dict[str, float]:
    cols = raw.strip().split()
    if len(cols) < 3:
        return {"orig_mib": 0.0, "compr_mib": 0.0, "mem_used_mib": 0.0, "raw_ratio": 0.0, "eff_ratio": 0.0}
    orig = float(cols[0])
    compr = float(cols[1])
    mem_used = float(cols[2])
    return {
        "orig_mib": round(orig / (1024.0 * 1024.0), 2),
        "compr_mib": round(compr / (1024.0 * 1024.0), 2),
        "mem_used_mib": round(mem_used / (1024.0 * 1024.0), 2),
        "raw_ratio": round(orig / compr, 2) if compr > 0 else 0.0,
        "eff_ratio": round(orig / mem_used, 2) if mem_used > 0 else 0.0,
    }


def parse_gfxinfo(raw: str) -> Dict[str, float]:
    out = {
        "total_frames": 0,
        "janky_frames": 0,
        "jank_pct": 0.0,
        "p50_ms": 0.0,
        "p90_ms": 0.0,
        "p95_ms": 0.0,
        "p99_ms": 0.0,
        "views": -1,
        "view_roots": -1,
    }
    m_tot = re.search(r"Total frames rendered:\s*(\d+)", raw)
    if m_tot:
        out["total_frames"] = int(m_tot.group(1))
    m_jank = re.search(r"Janky frames:\s*(\d+)\s*\(([\d.]+)%\)", raw)
    if m_jank:
        out["janky_frames"] = int(m_jank.group(1))
        out["jank_pct"] = float(m_jank.group(2))
    for pct, key in [("50th", "p50_ms"), ("90th", "p90_ms"), ("95th", "p95_ms"), ("99th", "p99_ms")]:
        mp = re.search(rf"{pct} percentile:\s*(\d+)ms", raw)
        if mp:
            out[key] = float(mp.group(1))
    # Android 15 prints aligned labels: "Total ViewRootImpl   : 1" / "Total attached Views : 33"
    mr = re.search(r"Total\s+ViewRootImpl\s*:\s*(\d+)", raw)
    mv = re.search(r"Total(?:\s+attached)?\s+Views\s*:\s*(\d+)", raw)
    if mr:
        out["view_roots"] = int(mr.group(1))
    if mv:
        out["views"] = int(mv.group(1))
    return out


def parse_sf_latency(raw: str, min_actual_ns: int = 0) -> Dict[str, object]:
    """
    Parse one `dumpsys SurfaceFlinger --latency <layer>` block.
    Measures real frame intervals for CPU-Canvas (hardwareAccelerated=false) and
    HWUI BLAST layers alike, filtering idle gaps between separate swipes.
    """
    lines = [ln.strip() for ln in raw.splitlines() if ln.strip()]
    refresh_ns = 16666666
    start_idx = 0
    if lines:
        try:
            cand = int(lines[0].split()[0])
            if 1_000_000 <= cand <= 100_000_000 and len(lines[0].split()) == 1:
                refresh_ns = cand
                start_idx = 1
        except ValueError:
            pass

    refresh_ms = refresh_ns / 1e6
    jank_thresh_ms = 1.5 * refresh_ms

    rows: List[Tuple[int, int, int]] = []
    max_actual = 0
    for ln in lines[start_idx:]:
        cols = ln.split()
        if len(cols) != 3:
            continue
        try:
            desired, actual, ready = int(cols[0]), int(cols[1]), int(cols[2])
        except ValueError:
            continue
        if actual <= 0 or actual >= INT64_MAX:
            continue
        if desired <= 0 or desired >= INT64_MAX:
            continue
        if actual > max_actual:
            max_actual = actual
        if actual <= min_actual_ns:
            continue
        rows.append((desired, actual, ready))

    rows.sort(key=lambda r: r[1])
    frame_times_ms: List[float] = []
    janky_frames = 0

    for i in range(1, len(rows)):
        prev_des, prev_act, _ = rows[i - 1]
        cur_des, cur_act, _ = rows[i]
        dt_act_ms = (cur_act - prev_act) / 1e6
        dt_des_ms = (cur_des - prev_des) / 1e6
        # Skip duplicate timestamps and idle gaps between distinct swipes
        if dt_act_ms < 1.0:
            continue
        if dt_des_ms > 150.0:
            continue
        frame_times_ms.append(round(dt_act_ms, 2))
        if dt_act_ms > jank_thresh_ms:
            janky_frames += 1

    total_frames = len(frame_times_ms)
    jank_pct = round(100.0 * janky_frames / total_frames, 2) if total_frames > 0 else 0.0
    return {
        "total_frames": total_frames,
        "janky_frames": janky_frames,
        "jank_pct": jank_pct,
        "p50_ms": round(percentile(frame_times_ms, 50), 1),
        "p90_ms": round(percentile(frame_times_ms, 90), 1),
        "p95_ms": round(percentile(frame_times_ms, 95), 1),
        "p99_ms": round(percentile(frame_times_ms, 99), 1),
        "refresh_ms": round(refresh_ms, 2),
        "max_actual_ns": max_actual,
    }


def parse_sf_latency_multi(raw: str, min_actual_ns: int = 0) -> Dict[str, object]:
    """
    Parse a file containing one or more `=== LAYER: <name> ===` sections
    from `dumpsys SurfaceFlinger --latency` and return the richest layer's stats.
    """
    if "=== LAYER:" not in raw:
        res = parse_sf_latency(raw, min_actual_ns=min_actual_ns)
        res["layer"] = ""
        return res

    best: Dict[str, object] = {
        "total_frames": 0,
        "janky_frames": 0,
        "jank_pct": 0.0,
        "p50_ms": 0.0,
        "p90_ms": 0.0,
        "p95_ms": 0.0,
        "p99_ms": 0.0,
        "refresh_ms": 16.67,
        "max_actual_ns": 0,
        "layer": "",
    }
    max_seen_ns = 0
    sections = re.split(r"^=== LAYER:\s*(.*?)\s*===$", raw, flags=re.MULTILINE)
    # sections: [preamble, name1, body1, name2, body2, ...]
    for i in range(1, len(sections) - 1, 2):
        layer_name = sections[i].strip()
        body = sections[i + 1]
        cur = parse_sf_latency(body, min_actual_ns=min_actual_ns)
        if int(cur["max_actual_ns"]) > max_seen_ns:
            max_seen_ns = int(cur["max_actual_ns"])
        if int(cur["total_frames"]) > int(best["total_frames"]):
            best = dict(cur)
            best["layer"] = layer_name
    if int(best["max_actual_ns"]) < max_seen_ns:
        best["max_actual_ns"] = max_seen_ns
    return best


def parse_proc_stat_cpu(stat1: str, stat2: str, pidstat1: str, pidstat2: str,
                        elapsed_sec: float, clk_tck: int = 100) -> Dict[str, float]:
    def cpu_totals(text: str) -> Tuple[int, int]:
        for line in text.splitlines():
            if line.startswith("cpu "):
                vals = [int(x) for x in line.split()[1:]]
                idle = vals[3] + (vals[4] if len(vals) > 4 else 0)
                return sum(vals), idle
        return 0, 0

    def pid_jiffies(text: str) -> int:
        rp = text.rfind(")")
        if rp == -1:
            return 0
        fields = text[rp + 2:].split()
        if len(fields) < 13:
            return 0
        return int(fields[11]) + int(fields[12])

    t1, i1 = cpu_totals(stat1)
    t2, i2 = cpu_totals(stat2)
    dt = max(1, t2 - t1)
    di = max(0, i2 - i1)
    sys_busy_pct = round(100.0 * (dt - di) / dt, 2)

    pj1 = pid_jiffies(pidstat1)
    pj2 = pid_jiffies(pidstat2)
    dj = max(0, pj2 - pj1)
    denom = max(0.1, elapsed_sec * clk_tck)
    proc_cpu_pct = round(100.0 * dj / denom, 2)
    return {
        "sys_busy_pct": sys_busy_pct,
        "proc_cpu_pct": proc_cpu_pct,
        "proc_jiffies_delta": dj,
    }


def parse_proc_nice(pidstat: str) -> int:
    rp = pidstat.rfind(")")
    if rp == -1:
        return 0
    fields = pidstat[rp + 2:].split()
    if len(fields) < 17:
        return 0
    try:
        return int(fields[16])
    except ValueError:
        return 0


def find_edittext_center(xml_text: str, screen_w: int, screen_h: int) -> Tuple[int, int]:
    for m in re.finditer(
        r'class="android\.widget\.EditText"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',
        xml_text,
    ):
        x1, y1, x2, y2 = int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4))
        if x2 > x1 and y2 > y1:
            return (x1 + x2) // 2, (y1 + y2) // 2
    return int(screen_w * 0.50), int(screen_h * 0.24)


def find_ime_bounds(dumpsys_win: str, screen_w: int, screen_h: int) -> Tuple[int, int, int, int]:
    """Locate the real InputMethod window frame (ignoring wallpaper references)."""
    blocks = dumpsys_win.split("Window #") if "Window #" in dumpsys_win else [dumpsys_win]
    for blk in blocks:
        first_line = blk.splitlines()[0] if blk.splitlines() else ""
        if not re.search(r"Window\{[^\n]*\bInputMethod\}", first_line):
            continue
        m = re.search(r"Frames:[^\n]*\bframe=\[(\d+),(\d+)\]\[(\d+),(\d+)\]", blk)
        if not m:
            m = re.search(r"\bmFrame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]", blk)
        if m:
            l, t, r, b = int(m.group(1)), int(m.group(2)), int(m.group(3)), int(m.group(4))
            if r > l and b > t and (b - t) >= 120:
                return l, t, r, b
    return 0, int(screen_h * 0.62), screen_w, screen_h


def find_nav_bar_top(dumpsys_win: str, screen_h: int, dpi: int = 440) -> int:
    """Locate the bottom NavigationBar top Y coordinate so IME taps never hit Android Back."""
    blocks = dumpsys_win.split("Window #") if "Window #" in dumpsys_win else [dumpsys_win]
    for blk in blocks:
        first_line = blk.splitlines()[0] if blk.splitlines() else ""
        if not re.search(r"Window\{[^\n]*NavigationBar", first_line):
            continue
        if "isOnScreen=false" in blk:
            continue
        m = re.search(r"Frames:[^\n]*\bframe=\[(\d+),(\d+)\]\[(\d+),(\d+)\]", blk)
        if not m:
            m = re.search(r"\bmFrame=\[(\d+),(\d+)\]\[(\d+),(\d+)\]", blk)
        if m:
            t, b = int(m.group(2)), int(m.group(4))
            if t > screen_h // 2 and b >= screen_h - 4:
                return t
    density = max(1.0, dpi / 160.0)
    return screen_h - int(round(48.0 * density))


def calc_ime_coords(dumpsys_win: str, screen_w: int, screen_h: int, dpi: int = 440) -> Dict[str, int]:
    """
    Compute exact CarnotIME key coordinates using CarnotImeService's geometry
    (272dp key area + 24dp topPad + 5 rows, clamped strictly above NavigationBar).
    """
    ime_l, ime_t, ime_r, ime_b = find_ime_bounds(dumpsys_win, screen_w, screen_h)
    ime_w = max(100, ime_r - ime_l)
    ime_h = max(120, ime_b - ime_t)
    nav_top = find_nav_bar_top(dumpsys_win, screen_h, dpi)
    density = max(1.0, dpi / 160.0)

    key_area_h = min(ime_h, int(round(272.0 * density)))
    top_pad = int(round(24.0 * density))
    body_h = max(100, key_area_h - top_pad)
    row_h = body_h / 5.0

    # Clamp bottom key row strictly above Android NavigationBar
    bot_y = min(ime_t + top_pad + int(round(4.5 * row_h)), nav_top - 16)
    cell_y1 = ime_t + top_pad + int(round(0.5 * row_h))
    cell_y2 = ime_t + top_pad + int(round(1.5 * row_h))

    return {
        "ime_l": ime_l,
        "ime_t": ime_t,
        "ime_r": ime_r,
        "ime_b": ime_b,
        "nav_top": nav_top,
        "emoji_x": ime_l + int(round(ime_w * 0.204)),
        "abc_x": ime_l + int(round(ime_w * 0.076)),
        "bot_y": bot_y,
        "cell_x1": ime_l + int(round(ime_w * 0.25)),
        "cell_x2": ime_l + int(round(ime_w * 0.55)),
        "cell_y1": cell_y1,
        "cell_y2": cell_y2,
        "sp_x1": ime_l + int(round(ime_w * 0.42)),
        "sp_x2": ime_l + int(round(ime_w * 0.68)),
    }


def make_gate(name: str, passed: bool, actual: str, threshold: str) -> Dict[str, object]:
    return {
        "gate": name,
        "passed": bool(passed),
        "actual": actual,
        "threshold": threshold,
    }


def evaluate_all(data: dict, mode: str) -> dict:
    stages_out = {}
    all_gates: List[dict] = []

    # --- Stage 1: Extreme RAM Cliff Survival ---
    if "stage1" in data and data["stage1"].get("ran"):
        s1 = data["stage1"]
        tiers = s1.get("tiers", [])
        gates = []
        fg_crashes = int(s1.get("fg_crashes", 0))
        anrs = int(s1.get("anrs", 0))
        core_surv_ok = all(
            t.get("launcher_alive") and t.get("ime_alive") and t.get("memd_pid_unchanged")
            for t in tiers
        ) and len(tiers) > 0
        gates.append(make_gate("s1_zero_fg_crashes", fg_crashes == 0, str(fg_crashes), "== 0"))
        gates.append(make_gate("s1_zero_anrs", anrs == 0, str(anrs), "== 0"))
        gates.append(make_gate("s1_core_survival_100pct", core_surv_ok,
                               f"{sum(1 for t in tiers if t.get('launcher_alive') and t.get('ime_alive') and t.get('memd_pid_unchanged'))}/{len(tiers)} tiers",
                               "100% tiers (Launcher+IME+memd PID)"))

        for t in tiers:
            label = t.get("label", "tier")
            carnot_warm = int(t.get("carnot_warm_count", 0))
            carnot_total = int(t.get("carnot_total_count", 7))
            if "1.5" in label:
                min_warm = min(5, carnot_total)
                gates.append(make_gate(f"s1_{label}_warm_survival", carnot_warm >= min_warm,
                                       f"{carnot_warm}/{carnot_total}", f">= {min_warm}/{carnot_total}"))
            elif "1.12" in label:
                min_warm = min(4, carnot_total)
                gates.append(make_gate(f"s1_{label}_warm_survival", carnot_warm >= min_warm,
                                       f"{carnot_warm}/{carnot_total}", f">= {min_warm}/{carnot_total}"))
            zram_ratio = float(t.get("zram_raw_ratio", 0.0))
            zram_min = 4.0 if t.get("zram_recomp_avail") else 3.2
            gates.append(make_gate(f"s1_{label}_zram_ratio", zram_ratio >= zram_min,
                                   f"{zram_ratio:.2f}x", f">= {zram_min:.1f}x"))
            psi_rec = float(t.get("psi_recovery_sec", 99.0))
            psi_lim = 10.0 if "1.0" in label else 5.0
            gates.append(make_gate(f"s1_{label}_psi_recovery", psi_rec <= psi_lim,
                                   f"{psi_rec:.1f}s", f"<= {psi_lim:.1f}s"))

        stages_out["stage1"] = {"passed": all(g["passed"] for g in gates), "gates": gates, "raw": s1}
        all_gates.extend(gates)

    # --- Stage 2: Rapid App-Switch & Hot-Resume Storm ---
    if "stage2" in data and data["stage2"].get("ran"):
        s2 = data["stage2"]
        latencies = [float(x) for x in s2.get("latencies_ms", [])]
        p50 = round(percentile(latencies, 50), 1)
        p95 = round(percentile(latencies, 95), 1)
        p99 = round(percentile(latencies, 99), 1)
        cold_pct = float(s2.get("cold_relaunch_pct", 0.0))
        total_frames = int(s2.get("total_frames", 0))
        jank_pct = float(s2.get("jank_pct", 0.0))
        frame_p99 = float(s2.get("frame_p99_ms", 0.0))
        frame_src = str(s2.get("frame_source", "gfxinfo"))
        stalls = int(s2.get("freezer_stalls", 0))
        crashes = int(s2.get("crashes", 0))

        jank_actual = f"{jank_pct:.2f}% ({total_frames} frames, {frame_src})" if total_frames > 0 else "0 frames (NO DATA)"
        p99_actual = f"{frame_p99:.1f} ms ({total_frames} frames, {frame_src})" if total_frames > 0 else "0 frames (NO DATA)"

        gates = [
            make_gate("s2_resume_p50", len(latencies) > 0 and p50 <= 120.0, f"{p50} ms", "<= 120 ms"),
            make_gate("s2_resume_p95", len(latencies) > 0 and p95 <= 300.0, f"{p95} ms", "<= 300 ms"),
            make_gate("s2_resume_p99", len(latencies) > 0 and p99 <= 500.0, f"{p99} ms", "<= 500 ms"),
            make_gate("s2_cold_relaunch_pct", cold_pct <= 10.0, f"{cold_pct:.1f}%", "<= 10.0%"),
            make_gate("s2_jank_pct", total_frames > 0 and jank_pct <= 8.0, jank_actual, "<= 8.0% (>0 frames)"),
            make_gate("s2_frame_p99_ms", total_frames > 0 and frame_p99 <= 45.0, p99_actual, "<= 45 ms (>0 frames)"),
            make_gate("s2_zero_stalls_crashes", stalls == 0 and crashes == 0,
                      f"stalls={stalls}, crashes={crashes}", "0 stalls, 0 crashes"),
        ]
        s2_summary = dict(s2)
        s2_summary.update({"p50_ms": p50, "p95_ms": p95, "p99_ms": p99, "cycles": len(latencies)})
        s2_summary.pop("latencies_ms", None)
        stages_out["stage2"] = {"passed": all(g["passed"] for g in gates), "gates": gates, "raw": s2_summary}
        all_gates.extend(gates)

    # --- Stage 3: Concurrent Memory Spike + CPU/I/O Storm + Live Scroll ---
    if "stage3" in data and data["stage3"].get("ran"):
        s3 = data["stage3"]
        scroll_frames = int(s3.get("scroll_total_frames", 0))
        frame_p99 = float(s3.get("scroll_p99_ms", 0.0))
        jank_pct = float(s3.get("scroll_jank_pct", 0.0))
        frame_src = str(s3.get("frame_source", "gfxinfo"))
        fg_boosted = int(s3.get("fg_boosted_threads", 0))
        fg_nice = int(s3.get("fg_nice", 0))
        bg_throttled = bool(s3.get("bg_throttled", False))
        oom_kills = int(s3.get("core_oom_kills", 0))
        crashes = int(s3.get("crashes", 0))

        p99_actual = f"{frame_p99:.1f} ms ({scroll_frames} frames, {frame_src})" if scroll_frames > 0 else "0 frames (NO DATA)"
        jank_actual = f"{jank_pct:.2f}% ({scroll_frames} frames, {frame_src})" if scroll_frames > 0 else "0 frames (NO DATA)"

        gates = [
            make_gate("s3_scroll_p99_ms", scroll_frames > 0 and frame_p99 <= 50.0, p99_actual, "<= 50 ms (>0 frames)"),
            make_gate("s3_scroll_jank_pct", scroll_frames > 0 and jank_pct <= 10.0, jank_actual, "<= 10.0% (>0 frames)"),
            make_gate("s3_compute_sched_fg", fg_boosted >= 2 and fg_nice <= -4,
                      f"fg_boosted={fg_boosted}, fg_nice={fg_nice}", "fg_boosted>=2 & fg_nice<=-4"),
            make_gate("s3_compute_sched_bg", bg_throttled,
                      "throttled" if bg_throttled else "unthrottled", "burner nice>=10 or bg_cores"),
            make_gate("s3_zero_core_oom_kills", oom_kills == 0 and crashes == 0,
                      f"oom_kills={oom_kills}, crashes={crashes}", "0 oom_kills, 0 crashes"),
        ]
        stages_out["stage3"] = {"passed": all(g["passed"] for g in gates), "gates": gates, "raw": s3}
        all_gates.extend(gates)

    # --- Stage 4: Keyboard & Input Torture Under Pressure ---
    if "stage4" in data and data["stage4"].get("ran"):
        s4 = data["stage4"]
        popups = [float(x) for x in s4.get("popup_ms", [])]
        p50 = round(percentile(popups, 50), 1)
        p95 = round(percentile(popups, 95), 1)
        pmax = round(max(popups), 1) if popups else 0.0
        pid_ok = bool(s4.get("ime_pid_unchanged", False))
        dropped = int(s4.get("dropped_taps", 0))
        active_mib = float(s4.get("ime_active_phys_mib", 0.0))
        hidden_mib = float(s4.get("ime_hidden_phys_mib", 0.0))
        hidden_dirty_mib = float(s4.get("ime_hidden_priv_dirty_mib", hidden_mib))
        crashes = int(s4.get("crashes", 0))
        ime_mem_ok = (0.0 < active_mib <= 16.0) and (0.0 < hidden_mib <= 16.0) and (0.0 < hidden_dirty_mib <= 8.0)
        gates = [
            make_gate("s4_ime_popup_p95", p95 <= 220.0 and len(popups) > 0, f"{p95} ms", "<= 220 ms"),
            make_gate("s4_ime_popup_max", pmax <= 400.0 and len(popups) > 0, f"{pmax} ms", "<= 400 ms"),
            make_gate("s4_ime_pid_unchanged", pid_ok and crashes == 0,
                      f"pid_unchanged={pid_ok}, crashes={crashes}", "unchanged & 0 crashes"),
            make_gate("s4_zero_dropped_taps", dropped == 0, str(dropped), "== 0"),
            make_gate("s4_ime_phys_dram", ime_mem_ok,
                      f"active={active_mib:.2f} MiB, hidden={hidden_mib:.2f} MiB (PrivDirty={hidden_dirty_mib:.2f} MiB)",
                      "active<=16, hidden<=16 (PrivDirty<=8 MiB)"),
        ]
        s4_summary = dict(s4)
        s4_summary.update({"p50_ms": p50, "p95_ms": p95, "max_ms": pmax})
        s4_summary.pop("popup_ms", None)
        stages_out["stage4"] = {"passed": all(g["passed"] for g in gates), "gates": gates, "raw": s4_summary}
        all_gates.extend(gates)

    # --- Stage 5: 40-Combo Theme x 64K Art Thrash & Leak Gate ---
    if "stage5" in data and data["stage5"].get("ran"):
        s5 = data["stage5"]
        crashes = int(s5.get("crashes", 0))
        recycled_err = int(s5.get("recycled_bitmap_errors", 0))

        # True leak gate: Private_Dirty + SwapPss (ignores clean file-mmap Private_Clean page-ins)
        dirty_before = float(s5.get("launcher_dirty_swap_before_mib",
                                    s5.get("launcher_total_pss_before_mib", 0.0)))
        dirty_after = float(s5.get("launcher_dirty_swap_after_mib",
                                   s5.get("launcher_total_pss_after_mib", 0.0)))
        dirty_delta = round(dirty_after - dirty_before, 2)

        pss_before = float(s5.get("launcher_total_pss_before_mib", dirty_before))
        pss_after = float(s5.get("launcher_total_pss_after_mib", dirty_after))
        pss_delta = round(pss_after - pss_before, 2)

        nat_before = float(s5.get("launcher_native_before_mib", 0.0))
        nat_after = float(s5.get("launcher_native_after_mib", 0.0))
        nat_delta = round(nat_after - nat_before, 2)

        dal_before = float(s5.get("launcher_dalvik_alloc_before_mib", 0.0))
        dal_after = float(s5.get("launcher_dalvik_alloc_after_mib", 0.0))
        dal_delta = round(dal_after - dal_before, 2)

        bind_before = int(s5.get("local_binders_before", -1))
        bind_after = int(s5.get("local_binders_after", -1))
        bind_delta = bind_after - bind_before if (bind_before >= 0 and bind_after >= 0) else 999

        views_after = int(s5.get("views_after", -1))
        roots_after = int(s5.get("view_roots_after", -1))
        idle_cpu = float(s5.get("launcher_idle_cpu_pct", 0.0))

        bind_actual = (
            f"{bind_delta:+d} ({bind_before} -> {bind_after})"
            if (bind_before >= 0 and bind_after >= 0)
            else f"unavailable ({bind_before} -> {bind_after})"
        )

        gates = [
            make_gate("s5_zero_crashes_bitmap_err", crashes == 0 and recycled_err == 0,
                      f"crashes={crashes}, bitmap_err={recycled_err}", "0 crashes, 0 bitmap errors"),
            make_gate("s5_dirty_swap_leak_gate", dirty_delta < 2.0,
                      f"{dirty_delta:+.2f} MiB ({dirty_before:.2f} -> {dirty_after:.2f}; PSS {pss_delta:+.2f})",
                      "< +2.0 MiB (PrivDirty+SwapPss)"),
            make_gate("s5_native_leak_gate", nat_delta < 1.5,
                      f"{nat_delta:+.2f} MiB ({nat_before:.2f} -> {nat_after:.2f})", "< +1.5 MiB"),
            make_gate("s5_dalvik_alloc_gate", dal_delta < 1.0,
                      f"{dal_delta:+.2f} MiB ({dal_before:.2f} -> {dal_after:.2f})", "< +1.0 MiB"),
            make_gate("s5_local_binders_gate", bind_before >= 0 and bind_after >= 0 and bind_delta <= 10,
                      bind_actual, "<= +10 Local Binders"),
            make_gate("s5_view_count_clean", 0 < views_after <= 36 and 0 < roots_after <= 1,
                      f"views={views_after}, roots={roots_after}", "1..36 views, 1 root"),
            make_gate("s5_launcher_0fps_idle", idle_cpu < 0.5, f"{idle_cpu:.2f}%", "< 0.5%"),
        ]
        s5_summary = dict(s5)
        s5_summary.update({
            "dirty_swap_delta_mib": dirty_delta,
            "pss_delta_mib": pss_delta,
            "native_delta_mib": nat_delta,
            "dalvik_alloc_delta_mib": dal_delta,
            "local_binders_delta": bind_delta,
        })
        stages_out["stage5"] = {"passed": all(g["passed"] for g in gates), "gates": gates, "raw": s5_summary}
        all_gates.extend(gates)

    # --- Stage 6: Post-Torture Endurance & Recovery ---
    if "stage6" in data and data["stage6"].get("ran"):
        s6 = data["stage6"]
        memd_cpu = float(s6.get("memd_idle_cpu_pct", 99.0))
        memd_pid_ok = bool(s6.get("memd_pid_unchanged", False))
        idle_poll = int(s6.get("memd_idle_poll_ms", 0))
        avail_before = float(s6.get("mem_avail_before_mib", 1.0))
        avail_after = float(s6.get("mem_avail_after_mib", 0.0))
        rec_pct = round(100.0 * avail_after / max(1.0, avail_before), 1)
        zombies = int(s6.get("zombie_count", 0))
        # Per-stage isolated crashes for Stage 6 so Stage 1 crashes never double-fail Stage 6
        s6_crashes = int(s6.get("stage6_crashes", s6.get("total_crashes", 0)))
        s6_anrs = int(s6.get("stage6_anrs", s6.get("total_anrs", 0)))
        cum_crashes = int(s6.get("cumulative_crashes", s6_crashes))
        oops = int(s6.get("kernel_oops_count", 0))
        gates = [
            make_gate("s6_memd_idle_cpu", memd_cpu < 0.50, f"{memd_cpu:.2f}%", "< 0.50%"),
            make_gate("s6_memd_pid_and_poll", memd_pid_ok and idle_poll >= 15000,
                      f"pid_unchanged={memd_pid_ok}, idle_poll_ms={idle_poll}", "unchanged & >= 15000 ms"),
            make_gate("s6_mem_avail_recovery", rec_pct >= 95.0,
                      f"{rec_pct:.1f}% ({avail_after:.1f}/{avail_before:.1f} MiB)", ">= 95.0%"),
            make_gate("s6_zero_zombies", zombies == 0, str(zombies), "== 0"),
            make_gate("s6_zero_crashes_anrs_oops", s6_crashes == 0 and s6_anrs == 0 and oops == 0,
                      f"s6_crashes={s6_crashes} (run_total={cum_crashes}), anrs={s6_anrs}, oops={oops}",
                      "0 crashes, 0 ANRs, 0 oops"),
        ]
        s6_summary = dict(s6)
        s6_summary["mem_recovery_pct"] = rec_pct
        stages_out["stage6"] = {"passed": all(g["passed"] for g in gates), "gates": gates, "raw": s6_summary}
        all_gates.extend(gates)

    passed_count = sum(1 for g in all_gates if g["passed"])
    failed_count = len(all_gates) - passed_count
    overall_pass = (len(all_gates) > 0) and (failed_count == 0)

    return {
        "generated_utc": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "mode": mode,
        "meta": data.get("meta", {}),
        "overall_passed": overall_pass,
        "stages_passed": sum(1 for s in stages_out.values() if s["passed"]),
        "stages_total": len(stages_out),
        "gates_passed": passed_count,
        "gates_total": len(all_gates),
        "stages": stages_out,
    }


def render_scorecard_md(summary: dict) -> str:
    meta = summary.get("meta", {})
    verdict = "PASS" if summary["overall_passed"] else "FAIL"
    lines = [
        f"# CarnotOS Kestrel 6-Stage Stress & Torture Scorecard ({verdict})",
        "",
        f"- **Timestamp (UTC):** `{summary['generated_utc']}`",
        f"- **Mode:** `{summary['mode']}`",
        f"- **Device / Serial:** `{meta.get('serial', 'unknown')}` (`{meta.get('fingerprint', 'unknown')}`)",
        f"- **Kernel:** `{meta.get('uname', 'unknown')}`",
        f"- **Guest RAM / CPUs / Display:** `{meta.get('mem_total_mib', 0)} MiB` / `{meta.get('cpu_count', 0)} vCPU` / `{meta.get('screen_size', 'unknown')}`",
        f"- **Overall Result:** **`{verdict}`** (`{summary['stages_passed']}/{summary['stages_total']}` stages, `{summary['gates_passed']}/{summary['gates_total']}` hard gates passed)",
        "",
        "## Per-Stage Gate Matrix",
        "",
        "| Stage | Gate | Actual | Threshold | Result |",
        "|---|---|---:|---:|---|",
    ]
    for st_key, st_val in summary["stages"].items():
        for g in st_val["gates"]:
            res = "PASS" if g["passed"] else "**FAIL**"
            lines.append(f"| `{st_key}` | `{g['gate']}` | {g['actual']} | {g['threshold']} | {res} |")
    lines.append("")
    return "\n".join(lines)


def run_self_test() -> int:
    # 1. Parser unit tests (including real Android 15 formatting)
    smaps = parse_smaps_rollup(
        "Rss: 20480 kB\nPss: 10240 kB\nPrivate_Clean: 4096 kB\n"
        "Private_Dirty: 4096 kB\nSwapPss: 2048 kB\nAnonymous: 6144 kB\n"
    )
    assert smaps["phys_mib"] == 10.0 and smaps["swap_mib"] == 2.0
    assert smaps["total_pss_mib"] == 12.0 and smaps["dirty_plus_swap_mib"] == 6.0

    mi = parse_meminfo(
        "MemTotal: 2531992 kB\nMemAvailable: 1560000 kB\nSlab: 184320 kB\n"
        "SUnreclaim: 112640 kB\nPageTables: 43008 kB\nKernelStack: 20480 kB\n"
    )
    assert mi["mem_total_mib"] == 2472.65 and mi["pagetables_mib"] == 42.0

    mdet = parse_dumpsys_meminfo_detail(
        "  Native Heap     5995     5964        4     4202     6852    21040    12526     4101\n"
        "  Dalvik Heap     5633      720     4848       63     6796     2916     2187      729\n"
        "        TOTAL    28396     8664     8468     5212   124520    23956    14713     4830\n"
        " Objects\n"
        "               Views:       33         ViewRootImpl:        1\n"
        "       Local Binders:       23        Proxy Binders:       48\n"
    )
    assert mdet["total_dirty_plus_swap_mib"] == round((8664 + 5212) / 1024.0, 2)
    assert mdet["native_dirty_plus_swap_mib"] == round((5964 + 4202) / 1024.0, 2)
    assert mdet["dalvik_heap_alloc_mib"] == round(2187 / 1024.0, 2)
    assert mdet["local_binders"] == 23 and mdet["views"] == 33 and mdet["view_roots"] == 1

    zr = parse_zram_mm_stat("264019968 52803993 66004992 0 88694784 4495 0 525 1314")
    assert zr["raw_ratio"] == 5.0 and zr["eff_ratio"] == 4.0

    # Classic and Android 15 gfxinfo formats
    gx1 = parse_gfxinfo(
        "Total frames rendered: 120\nJanky frames: 4 (3.33%)\n"
        "50th percentile: 7ms\n90th percentile: 14ms\n95th percentile: 18ms\n99th percentile: 26ms\n"
        "Total ViewRootImpl: 1\nTotal Views: 32\n"
    )
    assert gx1["jank_pct"] == 3.33 and gx1["p99_ms"] == 26.0 and gx1["views"] == 32 and gx1["view_roots"] == 1

    gx15 = parse_gfxinfo(
        "Total ViewRootImpl   : 1\nTotal attached Views : 33\n"
        "Total RenderNode     : 41.51 kB (used) / 41.51 kB (capacity)\n"
    )
    assert gx15["views"] == 33 and gx15["view_roots"] == 1 and gx15["total_frames"] == 0

    # SurfaceFlinger --latency multi-layer parser (with idle gap + 1 jank frame + INT64_MAX skip)
    base = 10_000_000_000
    sf_lines = ["=== LAYER: empty_layer ===", "16666666", "=== LAYER: VRI[CarnotSettingsActivity]#12(BLAST Consumer)12 ===", "16666666"]
    t = base
    for idx in range(20):
        # 19 smooth 16.67ms frames, 1 janky 33.33ms frame at idx==10, plus 250ms idle gap at idx==15
        if idx == 15:
            t += 250_000_000
            sf_lines.append(f"{t}\t{t + 8_000_000}\t{t + 4_000_000}")
        else:
            step = 33_333_333 if idx == 10 else 16_666_667
            t += step
            sf_lines.append(f"{t}\t{t + 8_000_000}\t{t + 4_000_000}")
    sf_lines.append(f"{t + 16_666_667}\t{INT64_MAX}\t{t + 20_000_000}")
    sf_res = parse_sf_latency_multi("\n".join(sf_lines))
    assert sf_res["total_frames"] == 18, f"expected 18 active frames, got {sf_res}"
    assert sf_res["janky_frames"] == 1, f"expected 1 janky frame, got {sf_res}"
    assert 30.0 <= float(sf_res["p99_ms"]) <= 35.0, f"unexpected p99: {sf_res}"

    cpu = parse_proc_stat_cpu(
        "cpu  100 0 100 9800 0 0 0 0 0 0\n",
        "cpu  110 0 110 10780 0 0 0 0 0 0\n",
        "879 (carnot-memd) S 1 1 1 0 -1 0 0 0 0 0 10 20 0 0 30 10 1 0 100\n",
        "879 (carnot-memd) S 1 1 1 0 -1 0 0 0 0 0 11 21 0 0 30 10 1 0 100\n",
        10.0,
    )
    assert cpu["sys_busy_pct"] == 2.0 and cpu["proc_cpu_pct"] == 0.2

    ex, ey = find_edittext_center('<node class="android.widget.EditText" bounds="[44,480][1036,600]"/>', 1080, 2220)
    assert (ex, ey) == (540, 540)

    # Real Android 15 dumpsys window windows (with ImageWallpaper false-positive trap + NavigationBar)
    win15 = (
        "Window #7 Window{5da07c8 u0 InputMethod}:\n"
        "  Frames: parent=[0,66][1080,2220] display=[0,66][1080,2220] frame=[0,1351][1080,2220] last=[0,1351][1080,2220]\n"
        "  isOnScreen=true\n"
        "Window #10 Window{abc123 u0 NavigationBar0}:\n"
        "  Frames: parent=[0,0][1080,2220] display=[0,0][1080,2220] frame=[0,2088][1080,2220]\n"
        "  isOnScreen=true\n"
        "Window #22 Window{1f8f1e4 u0 com.android.systemui.wallpapers.ImageWallpaper}:\n"
        "  Frames: parent=[0,0][1080,2220] frame=[0,0][1999,2220]\n"
        "  mInputMethodWindow=Window{5da07c8 u0 InputMethod}\n"
    )
    assert find_ime_bounds(win15, 1080, 2220) == (0, 1351, 1080, 2220)
    coords = calc_ime_coords(win15, 1080, 2220, 440)
    assert coords["nav_top"] == 2088 and coords["bot_y"] < 2088 - 10, f"bot_y overlaps nav bar: {coords}"

    assert percentile([10, 20, 30, 40, 50], 50) == 30.0
    assert abs(percentile([10, 20, 30, 40, 100], 95) - 88.0) < 1e-9
    assert parse_proc_nice("879 (dex2oat_stress) R 1 1 1 0 -1 0 0 0 0 0 10 20 0 0 32 12 4 0 100") == 12
    assert parse_proc_nice("900 (carnot.launcher) S 1 1 1 0 -1 0 0 0 0 0 10 20 0 0 16 -4 4 0 100") == -4

    # 2. Positive 6/6 PASS evaluation
    good_data = {
        "meta": {"serial": "emulator-5554", "mem_total_mib": 2472.6, "cpu_count": 4, "screen_size": "1080x2220"},
        "stage1": {
            "ran": True, "fg_crashes": 0, "anrs": 0,
            "tiers": [
                {"label": "1.5GB", "launcher_alive": True, "ime_alive": True, "memd_pid_unchanged": True,
                 "carnot_warm_count": 5, "carnot_total_count": 7, "zram_raw_ratio": 4.8, "zram_recomp_avail": True, "psi_recovery_sec": 1.5},
                {"label": "1.12GB", "launcher_alive": True, "ime_alive": True, "memd_pid_unchanged": True,
                 "carnot_warm_count": 5, "carnot_total_count": 7, "zram_raw_ratio": 4.5, "zram_recomp_avail": True, "psi_recovery_sec": 2.5},
                {"label": "1.0GB", "launcher_alive": True, "ime_alive": True, "memd_pid_unchanged": True,
                 "carnot_warm_count": 4, "carnot_total_count": 7, "zram_raw_ratio": 4.2, "zram_recomp_avail": True, "psi_recovery_sec": 4.0},
            ],
        },
        "stage2": {"ran": True, "latencies_ms": [60, 75, 80, 95, 110, 140, 210], "cold_relaunch_pct": 4.0,
                   "total_frames": 140, "jank_pct": 3.2, "frame_p99_ms": 28.0, "frame_source": "gfxinfo+surfaceflinger",
                   "freezer_stalls": 0, "crashes": 0},
        "stage3": {"ran": True, "scroll_total_frames": 180, "scroll_p99_ms": 34.0, "scroll_jank_pct": 5.1,
                   "frame_source": "gfxinfo+surfaceflinger",
                   "fg_boosted_threads": 4, "fg_nice": -4, "bg_throttled": True, "core_oom_kills": 0, "crashes": 0},
        "stage4": {"ran": True, "popup_ms": [80, 95, 110, 145], "ime_pid_unchanged": True,
                   "dropped_taps": 0, "ime_active_phys_mib": 14.5, "ime_hidden_phys_mib": 14.8,
                   "ime_hidden_priv_dirty_mib": 6.2, "crashes": 0},
        "stage5": {"ran": True, "crashes": 0, "recycled_bitmap_errors": 0,
                   "launcher_dirty_swap_before_mib": 13.06, "launcher_dirty_swap_after_mib": 13.55,
                   "launcher_total_pss_before_mib": 19.06, "launcher_total_pss_after_mib": 28.04,
                   "launcher_native_before_mib": 9.08, "launcher_native_after_mib": 9.93,
                   "launcher_dalvik_alloc_before_mib": 2.13, "launcher_dalvik_alloc_after_mib": 2.14,
                   "local_binders_before": 19, "local_binders_after": 22,
                   "views_after": 33, "view_roots_after": 1, "launcher_idle_cpu_pct": 0.1},
        "stage6": {"ran": True, "memd_idle_cpu_pct": 0.25, "memd_pid_unchanged": True, "memd_idle_poll_ms": 15000,
                   "mem_avail_before_mib": 1500.0, "mem_avail_after_mib": 1465.0,
                   "zombie_count": 0, "stage6_crashes": 0, "cumulative_crashes": 0, "stage6_anrs": 0, "kernel_oops_count": 0},
    }
    res_good = evaluate_all(good_data, "full")
    assert res_good["overall_passed"] and res_good["stages_passed"] == 6, f"expected 6/6 pass: {res_good}"
    md = render_scorecard_md(res_good)
    assert "\u2014" not in md and "PASS" in md

    # 3. Negative fault-injection tests (including zero-frame fake-pass & -1 view traps!)
    bad = json.loads(json.dumps(good_data))
    bad["stage1"]["fg_crashes"] = 1
    bad["stage2"]["total_frames"] = 0
    bad["stage2"]["jank_pct"] = 0.0
    bad["stage2"]["frame_p99_ms"] = 0.0
    bad["stage3"]["scroll_total_frames"] = 0
    bad["stage3"]["scroll_p99_ms"] = 0.0
    bad["stage3"]["scroll_jank_pct"] = 0.0
    bad["stage4"]["ime_pid_unchanged"] = False
    bad["stage5"]["views_after"] = -1
    bad["stage5"]["local_binders_after"] = 74
    bad["stage6"]["zombie_count"] = 2
    res_bad = evaluate_all(bad, "full")
    assert not res_bad["overall_passed"] and res_bad["stages_passed"] == 0, f"expected 0/6 pass: {res_bad}"
    # Specifically assert zero-frame and -1-view and local-binder gates FAIL
    s2_gates = {g["gate"]: g["passed"] for g in res_bad["stages"]["stage2"]["gates"]}
    s3_gates = {g["gate"]: g["passed"] for g in res_bad["stages"]["stage3"]["gates"]}
    s5_gates = {g["gate"]: g["passed"] for g in res_bad["stages"]["stage5"]["gates"]}
    assert not s2_gates["s2_jank_pct"] and not s2_gates["s2_frame_p99_ms"]
    assert not s3_gates["s3_scroll_p99_ms"] and not s3_gates["s3_scroll_jank_pct"]
    assert not s5_gates["s5_view_count_clean"] and not s5_gates["s5_local_binders_gate"]

    # Also test Stage 1 1.5GB 4/7 fail + Stage 4 hidden PrivDirty > 8 MiB fail + Stage 5 leak rejection
    bad_leak = json.loads(json.dumps(good_data))
    bad_leak["stage1"]["tiers"][0]["carnot_warm_count"] = 4
    bad_leak["stage4"]["ime_hidden_priv_dirty_mib"] = 8.5
    bad_leak["stage5"]["launcher_dirty_swap_after_mib"] = 15.5
    bad_leak["stage5"]["launcher_dalvik_alloc_after_mib"] = 3.5
    res_leak = evaluate_all(bad_leak, "full")
    s1_lg = {g["gate"]: g["passed"] for g in res_leak["stages"]["stage1"]["gates"]}
    s4_lg = {g["gate"]: g["passed"] for g in res_leak["stages"]["stage4"]["gates"]}
    s5_lg = {g["gate"]: g["passed"] for g in res_leak["stages"]["stage5"]["gates"]}
    assert not s1_lg["s1_1.5GB_warm_survival"]
    assert not s4_lg["s4_ime_phys_dram"]
    assert not s5_lg["s5_dirty_swap_leak_gate"] and not s5_lg["s5_dalvik_alloc_gate"]

    print("[stress_metrics] SELF-TEST PASS (Android 15 parsers + SurfaceFlinger + IME coords + 6/6 positive + zero-frame/-1-view/binder/leak negative + 0 em dashes)")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description="CarnotOS 6-Stage Stress Test Metrics Engine")
    ap.add_argument("--self-test", action="store_true")
    sub = ap.add_subparsers(dest="cmd")

    p_sm = sub.add_parser("parse-smaps")
    p_sm.add_argument("file")

    p_mi = sub.add_parser("parse-meminfo")
    p_mi.add_argument("file")

    p_md = sub.add_parser("parse-meminfo-detail")
    p_md.add_argument("file")

    p_zr = sub.add_parser("parse-zram")
    p_zr.add_argument("line")

    p_gx = sub.add_parser("parse-gfxinfo")
    p_gx.add_argument("file")

    p_sf = sub.add_parser("parse-sf-latency")
    p_sf.add_argument("file")
    p_sf.add_argument("--min-ns", type=int, default=0)

    p_nh = sub.add_parser("parse-native-heap")
    p_nh.add_argument("file")

    p_ni = sub.add_parser("parse-nice")
    p_ni.add_argument("file")

    p_cpu = sub.add_parser("parse-proc-cpu")
    p_cpu.add_argument("stat1")
    p_cpu.add_argument("stat2")
    p_cpu.add_argument("pidstat1")
    p_cpu.add_argument("pidstat2")
    p_cpu.add_argument("elapsed_sec", type=float)

    p_et = sub.add_parser("find-edittext")
    p_et.add_argument("xml_file")
    p_et.add_argument("screen_w", type=int)
    p_et.add_argument("screen_h", type=int)

    p_ib = sub.add_parser("find-ime-bounds")
    p_ib.add_argument("win_file")
    p_ib.add_argument("screen_w", type=int)
    p_ib.add_argument("screen_h", type=int)

    p_ic = sub.add_parser("calc-ime-coords")
    p_ic.add_argument("win_file")
    p_ic.add_argument("screen_w", type=int)
    p_ic.add_argument("screen_h", type=int)
    p_ic.add_argument("dpi", type=int)

    p_ev = sub.add_parser("evaluate")
    p_ev.add_argument("--input-json", required=True)
    p_ev.add_argument("--mode", default="full")
    p_ev.add_argument("--out-json", required=True)
    p_ev.add_argument("--out-md", required=True)
    p_ev.add_argument("--strict", action="store_true")

    args = ap.parse_args()
    if args.self_test:
        return run_self_test()

    if args.cmd == "parse-smaps":
        print(json.dumps(parse_smaps_rollup(Path(args.file).read_text(errors="replace"))))
    elif args.cmd == "parse-meminfo":
        print(json.dumps(parse_meminfo(Path(args.file).read_text(errors="replace"))))
    elif args.cmd == "parse-meminfo-detail":
        print(json.dumps(parse_dumpsys_meminfo_detail(Path(args.file).read_text(errors="replace"))))
    elif args.cmd == "parse-zram":
        print(json.dumps(parse_zram_mm_stat(args.line)))
    elif args.cmd == "parse-gfxinfo":
        print(json.dumps(parse_gfxinfo(Path(args.file).read_text(errors="replace"))))
    elif args.cmd == "parse-sf-latency":
        print(json.dumps(parse_sf_latency_multi(Path(args.file).read_text(errors="replace"), min_actual_ns=args.min_ns)))
    elif args.cmd == "parse-native-heap":
        print(parse_dumpsys_native_heap_mib(Path(args.file).read_text(errors="replace")))
    elif args.cmd == "parse-nice":
        print(parse_proc_nice(Path(args.file).read_text(errors="replace")))
    elif args.cmd == "parse-proc-cpu":
        print(json.dumps(parse_proc_stat_cpu(
            Path(args.stat1).read_text(errors="replace"),
            Path(args.stat2).read_text(errors="replace"),
            Path(args.pidstat1).read_text(errors="replace"),
            Path(args.pidstat2).read_text(errors="replace"),
            args.elapsed_sec,
        )))
    elif args.cmd == "find-edittext":
        x, y = find_edittext_center(Path(args.xml_file).read_text(errors="replace"), args.screen_w, args.screen_h)
        print(f"{x} {y}")
    elif args.cmd == "find-ime-bounds":
        l, t, r, b = find_ime_bounds(Path(args.win_file).read_text(errors="replace"), args.screen_w, args.screen_h)
        print(f"{l} {t} {r} {b}")
    elif args.cmd == "calc-ime-coords":
        print(json.dumps(calc_ime_coords(Path(args.win_file).read_text(errors="replace"), args.screen_w, args.screen_h, args.dpi)))
    elif args.cmd == "evaluate":
        raw = json.loads(Path(args.input_json).read_text(encoding="utf-8"))
        summary = evaluate_all(raw, args.mode)
        md = render_scorecard_md(summary)
        Path(args.out_json).write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
        Path(args.out_md).write_text(md, encoding="utf-8")
        print(md)
        if args.strict and not summary["overall_passed"]:
            return 1
    else:
        ap.print_help()
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
