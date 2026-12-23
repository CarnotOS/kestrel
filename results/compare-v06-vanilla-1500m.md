# CarnotOS Benchmark Comparison: `stock-1500m` vs `carnot-kestrel-v06-vanilla-1500m`

- **Baseline:** `stock-1500m` | Android 15 | RAM 2472.89 MB | CPUs 2 | GMS/Play `enabled (inferred)` | Launcher `Launcher: ComponentInfo{com.google.android.apps.nexuslauncher/com.google.android.apps.nexuslauncher.NexusLauncherActivity}` | IME `com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME`
- **CarnotOS:** `carnot-kestrel-v06-vanilla-1500m` | Android 15 | RAM 2472.89 MB | CPUs 2 | GMS/Play `disabled` | Launcher `Launcher: ComponentInfo{org.carnot.launcher/org.carnot.launcher.CarnotLauncherActivity}` | IME `org.carnot.ime/.CarnotImeService`

| Metric | stock-1500m | carnot-kestrel-v06-vanilla-1500m | Delta |
|---|---:|---:|---|
| Idle MemAvailable (Linux) | 368.09 MB | 755.14 MB | +387.1 MB (+105.2%) [IMPROVED] |
| Idle Used RAM (dumpsys) | 2158.22 MB | 1788.03 MB | -370.2 MB (-17.2%) [IMPROVED] |
| Idle Free RAM (dumpsys) | 760.37 MB | 849.52 MB | +89.1 MB (+11.7%) [IMPROVED] |
| Idle Process Count | 116 | 97 | -19.0 (-16.4%) [IMPROVED] |
| Kernel Slab | 174.22 MB | 151.67 MB | -22.6 MB (-12.9%) [IMPROVED] |
| system_server PSS | 134.5 MB | 173.92 MB | +39.4 MB (+29.3%) [REGRESSED] |
| SystemUI PSS | 84.88 MB | 107.41 MB | +22.5 MB (+26.5%) [REGRESSED] |
| Launcher PSS | 70.75 MB | 33.97 MB | -36.8 MB (-52.0%) [IMPROVED] |
| IME / Keyboard PSS | 56.3 MB | 24.07 MB | -32.2 MB (-57.2%) [IMPROVED] |
| GMS / Play Services PSS | 169.58 MB | 0.0 MB | -169.6 MB (-100.0%) [IMPROVED] |
| carnot-memd Daemon PSS | 0.0 MB | 0.68 MB | +0.7 MB (+0.0%) [REGRESSED] |
| ZRAM Compression Ratio | 3.35x | 4.02x | +0.7x (+20.0%) [IMPROVED] |
| system_server Phys DRAM (smaps_rollup) | n/a | 137.84 MB | n/a |
| SystemUI Phys DRAM (smaps_rollup) | n/a | 46.6 MB | n/a |
| Launcher Phys DRAM (smaps_rollup) | n/a | 33.24 MB | n/a |
| IME Phys DRAM (smaps_rollup) | n/a | 22.68 MB | n/a |
| GMS Total Phys DRAM (smaps_rollup) | n/a | 0.0 MB | n/a |
| carnot-memd Phys DRAM (smaps_rollup) | n/a | 0.67 MB | n/a |
| Avg Cold Launch Latency | 299.7 ms | 190.7 ms | -109.0 ms (-36.4%) [IMPROVED] |
| Avg App Resume Latency | 92.5 ms | 67.8 ms | -24.7 ms (-26.7%) [IMPROVED] |
| Warm App Survival Rate | 100.0% | 100.0% | 0.0% (0.0%) [SAME] |
| Worst p95 Frame Time | 61 ms | 48 ms | -13.0 ms (-21.3%) [IMPROVED] |
| Worst p99 Frame Time | 97 ms | 93 ms | -4.0 ms (-4.1%) [IMPROVED] |
| Post-Stress MemAvailable | 404.75 MB | 586.39 MB | +181.6 MB (+44.9%) [IMPROVED] |
| Post-Stress ZRAM Phys Used | 186.89 MB | 105.95 MB | -80.9 MB (-43.3%) [IMPROVED] |
