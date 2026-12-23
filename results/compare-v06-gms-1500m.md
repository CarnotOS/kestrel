# CarnotOS Benchmark Comparison: `stock-1500m` vs `carnot-kestrel-v06-gms-1500m`

- **Baseline:** `stock-1500m` | Android 15 | RAM 2472.89 MB | CPUs 2 | GMS/Play `enabled (inferred)` | Launcher `Launcher: ComponentInfo{com.google.android.apps.nexuslauncher/com.google.android.apps.nexuslauncher.NexusLauncherActivity}` | IME `com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME`
- **CarnotOS:** `carnot-kestrel-v06-gms-1500m` | Android 15 | RAM 2472.89 MB | CPUs 2 | GMS/Play `enabled` | Launcher `Launcher: ComponentInfo{org.carnot.launcher/org.carnot.launcher.CarnotLauncherActivity}` | IME `org.carnot.ime/.CarnotImeService`

| Metric | stock-1500m | carnot-kestrel-v06-gms-1500m | Delta |
|---|---:|---:|---|
| Idle MemAvailable (Linux) | 368.09 MB | 648.28 MB | +280.2 MB (+76.1%) [IMPROVED] |
| Idle Used RAM (dumpsys) | 2158.22 MB | 1893.35 MB | -264.9 MB (-12.3%) [IMPROVED] |
| Idle Free RAM (dumpsys) | 760.37 MB | 748.48 MB | -11.9 MB (-1.6%) [REGRESSED] |
| Idle Process Count | 116 | 102 | -14.0 (-12.1%) [IMPROVED] |
| Kernel Slab | 174.22 MB | 154.54 MB | -19.7 MB (-11.3%) [IMPROVED] |
| system_server PSS | 134.5 MB | 163.59 MB | +29.1 MB (+21.6%) [REGRESSED] |
| SystemUI PSS | 84.88 MB | 113.36 MB | +28.5 MB (+33.6%) [REGRESSED] |
| Launcher PSS | 70.75 MB | 29.61 MB | -41.1 MB (-58.1%) [IMPROVED] |
| IME / Keyboard PSS | 56.3 MB | 19.99 MB | -36.3 MB (-64.5%) [IMPROVED] |
| GMS / Play Services PSS | 169.58 MB | 250.33 MB | +80.8 MB (+47.6%) [REGRESSED] |
| carnot-memd Daemon PSS | 0.0 MB | 0.64 MB | +0.6 MB (+0.0%) [REGRESSED] |
| ZRAM Compression Ratio | 3.35x | 3.8x | +0.4x (+13.4%) [IMPROVED] |
| system_server Phys DRAM (smaps_rollup) | n/a | 129.1 MB | n/a |
| SystemUI Phys DRAM (smaps_rollup) | n/a | 57.24 MB | n/a |
| Launcher Phys DRAM (smaps_rollup) | n/a | 29.03 MB | n/a |
| IME Phys DRAM (smaps_rollup) | n/a | 18.71 MB | n/a |
| GMS Total Phys DRAM (smaps_rollup) | n/a | 204.44 MB | n/a |
| carnot-memd Phys DRAM (smaps_rollup) | n/a | 0.64 MB | n/a |
| Avg Cold Launch Latency | 299.7 ms | 203.3 ms | -96.4 ms (-32.2%) [IMPROVED] |
| Avg App Resume Latency | 92.5 ms | 60.0 ms | -32.5 ms (-35.1%) [IMPROVED] |
| Warm App Survival Rate | 100.0% | 100.0% | 0.0% (0.0%) [SAME] |
| Worst p95 Frame Time | 61 ms | 32 ms | -29.0 ms (-47.5%) [IMPROVED] |
| Worst p99 Frame Time | 97 ms | 81 ms | -16.0 ms (-16.5%) [IMPROVED] |
| Post-Stress MemAvailable | 404.75 MB | 459.73 MB | +55.0 MB (+13.6%) [IMPROVED] |
| Post-Stress ZRAM Phys Used | 186.89 MB | 134.46 MB | -52.4 MB (-28.1%) [IMPROVED] |
