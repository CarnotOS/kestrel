/* SPDX-License-Identifier: GPL-2.0 */
/*
 * CarnotOS Kestrel - Linux 6.12+ sched_ext Mobile eBPF CPU Scheduler
 *
 * Designed from first principles for constrained 2 GB - 4 GB ARM64 Android
 * smartphones (Cortex-A55 / Cortex-A76 SoCs) while preserving 100% Android
 * SDK/NDK/CTS and Google Play Store compatibility above the kernel ABI.
 *
 * Core scheduling invariants:
 *   1. Interactive DSQ lane (DSQ_INTERACTIVE, 6 ms slice):
 *      Prioritizes SurfaceFlinger, RenderThread, InputDispatcher, InputReader,
 *      AudioFlinger, FastMixer, foreground UI threads (uclamp_min / negative
 *      nice / top-app cgroup), carnot-memd, and Binder synchronous RPC targets
 *      boosted via priority inheritance (PI).
 *   2. Normal DSQ lane (DSQ_NORMAL, 4 ms slice):
 *      Standard foreground worker threads that do not stall critical UI frames.
 *   3. Background DSQ lane (DSQ_BACKGROUND, 1.5 ms preemptible slice):
 *      Throttles dex2oat, installd, bg-dexopt, Play Store updates (Finsky /
 *      Phonesky / DownloadManager), update_engine, and background/cached apps.
 *      Yields immediately on tick AND via cross-CPU SCX_KICK_PREEMPT whenever
 *      DSQ_INTERACTIVE is non-empty.
 *   4. Cache-sticky core selection:
 *      Strongly prefers prev_cpu when idle to protect tiny Cortex-A55 32 KB L1
 *      and 64-128 KB L2 caches, with direct SCX_DSQ_LOCAL fast-path dispatch.
 */

#ifdef CARNOT_BPF_SYNTAX_CHECK
#include "include/carnot_scx_stub.h"
#else
#include <scx/common.bpf.h>
#endif

char _license[] SEC("license") = "GPL";

UEI_DEFINE(uei);

/* --- Compile-time / .rodata Tunables (override from userspace loader) --- */

const volatile u64 slice_interactive_ns  = 6000000ULL;  /* 6.0 ms */
const volatile u64 slice_normal_ns       = 4000000ULL;  /* 4.0 ms */
const volatile u64 slice_bg_ns           = 1500000ULL;  /* 1.5 ms */
const volatile u64 binder_pi_ttl_ns      = 16000000ULL; /* 16.0 ms (1 frame @ 60Hz) */
const volatile u32 uclamp_interactive_min = 256U;       /* 25% of 1024 uclamp scale */
const volatile u32 uclamp_bg_max          = 384U;       /* <= 37.5% bg cgroup cap */
const volatile u32 nr_cpus_max            = 8U;         /* typical mobile octa-core */

/* Android Binder transaction flag (uapi/linux/android/binder.h) */
#define CARNOT_TF_ONE_WAY 0x01U

/* Bounded CPU ceiling for verifier-safe scan loops on mobile SoCs */
#define CARNOT_MAX_CPUS 16U

/* --- Dispatch Queues & Priority Lanes --- */

enum carnot_dsq_id {
	DSQ_INTERACTIVE = 0,
	DSQ_NORMAL      = 1,
	DSQ_BACKGROUND  = 2,
};

enum carnot_lane {
	CARNOT_LANE_IDLE        = 0,
	CARNOT_LANE_INTERACTIVE = 1,
	CARNOT_LANE_NORMAL      = 2,
	CARNOT_LANE_BACKGROUND  = 3,
};

