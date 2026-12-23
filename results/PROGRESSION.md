# CarnotOS Kestrel - Recursive Optimization Progression Log

Every 1.5 GB round below was executed live on the constrained 2-core ARM64 Android 15 simulator under **1.5 GB effective RAM** (`mem_balloon 950`) and scored against untouched `stock-1500m` (which has Google Play Services / GMS enabled).

| Round | GMS / Play | Hypothesis / Change | CEI (vs Stock) | Idle Avail RAM | SystemUI PSS | Shell+IME PSS | Avg Cold Launch | Avg Resume | Clean Scroll Jank | Clean p99 | ZRAM Phys (Ratio) | Decision |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| `stock-1500m` | Enabled | Untouched Stock Android 15 (1.5 GB effective RAM) | **1.0x** | 368.09 MB (1.0x) | 84.88 MB (1.0x) | 127.05 MB (1.0x) | 299.7 ms (1.0x) | 92.5 ms (1.0x) | 3.41% (1.0x) | 69 ms (1.0x) | 186.89 MB (3.53x) | **BASELINE** |
| `carnot-0.1-kestrel-1500m` | Disabled | Stage 1: carnot-memd v0.2 + bare-metal Shell/IME + bloat diet | **1.51x** | 699.84 MB (1.9x) | 144.77 MB (0.59x) | 38.41 MB (3.31x) | 190.3 ms (1.57x) | 69.5 ms (1.33x) | 3.69% (0.92x) | 42 ms (1.64x) | 62.62 MB (2.98x) | **KEPT (v0.1)** |
| `kestrel-r1-tier0` | Disabled | carnot-memd v0.4 Tier-0A SystemUI/service compaction + swappiness=160 + RGB_565 + logd 64K | **1.41x** | 742.01 MB (2.02x) | 126.65 MB (0.67x) | 40.37 MB (3.15x) | 211.8 ms (1.42x) | 80.0 ms (1.16x) | 3.74% (0.91x) | 48 ms (1.44x) | 92.51 MB (2.02x) | **OBSERVED** |
| `kestrel-r2-aot-prio` | Disabled | ART AOT compilation (launcher/IME speed, core apps speed-profile) + SurfaceFlinger nice -10 | **1.49x** | 754.63 MB (2.05x) | 131.26 MB (0.65x) | 55.46 MB (2.29x) | 183.3 ms (1.64x) | 65.7 ms (1.41x) | 3.28% (1.04x) | 34 ms (2.03x) | 87.13 MB (2.14x) | **OBSERVED** |
| `kestrel-r3-vm-aot` | Disabled | Recursive sweep: swappiness=185, MGLRU min_ttl=2000ms, full ARM64 speed AOT on hot apps | **1.44x** | 741.21 MB (2.01x) | 133.81 MB (0.63x) | 39.75 MB (3.2x) | 224.5 ms (1.33x) | 68.8 ms (1.34x) | 3.09% (1.1x) | 44 ms (1.57x) | 110.92 MB (1.68x) | **ROLLED BACK** |
| `kestrel-r4-1100m-cliff` | Disabled | Extreme 1.1 GB effective RAM torture (1,350 MB locked vs Stock at 1.5 GB) | **1.18x** | 365.61 MB (0.99x) | 136.57 MB (0.62x) | 36.4 MB (3.49x) | 265.8 ms (1.13x) | 115.8 ms (0.8x) | 3.47% (0.98x) | 48 ms (1.44x) | 119.52 MB (1.56x) | **SURVIVED 6/6** |
| `kestrel-r5-v05-fullvma` | Disabled | carnot-memd v0.5 full 192 MB Dalvik VMA walk + ART speed-profile + SF nice -10 | **1.51x** | **780.89 MB (2.12x)** | 115.2 MB (`27.3 MB` phys DRAM) | **32.1 MB (3.96x)** (`14.5 MB` phys DRAM) | **176.8 ms (1.70x)** | 76.5 ms (1.21x) | 3.28% (1.04x) | 48 ms (1.44x) | 108.51 MB (1.72x) | **KEPT (v0.5)** |
| `carnot-kestrel-v06-gms-1500m` | **Enabled (100% Play-Compliant)** | carnot-memd v0.6 (`--gms-compliant --compute-sched --grace 4 --swappiness 160 --ttl-ms 1500`) + v0.6 Shell/IME | **1.42x** | **648.28 MB (1.76x)** | 113.36 MB (`57.24 MB` phys DRAM) | **49.60 MB (2.56x)** (`47.74 MB` fresh) | **203.3 ms (1.47x)** | **60.0 ms (1.54x)** | **2.60% (1.31x)** | **48 ms (1.44x)** | **134.46 MB (3.78x)** | **VERIFIED (GMS RECORD)** |
| `carnot-kestrel-v06-vanilla-1500m` | Disabled | carnot-memd v0.6 De-Googled Vanilla + FG UI/RenderThread core isolation + v0.6 Shell/IME | **1.46x** | **755.14 MB (2.05x)** | 107.41 MB (`46.60 MB` phys DRAM) | **58.04 MB (2.19x)** (`55.92 MB` fresh) | **190.7 ms (1.57x)** | **67.8 ms (1.36x)** | 3.69% (0.92x) | **34 ms (2.03x)** | **105.95 MB (3.89x)** | **VERIFIED (v0.6 VANILLA)** |

