/*
 * CarnotOS Kestrel Pure Native C11 Micro-Shell Prototype (org.carnot.nativeshell)
 *
 * Probes the absolute physical DRAM floor of an Android UI Activity:
 *   - ZERO Java Views, ZERO classes.dex (android:hasCode="false")
 *   - ZERO ART app heap allocations, ZERO GPU/EGL/Vulkan context
 *   - ZERO extra threads (runs directly on main ALooper via ANativeActivity callbacks)
 *   - Direct ANativeWindow_lock() RGB_565 software framebuffer rendering
 *   - Direct POSIX /proc/self/smaps_rollup + /proc/meminfo + carnot-memd telemetry
 */

#define _POSIX_C_SOURCE 200809L

#include <android/input.h>
#include <android/log.h>
#include <android/looper.h>
#include <android/native_activity.h>
#include <android/native_window.h>

#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define LOG_TAG "CarnotNativeShell"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

typedef struct {
    ANativeActivity *activity;
    ANativeWindow *window;
    AInputQueue *input_queue;
    uint32_t tap_count;
} NativeShellState;

/* Compact 5x7 column-major ASCII bitmap font (ASCII 32..95, 64 glyphs = 320 bytes).
 * Each byte encodes 7 vertical pixels (bit 0 = top row, bit 6 = bottom row). */