enum carnot_stat_idx {
	STAT_ENQ_INTERACTIVE = 0,
	STAT_ENQ_NORMAL      = 1,
	STAT_ENQ_BACKGROUND  = 2,
	STAT_STICKY_HITS     = 3,
	STAT_IDLE_MIGRATIONS = 4,
	STAT_LOCAL_FASTPATH  = 5,
	STAT_BG_PREEMPTS     = 6,
	STAT_BG_TICK_YIELDS  = 7,
	STAT_BINDER_PI_BOOST = 8,
	STAT_SYNC_WAKE_PI    = 9,
	STAT_MAX             = 10,
};

/* --- BPF Maps --- */

struct carnot_task_ctx {
	u8  lane;
	u8  binder_pi_active;
	u8  reserved[2];
	u32 pi_caller_pid;
	u64 pi_boost_until_ns;
	s32 last_cpu;
	u32 pad;
};

struct carnot_cpu_state {
	u32 running_lane;
	u32 running_pid;
};

struct {
	__uint(type, BPF_MAP_TYPE_TASK_STORAGE);
	__uint(map_flags, BPF_F_NO_PREALLOC);
	__type(key, int);
	__type(value, struct carnot_task_ctx);
} task_ctx_map SEC(".maps");

struct {
	__uint(type, BPF_MAP_TYPE_ARRAY);
	__uint(max_entries, CARNOT_MAX_CPUS);
	__type(key, u32);
	__type(value, struct carnot_cpu_state);
} cpu_state_map SEC(".maps");

/*
 * Target TGID -> boost expiry timestamp (ns) for synchronous Binder RPCs
 * queued to a process's binder thread pool before a worker thread claims them.
 */
struct {
	__uint(type, BPF_MAP_TYPE_HASH);
	__uint(max_entries, 1024);
	__type(key, u32);
	__type(value, u64);
} binder_pi_proc_map SEC(".maps");

/*
 * Optional userspace-populated cgroup v2 ID -> carnot_lane mapping for Android
 * cpuctl groups (top-app, foreground, background, system-background).
 */
struct {
	__uint(type, BPF_MAP_TYPE_HASH);
	__uint(max_entries, 256);
	__type(key, u64);
	__type(value, u8);
} cgroup_lane_map SEC(".maps");

struct {
	__uint(type, BPF_MAP_TYPE_PERCPU_ARRAY);
	__uint(max_entries, STAT_MAX);
	__type(key, u32);
	__type(value, u64);
} stats_map SEC(".maps");

/* --- Linux 6.12 vs 6.13+ kfunc Compatibility Wrappers --- */

#ifdef CARNOT_SCX_613
static __always_inline void carnot_dsq_insert(struct task_struct *p,
					      u64 dsq_id, u64 slice,
					      u64 enq_flags)
{
	scx_bpf_dsq_insert(p, dsq_id, slice, enq_flags);
}

static __always_inline bool carnot_dsq_consume(u64 dsq_id)
{
	return scx_bpf_dsq_move_to_local(dsq_id);
}
#else
static __always_inline void carnot_dsq_insert(struct task_struct *p,
					      u64 dsq_id, u64 slice,
					      u64 enq_flags)
{
	scx_bpf_dispatch(p, dsq_id, slice, enq_flags);
}

static __always_inline bool carnot_dsq_consume(u64 dsq_id)
{
	return scx_bpf_consume(dsq_id);
}
#endif

/* --- Utility & Telemetry Helpers --- */

static __always_inline void stat_inc(u32 idx)
{
	u64 *cnt = bpf_map_lookup_elem(&stats_map, &idx);

	if (cnt)
		(*cnt)++;
}

static __always_inline u64 lane_to_slice(u8 lane)
{
	if (lane == CARNOT_LANE_INTERACTIVE)
		return slice_interactive_ns;
	if (lane == CARNOT_LANE_BACKGROUND)
		return slice_bg_ns;
	return slice_normal_ns;
}

static __always_inline u64 lane_to_dsq(u8 lane)
{
	if (lane == CARNOT_LANE_INTERACTIVE)
		return DSQ_INTERACTIVE;
	if (lane == CARNOT_LANE_BACKGROUND)
		return DSQ_BACKGROUND;
	return DSQ_NORMAL;
}

