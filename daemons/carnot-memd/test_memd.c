/*
 * Host unit test suite for carnot-memd v0.8 pure parser & policy logic.
 * Compiles cleanly on macOS & Linux CI via host clang/gcc (-std=c11 -Wall -Wextra -Werror).
 */

#define CARNOT_MEMD_HOST_TEST 1
#include "carnot_memd.c"

#include <assert.h>

static void test_smaps_rollup_parser(void) {
    uint64_t pss = 99, swp = 99, anon = 99;

    const char *typical =
        "00400000-7ffffffff000 ---p 00000000 00:00 0    [rollup]\n"
        "Rss:               68420 kB\n"
        "Pss:               24156 kB\n"
        "Pss_Dirty:         18200 kB\n"
        "Pss_Anon:          16000 kB\n"
        "Pss_File:           8156 kB\n"
        "Shared_Clean:      21000 kB\n"
        "Private_Dirty:     18920 kB\n"
        "Anonymous:         16040 kB\n"
        "Swap:              41200 kB\n"
        "SwapPss:           40960 kB\n"
        "Locked:                0 kB\n";

    assert(parse_smaps_rollup(typical, &pss, &swp, &anon));
    assert(pss == 24156);
    assert(swp == 40960);
    assert(anon == 16040);

    const char *no_pss =
        "Rss: 1200 kB\n"
        "Pss_Dirty: 800 kB\n"
        "Pss_Anon: 600 kB\n"
        "SwapPss: 400 kB\n";
    assert(!parse_smaps_rollup(no_pss, &pss, &swp, &anon));
    assert(!parse_smaps_rollup("", &pss, &swp, &anon));
    assert(!parse_smaps_rollup(NULL, &pss, &swp, &anon));

    assert(parse_smaps_rollup("Pss: 512 kB\nSwapPss: 1024 kB\n", &pss, NULL, NULL));
    assert(pss == 512);
}

static void test_cpu_mask_split(void) {
    uint32_t fg = 0, bg = 0;

    /* 1-core: isolation unavailable */
    int c1[] = {0};
    assert(!cpu_mask_split(c1, 1, &fg, &bg));
    assert(fg == 0x1U && bg == 0x1U);

    /* 2-core symmetric: CPU 0 interactive, CPU 1 background */
    int c2[] = {0, 1};
    assert(cpu_mask_split(c2, 2, &fg, &bg));
    assert(fg == 0x1U && bg == 0x2U && (fg & bg) == 0);

    /* 4-core symmetric: top half (2,3) interactive, bottom half (0,1) background */
    int c4[] = {0, 1, 2, 3};
    assert(cpu_mask_split(c4, 4, &fg, &bg));
    assert(fg == ((1U << 2) | (1U << 3)));
    assert(bg == ((1U << 0) | (1U << 1)));

    /* 8-core symmetric */
    int c8[] = {0, 1, 2, 3, 4, 5, 6, 7};
    assert(cpu_mask_split(c8, 8, &fg, &bg));
    assert(fg == 0xF0U && bg == 0x0FU);

    /* Equal cpu_capacity (symmetric SMP / emulator): falls back cleanly to half split */
    int cap_sym[] = {1024, 1024, 1024, 1024};
    assert(cpu_mask_split_with_capacity(c4, cap_sym, 4, &fg, &bg));
    assert(fg == 0xCU && bg == 0x3U);

    /* Heterogeneous 6 LITTLE + 2 big (e.g. Unisoc T606 / Helio G85 / SD680) */
    int cap_6l2b[] = {400, 400, 400, 400, 400, 400, 1024, 1024};
    assert(cpu_mask_split_with_capacity(c8, cap_6l2b, 8, &fg, &bg));
    assert(bg == 0x3FU); /* CPUs 0..5 little cores */
    assert(fg == 0xC0U); /* CPUs 6..7 big cores */

    /* Heterogeneous tri-cluster 4L + 3M + 1B */
    int cap_tri[] = {300, 300, 300, 300, 750, 750, 750, 1024};
    assert(cpu_mask_split_with_capacity(c8, cap_tri, 8, &fg, &bg));
    assert(bg == 0x0FU); /* CPUs 0..3 little cores only */
    assert(fg == 0xF0U); /* CPUs 4..7 mid+big cores */

    /* Reversed topology (2 big on 0..1, 6 little on 2..7) */
    int cap_rev[] = {1024, 1024, 400, 400, 400, 400, 400, 400};
    assert(cpu_mask_split_with_capacity(c8, cap_rev, 8, &fg, &bg));
    assert(fg == 0x03U && bg == 0xFCU);

    /* Empty / NULL */
    assert(!cpu_mask_split(NULL, 0, &fg, &bg));
    assert(fg == 0 && bg == 0);
}