static const uint8_t FONT5X7[64][5] = {
    {0x00,0x00,0x00,0x00,0x00}, /* ' ' 32 */
    {0x00,0x00,0x5F,0x00,0x00}, /* '!' 33 */
    {0x00,0x07,0x00,0x07,0x00}, /* '"' 34 */
    {0x14,0x7F,0x14,0x7F,0x14}, /* '#' 35 */
    {0x24,0x2A,0x7F,0x2A,0x12}, /* '$' 36 */
    {0x23,0x13,0x08,0x64,0x62}, /* '%' 37 */
    {0x36,0x49,0x55,0x22,0x50}, /* '&' 38 */
    {0x00,0x05,0x03,0x00,0x00}, /* ''' 39 */
    {0x00,0x1C,0x22,0x41,0x00}, /* '(' 40 */
    {0x00,0x41,0x22,0x1C,0x00}, /* ')' 41 */
    {0x14,0x08,0x3E,0x08,0x14}, /* '*' 42 */
    {0x08,0x08,0x3E,0x08,0x08}, /* '+' 43 */
    {0x00,0x50,0x30,0x00,0x00}, /* ',' 44 */
    {0x08,0x08,0x08,0x08,0x08}, /* '-' 45 */
    {0x00,0x60,0x60,0x00,0x00}, /* '.' 46 */
    {0x20,0x10,0x08,0x04,0x02}, /* '/' 47 */
    {0x3E,0x51,0x49,0x45,0x3E}, /* '0' 48 */
    {0x00,0x42,0x7F,0x40,0x00}, /* '1' 49 */
    {0x42,0x61,0x51,0x49,0x46}, /* '2' 50 */
    {0x21,0x41,0x45,0x4B,0x31}, /* '3' 51 */
    {0x18,0x14,0x12,0x7F,0x10}, /* '4' 52 */
    {0x27,0x45,0x45,0x45,0x39}, /* '5' 53 */
    {0x3C,0x4A,0x49,0x49,0x30}, /* '6' 54 */
    {0x01,0x71,0x09,0x05,0x03}, /* '7' 55 */
    {0x36,0x49,0x49,0x49,0x36}, /* '8' 56 */
    {0x06,0x49,0x49,0x29,0x1E}, /* '9' 57 */
    {0x00,0x36,0x36,0x00,0x00}, /* ':' 58 */
    {0x00,0x56,0x36,0x00,0x00}, /* ';' 59 */
    {0x08,0x14,0x22,0x41,0x00}, /* '<' 60 */
    {0x14,0x14,0x14,0x14,0x14}, /* '=' 61 */
    {0x00,0x41,0x22,0x14,0x08}, /* '>' 62 */
    {0x02,0x01,0x51,0x09,0x06}, /* '?' 63 */
    {0x32,0x49,0x79,0x41,0x3E}, /* '@' 64 */
    {0x7E,0x11,0x11,0x11,0x7E}, /* 'A' 65 */
    {0x7F,0x49,0x49,0x49,0x36}, /* 'B' 66 */
    {0x3E,0x41,0x41,0x41,0x22}, /* 'C' 67 */
    {0x7F,0x41,0x41,0x22,0x1C}, /* 'D' 68 */
    {0x7F,0x49,0x49,0x49,0x41}, /* 'E' 69 */
    {0x7F,0x09,0x09,0x09,0x01}, /* 'F' 70 */
    {0x3E,0x41,0x49,0x49,0x7A}, /* 'G' 71 */
    {0x7F,0x08,0x08,0x08,0x7F}, /* 'H' 72 */
    {0x00,0x41,0x7F,0x41,0x00}, /* 'I' 73 */
    {0x20,0x40,0x41,0x3F,0x01}, /* 'J' 74 */
    {0x7F,0x08,0x14,0x22,0x41}, /* 'K' 75 */
    {0x7F,0x40,0x40,0x40,0x40}, /* 'L' 76 */
    {0x7F,0x02,0x0C,0x02,0x7F}, /* 'M' 77 */
    {0x7F,0x04,0x08,0x10,0x7F}, /* 'N' 78 */
    {0x3E,0x41,0x41,0x41,0x3E}, /* 'O' 79 */
    {0x7F,0x09,0x09,0x09,0x06}, /* 'P' 80 */
    {0x3E,0x41,0x51,0x21,0x5E}, /* 'Q' 81 */
    {0x7F,0x09,0x19,0x29,0x46}, /* 'R' 82 */
    {0x46,0x49,0x49,0x49,0x31}, /* 'S' 83 */
    {0x01,0x01,0x7F,0x01,0x01}, /* 'T' 84 */
    {0x3F,0x40,0x40,0x40,0x3F}, /* 'U' 85 */
    {0x1F,0x20,0x40,0x20,0x1F}, /* 'V' 86 */
    {0x3F,0x40,0x38,0x40,0x3F}, /* 'W' 87 */
    {0x63,0x14,0x08,0x14,0x63}, /* 'X' 88 */
    {0x07,0x08,0x70,0x08,0x07}, /* 'Y' 89 */
    {0x61,0x51,0x49,0x45,0x43}, /* 'Z' 90 */
    {0x00,0x7F,0x41,0x41,0x00}, /* '[' 91 */
    {0x02,0x04,0x08,0x10,0x20}, /* '\' 92 */
    {0x00,0x41,0x41,0x7F,0x00}, /* ']' 93 */
    {0x04,0x02,0x01,0x02,0x04}, /* '^' 94 */
    {0x40,0x40,0x40,0x40,0x40}, /* '_' 95 */
};

static inline uint16_t pack_rgb565(uint8_t r, uint8_t g, uint8_t b) {
    return (uint16_t)(((uint16_t)(r & 0xF8u) << 8)
                    | ((uint16_t)(g & 0xFCu) << 3)
                    | ((uint16_t)(b >> 3)));
}

static inline uint32_t pack_rgba8888(uint8_t r, uint8_t g, uint8_t b) {
    return 0xFF000000u | ((uint32_t)b << 16) | ((uint32_t)g << 8) | (uint32_t)r;
}