static __always_inline bool comm_eq_prefix(const char comm[16],
					   const char *lit, u32 len)
{
	u32 i;

	for (i = 0; i < 15 && i < len; i++) {
		if (comm[i] != lit[i])
			return false;
	}
	return true;
}

static __always_inline bool is_critical_interactive_comm(const char comm[16])
{
	switch (comm[0]) {
	case 's':
		return comm_eq_prefix(comm, "surfaceflinger", 14);
	case 'R':
		return comm_eq_prefix(comm, "RenderThread", 12);
	case 'I':
		return comm_eq_prefix(comm, "InputDispatcher", 15) ||
		       comm_eq_prefix(comm, "InputReader", 11);
	case 'A':
		return comm_eq_prefix(comm, "AudioFlinger", 12) ||
		       comm_eq_prefix(comm, "AudioOut_", 9);
	case 'F':
		return comm_eq_prefix(comm, "FastMixer", 9);
	case 'h':
		return comm_eq_prefix(comm, "hwuiTask", 8);
	case 'C':
		return comm_eq_prefix(comm, "Choreographer", 13);
	case 'a':
		return comm_eq_prefix(comm, "android.ui", 10) ||
		       comm_eq_prefix(comm, "android.display", 15) ||
		       comm_eq_prefix(comm, "android.anim", 12);
	case 'c':
		return comm_eq_prefix(comm, "carnot-memd", 11);
	default:
		return false;
	}
}

static __always_inline bool is_background_worker_comm(const char comm[16])
{
	switch (comm[0]) {
	case 'd':
		return comm_eq_prefix(comm, "dex2oat", 7);
	case 'i':
		return comm_eq_prefix(comm, "installd", 8);
	case 'b':
		return comm_eq_prefix(comm, "bg-dexopt", 9);
	case 'A':
		return comm_eq_prefix(comm, "ArtService", 10);
	case 'F':
		return comm_eq_prefix(comm, "Finsky", 6) ||
		       comm_eq_prefix(comm, "FinalizerDaemon", 15);
	case 'P':
		return comm_eq_prefix(comm, "Phonesky", 8) ||
		       comm_eq_prefix(comm, "PlayAutoInstall", 15) ||
		       comm_eq_prefix(comm, "ProfileSaver", 12);
	case 'D':
		return comm_eq_prefix(comm, "DownloadManager", 15);
	case 'u':
		return comm_eq_prefix(comm, "update_engine", 13);
	case 'H':
		return comm_eq_prefix(comm, "HeapTaskDaemon", 14);
	default:
		return false;
	}
}

static __always_inline u64 task_cgroup_id(struct task_struct *p)
{
	struct css_set *cgroups;
	struct cgroup *cgrp;
	struct kernfs_node *kn;

	cgroups = BPF_CORE_READ(p, cgroups);
	if (!cgroups)
		return 0;
	cgrp = BPF_CORE_READ(cgroups, dfl_cgrp);
	if (!cgrp)
		return 0;
	kn = BPF_CORE_READ(cgrp, kn);
	if (!kn)
		return 0;
	return BPF_CORE_READ(kn, id);
}

static __always_inline bool task_has_active_pi(struct carnot_task_ctx *tctx,
					       u64 now)
{
	if (!tctx || !tctx->binder_pi_active)
		return false;
	if (now < tctx->pi_boost_until_ns)
		return true;

	tctx->binder_pi_active = 0;
	tctx->pi_caller_pid = 0;
	return false;
}

static __always_inline void donate_pi_boost(struct task_struct *target,
					    u32 caller_pid, u64 now)
{
	struct carnot_task_ctx *tctx;

	tctx = bpf_task_storage_get(&task_ctx_map, target, 0,
				    BPF_LOCAL_STORAGE_GET_F_CREATE);
	if (!tctx)
		return;

	tctx->binder_pi_active = 1;
	tctx->pi_caller_pid = caller_pid;
	tctx->pi_boost_until_ns = now + binder_pi_ttl_ns;
	tctx->lane = CARNOT_LANE_INTERACTIVE;
}

