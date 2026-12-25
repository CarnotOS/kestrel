# CarnotOS: Kestrel (v1.1.0)

**The operating system experience every human deserves, whatever their smartphone costs.**

CarnotOS Kestrel `v1.1.0` is a **real, downloadable, compiled-from-source Android 15 operating system** shipping BOTH **`treble_arm64_bvN`** (`1.15 GiB` raw EROFS / `766 MiB` `.img.xz`) and **`treble_a64_bvN`** (`871.4 MiB` raw EROFS / `558 MiB` `.img.xz`, built specifically for 2 GB Go-class budget phones). It delivers **zero-patch cold-boot verified `974.96 MiB` Used RAM (`-469.7 MiB` vs Stock Android 15)** under enforcing SELinux, **10 zero-dependency bare-metal Carnot apps** (30-View `CarnotLauncher` v9 with 8 themes, 5 procedural 64K wallpapers, and `0.00%` idle CPU), a **`0 B` private-dirty `CarnotFrameworkOverlay` static RRO** (with cold-boot auto-bound `com.android.webview`), **native kernel PSI `epoll_wait` `carnot-memd` v0.8.1 (`0.067%` settled idle CPU, `214x` lower than v0.7)**, **live top-edge status-bar swipe-down into `CarnotSystemUI`**, **6/6 PASS (`40/40` hard gates, `0` crashes) on our 6-Stage Real-World Torture Suite**, **certificate-pinned microG readiness (`5/5` Self-Check PASS + WebView Sign-In, `0 MB` vanilla overhead)**, and a **live-booted custom ARM64 Android 15 kernel (`6.6.30-carnot-kestrel-4k+`)** delivering up to **`6.07x` live LZ4-to-ZSTD ZRAM compression**.

A smartphone is the primary computer, bank, camera, classroom, and lifeline for billions of people. Yet if you buy an entry-level phone today, the operating system itself consumes over half your memory before you open a single app. Tapping Home stalls for half a second. Opening the keyboard pushes your browser out of memory. Switching back to a message you were just typing reloads the whole app from scratch.

Global DRAM pressure and rising component costs mean 2 GB to 4 GB phones are not going away. Shipping bloated software onto constrained silicon and calling it "good enough for a budget phone" is an engineering failure, not a law of physics.

**CarnotOS** starts from first principles. Named after the Carnot limit (the fundamental physical ceiling of efficiency in thermodynamics), CarnotOS treats every megabyte of RAM, every millisecond of frame pacing, and every flash read as precious. Eliminate systemic drag from the kernel up through the shell and core apps while keeping **100% Android SDK/NDK/CTS and Google Play Store compliance**, and two things happen at once: a constrained 2 GB phone becomes genuinely smooth, and high-end hardware feels instantaneous.

<p align="center">
  <img src="docs/kestrel-v06-gms.png" alt="CarnotOS Kestrel Play-Store/GMS-compliant shell running live" width="210" />
  &nbsp;
  <img src="docs/kestrel-sysui.png" alt="CarnotSystemUI Control Center and Notification Shade" width="210" />
  &nbsp;
  <img src="docs/kestrel-files.png" alt="Carnot Files bare-metal OLED file manager" width="210" />
  &nbsp;
  <img src="docs/kestrel-calc.png" alt="Carnot Calc bare-metal expression evaluator" width="210" />
</p>
<p align="center">
  <em>CarnotOS Kestrel v0.7 live on constrained Android 15: Launcher (16.2 KB), CarnotSystemUI Control Center (20.2 KB, 30 views vs 1,305 stock), Carnot Files (20.2 KB), Carnot Calc (16.2 KB), plus Carnot Clock (20.2 KB) &amp; CarnotIME (16.3 KB).</em>
</p>

---

## Download & Flash CarnotOS Kestrel v1.1.0