static void fill_rect(const ANativeWindow_Buffer *buf,
                      int32_t x, int32_t y, int32_t w, int32_t h,
                      uint8_t r, uint8_t g, uint8_t b) {
    if (w <= 0 || h <= 0) return;
    int32_t x0 = x < 0 ? 0 : x;
    int32_t y0 = y < 0 ? 0 : y;
    int32_t x1 = (x + w) > buf->width ? buf->width : (x + w);
    int32_t y1 = (y + h) > buf->height ? buf->height : (y + h);
    if (x0 >= x1 || y0 >= y1) return;

    if (buf->format == WINDOW_FORMAT_RGB_565) {
        uint16_t c = pack_rgb565(r, g, b);
        uint16_t *base = (uint16_t *)buf->bits;
        for (int32_t row = y0; row < y1; row++) {
            uint16_t *p = base + (size_t)row * (size_t)buf->stride + (size_t)x0;
            for (int32_t col = x0; col < x1; col++) {
                *p++ = c;
            }
        }
    } else if (buf->format == WINDOW_FORMAT_RGBA_8888 || buf->format == WINDOW_FORMAT_RGBX_8888) {
        uint32_t c = pack_rgba8888(r, g, b);
        uint32_t *base = (uint32_t *)buf->bits;
        for (int32_t row = y0; row < y1; row++) {
            uint32_t *p = base + (size_t)row * (size_t)buf->stride + (size_t)x0;
            for (int32_t col = x0; col < x1; col++) {
                *p++ = c;
            }
        }
    }
}

static void stroke_rect(const ANativeWindow_Buffer *buf,
                        int32_t x, int32_t y, int32_t w, int32_t h, int32_t t,
                        uint8_t r, uint8_t g, uint8_t b) {
    fill_rect(buf, x, y, w, t, r, g, b);
    fill_rect(buf, x, y + h - t, w, t, r, g, b);
    fill_rect(buf, x, y, t, h, r, g, b);
    fill_rect(buf, x + w - t, y, t, h, r, g, b);
}

static void draw_glyph(const ANativeWindow_Buffer *buf,
                       int32_t x, int32_t y, int32_t scale,
                       uint8_t r, uint8_t g, uint8_t b, char ch) {
    if (ch >= 'a' && ch <= 'z') ch = (char)(ch - 'a' + 'A');
    if (ch == '|') {
        fill_rect(buf, x + 2 * scale, y, scale, 7 * scale, r, g, b);
        return;
    }
    if (ch < 32 || ch > 95) ch = ' ';
    const uint8_t *cols = FONT5X7[ch - 32];
    for (int32_t c = 0; c < 5; c++) {
        uint8_t bits = cols[c];
        for (int32_t row = 0; row < 7; row++) {
            if (bits & (1u << row)) {
                fill_rect(buf, x + c * scale, y + row * scale, scale, scale, r, g, b);
            }
        }
    }
}

static void draw_text(const ANativeWindow_Buffer *buf,
                      int32_t x, int32_t y, int32_t max_x, int32_t scale,
                      uint8_t r, uint8_t g, uint8_t b, const char *s) {
    int32_t adv = 6 * scale;
    int32_t limit = max_x < buf->width ? max_x : buf->width;
    while (*s) {
        if (x + 5 * scale > limit) break;
        draw_glyph(buf, x, y, scale, r, g, b, *s++);
        x += adv;
    }
}

static ssize_t read_file_small(const char *path, char *out, size_t cap) {
    int fd = open(path, O_RDONLY);
    if (fd < 0) return -1;
    ssize_t total = 0;
    while ((size_t)total + 1 < cap) {
        ssize_t n = read(fd, out + total, cap - 1 - (size_t)total);
        if (n <= 0) break;
        total += n;
    }
    close(fd);
    out[total] = '\0';
    return total;
}

static long parse_colon_kb(const char *buf, const char *key) {
    const char *p = strstr(buf, key);
    if (!p) return -1;
    p += strlen(key);
    while (*p == ' ' || *p == '\t') p++;
    if (*p < '0' || *p > '9') return -1;
    return strtol(p, NULL, 10);
}

static int parse_kv_str(const char *buf, const char *key, char *dst, size_t cap) {
    const char *p = strstr(buf, key);
    if (!p) return 0;
    p += strlen(key);
    size_t i = 0;
    while (*p && *p != '\n' && *p != '\r' && i + 1 < cap) {
        dst[i++] = *p++;
    }
    dst[i] = '\0';
    return i > 0;
}