static __always_inline u8 classify_task(struct task_struct *p,
					struct carnot_task_ctx *tctx,
					u64 now)
{
	char comm[16] = {};
	u64 cgrp_id;
	u8 *cgrp_lane;
	u32 uclamp_min = 0;
	u32 uclamp_max = 1024;
	s32 static_prio;

	/* 1. Active Binder / synchronous IPC priority inheritance wins */
	if (task_has_active_pi(tctx, now))
		return CARNOT_LANE_INTERACTIVE;

	/* 2. Check process-wide pending Binder PI for thread-pool workers */
	{
		u32 tgid = (u32)p->tgid;
		u64 *proc_until = bpf_map_lookup_elem(&binder_pi_proc_map, &tgid);

		if (proc_until) {
			if (now < *proc_until) {
				if (tctx) {
					tctx->binder_pi_active = 1;
					tctx->pi_boost_until_ns = *proc_until;
				}
				return CARNOT_LANE_INTERACTIVE;
			}
			bpf_map_delete_elem(&binder_pi_proc_map, &tgid);
		}
	}

	bpf_probe_read_kernel(comm, sizeof(comm), p->comm);

	/* 3. Explicit critical interactive Android threads */
	if (is_critical_interactive_comm(comm))
		return CARNOT_LANE_INTERACTIVE;

	/* 4. Explicit background compilation / installer / Play update threads */
	if (is_background_worker_comm(comm))
		return CARNOT_LANE_BACKGROUND;

	/* 5. Optional Android cpuctl cgroup v2 map override */
	cgrp_id = task_cgroup_id(p);
	if (cgrp_id) {
		cgrp_lane = bpf_map_lookup_elem(&cgroup_lane_map, &cgrp_id);
		if (cgrp_lane && *cgrp_lane >= CARNOT_LANE_INTERACTIVE &&
		    *cgrp_lane <= CARNOT_LANE_BACKGROUND)
			return *cgrp_lane;
	}

	/* 6. Android uclamp_min / uclamp_max & nice priority heuristics */
	if (bpf_core_field_exists(p->uclamp_req)) {
		uclamp_min = BPF_CORE_READ_BITFIELD(p, uclamp_req[0].value);
		uclamp_max = BPF_CORE_READ_BITFIELD(p, uclamp_req[1].value);
	}

	static_prio = p->static_prio;

	/*
	 * Interactive: top-app / touch-boosted uclamp_min OR Android urgent/
	 * display/audio/foreground nice (nice <= -4 => static_prio <= 116).
	 */
	if (uclamp_min >= uclamp_interactive_min || static_prio <= 116)
		return CARNOT_LANE_INTERACTIVE;

	/*
	 * Background: Android ANDROID_PRIORITY_BACKGROUND (nice >= 10 =>
	 * static_prio >= 130) OR background cgroup uclamp_max cap.
	 */
	if (static_prio >= 130 || (uclamp_max > 0 && uclamp_max <= uclamp_bg_max))
		return CARNOT_LANE_BACKGROUND;

	return CARNOT_LANE_NORMAL;
}

static __always_inline s32 find_preemptible_bg_cpu(struct task_struct *p)
{
	u32 cpu;
	u32 limit = nr_cpus_max;

	if (limit > CARNOT_MAX_CPUS)
		limit = CARNOT_MAX_CPUS;

	for (cpu = 0; cpu < CARNOT_MAX_CPUS; cpu++) {
		struct carnot_cpu_state *st;

		if (cpu >= limit)
			break;
		if (!bpf_cpumask_test_cpu(cpu, p->cpus_ptr))
			continue;

		st = bpf_map_lookup_elem(&cpu_state_map, &cpu);
		if (st && st->running_lane == CARNOT_LANE_BACKGROUND)
			return (s32)cpu;
	}

	return -1;
}

