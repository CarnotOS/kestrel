# CarnotOS: Kestrel (v0.1)

**The operating system experience every human deserves, whatever their smartphone costs.**

A smartphone is the primary computer, bank, camera, classroom, and lifeline for billions of people. Yet if you buy an entry-level phone today, the operating system itself consumes over half your memory before you open a single app. Tapping Home stalls for half a second. Opening the keyboard pushes your browser out of memory. Switching back to a message you were just typing reloads the whole app from scratch.

Global DRAM pressure and rising component costs mean 2 GB to 4 GB phones are not going away. Shipping bloated software onto constrained silicon and calling it "good enough for a budget phone" is an engineering failure, not a law of physics.

**CarnotOS** starts from first principles. Named after the Carnot limit (the fundamental physical ceiling of efficiency in thermodynamics), CarnotOS treats every megabyte of RAM, every millisecond of frame pacing, and every flash read as precious. Eliminate systemic drag from the kernel up through the shell, and two things happen at once: a constrained 2 GB phone becomes genuinely smooth, and high-end hardware feels instantaneous.

---

## Real Impact, Measured on Constrained Hardware

Every optimization in CarnotOS is verified on a live, constrained ARM64 Android 15 target (2 CPU cores, 720x1600 display) using our open benchmark suite ([`bench/profile_device.py`](bench/profile_device.py)). No synthetic tricks, no cherry-picked runs.

### 1.5 GB Effective RAM (True 2 GB Phone After ~500 MB Modem & GPU Carveout)
Measured by locking 950 MB of non-compressible physical DRAM via [`bench/mem_balloon.c`](bench/mem_balloon.c) against untouched Stock Android 15:

| Metric | Stock Android 15 | CarnotOS 0.1 Kestrel | Impact |
|---|---:|---:|---|
| **Idle Available RAM** | `368.1 MB` | **`699.8 MB`** | **+90.1% (+331.8 MB)** |
| **Post-Stress Available RAM** | `404.8 MB` | **`582.2 MB`** | **+43.8% (+177.4 MB)** |
| **Avg Cold App Launch (6 apps)** | `299.7 ms` | **`190.3 ms`** | **36.5% faster** |
| **Avg App Resume (6 apps)** | `92.5 ms` | **`69.5 ms`** | **24.9% faster** |
| **Worst p95 / p99 Frame Time** | `61 ms / 97 ms` | **`44 ms / 65 ms`** | **27.9% / 33.0% lower** |
| **Keyboard (IME) Memory** | `56.3 MB` (idle) | **`14.6 MB`** | **74.0% smaller** |
| **Launcher Memory** | `70.8 MB` | **`23.8 MB`** | **66.4% smaller** |
| **ZRAM Compression Ratio** | `3.35x` | **`4.59x`** | **66.5% less physical ZRAM used** |

### 2.5 GB Clean-Idle Baseline
- **Idle Used RAM:** `1,444.7 MB` down to **`889.5 MB`** (**555.2 MB reclaimed, -38.4%**)
- **Idle Available RAM:** `1,204.2 MB` up to **`1,685.4 MB`** (**+481.2 MB, +40.0%**)
- **Worst p99 Frame Time:** `97 ms` down to **`57 ms`** (**41.2% lower**)
- **Idle Processes Running:** `139` down to **`97`**

Full machine-generated reports and raw JSON snapshots:
- [`results/compare-1500m.md`](results/compare-1500m.md)
- [`results/compare-2500m.md`](results/compare-2500m.md)

---

## Why Stock Android Stalls (and How CarnotOS Fixes It)

On entry-level flash storage (eMMC 5.1 / entry UFS), random reads are 5,000x to 2,500,000x slower than DRAM. Low-end Android feels sluggish because always-resident bloat forces the Linux kernel to evict interactive UI code, triggering synchronous flash page faults on every tap.

CarnotOS attacks the root causes across four layers:

1. **Two-Stage Thermodynamic Memory Daemon (`daemons/carnot-memd/`, 15 KB ELF, 0.76 MB PSS)**
   - Zero-dependency C11 daemon driven by Linux PSI (`/proc/pressure/memory`) over `epoll`, burning near-zero idle CPU.
   - Configures Multi-Gen LRU (`min_ttl_ms=1000`) to protect interactive UI executables from cache eviction, plus low-RAM VM physics (`page-cluster=0`, `swappiness=100`, `zsmalloc` compaction).
   - Uses `pidfd_open()` + `process_madvise()` in two stages: gentle `MADV_COLD` on warm background apps (`oom_score_adj` 200 to 599), and proactive `MADV_PAGEOUT` on frozen or deep cached apps (`>= 600`) so cold heaps compress cleanly into ZRAM while apps stay alive for warm resume.
   - Cooperates synchronously with Android's native `CachedAppOptimizer` cgroup v2 freezer to avoid resume thaw stalls.