All compiled `v1.1.0` binaries, SHA-256 checksums, all 11 bare-metal APKs, `CarnotFrameworkOverlay.apk` static RRO, Magisk/KernelSU module, custom ARM64 kernel, and BOTH standalone Project Treble GSIs (`arm64_bvN` + `a64_bvN`) are published on [GitHub Releases (`v1.1.0-kestrel`)](https://github.com/CarnotOS/kestrel/releases/tag/v1.1.0-kestrel):

1. **Full Flashable Standalone ROMs (Project Treble GSI, Android 15 EROFS, microG-Ready):**
   - **64-bit ARM64 phones (3 GB to 8 GB RAM):** `carnot-kestrel-treble_arm64_bvN-vanilla.img.xz` (**`766 MiB`** compressed / **`1.15 GiB`** raw EROFS `lz4hc,9`, **zero-patch cold-boot verified**)
   - **2 GB Go-class budget phones (64-bit kernel / 32-bit userspace):** `carnot-kestrel-treble_a64_bvN-vanilla.img.xz` (**`558 MiB`** compressed / **`871.4 MiB`** raw EROFS `lz4hc,9`, `go_2gb` Dalvik/HWUI budget)
   - Both images are pure vanilla (`0 MB` GMS overhead) compiled from AOSP `android-15.0.0_r26` + TrebleDroid `android-15.0` with all 7 CTS-compliant CarnotOS patches (`0001` v2 pruning 13+ optional SystemServer services & capping Binder threads to 16, `0002`, `0003` v2 status-bar swipe-down redirect to `CarnotSystemUI`, `0004..0007`), PID 1 `carnot-memd` v0.8.1 with native kernel PSI `epoll_wait` in enforcing SELinux (`u:r:carnot_memd:s0`), `carnot-debloat.rc` cold-boot telemetry/NNAPI diet, `CarnotFrameworkOverlay` static RRO (auto-binding `com.android.webview`), certificate-pinned microG signature spoofing (`5/5` official microG Self-Check PASS + WebView Sign-In), and all **10 bare-metal Carnot apps** (`Launcher`, `IME`, `SystemUI`, `Settings`, `Gallery`, `Messages`, `Phone`, `Files`, `Clock`, `Calc`).
   ```bash
   # Check your phone's exact Treble target (arm64_bvN vs a64_bvN) safely over USB first:
   ./tools/check-device.sh

   # Verify checksum, decompress, and flash via fastbootd:
   sha256sum -c carnot-kestrel-treble_arm64_bvN-vanilla.img.xz.sha256
   unxz -k carnot-kestrel-treble_arm64_bvN-vanilla.img.xz
   fastboot reboot fastboot
   fastboot flash system carnot-kestrel-treble_arm64_bvN-vanilla.img
   fastboot -w && fastboot reboot
   ```
   See the complete device-check (`Treble Info`), bootloader unlock, `arm64_bvN` vs `a64_bvN`, drop-in microG, and recovery guide in [`packaging/gsi/FLASHING.md`](packaging/gsi/FLASHING.md). To boot the standalone GSI + custom kernel locally on macOS/Linux in Android Emulator without touching your SDK images, run `./tools/boot-gsi-emulator.sh`.

2. **Custom ARM64 Android 15 Kernel (`6.6.30-carnot-kestrel-4k+`, `34.5 MiB`):**
   Download `carnot-android15-6.6.30-arm64-Image` and `.sha256` from [`v1.1.0-kestrel`](https://github.com/CarnotOS/kestrel/releases/tag/v1.1.0-kestrel). Live-booted on Android 15 ARM64 with all stock `goldfish_*` / `virtio_*` modules intact, built-in `CONFIG_ZRAM_MULTI_COMP=y` (`lz4` primary + `zstd` idle recompression -> up to `6.07x` live ZRAM ratio), `CONFIG_LRU_GEN=y`, lockless touch-to-uclamp boost (`80 ms` / `512`), and sequential read-once drop-behind.

3. **Rooted phones (Magisk / KernelSU / APatch, ARM64 + ARM32):**
   Download `carnot-kestrel-module.zip` (containing dual-ABI `carnot-memd` v0.8.1 + core bare-metal APKs) and individual APKs / `CarnotFrameworkOverlay.apk` from [`v1.1.0-kestrel`](https://github.com/CarnotOS/kestrel/releases/tag/v1.1.0-kestrel) (or build locally with `./packaging/magisk-module/build_module.sh`) and flash directly in Magisk or KernelSU. For live runtime tuning on any rooted Android 15 device without reflashing, run `./system/apply_carnot_10x_live.sh` (fully reversible via `--revert`).

4. **Any Android 10 to 15 phone (no root or unlocked bootloader required):**
   Enable USB Debugging, plug your phone into a computer, and run:
   ```bash
   ./packaging/install-usb.sh --core-apps
   ```
   Installs `CarnotLauncher` (30-View Canvas home shell with 8 themes & 5 procedural 64K art styles), `CarnotIME` (11.0 MiB single-View Canvas keyboard), and bare-metal utility apps. Disables real-time blurs and automatically deploys the ABI-matched `carnot-memd` v0.8.1 daemon (`arm64-v8a` or `armeabi-v7a`) with `--gms-compliant --compute-sched` if root is present. Add `--debloat` for reversible user-0 bloat trimming.

---

## Real Impact, Measured on Constrained Hardware

Every optimization in CarnotOS is verified on a live, constrained ARM64 Android 15 target (2 CPU cores, 720x1600 display) using our open benchmark suite ([`bench/profile_device.py`](bench/profile_device.py)), which records both `dumpsys meminfo` and direct Linux kernel `/proc/<pid>/smaps_rollup` physical DRAM (`Pss` excluding `SwapPss`). No synthetic tricks, no cherry-picked runs.

### 1. Stage 3 Daily-Driver Suite & `CarnotSystemUI` at 1.5 GB Effective RAM (`mem_balloon 950`)
Measured head-to-head on 1.5 GB effective RAM under `carnot-memd` v0.7 ([`results/stage3-daily-driver-1500m.json`](results/stage3-daily-driver-1500m.json)):

| Role | Stock Android 15 | Stock Cold / Active FG / Warm BG DRAM | CarnotOS v0.7 (APK Size) | Carnot Cold / Active FG / Warm BG DRAM | Impact |
|---|---|---:|---|---:|---|
| **File Manager** | `DocumentsUI` (`174 Views`) | `203 ms` / `33.50 MB` / `13.18 MB` | `Carnot Files` (`20.2 KB`, `57 Views`) | **`90 ms`** / **`13.68 MB`** / **`6.14 MB`** (`20 KB` dirty) | **2.26x faster / 2.45x FG / 2.15x BG** |
| **Clock / Timer** | `DeskClock` (`87 Views`) | `172 ms` / `36.55 MB` / `17.02 MB` | `Carnot Clock` (`20.2 KB`, `44 Views`) | **`73 ms`** / **`14.22 MB`** / **`6.91 MB`** (`0.57 MB` dirty) | **2.36x faster / 2.57x FG / 2.46x BG** |
| **Calculator** | Stock Calculator | `~30-35 MB` | `Carnot Calc` (`16.2 KB`, `44 Views`) | **`61 ms`** / **`12.86 MB`** / **`6.40 MB`** (`0.74 MB` dirty) | **~2.5x FG / ~5x BG** |
| **Control Center / SystemUI** | `com.android.systemui` (`1,305 Views`, `7 roots`) | `118.3 MB` PSS (`~100-114 MB` uncompacted) | `Carnot SystemUI` (`20.2 KB`, `30 Views`, `1 root`) | **`53 ms`** / **`14.27 MB`** (`15.77 MB` protected core) | **7.6x smaller PSS / 43.5x fewer Views** |
| **Home Launcher** | `NexusLauncher` | `70.75-78.7 MB` | `Carnot Launcher` (`16.2 KB`, `26 Views`) | `16.28 MB` fresh (`9.6 MB` steady) | **4.3x-8.2x smaller** |
| **Keyboard (IME)** | `Gboard / LatinIME` | `56.3-61.8 MB` idle | `Carnot IME` (`16.3 KB`, `24 Views`) | `15.87 MB` fresh (`4.9 MB` steady) | **3.5x-12.6x smaller** |

- **All 3 Core Apps (`Files + Clock + Calc`) warm simultaneously:** **`19.45 MB`** total physical DRAM, less than half of Stock `DeskClock` alone (`36.55 MB`).
- **Full 6-App Daily-Driver Suite (`Launcher + IME + SystemUI + Files + Clock + Calc`):** **`67.37 MB`** combined physical DRAM vs **`~332 MB`** Stock (**4.9x smaller**).

<p align="center">
  <img src="docs/kestrel-clock.png" alt="Carnot Clock, Stopwatch and Timer" width="240" />
  &nbsp;&nbsp;
  <img src="docs/kestrel-live.png" alt="Carnot Launcher and Canvas Keyboard" width="240" />
</p>

### 2. 100% Play-Store / GMS-Enabled Mode at 1.5 GB Effective RAM (`mem_balloon 950`)
Apples-to-apples against untouched Stock Android 15 (both running with `com.google.android.gms`, `com.google.android.gsf`, and `com.android.vending` enabled, and 950 MB of non-compressible DRAM locked via [`bench/mem_balloon.c`](bench/mem_balloon.c)):

| Metric (1.5 GB Effective RAM, Full GMS Enabled) | Stock Android 15 | CarnotOS Kestrel (GMS) | Impact |
|---|---:|---:|---|
| **Idle Available RAM** | `368.1 MB` | **`648.3 MB`** | **1.76x (+280.2 MB)** |
| **Avg Cold App Launch (6 apps)** | `299.7 ms` | **`203.3 ms`** | **1.47x (32.2% faster)** |
| **Avg App Resume (6 apps)** | `92.5 ms` | **`60.0 ms`** | **1.54x (35.1% faster)** |
| **Clean Scroll Jank** | `3.41%` | **`2.60%`** | **1.31x smoother** |
| **Clean Scroll p99 Frame Time** | `69 ms` | **`48 ms`** | **1.44x faster tail** |
| **Shell + Keyboard PSS** | `127.1 MB` | **`49.6 MB`** | **2.56x smaller** |
| **Post-Stress ZRAM Phys (Ratio)** | `186.9 MB` (`3.53x`) | **`134.5 MB`** (**`3.78x`**) | **1.39x less ZRAM** |
| **`carnot-memd` Physical DRAM** | `0 MB` | **`0.64 MB`** (`23.3 KB` ARM64 / `18.2 KB` ARM32) | **0.00% PSI full stalls** |
| **Warm Multi-App Survival** | `6/6 (100%)` | **`6/6 (100%)`** | `gms.persistent` kept alive & unfrozen |

### 3. De-Googled Vanilla Kestrel (1.5 GB), Extreme 1.12 GB Cliff & `ANativeActivity` DRAM Floor
- **De-Googled Vanilla 1.5 GB (`carnot-kestrel-v06-vanilla-1500m`):** **`755.1 MB`** available RAM (**2.05x**; Round 5 peak `780.9 MB` = **2.12x**), **`34 ms`** clean p99 (**2.03x** smoother), **`190.7 ms`** cold (**1.57x**), **`106.0 MB`** post-stress ZRAM (`4.02x` idle / `3.89x` post-stress ratio, **1.76x** smaller).
- **Extreme 1.12 GB Cliff Test (`mem_balloon 1350`, 400 MB less RAM than Stock):** **6/6 apps survived warm (`100%`)**, `265.8 ms` cold launch & `48 ms` clean p99 (still faster and smoother than Stock Android 15 on 1.52 GB!).
- **Empirical Android 15 UI Physical DRAM Floor (`org.carnot.nativeshell`, pure C11 `ANativeActivity`, `36.3 KB` APK, 0 DEX, 0 Java Views):** **`4.72 MB`** compacted warm (`472 KB` `Private_Dirty`, `1.13 MB` `Pss_Anon`, **16.7x smaller** than Stock NexusLauncher) and **`12.13 MB`** active foreground (`0.52 MB` Dalvik heap, **6.5x smaller**).
- **Clean 2.5 GB Reference (`carnot-kestrel-v06-2500m` vs `stock-android15`):** `1,687.8 MB` available RAM (**1.40x**), `859.0 MB` used RAM (**1.68x**), `48 ms` vs `97 ms` p99 (**2.02x**), `3.98x` ZRAM ratio.

### 4. Zero-Patch Live-Booted Standalone GSIs (`v1.1.0-kestrel`), 6/6 Stress Proof & Custom ARM64 Kernel
- **Zero-Patch Standalone `v1.1.0-kestrel` Cold Boot (`results/v110-verification-proof.txt`, `results/gsi-v110-arm64-verified.json`):**
  - Fresh `-wipe-data` cold boot on Pixel 3a (`1080x2220`) under **`getenforce=Enforcing`** with zero runtime patches, zero bind-mounts, and zero post-boot scripts (`26/26 PASS` on both `treble_arm64_bvN` and `treble_a64_bvN`).
  - **Clean-Idle Standalone Cold-Boot RAM (2.5 GB):** **`Used RAM = 974.96 MiB`** (**`-469.7 MiB` vs Stock Android 15's `1,444.7 MiB`** and `-25.2 MiB` below `v1.0.1`), `Free RAM = 1,541.28 MiB`, `MemAvailable = 1,440.89 MiB`, `Slab = 173.10 MiB`, `PageTables = 63.01 MiB`, `116` userspace processes, `1,521` total threads (`-147` threads vs `v1.0.1`), `GMS = 0 MB`.
  - **Native Kernel PSI `epoll_wait` (`carnot-memd` v0.8.1):** Runs as PID 1 `u:r:carnot_memd:s0` with `CAP_SYS_RESOURCE` (`wchan=do_epoll_wait` on `/proc/pressure/memory`, `664 KiB` PSS) at **`0.067%` settled idle CPU** (**`214x` lower** than v0.7's `14.30%`).
  - **Cold-Boot Telemetry Diet (`carnot-debloat.rc`):** All 8 telemetry and sample NNAPI HAL services (`traced`, `traced_probes`, `statsd`, `incidentd`, `storaged`, 3x NNAPI sample HALs) stopped cleanly at boot (`0` live processes); cold-boot `logd` PSS dropped `8.09 -> 3.74 MiB`, `dalvik.vm.heaptargetutilization=0.78`, `ro.sys.fw.bg_apps_limit=24`.
  - **Patch `0003` v2 Status-Bar Swipe-Down & `CarnotFrameworkOverlay` RRO:** Physical top-edge swipe-down from unlocked `CarnotLauncher` (30 Views) launches `CarnotSystemUI` (`org.carnot.sysui/.CarnotPanelActivity`) directly; `[x] org.carnot.overlay.framework` (`0 B` private dirty RAM) auto-binds `com.android.webview` (`128.0.6613.88`, `relros: 1/1`) on cold boot.
  - **Official microG `v0.3.19.252432` Drop-In Self-Check (`5/5 PASS` + WebView Sign-In):** Plain `adb install` passes all 5 core signature-spoofing checks and opens `LoginActivity` with **0 crashes** (`logcat -b crash` completely empty).
- **6-Stage Real-World Budget Smartphone Torture Suite (`results/stress-test-full-scorecard.md`, 6/6 Stages, 40/40 Hard Gates PASS):**
  - **Stage 1 (`1.5 -> 1.12 -> 1.0 GB` RAM Cliff):** `7/7` Carnot apps survived warm across ALL 3 memory tiers (even at `1.0 GB` effective RAM!), `6.07x` raw ZRAM, `0.01s` PSI recovery, `0` crashes/ANRs.
  - **Stage 2 (100 Rapid App Switches @ 1.5 GB):** Resume `p50=32.0 ms`, `p95=65.2 ms`, `p99=68.0 ms`, `0.0%` cold relaunches, `1.59%` jank, `18.0 ms` p99 across 126 real frames.
  - **Stage 3 (`512 MB` Spike + 4-Thread CPU/I/O Burn + 60 Scrolls):** `24.0 ms` p99, `0.35%` jank across 578 real frames, `fg_nice=-10`, `0` OOM kills.
  - **Stage 4 (`CarnotIME` v5 Torture @ 1.5 GB):** Pop-up `p95=30.0 ms` / `max=30.0 ms`, `0` dropped taps, `11.01 MiB` active / `10.98 MiB` hidden (`5.79 MiB` PrivDirty).
  - **Stage 5 (40x Theme x 64K Art Thrash, `CarnotLauncher` v9):** `-0.17 MiB` Dirty+Swap delta, `+0.00 MiB` Dalvik delta, `-1` Local Binder delta (`19 -> 18`), `32` Views, `0.00%` idle CPU.
  - **Stage 6 (Post-Torture Recovery):** `carnot-memd` `0.00%` idle CPU, `97.0%` `MemAvailable` recovery, `0` zombies, `0` crashes (`run_total=0`), `0` ANRs, `0` kernel Oops.
- **2 GB Go-Class `treble_a64_bvN` Standalone GSI (`results/gsi-v110-a64-verified.json`, `results/gsi-v110-erofs-a64.txt`):**
  - **`913,698,816 B` (`871.4 MiB`)** raw EROFS `lz4hc,9` / **`558 MiB`** `.img.xz`, `26/26 PASS`, `carnot-memd` v0.8.1 `22,776 B` ELF32 ARM with `security.selinux=u:object_r:carnot_memd_exec:s0` + `CAP_SYS_RESOURCE`, `ro.carnot.profile=go_2gb`, all 10 Carnot APKs + `CarnotFrameworkOverlay` + `carnot-debloat.rc`, zero GMS bloat.
- **Live-Booted Custom Kernel (`6.6.30-carnot-kestrel-4k+`, `34.5 MiB`, [`results/custom-kernel-boot-verified.txt`](results/custom-kernel-boot-verified.txt)):**
  - Booted cleanly to `sys.boot_completed=1` on Android 15 ARM64 with all stock `goldfish_*` and `virtio_*` modules loaded (`CONFIG_ZRAM=y`, `CONFIG_ZRAM_MULTI_COMP=y`, `CONFIG_LRU_GEN=y`, `CONFIG_EROFS_FS=y`, `carnot_touch_boost_ms=80`, `carnot_touch_uclamp_min=512`), lifting live ZRAM compression up to **`6.07x`** raw (`5.15x` steady).

Full auditable progression, torture test scorecard, 10x live benchmark, and build proofs:
- [`results/v110-verification-proof.txt`](results/v110-verification-proof.txt) · [`results/stress-test-full-scorecard.md`](results/stress-test-full-scorecard.md) · [`results/benchmark-10x-before-after.md`](results/benchmark-10x-before-after.md) · [`results/gsi-v110-arm64-verified.json`](results/gsi-v110-arm64-verified.json) · [`results/gsi-v110-a64-verified.json`](results/gsi-v110-a64-verified.json)
- [`results/PROGRESSION.md`](results/PROGRESSION.md) · [`results/v101-verification-proof.txt`](results/v101-verification-proof.txt) · [`results/custom-kernel-boot-verified.txt`](results/custom-kernel-boot-verified.txt)
- [`results/stage3-daily-driver-1500m.json`](results/stage3-daily-driver-1500m.json) · [`results/optimization_ledger.jsonl`](results/optimization_ledger.jsonl)
- [`results/compare-v06-gms-1500m.md`](results/compare-v06-gms-1500m.md) · [`results/compare-v06-vanilla-1500m.md`](results/compare-v06-vanilla-1500m.md) · [`results/compare-v06-2500m.md`](results/compare-v06-2500m.md)

---

## Architecture: Kernel Up Through Core Apps (100% Play-Store & CTS Compliant)

1. **`carnot-memd` v0.8.1: Event-Driven Compute + Memory Hyper-Engine (`daemons/carnot-memd/`, 26.6 KB ARM64 / 21.5 KB ARM32)**
   - **Native Kernel PSI `epoll_wait` & 214x Idle CPU Cut:** Sleeps in `do_epoll_wait` on `/proc/pressure/memory` (`CAP_SYS_RESOURCE`, `15s` screen-on / `60s` screen-off adaptive timeout), uses a per-PID dirty-RSS gate (`>= 2,048 KiB`), skips `pid < 300` kernel threads, and delta-gates ZRAM compaction (`>= 4 MiB`) and ZSTD recompression (`>= 16 MiB`, `300s` cooldown) -> **`0.067%` settled idle CPU**.
   - **Tier-0B Hog Compaction & Compute Core Isolation (`--compute-sched`):** Compacts background `android.ext.services`, `com.android.telephony.qns`, and background `com.android.settings`, applies gentle `MADV_COLD` on idle `system_server` / media daemons, pins all 10 Carnot apps + `surfaceflinger` onto interactive big cores (`cpu_capacity`-aware), and packs `dex2oat`/`installd` strictly onto efficiency little cores.
   - **Interactive Core Protection & Custom Kernel Auto-Detection:** Never kills or freezes `com.google.android.gms.persistent` (FCM push safe); auto-detects `CONFIG_ZRAM_MULTI_COMP`, touch-boost patch 0003, and Linux 6.12+ `sched_ext`. Includes host unit tests (`make test`) and on-device `--dry-run-self-test`.

2. **Custom ARM64 GKI Kernel Builder & Linux 6.12+ `sched_ext` eBPF Scheduler (`kernel/`, `.github/workflows/build-kernel.yml`)**
   - **Bootable Android 15 `android15-6.6` ARM64 GKI Profile (`carnot_arm64_6.6_emu.fragment`) + Non-KMI Production Strip (`carnot_arm64_nokmi.fragment`):** Preserves GKI KMI ABI compatibility (`CONFIG_MODVERSIONS=y`) on `6.6-emu` while compiling `CONFIG_ZRAM_MULTI_COMP=y`, `CONFIG_CRYPTO_ZSTD=y`, `CONFIG_LRU_GEN=y`, `CONFIG_PSI=y`, and `CONFIG_EROFS_FS=y` built-in; `carnot_arm64_nokmi.fragment` adds `HZ=100`, no `DEBUG_FS`/`FTRACE`/`KASAN`, and `ZRAM_WRITEBACK` for real devices.
   - **Linux 6.12+ `sched_ext` Mobile eBPF Scheduler (`kernel/sched_ext/carnot_sched.bpf.c`):** 3-lane Interactive/Normal/Background DSQ with immediate `SCX_KICK_PREEMPT`, Cortex-A55 cache-sticky `prev_cpu` fast-path, and Binder priority inheritance (`SCX_API=612` & `613`).
   - **4 Kernel MM & Compute Patches (`kernel/patches/0001..0004`):** Low-RAM VM/MGLRU defaults, LZ4+ZSTD multi-comp defaults, lockless touch-to-uclamp fast-path, and sequential read-once drop-behind + `VM_EXEC` executable code protection.

3. **Turnkey Project Treble GSI Pipeline, Static Framework RRO & 7 CTS-Compliant AOSP Patches (`packaging/gsi/`, `aosp-patches/`)**
   - Complete AOSP 15 Soong vendor overlay (`packaging/gsi/vendor_carnot/Android.bp`), enforcing least-privilege SELinux policy (`carnot_memd.te` with `/proc` `dontaudit` + `sys_resource` for PSI `epoll_wait`, zero `permissive`/`dac_override`), `carnot-debloat.rc` cold-boot telemetry/NNAPI diet, `CarnotFrameworkOverlay` static RRO (`0 B` private dirty RAM, restyling dialogs/sheets/volume HUD and auto-binding `com.android.webview`), `treble_arm64_bvN` + `treble_a64_bvN` targets, post-build EROFS xattr verifier (`verify_gsi_image.py`), and `FLASHING.md`.
   - 7 surgical AOSP patches (`aosp-patches/0001..0007`): minimal `SystemServer` v2 (13+ optional services pruned, Binder thread cap 16, `DreamManagerService` preserved), zero-blur `SurfaceFlinger`, lean `SystemUI` v2 with unlocked top-edge status-bar swipe-down redirect to `CarnotSystemUI`, Scudo 250 ms OS page release, ART CMC 0.78 heap utilization, transparent `0.8x` compat render-buffer downscaling, and certificate-pinned microG signature spoofing.

4. **10 Zero-Dependency Bare-Metal Daily-Driver APKs + C11 Floor Shell (`shell/`, `apps/`)**
   - `CarnotLauncher` (30-View single-Canvas tiles, 8 themes `A1..B4` x 5 procedural 64K wallpapers, `0.00%` idle CPU), `CarnotIME` (`RGB_565` Canvas keyboard, `10.98 MiB` hidden, `30 ms` pop-up), `CarnotSystemUI` (Control Center + `NotificationListenerService`, 30 views), `CarnotSettings` (8-theme visual hub + Advanced fallback), `CarnotGallery` (`RGB_565` photo viewer), `CarnotMessages` (SMS + India Smart OTP inbox), `CarnotPhone` (unified T9 dialer/recents/contacts), `CarnotFiles`, `CarnotClock`, `CarnotCalc`, and `CarnotNativeShell` (pure C11 `ANativeActivity`).

Read the full first-principles architecture in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) and flashing guide in [`packaging/gsi/FLASHING.md`](packaging/gsi/FLASHING.md).

---

## Repository Structure

```text
kestrel/
├── docs/                               # Architecture, microG compatibility & live verified screenshots
├── daemons/carnot-memd/                # 26.6 KB ARM64 / 21.5 KB ARM32 C11 v0.8.1 PSI epoll engine + tests
├── shell/
│   ├── carnot-launcher/                # 30-View Canvas Home Shell (8 themes x 5 64K arts, 0.00% idle CPU)
│   ├── carnot-ime/                     # RGB_565 single-View Canvas Keyboard (10.98 MiB hidden, 30 ms pop-up)
│   └── carnot-native-shell/            # Pure C11 ANativeActivity DRAM floor benchmark shell
├── apps/
│   ├── carnot-sysui/                   # Bare-metal Control Center + Notification Shade (status-bar hook)
│   ├── carnot-settings/                # Visual-first 8-Theme Settings Hub + stock Advanced fallback
│   ├── carnot-gallery/                 # RGB_565 Photo Gallery with instant hidden-state bitmap release
│   ├── carnot-messages/                # SMS & India Smart OTP Inbox
│   ├── carnot-phone/                   # Unified T9 Dialer, Recents & Contacts (preserves stock InCallService)
│   ├── carnot-files/                   # Bare-metal File Manager + monospace text preview
│   ├── carnot-clock/                   # Bare-metal Clock, Stopwatch & Timer (0% background CPU)
│   └── carnot-calc/                    # Bare-metal recursive-descent Expression Evaluator (50 unit tests)
├── system/
│   ├── apply_carnot_10x_live.sh        # Reversible live 10x telemetry/logd/WebView/NNAPI diet script
│   └── apply_carnot_profile.sh         # Live OS deployment, compositor & freezer policy script
├── kernel/
│   ├── sched_ext/                      # Linux 6.12+ sched_ext eBPF mobile CPU scheduler (carnot_sched.bpf.c)
│   ├── configs/                        # Bootable 6.6-emu GKI, non-KMI production strip & 6.12-scx fragments
│   ├── patches/                        # 0001-0004 KMI-safe VM, ZRAM multi-comp, touch uclamp & drop-behind
│   └── apply_patches.sh                # Resilient patch orchestrator + self-test
├── aosp-patches/                       # 0001-0007 AOSP 15 SystemServer v2, SF, SystemUI v2, Scudo, ART & microG
├── tools/                              # Non-destructive GSI emulator repacker/booter & read-only USB phone checker
├── packaging/
│   ├── magisk-module/                  # Flashable Magisk/KernelSU module builder (dual-ABI + APKs)
│   ├── install-usb.sh                  # Non-root & rooted USB installer (--core-apps, --debloat)
│   └── gsi/                            # Treble GSI Soong overlay, CarnotFrameworkOverlay RRO, SELinux & FLASHING.md
├── bench/                              # 6-Stage torture suite (carnot_stress_test.sh), mem_balloon & smaps profiler
└── results/                            # Reproducible benchmark JSON, 6/6 torture scorecard & v1.1.0 proofs
```

---

## Quickstart (Reproduce Everything Locally)

Requires Android SDK (API 35 system image + build-tools), Android NDK 28+, OpenJDK 17+, and Python 3:

```bash
# 1. Create and boot the constrained 2-core ARM64 Android 15 simulator
./bench/create_avd.sh
./bench/launch_sim.sh

# 2. Build & test carnot-memd v0.7 + all 7 bare-metal APKs (total build time < 8s)
make -C daemons/carnot-memd all test
for s in shell/*/build.sh apps/*/build.sh; do ./"$s"; done

# 3. Deploy CarnotOS Kestrel v0.7 and benchmark
./system/apply_carnot_profile.sh
python3 bench/profile_device.py --clean-idle --label carnot-kestrel-v07 --out results/carnot-kestrel-v07.json

# 4. Validate GSI overlay & kernel patch self-tests
python3 packaging/gsi/verify_gsi_image.py --self-test
python3 packaging/gsi/verify_gsi_image.py --check-overlay .
./kernel/apply_patches.sh --self-test
```

---

## Kestrel Roadmap

| Stage | Milestone | Status |
|---|---|---|
| **Stage 1: Core Architecture** | `carnot-memd` (PSI + MGLRU + two-stage `MADV_COLD`/`MADV_PAGEOUT`), bare-metal Launcher & IME, constrained 1.5 GB & 2.5 GB benchmark suite | **Done & Verified** |
| **Stage 2: Daily-Driver & Real-Phone Installer** | ARM64 + ARM32 (`armeabi-v7a`) binaries, Magisk/KernelSU module + USB installer + GitHub Actions CI | **Done & Verified** |
| **Stage 3: Play-Compliant Compute, Core Apps, Kernel & Treble GSI (`v0.7`)** | `carnot-memd` v0.7 core isolation + GMS compaction + custom kernel auto-detection, 4 bare-metal apps (`CarnotSystemUI`, `CarnotFiles`, `CarnotClock`, `CarnotCalc`: 4.9x smaller suite), Linux 6.12+ `sched_ext`, KMI-safe Android 15 6.6 ARM64 kernel CI builder, and turnkey Project Treble GSI Soong/SELinux pipeline | **Done & Verified** |
| **Stage 4: Downloadable Flashable GSIs (`v1.0.1 Kestrel`)** | Zero-patch live-booted standalone Android 15 Project Treble GSIs (`treble_arm64_bvN` 778 MiB + `treble_a64_bvN` 571 MiB for 2 GB Go phones, both `25/25` verified under enforcing SELinux), `5/5` official microG Self-Check PASS, live-booted `6.6.30-carnot-kestrel-4k+` custom ARM64 kernel (`5.15x` live ZSTD ZRAM), and `tools/` emulator/device kit published on GitHub Releases (`v1.0.1-kestrel`) | **Done & Verified** |
| **Stage 5: 10-App Visual Overhaul, 214x Idle CPU Cut & 6/6 Stress-Verified GSIs (`v1.1.0 Kestrel`)** | 10 zero-dependency bare-metal apps (`CarnotLauncher` v9 30-View / `0.00%` idle, `CarnotIME` v5 `10.98 MiB`, `Settings`, `Gallery`, `Messages`, `Phone`, `SystemUI`, `Files`, `Clock`, `Calc`), `0 B` `CarnotFrameworkOverlay` static RRO auto-binding `com.android.webview`, `carnot-memd` v0.8.1 native PSI `epoll_wait` (`0.067%` idle CPU), `carnot-debloat.rc` cold-boot diet (`974.96 MiB` Used RAM = `-469.7 MiB` vs Stock), Patch `0003` v2 status-bar swipe-down into `CarnotSystemUI`, `40/40` (`6/6`) torture suite PASS, and `v1.1.0-kestrel` dual GSIs (`766 MiB` arm64 + `558 MiB` a64) | **Done & Verified** |

---

## Contributing

CarnotOS is open source under the **Apache 2.0 License** ([`LICENSE`](LICENSE)). Every contribution should follow one rule: **prove it with numbers.** Run `bench/profile_device.py` before and after your change and include the diff in your PR.
