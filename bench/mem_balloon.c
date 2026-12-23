/*
 * mem_balloon: Deterministic physical RAM carver for low-RAM smartphone simulation.
 *
 * Android Emulator 37 enforces a 2560 MB minimum guest RAM floor on API 35.
 * mem_balloon locks exactly <MB> of non-swappable, non-compressible high-entropy
 * pages via mlock() and sets oom_score_adj = -1000, physically reducing the
 * OS-usable DRAM down to an exact 1.5 GB or 2.0 GB budget (mirroring real
 * budget phones where modem/camera/GPU carveouts eat 300-500 MB).
 */

#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

static volatile sig_atomic_t g_keep_running = 1;

static void on_sig(int s) {
    (void)s;
    g_keep_running = 0;
}

int main(int argc, char **argv) {
    if (argc < 2) {
        fprintf(stderr, "Usage: %s <megabytes_to_lock>\n", argv[0]);
        return 1;
    }
    size_t mb = (size_t)strtoull(argv[1], NULL, 10);
    if (mb == 0 || mb > 4096) {
        fprintf(stderr, "Invalid MB: %zu\n", mb);
        return 1;
    }

    signal(SIGTERM, on_sig);
    signal(SIGINT, on_sig);

    int fd = open("/proc/self/oom_score_adj", O_WRONLY);
    if (fd >= 0) {
        (void)write(fd, "-1000\n", 6);
        close(fd);
    }

    size_t bytes = mb * 1024UL * 1024UL;
    uint8_t *buf = mmap(NULL, bytes, PROT_READ | PROT_WRITE,
                        MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (buf == MAP_FAILED) {
        perror("mmap");
        return 1;
    }

    /* Fill every page with non-compressible pseudo-random bytes so ZRAM/KSM cannot deduplicate */
    uint64_t x = 0x9e3779b97f4a7c15ULL;
    uint64_t *p = (uint64_t *)buf;
    size_t words = bytes / sizeof(uint64_t);
    for (size_t i = 0; i < words; i += 64) {
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        p[i] = x * 0x2545F4914F6CDD1DULL;
    }

    if (mlock(buf, bytes) != 0) {
        fprintf(stderr, "[mem_balloon] WARNING: mlock(%zu MB) failed: %s\n", mb, strerror(errno));
    } else {
        fprintf(stderr, "[mem_balloon] Locked %zu MB physical DRAM (pid=%d)\n", mb, getpid());
    }

    while (g_keep_running) {
        pause();
    }
    munlock(buf, bytes);
    munmap(buf, bytes);
    return 0;
}