/* --- sched_ext struct_ops Callbacks --- */

s32 BPF_STRUCT_OPS(carnot_select_cpu, struct task_struct *p, s32 prev_cpu,
		   u64 wake_flags)
{
	u64 now = bpf_ktime_get_ns();
	struct carnot_task_ctx *tctx;
	u8 lane;
	u64 slice;
	s32 cpu;

	tctx = bpf_task_storage_get(&task_ctx_map, p, 0,
				    BPF_LOCAL_STORAGE_GET_F_CREATE);

	/*
	 * Synchronous wakeup PI fallback: Android Binder uses
	 * wake_up_interruptible_sync() -> SCX_WAKE_SYNC. If the waker is
	 * interactive, inherit transient interactive boost on the wakee.
	 */
	if (wake_flags & SCX_WAKE_SYNC) {
		struct task_struct *cur = bpf_get_current_task_btf();
		struct carnot_task_ctx *cur_ctx;

		cur_ctx = bpf_task_storage_get(&task_ctx_map, cur, 0, 0);
		if (cur_ctx && cur_ctx->lane == CARNOT_LANE_INTERACTIVE) {
			donate_pi_boost(p, (u32)cur->pid, now);
			stat_inc(STAT_SYNC_WAKE_PI);
		}
	}

	lane = classify_task(p, tctx, now);
	if (tctx)
		tctx->lane = lane;
	slice = lane_to_slice(lane);

	/*
	 * Step 1: Cache-sticky core selection.
	 * Protect tiny Cortex-A55 32 KB L1 / 64-128 KB L2 caches by keeping
	 * the task on prev_cpu whenever prev_cpu is allowed and idle.
	 */
	if (prev_cpu >= 0 &&
	    bpf_cpumask_test_cpu((u32)prev_cpu, p->cpus_ptr) &&
	    scx_bpf_test_and_clear_cpu_idle(prev_cpu)) {
		carnot_dsq_insert(p, SCX_DSQ_LOCAL, slice, 0);
		stat_inc(STAT_STICKY_HITS);
		stat_inc(STAT_LOCAL_FASTPATH);
		return prev_cpu;
	}

	/*
	 * Step 2: Synchronous interactive handoff locality.
	 * When an interactive waker synchronously wakes a server/consumer
	 * (Binder RPC / SurfaceFlinger fence), this_cpu holds warm IPC data.
	 */
	if ((wake_flags & SCX_WAKE_SYNC) && lane == CARNOT_LANE_INTERACTIVE) {
		s32 this_cpu = (s32)bpf_get_smp_processor_id();

		if (this_cpu != prev_cpu &&
		    bpf_cpumask_test_cpu((u32)this_cpu, p->cpus_ptr) &&
		    scx_bpf_test_and_clear_cpu_idle(this_cpu)) {
			carnot_dsq_insert(p, SCX_DSQ_LOCAL, slice, 0);
			stat_inc(STAT_LOCAL_FASTPATH);
			return this_cpu;
		}
	}

	/* Step 3: Claim any other idle CPU cleanly */
	cpu = scx_bpf_pick_idle_cpu(p->cpus_ptr, 0);
	if (cpu >= 0) {
		carnot_dsq_insert(p, SCX_DSQ_LOCAL, slice, 0);
		stat_inc(STAT_IDLE_MIGRATIONS);
		stat_inc(STAT_LOCAL_FASTPATH);
		return cpu;
	}

	/*
	 * Step 4: Contended system (no idle cores).
	 * Interactive tasks target a core currently executing background work;
	 * normal/background tasks stay sticky on prev_cpu.
	 */
	if (lane == CARNOT_LANE_INTERACTIVE) {
		s32 victim = find_preemptible_bg_cpu(p);

		if (victim >= 0)
			return victim;
	}

	return prev_cpu;
}

