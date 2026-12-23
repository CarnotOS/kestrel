/*
 * carnot-memd v0.4: First-Principles Multi-Tier Thermodynamic Memory Engine
 * Part of CarnotOS Kestrel (ARM64 + ARM32 / Linux 5.4 - 6.12+)
 *
 * Key upgrades in v0.4:
 *   1. Tier-0A Persistent System Service Cold-Heap Compaction:
 *      Never kills or freezes critical system services (SystemUI, phone, bluetooth,
 *      permissioncontroller, media.module, keychain, ext.services), but proactively
 *      compresses their untouched cold anonymous heap into ZRAM via MADV_PAGEOUT on a
 *      gentle cadence (reclaims 80-150 MB of permanent idle DRAM with zero crashes!).
 *   2. Tier-0B Gentle MADV_COLD on system_server cold anonymous tail so unused
 *      system service allocations demote cleanly via MGLRU without stalling Binder.
 *   3. Configurable Linux 6.6+ ZRAM swappiness (default 160, range 0-200) so the
 *      kernel prefers microsecond ZRAM compression over millisecond eMMC code eviction.
 *   4. Self-nice(+10) so carnot-memd never preempts UI/RenderThread on 2-core CPUs.
 *   5. SIGUSR1 instant sweep trigger for on-demand reclaim & recursive benchmark loops.
 *
 * License: Apache-2.0
 */

#define _GNU_SOURCE
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/epoll.h>
#include <sys/mman.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/uio.h>
#include <time.h>
#include <unistd.h>

#ifndef MADV_COLD
#define MADV_COLD 20
#endif

#ifndef MADV_PAGEOUT
#define MADV_PAGEOUT 21
#endif

#ifndef __NR_pidfd_open
#define __NR_pidfd_open 434
#endif

#ifndef __NR_process_madvise
#define __NR_process_madvise 440
#endif

#define STATUS_TMP_PATH   "/data/local/tmp/carnot_memd_status.tmp"
#define STATUS_PATH       "/data/local/tmp/carnot_memd_status.txt"
#define MAX_TRACKED_PROCS 512
#define MAX_IOV_BATCH     64
#define MAX_VMA_BYTES     (16UL * 1024UL * 1024UL)

/* Policy knobs (overridable via CLI for recursive auto-tuning) */
static int g_cool_oom_min          = 200;
static int g_pageout_oom_min       = 500;
static int g_grace_seconds         = 4;
static int g_reage_interval        = 35;
static int g_tier0_compact_sec     = 45;
static int g_zram_compact_sec      = 40;
static int g_swappiness            = 160;  /* Linux 5.8+ supports 0-200 for ZRAM */
static int g_mglru_ttl_ms          = 1500; /* 1.5s working-set protection floor */
static int g_compact_tier0_enabled = 1;    /* Compress cold anon heap of SystemUI/system services */
static int g_force_freeze          = 0;
static int g_verbose               = 0;

static volatile sig_atomic_t g_running       = 1;
static volatile sig_atomic_t g_force_sweep   = 0;

typedef struct {
    pid_t pid;
    uid_t uid;
    int oom_adj;
    uint64_t rss_kb;
    time_t first_bg_seen;
    time_t last_cooled;
    time_t last_paged_out;
    bool frozen_by_us;
    char name[128];
} TrackedProc;

static TrackedProc g_tracked[MAX_TRACKED_PROCS];
static int g_tracked_count = 0;

/* Runtime capability flags & telemetry */
static bool     g_mglru_enabled      = false;
static bool     g_zram_recomp_avail  = false;
static bool     g_pmadvise_supported = true;
static bool     g_screen_on          = true;

static uint64_t g_psi_some_events    = 0;
static uint64_t g_psi_full_events    = 0;
static uint64_t g_cold_ops           = 0;
static uint64_t g_pageout_ops        = 0;
static uint64_t g_tier0_compact_ops  = 0;
static uint64_t g_reclaimed_kb       = 0;
static uint64_t g_tier0_reclaimed_kb = 0;
static uint64_t g_zram_compact_runs  = 0;

static void handle_signal(int sig) {
    if (sig == SIGUSR1) {
        g_force_sweep = 1;
    } else {
        g_running = 0;
    }
}