static void fmt_kb_mb(long kb, char *dst, size_t cap) {
    if (kb < 0) {
        snprintf(dst, cap, "--");
    } else if (kb >= 1024) {
        snprintf(dst, cap, "%ldM", kb / 1024);
    } else {
        snprintf(dst, cap, "%ldK", kb);
    }
}

static void render_frame(NativeShellState *st) {
    if (!st || !st->window) return;

    ANativeWindow_Buffer buf;
    if (ANativeWindow_lock(st->window, &buf, NULL) != 0) {
        return;
    }
    if (!buf.bits || buf.width <= 0 || buf.height <= 0 || buf.stride <= 0) {
        ANativeWindow_unlockAndPost(st->window);
        return;
    }

    /* 1. Pure OLED black background */
    fill_rect(&buf, 0, 0, buf.width, buf.height, 0, 0, 0);

    /* Responsive geometry: guarantee >= 40 monospace chars fit inside cards on any width */
    int32_t pad = buf.width / 20;
    if (pad < 16) pad = 16;
    int32_t card_w = buf.width - 2 * pad;
    int32_t inset = buf.width / 45;
    if (inset < 12) inset = 12;
    int32_t inner_w = card_w - 2 * inset;
    int32_t text_max_x = pad + card_w - inset;
    int32_t header_max_x = buf.width - pad;

    int32_t sub_scale = inner_w / (40 * 6);
    int32_t h_cap = buf.height / 500;
    if (h_cap < 1) h_cap = 1;
    if (sub_scale > h_cap) sub_scale = h_cap;
    if (sub_scale < 1) sub_scale = 1;

    int32_t big_scale = inner_w / (22 * 6);
    if (big_scale > sub_scale * 2) big_scale = sub_scale * 2;
    if (big_scale < sub_scale) big_scale = sub_scale;

    int32_t clock_scale = sub_scale * 5;
    if (clock_scale * 5 * 6 > card_w) {
        clock_scale = card_w / (5 * 6);
        if (clock_scale < 1) clock_scale = 1;
    }

    int32_t sub_h = 7 * sub_scale;
    int32_t big_h = 7 * big_scale;
    int32_t gap_sm = sub_h;
    int32_t gap_md = sub_h + sub_h / 2;
    int32_t border = sub_scale >= 2 ? 2 : 1;
    int32_t y = buf.height / 14;

    /* 2. Top Carnot Emerald accent hairline */
    fill_rect(&buf, pad, y, 54 * sub_scale, 3 * sub_scale, 120, 224, 172);
    y += 3 * sub_scale + gap_md;

    /* 3. Hero Clock + Date */
    time_t now = time(NULL);
    struct tm lt;
    localtime_r(&now, &lt);
    char clock_buf[16];
    char date_buf[48];
    strftime(clock_buf, sizeof(clock_buf), "%H:%M", &lt);
    strftime(date_buf, sizeof(date_buf), "%a %d %b  |  CARNOTOS KESTREL", &lt);

    draw_text(&buf, pad, y, header_max_x, clock_scale, 255, 255, 255, clock_buf);
    y += 7 * clock_scale + gap_md;

    draw_text(&buf, pad, y, header_max_x, sub_scale, 160, 170, 178, date_buf);
    y += sub_h + gap_sm / 2 + 4;
    draw_text(&buf, pad, y, header_max_x, sub_scale, 120, 224, 172,
              "PURE C11 ANATIVEACTIVITY // ZERO JAVA");
    y += sub_h + gap_md + inset / 2;

    /* 4. Read live self physical DRAM (/proc/self/smaps_rollup)
     * Note: Linux smaps_rollup Pss ALREADY excludes SwapPss (resident DRAM only). */
    char io_buf[2048];
    long self_pss = -1, self_swap = -1, self_rss = -1;
    if (read_file_small("/proc/self/smaps_rollup", io_buf, sizeof(io_buf)) > 0) {
        self_pss = parse_colon_kb(io_buf, "Pss:");
        self_swap = parse_colon_kb(io_buf, "SwapPss:");
        self_rss = parse_colon_kb(io_buf, "Rss:");
    }
    long self_dram_kb = self_pss;

    /* Card 1: Theoretical UI DRAM Floor (sized dynamically to fit all 4 lines + padding) */
    int32_t c1_h = inset + sub_h + gap_sm + big_h + gap_md + sub_h + gap_sm + sub_h + inset;
    fill_rect(&buf, pad, y, card_w, c1_h, 14, 22, 19);
    stroke_rect(&buf, pad, y, card_w, c1_h, border, 38, 76, 60);

    int32_t cx = pad + inset;
    int32_t cy = y + inset;
    draw_text(&buf, cx, cy, text_max_x, sub_scale, 120, 224, 172,
              "NATIVE UI DRAM FLOOR (SMAPS_ROLLUP)");
    cy += sub_h + gap_sm;

    char line[96];
    if (self_dram_kb >= 0) {
        long mb_whole = self_dram_kb / 1024;
        long mb_tenths = ((self_dram_kb % 1024) * 10 + 512) / 1024;
        if (mb_tenths == 10) {
            mb_whole++;
            mb_tenths = 0;
        }
        snprintf(line, sizeof(line), "%ld.%ld MB PHYS DRAM", mb_whole, mb_tenths);
    } else {
        snprintf(line, sizeof(line), "DRAM READING N/A");
    }
    draw_text(&buf, cx, cy, text_max_x, big_scale, 255, 255, 255, line);
    cy += big_h + gap_md;

    snprintf(line, sizeof(line), "PSS %ldK | SWAP %ldK | RSS %ldK",
             self_pss >= 0 ? self_pss : 0,
             self_swap >= 0 ? self_swap : 0,
             self_rss >= 0 ? self_rss : 0);
    draw_text(&buf, cx, cy, text_max_x, sub_scale, 185, 200, 194, line);
    cy += sub_h + gap_sm;

    const char *fmt_name = (buf.format == WINDOW_FORMAT_RGB_565) ? "RGB_565" : "RGBA_8888";
    snprintf(line, sizeof(line), "BUF %dx%d %s | 0 VIEWS | 0 DEX",
             buf.width, buf.height, fmt_name);
    draw_text(&buf, cx, cy, text_max_x, sub_scale, 130, 150, 145, line);

    y += c1_h + gap_md;

    /* 5. Read /proc/meminfo + carnot-memd v0.6 telemetry */
    long mem_tot = 0, mem_avail = 0, sw_tot = 0, sw_free = 0;
    if (read_file_small("/proc/meminfo", io_buf, sizeof(io_buf)) > 0) {
        long v;
        if ((v = parse_colon_kb(io_buf, "MemTotal:")) > 0) mem_tot = v;
        if ((v = parse_colon_kb(io_buf, "MemAvailable:")) > 0) mem_avail = v;
        if ((v = parse_colon_kb(io_buf, "SwapTotal:")) > 0) sw_tot = v;
        if ((v = parse_colon_kb(io_buf, "SwapFree:")) > 0) sw_free = v;
    }

    char psi[16] = "--", recl[16] = "--", fg_boost[16] = "--";
    char sysui_s[16] = "--", gms_s[16] = "--";
    if (read_file_small("/data/misc/carnot/status.txt", io_buf, sizeof(io_buf)) > 0
            || read_file_small("/data/local/tmp/carnot_memd_status.txt", io_buf, sizeof(io_buf)) > 0) {
        char tmp[24];
        parse_kv_str(io_buf, "psi_some_avg10=", psi, sizeof(psi));
        parse_kv_str(io_buf, "reclaimed_phys_mb=", recl, sizeof(recl));
        parse_kv_str(io_buf, "fg_boosted_threads=", fg_boost, sizeof(fg_boost));
        if (parse_kv_str(io_buf, "sysui_dram_kb=", tmp, sizeof(tmp))) {
            fmt_kb_mb(strtol(tmp, NULL, 10), sysui_s, sizeof(sysui_s));
        }
        if (parse_kv_str(io_buf, "gms_dram_kb=", tmp, sizeof(tmp))) {
            fmt_kb_mb(strtol(tmp, NULL, 10), gms_s, sizeof(gms_s));
        }
    }

    /* Card 2: System & carnot-memd Telemetry (sized dynamically to fit all 4 lines + padding) */
    int32_t c2_h = inset + sub_h + gap_md + sub_h + gap_sm + sub_h + gap_sm + sub_h + inset;
    fill_rect(&buf, pad, y, card_w, c2_h, 16, 20, 24);
    stroke_rect(&buf, pad, y, card_w, c2_h, border, 36, 44, 52);

    cy = y + inset;
    draw_text(&buf, cx, cy, text_max_x, sub_scale, 160, 176, 190,
              "SYSTEM + CARNOT-MEMD TELEMETRY");
    cy += sub_h + gap_md;

    long sw_used_mb = (sw_tot >= sw_free) ? ((sw_tot - sw_free) / 1024) : 0;
    snprintf(line, sizeof(line), "RAM %ld/%ldM FREE | ZRAM %ldM",
             mem_avail / 1024, mem_tot / 1024, sw_used_mb);
    draw_text(&buf, cx, cy, text_max_x, sub_scale, 232, 238, 244, line);
    cy += sub_h + gap_sm;

    snprintf(line, sizeof(line), "PSI %s%% | RECL %sM | FG %s", psi, recl, fg_boost);
    draw_text(&buf, cx, cy, text_max_x, sub_scale, 120, 224, 172, line);
    cy += sub_h + gap_sm;

    snprintf(line, sizeof(line), "SYSUI %s | GMS %s", sysui_s, gms_s);
    draw_text(&buf, cx, cy, text_max_x, sub_scale, 185, 195, 205, line);

    y += c2_h + gap_md;

    /* 6. Interactive footer pill */
    int32_t pill_h = inset + sub_h + inset;
    if (y + pill_h < buf.height - inset) {
        fill_rect(&buf, pad, y, card_w, pill_h, 22, 26, 30);
        snprintf(line, sizeof(line), "TAP TO REFRESH (#%u) | PID %d",
                 st->tap_count, (int)getpid());
        draw_text(&buf, cx, y + inset, text_max_x, sub_scale, 190, 200, 210, line);
    }

    ANativeWindow_unlockAndPost(st->window);
}