2. **43 KB Total Bare-Metal Core Userspace (`shell/`)**
   - **`org.carnot.launcher` (`16 KB` APK, ~17 to 24 MB PSS, `1.58 MB` Java heap):** Zero AndroidX, zero Jetpack Compose, zero cached icon bitmaps, and CPU-canvas rendering (`hardwareAccelerated="false"`) to eliminate a permanent 20+ MB EGL/Skia GPU context. Includes a live kernel, ZRAM, PSI, and `carnot-memd` telemetry HUD.
   - **`org.carnot.ime` (`12 KB` APK, ~10 to 15 MB PSS):** Single-View Canvas QWERTY and Symbols keyboard replacing 60 to 250 MB modern keyboards.

3. **Kernel & Flash Engineering (`kernel/`)**
   - Stripped ARM64 GKI kernel fragment ([`carnot_arm64.fragment`](kernel/configs/carnot_arm64.fragment)): `CONFIG_LRU_GEN`, `CONFIG_ZRAM_MULTI_COMP` (`lz4` primary + `zstd` idle recompression), `CONFIG_EROFS_FS`, `CONFIG_PSI`, `CONFIG_LTO_CLANG_THIN`, and debug/slab bloat stripped out.
   - Reproducible native ARM64 Docker kernel build script ([`kernel/build_kernel_docker.sh`](kernel/build_kernel_docker.sh)) + VM default patches.

4. **Modular AOSP 15 Core Patch Stack (`aosp-patches/`)**
   - Designed to avoid rebase hell: 80% of CarnotOS lives outside AOSP core, with surgical feature-flagged patches for compile-time `SystemServer` service pruning, zero-blur `SurfaceFlinger`, native `init` service integration, and EROFS product configuration.

Read the full first-principles design and live `SystemUI` / `system_server` memory dissection in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

---

## Repository Structure

```text
kestrel/
├── docs/ARCHITECTURE.md                # First-principles architecture & memory dissection
├── daemons/carnot-memd/                # 15 KB C11 ARM64 PSI + MGLRU + MADV_COLD/PAGEOUT daemon
├── shell/
│   ├── carnot-launcher/                # 16 KB zero-dependency Home Shell + live telemetry HUD
│   └── carnot-ime/                     # 12 KB single-View Canvas Keyboard
├── system/
│   └── apply_carnot_profile.sh         # Live OS deployment, compositor & freezer policy script
├── kernel/                             # ARM64 GKI kernel fragment, VM patches, Docker builder
├── aosp-patches/                       # AOSP 15 product overlay, init .rc, SystemServer & SF patches
├── bench/                              # 2-core constrained simulator, mem_balloon, profiler & A/B diff
└── results/                            # Reproducible benchmark JSON & Markdown reports
```

---

## Quickstart (Reproduce Everything Locally)

Requires Android SDK (API 35 system image + build-tools), Android NDK 28+, OpenJDK 11+, and Python 3:

```bash
# 1. Create and boot the constrained 2-core ARM64 Android 15 simulator
./bench/create_avd.sh
./bench/launch_sim.sh

# 2. Capture your own Stock Android 15 baseline
python3 bench/profile_device.py --clean-idle --label stock --out results/stock.json

# 3. Build carnot-memd + Carnot Launcher + Carnot Keyboard (total build time < 5s)
make -C daemons/carnot-memd
./shell/carnot-launcher/build.sh
./shell/carnot-ime/build.sh

# 4. Deploy CarnotOS 0.1 Kestrel and benchmark again
./system/apply_carnot_profile.sh
python3 bench/profile_device.py --clean-idle --label carnot-kestrel --out results/carnot-kestrel.json

# 5. Generate the side-by-side engineering diff
python3 bench/compare.py results/stock.json results/carnot-kestrel.json
```

---

## Release Roadmap

| Release | Codename | Milestone |
|---|---|---|
| **0.1** | **Kestrel** *(current)* | `carnot-memd` v0.2, bare-metal Launcher & IME (`43 KB`), kernel fragment, AOSP 15 patch stack, verified 1.5 GB & 2.5 GB benchmark harness |
| **0.2** | **Merlin** | Compiled custom ARM64 GKI kernel (`lz4` + `zstd` ZRAM multi-comp), minimal native `SystemUI` replacement (targeting the remaining 114 MB / 1,288-View SystemUI bottleneck), opt-in microG compatibility layer |
| **0.3** | **Peregrine** | Reproducible Treble GSI builds (`arm64`) with pruned `system_server` (< 85 MB), audited Zygote preload list, and hardware verification on entry-level phones |

---

## Contributing

CarnotOS is open source under the **Apache 2.0 License** ([`LICENSE`](LICENSE)). Every contribution should follow one rule: **prove it with numbers.** Run `bench/profile_device.py` before and after your change and include the diff in your PR.

Areas where contributors can have immediate impact:
- Kernel MM, `sched_ext` / EAS interactive scheduling, and EROFS tuning
- Replacing the 114 MB stock `SystemUI` with a lean native status bar, lockscreen, and quick settings
- Testing and profiling on real unlockable 2 GB to 4 GB smartphones (Treble GSI)
- Lightweight microG integration and real-world app compatibility benchmarks
