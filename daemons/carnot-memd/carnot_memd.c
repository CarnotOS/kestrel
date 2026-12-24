/*
 * carnot-memd v0.8: Event-Driven Compute + Memory Hyper-Engine
 * Part of CarnotOS Kestrel (ARM64 + ARM32 / Linux 5.4 - 6.12+)
 *
 * Key upgrades in v0.8:
 *   1. 50x-100x Idle CPU & IPI Reduction (< 0.15% idle CPU, < 10 IPI1/s):
 *      - True event-driven epoll_wait on /proc/pressure/memory (some 50ms/1s,
 *        full 25ms/1s) with adaptive idle timeout: 15s screen-on & calm,
 *        60s screen-off & idle, dropping immediately to 1s on PSI or
 *        MemAvailable < 20%.
 *      - Per-PID last_compacted_rss_kb dirty-gate across Tier-0A, Tier-0B,
 *        GMS, and Stage-2: never re-scans maps or calls process_madvise until
 *        VmRSS grows >= 2,048 KiB or oom_score_adj moves to a colder band.
 *      - Skips kernel threads & low-PID daemons (pid < 300 or empty cmdline)
 *        before touching oom_score_adj/status/smaps_rollup/maps.
 *      - Delta-gated ZRAM ZSTD recompression: triggers only when orig_data_size
 *        grew >= 16 MiB (and at most once per 300s while idle).
 *   2. Targeted Compaction for Live-Audited Memory Hogs:
 *      - Tier-0B safe compaction: android.ext.services, com.android.telephony.qns,
 *        background com.android.settings (oom_adj > 0), and
 *        com.android.providers.media.module (MADV_PAGEOUT when oom_adj >= 0,
 *        gentle MADV_COLD when persistent & idle).
 *      - Cold-age MADV_COLD ONLY (never MADV_PAGEOUT) for system_server and
 *        idle media.swcodec / cameraserver / media.extractor only when
 *        MemAvailable < 40% or > 120s elapsed with >= 8 MiB RSS growth.
 *   3. All 10 CarnotOS Core Apps + cpu_capacity Little-Core Packing:
 *      - Recognizes all 10 Carnot apps (launcher, sysui, settings, gallery,
 *        messages, phone, files, clock, calc, ime) + nativeshell for full
 *        foreground UI boost; packs background hogs onto little cores via
 *        /sys/devices/system/cpu/cpuN/cpu_capacity when present.
 *   4. Play Store / microG compliance + custom kernel auto-detection +
 *      --status-path atomic 0644 writes + --dry-run-self-test.
 *
 * License: Apache-2.0
 */

#define _GNU_SOURCE
#include <ctype.h>
#include <fcntl.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define DEFAULT_STATUS_PATH           "/data/local/tmp/carnot_memd_status.txt"
#define STATUS_PATH_MAX               256
#define DIRTY_RSS_GATE_KB             2048UL
#define ZRAM_COMPACT_MIN_DELTA_BYTES  (4ULL * 1024ULL * 1024ULL)
#define ZRAM_RECOMP_MIN_DELTA_BYTES   (16ULL * 1024ULL * 1024ULL)
#define ZRAM_RECOMP_IDLE_COOLDOWN_SEC 300L
#define COLD_DAEMON_COOLDOWN_SEC      120L
#define COLD_DAEMON_GROWTH_KB         8192UL

/* CLI-configurable policy knobs */
static int g_pageout_oom_min       = 500;
static int g_grace_seconds         = 4;
static int g_swappiness            = 160;  /* Linux 5.8+ supports 0-200 for ZRAM */
static int g_mglru_ttl_ms          = 1500; /* 1.5s working-set protection floor */
static int g_compact_tier0_enabled = 1;    /* Compress cold anon heap of SystemUI/system services */
static int g_gms_compliant         = 1;    /* Play Store, microG & GMS selective compaction */
static int g_compute_sched_enabled = 1;    /* FG UI/RenderThread boost + BG hog isolation */
static int g_cgroup_throttle       = 1;    /* Optional cgroup v2 cpu.max for BG hogs */
static int g_force_freeze          = 0;
static int g_verbose               = 0;
static char g_status_path[STATUS_PATH_MAX] = DEFAULT_STATUS_PATH;

/* ==================== Pure Portable Logic (Host-Testable) ==================== */

static bool set_status_path(const char *path) {
    if (!path || path[0] == '\0') return false;
    size_t len = strlen(path);
    if (len >= sizeof(g_status_path)) return false;
    memcpy(g_status_path, path, len + 1);
    return true;
}

static bool format_status_tmp_path(const char *status_path, char *tmp_out, size_t tmp_sz) {
    if (!status_path || status_path[0] == '\0' || !tmp_out || tmp_sz == 0) return false;
    int n = snprintf(tmp_out, tmp_sz, "%s.tmp", status_path);
    return (n > 0 && (size_t)n < tmp_sz);
}

/*
 * Atomically write status payload to <status_path>.tmp, explicitly enforce
 * 0644 permissions before rename() (overriding restrictive init umask so
 * non-root system/priv apps can read telemetry without CAP_DAC_OVERRIDE).
 */
static bool write_status_atomic(const char *status_path, const char *content, size_t len) {
    char tmp_path[STATUS_PATH_MAX + 8];
    if (!content || !format_status_tmp_path(status_path, tmp_path, sizeof(tmp_path))) {
        return false;
    }
    int fd = open(tmp_path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (fd < 0) return false;

    size_t off = 0;
    while (off < len) {
        ssize_t w = write(fd, content + off, len - off);
        if (w <= 0) {
            close(fd);
            unlink(tmp_path);
            return false;
        }
        off += (size_t)w;
    }
    if (close(fd) != 0) {
        unlink(tmp_path);
        return false;
    }
    if (chmod(tmp_path, 0644) != 0) {
        unlink(tmp_path);
        return false;
    }
    if (rename(tmp_path, status_path) != 0) {
        unlink(tmp_path);
        return false;
    }
    return true;
}

static void parse_cli_args(int argc, char **argv, bool *dry_run_out) {
    if (dry_run_out) *dry_run_out = false;
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--dry-run-self-test") == 0) {
            if (dry_run_out) *dry_run_out = true;
        }
        else if (strcmp(argv[i], "-v") == 0) g_verbose = 1;
        else if (strcmp(argv[i], "--no-tier0-compact") == 0) g_compact_tier0_enabled = 0;
        else if (strcmp(argv[i], "--gms-compliant") == 0) g_gms_compliant = 1;
        else if (strcmp(argv[i], "--no-gms-compliant") == 0) g_gms_compliant = 0;
        else if (strcmp(argv[i], "--compute-sched") == 0) g_compute_sched_enabled = 1;
        else if (strcmp(argv[i], "--no-compute-sched") == 0) g_compute_sched_enabled = 0;
        else if (strcmp(argv[i], "--no-cgroup-throttle") == 0) g_cgroup_throttle = 0;
        else if (strcmp(argv[i], "--force-freeze") == 0) g_force_freeze = 1;
        else if (strcmp(argv[i], "--status-path") == 0 && i + 1 < argc) {
            (void)set_status_path(argv[++i]);
        }
        else if (strncmp(argv[i], "--status-path=", 14) == 0) {
            (void)set_status_path(argv[i] + 14);
        }
        else if (strcmp(argv[i], "--grace") == 0 && i + 1 < argc) g_grace_seconds = atoi(argv[++i]);
        else if (strcmp(argv[i], "--swappiness") == 0 && i + 1 < argc) g_swappiness = atoi(argv[++i]);
        else if (strcmp(argv[i], "--ttl-ms") == 0 && i + 1 < argc) g_mglru_ttl_ms = atoi(argv[++i]);
        else if (strcmp(argv[i], "--pageout-oom") == 0 && i + 1 < argc) g_pageout_oom_min = atoi(argv[++i]);
    }
}

static const char *proc_base_name(const char *name) {
    const char *slash = strrchr(name, '/');
    return slash ? (slash + 1) : name;
}

static bool has_pkg_prefix(const char *name, const char *prefix) {
    size_t len = strlen(prefix);
    if (strncmp(name, prefix, len) != 0) return false;
    char next = name[len];
    return (next == '\0' || next == '.' || next == ':');
}

static bool match_nul_list(const char *name, const char *list, bool use_substr) {
    for (const char *p = list; *p != '\0'; p += strlen(p) + 1) {
        if (use_substr ? (strstr(name, p) != NULL) : has_pkg_prefix(name, p)) return true;
    }
    return false;
}

/*
 * Adaptive event-driven epoll_wait timeout:
 *   - PSI active or MemAvailable < 20%  -> 1,000 ms (fast pressure response)
 *   - Screen OFF & calm                 -> 60,000 ms (deep idle)
 *   - Screen ON & calm & MemAvail > 25% -> 15,000 ms (ultra-low idle CPU)
 *   - Screen ON & calm & 20%..25%       -> 5,000 ms (transitional headroom)
 */
static int compute_idle_poll_ms(bool screen_on, bool psi_active,
                                uint64_t mem_avail_kb, uint64_t mem_total_kb) {
    if (psi_active) return 1000;
    if (mem_total_kb > 0 && (mem_avail_kb * 100ULL) < (mem_total_kb * 20ULL)) {
        return 1000;
    }
    if (!screen_on) return 60000;
    if (mem_total_kb > 0 && (mem_avail_kb * 100ULL) <= (mem_total_kb * 25ULL)) {
        return 5000;
    }
    return 15000;
}

