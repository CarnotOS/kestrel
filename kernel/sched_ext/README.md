# CarnotOS Kestrel `sched_ext` Mobile eBPF CPU Scheduler

`carnot_sched.bpf.c` is a Linux 6.12+ `sched_ext` (`CONFIG_SCHED_CLASS_EXT=y`) eBPF CPU scheduler built specifically for constrained 2 GB to 4 GB ARM64 Android smartphones (Cortex-A55 / Cortex-A76 SoCs) while keeping 100% Android SDK/NDK/CTS and Google Play Store compliance above the kernel ABI.

## Why Stock CFS/EEVDF Stalls on Budget Mobile SoCs

On 2-core to 8-core budget Android devices, frame drops rarely come from peak UI CPU load alone. They come from three compounding scheduling failures:

1. **Background starvation of display/input pipelines:** `dex2oat`, `installd`, Play Store updates (`Finsky`/`Phonesky`), and `bg-dexopt` burn long slices and contend with `SurfaceFlinger`, `RenderThread`, `InputDispatcher`, and `AudioFlinger`.
2. **Binder priority inversion:** A foreground UI thread makes a synchronous Binder RPC into `system_server`, `SurfaceFlinger`, or a HAL. If the receiving binder thread sits in a lower-priority queue behind background jobs, the interactive frame stalls.
3. **Cache thrashing on tiny little cores:** Cortex-A55 cores ship with 32 KB private L1 caches and 64-128 KB private L2 caches backed by slow LPDDR4X memory. Unnecessary cross-core wakeups flush working sets and trigger multi-millisecond stall bursts.

## Scheduler Architecture

`carnot_sched.bpf.c` implements a 3-lane strict-priority dispatch queue (DSQ) hierarchy with cache-sticky core selection and Binder priority inheritance (PI):

| Lane | DSQ ID | Default Slice | Assigned Workloads | Preemption Policy |
|---|---:|---:|---|---|
| **Interactive** | `DSQ_INTERACTIVE (0)` | `6.0 ms` | `surfaceflinger`, `RenderThread`, `InputDispatcher`, `InputReader`, `AudioFlinger`, `FastMixer`, `hwuiTask`, `Choreographer`, `carnot-memd`, `uclamp_min >= 256`, `nice <= -4`, `top-app` cgroup, and Binder PI targets | Dispatched with `SCX_ENQ_PREEMPT`; immediately kicks any CPU running a background task via `scx_bpf_kick_cpu(..., SCX_KICK_PREEMPT)` |
| **Normal** | `DSQ_NORMAL (1)` | `4.0 ms` | General foreground worker threads and unthrottled system tasks | Drained only after `DSQ_INTERACTIVE` is empty |
| **Background** | `DSQ_BACKGROUND (2)` | `1.5 ms` | `dex2oat*`, `installd`, `bg-dexopt`, `ArtService`, `Finsky`, `Phonesky`, `PlayAutoInstall`, `DownloadManager`, `update_engine`, `ProfileSaver`, `HeapTaskDaemon`, `nice >= 10`, or `uclamp_max <= 384` | Drained only when `DSQ_INTERACTIVE` is empty; yields immediately in `carnot_tick()` (`p->scx.slice = 0`) and on cross-CPU `SCX_KICK_PREEMPT` |

### Key Mechanisms

1. **Cache-Sticky Core Selection (`carnot_select_cpu`)**
   - First checks `prev_cpu` via `scx_bpf_test_and_clear_cpu_idle(prev_cpu)`. If allowed and idle, claims the core immediately and dispatches directly into `SCX_DSQ_LOCAL`, bypassing global DSQ lock contention and preserving L1/L2 cache lines.
   - For synchronous interactive wakeups (`SCX_WAKE_SYNC`), checks `this_cpu` second to preserve IPC payload locality in L1/L2.
   - Falls back to `scx_bpf_pick_idle_cpu()` before queuing on a contended system.

2. **Binder Priority Inheritance (`carnot_binder_tx` / `carnot_binder_rx` + `SCX_WAKE_SYNC`)**
   - Hooks `tp_btf/binder_transaction` and `tp_btf/binder_transaction_received`.
   - When an interactive task sends a synchronous Binder RPC (`!reply && !(flags & TF_ONE_WAY)`), donates a bounded `16 ms` (`binder_pi_ttl_ns`) interactive boost to the receiving thread (or process binder pool via `binder_pi_proc_map`).
   - Releases the boost immediately on Binder reply (`reply == true`) or TTL expiration so worker threads never leak elevated priority.
   - Also propagates transient PI on `SCX_WAKE_SYNC` wakeups as a kernel-universal fallback.

3. **Runtime Observability & Tuning**
   - `.rodata` tunables (`slice_interactive_ns`, `slice_normal_ns`, `slice_bg_ns`, `binder_pi_ttl_ns`, `uclamp_interactive_min`, `uclamp_bg_max`, `nr_cpus_max`) can be customized before attach without recompiling.
   - `cgroup_lane_map` lets userspace (or `carnot-memd`) register Android `/dev/cpuctl/{top-app,foreground,background,system-background}` cgroup v2 IDs dynamically.
   - `stats_map` (per-CPU array) exports zero-lock counters for sticky hits, idle migrations, local fast-path dispatches, background preemptions, tick yields, and Binder PI boosts.

## Kernel Prerequisites

Enable these options (all included in `kernel/configs/carnot_arm64.fragment`):

```kconfig
CONFIG_SCHED_CLASS_EXT=y
CONFIG_BPF=y
CONFIG_BPF_SYSCALL=y
CONFIG_BPF_JIT=y
CONFIG_BPF_JIT_ALWAYS_ON=y
CONFIG_BPF_EVENTS=y
CONFIG_DEBUG_INFO_BTF=y
CONFIG_UCLAMP_TASK=y
CONFIG_UCLAMP_TASK_GROUP=y
CONFIG_CGROUP_CPUACCT=y
```

## Building & Checking

### Build against a Linux 6.12+ kernel tree

```bash
# Linux 6.12 (scx_bpf_dispatch / scx_bpf_consume)
make KDIR=/path/to/linux-6.12 VMLINUX_H=/path/to/vmlinux.h

# Linux 6.13+ (scx_bpf_dsq_insert / scx_bpf_dsq_move_to_local)
make KDIR=/path/to/linux-6.13 VMLINUX_H=/path/to/vmlinux.h SCX_API=613
```

### Standalone BPF Bytecode & Syntax Check (macOS / CI hosts without kernel headers)

```bash
make CLANG=/path/to/clang syntax-check
# Also verify 6.13+ API paths:
make CLANG=/path/to/clang SCX_API=613 syntax-check
```

## Android / Play Store Compliance

`carnot_sched.bpf.c` operates strictly behind Linux's `sched_ext` kernel interface. It makes zero changes to Android SDK/NDK/JNI/Binder userspace ABIs, enforces a 5-second watchdog (`timeout_ms = 5000U`) that automatically falls back to EEVDF/CFS on any fault, and passes all CTS scheduling and Binder latency contracts transparently.
