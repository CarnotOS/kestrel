# CarnotOS: Kestrel (v0.6)

**The operating system experience every human deserves, whatever their smartphone costs.**

A smartphone is the primary computer, bank, camera, classroom, and lifeline for billions of people. Yet if you buy an entry-level phone today, the operating system itself consumes over half your memory before you open a single app. Tapping Home stalls for half a second. Opening the keyboard pushes your browser out of memory. Switching back to a message you were just typing reloads the whole app from scratch.

Global DRAM pressure and rising component costs mean 2 GB to 4 GB phones are not going away. Shipping bloated software onto constrained silicon and calling it "good enough for a budget phone" is an engineering failure, not a law of physics.

**CarnotOS** starts from first principles. Named after the Carnot limit (the fundamental physical ceiling of efficiency in thermodynamics), CarnotOS treats every megabyte of RAM, every millisecond of frame pacing, and every flash read as precious. Eliminate systemic drag from the kernel up through the shell while keeping **100% Android SDK/NDK/CTS and Google Play Store compliance**, and two things happen at once: a constrained 2 GB phone becomes genuinely smooth, and high-end hardware feels instantaneous.

<p align="center">
  <img src="docs/kestrel-v06-gms.png" alt="CarnotOS Kestrel v0.6 Play-Store/GMS-compliant shell running live" width="300" />
  &nbsp;&nbsp;
  <img src="docs/kestrel-live.png" alt="CarnotOS Kestrel live compact shell and canvas keyboard" width="300" />
</p>
<p align="center">
  <em>Left: CarnotOS Kestrel v0.6 running live on 1.5 GB effective RAM with full Google Play Services (GMS) enabled, live physical DRAM &amp; FG boost HUD. Right: 16 KB OLED Shell + 16 KB Canvas Keyboard.</em>
</p>

---

## Install on a Real Low-End Phone Today

1. **Any Android 10 to 15 phone (no root or unlocked bootloader required):**
   Enable USB Debugging, plug your phone into a computer, and run:
   ```bash
   ./packaging/install-usb.sh
   ```
   Installs `CarnotLauncher` (16.2 KB, live Play Store install detection) and `CarnotIME` (16.3 KB), disables real-time blurs, and automatically deploys the ABI-matched `carnot-memd` v0.6 daemon (`arm64-v8a` or `armeabi-v7a`) with `--gms-compliant --compute-sched` if root is present. Add `--debloat` for reversible user-0 bloat trimming.

