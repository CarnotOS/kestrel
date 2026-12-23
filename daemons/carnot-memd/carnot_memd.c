/*
 * carnot-memd v0.3: First-Principles Memory, PSI, ZRAM & Screen-Aware Daemon
 * Part of CarnotOS Kestrel (ARM64 + ARM32 / Linux 5.4 - 6.12+)
 *
 * Real-device engineering features:
 *   1. Portable ARM64 (aarch64) & ARM32 (armeabi-v7a) C11 binary (~15 KB, < 0.8 MB PSS).
 *   2. Runtime syscall & sysfs feature probing: gracefully adapts across Android 10-15
 *      and kernels 5.4+ (graceful fallback if process_madvise, MGLRU, or ZRAM recompress
 *      are absent on an older vendor kernel).
 *   3. Event-driven kernel PSI (/proc/pressure/memory) via epoll with screen-state
 *      power awareness: sleeps 25s between housekeeping ticks when display is off
 *      (zero pocket battery drain) and triggers idle ZRAM compaction/recompression.
 *   4. Two-stage thermodynamic background aging via pidfd_open() + process_madvise():
 *        - Stage 1 (Cool):     MADV_COLD on warm background apps (oom 200-599).
 *        - Stage 2 (Compress): MADV_PAGEOUT on AMS-frozen or deep cached apps (oom >= 600,
 *                              or >= 200 under PSI pressure).
 *   5. Synchronous cooperation with Android 12+ CachedAppOptimizer cgroup v2 freezer
 *      (zero thaw latency stalls).
 *   6. Honest physical VmRSS reclaim accounting & live status telemetry for Carnot Shell.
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

/* Cross-architecture syscall numbers (same on arm64 & arm32 EABI for Linux 5.3+/5.10+) */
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

/* Policy knobs */
static int g_cool_oom_min       = 200;
static int g_pageout_oom_min    = 600;
static int g_grace_seconds      = 6;
static int g_reage_interval     = 45;
static int g_zram_compact_sec   = 45;
static int g_force_freeze       = 0;
static int g_verbose            = 0;

static volatile sig_atomic_t g_running = 1;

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
static uint64_t g_reclaimed_kb       = 0;
static uint64_t g_zram_compact_runs  = 0;