### Clean 2.5 GB Reference Run (`carnot-kestrel-v06-2500m` vs `stock-android15`)

- **Idle MemAvailable:** `1,687.82 MB` vs `1,204.20 MB` Stock (**1.40x**, +483.6 MB free, 68.3% of total RAM available at idle)
- **Idle Used RAM:** `859.00 MB` vs `1,444.65 MB` Stock (**1.68x** reduction, 96 processes)
- **Avg Cold Launch / Resume:** `196.8 ms` (vs `229.2 ms` Stock, **1.16x**) / `64.5 ms` (6/6 warm survival, **100.0%**)
- **Clean Scroll Jank / p99:** `3.52%` (vs `3.79%`, **1.08x**) / **`48 ms`** (vs `97 ms` Stock, **2.02x** faster tail frames)
- **ZRAM Compression Ratio:** **`3.98x`** idle / **`3.83x`** post-stress (`109.84 MB` phys vs `137.16 MB` Stock)
- **Carnot Efficiency Index (2.5 GB):** **`1.32x`**

## Live Physical DRAM Verification (`/proc/<pid>/smaps_rollup`, excluding SwapPss)

Android's `dumpsys meminfo TOTAL PSS` adds uncompressed `SwapPss` on top of live RAM. Reading the kernel's `/proc/<pid>/smaps_rollup` directly separates true physical DRAM (`Pss`) from ZRAM-compressed pages (`SwapPss`).

| Process / Shell | Stock Android 15 (Phys DRAM) | Kestrel v0.5 Steady-State | Kestrel v0.6 GMS 1.5 GB (Fresh) | Kestrel v0.6 Vanilla 1.5 GB (Fresh) | Notes |
|---|---:|---:|---:|---:|---|
| `system_server` | ~134.5 MB PSS | 118.4 MB (+36.0 MB sw) | **129.10 MB** (+35.53 MB sw) | **137.84 MB** (+37.10 MB sw) | Gentle `MADV_COLD` only (zero Binder stalls) |
| `com.android.systemui` | ~100 to 114 MB | **27.3 MB** (+80.9 MB sw) | **57.24 MB** (+56.45 MB sw) | **46.60 MB** (+61.15 MB sw) | Full-VMA Tier-0A compaction (`30.16 MB` after steady sweep) |
| Home Launcher | 70.75 to 78.7 MB (Nexus) | **9.6 MB** (+6.7 MB sw) | **29.03 MB** (+0.89 MB sw) | **33.24 MB** (+1.07 MB sw) | Untouchable core (`560 KB` private Dalvik heap; drops to `~9.5 MB` as kswapd ages Zygote) |
| Keyboard (IME) | 56.3 to 61.8 MB idle | **4.9 MB** (+4.1 MB sw) | **18.71 MB** (+1.64 MB sw) | **22.68 MB** (+1.72 MB sw) | Untouchable core (`632 KB` private Dalvik heap; drops to `~5.1 MB` after kswapd aging) |
| GMS + Play Total | 169.58 MB PSS | 0.0 MB (disabled) | **204.44 MB** (+47.24 MB sw) | 0.0 MB (disabled) | `gms.persistent` kept alive/unfrozen (`MADV_COLD`); `gms` + `gms.unstable` paged to ZRAM |
| `carnot-memd` Daemon | 0 MB | **0.63 MB** (0 MB sw) | **0.64 MB** (0 MB sw) | **0.67 MB** (0 MB sw) | 23,160 B ARM64 / 17,764 B ARM32 ELF, nice +10 on CPU 1 |