2. **Rooted phones (Magisk / KernelSU / APatch, ARM64 + ARM32):**
   Download `carnot-kestrel-module.zip` (**49 KB**) from [GitHub Releases](https://github.com/CarnotOS/kestrel/releases) (or build locally with `./packaging/magisk-module/build_module.sh`) and flash it directly in Magisk or KernelSU. Survives every reboot with early boot MGLRU/ZRAM sysctls and persistent `carnot-memd` v0.6.

3. **Full Flashable Project Treble GSI (`arm64_bvN` and `a64_bvN` for 2 GB Go phones):**
   Build a full `fastboot flash system` image on a Linux build host with `./packaging/gsi/build_gsi.sh`.

---

## Real Impact, Measured on Constrained Hardware

Every optimization in CarnotOS is verified on a live, constrained ARM64 Android 15 target (2 CPU cores, 720x1600 display) using our open benchmark suite ([`bench/profile_device.py`](bench/profile_device.py)), which records both `dumpsys meminfo` and direct Linux kernel `/proc/<pid>/smaps_rollup` physical DRAM (`Pss` excluding `SwapPss`). No synthetic tricks, no cherry-picked runs.

### 1. 100% Play-Store / GMS-Enabled Mode at 1.5 GB Effective RAM (`mem_balloon 950`)
Apples-to-apples against untouched Stock Android 15 (both running with `com.google.android.gms`, `com.google.android.gsf`, and `com.android.vending` enabled, and 950 MB of non-compressible DRAM locked via [`bench/mem_balloon.c`](bench/mem_balloon.c)):

| Metric (1.5 GB Effective RAM, Full GMS Enabled) | Stock Android 15 | CarnotOS Kestrel v0.6 (GMS) | Impact |
|---|---:|---:|---|
| **Idle Available RAM** | `368.1 MB` | **`648.3 MB`** | **1.76x (+280.2 MB)** |
| **Avg Cold App Launch (6 apps)** | `299.7 ms` | **`203.3 ms`** | **1.47x (32.2% faster)** |
| **Avg App Resume (6 apps)** | `92.5 ms` | **`60.0 ms`** | **1.54x (35.1% faster)** |
| **Clean Scroll Jank** | `3.41%` | **`2.60%`** | **1.31x smoother** |
| **Clean Scroll p99 Frame Time** | `69 ms` | **`48 ms`** | **1.44x faster tail** |
| **Shell + Keyboard PSS** | `127.1 MB` | **`49.6 MB`** | **2.56x smaller** |
| **Post-Stress ZRAM Phys (Ratio)** | `186.9 MB` (`3.53x`) | **`134.5 MB`** (**`3.78x`**) | **1.39x less ZRAM** |
| **`carnot-memd` v0.6 Physical DRAM** | `0 MB` | **`0.64 MB`** (`22.6 KB` ARM64 / `17.3 KB` ARM32) | **0.00% PSI full stalls** |
| **Warm Multi-App Survival** | `6/6 (100%)` | **`6/6 (100%)`** | `gms.persistent` kept alive & unfrozen |

### 2. De-Googled Vanilla Kestrel at 1.5 GB Effective RAM + Extreme 1.12 GB Cliff Test
- **De-Googled v0.6 (`carnot-kestrel-v06-vanilla-1500m` vs Stock 1.5 GB):**
  - **Idle Available RAM:** **`755.1 MB`** (**2.05x** vs `368.1 MB`; Round 5 steady-state **`780.9 MB`** = **2.12x**)
  - **Clean Scroll p99 Frame Time:** **`34 ms`** vs `69 ms` (**2.03x smoother**)
  - **Avg Cold Launch / Resume:** **`190.7 ms`** (**1.57x**; Round 5 `176.8 ms` = **1.70x**) / **`67.8 ms`** (**1.36x**)
  - **Post-Stress ZRAM Phys:** **`106.0 MB`** (**`3.89x`** post-stress / **`4.02x`** idle ratio, **1.76x** smaller than Stock `186.9 MB`)
  - **Steady-State Shell + IME Physical DRAM (`smaps_rollup`):** **`14.5 MB`** (`9.6 MB` launcher + `4.9 MB` IME, **9.7x smaller** than Stock `140.5 MB`), `SystemUI` `27.3 to 46.6 MB` physical DRAM
- **Extreme 1.12 GB Cliff Test (`mem_balloon 1350`, 400 MB less RAM than Stock baseline):**
  - **Survived 6/6 apps warm (`100%`)**
  - **Cold launch `265.8 ms` on 1.12 GB** (still faster than Stock Android 15's `299.7 ms` on **1.52 GB**)
  - **Clean scroll p99 `48 ms` on 1.12 GB** (still smoother than Stock Android 15's `69 ms` on **1.52 GB**)

### 3. Empirical Android 15 UI Physical DRAM Floor (`org.carnot.nativeshell` Pure C11 `ANativeActivity`)
To probe the true thermodynamic lower bound of an installable Android 15 UI activity, [`shell/carnot-native-shell/`](shell/carnot-native-shell/) ships a zero-`classes.dex`, zero-Java-View pure C11 `ANativeActivity` (`36.3 KB` APK, `12.9 KB` stripped ARM64 `.so`, direct `ANativeWindow_lock()` `RGB_565` rendering, `155-163 ms` cold launch):

| State (`org.carnot.nativeshell` via `/proc/<pid>/smaps_rollup`) | Total Phys DRAM (`Pss`) | `Private_Dirty` | `Pss_Anon` | `Pss_File` (Zygote/ART/libc) | vs Stock NexusLauncher (`78.7 MB`) |
|---|---:|---:|---:|---:|---:|
| **Active Foreground** | **`12.13 MB`** (`12,422 KB`) | `7.86 MB` | `8.63 MB` | `3.46 MB` | **6.5x smaller** (`0.52 MB` Dalvik heap) |
| **Warm Compacted (`carnot-memd` v0.6)** | **`4.72 MB`** (`4,835 KB`) | **`472 KB (0.46 MB)`** | **`1.13 MB`** | `3.53 MB` | **16.7x smaller** |

Once compacted warm, app-private dirty DRAM collapses to **472 KB**, empirically proving that Android 15's ~4.7 MB floor is imposed by the `zygote64` fork boundary (`boot.art`, `framework.jar`, `libc.so`, `libhwui.so`) rather than app code.

### 4. Clean 2.5 GB Reference (`carnot-kestrel-v06-2500m` vs `stock-android15`)
- **Idle Available RAM:** `1,204.2 MB` up to **`1,687.8 MB`** (**1.40x**, +483.6 MB, 68.3% of total RAM free)
- **Idle Used RAM:** `1,444.7 MB` down to **`859.0 MB`** (**1.68x** reduction, 96 processes vs 139)
- **Clean Scroll p99:** `97 ms` down to **`48 ms`** (**2.02x** faster) | **ZRAM Ratio:** **`3.98x`** idle / **`3.83x`** post-stress

Full auditable progression, recursive optimization ledger, and A/B reports:
- [`results/PROGRESSION.md`](results/PROGRESSION.md) · [`results/optimization_ledger.jsonl`](results/optimization_ledger.jsonl)
- [`results/compare-v06-gms-1500m.md`](results/compare-v06-gms-1500m.md) · [`results/compare-v06-vanilla-1500m.md`](results/compare-v06-vanilla-1500m.md) · [`results/compare-v06-2500m.md`](results/compare-v06-2500m.md)

---

## Why Stock Android Stalls (and How CarnotOS v0.6 Fixes It)

On entry-level flash storage (eMMC 5.1 / entry UFS), random reads are 5,000x to 2,500,000x slower than DRAM, and 2-core to 8-core Cortex-A55 SoCs choke whenever background tasks (`dex2oat`, Play updates, GMS workers) contend with UI frames. CarnotOS v0.6 attacks both memory and compute contention across four layers while remaining 100% Play-Store and CTS compliant:

1. **`carnot-memd` v0.6: Play-Compliant Compute + Memory Hyper-Engine (`daemons/carnot-memd/`, 22.6 KB ARM64 / 17.3 KB ARM32, 0.64 MB DRAM)**
   - **Compute Scheduling & Core Isolation (`--compute-sched`):** Dynamically detects the foreground app (`oom_score_adj == 0`), boosts its main UI thread and `RenderThread` (nice `-4` floor, preserving stronger priorities) and pins them + `surfaceflinger` (`RenderEngine`, `TimerDispatch`) to interactive core affinity (`CPU 0` on 2-core, top half on 4-8 core SoCs via `sched_setaffinity`). Throttles background hogs (`dex2oat`, `installd`, `bg-dexopt`, `media.extractor`, non-foreground `com.android.vending`) to nice `+12`, background core(s), and optional cgroup v2 `cpu.max` while the screen is ON. Self-isolates `carnot-memd` to background core(s) at nice `+10`.
   - **Play-Store & GMS-Compliant Selective Compaction (`--gms-compliant`):** Never kills or freezes `com.google.android.gms.persistent` (keeping FCM push notifications reliable, applying gentle `MADV_COLD` only), while proactively compacting idle `com.android.vending`, `gms.ui`, `gms.unstable`, and non-foreground GMS workers via full-VMA chunked `process_madvise(MADV_PAGEOUT)`.
   - **Thermodynamic Memory & Real Kernel Telemetry:** Event-driven PSI (`/proc/pressure/memory`) over `epoll`, MGLRU (`min_ttl_ms=1500`), Tier-0A persistent service compaction (`SystemUI`, telecom, bluetooth, media providers), and real `/proc/<pid>/smaps_rollup` physical DRAM telemetry exported to `/data/local/tmp/carnot_memd_status.txt`.

2. **Linux 6.12+ `sched_ext` Mobile eBPF CPU Scheduler (`kernel/sched_ext/carnot_sched.bpf.c`)**
   - 3-tier strict-priority dispatch queue (DSQ) scheduler: `DSQ_INTERACTIVE` (6 ms slice for `surfaceflinger`, `RenderThread`, `InputDispatcher`, `AudioFlinger`, foreground UI, `carnot-memd`), `DSQ_NORMAL` (4 ms), and `DSQ_BACKGROUND` (1.5 ms preemptible slice for `dex2oat`, `installd`, Play updates, cached apps).
   - Immediate background preemption via cross-CPU `scx_bpf_kick_cpu(..., SCX_KICK_PREEMPT)` and `carnot_tick` slice zeroing whenever `DSQ_INTERACTIVE` is non-empty.
   - Cache-sticky core selection (`prev_cpu` preference + `SCX_DSQ_LOCAL` fast-path) to protect tiny Cortex-A55 L1/L2 caches, plus verifier-safe Binder priority inheritance (`tp_btf/binder_transaction` + `SCX_WAKE_SYNC`). Supports both Linux 6.12 (`SCX_API=612`) and 6.13+ (`SCX_API=613`).

3. **6 Play-Store & CTS-Compliant Kernel, Allocator, ART & Compositor Patches (`kernel/patches/`, `aosp-patches/`)**
   - `kernel/patches/0002-carnot-zram-multicomp-defaults.patch`: Fast LZ4 primary ZRAM + pre-armed ZSTD idle recompression (`CONFIG_ZRAM_MULTI_COMP`).
   - `kernel/patches/0003-carnot-input-touch-uclamp-boost.patch`: Lockless IRQ-safe touch input -> immediate interactive `uclamp_min` boost fast-path (bypassing PowerHAL Binder latency).
   - `kernel/patches/0004-carnot-mm-readonce-dropbehind.patch`: Sequential read-once drop-behind (4 MB threshold / 2 MB trailing deactivation) + mapped `VM_EXEC` executable code page retention under reclaim.
   - `aosp-patches/0004-bionic-scudo-aggressive-release.patch`: Tightens Scudo `DefaultReleaseToOsIntervalMs` to `250 ms` (`MinReleaseToOsIntervalMs = 100`) so freed native C++/Skia/WebView pages return 4x faster across every Play Store app.
   - `aosp-patches/0005-art-cmc-lowram-heap-utilization.patch`: Tightens ART Concurrent Mark-Compact (CMC / userfaultfd) heap target utilization to `0.78`, caps `kDefaultMaxFree` to `4 MB`, clamps low-RAM foreground heap growth multiplier to `1.25`, and defaults startup profile layout + const-string resolution in `dex2oat`.
   - `aosp-patches/0006-frameworks-base-compat-scale-policy.patch`: CTS-compliant transparent `0.8x` render-buffer downscaling (`1.25f` compat scale, cutting GPU fill-rate & DMA-BUF surface RAM by 36%) for heavy third-party apps on 1080p+ low-RAM displays, strictly bypassed under CTS/test harness, system/GMS/debuggable apps, and explicit user overrides.

4. **Zero-Dependency Bare-Metal Core Userspace (`shell/`)**
   - **`org.carnot.launcher` (`16.2 KB` APK):** Zero AndroidX/Compose, `RGB_565` CPU-canvas rendering (`hardwareAccelerated="false"`), live `BroadcastReceiver` (`ACTION_PACKAGE_ADDED`/`REMOVED`/`CHANGED`) for immediate Play Store install detection with zero `onResume()` IPC, `onTrimMemory()` release, and calm 1-line pill / expanded v0.6 physical DRAM HUD.
   - **`org.carnot.ime` (`16.3 KB` APK):** Single-View Canvas QWERTY + Symbols + number-row keyboard with Android 15 bottom-nav inset clearance, auto-caps, Caps Lock, continuous Backspace, spacebar cursor-swipe, and `onWindowHidden()` / `onTrimMemory()` paint release.
   - **`org.carnot.nativeshell` (`36.3 KB` APK, `12.9 KB` `.so`):** Pure C11 `ANativeActivity` zero-DEX micro-shell probing Android 15's physical UI DRAM floor.

Read the full first-principles design and live `SystemUI` / `system_server` memory dissection in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

---

## Repository Structure

```text
kestrel/
├── docs/                               # Architecture, microG compatibility & live verified screenshots
├── daemons/carnot-memd/                # 22.6 KB ARM64 / 17.3 KB ARM32 C11 v0.6 compute + memory engine
├── shell/
│   ├── carnot-launcher/                # 16.2 KB zero-dependency Home Shell + live Play install receiver
│   ├── carnot-ime/                     # 16.3 KB single-View Canvas Keyboard
│   └── carnot-native-shell/            # 36.3 KB pure C11 ANativeActivity DRAM floor benchmark shell
├── system/
│   └── apply_carnot_profile.sh         # Live OS deployment, compositor & freezer policy script
├── kernel/
│   ├── sched_ext/                      # Linux 6.12+ sched_ext eBPF mobile CPU scheduler (carnot_sched.bpf.c)
│   ├── configs/                        # ARM64 GKI kernel config fragment (sched_ext, MGLRU, ZRAM, EROFS)
│   └── patches/                        # 0001-0004 kernel MM, ZRAM multi-comp, touch uclamp & drop-behind
├── aosp-patches/                       # 0001-0006 AOSP 15 SystemServer, SF, Scudo, ART CMC & compat-scale
├── packaging/                          # Magisk/KernelSU module builder, USB installer & Treble GSI pipeline
├── bench/                              # 2-core constrained simulator, mem_balloon, smaps profiler & scorecard
└── results/                            # Reproducible benchmark JSON, progression log & A/B reports
```

---

## Quickstart (Reproduce Everything Locally)

Requires Android SDK (API 35 system image + build-tools), Android NDK 28+, OpenJDK 17+, and Python 3:

```bash
# 1. Create and boot the constrained 2-core ARM64 Android 15 simulator
./bench/create_avd.sh
./bench/launch_sim.sh

# 2. Capture your own Stock Android 15 baseline
python3 bench/profile_device.py --clean-idle --label stock --out results/stock.json

# 3. Build carnot-memd v0.6 + all 3 bare-metal APKs (total build time < 5s)
make -C daemons/carnot-memd all
./shell/carnot-launcher/build.sh
./shell/carnot-ime/build.sh
./shell/carnot-native-shell/build.sh

# 4. Deploy CarnotOS Kestrel v0.6 and benchmark again
./system/apply_carnot_profile.sh
python3 bench/profile_device.py --clean-idle --label carnot-kestrel-v06 --out results/carnot-kestrel-v06.json

# 5. Score & generate side-by-side engineering diff
python3 bench/scorecard.py --baseline results/stock.json --current results/carnot-kestrel-v06.json
python3 bench/compare.py results/stock.json results/carnot-kestrel-v06.json
```

---

## Kestrel Roadmap (Path to Real Low-End Phones)

We stay focused on **Kestrel** until any person with a constrained smartphone can download and run it cleanly:

| Stage | Milestone | Status |
|---|---|---|
| **Stage 1: Core Architecture** | `carnot-memd` (PSI + MGLRU + two-stage `MADV_COLD`/`MADV_PAGEOUT`), bare-metal Launcher & IME, constrained 1.5 GB & 2.5 GB benchmark suite | **Done & Verified** |
| **Stage 2: Daily-Driver & Real-Phone Installer** | ARM64 + ARM32 (`armeabi-v7a`) binaries for real 2 GB phones, daily-driver Launcher & IME UX, downloadable Magisk/KernelSU module (`49 KB`) + USB installer + GitHub Actions CI | **Done & Verified** |
| **Stage 3: Play-Store-Compliant Compute & Kernel Stack (`v0.6`)** | `carnot-memd` v0.6 foreground core isolation + selective GMS compaction (verified with full GMS at 1.5 GB), Linux 6.12+ `sched_ext` mobile eBPF scheduler, 6 CTS-compliant kernel/Scudo/ART/compat-scale patches, live Play install detection, and `4.72 MB` `ANativeActivity` floor | **Done & Verified** |
| **Stage 4: Downloadable Flashable GSI (`v1.0 Kestrel`)** | Lean `SystemUI` diet + reproducible Project Treble GSI images (`arm64_bvN` and `a64_bvN` for 2 GB devices) with pruned `system_server`, stripped kernel, and EROFS partitions ready to flash via `fastboot` | **Next (Target for v1.0)** |

---

## Contributing

CarnotOS is open source under the **Apache 2.0 License** ([`LICENSE`](LICENSE)). Every contribution should follow one rule: **prove it with numbers.** Run `bench/profile_device.py` before and after your change and include the diff in your PR.

Areas where contributors can have immediate impact:
- Testing `kernel/sched_ext/carnot_sched.bpf.c` on Linux 6.12+ ARM64 Android kernels and tuning EAS/uclamp parameters
- Replacing the 114 MB stock `SystemUI` with a lean native status bar, lockscreen, and quick settings
- Testing and profiling on real unlockable 2 GB to 4 GB smartphones (Magisk module & Treble GSI)
- Real-world Play Store and microG app compatibility benchmarks
