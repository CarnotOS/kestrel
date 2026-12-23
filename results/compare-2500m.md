# CarnotOS Benchmark Comparison: `stock-android15` vs `carnot-kestrel-v05-2500m`

- **Baseline:** `stock-android15` | Android 15 | RAM 2472.89 MB | CPUs 2 | Launcher `Launcher: ComponentInfo{com.google.android.apps.nexuslauncher/com.google.android.apps.nexuslauncher.NexusLauncherActivity}` | IME `com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME`
- **CarnotOS:** `carnot-kestrel-v05-2500m` | Android 15 | RAM 2472.89 MB | CPUs 2 | Launcher `Launcher: ComponentInfo{org.carnot.launcher/org.carnot.launcher.CarnotLauncherActivity}` | IME `org.carnot.ime/.CarnotImeService`

| Metric | stock-android15 | carnot-kestrel-v05-2500m | Delta |
|---|---:|---:|---|
| Idle MemAvailable (Linux) | 1204.2 MB | 1724.47 MB | +520.3 MB (+43.2%) [IMPROVED] |
| Idle Used RAM (dumpsys) | 1444.65 MB | 847.59 MB | -597.1 MB (-41.3%) [IMPROVED] |
| Idle Free RAM (dumpsys) | 1337.77 MB | 1812.06 MB | +474.3 MB (+35.5%) [IMPROVED] |
| Idle Process Count | 139 | 96 | -43.0 (-30.9%) [IMPROVED] |
| Kernel Slab | 197.84 MB | 148.68 MB | -49.2 MB (-24.8%) [IMPROVED] |
| system_server PSS | 121.55 MB | 182.76 MB | +61.2 MB (+50.4%) [REGRESSED] |
| SystemUI PSS | 98.88 MB | 129.83 MB | +31.0 MB (+31.3%) [REGRESSED] |
| Launcher PSS | 78.67 MB | 20.5 MB | -58.2 MB (-73.9%) [IMPROVED] |
| IME / Keyboard PSS | 61.79 MB | 11.95 MB | -49.8 MB (-80.7%) [IMPROVED] |
| GMS / Play Services PSS | 213.43 MB | 0.0 MB | -213.4 MB (-100.0%) [IMPROVED] |
| carnot-memd Daemon PSS | 0.0 MB | 0.66 MB | +0.7 MB (+0.0%) [REGRESSED] |
| ZRAM Compression Ratio | 3.81x | 4.1x | +0.3x (+7.6%) [IMPROVED] |
| Avg Cold Launch Latency | 229.2 ms | 189.7 ms | -39.5 ms (-17.2%) [IMPROVED] |
| Avg App Resume Latency | 57.0 ms | 61.3 ms | +4.3 ms (+7.5%) [REGRESSED] |
| Warm App Survival Rate | 100.0% | 100.0% | 0.0% (0.0%) [SAME] |
| Worst p95 Frame Time | 34 ms | 61 ms | +27.0 ms (+79.4%) [REGRESSED] |
| Worst p99 Frame Time | 97 ms | 65 ms | -32.0 ms (-33.0%) [IMPROVED] |
| Post-Stress MemAvailable | 938.3 MB | 1610.85 MB | +672.5 MB (+71.7%) [IMPROVED] |
| Post-Stress ZRAM Phys Used | 137.16 MB | 111.64 MB | -25.5 MB (-18.6%) [IMPROVED] |
