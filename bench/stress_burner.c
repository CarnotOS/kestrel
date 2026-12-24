/*
 * stress_burner: Deterministic ARM64/ARM32 background CPU, I/O, and dirty
 * anonymous memory storm helper for CarnotOS Kestrel Stage 3 torture tests.
 *
 * Deployed on-device as `dex2oat_stress` (14 chars <= TASK_COMM_LEN-1) so:
 *   1. carnot-memd's compute scheduler recognizes it as a realistic background
 *      dex2oat / Play Store update compute hog (`is_bg_compute_hog`).
 *   2. Exact cleanup via `pkill -x dex2oat_stress` never matches unrelated tasks.
 *
 * Unlike mem_balloon (mlock + oom_score_adj=-1000), stress_burner allocates
 * normal swappable/compressible mixed-entropy dirty pages at oom_score_adj=200
 * so it realistically stresses ZRAM, MGLRU, and compute isolation without
 * wedging the kernel.
 */

#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

static volatile sig_atomic_t g_running = 1;

static void on_signal(int sig) {
    (void)sig;
    g_running = 0;
}

typedef struct {
    int tid_idx;
    size_t io_mb;
    const char *io_dir;
    uint8_t *mem_base;
    size_t mem_bytes;
    int total_threads;
} WorkerArgs;

static uint64_t xorshift64(uint64_t *s) {
    uint64_t x = *s;
    x ^= x >> 12;
    x ^= x << 25;
    x ^= x >> 27;
    *s = x;
    return x * 0x2545F4914F6CDD1DULL;
}

static void fill_realistic_heap(uint8_t *buf, size_t bytes, uint64_t seed) {
    /*
     * Realistic Android app/WebView/Skia heap mix (~65% structured zero/repeated
     * metadata, ~35% high-entropy payload) so LZ4/ZSTD ZRAM compression behaves
     * like real apps rather than pure /dev/urandom.
     */
    uint64_t state = seed ? seed : 0x9e3779b97f4a7c15ULL;
    size_t page_sz = 4096;
    for (size_t off = 0; off + page_sz <= bytes && g_running; off += page_sz) {
        uint64_t *p = (uint64_t *)(buf + off);
        for (size_t w = 0; w < 180; w++) {
            p[w] = xorshift64(&state);
        }
        /* Remaining ~2.6 KB per page: structured repetitive header/zeros */
        memset(buf + off + 180 * sizeof(uint64_t), (int)(off & 0x0F),
               page_sz - 180 * sizeof(uint64_t));
    }
}

static void *worker_main(void *arg) {
    WorkerArgs *wa = (WorkerArgs *)arg;
    char path[256];
    snprintf(path, sizeof(path), "%s/carnot_stress_io_%d.bin",
             wa->io_dir, wa->tid_idx);

    const size_t blk_sz = 256 * 1024; /* 256 KiB sequential I/O block */
    uint8_t *io_buf = (uint8_t *)malloc(blk_sz);
    uint64_t state = 0x517cc1b727220a95ULL ^ (uint64_t)(wa->tid_idx + 1) * 0x9e3779b97f4a7c15ULL;
    if (io_buf) {
        for (size_t i = 0; i < blk_sz; i += 8) {
            uint64_t v = xorshift64(&state);
            memcpy(io_buf + i, &v, 8);
        }
    }

    size_t slice_start = 0;
    size_t slice_len = 0;
    if (wa->mem_base && wa->mem_bytes > 0 && wa->total_threads > 0) {
        size_t per = (wa->mem_bytes / (size_t)wa->total_threads) & ~4095UL;
        slice_start = per * (size_t)wa->tid_idx;
        slice_len = per;
    }

    volatile uint64_t acc = 0;
    while (g_running) {
        /* 1. Intensive integer ALU burst (simulates dex2oat compiler pass) */
        uint64_t v = state;
        for (int i = 0; i < 400000 && g_running; i++) {
            v = (v * 6364136223846793005ULL + 1442695040888963407ULL) ^ (v >> 17);
        }
        acc ^= v;
        state = v;

        /* 2. Periodic dirty touch on our memory slice so pages stay active */
        if (wa->mem_base && slice_len >= 4096) {
            for (size_t off = 0; off < slice_len && g_running; off += 65536) {
                wa->mem_base[slice_start + off] ^= (uint8_t)(v & 0xFF);
            }
        }

        /* 3. Sequential write + read I/O churn (simulates APK unpack / dex output) */
        if (io_buf && wa->io_mb > 0) {
            int fd = open(path, O_CREAT | O_RDWR | O_TRUNC | O_CLOEXEC, 0600);
            if (fd >= 0) {
                size_t blocks = (wa->io_mb * 1024UL * 1024UL) / blk_sz;
                for (size_t b = 0; b < blocks && g_running; b++) {
                    if (write(fd, io_buf, blk_sz) <= 0) break;
                }
                (void)fdatasync(fd);
                (void)lseek(fd, 0, SEEK_SET);
                for (size_t b = 0; b < blocks && g_running; b++) {
                    if (read(fd, io_buf, blk_sz) <= 0) break;
                }
                close(fd);
                unlink(path);
            }
        }
    }

    unlink(path);
    free(io_buf);
    (void)acc;
    return NULL;
}