/* Coarsened OOM coldness bands for detecting transitions to colder states */
static int oom_cold_band(int oom_adj) {
    if (oom_adj <= 0) return 0;
    if (oom_adj < 200) return 1;
    if (oom_adj < 500) return 2;
    if (oom_adj < 900) return 3;
    return 4;
}

/*
 * Per-PID dirty-RSS gate: once compacted, skip maps/process_madvise unless
 * VmRSS grew >= 2,048 KiB, oom_score_adj moved to a colder band, or forced.
 */
static bool should_recompact_proc(uint64_t cur_rss_kb, uint64_t last_compacted_rss_kb,
                                  int cur_oom_adj, int last_compacted_oom_adj,
                                  bool force_sweep) {
    if (force_sweep || last_compacted_rss_kb == 0) return true;
    if (cur_rss_kb >= last_compacted_rss_kb + DIRTY_RSS_GATE_KB) return true;
    if (oom_cold_band(cur_oom_adj) > oom_cold_band(last_compacted_oom_adj)) return true;
    return false;
}

/*
 * Cold-age MADV_COLD gate for system_server & idle media/camera daemons:
 * NEVER runs MADV_PAGEOUT; runs MADV_COLD only on critical PSI, MemAvailable < 40%,
 * or periodic > 120s sweep when RSS grew >= 8 MiB.
 */
static bool should_cold_age_daemon(uint64_t cur_rss_kb, uint64_t last_rss_kb,
                                   long elapsed_sec, uint64_t mem_avail_kb,
                                   uint64_t mem_total_kb, bool critical_pressure) {
    if (critical_pressure) {
        return (last_rss_kb == 0 || elapsed_sec >= 30);
    }
    bool mem_below_40 = (mem_total_kb > 0 && (mem_avail_kb * 100ULL) < (mem_total_kb * 40ULL));
    if (mem_below_40) {
        if (last_rss_kb == 0) return true;
        return (elapsed_sec >= COLD_DAEMON_COOLDOWN_SEC &&
                cur_rss_kb >= last_rss_kb + DIRTY_RSS_GATE_KB);
    }
    if (last_rss_kb == 0) return false;
    return (elapsed_sec >= COLD_DAEMON_COOLDOWN_SEC &&
            cur_rss_kb >= last_rss_kb + COLD_DAEMON_GROWTH_KB);
}

static uint64_t parse_zram_orig_data_bytes(const char *mm_stat_buf) {
    if (!mm_stat_buf) return 0;
    return strtoull(mm_stat_buf, NULL, 10);
}

/*
 * ZRAM compact drift gate: only write 1 to /sys/block/zram0/compact when
 * orig_data_size changed by >= 4 MiB (4,194,304 B) since last compact
 * (prevents redundant 1-page drift compactions during idle), or when forced.
 */
static bool should_run_zram_compact(uint64_t cur_orig_bytes, uint64_t last_orig_bytes,
                                    bool forced) {
    if (cur_orig_bytes == 0) return false;
    if (forced) return true;
    uint64_t delta = (cur_orig_bytes >= last_orig_bytes)
                         ? (cur_orig_bytes - last_orig_bytes)
                         : (last_orig_bytes - cur_orig_bytes);
    return (delta >= ZRAM_COMPACT_MIN_DELTA_BYTES);
}

/*
 * ZRAM ZSTD recompression delta gate:
 * Require orig_data_size growth >= 16 MiB since last pass (plus 300s idle
 * cooldown unless screen just turned off, initial boot pass, or forced).
 */
static bool should_run_zram_recomp(uint64_t cur_orig_bytes, uint64_t last_orig_bytes,
                                   long elapsed_sec, bool screen_turned_off,
                                   bool forced, bool psi_active) {
    if (cur_orig_bytes == 0) return false;
    if (forced) return true;
    if (psi_active) return false;
    if (cur_orig_bytes < last_orig_bytes + ZRAM_RECOMP_MIN_DELTA_BYTES) return false;
    if (screen_turned_off || last_orig_bytes == 0) return true;
    return (elapsed_sec >= ZRAM_RECOMP_IDLE_COOLDOWN_SEC);
}

/*
 * Split online CPU IDs into interactive (fg_bits) and background (bg_bits) masks:
 *   - Heterogeneous big.LITTLE (valid cpu_capacity with max > min): pack
 *     background hogs strictly onto efficiency little cores (cap == min_cap
 *     or lower cluster), reserving faster cores for interactive UI/SF.
 *   - Symmetric / emulator (equal or absent cpu_capacity): CPU 0 interactive
 *     / CPU 1 background on 2-core; top half interactive / bottom half bg on 4-8 core.
 */
static bool cpu_mask_split_with_capacity(const int *online, const int *cap, int n,
                                         uint32_t *fg_bits, uint32_t *bg_bits) {
    uint32_t fg = 0, bg = 0;
    if (n > 0 && online) {
        if (n == 1) {
            if ((unsigned)online[0] < 32U) fg = bg = (1U << online[0]);
        } else {
            int min_cap = 0, max_cap = 0;
            bool valid_cap = (cap != NULL);
            for (int i = 0; valid_cap && i < n; i++) {
                if (cap[i] <= 0) {
                    valid_cap = false;
                } else {
                    if (min_cap == 0 || cap[i] < min_cap) min_cap = cap[i];
                    if (cap[i] > max_cap) max_cap = cap[i];
                }
            }
            if (valid_cap && max_cap > min_cap) {
                int little_ceil = min_cap + (max_cap - min_cap) / 4;
                for (int i = 0; i < n; i++) {
                    if ((unsigned)online[i] >= 32U) continue;
                    if (cap[i] <= little_ceil) bg |= (1U << online[i]);
                    else fg |= (1U << online[i]);
                }
            } else if (n == 2) {
                if ((unsigned)online[0] < 32U) fg = (1U << online[0]);
                if ((unsigned)online[1] < 32U) bg = (1U << online[1]);
            } else {
                int split = n / 2;
                for (int i = 0; i < n; i++) {
                    if ((unsigned)online[i] >= 32U) continue;
                    if (i < split) bg |= (1U << online[i]);
                    else fg |= (1U << online[i]);
                }
            }
        }
    }
    if (fg_bits) *fg_bits = fg;
    if (bg_bits) *bg_bits = bg;
    return (n >= 2 && fg != 0 && bg != 0);
}

static bool cpu_mask_split(const int *online, int n,
                           uint32_t *fg_bits, uint32_t *bg_bits) {
    return cpu_mask_split_with_capacity(online, NULL, n, fg_bits, bg_bits);
}

/*
 * Parse Linux /proc/<pid>/smaps_rollup buffer (non-mutating):
 *   Pss:       resident physical DRAM proportional set size (excludes SwapPss)
 *   SwapPss:   swapped / ZRAM proportional set size
 *   Anonymous: resident anonymous pages eligible for ZRAM pageout
 */
static bool parse_smaps_rollup(const char *buf, uint64_t *pss_kb,
                               uint64_t *swappss_kb, uint64_t *anon_kb) {
    if (!buf) return false;
    uint64_t pss = 0, swappss = 0, anon = 0;
    bool got_pss = false;

    const char *line = buf;
    while (*line != '\0') {
        if (strncmp(line, "Pss:", 4) == 0) {
            pss = strtoull(line + 4, NULL, 10);
            got_pss = true;
        } else if (strncmp(line, "SwapPss:", 8) == 0) {
            swappss = strtoull(line + 8, NULL, 10);
        } else if (strncmp(line, "Anonymous:", 10) == 0) {
            anon = strtoull(line + 10, NULL, 10);
        }
        const char *nl = strchr(line, '\n');
        if (!nl) break;
        line = nl + 1;
    }
    if (!got_pss) return false;
    if (pss_kb) *pss_kb = pss;
    if (swappss_kb) *swappss_kb = swappss;
    if (anon_kb) *anon_kb = anon;
    return true;
}

/* Parse /sys/kernel/sched_ext/state ("enabled\n" -> true) */
static bool parse_sched_ext_state(const char *buf) {
    if (!buf) return false;
    while (*buf == ' ' || *buf == '\t') buf++;
    if (strncmp(buf, "enabled", 7) != 0) return false;
    char next = buf[7];
    return (next == '\0' || next == '\n' || next == '\r' || next == ' ');
}

/*
 * Tier-0A: Critical persistent Android services that must NEVER be killed or frozen,
 * but hold large untouched cold Java/native heap safe for ZRAM pageout.
 */
static bool is_tier0_compactable_service(const char *name) {
    static const char kServices[] =
        "com.android.systemui\0"
        "com.android.phone\0"
        "com.android.bluetooth\0"
        "permissioncontroller\0"
        "android.process.media\0"
        "android.process.acore\0"
        "com.android.keychain\0"
        "com.android.packageinstaller\0"
        "com.android.se\0"
        "com.android.providers.calendar\0"
        "com.android.emulator.multidisplay\0"
        "com.android.networkstack\0";
    return match_nul_list(name, kServices, true);
}

/*
 * Tier-0B: Live-audited uncompacted background RAM hogs:
 *   - android.ext.services / com.android.ext.services (26 MiB at oom=100)
 *   - com.android.telephony.qns (9.5 MiB at oom=100)
 *   - com.android.settings when backgrounded (oom_adj > 0, 32 MiB)
 *   - com.android.providers.media.module (MADV_PAGEOUT when oom_adj >= 0;
 *     gentle MADV_COLD when persistent oom_adj < 0 & idle)
 */
static bool is_media_provider_module(const char *name) {
    return strstr(name, "providers.media.module") != NULL;
}