### Empirical Android 15 UI Physical DRAM Floor (`org.carnot.nativeshell` Pure C11 `ANativeActivity`)

To measure the absolute physical lower bound of an installable Android 15 UI activity with **zero `classes.dex`**, **zero Java Views**, **zero AndroidX/Compose**, and direct `ANativeWindow_lock()` `RGB_565` rendering (`37,120 B` APK, `13,240 B` ARM64 `.so`, `155-163 ms` cold start):

| State (`org.carnot.nativeshell`) | Total Phys DRAM (`Pss`) | `Private_Dirty` | `Pss_Anon` | `Pss_File` (Zygote/ART/libc) | `SwapPss` | vs Stock NexusLauncher (`78.7 MB`) |
|---|---:|---:|---:|---:|---:|---:|
| **Active Foreground** | **12.13 MB** (`12,422 KB`) | 7.86 MB | 8.63 MB | 3.46 MB | 1.34 MB | **6.5x smaller** (Dalvik Heap only `0.52 MB`) |
| **Warm Backgrounded (Compacted by `carnot-memd v0.6`)** | **4.72 MB** (`4,835 KB`) | **0.46 MB (`472 KB`)** | **1.13 MB (`1,161 KB`)** | 3.53 MB (`3,617 KB`) | 8.65 MB | **16.7x smaller** |

**Key architectural finding:** Even with zero DEX and zero Java Views, every Android 15 `NativeActivity` forks from `zygote64`, inheriting ~3.5 MB proportional shared file mappings (`boot.art`, `framework.jar`, `libc.so`, `libhwui.so`) plus ~8 MB active Zygote/GraphicBuffer anonymous RAM. Once compacted warm by `carnot-memd v0.6`, private dirty DRAM collapses to **472 KB (0.46 MB)** and total anonymous DRAM to **1.13 MB**, proving that the ~4.7 MB floor is dominated by Android's Zygote fork boundary rather than app code.

## Compute Scheduling, Core Isolation & ZRAM Verification (`carnot-memd v0.6`)

Live verification on 2-core ARM64 Android 15 (`emulator-5554`) via `taskset -p`, `/proc/<pid>/task/<tid>/status`, and `/sys/block/zram0/mm_stat`:

- **Foreground App (`com.android.settings`, `oom_score_adj=0`):** Main UI thread (`TID 20827`) and `RenderThread` (`TID 20844`) verified at `NI=-10` (preserves priority stronger than `-4`), `Cpus_allowed_list: 0`, affinity mask `0x1` (interactive core).
- **Display Compositor (`surfaceflinger`, `PID 411`):** Main thread (`NI=-8`), `RenderEngine` (`NI=-8`), and `TimerDispatch` (`NI=0`) verified pinned to interactive CPU 0 (`affinity mask 0x1`).
- **Daemon Self-Isolation (`carnot-memd`, `PID 22853`):** Verified at `NI=+10`, `Cpus_allowed_list: 1`, affinity mask `0x2` (background core), `0.00%` PSI full overhead.
- **ZRAM Compression (`lz4`):** Idle compression ratio improved from `3.35x` (Stock 1.5 GB) to **`3.80x`** (v0.6 GMS 1.5 GB), **`4.02x`** (v0.6 Vanilla 1.5 GB), and **`3.98x`** (v0.6 Clean 2.5 GB), cutting post-stress physical ZRAM consumption by **28.1%** (GMS) to **43.3%** (Vanilla).

## Stage 3: Daily-Driver Core App Suite & CarnotSystemUI Verification (1.5 GB Effective RAM)