int main(int argc, char **argv) {
    int threads = 4;
    size_t mem_mb = 384;
    size_t io_mb = 16;
    int duration_sec = 60;
    int oom_adj = 200;
    const char *io_dir = "/data/local/tmp";

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--threads") == 0 && i + 1 < argc) {
            threads = atoi(argv[++i]);
        } else if (strcmp(argv[i], "--mem-mb") == 0 && i + 1 < argc) {
            mem_mb = (size_t)strtoull(argv[++i], NULL, 10);
        } else if (strcmp(argv[i], "--io-mb") == 0 && i + 1 < argc) {
            io_mb = (size_t)strtoull(argv[++i], NULL, 10);
        } else if (strcmp(argv[i], "--duration-sec") == 0 && i + 1 < argc) {
            duration_sec = atoi(argv[++i]);
        } else if (strcmp(argv[i], "--oom-adj") == 0 && i + 1 < argc) {
            oom_adj = atoi(argv[++i]);
        } else if (strcmp(argv[i], "--io-dir") == 0 && i + 1 < argc) {
            io_dir = argv[++i];
        } else if (strcmp(argv[i], "-h") == 0 || strcmp(argv[i], "--help") == 0) {
            fprintf(stderr,
                    "Usage: %s [--threads N] [--mem-mb MB] [--io-mb MB] "
                    "[--io-dir DIR] [--duration-sec S] [--oom-adj ADJ]\n",
                    argv[0]);
            return 0;
        }
    }

    if (threads < 1) threads = 1;
    if (threads > 16) threads = 16;
    if (duration_sec < 1) duration_sec = 1;
    if (duration_sec > 600) duration_sec = 600;

    signal(SIGTERM, on_signal);
    signal(SIGINT, on_signal);
    signal(SIGALRM, on_signal);
    alarm((unsigned int)duration_sec);

    int oom_fd = open("/proc/self/oom_score_adj", O_WRONLY | O_CLOEXEC);
    if (oom_fd >= 0) {
        char buf[32];
        int n = snprintf(buf, sizeof(buf), "%d\n", oom_adj);
        if (n > 0) (void)write(oom_fd, buf, (size_t)n);
        close(oom_fd);
    }

    uint8_t *mem_base = NULL;
    size_t mem_bytes = mem_mb * 1024UL * 1024UL;
    if (mem_bytes > 0) {
        mem_base = (uint8_t *)mmap(NULL, mem_bytes, PROT_READ | PROT_WRITE,
                                   MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (mem_base == MAP_FAILED) {
            fprintf(stderr, "[stress_burner] mmap(%zu MB) failed: %s\n",
                    mem_mb, strerror(errno));
            mem_base = NULL;
            mem_bytes = 0;
        } else {
            fill_realistic_heap(mem_base, mem_bytes, (uint64_t)getpid());
        }
    }

    fprintf(stderr,
            "[stress_burner] pid=%d threads=%d mem=%zuMB io=%zuMB/pass dur=%ds oom=%d\n",
            getpid(), threads, mem_bytes / (1024UL * 1024UL), io_mb, duration_sec, oom_adj);

    pthread_t tids[16];
    WorkerArgs args[16];
    int spawned = 0;
    for (int i = 0; i < threads; i++) {
        args[i].tid_idx = i;
        args[i].io_mb = io_mb;
        args[i].io_dir = io_dir;
        args[i].mem_base = mem_base;
        args[i].mem_bytes = mem_bytes;
        args[i].total_threads = threads;
        if (pthread_create(&tids[i], NULL, worker_main, &args[i]) == 0) {
            spawned++;
        }
    }

    for (int i = 0; i < spawned; i++) {
        pthread_join(tids[i], NULL);
    }

    if (mem_base && mem_bytes > 0) {
        munmap(mem_base, mem_bytes);
    }
    return 0;
}