void BPF_STRUCT_OPS(carnot_enqueue, struct task_struct *p, u64 enq_flags)
{
	u64 now = bpf_ktime_get_ns();
	struct carnot_task_ctx *tctx;
	u8 lane;
	u64 slice;
	u64 dsq_id;

	tctx = bpf_task_storage_get(&task_ctx_map, p, 0,
				    BPF_LOCAL_STORAGE_GET_F_CREATE);
	lane = classify_task(p, tctx, now);
	if (tctx)
		tctx->lane = lane;

	slice = lane_to_slice(lane);
	dsq_id = lane_to_dsq(lane);

	if (lane == CARNOT_LANE_INTERACTIVE) {
		s32 victim;

		carnot_dsq_insert(p, dsq_id, slice, enq_flags | SCX_ENQ_PREEMPT);
		stat_inc(STAT_ENQ_INTERACTIVE);

		/*
		 * Immediately preempt any core currently running a background
		 * task so dex2oat / installd / Play updates yield without
		 * waiting for a scheduler tick.
		 */
		victim = find_preemptible_bg_cpu(p);
		if (victim >= 0) {
			scx_bpf_kick_cpu(victim, SCX_KICK_PREEMPT);
			stat_inc(STAT_BG_PREEMPTS);
		} else {
			scx_bpf_kick_cpu(scx_bpf_task_cpu(p), SCX_KICK_IDLE);
		}
		return;
	}

	if (lane == CARNOT_LANE_BACKGROUND) {
		carnot_dsq_insert(p, dsq_id, slice, enq_flags);
		stat_inc(STAT_ENQ_BACKGROUND);
		return;
	}

	carnot_dsq_insert(p, dsq_id, slice, enq_flags);
	stat_inc(STAT_ENQ_NORMAL);
}

void BPF_STRUCT_OPS(carnot_dispatch, s32 cpu, struct task_struct *prev)
{
	(void)cpu;
	(void)prev;

	/* Strict 3-tier priority drain: interactive always runs first */
	if (carnot_dsq_consume(DSQ_INTERACTIVE))
		return;

	if (carnot_dsq_consume(DSQ_NORMAL))
		return;

	/*
	 * Background tasks only enter execution when DSQ_INTERACTIVE is
	 * strictly empty, preserving zero-stall interactive responsiveness.
	 */
	if (scx_bpf_dsq_nr_queued(DSQ_INTERACTIVE) == 0)
		carnot_dsq_consume(DSQ_BACKGROUND);
}

void BPF_STRUCT_OPS(carnot_running, struct task_struct *p)
{
	u32 cpu = bpf_get_smp_processor_id();
	struct carnot_cpu_state *st;
	struct carnot_task_ctx *tctx;
	u8 lane = CARNOT_LANE_NORMAL;

	tctx = bpf_task_storage_get(&task_ctx_map, p, 0, 0);
	if (tctx) {
		lane = tctx->lane ? tctx->lane : CARNOT_LANE_NORMAL;
		tctx->last_cpu = (s32)cpu;
	}

	st = bpf_map_lookup_elem(&cpu_state_map, &cpu);
	if (st) {
		st->running_lane = lane;
		st->running_pid = (u32)p->pid;
	}
}

void BPF_STRUCT_OPS(carnot_stopping, struct task_struct *p, bool runnable)
{
	u32 cpu = bpf_get_smp_processor_id();
	struct carnot_cpu_state *st;
	struct carnot_task_ctx *tctx;

	(void)runnable;

	st = bpf_map_lookup_elem(&cpu_state_map, &cpu);
	if (st && st->running_pid == (u32)p->pid) {
		st->running_lane = CARNOT_LANE_IDLE;
		st->running_pid = 0;
	}

	tctx = bpf_task_storage_get(&task_ctx_map, p, 0, 0);
	if (tctx && tctx->binder_pi_active) {
		u64 now = bpf_ktime_get_ns();

		if (now >= tctx->pi_boost_until_ns) {
			tctx->binder_pi_active = 0;
			tctx->pi_caller_pid = 0;
		}
	}
}

