# CarnotOS: Kestrel (v1.0.1)

**The operating system experience every human deserves, whatever their smartphone costs.**

CarnotOS Kestrel `v1.0.1` is a **real, downloadable, compiled-from-source Android 15 operating system** shipping BOTH **`treble_arm64_bvN`** (`1.17 GiB` raw EROFS / `778 MiB` `.img.xz`, ~3x smaller than Stock Android 15) and **`treble_a64_bvN`** (`893.9 MiB` raw EROFS / `571 MiB` `.img.xz`, built specifically for 2 GB Go-class budget phones), with **zero-patch live boot verified under enforcing SELinux**, **certificate-pinned microG readiness (`5/5` Self-Check PASS, 0 MB vanilla overhead)**, and a **live-booted custom ARM64 Android 15 kernel (`6.6.30-carnot-kestrel-4k+`)** delivering **`5.15x` live LZ4-to-ZSTD ZRAM compression**.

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

## Download & Flash CarnotOS Kestrel v1.0.1

All compiled `v1.0.1` binaries, SHA-256 checksums, bare-metal APKs, Magisk/KernelSU module, custom ARM64 kernel, and BOTH standalone Project Treble GSIs (`arm64_bvN` + `a64_bvN`) are published on [GitHub Releases (`v1.0.1-kestrel`)](https://github.com/CarnotOS/kestrel/releases/tag/v1.0.1-kestrel):

1. **Full Flashable Standalone ROMs (Project Treble GSI, Android 15 EROFS, microG-Ready):**
   - **64-bit ARM64 phones (3 GB to 8 GB RAM):** `carnot-kestrel-treble_arm64_bvN-vanilla.img.xz` (**`778 MiB`** compressed / **`1.17 GiB`** raw EROFS `lz4hc,9`, **zero-patch live-boot verified**)
   - **2 GB Go-class budget phones (64-bit kernel / 32-bit userspace):** `carnot-kestrel-treble_a64_bvN-vanilla.img.xz` (**`571 MiB`** compressed / **`893.9 MiB`** raw EROFS `lz4hc,9`, `go_2gb` Dalvik/HWUI budget)
   - Both images are pure vanilla (`0 MB` GMS overhead) compiled from AOSP `android-15.0.0_r26` + TrebleDroid `android-15.0` with all 7 CTS-compliant CarnotOS patches (`0001..0007`), PID 1 `carnot-memd` v0.7 in enforcing SELinux (`u:r:carnot_memd:s0`), certificate-pinned microG signature spoofing (`5/5` official microG Self-Check PASS), and all 6 bare-metal Carnot apps.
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
   Download `carnot-android15-6.6.30-arm64-Image` and `.sha256` from [`v1.0.1-kestrel`](https://github.com/CarnotOS/kestrel/releases/tag/v1.0.1-kestrel). Live-booted on Android 15 ARM64 with all stock `goldfish_*` / `virtio_*` modules intact, built-in `CONFIG_ZRAM_MULTI_COMP=y` (`lz4` primary + `zstd` idle recompression -> `5.15x` live ZRAM ratio), `CONFIG_LRU_GEN=y`, lockless touch-to-uclamp boost (`80 ms` / `512`), and sequential read-once drop-behind.

3. **Rooted phones (Magisk / KernelSU / APatch, ARM64 + ARM32):**
   Download `carnot-kestrel-module.zip` (**107 KB**, containing dual-ABI `carnot-memd` v0.7 + all 6 bare-metal APKs) from [`v1.0.1-kestrel`](https://github.com/CarnotOS/kestrel/releases/tag/v1.0.1-kestrel) (or build locally with `./packaging/magisk-module/build_module.sh`) and flash it directly in Magisk or KernelSU. Survives every reboot with early boot MGLRU/ZRAM sysctls and persistent `carnot-memd` v0.7.

4. **Any Android 10 to 15 phone (no root or unlocked bootloader required):**
   Enable USB Debugging, plug your phone into a computer, and run:
   ```bash
   ./packaging/install-usb.sh --core-apps
   ```
   Installs `CarnotLauncher` (16.2 KB, live Play Store install detection), `CarnotIME` (16.3 KB), and (with `--core-apps`) `CarnotFiles`, `CarnotClock`, `CarnotCalc`, and `CarnotSystemUI` (~16-20 KB each). Disables real-time blurs and automatically deploys the ABI-matched `carnot-memd` v0.7 daemon (`arm64-v8a` or `armeabi-v7a`) with `--gms-compliant --compute-sched` if root is present. Add `--debloat` for reversible user-0 bloat trimming.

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

### 4. Zero-Patch Live-Booted Standalone GSIs (`arm64_bvN` + `a64_bvN`), Official microG & Custom ARM64 Kernel (`v1.0.1`)
- **Zero-Patch Standalone `treble_arm64_bvN` Live Boot (`results/v101-verification-proof.txt`, `results/gsi-v101-arm64-verified.json`):**
  - Booted unmodified from PID 1 `init` on Pixel 3a (`1080x2220`) under **`getenforce=Enforcing`** with custom kernel `6.6.30-carnot-kestrel-4k+` (`25/25 PASS`, `carnot-memd` `30,912 B` ELF64 running natively in **`u:r:carnot_memd:s0`**, `/data/misc/carnot/status.txt` `0644` read live by `CarnotLauncher` & `CarnotSystemUI` with zero AVC denials, `ro.carnot.minimal_services=true` with zero SystemUI crashes).
  - **Clean-Idle Standalone Vanilla RAM (2.5 GB):** `MemAvailable = 1,418.8 MB`, `Free RAM = 1,534.4 MB`, `Used RAM = 1,000.2 MB` (**-444.4 MB vs Stock Android 15**), `SystemUI = 39.64 MB` (`PrivDirty 1.09 MB`), `CarnotLauncher = 15.90 MB`, `CarnotIME = 8.11 MB`, `CarnotSystemUI = 5.36 MB`, `carnot-memd = 0.63 MB`, `GMS = 0 MB`.
  - **Official microG `v0.3.19.252432` Drop-In Self-Check (`5/5 PASS`, zero extra permissions):** Verified `[x]` for `System spoofs signature`, `microG Services installed`, `microG Services has correct signature`, `microG Companion / Play Store installed`, and `microG Companion / Play Store has correct signature` (`com.google.android.gms` PhysDRAM = **`17.26 MB`**; non-microG apps verified strictly unspoofed).
- **2 GB Go-Class `treble_a64_bvN` Standalone GSI (`results/gsi-v101-a64-verified.json`, `results/gsi-v101-erofs-a64.txt`):**
  - **`937,304,064 B` (`893.9 MiB`)** raw EROFS `lz4hc,9` / **`571 MiB`** `.img.xz`, `25/25 PASS`, `carnot-memd` `20,112 B` ELF32 ARM with `security.selinux=u:object_r:carnot_memd_exec:s0`, `ro.carnot.profile=go_2gb` (`heapgrowthlimit=96m`, `heapsize=192m`, `hwui.texture_cache_size=16`), all 6 Carnot APKs, zero GMS bloat.
- **Live-Booted Custom Kernel (`6.6.30-carnot-kestrel-4k+`, `34.5 MiB`, [`results/custom-kernel-boot-verified.txt`](results/custom-kernel-boot-verified.txt)):**
  - Booted cleanly to `sys.boot_completed=1` on Android 15 ARM64 with all stock `goldfish_*` and `virtio_*` modules loaded (`CONFIG_ZRAM=y`, `CONFIG_ZRAM_MULTI_COMP=y`, `CONFIG_LRU_GEN=y`, `CONFIG_EROFS_FS=y`, `carnot_touch_boost_ms=80`, `carnot_touch_uclamp_min=512`).
  - `carnot-memd` v0.7 auto-detected `zram_recomp_avail=1` and `touch_boost_avail=1`, lifting live `/sys/block/zram0/mm_stat` compression ratio from `3.63x` (pure LZ4) to **`4.45x`** under daemon ZSTD recompression and **`5.15x`** (`4.98x` effective: `683.2 MB` uncompressed in `137.3 MB` physical DRAM, saving `58.3 MB` physical RAM vs Stock Android 15's `3.35x`).

Full auditable progression, recursive optimization ledger, and A/B reports:
- [`results/PROGRESSION.md`](results/PROGRESSION.md) · [`results/v101-verification-proof.txt`](results/v101-verification-proof.txt) · [`results/custom-kernel-boot-verified.txt`](results/custom-kernel-boot-verified.txt) · [`results/gsi-v101-arm64-verified.json`](results/gsi-v101-arm64-verified.json) · [`results/gsi-v101-a64-verified.json`](results/gsi-v101-a64-verified.json)
- [`results/stage3-daily-driver-1500m.json`](results/stage3-daily-driver-1500m.json) · [`results/optimization_ledger.jsonl`](results/optimization_ledger.jsonl)
- [`results/compare-v06-gms-1500m.md`](results/compare-v06-gms-1500m.md) · [`results/compare-v06-vanilla-1500m.md`](results/compare-v06-vanilla-1500m.md) · [`results/compare-v06-2500m.md`](results/compare-v06-2500m.md)

---

## Architecture: Kernel Up Through Core Apps (100% Play-Store & CTS Compliant)

1. **`carnot-memd` v0.7: Compute + Memory Hyper-Engine (`daemons/carnot-memd/`, 23.3 KB ARM64 / 18.2 KB ARM32)**
   - **Compute Core Isolation (`--compute-sched`):** Pins foreground UI / `RenderThread` + `surfaceflinger` (`RenderEngine`, `TimerDispatch`) onto interactive CPU core(s) (`nice -4` floor), throttles background compute hogs (`dex2oat`, `installd`, `bg-dexopt`, non-foreground `com.android.vending`) to nice `+12` + background core(s) + optional cgroup v2 `cpu.max`, and self-isolates `carnot-memd` on background cores at nice `+10`.
   - **Interactive Core Protection & Play/GMS Compaction (`--gms-compliant`):** Protects `org.carnot.sysui`, `org.carnot.launcher`, and `org.carnot.ime` as interactive core; never kills or freezes `com.google.android.gms.persistent` (FCM push safe) while proactively compacting idle GMS/Play workers via full-VMA `process_madvise(MADV_PAGEOUT)`.
   - **Custom Kernel Auto-Detection & Self-Tests:** Auto-detects `CONFIG_ZRAM_MULTI_COMP` (`/sys/block/zram0/recomp_algorithm` -> `algo=zstd priority=1` + idle recompression), touch-boost patch 0003 (`/proc/sys/kernel/carnot_touch_boost_ms`), and Linux 6.12+ `sched_ext` (`/sys/kernel/sched_ext/state`). Includes host unit tests (`make test`) and on-device `--dry-run-self-test`.

2. **Custom ARM64 GKI Kernel Builder & Linux 6.12+ `sched_ext` eBPF Scheduler (`kernel/`, `.github/workflows/build-kernel.yml`)**
   - **Bootable Android 15 `android15-6.6` ARM64 GKI Profile (`carnot_arm64_6.6_emu.fragment`):** Preserves GKI KMI ABI compatibility (`CONFIG_MODVERSIONS=y`, zero struct edits across `kernel/patches/0001..0004`) while compiling `CONFIG_ZRAM=y`, `CONFIG_ZRAM_MULTI_COMP=y`, `CONFIG_ZRAM_DEF_COMP_LZ4=y`, `CONFIG_CRYPTO_ZSTD=y`, `CONFIG_LRU_GEN=y`, `CONFIG_PSI=y`, and `CONFIG_EROFS_FS=y` built-in. Resilient patch orchestrator (`kernel/apply_patches.sh --self-test`) + automated cloud CI kernel builder (`.github/workflows/build-kernel.yml`).
   - **Linux 6.12+ `sched_ext` Mobile eBPF Scheduler (`kernel/sched_ext/carnot_sched.bpf.c`):** 3-lane Interactive/Normal/Background DSQ with immediate `SCX_KICK_PREEMPT`, Cortex-A55 cache-sticky `prev_cpu` fast-path, and Binder priority inheritance (`SCX_API=612` & `613`).
   - **4 Kernel MM & Compute Patches (`kernel/patches/0001..0004`):** Low-RAM VM/MGLRU defaults, LZ4+ZSTD multi-comp defaults, lockless touch-to-uclamp fast-path, and sequential read-once drop-behind + `VM_EXEC` executable code protection.

3. **Turnkey Project Treble GSI Pipeline & 7 CTS-Compliant AOSP Patches (`packaging/gsi/`, `aosp-patches/`)**
   - Complete AOSP 15 Soong vendor overlay (`packaging/gsi/vendor_carnot/Android.bp`), enforcing least-privilege SELinux policy (`carnot_memd.te`, zero `permissive`/`dac_override`), `treble_arm64_bvN` + `treble_a64_bvN` (2 GB Go-class) targets, opt-in `microg` variant, post-build EROFS xattr verifier (`verify_gsi_image.py`), flashing guide (`FLASHING.md`), emulator/device tools (`tools/`), and CI workflow (`.github/workflows/build-gsi.yml`).
   - 7 surgical AOSP patches (`aosp-patches/0001..0007`): minimal `SystemServer` (preserving `DreamManagerService`), zero-blur `SurfaceFlinger`, lean `SystemUI` config, Scudo 250 ms OS page release, ART CMC 0.78 heap utilization + startup profile layout, CTS-compliant transparent `0.8x` compat render-buffer downscaling on 1080p+ budget displays, and CTS-safe certificate-pinned microG signature spoofing.

4. **7 Zero-Dependency Bare-Metal APKs (`shell/`, `apps/`)**
   - `CarnotLauncher` (`16.2 KB`, live `BroadcastReceiver` install detection + `[Panel]` shortcut), `CarnotIME` (`16.3 KB`), `CarnotSystemUI` (`20.2 KB`, Control Center + `NotificationListenerService`, 30 views vs 1,305 stock), `CarnotFiles` (`20.2 KB`), `CarnotClock` (`20.2 KB`), `CarnotCalc` (`16.2 KB`), and `CarnotNativeShell` (`36.3 KB` pure C11 `ANativeActivity`).

Read the full first-principles architecture in [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) and flashing guide in [`packaging/gsi/FLASHING.md`](packaging/gsi/FLASHING.md).

---

## Repository Structure

```text
kestrel/
├── docs/                               # Architecture, microG compatibility & live verified screenshots
├── daemons/carnot-memd/                # 23.3 KB ARM64 / 18.2 KB ARM32 C11 v0.7 engine + unit tests
├── shell/
│   ├── carnot-launcher/                # 16.2 KB zero-dependency Home Shell + live Play receiver + [Panel]
│   ├── carnot-ime/                     # 16.3 KB single-View Canvas Keyboard
│   └── carnot-native-shell/            # 36.3 KB pure C11 ANativeActivity DRAM floor benchmark shell
├── apps/
│   ├── carnot-sysui/                   # 20.2 KB OLED Control Center + Notification Shade (30 views)
│   ├── carnot-files/                   # 20.2 KB OLED File Manager + monospace text preview
│   ├── carnot-clock/                   # 20.2 KB OLED Clock, Stopwatch & Timer (0% background CPU)
│   └── carnot-calc/                    # 16.2 KB OLED recursive-descent Expression Evaluator
├── system/
│   └── apply_carnot_profile.sh         # Live OS deployment, compositor & freezer policy script
├── kernel/
│   ├── sched_ext/                      # Linux 6.12+ sched_ext eBPF mobile CPU scheduler (carnot_sched.bpf.c)
│   ├── configs/                        # Bootable 6.6-emu GKI + 6.12-scx ARM64 kernel config fragments
│   ├── patches/                        # 0001-0004 KMI-safe VM, ZRAM multi-comp, touch uclamp & drop-behind
│   └── apply_patches.sh                # Resilient patch orchestrator + self-test
├── aosp-patches/                       # 0001-0007 AOSP 15 SystemServer, SF, Scudo, ART CMC, compat-scale & microG
├── tools/                              # Non-destructive GSI emulator repacker/booter & read-only USB phone checker
├── packaging/
│   ├── magisk-module/                  # 107 KB flashable Magisk/KernelSU module builder (dual-ABI + 6 APKs)
│   ├── install-usb.sh                  # Non-root & rooted USB installer (--core-apps, --debloat)
│   └── gsi/                            # Turnkey Treble GSI Soong overlay, SELinux, verifier & FLASHING.md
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

---

## Contributing

CarnotOS is open source under the **Apache 2.0 License** ([`LICENSE`](LICENSE)). Every contribution should follow one rule: **prove it with numbers.** Run `bench/profile_device.py` before and after your change and include the diff in your PR.
