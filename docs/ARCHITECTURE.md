# CarnotOS — First-Principles Systems Architecture (Release 0.1 "Kestrel")

## 1. Core Invariant: Eliminating Flash Page-Fault Stalls & Systemic Drag

On constrained smartphones (2 GB DRAM with ~500 MB modem/camera/GPU carveout → ~1.5 GB OS-usable RAM, eMMC 5.1 / entry UFS storage, Cortex-A55 cores), random flash reads are **5,000× to 2,500,000× slower than DRAM**.

> **Carnot Invariant:** Smoothness is governed by keeping the interactive working set (Compositor + Shell + IME + Foreground App) permanently free of synchronous flash page faults while applying thermodynamic two-stage compression to idle background state.

### Live Memory Dissection of Stock Android 15 (Captured on Constrained ARM64)
Before optimizing, we dissected every megabyte of Stock Android 15 (`userdebug`, 2 cores, 720×1600):
- **Total Idle Used RAM:** `1,444.7 MB` across `139` processes (`455 MB` already spilled to ZRAM at idle).
- **Top Idle Offenders:**
  - Google QuickSearchBox (`search` + `interactor`): **`261.3 MB`**
  - Google Mobile Services (`gms` + `persistent` + `unstable` + `ui`): **`213.4 MB`**
  - `system_server`: **`121.6 – 159.9 MB`** (`649` Local Binders, `1,375` Proxy Binders, `43.3 MB` mapped framework bytecode)
  - `com.android.systemui`: **`98.9 – 113.9 MB`** (**`1,288` live Java Views**, `6` `ViewRootImpl` windows, `29.1 MB` Java heap, `24.0 MB` native heap, `24.1 MB` APK resource mmap)
  - Stock Launcher (`NexusLauncher`): **`78.7 MB`**
  - Google TTS (`com.google.android.tts`): **`65.8 MB`**
  - Stock Keyboard (`Gboard` idle): **`61.8 MB`** (spikes to `150–250 MB` active)
  - Android System Intelligence + Wellbeing + Settings Intelligence + SafetyHub: **`125.7 MB`**

---

## 2. Explicit Memory Budget

| Subsystem | Stock Android 15 | CarnotOS 0.1 Kestrel (Live Today) | CarnotOS 0.3 Peregrine (Full AOSP+Kernel Target) |
|---|---:|---:|---:|
| Kernel + Slab + Page Tables | `~200 MB` | `~150 MB` | **`< 100 MB`** |
| `system_server` | `122–160 MB` | `140–155 MB` | **`< 85 MB`** |
| `SystemUI` | `99–114 MB` | `110–125 MB` | **`< 30 MB`** *(Unified Native Shell)* |
| Home Launcher | `78.7 MB` | **`17.4 MB`** *(CPU-canvas, 16 KB APK)* | **`< 12 MB`** |
| Keyboard (IME) | `61.8–220 MB` | **`10.3 MB`** *(Single-View Canvas, 12 KB APK)* | **`< 10 MB`** |
| GMS / Push Services | `213.4 MB` | **`0 MB`** *(de-Googled / microG opt-in)* | **`< 20 MB`** *(microG)* |
| Search / Telemetry / AI Bloat | `~450 MB` | **`0 MB`** | **`0 MB`** |
| `carnot-memd` Daemon | `0 MB` | **`0.69 MB`** *(15 KB ELF)* | **`< 0.7 MB`** |
| **Clean-Idle OS Footprint** | **`~1,445 MB`** | **`~680 MB`** | **`< 340 MB`** |

---

## 3. Four-Layer Architecture