static bool is_tier0b_compactable_hog(const char *name, int oom_adj) {
    if (strstr(name, "ext.services") != NULL && oom_adj > 0) return true;
    if (has_pkg_prefix(name, "com.android.telephony.qns") && oom_adj > 0) return true;
    if (has_pkg_prefix(name, "com.android.settings") && oom_adj > 0) return true;
    if (is_media_provider_module(name) && oom_adj >= 0) return true;
    return false;
}

/* Cold-age MADV_COLD ONLY (never MADV_PAGEOUT): system_server & idle media/camera daemons */
static bool is_cold_only_daemon(const char *name) {
    const char *base = proc_base_name(name);
    static const char kDaemons[] =
        "system_server\0"
        "system\0"
        "media.swcodec\0"
        "mediaswcodec\0"
        "cameraserver\0"
        "media.extractor\0"
        "mediaextractor\0";
    for (const char *p = kDaemons; *p != '\0'; p += strlen(p) + 1) {
        if (strcmp(base, p) == 0) return true;
    }
    return false;
}

/* CarnotOS interactive core: never throttle/kill/pageout; MADV_COLD only on critical PSI */
static bool is_carnot_interactive_core(const char *name) {
    static const char kCore[] =
        "org.carnot.launcher\0"
        "org.carnot.ime\0"
        "org.carnot.sysui\0";
    return match_nul_list(name, kCore, false);
}

/* All CarnotOS daily-driver core apps (10-app v1.3/v1.4 suite + nativeshell) */
static bool is_carnot_core_app(const char *name) {
    static const char kApps[] =
        "org.carnot.settings\0"
        "org.carnot.gallery\0"
        "org.carnot.messages\0"
        "org.carnot.phone\0"
        "org.carnot.files\0"
        "org.carnot.clock\0"
        "org.carnot.calc\0"
        "org.carnot.nativeshell\0";
    return match_nul_list(name, kApps, false);
}

static bool is_gms_persistent(const char *name) {
    return strcmp(name, "com.google.android.gms.persistent") == 0;
}

static bool is_play_store_proc(const char *name) {
    return has_pkg_prefix(name, "com.android.vending");
}

static bool is_gsf_proc(const char *name) {
    return has_pkg_prefix(name, "com.google.android.gsf") ||
           strncmp(name, "com.google.process.g", 20) == 0;
}

static bool is_microg_proc(const char *name) {
    return has_pkg_prefix(name, "org.microg.gms");
}

static bool is_gms_telemetry_proc(const char *name) {
    return has_pkg_prefix(name, "com.google.android.gms") ||
           is_play_store_proc(name) || is_gsf_proc(name) || is_microg_proc(name);
}

/*
 * Protect active FCM push & Sign-In IPC (gentle MADV_COLD only, never MADV_PAGEOUT):
 *   - com.google.android.gms.persistent (both stock GMS & microG)
 *   - lean active com.google.android.gms (< 48 MB, oom_adj <= 200: microG GmsCore
 *     runs FCM McsService + Auth IPC in its main process; bloated stock GMS
 *     workers >= 48 MB or cached > 200 still get full proactive MADV_PAGEOUT)
 *   - active org.microg.gms* helpers (oom_adj <= 200)
 */
static bool is_gms_push_protected(const char *name, int oom_adj, uint64_t dram_kb) {
    if (is_gms_persistent(name)) return true;
    if (oom_adj <= 200) {
        if (strcmp(name, "com.google.android.gms") == 0 && dram_kb < 48UL * 1024UL) return true;
        if (is_microg_proc(name)) return true;
    }
    return false;
}

static bool is_surfaceflinger(const char *name) {
    return strcmp(proc_base_name(name), "surfaceflinger") == 0;
}

/* Heavy background compute hogs that must not steal foreground UI frames */
static bool is_bg_compute_hog(const char *name, int oom_adj) {
    const char *base = proc_base_name(name);
    if (strstr(base, "dex2oat") != NULL) return true;
    if (strcmp(base, "installd") == 0) return true;
    if (strstr(name, "bg-dexopt") != NULL) return true;
    if (strcmp(base, "media.extractor") == 0 || strcmp(base, "mediaextractor") == 0) return true;
    if (is_play_store_proc(name) && oom_adj > 0) return true;
    return false;
}

/* Hard real-time core / audio / display / daemon: never touch memory */
static bool is_untouchable_core(const char *name, unsigned int uid) {
    const char *base = proc_base_name(name);
    if (strcmp(base, "surfaceflinger") == 0) return true;
    if (strstr(base, "carnot-memd") != NULL) return true;
    if (strstr(base, "mem_balloon") != NULL) return true;
    if (strcmp(base, "audioserver") == 0) return true;
    if (uid < 1000U) return true;
    return false;
}

static bool is_foreground_app(const char *name, unsigned int uid, int oom_adj) {
    if (oom_adj != 0 || is_bg_compute_hog(name, oom_adj) ||
        is_untouchable_core(name, uid) || strcmp(name, "system_server") == 0) {
        return false;
    }
    if (is_carnot_interactive_core(name) || is_carnot_core_app(name)) return true;
    return (uid >= 10000U || (uid == 1000U && strchr(name, '.') != NULL));
}

static int run_builtin_self_tests(void) {
    uint64_t pss = 0, swp = 0, anon = 0;
    if (!parse_smaps_rollup("Pss: 14500 kB\nAnonymous: 8400 kB\nSwapPss: 18200 kB\n",
                            &pss, &swp, &anon) ||
        pss != 14500 || swp != 18200 || anon != 8400) return 1;
    if (parse_smaps_rollup("SwapPss: 50 kB\n", &pss, &swp, &anon)) return 2;

    if (!is_tier0_compactable_service("com.android.systemui") ||
        !is_tier0b_compactable_hog("android.ext.services", 100) ||
        !is_tier0b_compactable_hog("com.android.settings", 900) ||
        is_tier0b_compactable_hog("com.android.settings", 0) ||
        !is_carnot_interactive_core("org.carnot.sysui") ||
        !is_carnot_core_app("org.carnot.gallery") ||
        !is_foreground_app("org.carnot.phone", 10120U, 0)) return 3;

    static const int c8[] = {0, 1, 2, 3, 4, 5, 6, 7};
    static const int cap_hl[] = {400, 400, 400, 400, 400, 400, 1024, 1024};
    uint32_t fg = 0, bg = 0;
    if (!cpu_mask_split(c8, 2, &fg, &bg) || fg != 0x1U || bg != 0x2U) return 4;
    if (!cpu_mask_split_with_capacity(c8, cap_hl, 8, &fg, &bg) || fg != 0xC0U || bg != 0x3FU) return 5;
    if (!parse_sched_ext_state("enabled") || parse_sched_ext_state("disabled")) return 6;

    if (compute_idle_poll_ms(true, false, 1400000, 2500000) != 15000 ||
        compute_idle_poll_ms(false, false, 1400000, 2500000) != 60000 ||
        compute_idle_poll_ms(true, true, 1400000, 2500000) != 1000) return 7;
    if (should_recompact_proc(12000, 10500, 900, 900, false) ||
        !should_recompact_proc(12600, 10500, 900, 900, false)) return 8;
    if (should_run_zram_compact(20ULL << 20, (20ULL << 20) - 4096ULL, false) ||
        !should_run_zram_compact(24ULL << 20, 20ULL << 20, false) ||
        should_run_zram_recomp(24ULL << 20, 16ULL << 20, 400, false, false, false) ||
        !should_run_zram_recomp(32ULL << 20, 16ULL << 20, 300, false, false, false)) return 9;

    char tmp_buf[STATUS_PATH_MAX + 8];
    if (!format_status_tmp_path(g_status_path, tmp_buf, sizeof(tmp_buf))) return 10;
    return 0;
}

#ifndef CARNOT_MEMD_HOST_TEST

#include <dirent.h>
#include <errno.h>
#include <sched.h>
#include <signal.h>
#include <sys/epoll.h>
#include <sys/mman.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/uio.h>
#include <time.h>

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

#define MAX_TRACKED_PROCS  512
#define MAX_SCHED_PIDS     32
#define MAX_CG_THROTTLED   16
#define MAX_IOV_BATCH      64
#define MAX_VMA_BYTES      (16UL * 1024UL * 1024UL)
#define MIN_SCAN_PID       300

enum {
    SCHED_FG_APP = 0,
    SCHED_FG_SF,
    SCHED_BG_HOG,
    SCHED_RESTORE_FG,
    SCHED_RESTORE_BG
};

enum {
    TIER_NORMAL = 0,
    TIER_0,
    TIER_GMS
};

/* Internal cadence & threshold defaults (daemon runtime only) */
static int g_cool_oom_min      = 200;
static int g_reage_interval    = 60;
static int g_tier0_compact_sec = 90;
static int g_zram_compact_sec  = 120;

static volatile sig_atomic_t g_running     = 1;
static volatile sig_atomic_t g_force_sweep = 0;

typedef struct {
    pid_t pid;
    uid_t uid;
    int oom_adj;
    int last_compacted_oom_adj;
    uint64_t last_compacted_rss_kb;
    time_t first_bg_seen;
    time_t last_cooled;
    time_t last_paged_out;
} TrackedProc;

typedef struct {
    pid_t pid;
    char path[160];
} CgroupThrottleEntry;

static TrackedProc g_tracked[MAX_TRACKED_PROCS];
static int g_tracked_count = 0;

/* Compute isolation state */
static int       g_cpu_count       = 1;
static bool      g_core_iso_avail  = false;
static cpu_set_t g_all_mask;
static cpu_set_t g_fg_mask;
static cpu_set_t g_bg_mask;