static void test_idle_poll_and_dirty_gates(void) {
    const uint64_t total_kb = 2500000ULL; /* ~2.44 GiB */

    /* Adaptive idle poll timeout */
    assert(compute_idle_poll_ms(true,  false, 1400000ULL, total_kb) == 15000); /* 56% avail, screen on */
    assert(compute_idle_poll_ms(false, false, 1400000ULL, total_kb) == 60000); /* 56% avail, screen off */
    assert(compute_idle_poll_ms(true,  false,  550000ULL, total_kb) == 5000);  /* 22% avail, transitional */
    assert(compute_idle_poll_ms(true,  false,  450000ULL, total_kb) == 1000);  /* 18% avail -> 1s */
    assert(compute_idle_poll_ms(false, false,  450000ULL, total_kb) == 1000);  /* 18% avail even screen off */
    assert(compute_idle_poll_ms(true,  true,  1400000ULL, total_kb) == 1000);  /* PSI fired -> 1s */
    assert(compute_idle_poll_ms(false, true,  1400000ULL, total_kb) == 1000);  /* PSI fired screen off -> 1s */

    /* Per-PID dirty-RSS gate */
    assert(should_recompact_proc(20000, 0, 900, 0, false));        /* never compacted */
    assert(!should_recompact_proc(10000, 10000, 900, 900, false)); /* zero growth */
    assert(!should_recompact_proc(12047, 10000, 900, 900, false)); /* < 2048 KiB growth */
    assert(should_recompact_proc(12048, 10000, 900, 900, false));  /* >= 2048 KiB growth */
    assert(should_recompact_proc(10000, 10000, 900, 200, false));  /* moved to colder OOM band */
    assert(!should_recompact_proc(10000, 10000, 915, 905, false)); /* same cached OOM band */
    assert(should_recompact_proc(10000, 10000, 900, 900, true));   /* forced SIGUSR1 */

    /* Cold-age MADV_COLD gate for system_server & idle media/camera daemons */
    assert(!should_cold_age_daemon(170000, 0, 0, 1400000, total_kb, false));        /* 56% free -> no startup cold */
    assert(should_cold_age_daemon(170000, 0, 0, 900000, total_kb, false));          /* 36% free (<40%) -> allow */
    assert(!should_cold_age_daemon(175000, 170000, 200, 1400000, total_kb, false)); /* only +5 MiB < 8 MiB */
    assert(!should_cold_age_daemon(180000, 170000, 60, 1400000, total_kb, false));  /* only 60s < 120s */
    assert(should_cold_age_daemon(178192, 170000, 120, 1400000, total_kb, false));  /* >= 120s & +8 MiB */
    assert(should_cold_age_daemon(170000, 170000, 30, 1400000, total_kb, true));    /* critical PSI */

    /* ZRAM compact drift gate (>= 4 MiB = 4,194,304 B change) */
    const uint64_t mb = 1024ULL * 1024ULL;
    assert(parse_zram_orig_data_bytes("278913024 56524800 59895808 0") == 278913024ULL);
    assert(parse_zram_orig_data_bytes(NULL) == 0ULL);
    assert(!should_run_zram_compact(0, 0, false));
    assert(!should_run_zram_compact(0, 10 * mb, true));
    assert(!should_run_zram_compact(2 * mb, 0, false));
    assert(should_run_zram_compact(4 * mb, 0, false));
    assert(!should_run_zram_compact(20 * mb + 4096ULL, 20 * mb, false));       /* 1-page growth drift */
    assert(!should_run_zram_compact(20 * mb - 4096ULL, 20 * mb, false));       /* 1-page shrink drift */
    assert(!should_run_zram_compact(24 * mb - 1ULL, 20 * mb, false));          /* 4 MiB - 1 B */
    assert(!should_run_zram_compact(16 * mb + 1ULL, 20 * mb, false));          /* -(4 MiB - 1 B) */
    assert(should_run_zram_compact(24 * mb, 20 * mb, false));                  /* +4 MiB growth */
    assert(should_run_zram_compact(16 * mb, 20 * mb, false));                  /* -4 MiB shrink */
    assert(should_run_zram_compact(20 * mb + 4096ULL, 20 * mb, true));         /* forced SIGUSR1 */

    /* ZRAM ZSTD recompression delta gate (>= 16 MiB + 300s idle cooldown) */
    assert(!should_run_zram_recomp(0, 0, 600, false, false, false));                /* nothing in ZRAM */
    assert(!should_run_zram_recomp(10 * mb, 0, 600, false, false, false));          /* < 16 MiB */
    assert(should_run_zram_recomp(20 * mb, 0, 0, false, false, false));             /* initial >= 16 MiB */
    assert(!should_run_zram_recomp(30 * mb, 20 * mb, 600, false, false, false));    /* delta 10 MiB < 16 MiB */
    assert(!should_run_zram_recomp(40 * mb, 20 * mb, 120, false, false, false));    /* 120s < 300s cooldown */
    assert(should_run_zram_recomp(40 * mb, 20 * mb, 120, true, false, false));      /* screen-off + >= 16 MiB */
    assert(should_run_zram_recomp(40 * mb, 20 * mb, 300, false, false, false));     /* >= 300s + >= 16 MiB */
    assert(!should_run_zram_recomp(40 * mb, 20 * mb, 600, false, false, true));     /* PSI active -> defer */
    assert(should_run_zram_recomp(20 * mb, 20 * mb, 5, false, true, false));        /* forced SIGUSR1 */
}

