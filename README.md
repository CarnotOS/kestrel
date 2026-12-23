# CarnotOS

**First-principles, maximum-efficiency Android architecture — Release `0.1 "Kestrel"`.**

Named after the **Carnot limit** (the fundamental physical ceiling of thermodynamic efficiency), CarnotOS treats every megabyte of DRAM, every millisecond of frame pacing, and every flash I/O stall as a first-principles engineering problem. Removing systemic drag makes flagship silicon feel instantaneous and turns constrained 2 GB smartphones into genuinely smooth daily drivers.

## Release Series
| Version | Codename | Focus |
|---|---|---|
| **0.1** | **Kestrel** *(current)* | First-principles memory/ZRAM/PSI daemon (`carnot-memd`), bare-metal Shell & Keyboard (`43 KB` total), 1.5 GB / 2.5 GB constrained simulator & scientific A/B harness |
| **0.2** | **Merlin** *(next)* | Custom stripped ARM64 GKI kernel (`CONFIG_ZRAM_MULTI_COMP` `lz4`→`zstd`, EROFS), native `SystemUI` replacement, microG lean compatibility layer |
| **0.3** | **Peregrine** *(planned)* | Full AOSP 15/16 Treble GSI builds with pruned `system_server`, audited Zygote preload list, and zero-blur `SurfaceFlinger` |

## Measured Release 0.1 "Kestrel" Impact (Live ARM64 Android 15, 2 Cores)

### 1.5 GB Effective RAM Profile (True 2 GB Phone After 500 MB Modem/GPU Carveout)
- **Idle `MemAvailable`:** `368.1 MB` → **`699.8 MB`** (**+90.1% / +331.8 MB**)
- **Post-Stress `MemAvailable`:** `404.8 MB` → **`582.2 MB`** (**+43.8%**)
- **Average Cold Launch (6 apps):** `299.7 ms` → **`190.3 ms`** (**36.5% faster**)
- **Average App Resume (6 apps):** `92.5 ms` → **`69.5 ms`** (**24.9% faster**)
- **Worst p95 / p99 Frame Time:** `61 / 97 ms` → **`44 / 65 ms`** (**−27.9% / −33.0%**)
- **ZRAM Compression Ratio:** `3.35×` → **`4.59×`** (**−66.5% physical ZRAM burned post-stress**)

### 2.5 GB Clean-Idle Profile
- **Idle Used RAM (`dumpsys`):** `1,444.7 MB` → **`889.5 MB`** (**−555.2 MB / −38.4%**)
- **Idle `MemAvailable`:** `1,204.2 MB` → **`1,685.4 MB`** (**+481.2 MB / +40.0%**)
- **Worst p99 Frame Time:** `97 ms` → **`57 ms`** (**−41.2%**)
- **Bare-Metal Launcher / Keyboard / Daemon:** `16 KB` + `12 KB` + `15 KB` = **`43 KB` total** (`carnot-memd` overhead: **`0.76 MB` PSS**)

Full A/B comparison tables: [`results/compare-1500m.md`](results/compare-1500m.md) · [`results/compare-2500m.md`](results/compare-2500m.md)

## Repository Layout

```text
carnot-os/
├── docs/ARCHITECTURE.md                # First-principles systems architecture & live memory dissection
├── daemons/carnot-memd/                # Pure C11 ARM64 PSI + MGLRU + two-stage MADV_COLD/PAGEOUT daemon
├── shell/
│   ├── carnot-launcher/                # Zero-AndroidX, zero-GPU-context bare-metal Home Shell + live HUD
│   └── carnot-ime/                     # Single-View Canvas Keyboard (IME)
├── system/
│   └── apply_carnot_profile.sh         # Live OS profile & deployment script
├── kernel/
│   ├── configs/carnot_arm64.fragment   # Stripped low-RAM ARM64 GKI kernel fragment
│   ├── patches/                        # Kernel VM & MGLRU default patches
│   └── build_kernel_docker.sh          # Reproducible native ARM64 Docker kernel build
├── aosp-patches/                       # Concrete AOSP 15 product config, init .rc, SystemServer & SF patches
├── bench/                              # Constrained simulator, mem_balloon RAM carver, profiler & A/B diff
└── results/                            # Verified JSON profiles & Markdown comparison reports
```

## Quickstart

```bash
# 1. Create & boot the constrained 2-core ARM64 simulator
./bench/create_avd.sh
./bench/launch_sim.sh

# 2. Build native daemon + bare-metal shell & keyboard
make -C daemons/carnot-memd
./shell/carnot-launcher/build.sh
./shell/carnot-ime/build.sh

# 3. Deploy CarnotOS 0.1 "Kestrel" & benchmark
./system/apply_carnot_profile.sh
python3 bench/profile_device.py --label carnot-0.1-kestrel --out results/carnot-0.1-kestrel.json
python3 bench/compare.py results/stock-android15.json results/carnot-0.1-kestrel.json
```

License: **Apache-2.0**
