/* SPDX-License-Identifier: GPL-2.0 */
/*
 * CarnotOS Kestrel - Standalone Linux 6.12+ sched_ext ABI Stub Header
 *
 * Used ONLY when building with -DCARNOT_BPF_SYNTAX_CHECK on build hosts
 * without a local Linux 6.12+ kernel tree / vmlinux.h (e.g., macOS CI or
 * cross-check environments). Real kernel builds omit -DCARNOT_BPF_SYNTAX_CHECK
 * and include upstream <scx/common.bpf.h> + kernel-generated vmlinux.h.
 */

#ifndef _CARNOT_SCX_STUB_H
#define _CARNOT_SCX_STUB_H

/*
 * Strictly freestanding definitions: zero dependency on host libc headers
 * (<stdint.h>/<stddef.h>/<stdbool.h>) so `-target bpf -ffreestanding -nostdinc`
 * compiles identically across Linux (Ubuntu/Debian/Alpine), macOS, and NDK.
 */
#if !defined(__cplusplus) && !defined(__bool_true_false_are_defined) && \
    (!defined(__STDC_VERSION__) || __STDC_VERSION__ < 202311L)
typedef _Bool bool;
#define true  1
#define false 0
#define __bool_true_false_are_defined 1
#endif

#ifndef NULL
#define NULL ((void *)0)
#endif

typedef __UINT8_TYPE__  u8;
typedef __UINT16_TYPE__ u16;
typedef __UINT32_TYPE__ u32;
typedef __UINT64_TYPE__ u64;
typedef __INT8_TYPE__   s8;
typedef __INT16_TYPE__  s16;
typedef __INT32_TYPE__  s32;
typedef __INT64_TYPE__  s64;

#ifndef __always_inline
#define __always_inline inline __attribute__((always_inline))
#endif

#define SEC(name) __attribute__((section(name), used))
#define __uint(name, val) int (*name)[val]
#define __type(name, val) typeof(val) *name

enum {
	BPF_MAP_TYPE_HASH         = 1,
	BPF_MAP_TYPE_ARRAY        = 2,
	BPF_MAP_TYPE_PERCPU_ARRAY = 6,
	BPF_MAP_TYPE_TASK_STORAGE = 29,
};

enum {
	BPF_ANY                   = 0,
	BPF_F_NO_PREALLOC         = (1U << 0),
	BPF_LOCAL_STORAGE_GET_F_CREATE = (1U << 0),
};

#define SCX_DSQ_FLAG_BUILTIN (1ULL << 63)
#define SCX_DSQ_LOCAL        (SCX_DSQ_FLAG_BUILTIN | 0)
#define SCX_DSQ_GLOBAL       (SCX_DSQ_FLAG_BUILTIN | 1)
#define SCX_DSQ_LOCAL_ON     (SCX_DSQ_FLAG_BUILTIN | (1ULL << 62))

#define SCX_SLICE_DFL        20000000ULL
#define SCX_SLICE_INF        (~0ULL)

#define SCX_ENQ_WAKEUP       (1ULL << 0)
#define SCX_ENQ_PREEMPT      (1ULL << 32)
#define SCX_WAKE_SYNC        (1ULL << 2)

#define SCX_KICK_IDLE        (1ULL << 0)
#define SCX_KICK_PREEMPT     (1ULL << 1)

#define SCX_OPS_KEEP_BUILTIN_IDLE (1ULL << 0)

#define TASK_COMM_LEN        16
#define MAX_RT_PRIO          100
#define DEFAULT_PRIO         120

struct cpumask {
	unsigned long bits[2];
};

struct kernfs_node {
	u64 id;
};

struct cgroup {
	struct kernfs_node *kn;
};

struct css_set {
	struct cgroup *dfl_cgrp;
};

struct uclamp_se {
	unsigned int value : 11;
	unsigned int bucket_id : 3;
	unsigned int active : 1;
	unsigned int user_defined : 1;
};

struct sched_ext_entity {
	u64 slice;
	u64 dsq_vtime;
};

struct task_struct {
	int pid;
	int tgid;
	int prio;
	int static_prio;
	char comm[TASK_COMM_LEN];
	const struct cpumask *cpus_ptr;
	struct css_set *cgroups;
	struct uclamp_se uclamp_req[2];
	struct sched_ext_entity scx;
};

struct scx_init_task_args {
	bool fork;
	struct cgroup *cgroup;
};