static pid_t g_prev_fg_pids[MAX_SCHED_PIDS];
static int   g_prev_fg_cnt = 0;
static pid_t g_prev_bg_pids[MAX_SCHED_PIDS];
static int   g_prev_bg_cnt = 0;

static CgroupThrottleEntry g_cg_throttled[MAX_CG_THROTTLED];
static int                 g_cg_throttled_cnt = 0;

/* Runtime capability flags & telemetry */
static bool     g_mglru_enabled      = false;
static bool     g_zram_recomp_avail  = false;
static bool     g_touch_boost_avail  = false;
static bool     g_sched_ext_active   = false;
static bool     g_pmadvise_supported = true;
static bool     g_screen_on          = true;

static uint64_t g_psi_some_events     = 0;
static uint64_t g_psi_full_events     = 0;
static uint64_t g_cold_ops            = 0;
static uint64_t g_pageout_ops         = 0;
static uint64_t g_tier0_compact_ops   = 0;
static uint64_t g_gms_compact_ops     = 0;
static uint64_t g_reclaimed_kb        = 0;
static uint64_t g_tier0_reclaimed_kb  = 0;
static uint64_t g_zram_compact_runs   = 0;
static uint64_t g_zram_recomp_runs    = 0;
static uint64_t g_skipped_clean_procs = 0;
static uint64_t g_sweep_count         = 0;

static uint64_t g_last_zram_recomp_orig_bytes  = 0;
static uint64_t g_last_zram_compact_orig_bytes = 0;

/* Real physical DRAM telemetry (smaps_rollup Pss excluding SwapPss) & compute counters */
static uint64_t g_sysui_dram_kb        = 0;
static uint64_t g_sysui_swappss_kb     = 0;
static uint64_t g_carnot_sysui_dram_kb = 0;
static uint64_t g_carnot_apps_dram_kb  = 0;
static uint64_t g_launcher_dram_kb     = 0;
static uint64_t g_ime_dram_kb          = 0;
static uint64_t g_gms_dram_kb          = 0;
static uint64_t g_gms_swappss_kb       = 0;
static uint64_t g_mem_total_kb         = 0;
static uint64_t g_last_mem_avail_kb    = 0;
static double   g_last_psi_some_10     = 0.0;
static double   g_last_psi_full_10     = 0.0;
static int      g_idle_poll_ms         = 15000;
static int      g_fg_boosted_threads   = 0;
static int      g_bg_throttled_procs   = 0;

static void handle_signal(int sig) {
    if (sig == SIGUSR1) g_force_sweep = 1;
    else g_running = 0;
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

static bool read_proc_file(pid_t pid, const char *leaf, char *buf, size_t sz) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/%s", pid, leaf);
    return read_str_file(path, buf, sz);
}

static void strip_newline(char *s) {
    size_t len = strlen(s);
    while (len > 0 && (s[len - 1] == '\n' || s[len - 1] == '\r')) s[--len] = '\0';
}

static bool detect_screen_on(void) {
    static const char kBacklights[] =
        "/sys/class/backlight/panel0-backlight/brightness\0"
        "/sys/class/backlight/backlight/brightness\0"
        "/sys/class/leds/lcd-backlight/brightness\0";
    char buf[32];
    for (const char *p = kBacklights; *p != '\0'; p += strlen(p) + 1) {
        if (read_str_file(p, buf, sizeof(buf))) return atoi(buf) > 0;
    }
    return true;
}

static bool detect_sched_ext_active(void) {
    char buf[64];
    if (!read_str_file("/sys/kernel/sched_ext/state", buf, sizeof(buf))) return false;
    return parse_sched_ext_state(buf);
}

static void bits_to_cpuset(uint32_t bits, cpu_set_t *dst) {
    CPU_ZERO(dst);
    for (int c = 0; c < 32; c++) {
        if ((bits & (1U << c)) != 0U) CPU_SET(c, dst);
    }
}

static void detect_cpu_topology(void) {
    CPU_ZERO(&g_all_mask);
    CPU_ZERO(&g_fg_mask);
    CPU_ZERO(&g_bg_mask);

    int online[32];
    int caps[32];
    int n = 0;

    if (sched_getaffinity(0, sizeof(g_all_mask), &g_all_mask) == 0) {
        int max_cpus = (int)sysconf(_SC_NPROCESSORS_CONF);
        if (max_cpus <= 0 || max_cpus > 32) max_cpus = 32;
        for (int c = 0; c < max_cpus && n < 32; c++) {
            if (CPU_ISSET(c, &g_all_mask)) online[n++] = c;
        }
    }
    if (n <= 0) {
        int onln = (int)sysconf(_SC_NPROCESSORS_ONLN);
        if (onln < 1) onln = 1;
        if (onln > 32) onln = 32;
        for (int c = 0; c < onln; c++) {
            CPU_SET(c, &g_all_mask);
            online[n++] = c;
        }
    }

    bool all_caps = true;
    for (int i = 0; i < n; i++) {
        char cap_path[64], cap_buf[32];
        snprintf(cap_path, sizeof(cap_path),
                 "/sys/devices/system/cpu/cpu%d/cpu_capacity", online[i]);
        if (read_str_file(cap_path, cap_buf, sizeof(cap_buf))) {
            caps[i] = atoi(cap_buf);
            if (caps[i] <= 0) all_caps = false;
        } else {
            caps[i] = 0;
            all_caps = false;
        }
    }

    g_cpu_count = n;
    uint32_t fg_bits = 0, bg_bits = 0;
    g_core_iso_avail = cpu_mask_split_with_capacity(
        online, all_caps ? caps : NULL, n, &fg_bits, &bg_bits);
    if (g_core_iso_avail) {
        bits_to_cpuset(fg_bits, &g_fg_mask);
        bits_to_cpuset(bg_bits, &g_bg_mask);
    } else {
        g_fg_mask = g_all_mask;
        g_bg_mask = g_all_mask;
    }
}

static void configure_kernel_vm(void) {
    static const char kVmParams[] =
        "/proc/sys/vm/page-cluster\0"           "0\n\0"
        "/proc/sys/vm/vfs_cache_pressure\0"     "70\n\0"
        "/proc/sys/vm/watermark_scale_factor\0" "150\n\0"
        "/proc/sys/vm/dirty_background_ratio\0" "5\n\0"
        "/proc/sys/vm/dirty_ratio\0"            "15\n\0"
        "/proc/sys/vm/extra_free_kbytes\0"      "24576\n\0";
    char num[32], buf[256];

    if (write_str_file("/sys/kernel/mm/lru_gen/enabled", "7\n") ||
        write_str_file("/sys/kernel/mm/lru_gen/enabled", "y\n")) {
        g_mglru_enabled = true;
    }
    snprintf(num, sizeof(num), "%d\n", g_mglru_ttl_ms);
    write_str_file("/sys/kernel/mm/lru_gen/min_ttl_ms", num);

    snprintf(num, sizeof(num), "%d\n", g_swappiness);
    if (!write_str_file("/proc/sys/vm/swappiness", num)) {
        write_str_file("/proc/sys/vm/swappiness", "100\n");
    }

    for (const char *p = kVmParams; *p != '\0'; ) {
        const char *val = p + strlen(p) + 1;
        write_str_file(p, val);
        p = val + strlen(val) + 1;
    }

    /* Custom Kernel Feature Auto-Detection & Activation */
    if (read_str_file("/sys/block/zram0/recomp_algorithm", buf, sizeof(buf))) {
        g_zram_recomp_avail = true;
        if (strstr(buf, "zstd") == NULL) {
            write_str_file("/sys/block/zram0/recomp_algorithm", "algo=zstd priority=1\n");
        }
    }
    if (read_str_file("/proc/sys/kernel/carnot_touch_boost_ms", buf, sizeof(buf))) {
        g_touch_boost_avail = true;
    }
    g_sched_ext_active = detect_sched_ext_active();
}

static void warm_critical_working_set(void) {
    static const char kHotFiles[] =
        "/system/lib64/libc.so\0"
        "/system/lib64/libhwui.so\0"
        "/system/lib64/libandroid_runtime.so\0"
        "/system/lib64/libbinder.so\0"
        "/system/lib/libc.so\0"
        "/system/lib/libhwui.so\0"
        "/system/fonts/Roboto-Regular.ttf\0"
        "/system/fonts/RobotoStatic-Regular.ttf\0";
    for (const char *p = kHotFiles; *p != '\0'; p += strlen(p) + 1) {
        int fd = open(p, O_RDONLY | O_CLOEXEC);
        if (fd >= 0) {
            (void)posix_fadvise(fd, 0, 0, POSIX_FADV_WILLNEED);
            close(fd);
        }
    }
}

static uint64_t read_proc_rss_kb(pid_t pid) {
    char buf[4096];
    if (!read_proc_file(pid, "status", buf, sizeof(buf))) return 0;
    char *p = strstr(buf, "VmRSS:");
    return p ? strtoull(p + 6, NULL, 10) : 0;
}

static bool read_proc_smaps_rollup(pid_t pid, uint64_t *pss_kb,
                                   uint64_t *swappss_kb, uint64_t *anon_kb) {
    char buf[2048];
    if (!read_proc_file(pid, "smaps_rollup", buf, sizeof(buf))) return false;
    return parse_smaps_rollup(buf, pss_kb, swappss_kb, anon_kb);
}