void BPF_STRUCT_OPS(carnot_tick, struct task_struct *p)
{
	struct carnot_task_ctx *tctx;
	u64 now = bpf_ktime_get_ns();

	tctx = bpf_task_storage_get(&task_ctx_map, p, 0, 0);
	if (!tctx)
		return;

	/* Expire bounded Binder PI window cleanly */
	if (tctx->binder_pi_active && now >= tctx->pi_boost_until_ns) {
		tctx->binder_pi_active = 0;
		tctx->pi_caller_pid = 0;
		tctx->lane = classify_task(p, tctx, now);
	}

	/*
	 * Immediate background yield guard: if a background task is running
	 * when any interactive task is queued, zero its remaining slice so
	 * sched_ext reschedules DSQ_INTERACTIVE immediately.
	 */
	if (tctx->lane == CARNOT_LANE_BACKGROUND &&
	    scx_bpf_dsq_nr_queued(DSQ_INTERACTIVE) > 0) {
		p->scx.slice = 0;
		stat_inc(STAT_BG_TICK_YIELDS);
	}
}

s32 BPF_STRUCT_OPS_SLEEPABLE(carnot_init_task, struct task_struct *p,
			     struct scx_init_task_args *args)
{
	struct carnot_task_ctx *tctx;

	(void)args;

	tctx = bpf_task_storage_get(&task_ctx_map, p, 0,
				    BPF_LOCAL_STORAGE_GET_F_CREATE);
	if (!tctx)
		return -12; /* -ENOMEM */

	tctx->lane = CARNOT_LANE_NORMAL;
	tctx->binder_pi_active = 0;
	tctx->pi_caller_pid = 0;
	tctx->pi_boost_until_ns = 0;
	tctx->last_cpu = -1;
	return 0;
}

s32 BPF_STRUCT_OPS_SLEEPABLE(carnot_init)
{
	s32 err;

	err = scx_bpf_create_dsq(DSQ_INTERACTIVE, -1);
	if (err)
		return err;

	err = scx_bpf_create_dsq(DSQ_NORMAL, -1);
	if (err)
		return err;

	err = scx_bpf_create_dsq(DSQ_BACKGROUND, -1);
	if (err)
		return err;

	return 0;
}

void BPF_STRUCT_OPS(carnot_exit, struct scx_exit_info *ei)
{
	UEI_RECORD(uei, ei);
}

/* --- Android Binder Priority Inheritance (PI) Tracepoint Hooks --- */

/*
 * binder_transaction: fires on every Binder RPC send and reply.
 * On synchronous outgoing calls (!reply && !(flags & TF_ONE_WAY)) from an
 * interactive task, donate bounded interactive priority to the target thread
 * (or target process thread pool) so UI frames never wait behind background
 * work while blocked on system_server / SurfaceFlinger / HAL IPC.
 * On reply (reply == true), release the caller's temporary PI boost cleanly.
 */
SEC("tp_btf/binder_transaction")
int BPF_PROG(carnot_binder_tx, bool reply, struct binder_transaction *t,
	     struct task_struct *target_node)
{
	struct task_struct *cur = bpf_get_current_task_btf();
	struct carnot_task_ctx *cur_ctx;
	u64 now = bpf_ktime_get_ns();
	unsigned int flags;

	(void)target_node;

	if (!t)
		return 0;

	cur_ctx = bpf_task_storage_get(&task_ctx_map, cur, 0, 0);

	if (reply) {
		if (cur_ctx && cur_ctx->binder_pi_active) {
			cur_ctx->binder_pi_active = 0;
			cur_ctx->pi_caller_pid = 0;
		}
		return 0;
	}