static int on_input_event(int fd, int events, void *data) {
    (void)fd;
    (void)events;
    NativeShellState *st = (NativeShellState *)data;
    if (!st || !st->input_queue) return 0;

    AInputEvent *ev = NULL;
    while (AInputQueue_getEvent(st->input_queue, &ev) >= 0) {
        if (AInputQueue_preDispatchEvent(st->input_queue, ev)) {
            continue;
        }
        int handled = 0;
        int32_t type = AInputEvent_getType(ev);
        if (type == AINPUT_EVENT_TYPE_MOTION) {
            int32_t action = AMotionEvent_getAction(ev) & AMOTION_EVENT_ACTION_MASK;
            handled = 1;
            if (action == AMOTION_EVENT_ACTION_UP) {
                st->tap_count++;
                render_frame(st);
            }
        }
        AInputQueue_finishEvent(st->input_queue, ev, handled);
    }
    return 1;
}

static void on_resume(ANativeActivity *activity) {
    NativeShellState *st = (NativeShellState *)activity->instance;
    if (st && st->window) render_frame(st);
}

static void on_window_focus_changed(ANativeActivity *activity, int has_focus) {
    NativeShellState *st = (NativeShellState *)activity->instance;
    if (has_focus && st && st->window) render_frame(st);
}