Measured live on 2-core ARM64 Android 15 (`emulator-5554`, `mem_balloon 950`, `carnot-memd v0.7`) via `/proc/<pid>/smaps_rollup` (`results/stage3-daily-driver-1500m.json`):

| Role | Stock Android 15 App | Stock Cold / Active FG DRAM / Warm BG DRAM | CarnotOS v0.7 App (APK Size) | Carnot Cold / Active FG DRAM / Warm BG DRAM | Reduction |
|---|---|---:|---|---:|---|
| **File Manager** | `DocumentsUI` (`174 Views`) | `203 ms` / `33.50 MB` / `13.18 MB` | `Carnot Files` (`20.2 KB`, `57 Views`) | **`90 ms`** / **`13.68 MB`** / **`6.14 MB`** (`20 KB` dirty) | **2.26x faster / 2.45x FG / 2.15x BG** |
| **Clock / Timer** | `DeskClock` (`87 Views`) | `172 ms` / `36.55 MB` / `17.02 MB` | `Carnot Clock` (`20.2 KB`, `44 Views`) | **`73 ms`** / **`14.22 MB`** / **`6.91 MB`** (`0.57 MB` dirty) | **2.36x faster / 2.57x FG / 2.46x BG** |
| **Calculator** | Stock Calculator | `~30 to 35 MB` | `Carnot Calc` (`16.2 KB`, `44 Views`) | **`61 ms`** / **`12.86 MB`** / **`6.40 MB`** (`0.74 MB` dirty) | **~2.5x FG / ~5x BG** |
| **Control Center / SystemUI** | `com.android.systemui` (`1,305 Views`, `7 roots`) | `118.3 MB` PSS (`~100 to 114 MB` uncompacted) | `Carnot SystemUI` (`20.2 KB`, `30 Views`, `1 root`) | **`53 ms`** / **`14.27 MB`** (`15.77 MB` protected core) | **7.6x smaller PSS / 43.5x fewer Views** |
| **Home Launcher** | `NexusLauncher` | `70.75 to 78.7 MB` | `Carnot Launcher` (`16.2 KB`, `26 Views`) | `16.28 MB` fresh (`9.6 MB` steady) | **4.3x to 8.2x smaller** |
| **Keyboard (IME)** | `Gboard / LatinIME` | `56.3 to 61.8 MB` idle | `Carnot IME` (`16.3 KB`, `24 Views`) | `15.87 MB` fresh (`4.9 MB` steady) | **3.5x to 12.6x smaller** |

- **All 3 Carnot Core Apps (`Files + Clock + Calc`) warm simultaneously:** **`19.45 MB`** total physical DRAM (`carnot_apps_dram_kb=18579` = `18.14 MB` in `carnot-memd v0.7`), less than half of Stock `DeskClock` alone (`36.55 MB`).
- **Full 5-App Daily-Driver Suite (`Launcher + IME + Files + Clock + Calc`):** **`51.60 MB`** combined physical DRAM vs **`197.10 MB`** Stock (`NexusLauncher + Gboard + DeskClock + DocumentsUI`, excluding Calculator) = **3.82x smaller** (or **`67.37 MB`** including `CarnotSystemUI` vs **`~332 MB`** Stock = **4.9x smaller**).
- **Compute Affinity Verification (`carnot-memd v0.7`):** Every Carnot core app received `affinity mask 0x1` (interactive CPU 0) while foreground and cleanly restored to `0x3` on background; `org.carnot.sysui` remained protected as interactive core (`SwapPss = 0.67 MB`, zero freeze/compaction) with `0.00%` PSI stalls.

## Stage 3B: Custom ARM64 Android 15 Kernel Live Boot & ZRAM Multi-Comp (`LZ4 -> ZSTD`) Proof

Compiled from exact Android 15 `6.6.30-android15-8` (`dd9c02ccfe27`) with CarnotOS patches `0001..0004` + built-in `CONFIG_ZRAM_MULTI_COMP=y`, live-booted via `emulator -kernel /tmp/carnot-gcp-out/Image` (`results/custom-kernel-boot-verified.txt`):