struct scx_exit_info {
	s32 kind;
	s64 exit_code;
	const char *reason;
	const char *msg;
};

struct user_exit_info {
	s32 kind;
	s64 exit_code;
	char reason[128];
	char msg[1024];
};

struct binder_proc {
	int pid;
};

struct binder_thread {
	struct binder_proc *proc;
	struct task_struct *task;
};

struct binder_transaction {
	struct binder_thread *from;
	struct binder_proc *to_proc;
	struct binder_thread *to_thread;
	unsigned int flags;
};

struct sched_ext_ops {
	s32  (*select_cpu)(struct task_struct *p, s32 prev_cpu, u64 wake_flags);
	void (*enqueue)(struct task_struct *p, u64 enq_flags);
	void (*dispatch)(s32 cpu, struct task_struct *prev);
	void (*running)(struct task_struct *p);
	void (*stopping)(struct task_struct *p, bool runnable);
	void (*tick)(struct task_struct *p);
	s32  (*init_task)(struct task_struct *p, struct scx_init_task_args *args);
	s32  (*init)(void);
	void (*exit)(struct scx_exit_info *ei);
	u64  flags;
	u32  timeout_ms;
	char name[128];
};

/* BPF helper prototypes */
extern void *bpf_map_lookup_elem(void *map, const void *key);
extern long  bpf_map_update_elem(void *map, const void *key, const void *value, u64 flags);
extern long  bpf_map_delete_elem(void *map, const void *key);
extern void *bpf_task_storage_get(void *map, struct task_struct *task, void *value, u64 flags);
extern u64   bpf_ktime_get_ns(void);
extern u32   bpf_get_smp_processor_id(void);
extern struct task_struct *bpf_get_current_task_btf(void);
extern struct task_struct *bpf_task_from_pid(s32 pid);
extern void  bpf_task_release(struct task_struct *p);
extern bool  bpf_cpumask_test_cpu(u32 cpu, const struct cpumask *cpumask);
extern long  bpf_probe_read_kernel(void *dst, u32 size, const void *unsafe_ptr);

/* Linux 6.12+ sched_ext kfunc prototypes */
extern s32  scx_bpf_create_dsq(u64 dsq_id, s32 node);
extern void scx_bpf_dispatch(struct task_struct *p, u64 dsq_id, u64 slice, u64 enq_flags);
extern bool scx_bpf_consume(u64 dsq_id);
extern void scx_bpf_dsq_insert(struct task_struct *p, u64 dsq_id, u64 slice, u64 enq_flags);
extern bool scx_bpf_dsq_move_to_local(u64 dsq_id);
extern s32  scx_bpf_dsq_nr_queued(u64 dsq_id);
extern bool scx_bpf_test_and_clear_cpu_idle(s32 cpu);
extern s32  scx_bpf_pick_idle_cpu(const struct cpumask *cpus_allowed, u64 flags);
extern void scx_bpf_kick_cpu(s32 cpu, u64 flags);
extern s32  scx_bpf_task_cpu(const struct task_struct *p);
extern void scx_bpf_error_bstr(char *fmt, u64 *data, u32 data__sz);

#define scx_bpf_error(fmt, ...) do { (void)(fmt); } while (0)

#define BPF_PROG(name, args...) \
	name(args)

#define BPF_STRUCT_OPS(name, args...) \
	SEC("struct_ops/" #name) \
	BPF_PROG(name, ##args)

#define BPF_STRUCT_OPS_SLEEPABLE(name, args...) \
	SEC("struct_ops.s/" #name) \
	BPF_PROG(name, ##args)

#define SCX_OPS_DEFINE(__name, ...) \
	SEC(".struct_ops.link") \
	struct sched_ext_ops __name = { __VA_ARGS__ }

#define UEI_DEFINE(name) struct user_exit_info name
#define UEI_RECORD(name, ei) do { \
	(name).kind = (ei)->kind; \
	(name).exit_code = (ei)->exit_code; \
} while (0)

#define BPF_CORE_READ(src, a, ...) ({ \
	typeof((src)->a) __r; \
	bpf_probe_read_kernel(&__r, sizeof(__r), &(src)->a); \
	__r; \
})

#define BPF_CORE_READ_BITFIELD(src, field) ((src)->field)
#define bpf_core_field_exists(field) (1)

#endif /* _CARNOT_SCX_STUB_H */