static void test_process_classifiers(void) {
    /* Tier-0A compactable services */
    assert(is_tier0_compactable_service("com.android.systemui"));
    assert(is_tier0_compactable_service("com.android.phone"));
    assert(is_tier0_compactable_service("com.android.bluetooth"));
    assert(is_tier0_compactable_service("com.google.android.permissioncontroller"));
    assert(!is_tier0_compactable_service("org.carnot.sysui"));
    assert(!is_tier0_compactable_service("org.carnot.launcher"));
    assert(!is_tier0_compactable_service("com.google.android.gms.persistent"));

    /* Tier-0B live-audited background RAM hogs */
    assert(is_tier0b_compactable_hog("android.ext.services", 100));
    assert(is_tier0b_compactable_hog("com.google.android.ext.services", 100));
    assert(!is_tier0b_compactable_hog("android.ext.services", 0));
    assert(is_tier0b_compactable_hog("com.android.telephony.qns", 100));
    assert(!is_tier0b_compactable_hog("com.android.telephony.qns", 0));
    assert(is_tier0b_compactable_hog("com.android.settings", 900));
    assert(is_tier0b_compactable_hog("com.android.settings", 200));
    assert(!is_tier0b_compactable_hog("com.android.settings", 0)); /* foreground settings never compacted */
    assert(is_tier0b_compactable_hog("com.android.providers.media.module", 0));
    assert(is_tier0b_compactable_hog("com.android.providers.media.module", 200));
    assert(!is_tier0b_compactable_hog("com.android.providers.media.module", -700)); /* handled via gentle MADV_COLD */
    assert(is_media_provider_module("com.android.providers.media.module"));

    /* Cold-age MADV_COLD ONLY daemons */
    assert(is_cold_only_daemon("system_server"));
    assert(is_cold_only_daemon("media.swcodec"));
    assert(is_cold_only_daemon("/apex/com.android.media.swcodec/bin/mediaswcodec"));
    assert(is_cold_only_daemon("/system/bin/cameraserver"));
    assert(is_cold_only_daemon("media.extractor"));
    assert(is_cold_only_daemon("/system/bin/mediaextractor"));
    assert(!is_cold_only_daemon("com.android.systemui"));

    /* CarnotOS interactive core protection (3 resident core surfaces) */
    assert(is_carnot_interactive_core("org.carnot.launcher"));
    assert(is_carnot_interactive_core("org.carnot.ime"));
    assert(is_carnot_interactive_core("org.carnot.sysui"));
    assert(is_carnot_interactive_core("org.carnot.sysui:panel"));
    assert(!is_carnot_interactive_core("org.carnot.sysui_other"));
    assert(!is_carnot_interactive_core("com.android.systemui"));

    /* All 10 CarnotOS apps + nativeshell foreground UI compute boost */
    static const char *const kAllCarnotApps[] = {
        "org.carnot.launcher",
        "org.carnot.sysui",
        "org.carnot.settings",
        "org.carnot.gallery",
        "org.carnot.messages",
        "org.carnot.phone",
        "org.carnot.files",
        "org.carnot.clock",
        "org.carnot.calc",
        "org.carnot.ime",
        "org.carnot.nativeshell",
        NULL
    };
    for (int i = 0; kAllCarnotApps[i] != NULL; i++) {
        assert(is_foreground_app(kAllCarnotApps[i], 10150U, 0));
        assert(is_foreground_app(kAllCarnotApps[i], 1000U, 0));
        assert(!is_foreground_app(kAllCarnotApps[i], 10150U, 700));
        assert(!is_bg_compute_hog(kAllCarnotApps[i], 700));
    }
    assert(is_carnot_core_app("org.carnot.settings"));
    assert(is_carnot_core_app("org.carnot.gallery"));
    assert(is_carnot_core_app("org.carnot.messages"));
    assert(is_carnot_core_app("org.carnot.phone"));
    assert(is_carnot_core_app("org.carnot.files"));
    assert(is_carnot_core_app("org.carnot.clock"));
    assert(is_carnot_core_app("org.carnot.calc"));
    assert(is_carnot_core_app("org.carnot.nativeshell"));
    assert(!is_carnot_core_app("org.carnot.launcher"));

    /* Other foreground & background hog checks */
    assert(is_foreground_app("com.android.vending", 10120U, 0));
    assert(is_foreground_app("com.android.settings", 1000U, 0));
    assert(!is_foreground_app("system_server", 1000U, 0));
    assert(!is_foreground_app("/system/bin/surfaceflinger", 1000U, 0));
    assert(!is_foreground_app("/apex/com.android.art/bin/dex2oat64", 10120U, 0));
    assert(!is_foreground_app("/system/bin/installd", 0U, 0));

    assert(is_bg_compute_hog("/apex/com.android.art/bin/dex2oat64", 0));
    assert(is_bg_compute_hog("/system/bin/installd", 0));
    assert(is_bg_compute_hog("bg-dexopt", 0));
    assert(is_bg_compute_hog("media.extractor", 0));
    assert(is_bg_compute_hog("/system/bin/mediaextractor", 0));
    assert(is_bg_compute_hog("com.android.vending", 200));
    assert(is_bg_compute_hog("com.android.vending:background", 500));
    assert(!is_bg_compute_hog("com.android.vending", 0));

    /* GMS, microG & Play Store classification */
    assert(is_gms_persistent("com.google.android.gms.persistent"));
    assert(!is_gms_persistent("com.google.android.gms"));
    assert(is_microg_proc("org.microg.gms.droidguard"));
    assert(!is_microg_proc("org.microg.other"));
    assert(is_gms_telemetry_proc("com.google.android.gms.persistent"));
    assert(is_gms_telemetry_proc("com.google.android.gms.ui"));
    assert(is_gms_telemetry_proc("com.google.android.gms.unstable"));
    assert(is_gms_telemetry_proc("com.google.android.gms"));
    assert(is_gms_telemetry_proc("com.android.vending"));
    assert(is_gms_telemetry_proc("com.google.android.gsf"));
    assert(is_gms_telemetry_proc("org.microg.gms.droidguard"));
    assert(!is_gms_telemetry_proc("com.google.android.gmsspoof"));

    /* microG FCM push & Sign-In protection vs bloated stock GMS worker compaction */
    assert(is_gms_push_protected("com.google.android.gms.persistent", -800, 90000));
    assert(is_gms_push_protected("com.google.android.gms.persistent", 200, 90000));
    assert(is_gms_push_protected("com.google.android.gms", 100, 28000));
    assert(is_gms_push_protected("com.google.android.gms", 200, 35000));
    assert(is_gms_push_protected("org.microg.gms.droidguard", 200, 12000));
    assert(!is_gms_push_protected("com.google.android.gms", 200, 95000));
    assert(!is_gms_push_protected("com.google.android.gms", 700, 28000));
    assert(!is_gms_push_protected("com.google.android.gms.ui", 200, 25000));
    assert(!is_gms_push_protected("com.google.android.gms.unstable", 200, 25000));
    assert(!is_gms_push_protected("com.android.vending", 200, 25000));

    /* Hard real-time untouchable core & surfaceflinger */
    assert(is_surfaceflinger("/system/bin/surfaceflinger"));
    assert(is_surfaceflinger("surfaceflinger"));
    assert(!is_surfaceflinger("com.android.systemui"));
    assert(is_untouchable_core("/system/bin/surfaceflinger", 1000U));
    assert(is_untouchable_core("/system/bin/audioserver", 1041U));
    assert(is_untouchable_core("/data/local/tmp/carnot-memd", 0U));
    assert(!is_untouchable_core("org.carnot.sysui", 10100U));
    assert(!is_untouchable_core("com.android.systemui", 10101U));
}