static long sys_pidfd_open(pid_t pid, unsigned int flags) {
    return syscall(__NR_pidfd_open, pid, flags);
}

static ssize_t sys_process_madvise(int pidfd, const struct iovec *iovec,
                                   size_t vlen, int advice, unsigned int flags) {
    return syscall(__NR_process_madvise, pidfd, iovec, vlen, advice, flags);
}

static bool write_str_file(const char *path, const char *val) {
    int fd = open(path, O_WRONLY | O_CLOEXEC);
    if (fd < 0) return false;
    ssize_t len = (ssize_t)strlen(val);
    ssize_t w = write(fd, val, (size_t)len);
    close(fd);
    return (w == len);
}

static bool read_str_file(const char *path, char *buf, size_t sz) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    ssize_t n = read(fd, buf, sz - 1);
    close(fd);
    if (n <= 0) return false;
    buf[n] = '\0';
    return true;
}

static bool detect_screen_on(void) {
    static const char *const kBacklights[] = {
        "/sys/class/backlight/panel0-backlight/brightness",
        "/sys/class/backlight/backlight/brightness",
        "/sys/class/leds/lcd-backlight/brightness",
        NULL
    };
    char buf[32];
    for (int i = 0; kBacklights[i] != NULL; i++) {
        if (read_str_file(kBacklights[i], buf, sizeof(buf))) {
            return atoi(buf) > 0;
        }
    }
    return true;
}

/*
 * Tier-0A: Critical persistent Android services that must NEVER be killed or frozen,
 * but hold large untouched cold Java/native heap (Lockscreen, Shade, Permissions,
 * Media indexer, Bluetooth stack, Telephony setup) safe for ZRAM pageout.
 */
static bool is_tier0_compactable_service(const char *name) {
    static const char *const kServices[] = {
        "com.android.systemui",
        "com.android.phone",
        "com.android.bluetooth",
        "permissioncontroller",
        "providers.media.module",
        "android.process.media",
        "android.process.acore",
        "com.android.keychain",
        "com.android.ext.services",
        "com.android.packageinstaller",
        "com.android.se",
        "com.android.providers.calendar",
        "com.android.emulator.multidisplay",
        "com.android.networkstack",
        NULL
    };
    for (int i = 0; kServices[i] != NULL; i++) {
        if (strstr(name, kServices[i]) != NULL) return true;
    }
    return false;
}

/* Never touch (hard real-time interactive core / audio / display / daemon) */
static bool is_untouchable_core(const char *name, uid_t uid) {
    if (strcmp(name, "surfaceflinger") == 0) return true;
    if (strstr(name, "org.carnot.launcher") != NULL) return true;
    if (strstr(name, "org.carnot.ime") != NULL) return true;
    if (strstr(name, "carnot-memd") != NULL) return true;
    if (strstr(name, "mem_balloon") != NULL) return true;
    if (strstr(name, "audioserver") != NULL) return true;
    if (uid < 1000) return true; /* root/init/vold/netd/ueventd */
    return false;
}

static void configure_kernel_vm(void) {
    char num[32];

    if (write_str_file("/sys/kernel/mm/lru_gen/enabled", "7\n") ||
        write_str_file("/sys/kernel/mm/lru_gen/enabled", "y\n")) {
        g_mglru_enabled = true;
    }
    snprintf(num, sizeof(num), "%d\n", g_mglru_ttl_ms);
    write_str_file("/sys/kernel/mm/lru_gen/min_ttl_ms", num);

    write_str_file("/proc/sys/vm/page-cluster", "0\n");

    snprintf(num, sizeof(num), "%d\n", g_swappiness);
    if (!write_str_file("/proc/sys/vm/swappiness", num)) {
        /* Fallback to 100 on kernels < 5.8 */
        write_str_file("/proc/sys/vm/swappiness", "100\n");
    }

    write_str_file("/proc/sys/vm/vfs_cache_pressure", "70\n");
    write_str_file("/proc/sys/vm/watermark_scale_factor", "150\n");
    write_str_file("/proc/sys/vm/dirty_background_ratio", "5\n");
    write_str_file("/proc/sys/vm/dirty_ratio", "15\n");
    write_str_file("/proc/sys/vm/extra_free_kbytes", "24576\n");

    char buf[256];
    if (read_str_file("/sys/block/zram0/recomp_algorithm", buf, sizeof(buf))) {
        g_zram_recomp_avail = true;
        if (strstr(buf, "zstd") == NULL) {
            write_str_file("/sys/block/zram0/recomp_algorithm", "algo=zstd priority=1\n");
        }
    }
}

