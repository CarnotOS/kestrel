# CarnotOS Benchmark Comparison: `stock-1500m` vs `kestrel-r5-v05-fullvma`

- **Baseline:** `stock-1500m` | Android 15 | RAM 2472.89 MB | CPUs 2 | Launcher `Launcher: ComponentInfo{com.google.android.apps.nexuslauncher/com.google.android.apps.nexuslauncher.NexusLauncherActivity}` | IME `com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME`
- **CarnotOS:** `kestrel-r5-v05-fullvma` | Android 15 | RAM 2472.89 MB | CPUs 2 | Launcher `Launcher: ComponentInfo{org.carnot.launcher/org.carnot.launcher.CarnotLauncherActivity}` | IME `org.carnot.ime/.CarnotImeService`

| Metric | stock-1500m | kestrel-r5-v05-fullvma | Delta |
|---|---:|---:|---|
| Idle MemAvailable (Linux) | 368.09 MB | 780.89 MB | +412.8 MB (+112.1%) [IMPROVED] |
| Idle Used RAM (dumpsys) | 2158.22 MB | 1767.13 MB | -391.1 MB (-18.1%) [IMPROVED] |
| Idle Free RAM (dumpsys) | 760.37 MB | 891.78 MB | +131.4 MB (+17.3%) [IMPROVED] |
| Idle Process Count | 116 | 98 | -18.0 (-15.5%) [IMPROVED] |
| Kernel Slab | 174.22 MB | 148.96 MB | -25.3 MB (-14.5%) [IMPROVED] |
| system_server PSS | 134.5 MB | 180.04 MB | +45.5 MB (+33.9%) [REGRESSED] |
| SystemUI PSS | 84.88 MB | 115.2 MB | +30.3 MB (+35.7%) [REGRESSED] |
| Launcher PSS | 70.75 MB | 20.21 MB | -50.5 MB (-71.4%) [IMPROVED] |
| IME / Keyboard PSS | 56.3 MB | 11.89 MB | -44.4 MB (-78.9%) [IMPROVED] |
| GMS / Play Services PSS | 169.58 MB | 0.0 MB | -169.6 MB (-100.0%) [IMPROVED] |
| carnot-memd Daemon PSS | 0.0 MB | 0.63 MB | +0.6 MB (+0.0%) [REGRESSED] |
| ZRAM Compression Ratio | 3.35x | 4.11x | +0.8x (+22.7%) [IMPROVED] |
| Avg Cold Launch Latency | 299.7 ms | 176.8 ms | -122.9 ms (-41.0%) [IMPROVED] |
| Avg App Resume Latency | 92.5 ms | 76.5 ms | -16.0 ms (-17.3%) [IMPROVED] |
| Warm App Survival Rate | 100.0% | 100.0% | 0.0% (0.0%) [SAME] |
| Worst p95 Frame Time | 61 ms | 48 ms | -13.0 ms (-21.3%) [IMPROVED] |
| Worst p99 Frame Time | 97 ms | 65 ms | -32.0 ms (-33.0%) [IMPROVED] |
| Post-Stress MemAvailable | 404.75 MB | 660.13 MB | +255.4 MB (+63.1%) [IMPROVED] |
| Post-Stress ZRAM Phys Used | 186.89 MB | 108.51 MB | -78.4 MB (-41.9%) [IMPROVED] |