### Layer 1 — Kernel & VM Physics (`kernel/`)
- **Multi-Gen LRU (`CONFIG_LRU_GEN=y`):** Enabled with `min_ttl_ms=1000` so sequential cache/media reads cannot evict interactive UI executables.
- **Multi-Tier ZRAM (`CONFIG_ZRAM_MULTI_COMP=y`):** Fast `lz4` primary for warm apps + `zstd` secondary idle recompression (`zram0/recompress`) during quiet windows + periodic `zsmalloc` pool compaction (`zram0/compact`).
- **Low-RAM Flash VM Defaults:** `vm.page-cluster=0`, `vm.swappiness=100`, `vm.vfs_cache_pressure=80`, `vm.watermark_scale_factor=125`, `vm.dirty_background_ratio=5`, `vm.dirty_ratio=15`, `vm.extra_free_kbytes=24576`.
- **EROFS Read-Only Partitions:** LZ4-compressed immutable `/system`, `/vendor`, `/product`, `/apex` partitions minimizing page-cache footprint on slow eMMC.

### Layer 2 — `carnot-memd` v0.2: Two-Stage Thermodynamic Memory Daemon (`daemons/carnot-memd/`)
Pure C11 ARM64 binary (`~16 KB` stripped, `< 0.75 MB` PSS, zero external deps):
1. **Event-Driven Kernel PSI (`epoll` on `/proc/pressure/memory`):** Sub-millisecond reaction to `some 50000 1000000` and `full 70000 1000000` triggers with zero spin-loop polling.
2. **Synchronous Cooperation with Android's `CachedAppOptimizer`:** Observes AMS cgroup v2 freeze state (`/sys/fs/cgroup/uid_*/pid_*/cgroup.freeze`) rather than writing `cgroup.freeze` out-of-band, avoiding thaw races (empirically proven: eliminated a 3,063 ms resume stall → 60 ms!).
3. **Two-Stage Aging via `pidfd_open()` + `process_madvise()`:**
   - **Stage 1 — Cool (`MADV_COLD`):** Applied to warm background apps (`oom_score_adj` 200–599, idle ≥ 6 s). Zero CPU compression cost and zero resume penalty; places pages at the tail of MGLRU inactive lists so kswapd targets them first.
   - **Stage 2 — Compress (`MADV_PAGEOUT`):** Applied to AMS-frozen or deep cached apps (`oom_score_adj >= 600`, or all `>= 200` under PSI pressure). Compresses cold Dalvik/ART/native anonymous heap into LZ4 ZRAM while keeping executable code mapped and processes **ALIVE** for instant warm resume.
   - **Honest Physical Accounting:** Tracks actual physical `VmRSS` delta reclaimed per process rather than virtual VMA spans.
4. **Tier-0 Working-Set Guard:** Protects `org.carnot.launcher`, `org.carnot.ime`, `systemui`, `surfaceflinger`, `system_server`, and `carnot-memd`; issues periodic `posix_fadvise(POSIX_FADV_WILLNEED)` on core interactive libraries and fonts.

### Layer 3 — Zero-Bloat Bare-Metal Userspace (`shell/`)
- **`org.carnot.launcher` (`16 KB` APK, `17.4 MB` PSS, `1.58 MB` Java Heap):**
  - Zero AndroidX, zero Jetpack Compose, zero cached icon bitmaps.
  - Intentionally sets `android:hardwareAccelerated="false"` — a flat dark OLED text launcher renders in < 1 ms on ARM64 CPU and avoids allocating a permanent 20+ MB EGL/Skia/HWUI GPU context.
  - Displays live kernel + `carnot-memd` telemetry (pauses completely in `onPause()` → 0% background CPU).
- **`org.carnot.ime` (`12 KB` APK, `10.3 MB` PSS):**
  - Single-`View`, direct `Canvas`-drawn QWERTY/Symbols keyboard with zero nested button hierarchies and zero background ML dictionary blobs.

### Layer 4 — Modular AOSP Core Patch Stack (`aosp-patches/`)
Isolates core AOSP changes behind build flags (`carnot_lowram.mk`) to prevent rebase hell:
- Compile-time `SystemServer` service pruning (`0001-frameworks-base-carnot-minimal-system-server.patch`)
- Compile-time zero-blur `SurfaceFlinger` (`0002-frameworks-native-carnot-noblur-surfaceflinger.patch`)
- Native Android `init` service definition (`carnot-memd.rc`)
