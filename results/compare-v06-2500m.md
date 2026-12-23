# CarnotOS Benchmark Comparison: `stock-android15` vs `carnot-kestrel-v06-2500m`

- **Baseline:** `stock-android15` | Android 15 | RAM 2472.89 MB | CPUs 2 | GMS/Play `enabled (inferred)` | Launcher `Launcher: ComponentInfo{com.google.android.apps.nexuslauncher/com.google.android.apps.nexuslauncher.NexusLauncherActivity}` | IME `com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME`
- **CarnotOS:** `carnot-kestrel-v06-2500m` | Android 15 | RAM 2472.89 MB | CPUs 2 | GMS/Play `disabled` | Launcher `Launcher: ComponentInfo{org.carnot.launcher/org.carnot.launcher.CarnotLauncherActivity}` | IME `org.carnot.ime/.CarnotImeService`

| Metric | stock-android15 | carnot-kestrel-v06-2500m | Delta |
|---|---:|---:|---|
| Idle MemAvailable (Linux) | 1204.2 MB | 1687.82 MB | +483.6 MB (+40.2%) [IMPROVED] |
| Idle Used RAM (dumpsys) | 1444.65 MB | 859.0 MB | -585.7 MB (-40.5%) [IMPROVED] |
| Idle Free RAM (dumpsys) | 1337.77 MB | 1778.95 MB | +441.2 MB (+33.0%) [IMPROVED] |
| Idle Process Count | 139 | 96 | -43.0 (-30.9%) [IMPROVED] |
| Kernel Slab | 197.84 MB | 151.77 MB | -46.1 MB (-23.3%) [IMPROVED] |
| system_server PSS | 121.55 MB | 172.69 MB | +51.1 MB (+42.1%) [REGRESSED] |
| SystemUI PSS | 98.88 MB | 130.93 MB | +32.1 MB (+32.4%) [REGRESSED] |
| Launcher PSS | 78.67 MB | 29.9 MB | -48.8 MB (-62.0%) [IMPROVED] |
| IME / Keyboard PSS | 61.79 MB | 27.91 MB | -33.9 MB (-54.8%) [IMPROVED] |
| GMS / Play Services PSS | 213.43 MB | 0.0 MB | -213.4 MB (-100.0%) [IMPROVED] |
| carnot-memd Daemon PSS | 0.0 MB | 0.69 MB | +0.7 MB (+0.0%) [REGRESSED] |
| ZRAM Compression Ratio | 3.81x | 3.98x | +0.2x (+4.5%) [IMPROVED] |
| system_server Phys DRAM (smaps_rollup) | n/a | 137.07 MB | n/a |
| SystemUI Phys DRAM (smaps_rollup) | n/a | 60.0 MB | n/a |
| Launcher Phys DRAM (smaps_rollup) | n/a | 29.18 MB | n/a |
| IME Phys DRAM (smaps_rollup) | n/a | 27.15 MB | n/a |
| GMS Total Phys DRAM (smaps_rollup) | n/a | 0.0 MB | n/a |
| carnot-memd Phys DRAM (smaps_rollup) | n/a | 0.68 MB | n/a |
| Avg Cold Launch Latency | 229.2 ms | 196.8 ms | -32.4 ms (-14.1%) [IMPROVED] |
| Avg App Resume Latency | 57.0 ms | 64.5 ms | +7.5 ms (+13.2%) [REGRESSED] |
| Warm App Survival Rate | 100.0% | 100.0% | 0.0% (0.0%) [SAME] |
| Worst p95 Frame Time | 34 ms | 42 ms | +8.0 ms (+23.5%) [REGRESSED] |
| Worst p99 Frame Time | 97 ms | 48 ms | -49.0 ms (-50.5%) [IMPROVED] |
| Post-Stress MemAvailable | 938.3 MB | 1554.43 MB | +616.1 MB (+65.7%) [IMPROVED] |
| Post-Stress ZRAM Phys Used | 137.16 MB | 109.84 MB | -27.3 MB (-19.9%) [IMPROVED] |