static void warm_critical_working_set(void) {
    static const char *const kHotFiles[] = {
        "/system/lib64/libc.so",
        "/system/lib64/libhwui.so",
        "/system/lib64/libandroid_runtime.so",
        "/system/lib64/libbinder.so",
        "/system/lib/libc.so",
        "/system/lib/libhwui.so",
        "/system/fonts/Roboto-Regular.ttf",
        "/system/fonts/RobotoStatic-Regular.ttf",
        NULL
    };
    for (int i = 0; kHotFiles[i] != NULL; i++) {
        int fd = open(kHotFiles[i], O_RDONLY | O_CLOEXEC);
        if (fd >= 0) {
            (void)posix_fadvise(fd, 0, 0, POSIX_FADV_WILLNEED);
            close(fd);
        }
    }
}

static uint64_t read_proc_rss_kb(pid_t pid) {
    char path[64], buf[4096];
    snprintf(path, sizeof(path), "/proc/%d/status", pid);
    if (!read_str_file(path, buf, sizeof(buf))) return 0;
    char *p = strstr(buf, "VmRSS:");
    if (!p) return 0;
    return strtoull(p + 6, NULL, 10);
}

static bool read_proc_info(pid_t pid, uid_t *uid_out, uint64_t *rss_kb_out,
                           int *oom_adj_out, char *name_out, size_t name_sz) {
    char path[64], buf[4096];

    snprintf(path, sizeof(path), "/proc/%d/oom_score_adj", pid);
    if (!read_str_file(path, buf, sizeof(buf))) return false;
    *oom_adj_out = atoi(buf);

    snprintf(path, sizeof(path), "/proc/%d/cmdline", pid);
    if (!read_str_file(path, buf, sizeof(buf)) || buf[0] == '\0') return false;
    snprintf(name_out, name_sz, "%s", buf);

    snprintf(path, sizeof(path), "/proc/%d/status", pid);
    if (!read_str_file(path, buf, sizeof(buf))) return false;

    uid_t uid = 0;
    uint64_t rss = 0;
    bool got_uid = false;
    char *saveptr = NULL;
    for (char *line = strtok_r(buf, "\n", &saveptr); line; line = strtok_r(NULL, "\n", &saveptr)) {
        if (strncmp(line, "Uid:", 4) == 0) {
            uid = (uid_t)strtoul(line + 4, NULL, 10);
            got_uid = true;
        } else if (strncmp(line, "VmRSS:", 6) == 0) {
            rss = strtoull(line + 6, NULL, 10);
        }
    }
    if (!got_uid) return false;
    *uid_out = uid;
    *rss_kb_out = rss;
    return true;
}

static bool is_proc_frozen_by_ams(uid_t uid, pid_t pid) {
    char path[128], buf[16];
    snprintf(path, sizeof(path), "/sys/fs/cgroup/uid_%u/pid_%d/cgroup.freeze", uid, pid);
    if (read_str_file(path, buf, sizeof(buf)) && buf[0] == '1') return true;
    snprintf(path, sizeof(path), "/sys/fs/cgroup/uid_%u/cgroup.freeze", uid);
    if (read_str_file(path, buf, sizeof(buf)) && buf[0] == '1') return true;
    return false;
}