- **Live `uname -a`:** `Linux localhost 6.6.30-carnot-kestrel-4k+ #3 SMP PREEMPT aarch64` (booted cleanly to `sys.boot_completed=1` with all prebuilt `goldfish_*` and `virtio_*` modules loaded and zero panics)
- **Live Boot-Default Patch Verification (pre-daemon):**
  - `carnot_touch_boost_ms = 80`, `carnot_touch_uclamp_min = 512` (Patch 0003)
  - `vm.page-cluster = 0`, `vm.swappiness = 100`, `lru_gen/min_ttl_ms = 1000` (Patch 0001)
  - `zram0/comp_algorithm = [lz4]`, `zram0/recomp_algorithm = #1: lzo lzo-rle lz4 [zstd]` (Patch 0002 pre-armed at boot)
- **`carnot-memd` v0.7 Live Auto-Detection on Custom Kernel:**
  - `zram_recomp_avail=1`, `zram_recomp_runs=2`, `touch_boost_avail=1`, `reclaimed_phys_mb=889 MB`, `mem_available_mb=1274 MB` (with full GMS running!)
- **Live ZRAM Compression Ratio Jump (`/sys/block/zram0/mm_stat`):**

| Stage | Uncompressed (`orig_data`) | Compressed (`compr_data`) | Physical DRAM (`mem_used_total`) | Compression Ratio (Effective) |
|---|---:|---:|---:|---:|
| Stock Android 15 1.5 GB (LZ4 only) | `686.0 MB` | `204.6 MB` | `211.3 MB` | `3.35x` (`3.25x`) |
| Custom Kernel Pure LZ4 Pageout | `622.2 MB` | `171.5 MB` | `198.3 MB` | `3.63x` (`3.14x`) |
| Custom Kernel + `carnot-memd` v0.7 ZSTD Idle Recomp | `831.6 MB` | `186.8 MB` | `207.8 MB` | **`4.45x` (`4.00x`)** |
| Controlled `idle -> zstd recompress -> zsmalloc compact` | **`683.2 MB`** | **`132.6 MB`** | **`137.3 MB`** | **`5.15x` (`4.98x`)** |

## Stage 3C: Standalone Compiled-from-Source CarnotOS Kestrel Project Treble GSI (`carnot-kestrel-treble_arm64_bvN-vanilla.img.xz`)

Compiled end-to-end from AOSP `android-15.0.0_r26` + TrebleDroid `android-15.0` (`carnot_treble_arm64_bvN-bp1a-userdebug`, all 173,422 build targets) with all 6 rebased CarnotOS patches (`aosp-patches/0001..0006`), `carnot-memd` v0.7 (`-Oz` ThinLTO), enforcing `carnot_memd.te`, and all 6 bare-metal Carnot apps (`results/gsi-build-verified.json`, `results/gsi-erofs-inspection.txt`):

- **Flashable Artifact:** `/tmp/carnot-gcp-out/carnot-kestrel-treble_arm64_bvN-vanilla.img.xz` (**`778 MiB`** compressed from **`1,254,744,064 B` (`1.17 GiB`)** raw EROFS `lz4hc,9` / `big_pcluster`)
- **SHA-256:** `f0c703a71baad12042f39d06aee99017b8dfd39acbde10d017b32bb8e03f22a0` (`shasum -a 256 -c` **OK**)
- **EROFS Superblock (independently verified on macOS):** magic `0xE0F5E1E2`, block size `4096 B`, `266,625` blocks, `5,031` inodes, `dump.erofs OK`
- **Build Fingerprint:** `CarnotOS/carnot_treble_arm64_bvN/tdgsi_arm64_ab:15/BP1A.250405.007/eng.ekansh:userdebug/test-keys`
- **Post-Build Verification (`verify_gsi_image.py`):** **`23/23 PASS (0 failed)`** (AArch64 `carnot-memd` 30,656 B + `carnot-memd.rc`, all 6 Carnot APKs, all Carnot `system_ext` build properties including Scudo 250 ms, ART CMC 0.78, CompatScale 0.8x, zero-blur SurfaceFlinger, enforcing SELinux `carnot_memd_exec` label, vanilla clean with zero GMS bloat).