static void on_native_window_created(ANativeActivity *activity, ANativeWindow *window) {
    NativeShellState *st = (NativeShellState *)activity->instance;
    if (!st) return;
    st->window = window;
    ANativeWindow_setBuffersGeometry(window, 0, 0, WINDOW_FORMAT_RGB_565);
    render_frame(st);
    LOGI("native window created: %dx%d fmt=%d",
         ANativeWindow_getWidth(window),
         ANativeWindow_getHeight(window),
         ANativeWindow_getFormat(window));
}

static void on_native_window_resized(ANativeActivity *activity, ANativeWindow *window) {
    NativeShellState *st = (NativeShellState *)activity->instance;
    if (!st) return;
    st->window = window;
    render_frame(st);
}

static void on_native_window_redraw_needed(ANativeActivity *activity, ANativeWindow *window) {
    NativeShellState *st = (NativeShellState *)activity->instance;
    if (!st) return;
    st->window = window;
    render_frame(st);
}

static void on_native_window_destroyed(ANativeActivity *activity, ANativeWindow *window) {
    (void)window;
    NativeShellState *st = (NativeShellState *)activity->instance;
    if (st) st->window = NULL;
}

static void on_input_queue_created(ANativeActivity *activity, AInputQueue *queue) {
    NativeShellState *st = (NativeShellState *)activity->instance;
    if (!st) return;
    if (st->input_queue) {
        AInputQueue_detachLooper(st->input_queue);
    }
    st->input_queue = queue;
    ALooper *looper = ALooper_forThread();
    if (looper) {
        AInputQueue_attachLooper(queue, looper, ALOOPER_POLL_CALLBACK, on_input_event, st);
    }
}

