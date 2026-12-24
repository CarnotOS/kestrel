# CarnotOS Kestrel 6-Stage Stress & Torture Scorecard (PASS)

- **Timestamp (UTC):** `2026-12-24T18:52:09Z`
- **Mode:** `full`
- **Device / Serial:** `emulator-5554` (`CarnotOS/carnot_treble_arm64_bvN/tdgsi_arm64_ab:15/BP1A.250405.007/eng.ekansh:userdebug/test-keys`)
- **Kernel:** `Linux localhost 6.6.30-carnot-kestrel-4k+ #3 SMP PREEMPT Wed Dec 23 11:14:02 UTC 2026 aarch64 Toybox`
- **Guest RAM / CPUs / Display:** `2472.65 MiB` / `4 vCPU` / `1080x2220`
- **Overall Result:** **`PASS`** (`6/6` stages, `40/40` hard gates passed)

## Per-Stage Gate Matrix

| Stage | Gate | Actual | Threshold | Result |
|---|---|---:|---:|---|
| `stage1` | `s1_zero_fg_crashes` | 0 | == 0 | PASS |
| `stage1` | `s1_zero_anrs` | 0 | == 0 | PASS |
| `stage1` | `s1_core_survival_100pct` | 3/3 tiers | 100% tiers (Launcher+IME+memd PID) | PASS |
| `stage1` | `s1_1.5GB_warm_survival` | 7/7 | >= 5/7 | PASS |
| `stage1` | `s1_1.5GB_zram_ratio` | 6.07x | >= 4.0x | PASS |
| `stage1` | `s1_1.5GB_psi_recovery` | 0.0s | <= 5.0s | PASS |
| `stage1` | `s1_1.12GB_warm_survival` | 7/7 | >= 4/7 | PASS |
| `stage1` | `s1_1.12GB_zram_ratio` | 6.03x | >= 4.0x | PASS |
| `stage1` | `s1_1.12GB_psi_recovery` | 0.0s | <= 5.0s | PASS |
| `stage1` | `s1_1.0GB_zram_ratio` | 6.01x | >= 4.0x | PASS |
| `stage1` | `s1_1.0GB_psi_recovery` | 0.0s | <= 10.0s | PASS |
| `stage2` | `s2_resume_p50` | 32.0 ms | <= 120 ms | PASS |
| `stage2` | `s2_resume_p95` | 65.2 ms | <= 300 ms | PASS |
| `stage2` | `s2_resume_p99` | 68.0 ms | <= 500 ms | PASS |
| `stage2` | `s2_cold_relaunch_pct` | 0.0% | <= 10.0% | PASS |
| `stage2` | `s2_jank_pct` | 1.59% (126 frames, gfxinfo) | <= 8.0% (>0 frames) | PASS |
| `stage2` | `s2_frame_p99_ms` | 18.0 ms (126 frames, gfxinfo) | <= 45 ms (>0 frames) | PASS |
| `stage2` | `s2_zero_stalls_crashes` | stalls=0, crashes=0 | 0 stalls, 0 crashes | PASS |
| `stage3` | `s3_scroll_p99_ms` | 24.0 ms (578 frames, gfxinfo) | <= 50 ms (>0 frames) | PASS |
| `stage3` | `s3_scroll_jank_pct` | 0.35% (578 frames, gfxinfo) | <= 10.0% (>0 frames) | PASS |
| `stage3` | `s3_compute_sched_fg` | fg_boosted=5, fg_nice=-10 | fg_boosted>=2 & fg_nice<=-4 | PASS |
| `stage3` | `s3_compute_sched_bg` | throttled | burner nice>=10 or bg_cores | PASS |
| `stage3` | `s3_zero_core_oom_kills` | oom_kills=0, crashes=0 | 0 oom_kills, 0 crashes | PASS |
| `stage4` | `s4_ime_popup_p95` | 30.0 ms | <= 220 ms | PASS |
| `stage4` | `s4_ime_popup_max` | 30.0 ms | <= 400 ms | PASS |
| `stage4` | `s4_ime_pid_unchanged` | pid_unchanged=True, crashes=0 | unchanged & 0 crashes | PASS |
| `stage4` | `s4_zero_dropped_taps` | 0 | == 0 | PASS |
| `stage4` | `s4_ime_phys_dram` | active=11.01 MiB, hidden=10.98 MiB (PrivDirty=5.79 MiB) | active<=16, hidden<=16 (PrivDirty<=8 MiB) | PASS |
| `stage5` | `s5_zero_crashes_bitmap_err` | crashes=0, bitmap_err=0 | 0 crashes, 0 bitmap errors | PASS |
| `stage5` | `s5_dirty_swap_leak_gate` | -0.17 MiB (16.22 -> 16.05; PSS +8.42) | < +2.0 MiB (PrivDirty+SwapPss) | PASS |
| `stage5` | `s5_native_leak_gate` | +0.12 MiB (12.14 -> 12.26) | < +1.5 MiB | PASS |
| `stage5` | `s5_dalvik_alloc_gate` | +0.00 MiB (2.16 -> 2.16) | < +1.0 MiB | PASS |
| `stage5` | `s5_local_binders_gate` | -1 (19 -> 18) | <= +10 Local Binders | PASS |
| `stage5` | `s5_view_count_clean` | views=32, roots=1 | 1..36 views, 1 root | PASS |
| `stage5` | `s5_launcher_0fps_idle` | 0.00% | < 0.5% | PASS |
| `stage6` | `s6_memd_idle_cpu` | 0.00% | < 0.50% | PASS |
| `stage6` | `s6_memd_pid_and_poll` | pid_unchanged=True, idle_poll_ms=15000 | unchanged & >= 15000 ms | PASS |
| `stage6` | `s6_mem_avail_recovery` | 97.0% (1619.9/1670.4 MiB) | >= 95.0% | PASS |
| `stage6` | `s6_zero_zombies` | 0 | == 0 | PASS |
| `stage6` | `s6_zero_crashes_anrs_oops` | s6_crashes=0 (run_total=0), anrs=0, oops=0 | 0 crashes, 0 ANRs, 0 oops | PASS |