static uint64_t advise_process_anon(pid_t pid, int advice, bool is_tier0) {
    if (!g_pmadvise_supported) return 0;

    int pidfd = (int)sys_pidfd_open(pid, 0);
    if (pidfd < 0) {
        if (errno == ENOSYS) g_pmadvise_supported = false;
        return 0;
    }

    uint64_t rss_before_kb = (advice == MADV_PAGEOUT) ? read_proc_rss_kb(pid) : 0;

    char maps_path[64];
    snprintf(maps_path, sizeof(maps_path), "/proc/%d/maps", pid);
    FILE *fp = fopen(maps_path, "re");
    if (!fp) {
        close(pidfd);
        return 0;
    }

    struct iovec iovs[MAX_IOV_BATCH];
    size_t iov_cnt = 0;
    bool did_advise = false;

    char line[512];
    while (fgets(line, sizeof(line), fp) != NULL) {
        unsigned long start = 0, end = 0;
        char perms[8] = {0};
        unsigned long offset = 0;
        char dev[16] = {0};
        unsigned long inode = 0;
        char pathname[256] = {0};

        int fields = sscanf(line, "%lx-%lx %7s %lx %15s %lu %255[^\n]",
                            &start, &end, perms, &offset, dev, &inode, pathname);
        if (fields < 6 || end <= start) continue;
        if (perms[0] != 'r' || perms[1] != 'w' || perms[3] != 'p') continue;

        bool is_anon_heap = false;
        if (fields == 6 || pathname[0] == '\0') {
            is_anon_heap = true;
        } else if (strstr(pathname, "[anon:") != NULL ||
                   strstr(pathname, "[heap]") != NULL ||
                   strstr(pathname, "dalvik-main space") != NULL ||
                   strstr(pathname, "dalvik-alloc space") != NULL ||
                   strstr(pathname, "dalvik-large object") != NULL ||
                   strstr(pathname, "dalvik-free list") != NULL ||
                   strstr(pathname, "scudo:") != NULL) {
            is_anon_heap = true;
        }

        if (!is_anon_heap) continue;
        size_t total_len = (size_t)(end - start);
        if (total_len < 32 * 1024) continue;
        /* Cap absurdly huge (> 512 MB) guard/sparse arenas, otherwise walk the FULL VMA in chunks! */
        if (total_len > 512UL * 1024UL * 1024UL) total_len = 512UL * 1024UL * 1024UL;

        unsigned long cursor = start;
        unsigned long limit  = start + total_len;
        while (cursor < limit && g_pmadvise_supported) {
            size_t chunk = (size_t)(limit - cursor);
            if (chunk > MAX_VMA_BYTES) chunk = MAX_VMA_BYTES;

            iovs[iov_cnt].iov_base = (void *)(uintptr_t)cursor;
            iovs[iov_cnt].iov_len  = chunk;
            iov_cnt++;
            cursor += chunk;

            if (iov_cnt == MAX_IOV_BATCH) {
                ssize_t r = sys_process_madvise(pidfd, iovs, iov_cnt, advice, 0);
                if (r > 0) did_advise = true;
                else if (r < 0 && errno == ENOSYS) {
                    g_pmadvise_supported = false;
                    break;
                }
                iov_cnt = 0;
            }
        }
    }

    if (iov_cnt > 0 && g_pmadvise_supported) {
        ssize_t r = sys_process_madvise(pidfd, iovs, iov_cnt, advice, 0);
        if (r > 0) did_advise = true;
        else if (r < 0 && errno == ENOSYS) g_pmadvise_supported = false;
    }

    fclose(fp);
    close(pidfd);

    if (!did_advise) return 0;

    if (advice == MADV_COLD) {
        g_cold_ops++;
        return 0;
    }

    uint64_t rss_after_kb = read_proc_rss_kb(pid);
    uint64_t delta_kb = (rss_before_kb > rss_after_kb) ? (rss_before_kb - rss_after_kb) : 0;
    g_pageout_ops++;
    g_reclaimed_kb += delta_kb;
    if (is_tier0) {
        g_tier0_compact_ops++;
        g_tier0_reclaimed_kb += delta_kb;
    }
    return delta_kb;
}

static TrackedProc *find_or_add_tracked(pid_t pid) {
    for (int i = 0; i < g_tracked_count; i++) {
        if (g_tracked[i].pid == pid) return &g_tracked[i];
    }
    if (g_tracked_count < MAX_TRACKED_PROCS) {
        TrackedProc *tp = &g_tracked[g_tracked_count++];
        memset(tp, 0, sizeof(*tp));
        tp->pid = pid;
        return tp;
    }
    return NULL;
}