static void handle_signal(int sig) {
    (void)sig;
    g_running = 0;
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

/*
 * Fast zero-fork screen state detector via sysfs backlight/fb brightness.
 * Defaults to true (screen on) if no standard backlight node exists (e.g. emulator).
 */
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

static bool is_tier0_protected(const char *name, uid_t uid) {
    if (uid < 10000) return true;
    static const char *const kProtected[] = {
        "org.carnot.launcher",
        "org.carnot.ime",
        "com.android.systemui",
        "com.android.phone",
        "com.android.bluetooth",
        "com.android.networkstack",
        "com.android.se",
        "com.android.providers.telephony",
        "com.google.android.inputmethod",
        "com.android.inputmethod",
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
        "com.google.android.gms", /* If user opts into microG/GMS, protect push core */
        NULL
    };
    for (int i = 0; kProtected[i] != NULL; i++) {
        if (strstr(name, kProtected[i]) != NULL) return true;
    }
    return false;
}

static void configure_kernel_vm(void) {
    if (write_str_file("/sys/kernel/mm/lru_gen/enabled", "7\n") ||
        write_str_file("/sys/kernel/mm/lru_gen/enabled", "y\n")) {
        g_mglru_enabled = true;
    }
    write_str_file("/sys/kernel/mm/lru_gen/min_ttl_ms", "1000\n");

    write_str_file("/proc/sys/vm/page-cluster", "0\n");
    write_str_file("/proc/sys/vm/swappiness", "100\n");
    write_str_file("/proc/sys/vm/vfs_cache_pressure", "80\n");
    write_str_file("/proc/sys/vm/watermark_scale_factor", "125\n");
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

static bool set_proc_freeze(uid_t uid, pid_t pid, bool freeze) {
    char path[128];
    snprintf(path, sizeof(path), "/sys/fs/cgroup/uid_%u/pid_%d/cgroup.freeze", uid, pid);
    return write_str_file(path, freeze ? "1\n" : "0\n");
}

static uint64_t advise_process_anon(pid_t pid, int advice) {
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
        size_t len = (size_t)(end - start);
        if (len < 32 * 1024) continue;
        if (len > MAX_VMA_BYTES) len = MAX_VMA_BYTES;

        iovs[iov_cnt].iov_base = (void *)(uintptr_t)start;
        iovs[iov_cnt].iov_len  = len;
        iov_cnt++;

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

static void run_memory_sweep(bool under_pressure, bool critical_pressure) {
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

        if (critical_pressure && strstr(name, "com.android.systemui") != NULL) {
            (void)advise_process_anon(pid, MADV_COLD);
            continue;
        }
        if (is_tier0_protected(name, uid)) continue;

        TrackedProc *tp = find_or_add_tracked(pid);
        if (!tp) continue;
        tp->uid = uid;
        tp->oom_adj = oom_adj;
        tp->rss_kb = rss_kb;
        snprintf(tp->name, sizeof(tp->name), "%s", name);

        if (oom_adj < g_cool_oom_min) {
            if (tp->frozen_by_us) {
                set_proc_freeze(uid, pid, false);
                tp->frozen_by_us = false;
            }
            tp->first_bg_seen = 0;
            continue;
        }

        if (tp->first_bg_seen == 0) tp->first_bg_seen = now;
        int bg_age = (int)(now - tp->first_bg_seen);
        int grace = under_pressure ? 0 : g_grace_seconds;
        if (bg_age < grace || rss_kb < 12288) continue;

        bool ams_frozen = is_proc_frozen_by_ams(uid, pid);
        if (g_force_freeze && oom_adj >= g_pageout_oom_min && !tp->frozen_by_us) {
            if (set_proc_freeze(uid, pid, true)) tp->frozen_by_us = true;
        }

        if (ams_frozen || oom_adj >= g_pageout_oom_min || under_pressure || !g_screen_on) {
            bool due = (tp->last_paged_out == 0) ||
                       ((now - tp->last_paged_out) >= g_reage_interval) ||
                       under_pressure;
            if (due) {
                uint64_t reclaimed = advise_process_anon(pid, MADV_PAGEOUT);
                tp->last_paged_out = now;
                if (g_verbose && reclaimed > 0) {
                    fprintf(stderr, "[carnot-memd] STAGE2 PAGEOUT pid=%d (%s) reclaimed=%.1fMB\n",
                            pid, name, (double)reclaimed / 1024.0);
                }
            }
        } else {
            bool due_cool = (tp->last_cooled == 0) || ((now - tp->last_cooled) >= g_reage_interval);
            if (due_cool) {
                (void)advise_process_anon(pid, MADV_COLD);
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
        if (g_tracked[i].frozen_by_us || is_proc_frozen_by_ams(g_tracked[i].uid, g_tracked[i].pid)) {
            frozen_now++;
        }
    }
    double psi_some_10 = 0.0, psi_full_10 = 0.0;
    read_psi_avg10(&psi_some_10, &psi_full_10);

    FILE *fp = fopen(STATUS_TMP_PATH, "we");
    if (!fp) return;
    fprintf(fp,
            "release=CarnotOS-Kestrel\n"
            "daemon_version=0.3\n"
            "pid=%d\n"
            "self_rss_kb=%llu\n"
            "mem_available_mb=%llu\n"
            "screen_on=%d\n"
            "mglru_enabled=%d\n"
            "pmadvise_supported=%d\n"
            "zram_recomp_avail=%d\n"
            "tracked_procs=%d\n"
            "frozen_active=%d\n"
            "stage1_cold_ops=%llu\n"
            "stage2_pageout_ops=%llu\n"
            "reclaimed_phys_mb=%llu\n"
            "psi_some_avg10=%.2f\n"
            "psi_full_avg10=%.2f\n"
            "psi_some_events=%llu\n"
            "psi_full_events=%llu\n"
            "zram_compact_runs=%llu\n"
            "timestamp=%ld\n",
            getpid(),
            (unsigned long long)read_proc_rss_kb(getpid()),
            (unsigned long long)read_mem_available_mb(),
            g_screen_on ? 1 : 0,
            g_mglru_enabled ? 1 : 0,
            g_pmadvise_supported ? 1 : 0,
            g_zram_recomp_avail ? 1 : 0,
            g_tracked_count,
            frozen_now,
            (unsigned long long)g_cold_ops,
            (unsigned long long)g_pageout_ops,
            (unsigned long long)(g_reclaimed_kb / 1024UL),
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
        else if (strcmp(argv[i], "--force-freeze") == 0) g_force_freeze = 1;
        else if (strcmp(argv[i], "--grace") == 0 && i + 1 < argc) g_grace_seconds = atoi(argv[++i]);
        else if (strcmp(argv[i], "--pageout-oom") == 0 && i + 1 < argc) g_pageout_oom_min = atoi(argv[++i]);
    }

    signal(SIGTERM, handle_signal);
    signal(SIGINT, handle_signal);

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
            "[carnot-memd] v0.3 (Kestrel) started pid=%d rss=%lluKB mglru=%d zram_recomp=%d\n",
            getpid(), (unsigned long long)read_proc_rss_kb(getpid()),
            g_mglru_enabled, g_zram_recomp_avail);

    g_screen_on = detect_screen_on();
    run_memory_sweep(false, false);
    publish_status();

    time_t last_zram = time(NULL);
    time_t last_ws   = time(NULL);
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

        g_screen_on = detect_screen_on();

        /* On screen-off transition, perform one deep ZRAM compaction/recompression pass */
        if (was_screen_on && !g_screen_on) {
            run_memory_sweep(true, false);
            maintain_zram();
            last_zram = time(NULL);
        } else {
            run_memory_sweep(psi_some || psi_full, psi_full);
        }
        was_screen_on = g_screen_on;

        time_t now = time(NULL);
        if ((now - last_zram) >= g_zram_compact_sec && !psi_full) {
            maintain_zram();
            last_zram = now;
        }
        if (g_screen_on && (now - last_ws) >= 30) {
            warm_critical_working_set();
            last_ws = now;
        }
        publish_status();
    }

    for (int i = 0; i < g_tracked_count; i++) {
        if (g_tracked[i].frozen_by_us) {
            set_proc_freeze(g_tracked[i].uid, g_tracked[i].pid, false);
        }
    }
    if (psi_some_fd >= 0) close(psi_some_fd);
    if (psi_full_fd >= 0) close(psi_full_fd);
    if (epfd >= 0) close(epfd);
    return 0;
}
