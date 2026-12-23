/*
 * Host unit test suite for carnot-memd v0.7 pure parser & policy logic.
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

    /* Ensure Pss_Dirty / Pss_Anon alone without Pss: returns false */
    const char *no_pss =
        "Rss: 1200 kB\n"
        "Pss_Dirty: 800 kB\n"
        "Pss_Anon: 600 kB\n"
        "SwapPss: 400 kB\n";
    assert(!parse_smaps_rollup(no_pss, &pss, &swp, &anon));
    assert(!parse_smaps_rollup("", &pss, &swp, &anon));
    assert(!parse_smaps_rollup(NULL, &pss, &swp, &anon));

    /* Optional NULL output pointers must be safe */
    assert(parse_smaps_rollup("Pss: 512 kB\nSwapPss: 1024 kB\n", &pss, NULL, NULL));
    assert(pss == 512);
}

static void test_cpu_mask_split(void) {
    uint32_t fg = 0, bg = 0;

    /* 1-core: isolation unavailable */
    int c1[] = {0};
    assert(!cpu_mask_split(c1, 1, &fg, &bg));
    assert(fg == 0x1U && bg == 0x1U);

    /* 2-core: CPU 0 interactive, CPU 1 background */
    int c2[] = {0, 1};
    assert(cpu_mask_split(c2, 2, &fg, &bg));
    assert(fg == 0x1U);
    assert(bg == 0x2U);
    assert((fg & bg) == 0);

    /* 4-core: top half (2,3) interactive, bottom half (0,1) background */
    int c4[] = {0, 1, 2, 3};
    assert(cpu_mask_split(c4, 4, &fg, &bg));
    assert(fg == ((1U << 2) | (1U << 3)));
    assert(bg == ((1U << 0) | (1U << 1)));
    assert((fg & bg) == 0);

    /* 6-core: top half (3,4,5) interactive, bottom half (0,1,2) background */
    int c6[] = {0, 1, 2, 3, 4, 5};
    assert(cpu_mask_split(c6, 6, &fg, &bg));
    assert(fg == 0x38U);
    assert(bg == 0x07U);

    /* 8-core: top half (4..7) interactive, bottom half (0..3) background */
    int c8[] = {0, 1, 2, 3, 4, 5, 6, 7};
    assert(cpu_mask_split(c8, 8, &fg, &bg));
    assert(fg == 0xF0U);
    assert(bg == 0x0FU);

    /* Non-contiguous online CPUs (e.g. CPU 1,3 offline) */
    int chot[] = {0, 2, 4, 6};
    assert(cpu_mask_split(chot, 4, &fg, &bg));
    assert(fg == ((1U << 4) | (1U << 6)));
    assert(bg == ((1U << 0) | (1U << 2)));

    /* Empty / NULL */
    assert(!cpu_mask_split(NULL, 0, &fg, &bg));
    assert(fg == 0 && bg == 0);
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

    /* Stage 3 CarnotOS interactive core protection */
    assert(is_carnot_interactive_core("org.carnot.launcher"));
    assert(is_carnot_interactive_core("org.carnot.ime"));
    assert(is_carnot_interactive_core("org.carnot.sysui"));
    assert(is_carnot_interactive_core("org.carnot.sysui:panel"));
    assert(!is_carnot_interactive_core("org.carnot.sysui_other"));
    assert(!is_carnot_interactive_core("com.android.systemui"));

    /* Stage 3 CarnotOS daily-driver core apps */
    assert(is_carnot_core_app("org.carnot.files"));
    assert(is_carnot_core_app("org.carnot.clock"));
    assert(is_carnot_core_app("org.carnot.calc"));
    assert(is_carnot_core_app("org.carnot.nativeshell"));
    assert(!is_carnot_core_app("org.carnot.launcher"));

    /* Foreground UI compute boost eligibility (including privileged UID 1000 & app UID 10xxx) */
    assert(is_foreground_app("org.carnot.files", 10150U, 0));
    assert(is_foreground_app("org.carnot.clock", 10151U, 0));
    assert(is_foreground_app("org.carnot.calc", 10152U, 0));
    assert(is_foreground_app("org.carnot.sysui", 1000U, 0));
    assert(is_foreground_app("org.carnot.launcher", 10153U, 0));
    assert(is_foreground_app("org.carnot.nativeshell", 10154U, 0));
    assert(is_foreground_app("com.android.vending", 10120U, 0));
    assert(is_foreground_app("com.android.settings", 1000U, 0));
    assert(!is_foreground_app("org.carnot.files", 10150U, 700));
    assert(!is_foreground_app("system_server", 1000U, 0));
    assert(!is_foreground_app("/system/bin/surfaceflinger", 1000U, 0));
    assert(!is_foreground_app("/apex/com.android.art/bin/dex2oat64", 10120U, 0));
    assert(!is_foreground_app("/system/bin/installd", 0U, 0));

    /* Background compute hogs */
    assert(is_bg_compute_hog("/apex/com.android.art/bin/dex2oat64", 0));
    assert(is_bg_compute_hog("/system/bin/installd", 0));
    assert(is_bg_compute_hog("bg-dexopt", 0));
    assert(is_bg_compute_hog("media.extractor", 0));
    assert(is_bg_compute_hog("/system/bin/mediaextractor", 0));
    assert(is_bg_compute_hog("com.android.vending", 200));
    assert(is_bg_compute_hog("com.android.vending:background", 500));
    assert(!is_bg_compute_hog("com.android.vending", 0));
    assert(!is_bg_compute_hog("org.carnot.sysui", 200));
    assert(!is_bg_compute_hog("org.carnot.files", 700));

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
    assert(is_gms_push_protected("com.google.android.gms", 100, 28000));   /* microG GmsCore (28 MB) */
    assert(is_gms_push_protected("com.google.android.gms", 200, 35000));   /* microG GmsCore (35 MB) */
    assert(is_gms_push_protected("org.microg.gms.droidguard", 200, 12000));
    assert(!is_gms_push_protected("com.google.android.gms", 200, 95000));  /* bloated stock GMS */
    assert(!is_gms_push_protected("com.google.android.gms", 700, 28000));  /* cached idle worker */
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

    /* 1. Default status path must preserve Magisk/overlay/bench backward compatibility */
    assert(strcmp(g_status_path, "/data/local/tmp/carnot_memd_status.txt") == 0);

    /* 2. CLI parsing: --status-path <path> + standard runtime flags */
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

    /* 3. CLI parsing: --status-path=<path> */
    char *argv_eq[] = {
        "carnot-memd", "--status-path=/data/local/tmp/custom_status.txt"
    };
    parse_cli_args(2, argv_eq, &dry_run);
    assert(!dry_run);
    assert(strcmp(g_status_path, "/data/local/tmp/custom_status.txt") == 0);

    /* 4. Reject empty and oversized status paths safely */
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

    /* 5. Atomic write (<status_path>.tmp -> chmod 0644 -> rename) under strict umask 0077 */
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
    const char *payload = "release=CarnotOS-Kestrel\ndaemon_version=0.7\n";
    bool ok = write_status_atomic(g_status_path, payload, strlen(payload));
    umask(old_umask);
    assert(ok);

    /* Temp file must be atomically renamed away */
    struct stat st;
    assert(stat(tmp_path, &st) != 0);

    /* Final status file must exist with exact 0644 permissions despite 0077 umask */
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

    /* Cleanup and restore default path */
    assert(unlink(target_path) == 0);
    assert(rmdir(dir) == 0);
    assert(set_status_path(DEFAULT_STATUS_PATH));
}

int main(void) {
    assert(run_builtin_self_tests() == 0);
    test_smaps_rollup_parser();
    test_cpu_mask_split();
    test_process_classifiers();
    test_sched_ext_parser();
    test_status_path_and_permissions();
    printf("[test_memd] ALL PASS (smaps_rollup, cpu_mask_split, classifiers, sched_ext, status_path_0644)\n");
    return 0;
}