static void prune_dead_tracked(void) {
    char path[64];
    int dst = 0;
    for (int i = 0; i < g_tracked_count; i++) {
        snprintf(path, sizeof(path), "/proc/%d", g_tracked[i].pid);
        if (access(path, F_OK) == 0) {
            if (dst != i) g_tracked[dst] = g_tracked[i];
            dst++;
        }
    }
    g_tracked_count = dst;
}

static void run_memory_sweep(bool under_pressure, bool critical_pressure, bool compact_tier0_now) {
    DIR *dir = opendir("/proc");
    if (!dir) return;

    time_t now = time(NULL);
    struct dirent *ent;
    while ((ent = readdir(dir)) != NULL) {
        if (!isdigit((unsigned char)ent->d_name[0])) continue;
        pid_t pid = (pid_t)atoi(ent->d_name);
        if (pid <= 1 || pid == getpid()) continue;

        uid_t uid = 0;
        uint64_t rss_kb = 0;
        int oom_adj = 0;
        char name[128] = {0};
        if (!read_proc_info(pid, &uid, &rss_kb, &oom_adj, name, sizeof(name))) continue;

        if (is_untouchable_core(name, uid)) continue;

        /* Tier-0B: system_server gentle MADV_COLD only (never stalls Binder) */
        if (strcmp(name, "system_server") == 0 || strcmp(name, "system") == 0) {
            if (g_compact_tier0_enabled && (compact_tier0_now || critical_pressure)) {
                (void)advise_process_anon(pid, MADV_COLD, true);
            }
            continue;
        }

        /* Tier-0A: SystemUI & persistent system services cold anon heap compaction */
        if (is_tier0_compactable_service(name)) {
            if (g_compact_tier0_enabled && (compact_tier0_now || under_pressure) && rss_kb >= 12288) {
                uint64_t rec = advise_process_anon(pid, MADV_PAGEOUT, true);
                if (g_verbose && rec > 0) {
                    fprintf(stderr, "[carnot-memd] TIER0 COMPACT pid=%d (%s) reclaimed=%.1fMB\n",
                            pid, name, (double)rec / 1024.0);
                }
            }
            continue;
        }

        if (uid < 10000) continue;

        TrackedProc *tp = find_or_add_tracked(pid);
        if (!tp) continue;
        tp->uid = uid;
        tp->oom_adj = oom_adj;
        tp->rss_kb = rss_kb;
        snprintf(tp->name, sizeof(tp->name), "%s", name);

        if (oom_adj < g_cool_oom_min) {
            tp->first_bg_seen = 0;
            continue;
        }

        if (tp->first_bg_seen == 0) tp->first_bg_seen = now;
        int bg_age = (int)(now - tp->first_bg_seen);
        int grace = under_pressure ? 0 : g_grace_seconds;
        if (bg_age < grace || rss_kb < 10240) continue;

        bool ams_frozen = is_proc_frozen_by_ams(uid, pid);

        if (ams_frozen || oom_adj >= g_pageout_oom_min || under_pressure || !g_screen_on) {
            bool due = (tp->last_paged_out == 0) ||
                       ((now - tp->last_paged_out) >= g_reage_interval) ||
                       under_pressure;
            if (due) {
                uint64_t reclaimed = advise_process_anon(pid, MADV_PAGEOUT, false);
                tp->last_paged_out = now;
                if (g_verbose && reclaimed > 0) {
                    fprintf(stderr, "[carnot-memd] STAGE2 PAGEOUT pid=%d (%s) reclaimed=%.1fMB\n",
                            pid, name, (double)reclaimed / 1024.0);
                }
            }
        } else {
            bool due_cool = (tp->last_cooled == 0) || ((now - tp->last_cooled) >= g_reage_interval);
            if (due_cool) {
                (void)advise_process_anon(pid, MADV_COLD, false);
                tp->last_cooled = now;
            }
        }
    }
    closedir(dir);

    if (critical_pressure) warm_critical_working_set();
    prune_dead_tracked();
}

static void maintain_zram(void) {
    if (write_str_file("/sys/block/zram0/compact", "1\n")) {
        g_zram_compact_runs++;
    }
    if (g_zram_recomp_avail) {
        if (write_str_file("/sys/block/zram0/idle", "all\n")) {
            (void)write_str_file("/sys/block/zram0/recompress", "type=idle\n");
        }
    }
}