static void on_input_queue_destroyed(ANativeActivity *activity, AInputQueue *queue) {
    NativeShellState *st = (NativeShellState *)activity->instance;
    AInputQueue_detachLooper(queue);
    if (st && st->input_queue == queue) {
        st->input_queue = NULL;
    }
}

static void on_low_memory(ANativeActivity *activity) {
    (void)activity;
    LOGI("onLowMemory received (zero transient heap to drop)");
}

static void on_destroy(ANativeActivity *activity) {
    NativeShellState *st = (NativeShellState *)activity->instance;
    if (st) {
        if (st->input_queue) {
            AInputQueue_detachLooper(st->input_queue);
            st->input_queue = NULL;
        }
        st->window = NULL;
        free(st);
        activity->instance = NULL;
    }
}

__attribute__((visibility("default")))
void ANativeActivity_onCreate(ANativeActivity *activity, void *saved_state, size_t saved_state_size) {
    (void)saved_state;
    (void)saved_state_size;

    NativeShellState *st = (NativeShellState *)calloc(1, sizeof(NativeShellState));
    if (!st) return;
    st->activity = activity;
    activity->instance = st;

    ANativeActivity_setWindowFormat(activity, WINDOW_FORMAT_RGB_565);

    activity->callbacks->onResume = on_resume;
    activity->callbacks->onDestroy = on_destroy;
    activity->callbacks->onWindowFocusChanged = on_window_focus_changed;
    activity->callbacks->onNativeWindowCreated = on_native_window_created;
    activity->callbacks->onNativeWindowResized = on_native_window_resized;
    activity->callbacks->onNativeWindowRedrawNeeded = on_native_window_redraw_needed;
    activity->callbacks->onNativeWindowDestroyed = on_native_window_destroyed;
    activity->callbacks->onInputQueueCreated = on_input_queue_created;
    activity->callbacks->onInputQueueDestroyed = on_input_queue_destroyed;
    activity->callbacks->onLowMemory = on_low_memory;

    LOGI("CarnotNativeShell initialized (pid=%d, pure C11 RGB_565, zero Java Views)", (int)getpid());
}