static void test_sched_ext_parser(void) {
    assert(parse_sched_ext_state("enabled\n"));
    assert(parse_sched_ext_state("enabled\r\n"));
    assert(parse_sched_ext_state("enabled"));
    assert(parse_sched_ext_state("  enabled  "));
    assert(!parse_sched_ext_state("disabled\n"));
    assert(!parse_sched_ext_state("enabling\n"));
    assert(!parse_sched_ext_state("enabled_extra\n"));
    assert(!parse_sched_ext_state(""));
    assert(!parse_sched_ext_state(NULL));
}

static void test_status_path_and_permissions(void) {
    bool dry_run = false;

    assert(strcmp(g_status_path, "/data/local/tmp/carnot_memd_status.txt") == 0);

    char *argv_split[] = {
        "carnot-memd", "--status-path", "/data/misc/carnot/status.txt",
        "--grace", "4", "--swappiness", "160", "--ttl-ms", "1500",
        "--pageout-oom", "500", "--gms-compliant", "--compute-sched",
        "--dry-run-self-test"
    };
    parse_cli_args(14, argv_split, &dry_run);
    assert(dry_run);
    assert(strcmp(g_status_path, "/data/misc/carnot/status.txt") == 0);
    assert(g_grace_seconds == 4 && g_swappiness == 160 && g_mglru_ttl_ms == 1500);
    assert(g_pageout_oom_min == 500 && g_gms_compliant == 1 && g_compute_sched_enabled == 1);
    assert(g_compact_tier0_enabled == 1 && g_cgroup_throttle == 1);
    assert(g_force_freeze == 0 && g_verbose == 0);
    assert(run_builtin_self_tests() == 0);

    char *argv_eq[] = {
        "carnot-memd", "--status-path=/data/local/tmp/custom_status.txt"
    };
    parse_cli_args(2, argv_eq, &dry_run);
    assert(!dry_run);
    assert(strcmp(g_status_path, "/data/local/tmp/custom_status.txt") == 0);

    char too_long[STATUS_PATH_MAX + 32];
    memset(too_long, 'a', sizeof(too_long) - 1);
    too_long[0] = '/';
    too_long[sizeof(too_long) - 1] = '\0';
    assert(!set_status_path(""));
    assert(!set_status_path(NULL));
    assert(!set_status_path(too_long));
    assert(strcmp(g_status_path, "/data/local/tmp/custom_status.txt") == 0);

    char small_buf[12];
    assert(!format_status_tmp_path("/data/misc/carnot/status.txt", small_buf, sizeof(small_buf)));

    char dir_tmpl[] = "/tmp/carnot_memd_test_XXXXXX";
    char *dir = mkdtemp(dir_tmpl);
    assert(dir != NULL);

    char target_path[STATUS_PATH_MAX];
    char tmp_path[STATUS_PATH_MAX + 8];
    int n = snprintf(target_path, sizeof(target_path), "%s/status.txt", dir);
    assert(n > 0 && (size_t)n < sizeof(target_path));
    assert(format_status_tmp_path(target_path, tmp_path, sizeof(tmp_path)));

    char *argv_live[] = { "carnot-memd", "--status-path", target_path };
    parse_cli_args(3, argv_live, &dry_run);
    assert(strcmp(g_status_path, target_path) == 0);

    mode_t old_umask = umask(0077);
    const char *payload = "release=CarnotOS-Kestrel\ndaemon_version=0.8\nidle_poll_ms=15000\n";
    bool ok = write_status_atomic(g_status_path, payload, strlen(payload));
    umask(old_umask);
    assert(ok);

    struct stat st;
    assert(stat(tmp_path, &st) != 0);
    assert(stat(target_path, &st) == 0);
    assert((st.st_mode & 0777) == 0644);
    assert((size_t)st.st_size == strlen(payload));

    char read_buf[128] = {0};
    int fd = open(target_path, O_RDONLY);
    assert(fd >= 0);
    ssize_t r = read(fd, read_buf, sizeof(read_buf) - 1);
    close(fd);
    assert(r == (ssize_t)strlen(payload));
    assert(strcmp(read_buf, payload) == 0);

    assert(unlink(target_path) == 0);
    assert(rmdir(dir) == 0);
    assert(set_status_path(DEFAULT_STATUS_PATH));
}

int main(void) {
    assert(run_builtin_self_tests() == 0);
    test_smaps_rollup_parser();
    test_cpu_mask_split();
    test_idle_poll_and_dirty_gates();
    test_process_classifiers();
    test_sched_ext_parser();
    test_status_path_and_permissions();
    printf("[test_memd] ALL PASS (smaps_rollup, cpu_capacity_split, idle_poll, dirty_gate, zram_compact_4m, zram_recomp, tier0b, 10_carnot_apps, sched_ext, status_path_0644)\n");
    return 0;
}