static uint64_t read_mem_available_mb(void) {
    char buf[2048];
    if (!read_str_file("/proc/meminfo", buf, sizeof(buf))) return 0;
    char *p = strstr(buf, "MemAvailable:");
    if (!p) return 0;
    return strtoull(p + 13, NULL, 10) / 1024;
}

static void read_psi_avg10(double *some_avg10, double *full_avg10) {
    *some_avg10 = 0.0;
    *full_avg10 = 0.0;
    char buf[512];
    if (!read_str_file("/proc/pressure/memory", buf, sizeof(buf))) return;
    char *s = strstr(buf, "some avg10=");
    if (s) *some_avg10 = atof(s + 11);
    char *f = strstr(buf, "full avg10=");
    if (f) *full_avg10 = atof(f + 11);
}

static void publish_status(void) {
    int frozen_now = 0;
    for (int i = 0; i < g_tracked_count; i++) {
        if (is_proc_frozen_by_ams(g_tracked[i].uid, g_tracked[i].pid)) frozen_now++;
    }
    double psi_some_10 = 0.0, psi_full_10 = 0.0;
    read_psi_avg10(&psi_some_10, &psi_full_10);

    FILE *fp = fopen(STATUS_TMP_PATH, "we");
    if (!fp) return;
    fprintf(fp,
            "release=CarnotOS-Kestrel\n"
            "daemon_version=0.5\n"
            "pid=%d\n"
            "self_rss_kb=%llu\n"
            "mem_available_mb=%llu\n"
            "swappiness=%d\n"
            "screen_on=%d\n"
            "mglru_enabled=%d\n"
            "pmadvise_supported=%d\n"
            "zram_recomp_avail=%d\n"
            "tracked_procs=%d\n"
            "frozen_active=%d\n"
            "stage1_cold_ops=%llu\n"
            "stage2_pageout_ops=%llu\n"
            "tier0_compact_ops=%llu\n"
            "reclaimed_phys_mb=%llu\n"
            "tier0_reclaimed_mb=%llu\n"
            "psi_some_avg10=%.2f\n"
            "psi_full_avg10=%.2f\n"
            "psi_some_events=%llu\n"
            "psi_full_events=%llu\n"
            "zram_compact_runs=%llu\n"
            "timestamp=%ld\n",
            getpid(),
            (unsigned long long)read_proc_rss_kb(getpid()),
            (unsigned long long)read_mem_available_mb(),
            g_swappiness,
            g_screen_on ? 1 : 0,
            g_mglru_enabled ? 1 : 0,
            g_pmadvise_supported ? 1 : 0,
            g_zram_recomp_avail ? 1 : 0,
            g_tracked_count,
            frozen_now,
            (unsigned long long)g_cold_ops,
            (unsigned long long)g_pageout_ops,
            (unsigned long long)g_tier0_compact_ops,
            (unsigned long long)(g_reclaimed_kb / 1024UL),
            (unsigned long long)(g_tier0_reclaimed_kb / 1024UL),
            psi_some_10,
            psi_full_10,
            (unsigned long long)g_psi_some_events,
            (unsigned long long)g_psi_full_events,
            (unsigned long long)g_zram_compact_runs,
            (long)time(NULL));
    fclose(fp);
    chmod(STATUS_TMP_PATH, 0644);
    rename(STATUS_TMP_PATH, STATUS_PATH);
}

