# CarnotOS Benchmark Comparison: `stock-1500m` vs `carnot-0.1-kestrel-1500m`

- **Baseline:** `stock-1500m` | Android 15 | RAM 2472.89 MB | CPUs 2 | Launcher `Launcher: ComponentInfo{com.google.android.apps.nexuslauncher/com.google.android.apps.nexuslauncher.NexusLauncherActivity}` | IME `com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME`
- **CarnotOS:** `carnot-0.1-kestrel-1500m` | Android 15 | RAM 2472.89 MB | CPUs 2 | Launcher `Launcher: ComponentInfo{org.carnot.launcher/org.carnot.launcher.CarnotLauncherActivity}` | IME `org.carnot.ime/.CarnotImeService`

| Metric | stock-1500m | carnot-0.1-kestrel-1500m | Delta |
|---|---:|---:|---|
| Idle MemAvailable (Linux) | 368.09 MB | 699.84 MB | +331.8 MB (+90.1%) [IMPROVED] |
| Idle Used RAM (dumpsys) | 2158.22 MB | 1862.84 MB | -295.4 MB (-13.7%) [IMPROVED] |
| Idle Free RAM (dumpsys) | 760.37 MB | 727.25 MB | -33.1 MB (-4.4%) [REGRESSED] |
| Idle Process Count | 116 | 98 | -18.0 (-15.5%) [IMPROVED] |
| Kernel Slab | 174.22 MB | 149.11 MB | -25.1 MB (-14.4%) [IMPROVED] |
| system_server PSS | 134.5 MB | 196.14 MB | +61.6 MB (+45.8%) [REGRESSED] |
| SystemUI PSS | 84.88 MB | 144.77 MB | +59.9 MB (+70.6%) [REGRESSED] |
| Launcher PSS | 70.75 MB | 23.77 MB | -47.0 MB (-66.4%) [IMPROVED] |
| IME / Keyboard PSS | 56.3 MB | 14.64 MB | -41.7 MB (-74.0%) [IMPROVED] |
| GMS / Play Services PSS | 169.58 MB | 0.0 MB | -169.6 MB (-100.0%) [IMPROVED] |
| carnot-memd Daemon PSS | 0.0 MB | 0.78 MB | +0.8 MB (+0.0%) [REGRESSED] |
| ZRAM Compression Ratio | 3.35x | 4.59x | +1.2x (+37.0%) [IMPROVED] |
| Avg Cold Launch Latency | 299.7 ms | 190.3 ms | -109.4 ms (-36.5%) [IMPROVED] |
| Avg App Resume Latency | 92.5 ms | 69.5 ms | -23.0 ms (-24.9%) [IMPROVED] |
| Warm App Survival Rate | 100.0% | 100.0% | 0.0% (0.0%) [SAME] |
| Worst p95 Frame Time | 61 ms | 44 ms | -17.0 ms (-27.9%) [IMPROVED] |
| Worst p99 Frame Time | 97 ms | 65 ms | -32.0 ms (-33.0%) [IMPROVED] |
| Post-Stress MemAvailable | 404.75 MB | 582.17 MB | +177.4 MB (+43.8%) [IMPROVED] |
| Post-Stress ZRAM Phys Used | 186.89 MB | 62.62 MB | -124.3 MB (-66.5%) [IMPROVED] |
