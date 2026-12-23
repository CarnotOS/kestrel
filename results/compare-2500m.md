# CarnotOS Benchmark Comparison: `stock-android15` vs `carnot-0.1-kestrel-2500m`

- **Baseline:** `stock-android15` | Android 15 | RAM 2472.89 MB | CPUs 2 | Launcher `Launcher: ComponentInfo{com.google.android.apps.nexuslauncher/com.google.android.apps.nexuslauncher.NexusLauncherActivity}` | IME `com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME`
- **CarnotOS:** `carnot-0.1-kestrel-2500m` | Android 15 | RAM 2472.89 MB | CPUs 2 | Launcher `Launcher: ComponentInfo{org.carnot.launcher/org.carnot.launcher.CarnotLauncherActivity}` | IME `org.carnot.ime/.CarnotImeService`

| Metric | stock-android15 | carnot-0.1-kestrel-2500m | Delta |
|---|---:|---:|---|
| Idle MemAvailable (Linux) | 1204.2 MB | 1685.41 MB | +481.2 MB (+40.0%) [IMPROVED] |
| Idle Used RAM (dumpsys) | 1444.65 MB | 889.48 MB | -555.2 MB (-38.4%) [IMPROVED] |
| Idle Free RAM (dumpsys) | 1337.77 MB | 1709.32 MB | +371.5 MB (+27.8%) [IMPROVED] |
| Idle Process Count | 139 | 97 | -42.0 (-30.2%) [IMPROVED] |
| Kernel Slab | 197.84 MB | 147.78 MB | -50.1 MB (-25.3%) [IMPROVED] |
| system_server PSS | 121.55 MB | 180.33 MB | +58.8 MB (+48.4%) [REGRESSED] |
| SystemUI PSS | 98.88 MB | 133.19 MB | +34.3 MB (+34.7%) [REGRESSED] |
| Launcher PSS | 78.67 MB | 50.85 MB | -27.8 MB (-35.4%) [IMPROVED] |
| IME / Keyboard PSS | 61.79 MB | 15.07 MB | -46.7 MB (-75.6%) [IMPROVED] |
| GMS / Play Services PSS | 213.43 MB | 0.0 MB | -213.4 MB (-100.0%) [IMPROVED] |
| carnot-memd Daemon PSS | 0.0 MB | 0.76 MB | +0.8 MB (+0.0%) [REGRESSED] |
| ZRAM Compression Ratio | 3.81x | 4.56x | +0.7x (+19.7%) [IMPROVED] |
| Avg Cold Launch Latency | 229.2 ms | 216.5 ms | -12.7 ms (-5.5%) [IMPROVED] |
| Avg App Resume Latency | 57.0 ms | 71.0 ms | +14.0 ms (+24.6%) [REGRESSED] |
| Warm App Survival Rate | 100.0% | 100.0% | 0.0% (0.0%) [SAME] |
| Worst p95 Frame Time | 34 ms | 57 ms | +23.0 ms (+67.6%) [REGRESSED] |
| Worst p99 Frame Time | 97 ms | 57 ms | -40.0 ms (-41.2%) [IMPROVED] |
| Post-Stress MemAvailable | 938.3 MB | 1506.84 MB | +568.5 MB (+60.6%) [IMPROVED] |
| Post-Stress ZRAM Phys Used | 137.16 MB | 65.54 MB | -71.6 MB (-52.2%) [IMPROVED] |