	flags = BPF_CORE_READ(t, flags);
	if (flags & CARNOT_TF_ONE_WAY)
		return 0;

	if (!cur_ctx || cur_ctx->lane != CARNOT_LANE_INTERACTIVE)
		return 0;

	{
		struct binder_thread *to_thread = BPF_CORE_READ(t, to_thread);
		struct task_struct *to_task = NULL;

		if (to_thread)
			to_task = BPF_CORE_READ(to_thread, task);

		if (to_task) {
			s32 to_pid = BPF_CORE_READ(to_task, pid);
			struct task_struct *trusted = bpf_task_from_pid(to_pid);

			if (trusted) {
				donate_pi_boost(trusted, (u32)cur->pid, now);
				bpf_task_release(trusted);
				stat_inc(STAT_BINDER_PI_BOOST);
			}
		} else {
			struct binder_proc *to_proc = BPF_CORE_READ(t, to_proc);

			if (to_proc) {
				u32 tgid = (u32)BPF_CORE_READ(to_proc, pid);
				u64 until = now + binder_pi_ttl_ns;

				if (tgid) {
					bpf_map_update_elem(&binder_pi_proc_map,
							    &tgid, &until,
							    BPF_ANY);
					stat_inc(STAT_BINDER_PI_BOOST);
				}
			}
		}
	}

	return 0;
}

/*
 * binder_transaction_received: runs on the receiving Binder worker thread.
 * Claims any pending process-level PI boost or inherits from an interactive
 * sender thread immediately upon dequeuing the transaction.
 */
SEC("tp_btf/binder_transaction_received")
int BPF_PROG(carnot_binder_rx, struct binder_transaction *t)
{
	struct task_struct *cur = bpf_get_current_task_btf();
	u64 now = bpf_ktime_get_ns();
	u32 tgid = (u32)cur->tgid;
	u64 *proc_until;

	if (!t)
		return 0;

	proc_until = bpf_map_lookup_elem(&binder_pi_proc_map, &tgid);
	if (proc_until) {
		if (now < *proc_until) {
			donate_pi_boost(cur, tgid, now);
			stat_inc(STAT_BINDER_PI_BOOST);
		}
		bpf_map_delete_elem(&binder_pi_proc_map, &tgid);
		return 0;
	}

	{
		struct binder_thread *from = BPF_CORE_READ(t, from);
		struct task_struct *from_task = NULL;

		if (from)
			from_task = BPF_CORE_READ(from, task);

		if (from_task) {
			s32 from_pid = BPF_CORE_READ(from_task, pid);
			struct task_struct *trusted_from =
				bpf_task_from_pid(from_pid);

			if (trusted_from) {
				struct carnot_task_ctx *from_ctx;

				from_ctx = bpf_task_storage_get(&task_ctx_map,
								trusted_from,
								0, 0);
				if (from_ctx &&
				    from_ctx->lane == CARNOT_LANE_INTERACTIVE) {
					donate_pi_boost(cur, (u32)from_pid, now);
					stat_inc(STAT_BINDER_PI_BOOST);
				}
				bpf_task_release(trusted_from);
			}
		}
	}

	return 0;
}

SCX_OPS_DEFINE(carnot_ops,
	       .select_cpu = (void *)carnot_select_cpu,
	       .enqueue    = (void *)carnot_enqueue,
	       .dispatch   = (void *)carnot_dispatch,
	       .running    = (void *)carnot_running,
	       .stopping   = (void *)carnot_stopping,
	       .tick       = (void *)carnot_tick,
	       .init_task  = (void *)carnot_init_task,
	       .init       = (void *)carnot_init,
	       .exit       = (void *)carnot_exit,
	       .flags      = SCX_OPS_KEEP_BUILTIN_IDLE,
	       .timeout_ms = 5000U,
	       .name       = "carnot_kestrel");