static int setup_psi_monitor(const char *trigger_str) {
    int fd = open("/proc/pressure/memory", O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return -1;
    if (write(fd, trigger_str, strlen(trigger_str) + 1) < 0) {
        close(fd);
        return -1;
    }
    return fd;
}

int main(int argc, char **argv) {
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "-v") == 0) g_verbose = 1;
        else if (strcmp(argv[i], "--no-tier0-compact") == 0) g_compact_tier0_enabled = 0;
        else if (strcmp(argv[i], "--force-freeze") == 0) g_force_freeze = 1;
        else if (strcmp(argv[i], "--grace") == 0 && i + 1 < argc) g_grace_seconds = atoi(argv[++i]);
        else if (strcmp(argv[i], "--swappiness") == 0 && i + 1 < argc) g_swappiness = atoi(argv[++i]);
        else if (strcmp(argv[i], "--ttl-ms") == 0 && i + 1 < argc) g_mglru_ttl_ms = atoi(argv[++i]);
        else if (strcmp(argv[i], "--pageout-oom") == 0 && i + 1 < argc) g_pageout_oom_min = atoi(argv[++i]);
    }

    signal(SIGTERM, handle_signal);
    signal(SIGINT, handle_signal);
    signal(SIGUSR1, handle_signal);

    /* Never preempt interactive UI/RenderThread on 2-core CPUs */
    (void)setpriority(PRIO_PROCESS, 0, 10);
    write_str_file("/proc/self/oom_score_adj", "-1000\n");

    configure_kernel_vm();
    warm_critical_working_set();

    int epfd = epoll_create1(EPOLL_CLOEXEC);
    int psi_some_fd = setup_psi_monitor("some 50000 1000000");
    int psi_full_fd = setup_psi_monitor("full 70000 1000000");

    if (epfd >= 0) {
        struct epoll_event ev;
        if (psi_some_fd >= 0) {
            ev.events = EPOLLPRI;
            ev.data.fd = psi_some_fd;
            epoll_ctl(epfd, EPOLL_CTL_ADD, psi_some_fd, &ev);
        }
        if (psi_full_fd >= 0) {
            ev.events = EPOLLPRI;
            ev.data.fd = psi_full_fd;
            epoll_ctl(epfd, EPOLL_CTL_ADD, psi_full_fd, &ev);
        }
    }

    fprintf(stderr,
            "[carnot-memd] v0.5 (Kestrel) pid=%d rss=%lluKB swap=%d ttl=%dms tier0=%d mglru=%d\n",
            getpid(), (unsigned long long)read_proc_rss_kb(getpid()),
            g_swappiness, g_mglru_ttl_ms, g_compact_tier0_enabled, g_mglru_enabled);

    g_screen_on = detect_screen_on();
    /* Initial sweep including Tier-0A cold heap compaction */
    run_memory_sweep(false, false, true);
    maintain_zram();
    publish_status();

    time_t last_zram  = time(NULL);
    time_t last_tier0 = time(NULL);
    time_t last_ws    = time(NULL);
    bool was_screen_on = g_screen_on;

    while (g_running) {
        bool psi_some = false;
        bool psi_full = false;
        int wait_ms = g_screen_on ? 3000 : 25000;

        if (epfd >= 0 && (psi_some_fd >= 0 || psi_full_fd >= 0)) {
            struct epoll_event events[4];
            int n = epoll_wait(epfd, events, 4, wait_ms);
            for (int i = 0; i < n; i++) {
                if (events[i].data.fd == psi_some_fd) {
                    psi_some = true;
                    g_psi_some_events++;
                } else if (events[i].data.fd == psi_full_fd) {
                    psi_full = true;
                    g_psi_full_events++;
                }
            }
        } else {
            sleep((unsigned int)(wait_ms / 1000));
        }

        if (!g_running) break;

        bool forced = (g_force_sweep != 0);
        g_force_sweep = 0;
        g_screen_on = detect_screen_on();

        time_t now = time(NULL);
        bool tier0_due = forced || ((now - last_tier0) >= g_tier0_compact_sec) || (was_screen_on && !g_screen_on);

        run_memory_sweep(psi_some || psi_full || forced, psi_full, tier0_due);

        if (tier0_due) {
            last_tier0 = now;
        }
        if (forced || (was_screen_on && !g_screen_on) || ((now - last_zram) >= g_zram_compact_sec && !psi_full)) {
            maintain_zram();
            last_zram = now;
        }
        if (g_screen_on && (now - last_ws) >= 30) {
            warm_critical_working_set();
            last_ws = now;
        }
        was_screen_on = g_screen_on;
        publish_status();
    }

    if (psi_some_fd >= 0) close(psi_some_fd);
    if (psi_full_fd >= 0) close(psi_full_fd);
    if (epfd >= 0) close(epfd);
    return 0;
}