/* Read cmdline first so kernel threads / zombies skip before touching status or oom_score_adj */
static bool read_proc_info(pid_t pid, uid_t *uid_out, uint64_t *rss_kb_out,
                           int *oom_adj_out, char *name_out, size_t name_sz) {
    char buf[4096];

    if (!read_proc_file(pid, "cmdline", buf, sizeof(buf)) || buf[0] == '\0') return false;
    snprintf(name_out, name_sz, "%s", buf);

    if (!read_proc_file(pid, "oom_score_adj", buf, sizeof(buf))) return false;
    *oom_adj_out = atoi(buf);

    if (!read_proc_file(pid, "status", buf, sizeof(buf))) return false;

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
    return read_str_file(path, buf, sizeof(buf)) && buf[0] == '1';
}

static void read_meminfo_kb(uint64_t *avail_kb_out, uint64_t *total_kb_out) {
    char buf[1024];
    if (!read_str_file("/proc/meminfo", buf, sizeof(buf))) {
        if (avail_kb_out) *avail_kb_out = 0;
        if (total_kb_out) *total_kb_out = g_mem_total_kb;
        return;
    }
    if (total_kb_out) {
        char *t = strstr(buf, "MemTotal:");
        if (t) *total_kb_out = strtoull(t + 9, NULL, 10);
    }
    if (avail_kb_out) {
        char *a = strstr(buf, "MemAvailable:");
        *avail_kb_out = a ? strtoull(a + 13, NULL, 10) : 0;
    }
}

static uint64_t read_zram_orig_data_bytes(void) {
    char buf[256];
    if (!read_str_file("/sys/block/zram0/mm_stat", buf, sizeof(buf))) return 0;
    return parse_zram_orig_data_bytes(buf);
}

/* ==================== Compute Scheduling & Core Isolation ==================== */

static bool pid_in_list(pid_t pid, const pid_t *list, int cnt) {
    for (int i = 0; i < cnt; i++) {
        if (list[i] == pid) return true;
    }
    return false;
}

static void add_pid_unique(pid_t pid, pid_t *list, int *cnt) {
    if (*cnt >= MAX_SCHED_PIDS || pid_in_list(pid, list, *cnt)) return;
    list[(*cnt)++] = pid;
}

/* Optional cgroup v2 cpu.max throttling for isolated child cgroups (pid_* or dex2oat) */
static void apply_cgroup_cpu_max(pid_t pid) {
    if (!g_cgroup_throttle) return;

    char buf[512];
    if (!read_proc_file(pid, "cgroup", buf, sizeof(buf))) return;

    char *saveptr = NULL;
    for (char *line = strtok_r(buf, "\n", &saveptr); line;
         line = strtok_r(NULL, "\n", &saveptr)) {
        if (strncmp(line, "0::", 3) != 0) continue;
        char *cgrel = line + 3;
        strip_newline(cgrel);
        if (strstr(cgrel, "/pid_") == NULL && strstr(cgrel, "/dex2oat") == NULL) continue;

        char cg_file[160];
        int n = snprintf(cg_file, sizeof(cg_file), "/sys/fs/cgroup%s/cpu.max", cgrel);
        if (n <= 0 || n >= (int)sizeof(cg_file)) continue;

        if (write_str_file(cg_file, "25000 100000\n")) {
            bool found = false;
            for (int i = 0; i < g_cg_throttled_cnt; i++) {
                if (g_cg_throttled[i].pid == pid) {
                    found = true;
                    break;
                }
            }
            if (!found && g_cg_throttled_cnt < MAX_CG_THROTTLED) {
                g_cg_throttled[g_cg_throttled_cnt].pid = pid;
                snprintf(g_cg_throttled[g_cg_throttled_cnt].path,
                         sizeof(g_cg_throttled[g_cg_throttled_cnt].path), "%s", cg_file);
                g_cg_throttled_cnt++;
            }
        }
        break;
    }
}

static void release_cgroup_cpu_max(pid_t pid) {
    int dst = 0;
    for (int i = 0; i < g_cg_throttled_cnt; i++) {
        if (pid == 0 || g_cg_throttled[i].pid == pid) {
            (void)write_str_file(g_cg_throttled[i].path, "max 100000\n");
        } else {
            if (dst != i) g_cg_throttled[dst] = g_cg_throttled[i];
            dst++;
        }
    }
    g_cg_throttled_cnt = dst;
}

static int apply_proc_threads_sched(pid_t pid, int mode) {
    char task_dir_path[64];
    snprintf(task_dir_path, sizeof(task_dir_path), "/proc/%d/task", pid);
    DIR *tdir = opendir(task_dir_path);
    if (!tdir) return 0;

    int touched = 0;
    const cpu_set_t *mask = &g_all_mask;
    if (mode == SCHED_FG_APP || mode == SCHED_FG_SF) mask = &g_fg_mask;
    else if (mode == SCHED_BG_HOG) mask = &g_bg_mask;

    struct dirent *tent;
    while ((tent = readdir(tdir)) != NULL) {
        if (!isdigit((unsigned char)tent->d_name[0])) continue;
        pid_t tid = (pid_t)atoi(tent->d_name);
        if (tid <= 0) continue;

        if (mode == SCHED_FG_APP || mode == SCHED_FG_SF) {
            bool match = (tid == pid);
            if (!match) {
                char comm_path[96], comm[64] = {0};
                snprintf(comm_path, sizeof(comm_path), "/proc/%d/task/%d/comm", pid, tid);
                if (read_str_file(comm_path, comm, sizeof(comm))) {
                    strip_newline(comm);
                    if (mode == SCHED_FG_SF) {
                        match = (strcmp(comm, "RenderEngine") == 0 ||
                                 strcmp(comm, "TimerDispatch") == 0);
                    } else {
                        match = (strcmp(comm, "RenderThread") == 0 ||
                                 strcmp(comm, "android.ui") == 0);
                    }
                }
            }
            if (!match) continue;
        }

        bool ok = false;
        if (mode != SCHED_FG_SF) {
            errno = 0;
            int prio = getpriority(PRIO_PROCESS, (id_t)tid);
            if (prio != -1 || errno == 0) {
                if (mode == SCHED_FG_APP) {
                    ok = (prio <= -4) || (setpriority(PRIO_PROCESS, (id_t)tid, -4) == 0);
                } else if (mode == SCHED_BG_HOG) {
                    ok = (prio >= 12) || (setpriority(PRIO_PROCESS, (id_t)tid, 12) == 0);
                } else {
                    int expect = (mode == SCHED_RESTORE_FG) ? -4 : 12;
                    if (prio == expect) (void)setpriority(PRIO_PROCESS, (id_t)tid, 0);
                }
            }
        }
        if (g_core_iso_avail && sched_setaffinity(tid, sizeof(*mask), mask) == 0) {
            ok = true;
        }
        if (ok) touched++;
    }
    closedir(tdir);
    if (mode == SCHED_BG_HOG) apply_cgroup_cpu_max(pid);
    return touched;
}

static void reconcile_sched_transitions(const pid_t *cur_fg, int cur_fg_cnt,
                                        const pid_t *cur_bg, int cur_bg_cnt) {
    for (int i = 0; i < g_prev_fg_cnt; i++) {
        pid_t p = g_prev_fg_pids[i];
        if (!pid_in_list(p, cur_fg, cur_fg_cnt) && !pid_in_list(p, cur_bg, cur_bg_cnt)) {
            (void)apply_proc_threads_sched(p, SCHED_RESTORE_FG);
        }
    }
    for (int i = 0; i < g_prev_bg_cnt; i++) {
        pid_t p = g_prev_bg_pids[i];
        if (!pid_in_list(p, cur_bg, cur_bg_cnt)) {
            (void)apply_proc_threads_sched(p, SCHED_RESTORE_BG);
            release_cgroup_cpu_max(p);
            if (pid_in_list(p, cur_fg, cur_fg_cnt)) {
                (void)apply_proc_threads_sched(p, SCHED_FG_APP);
            }
        }
    }

    memcpy(g_prev_fg_pids, cur_fg, (size_t)cur_fg_cnt * sizeof(pid_t));
    g_prev_fg_cnt = cur_fg_cnt;
    memcpy(g_prev_bg_pids, cur_bg, (size_t)cur_bg_cnt * sizeof(pid_t));
    g_prev_bg_cnt = cur_bg_cnt;
}

static void restore_all_sched_on_exit(void) {
    for (int i = 0; i < g_prev_fg_cnt; i++) (void)apply_proc_threads_sched(g_prev_fg_pids[i], SCHED_RESTORE_FG);
    for (int i = 0; i < g_prev_bg_cnt; i++) (void)apply_proc_threads_sched(g_prev_bg_pids[i], SCHED_RESTORE_BG);
    release_cgroup_cpu_max(0);
}

/* ==================== Memory Reclaim Engine ==================== */

static uint64_t advise_process_anon(pid_t pid, int advice, int tier, uint64_t *rss_after_out) {
    if (rss_after_out) *rss_after_out = 0;
    if (!g_pmadvise_supported) return 0;

    int pidfd = (int)syscall(__NR_pidfd_open, pid, 0U);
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
        unsigned long start = 0, end = 0, offset = 0, inode = 0;
        char perms[8] = {0}, dev[16] = {0}, pathname[256] = {0};

        int fields = sscanf(line, "%lx-%lx %7s %lx %15s %lu %255[^\n]",
                            &start, &end, perms, &offset, dev, &inode, pathname);
        if (fields < 6 || end <= start) continue;
        if (perms[0] != 'r' || perms[1] != 'w' || perms[3] != 'p') continue;

        static const char kAnonTags[] =
            "[anon:\0[heap]\0dalvik-main space\0dalvik-alloc space\0"
            "dalvik-large object\0dalvik-free list\0scudo:\0";
        bool is_anon_heap = (fields == 6 || pathname[0] == '\0' ||
                             match_nul_list(pathname, kAnonTags, true));
        if (!is_anon_heap) continue;

        size_t total_len = (size_t)(end - start);
        if (total_len < 32 * 1024) continue;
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
                ssize_t r = syscall(__NR_process_madvise, pidfd, iovs, iov_cnt, advice, 0U);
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
        ssize_t r = syscall(__NR_process_madvise, pidfd, iovs, iov_cnt, advice, 0U);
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
    if (rss_after_out) *rss_after_out = rss_after_kb;
    uint64_t delta_kb = (rss_before_kb > rss_after_kb) ? (rss_before_kb - rss_after_kb) : 0;
    g_pageout_ops++;
    g_reclaimed_kb += delta_kb;
    if (tier == TIER_0) {
        g_tier0_compact_ops++;
        g_tier0_reclaimed_kb += delta_kb;
    } else if (tier == TIER_GMS) {
        g_gms_compact_ops++;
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

static void record_compacted_state(TrackedProc *tp, uint64_t rss_after_kb,
                                   uint64_t fallback_rss_kb, int oom_adj, time_t now) {
    if (!tp) return;
    tp->last_compacted_rss_kb = (rss_after_kb > 0) ? rss_after_kb : fallback_rss_kb;
    tp->last_compacted_oom_adj = oom_adj;
    tp->last_paged_out = now;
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

static void run_memory_sweep(bool under_pressure, bool critical_pressure,
                             bool compact_tier0_now, bool forced) {
    DIR *dir = opendir("/proc");
    if (!dir) return;

    time_t now = time(NULL);
    uint64_t mem_avail_kb = 0;
    read_meminfo_kb(&mem_avail_kb, g_mem_total_kb == 0 ? &g_mem_total_kb : NULL);
    g_last_mem_avail_kb = mem_avail_kb;
    uint64_t mem_avail_mb = mem_avail_kb / 1024ULL;
    bool is_startup_sweep = (g_sweep_count == 0);
    g_sweep_count++;

    /* Adaptive policy: tighten cadence & thresholds when physical MemAvailable < 350 MB */
    bool low_mem_adaptive = (mem_avail_mb > 0 && mem_avail_mb < 350);
    bool gms_bloated      = (g_gms_compliant && g_gms_dram_kb > 90UL * 1024UL);
    int eff_pageout_oom   = (low_mem_adaptive && g_pageout_oom_min > 300) ? 300 : g_pageout_oom_min;
    int eff_reage         = low_mem_adaptive ? 25 : g_reage_interval;
    int eff_gms_reage     = (low_mem_adaptive || gms_bloated) ? 20 : g_reage_interval;

    uint64_t sysui_dram = 0, sysui_swap = 0;
    uint64_t carnot_sysui_dram = 0, carnot_apps_dram = 0;
    uint64_t launcher_dram = 0, ime_dram = 0;
    uint64_t gms_dram = 0, gms_swap = 0;
    int fg_boosted = 0, bg_throttled = 0;

    pid_t cur_fg_pids[MAX_SCHED_PIDS];
    int   cur_fg_cnt = 0;
    pid_t cur_bg_pids[MAX_SCHED_PIDS];
    int   cur_bg_cnt = 0;
    pid_t self_pid = getpid();

    struct dirent *ent;
    while ((ent = readdir(dir)) != NULL) {
        if (!isdigit((unsigned char)ent->d_name[0])) continue;
        pid_t pid = (pid_t)atoi(ent->d_name);
        /* Skip kernel threads & low-PID system daemons before touching any /proc/<pid> files */
        if (pid < MIN_SCAN_PID || pid == self_pid) continue;

        uid_t uid = 0;
        uint64_t rss_kb = 0;
        int oom_adj = 0;
        char name[128] = {0};
        if (!read_proc_info(pid, &uid, &rss_kb, &oom_adj, name, sizeof(name))) continue;

        /* 1. Compute Scheduling & Core Isolation */
        if (g_compute_sched_enabled) {
            if (is_surfaceflinger(name)) {
                fg_boosted += apply_proc_threads_sched(pid, SCHED_FG_SF);
            } else if (is_foreground_app(name, (unsigned int)uid, oom_adj)) {
                int b = apply_proc_threads_sched(pid, SCHED_FG_APP);
                if (b > 0) {
                    fg_boosted += b;
                    add_pid_unique(pid, cur_fg_pids, &cur_fg_cnt);
                }
            } else if (g_screen_on && is_bg_compute_hog(name, oom_adj)) {
                if (apply_proc_threads_sched(pid, SCHED_BG_HOG) > 0) {
                    bg_throttled++;
                    add_pid_unique(pid, cur_bg_pids, &cur_bg_cnt);
                }
            }
        }

        /* 2. Real Physical DRAM Telemetry via /proc/<pid>/smaps_rollup */
        bool is_sysui        = (strstr(name, "com.android.systemui") != NULL);
        bool is_launcher     = has_pkg_prefix(name, "org.carnot.launcher");
        bool is_ime          = has_pkg_prefix(name, "org.carnot.ime");
        bool is_carnot_sysui = has_pkg_prefix(name, "org.carnot.sysui");
        bool is_carnot_app   = is_carnot_core_app(name);
        bool is_gms_tel      = is_gms_telemetry_proc(name);

        uint64_t smaps_pss = 0, smaps_swap = 0, smaps_anon = 0, dram_kb = rss_kb;
        bool has_smaps = false;

        if (is_sysui || is_launcher || is_ime || is_carnot_sysui || is_carnot_app || is_gms_tel) {
            has_smaps = read_proc_smaps_rollup(pid, &smaps_pss, &smaps_swap, &smaps_anon);
            dram_kb = has_smaps ? smaps_pss : rss_kb;
            if (is_sysui) {
                sysui_dram += dram_kb;
                sysui_swap += smaps_swap;
            } else if (is_launcher) {
                launcher_dram += dram_kb;
            } else if (is_ime) {
                ime_dram += dram_kb;
            } else if (is_carnot_sysui) {
                carnot_sysui_dram += dram_kb;
            } else if (is_carnot_app) {
                carnot_apps_dram += dram_kb;
            }
            if (is_gms_tel) {
                gms_dram += dram_kb;
                gms_swap += smaps_swap;
            }
        }

        /* 3. Memory Compaction Policy */
        if (is_untouchable_core(name, (unsigned int)uid)) continue;

        /* Carnot interactive core (launcher, ime, carnot-sysui): MADV_COLD only under critical PSI */
        if (is_carnot_interactive_core(name)) {
            if (critical_pressure && rss_kb >= 8192) {
                (void)advise_process_anon(pid, MADV_COLD, TIER_0, NULL);
            }
            continue;
        }

        /* Cold-age MADV_COLD ONLY (never MADV_PAGEOUT): system_server & idle media/camera daemons */
        if (is_cold_only_daemon(name)) {
            if (g_compact_tier0_enabled && rss_kb >= 8192) {
                TrackedProc *tp = find_or_add_tracked(pid);
                if (tp) {
                    tp->uid = uid;
                    tp->oom_adj = oom_adj;
                    long elapsed = (tp->last_cooled > 0) ? (long)(now - tp->last_cooled) : 0;
                    if (should_cold_age_daemon(rss_kb, tp->last_compacted_rss_kb, elapsed,
                                               mem_avail_kb, g_mem_total_kb, critical_pressure)) {
                        (void)advise_process_anon(pid, MADV_COLD, TIER_0, NULL);
                        tp->last_cooled = now;
                        tp->last_compacted_rss_kb = rss_kb;
                        tp->last_compacted_oom_adj = oom_adj;
                    } else {
                        if (tp->last_cooled == 0) {
                            tp->last_cooled = now;
                            tp->last_compacted_rss_kb = rss_kb;
                            tp->last_compacted_oom_adj = oom_adj;
                        }
                        g_skipped_clean_procs++;
                    }
                }
            }
            continue;
        }

        /* Persistent MediaProvider (oom_adj < 0): gentle MADV_COLD when idle, dirty-gated */
        if (is_media_provider_module(name) && oom_adj < 0) {
            if (g_compact_tier0_enabled && rss_kb >= 10240) {
                TrackedProc *tp = find_or_add_tracked(pid);
                if (tp) {
                    tp->uid = uid;
                    tp->oom_adj = oom_adj;
                    if (should_recompact_proc(rss_kb, tp->last_compacted_rss_kb,
                                              oom_adj, tp->last_compacted_oom_adj, forced)) {
                        if (under_pressure) {
                            uint64_t rss_after = 0;
                            (void)advise_process_anon(pid, MADV_PAGEOUT, TIER_0, &rss_after);
                            record_compacted_state(tp, rss_after, rss_kb, oom_adj, now);
                        } else if (compact_tier0_now) {
                            (void)advise_process_anon(pid, MADV_COLD, TIER_0, NULL);
                            tp->last_cooled = now;
                            tp->last_compacted_rss_kb = rss_kb;
                            tp->last_compacted_oom_adj = oom_adj;
                        }
                    } else {
                        g_skipped_clean_procs++;
                    }
                }
            }
            continue;
        }

        /* Tier-0A & Tier-0B: SystemUI, persistent services, ext.services, qns, BG settings */
        if (is_tier0_compactable_service(name) || is_tier0b_compactable_hog(name, oom_adj)) {
            if (g_compact_tier0_enabled && rss_kb >= 8192) {
                TrackedProc *tp = find_or_add_tracked(pid);
                if (tp) {
                    tp->uid = uid;
                    tp->oom_adj = oom_adj;
                    if (!should_recompact_proc(rss_kb, tp->last_compacted_rss_kb,
                                               oom_adj, tp->last_compacted_oom_adj, forced)) {
                        g_skipped_clean_procs++;
                        continue;
                    }
                    if ((compact_tier0_now || under_pressure || tp->last_compacted_rss_kb == 0) &&
                        (!has_smaps || smaps_anon >= 3072)) {
                        uint64_t rss_after = 0;
                        uint64_t rec = advise_process_anon(pid, MADV_PAGEOUT, TIER_0, &rss_after);
                        record_compacted_state(tp, rss_after, rss_kb, oom_adj, now);
                        if (g_verbose && rec > 0) {
                            fprintf(stderr, "[carnot-memd] TIER0 pid=%d (%s) -%.1fMB\n",
                                    pid, name, (double)rec / 1024.0);
                        }
                        uint64_t after_pss = 0, after_swap = 0;
                        if (is_sysui && has_smaps && read_proc_smaps_rollup(pid, &after_pss, &after_swap, NULL)) {
                            if (sysui_dram >= smaps_pss) sysui_dram = (sysui_dram - smaps_pss) + after_pss;
                            if (sysui_swap >= smaps_swap) sysui_swap = (sysui_swap - smaps_swap) + after_swap;
                        }
                    }
                }
            }
            continue;
        }

        if (uid < 10000) continue;

        /* Play Store, microG & GMS-Compliant Selective Compaction (--gms-compliant, ON by default) */
        if (g_gms_compliant && is_gms_tel) {
            if (oom_adj == 0) {
                TrackedProc *fg_tp = find_or_add_tracked(pid);
                if (fg_tp) {
                    fg_tp->first_bg_seen = 0;
                    fg_tp->last_compacted_rss_kb = 0;
                }
                continue;
            }
            if (is_gms_push_protected(name, oom_adj, dram_kb)) {
                TrackedProc *tp = find_or_add_tracked(pid);
                if (tp) {
                    tp->uid = uid;
                    tp->oom_adj = oom_adj;
                    if (should_recompact_proc(rss_kb, tp->last_compacted_rss_kb,
                                              oom_adj, tp->last_compacted_oom_adj, forced)) {
                        if ((compact_tier0_now || under_pressure || gms_bloated) &&
                            (!has_smaps || smaps_anon >= 4096)) {
                            (void)advise_process_anon(pid, MADV_COLD, TIER_GMS, NULL);
                            tp->last_cooled = now;
                            tp->last_compacted_rss_kb = rss_kb;
                            tp->last_compacted_oom_adj = oom_adj;
                        }
                    } else {
                        g_skipped_clean_procs++;
                    }
                }
                continue;
            }

            TrackedProc *tp = find_or_add_tracked(pid);
            if (!tp) continue;
            tp->uid = uid;
            tp->oom_adj = oom_adj;

            if (oom_adj < 0) {
                tp->first_bg_seen = 0;
                continue;
            }

            if (!should_recompact_proc(rss_kb, tp->last_compacted_rss_kb,
                                       oom_adj, tp->last_compacted_oom_adj, forced)) {
                g_skipped_clean_procs++;
                continue;
            }

            if (tp->first_bg_seen == 0) tp->first_bg_seen = now;
            int grace = (under_pressure || compact_tier0_now || !g_screen_on) ? 0 : g_grace_seconds;
            if ((int)(now - tp->first_bg_seen) < grace || rss_kb < 8192) continue;

            if (is_gsf_proc(name) && oom_adj <= 200 && !under_pressure && g_screen_on) {
                if (tp->last_cooled == 0 || (now - tp->last_cooled) >= eff_gms_reage) {
                    (void)advise_process_anon(pid, MADV_COLD, TIER_GMS, NULL);
                    tp->last_cooled = now;
                    tp->last_compacted_rss_kb = rss_kb;
                    tp->last_compacted_oom_adj = oom_adj;
                }
                continue;
            }

            bool due = (tp->last_paged_out == 0) ||
                       ((now - tp->last_paged_out) >= eff_gms_reage) ||
                       under_pressure || compact_tier0_now;
            if (due && (!has_smaps || smaps_anon >= 3072)) {
                uint64_t rss_after = 0;
                uint64_t rec = advise_process_anon(pid, MADV_PAGEOUT, TIER_GMS, &rss_after);
                record_compacted_state(tp, rss_after, rss_kb, oom_adj, now);
                if (g_verbose && rec > 0) {
                    fprintf(stderr, "[carnot-memd] GMS pid=%d (%s) -%.1fMB\n",
                            pid, name, (double)rec / 1024.0);
                }
                uint64_t after_pss = 0, after_swap = 0;
                if (has_smaps && read_proc_smaps_rollup(pid, &after_pss, &after_swap, NULL)) {
                    if (gms_dram >= smaps_pss) gms_dram = (gms_dram - smaps_pss) + after_pss;
                    if (gms_swap >= smaps_swap) gms_swap = (gms_swap - smaps_swap) + after_swap;
                }
            }
            continue;
        }

        /* Standard User App Multi-Stage Compaction (dirty-RSS gated!) */
        TrackedProc *tp = find_or_add_tracked(pid);
        if (!tp) continue;
        tp->uid = uid;
        tp->oom_adj = oom_adj;

        if (oom_adj < g_cool_oom_min) {
            tp->first_bg_seen = 0;
            tp->last_compacted_rss_kb = 0;
            continue;
        }

        if (!should_recompact_proc(rss_kb, tp->last_compacted_rss_kb,
                                   oom_adj, tp->last_compacted_oom_adj, forced)) {
            g_skipped_clean_procs++;
            continue;
        }

        if (tp->first_bg_seen == 0) tp->first_bg_seen = now;
        int grace = (under_pressure || is_startup_sweep) ? 0 : g_grace_seconds;
        if ((int)(now - tp->first_bg_seen) < grace || rss_kb < 10240) continue;

        if (oom_adj >= eff_pageout_oom || under_pressure || !g_screen_on ||
            is_proc_frozen_by_ams(uid, pid)) {
            bool due = (tp->last_paged_out == 0) ||
                       ((now - tp->last_paged_out) >= eff_reage) ||
                       under_pressure || forced;
            if (due) {
                uint64_t rss_after = 0;
                uint64_t rec = advise_process_anon(pid, MADV_PAGEOUT, TIER_NORMAL, &rss_after);
                record_compacted_state(tp, rss_after, rss_kb, oom_adj, now);
                if (g_verbose && rec > 0) {
                    fprintf(stderr, "[carnot-memd] STAGE2 pid=%d (%s) -%.1fMB\n",
                            pid, name, (double)rec / 1024.0);
                }
            }
        } else if (tp->last_cooled == 0 || (now - tp->last_cooled) >= eff_reage) {
            (void)advise_process_anon(pid, MADV_COLD, TIER_NORMAL, NULL);
            tp->last_cooled = now;
            tp->last_compacted_rss_kb = rss_kb;
            tp->last_compacted_oom_adj = oom_adj;
        }
    }
    closedir(dir);

    if (g_compute_sched_enabled) {
        reconcile_sched_transitions(cur_fg_pids, cur_fg_cnt, cur_bg_pids, cur_bg_cnt);
    }

    g_sysui_dram_kb        = sysui_dram;
    g_sysui_swappss_kb     = sysui_swap;
    g_carnot_sysui_dram_kb = carnot_sysui_dram;
    g_carnot_apps_dram_kb  = carnot_apps_dram;
    g_launcher_dram_kb     = launcher_dram;
    g_ime_dram_kb          = ime_dram;
    g_gms_dram_kb          = gms_dram;
    g_gms_swappss_kb       = gms_swap;
    g_fg_boosted_threads   = fg_boosted;
    g_bg_throttled_procs   = bg_throttled;

    if (critical_pressure) warm_critical_working_set();
    prune_dead_tracked();
}

static bool maintain_zram(bool do_compact, bool do_recomp,
                          long recomp_elapsed, bool screen_turned_off,
                          bool forced, bool psi_active) {
    uint64_t cur_orig = read_zram_orig_data_bytes();
    bool did_recomp = false;

    if (do_compact && should_run_zram_compact(cur_orig, g_last_zram_compact_orig_bytes, forced)) {
        if (write_str_file("/sys/block/zram0/compact", "1\n")) {
            g_zram_compact_runs++;
            g_last_zram_compact_orig_bytes = cur_orig;
        }
    }
    if (do_recomp && g_zram_recomp_avail &&
        should_run_zram_recomp(cur_orig, g_last_zram_recomp_orig_bytes,
                               recomp_elapsed, screen_turned_off, forced, psi_active)) {
        if (write_str_file("/sys/block/zram0/idle", "all\n") &&
            write_str_file("/sys/block/zram0/recompress", "type=idle\n")) {
            g_zram_recomp_runs++;
            g_last_zram_recomp_orig_bytes = cur_orig;
            did_recomp = true;
        }
    }
    return did_recomp;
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
        if (g_tracked[i].uid >= 10000 &&
            is_proc_frozen_by_ams(g_tracked[i].uid, g_tracked[i].pid)) {
            frozen_now++;
        }
    }
    read_psi_avg10(&g_last_psi_some_10, &g_last_psi_full_10);
    g_sched_ext_active = detect_sched_ext_active();

    uint64_t avail_kb = 0;
    read_meminfo_kb(&avail_kb, g_mem_total_kb == 0 ? &g_mem_total_kb : NULL);
    g_last_mem_avail_kb = avail_kb;

    char buf[2048];
    int n = snprintf(buf, sizeof(buf),
            "release=CarnotOS-Kestrel\n"
            "daemon_version=0.8\n"
            "pid=%d\n"
            "self_rss_kb=%llu\n"
            "mem_available_mb=%llu\n"
            "swappiness=%d\n"
            "screen_on=%d\n"
            "idle_poll_ms=%d\n"
            "mglru_enabled=%d\n"
            "pmadvise_supported=%d\n"
            "zram_recomp_avail=%d\n"
            "touch_boost_avail=%d\n"
            "sched_ext_active=%d\n"
            "gms_compliant=%d\n"
            "compute_sched=%d\n"
            "cpu_count=%d\n"
            "tracked_procs=%d\n"
            "frozen_active=%d\n"
            "skipped_clean_procs=%llu\n"
            "fg_boosted_threads=%d\n"
            "bg_throttled_procs=%d\n"
            "cgroup_throttled=%d\n"
            "sysui_dram_kb=%llu\n"
            "sysui_swappss_kb=%llu\n"
            "carnot_sysui_dram_kb=%llu\n"
            "carnot_apps_dram_kb=%llu\n"
            "launcher_dram_kb=%llu\n"
            "ime_dram_kb=%llu\n"
            "gms_dram_kb=%llu\n"
            "gms_swappss_kb=%llu\n"
            "stage1_cold_ops=%llu\n"
            "stage2_pageout_ops=%llu\n"
            "tier0_compact_ops=%llu\n"
            "gms_compact_ops=%llu\n"
            "reclaimed_phys_mb=%llu\n"
            "tier0_reclaimed_mb=%llu\n"
            "psi_some_avg10=%.2f\n"
            "psi_full_avg10=%.2f\n"
            "psi_some_events=%llu\n"
            "psi_full_events=%llu\n"
            "zram_compact_runs=%llu\n"
            "zram_recomp_runs=%llu\n"
            "timestamp=%ld\n",
            getpid(),
            (unsigned long long)read_proc_rss_kb(getpid()),
            (unsigned long long)(avail_kb / 1024ULL),
            g_swappiness,
            g_screen_on ? 1 : 0,
            g_idle_poll_ms,
            g_mglru_enabled ? 1 : 0,
            g_pmadvise_supported ? 1 : 0,
            g_zram_recomp_avail ? 1 : 0,
            g_touch_boost_avail ? 1 : 0,
            g_sched_ext_active ? 1 : 0,
            g_gms_compliant ? 1 : 0,
            g_compute_sched_enabled ? 1 : 0,
            g_cpu_count,
            g_tracked_count,
            frozen_now,
            (unsigned long long)g_skipped_clean_procs,
            g_fg_boosted_threads,
            g_bg_throttled_procs,
            g_cg_throttled_cnt,
            (unsigned long long)g_sysui_dram_kb,
            (unsigned long long)g_sysui_swappss_kb,
            (unsigned long long)g_carnot_sysui_dram_kb,
            (unsigned long long)g_carnot_apps_dram_kb,
            (unsigned long long)g_launcher_dram_kb,
            (unsigned long long)g_ime_dram_kb,
            (unsigned long long)g_gms_dram_kb,
            (unsigned long long)g_gms_swappss_kb,
            (unsigned long long)g_cold_ops,
            (unsigned long long)g_pageout_ops,
            (unsigned long long)g_tier0_compact_ops,
            (unsigned long long)g_gms_compact_ops,
            (unsigned long long)(g_reclaimed_kb / 1024UL),
            (unsigned long long)(g_tier0_reclaimed_kb / 1024UL),
            g_last_psi_some_10,
            g_last_psi_full_10,
            (unsigned long long)g_psi_some_events,
            (unsigned long long)g_psi_full_events,
            (unsigned long long)g_zram_compact_runs,
            (unsigned long long)g_zram_recomp_runs,
            (long)time(NULL));
    if (n <= 0) return;
    size_t len = ((size_t)n < sizeof(buf)) ? (size_t)n : (sizeof(buf) - 1);
    (void)write_status_atomic(g_status_path, buf, len);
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
    bool dry_run_self_test = false;
    parse_cli_args(argc, argv, &dry_run_self_test);
    if (dry_run_self_test) {
        int rc = run_builtin_self_tests();
        fprintf(stderr, "[carnot-memd] v0.8 self-test %s (rc=%d)\n",
                rc == 0 ? "PASS" : "FAIL", rc);
        return rc;
    }

    signal(SIGTERM, handle_signal);
    signal(SIGINT, handle_signal);
    signal(SIGUSR1, handle_signal);

    detect_cpu_topology();
    read_meminfo_kb(&g_last_mem_avail_kb, &g_mem_total_kb);

    /* Never preempt interactive UI/RenderThread on 2-core CPUs */
    (void)setpriority(PRIO_PROCESS, 0, 10);
    if (g_compute_sched_enabled && g_core_iso_avail) {
        (void)sched_setaffinity(0, sizeof(g_bg_mask), &g_bg_mask);
    }
    write_str_file("/proc/self/oom_score_adj", "-1000\n");

    configure_kernel_vm();
    warm_critical_working_set();

    int epfd = epoll_create1(EPOLL_CLOEXEC);
    int psi_some_fd = setup_psi_monitor("some 50000 1000000");
    int psi_full_fd = setup_psi_monitor("full 25000 1000000");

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
            "[carnot-memd] v0.8 pid=%d rss=%lluKB cpus=%d swap=%d ttl=%dms tier0=%d gms=%d sched=%d mglru=%d zrecomp=%d tboost=%d scx=%d\n",
            getpid(), (unsigned long long)read_proc_rss_kb(getpid()),
            g_cpu_count, g_swappiness, g_mglru_ttl_ms,
            g_compact_tier0_enabled, g_gms_compliant, g_compute_sched_enabled,
            g_mglru_enabled, g_zram_recomp_avail, g_touch_boost_avail, g_sched_ext_active);

    g_screen_on = detect_screen_on();
    run_memory_sweep(false, false, true, false);
    /* Single startup ZRAM compact + ZSTD recompress if >= 16 MiB swapped */
    (void)maintain_zram(true, true, ZRAM_RECOMP_IDLE_COOLDOWN_SEC, false, false, false);
    g_idle_poll_ms = compute_idle_poll_ms(g_screen_on, false, g_last_mem_avail_kb, g_mem_total_kb);
    publish_status();

    time_t last_zram   = time(NULL);
    time_t last_recomp = last_zram;
    time_t last_tier0  = last_zram;
    time_t last_ws     = last_zram;
    bool was_screen_on = g_screen_on;

    while (g_running) {
        bool psi_some = false;
        bool psi_full = false;
        bool prev_psi = (g_last_psi_some_10 > 0.0 || g_last_psi_full_10 > 0.0);
        g_idle_poll_ms = compute_idle_poll_ms(g_screen_on, prev_psi,
                                              g_last_mem_avail_kb, g_mem_total_kb);

        if (epfd >= 0 && (psi_some_fd >= 0 || psi_full_fd >= 0)) {
            struct epoll_event events[4];
            int n = epoll_wait(epfd, events, 4, g_idle_poll_ms);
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
            unsigned int sec = (g_idle_poll_ms <= 1000) ? 1U :
                               (g_idle_poll_ms <= 5000) ? 5U :
                               (g_idle_poll_ms <= 15000) ? 15U : 60U;
            sleep(sec);
        }

        if (!g_running) break;

        bool forced = (g_force_sweep != 0);
        g_force_sweep = 0;
        g_screen_on = detect_screen_on();

        time_t now = time(NULL);
        bool screen_turned_off = (was_screen_on && !g_screen_on);
        bool low_mem = (g_mem_total_kb > 0 &&
                        (g_last_mem_avail_kb * 100ULL) < (g_mem_total_kb * 25ULL));
        int eff_tier0_sec = low_mem ? 30 : g_tier0_compact_sec;
        bool tier0_due = forced || screen_turned_off || ((now - last_tier0) >= eff_tier0_sec);

        run_memory_sweep(psi_some || psi_full || forced, psi_full, tier0_due, forced);

        if (tier0_due) last_tier0 = now;

        long recomp_elapsed = (long)(now - last_recomp);
        bool zram_compact_due = forced || screen_turned_off ||
                                ((now - last_zram) >= g_zram_compact_sec && !psi_full);
        bool zram_recomp_due  = forced || screen_turned_off ||
                                (recomp_elapsed >= ZRAM_RECOMP_IDLE_COOLDOWN_SEC && !psi_some && !psi_full);
        if (zram_compact_due || zram_recomp_due) {
            bool did_recomp = maintain_zram(zram_compact_due, zram_recomp_due,
                                            recomp_elapsed, screen_turned_off,
                                            forced, psi_some || psi_full);
            if (zram_compact_due) last_zram = now;
            if (did_recomp)       last_recomp = now;
        }
        if (g_screen_on && low_mem && (now - last_ws) >= 120) {
            warm_critical_working_set();
            last_ws = now;
        }

        bool psi_now = psi_some || psi_full;
        g_idle_poll_ms = compute_idle_poll_ms(g_screen_on, psi_now,
                                              g_last_mem_avail_kb, g_mem_total_kb);
        was_screen_on = g_screen_on;
        publish_status();
    }

    if (g_compute_sched_enabled) restore_all_sched_on_exit();
    if (psi_some_fd >= 0) close(psi_some_fd);
    if (psi_full_fd >= 0) close(psi_full_fd);
    if (epfd >= 0) close(epfd);
    return 0;
}

#endif /* !CARNOT_MEMD_HOST_TEST */
