#!/usr/bin/env bash
# CarnotOS Kestrel - Resilient Kernel Patch Orchestrator (android15-6.6 & 6.12+)
#
# Applies kernel/patches/0001..0004 cleanly to an Android Common Kernel tree:
#   1. Attempts strict zero-fuzz unified-diff application via `git apply`.
#   2. If upstream point-release line/context offsets have drifted (common across
#      android15-6.6 LTS merges), falls back directly to an idempotent,
#      C-anchor-verified surgical patcher (never fuzzy `patch --fuzz=3` that
#      could misplace declarations inside structs).
#   3. Verifies every expected CarnotOS symbol/marker is present post-patch.
#
# Usage:
#   ./kernel/apply_patches.sh --kernel-dir /path/to/common [--dry-run] [--verify-only]
#   ./kernel/apply_patches.sh --self-test

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PATCH_DIR="${SCRIPT_DIR}/patches"

KERNEL_DIR=""
DRY_RUN=0
VERIFY_ONLY=0
SELF_TEST=0

while [[ $# -gt 0 ]]; do
    case "$1" in
        --kernel-dir)
            KERNEL_DIR="${2:?missing path for --kernel-dir}"
            shift 2
            ;;
        --dry-run)
            DRY_RUN=1
            shift
            ;;
        --verify-only)
            VERIFY_ONLY=1
            shift
            ;;
        --self-test)
            SELF_TEST=1
            shift
            ;;
        -h|--help)
            sed -n '2,18p' "$0"
            exit 0
            ;;
        *)
            echo "[carnot-patches] ERROR: unknown argument: $1" >&2
            exit 1
            ;;
    esac
done

exec python3 - "${PATCH_DIR}" "${KERNEL_DIR}" "${DRY_RUN}" "${VERIFY_ONLY}" "${SELF_TEST}" <<'PY'
import os
import re
import shutil
import subprocess
import sys
import tempfile

patch_dir, kernel_dir, dry_run_s, verify_only_s, self_test_s = sys.argv[1:6]
dry_run = dry_run_s == "1"
verify_only = verify_only_s == "1"
self_test = self_test_s == "1"


def read_text(path):
    with open(path, "r", encoding="utf-8") as f:
        return f.read()


def write_text(path, content):
    if dry_run:
        return
    with open(path, "w", encoding="utf-8") as f:
        f.write(content)


def try_raw_patch(kdir, patch_file):
    """Try strict zero-fuzz git apply only; never use fuzzy patch matching."""
    r = subprocess.run(
        ["git", "apply", "--check", patch_file],
        cwd=kdir, capture_output=True, text=True
    )
    if r.returncode == 0:
        if not dry_run:
            subprocess.run(["git", "apply", patch_file], cwd=kdir, check=True)
        return "git-apply"
    return None


def apply_0001_anchor(kdir):
    # 1. mm/swap.c: page_cluster = 0 (real Linux 6.6 sets page_cluster in swap_setup())
    swap_c = os.path.join(kdir, "mm/swap.c")
    txt = read_text(swap_c)
    if "/* CarnotOS: zero swap readahead for ZRAM */" not in txt:
        # Handle real Linux 6.6 swap_setup() setting page_cluster = 2/3
        m_setup = re.search(
            r"(void\s+__init\s+swap_setup\s*\(\s*void\s*\)\s*\{[\s\S]{0,600}?)"
            r"(if\s*\(\s*megs\s*<\s*16\s*\)\s*\n\s*page_cluster\s*=\s*\d+;\s*\n\s*else\s*\n\s*page_cluster\s*=\s*\d+;)",
            txt,
        )
        if m_setup:
            txt = (
                txt[:m_setup.start(2)]
                + "/* CarnotOS: zero swap readahead for ZRAM */\n"
                + "\t(void)megs;\n"
                + "\tpage_cluster = 0;"
                + txt[m_setup.end(2):]
            )
            write_text(swap_c, txt)
        elif "int page_cluster = 0;" not in txt:
            new_txt, n = re.subn(
                r"\bint\s+page_cluster\s*=\s*\d+\s*;",
                "/* CarnotOS: zero swap readahead for ZRAM */\nint page_cluster = 0;",
                txt,
                count=1,
            )
            if n != 1:
                raise RuntimeError("0001: could not locate swap_setup() or 'int page_cluster =' in mm/swap.c")
            write_text(swap_c, new_txt)

    # 2. mm/vmscan.c: vm_swappiness = 100 and MGLRU min_ttl = HZ (1000 ms)
    vmscan_c = os.path.join(kdir, "mm/vmscan.c")
    txt = read_text(vmscan_c)
    changed = False
    if "int vm_swappiness = 100;" not in txt:
        txt, n = re.subn(r"\bint\s+vm_swappiness\s*=\s*\d+\s*;", "int vm_swappiness = 100;", txt, count=1)
        if n != 1:
            raise RuntimeError("0001: could not locate 'int vm_swappiness =' in mm/vmscan.c")
        changed = True

    if ("min_ttl = HZ;" not in txt) and ("min_ttl __read_mostly = HZ;" not in txt):
        mmzone_h = os.path.join(kdir, "include/linux/mmzone.h")
        mmzone_txt = read_text(mmzone_h) if os.path.exists(mmzone_h) else ""

        # Case A: column-0 file-scope global (static) unsigned long lru_gen_min_ttl / min_ttl
        txt_new, n = re.subn(
            r"(?m)^((?:static\s+)?unsigned\s+long\s+(?:lru_gen_)?min_ttl(?:\s+__read_mostly)?)(?:\s*=\s*[^;]+)?\s*;",
            r"\1 = HZ;",
            txt,
            count=1,
        )
        if n == 1:
            txt = txt_new
            changed = True
        elif re.search(r"struct\s+lru_gen_folio\s*\{[\s\S]{0,1200}?\bmin_ttl\b", mmzone_txt):
            # Case B: per-lruvec lrugen->min_ttl field in struct lru_gen_folio
            m_lruvec = re.search(
                r"(void\s+lru_gen_init_lruvec\s*\(\s*struct\s+lruvec\s*\*lruvec\s*\)\s*\{[\s\S]{0,800}?\n)\}",
                txt,
            )
            if not m_lruvec:
                raise RuntimeError("0001: min_ttl is in lru_gen_folio but lru_gen_init_lruvec not found")
            ins = "\t/* CarnotOS: 1000 ms MGLRU working-set protection floor */\n\tlrugen->min_ttl = HZ;\n"
            txt = txt[:m_lruvec.end(1)] + ins + txt[m_lruvec.end(1):]
            changed = True
        else:
            # Case C: per-pgdat field referenced by store_min_ttl (e.g. pgdat->lruvec... or min_ttl)
            m_pgdat = re.search(
                r"(void\s+lru_gen_init_pgdat\s*\(\s*struct\s+pglist_data\s*\*pgdat\s*\)\s*\{[\s\S]{0,600}?\n)\}",
                txt,
            )
            m_store = re.search(r"WRITE_ONCE\s*\(\s*([^,]+min_ttl[^,]*)\s*,\s*msecs_to_jiffies", txt)
            if m_pgdat and m_store and "pgdat->" in m_store.group(1):
                field_expr = m_store.group(1).strip()
                ins = f"\t/* CarnotOS: 1000 ms MGLRU working-set protection floor */\n\t{field_expr} = HZ;\n"
                txt = txt[:m_pgdat.end(1)] + ins + txt[m_pgdat.end(1):]
                changed = True
            else:
                raise RuntimeError("0001: could not locate lru_gen_min_ttl / min_ttl target in mm/vmscan.c")
    if changed:
        write_text(vmscan_c, txt)


def apply_0002_anchor(kdir):
    zram_c = os.path.join(kdir, "drivers/block/zram/zram_drv.c")
    zram_h = os.path.join(kdir, "drivers/block/zram/zram_drv.h")
    txt = read_text(zram_c)
    if "default_recomp" in txt:
        return

    # Real Linux 6.6 increments zram->num_active_comps inside disksize_store();
    # only initialize it directly on older/minimal trees that assign it in zram_add().
    uses_comp_set = "comp_algorithm_set(zram, ZRAM_PRIMARY_COMP, default_compressor);" in txt
    has_num_active = (
        not uses_comp_set
        and "zram->num_active_comps++" not in txt
        and os.path.exists(zram_h)
        and "num_active_comps" in read_text(zram_h)
    )

    param_block = (
        "\n#ifdef CONFIG_ZRAM_MULTI_COMP\n"
        "static char *default_recomp = \"zstd\";\n"
        "module_param(default_recomp, charp, 0444);\n"
        "MODULE_PARM_DESC(default_recomp,\n"
        "\t\t \"Default secondary ZRAM recompression algorithm (\\\"none\\\" to disable)\");\n"
        "#endif\n"
    )
    m = re.search(r"static\s+const\s+char\s+\*default_compressor\s*=[^\n]+;\n", txt)
    if not m:
        raise RuntimeError("0002: could not locate default_compressor in zram_drv.c")
    txt = txt[:m.end()] + param_block + txt[m.end():]

    if uses_comp_set:
        arm_block = (
            "\n#ifdef CONFIG_ZRAM_MULTI_COMP\n"
            "\t/* CarnotOS: pre-arm ZSTD secondary idle recompression tier */\n"
            "\tif (default_recomp && strcmp(default_recomp, \"none\") != 0) {\n"
            "\t\tchar *recomp = kstrdup(default_recomp, GFP_KERNEL);\n\n"
            "\t\tif (recomp)\n"
            "\t\t\tcomp_algorithm_set(zram, ZRAM_SECONDARY_COMP, recomp);\n"
            "\t\telse\n"
            "\t\t\tpr_warn(\"zram: failed to arm default recomp %s\\n\",\n"
            "\t\t\t\tdefault_recomp);\n"
            "\t}\n"
            "#endif\n"
        )
        txt, count = re.subn(
            r"([ \t]*comp_algorithm_set\(zram,\s*ZRAM_PRIMARY_COMP,\s*default_compressor\);\n)",
            lambda m_hit: m_hit.group(1) + arm_block,
            txt,
        )
        if count == 0:
            raise RuntimeError("0002: could not locate comp_algorithm_set(ZRAM_PRIMARY_COMP) in zram_drv.c")
    else:
        set_active = "\t\t\tzram->num_active_comps = 2;\n" if has_num_active else ""
        arm_block = (
            "\n#ifdef CONFIG_ZRAM_MULTI_COMP\n"
            "\t/* CarnotOS: pre-arm ZSTD secondary idle recompression tier */\n"
            "\tif (default_recomp && strcmp(default_recomp, \"none\") != 0) {\n"
            "\t\tzram->comp_algs[ZRAM_SECONDARY_COMP] =\n"
            "\t\t\tkstrdup(default_recomp, GFP_KERNEL);\n"
            "\t\tif (zram->comp_algs[ZRAM_SECONDARY_COMP]) {\n"
            f"{set_active}"
            "\t\t} else {\n"
            "\t\t\tpr_warn(\"zram: failed to arm default recomp %s\\n\",\n"
            "\t\t\t\tdefault_recomp);\n"
            "\t\t}\n"
            "\t}\n"
            "#endif\n"
        )
        m2 = re.search(
            r"([ \t]*zram->comp_algs\[ZRAM_PRIMARY_COMP\]\s*=\s*default_compressor;\n"
            r"(?:[ \t]*zram->num_active_comps\s*=\s*1;\n)?)",
            txt,
        )
        if not m2:
            raise RuntimeError("0002: could not locate ZRAM_PRIMARY_COMP init in zram_drv.c")
        txt = txt[:m2.end()] + arm_block + txt[m2.end():]
    write_text(zram_c, txt)


def apply_0003_anchor(kdir):
    # 1. include/linux/sched.h
    sched_h = os.path.join(kdir, "include/linux/sched.h")
    txt = read_text(sched_h)
    if "carnot_notify_touch_boost" not in txt:
        decl = (
            "\n#ifdef CONFIG_UCLAMP_TASK\n"
            "extern void carnot_notify_touch_boost(void);\n"
            "#else\n"
            "static inline void carnot_notify_touch_boost(void)\n"
            "{\n"
            "}\n"
            "#endif\n\n"
        )
        idx = txt.rfind("#endif")
        if idx == -1:
            raise RuntimeError("0003: malformed include/linux/sched.h")
        txt = txt[:idx] + decl + txt[idx:]
        write_text(sched_h, txt)

    # 2. drivers/input/input.c
    input_c = os.path.join(kdir, "drivers/input/input.c")
    txt = read_text(input_c)
    if "carnot_notify_touch_boost" not in txt:
        if "#include <linux/sched.h>" not in txt:
            m_inc = re.search(r"#include\s+<linux/mutex\.h>\n", txt)
            if not m_inc:
                m_inc = re.search(r"#include\s+<linux/[^\n]+>\n", txt)
            if not m_inc:
                raise RuntimeError("0003: could not locate includes in drivers/input/input.c")
            txt = txt[:m_inc.end()] + "#include <linux/sched.h>\n" + txt[m_inc.end():]

        hook = (
            "\n\t/* CarnotOS: lockless touch-to-uclamp fast-path */\n"
            "\tif (disposition & INPUT_PASS_TO_HANDLERS) {\n"
            "\t\tif ((type == EV_KEY && code == BTN_TOUCH && value == 1) ||\n"
            "\t\t    (type == EV_ABS && (code == ABS_MT_TRACKING_ID ||\n"
            "\t\t\t\t\tcode == ABS_MT_POSITION_X ||\n"
            "\t\t\t\t\tcode == ABS_MT_POSITION_Y))) {\n"
            "\t\t\tcarnot_notify_touch_boost();\n"
            "\t\t}\n"
            "\t}\n"
        )
        m_ev = re.search(
            r"if\s*\(\s*\(?disposition\s*&\s*INPUT_PASS_TO_DEVICE\)?\s*&&\s*dev->event\s*\)",
            txt,
        )
        if not m_ev:
            raise RuntimeError("0003: could not locate input_handle_event hook point in drivers/input/input.c")
        line_start = txt.rfind("\n", 0, m_ev.start()) + 1
        txt = txt[:line_start] + hook + "\n" + txt[line_start:]
        write_text(input_c, txt)

    # 3. kernel/sched/core.c
    core_c = os.path.join(kdir, "kernel/sched/core.c")
    txt = read_text(core_c)
    if "carnot_notify_touch_boost" not in txt:
        for inc in ("#include <linux/timekeeping.h>", "#include <linux/sysctl.h>"):
            if inc not in txt:
                m_inc = re.search(r"#include\s+<linux/[^\n]+>\n", txt)
                if m_inc:
                    txt = txt[:m_inc.end()] + inc + "\n" + txt[m_inc.end():]

        # Check whether ctl_table sentinel {} is used in this kernel tree (6.6 uses {}, 6.12 omits)
        sysctl_h = os.path.join(kdir, "include/linux/sysctl.h")
        use_sentinel = True
        if os.path.exists(sysctl_h):
            sh = read_text(sysctl_h)
            if "SYSCTL_END" not in sh and "register_sysctl_sz" in sh and "ARRAY_SIZE" in sh:
                # 6.10+ dropped empty sentinel requirement; empty {} still warns only if unused
                use_sentinel = False
        # Actually check kernel/sched/core.c itself for existing ctl_table sentinel style
        if re.search(r"static\s+struct\s+ctl_table\s+[\s\S]{0,1500}?\n\t\{\s*\}\n\};", txt):
            use_sentinel = True
        sentinel_line = "\t{}\n" if use_sentinel else ""

        helper_block = (
            "\n/* CarnotOS lockless touch-to-uclamp fast-path */\n"
            "static u64 carnot_touch_boost_until_ns;\n"
            "static u64 carnot_touch_last_stamp_ns;\n"
            "static unsigned int sysctl_carnot_touch_boost_ms = 80;\n"
            "static unsigned int sysctl_carnot_touch_boost_ms_max = 500;\n"
            "static unsigned int sysctl_carnot_touch_uclamp_min = 512;\n"
            "static unsigned int sysctl_carnot_touch_uclamp_max = SCHED_CAPACITY_SCALE;\n\n"
            "void carnot_notify_touch_boost(void)\n"
            "{\n"
            "\tunsigned int boost_ms = READ_ONCE(sysctl_carnot_touch_boost_ms);\n"
            "\tu64 now;\n\n"
            "\tif (!boost_ms)\n"
            "\t\treturn;\n\n"
            "\tnow = ktime_get_mono_fast_ns();\n"
            "\tif (now - READ_ONCE(carnot_touch_last_stamp_ns) < 16 * NSEC_PER_MSEC)\n"
            "\t\treturn;\n\n"
            "\tWRITE_ONCE(carnot_touch_last_stamp_ns, now);\n"
            "\tWRITE_ONCE(carnot_touch_boost_until_ns,\n"
            "\t\t   now + (u64)boost_ms * NSEC_PER_MSEC);\n"
            "}\n"
            "EXPORT_SYMBOL_GPL(carnot_notify_touch_boost);\n\n"
            "static inline bool carnot_touch_boost_active(void)\n"
            "{\n"
            "\tu64 until = READ_ONCE(carnot_touch_boost_until_ns);\n\n"
            "\treturn until && ktime_get_mono_fast_ns() < until;\n"
            "}\n\n"
            "#ifdef CONFIG_SYSCTL\n"
            "static struct ctl_table carnot_touch_boost_sysctls[] = {\n"
            "\t{\n"
            "\t\t.procname\t= \"carnot_touch_boost_ms\",\n"
            "\t\t.data\t\t= &sysctl_carnot_touch_boost_ms,\n"
            "\t\t.maxlen\t\t= sizeof(unsigned int),\n"
            "\t\t.mode\t\t= 0644,\n"
            "\t\t.proc_handler\t= proc_douintvec_minmax,\n"
            "\t\t.extra1\t\t= SYSCTL_ZERO,\n"
            "\t\t.extra2\t\t= &sysctl_carnot_touch_boost_ms_max,\n"
            "\t},\n"
            "\t{\n"
            "\t\t.procname\t= \"carnot_touch_uclamp_min\",\n"
            "\t\t.data\t\t= &sysctl_carnot_touch_uclamp_min,\n"
            "\t\t.maxlen\t\t= sizeof(unsigned int),\n"
            "\t\t.mode\t\t= 0644,\n"
            "\t\t.proc_handler\t= proc_douintvec_minmax,\n"
            "\t\t.extra1\t\t= SYSCTL_ZERO,\n"
            "\t\t.extra2\t\t= &sysctl_carnot_touch_uclamp_max,\n"
            "\t},\n"
            f"{sentinel_line}"
            "};\n\n"
            "static int __init carnot_touch_boost_sysctl_init(void)\n"
            "{\n"
            "\tregister_sysctl_init(\"kernel\", carnot_touch_boost_sysctls);\n"
            "\treturn 0;\n"
            "}\n"
            "late_initcall(carnot_touch_boost_sysctl_init);\n"
            "#endif /* CONFIG_SYSCTL */\n\n"
        )
        m_fn = re.search(
            r"(?:inline\s+)?unsigned\s+long\s+uclamp_eff_value\s*\(\s*struct\s+task_struct\s*\*p\s*,\s*enum\s+uclamp_id\s+clamp_id\s*\)",
            txt,
        )
        if not m_fn:
            raise RuntimeError("0003: could not locate uclamp_eff_value() in kernel/sched/core.c")

        # Insert helper block right before uclamp_eff_value()
        txt = txt[:m_fn.start()] + helper_block + txt[m_fn.start():]

        # Now patch return inside uclamp_eff_value()
        m_fn2 = re.search(
            r"((?:inline\s+)?unsigned\s+long\s+uclamp_eff_value\s*\([^)]+\)\s*\{[\s\S]{0,1500}?)"
            r"return\s+(?:\(unsigned\s+long\)\s*)?uc_eff\.value\s*;",
            txt,
        )
        if not m_fn2:
            raise RuntimeError("0003: could not locate return uc_eff.value in uclamp_eff_value()")

        replacement = (
            m_fn2.group(1)
            + "if (clamp_id == UCLAMP_MIN && carnot_touch_boost_active()) {\n"
            "\t\tunsigned int boost_floor = READ_ONCE(sysctl_carnot_touch_uclamp_min);\n\n"
            "\t\tif (boost_floor > uc_eff.value && p->static_prio < DEFAULT_PRIO + 10 &&\n"
            "\t\t    (p->static_prio < DEFAULT_PRIO || uc_eff.value > 0)) {\n"
            "\t\t\treturn min_t(unsigned long, boost_floor, SCHED_CAPACITY_SCALE);\n"
            "\t\t}\n"
            "\t}\n\n"
            "\treturn (unsigned long)uc_eff.value;"
        )
        txt = txt[:m_fn2.start()] + replacement + txt[m_fn2.end():]
        write_text(core_c, txt)


def apply_0004_anchor(kdir):
    # Detect Linux 6.6 deactivate_file_folio() vs Linux 6.9+/6.12 folio_deactivate()
    swap_h = os.path.join(kdir, "include/linux/swap.h")
    mm_int_h = os.path.join(kdir, "mm/internal.h")
    deact_fn = "deactivate_file_folio"
    for hdr in (swap_h, mm_int_h):
        if os.path.exists(hdr) and "void folio_deactivate(" in read_text(hdr):
            deact_fn = "folio_deactivate"
            break

    # 1. mm/readahead.c
    ra_c = os.path.join(kdir, "mm/readahead.c")
    txt = read_text(ra_c)
    if "carnot_drop_behind_readonce" not in txt:
        for inc in ("#include <linux/pagevec.h>", "#include <linux/swap.h>"):
            if inc not in txt:
                m_inc = re.search(r"#include\s+<linux/pagemap\.h>\n", txt)
                if not m_inc:
                    m_inc = re.search(r"#include\s+<linux/[^\n]+>\n", txt)
                if m_inc:
                    txt = txt[:m_inc.end()] + inc + "\n" + txt[m_inc.end():]

        helper = (
            "\n/* CarnotOS read-once sequential drop-behind (GKI KMI-safe) */\n"
            "#define CARNOT_DROPBEHIND_THRESH_PAGES\t(4UL * 1024 * 1024 / PAGE_SIZE)\n"
            "#define CARNOT_DROPBEHIND_WINDOW_PAGES\t(2UL * 1024 * 1024 / PAGE_SIZE)\n"
            "#define CARNOT_DROPBEHIND_BATCH_PAGES\t64UL\n\n"
            "static void carnot_drop_behind_readonce(struct address_space *mapping,\n"
            "\t\t\t\t\tpgoff_t index)\n"
            "{\n"
            "\tpgoff_t drop_end;\n"
            "\tpgoff_t drop_start;\n"
            "\tstruct folio_batch fbatch;\n"
            "\tunsigned int i;\n\n"
            "\tif (mapping_mapped(mapping) || index <= CARNOT_DROPBEHIND_WINDOW_PAGES)\n"
            "\t\treturn;\n\n"
            "\tdrop_end = index - CARNOT_DROPBEHIND_WINDOW_PAGES;\n"
            "\tdrop_start = (drop_end > CARNOT_DROPBEHIND_BATCH_PAGES) ?\n"
            "\t\t     (drop_end - CARNOT_DROPBEHIND_BATCH_PAGES) : 0;\n\n"
            "\tfolio_batch_init(&fbatch);\n"
            "\tfilemap_get_folios(mapping, &drop_start, drop_end - 1, &fbatch);\n\n"
            "\tfor (i = 0; i < folio_batch_count(&fbatch); i++) {\n"
            "\t\tstruct folio *folio = fbatch.folios[i];\n\n"
            "\t\tif (folio_mapped(folio) || folio_test_dirty(folio) ||\n"
            "\t\t    folio_test_writeback(folio) || folio_test_locked(folio))\n"
            "\t\t\tcontinue;\n"
            f"\t\t{deact_fn}(folio);\n"
            "\t}\n"
            "\tfolio_batch_release(&fbatch);\n"
            "}\n\n"
        )
        m_od = re.search(r"static\s+void\s+ondemand_readahead\s*\(", txt)
        if not m_od:
            raise RuntimeError("0004: could not locate ondemand_readahead() in mm/readahead.c")
        txt = txt[:m_od.start()] + helper + txt[m_od.start():]

        m_seq = re.search(
            r"([ \t]*ra->start\s*\+=\s*ra->size;\n"
            r"(?:[ \t]*/\*[\s\S]*?\*/\n)?"
            r"[ \t]*ra->size\s*=\s*(?:max\(ra->size,\s*)?get_next_ra_size\(ra,\s*max_pages\)\)?;\n"
            r"[ \t]*ra->async_size\s*=\s*ra->size;\n)",
            txt,
        )
        if not m_seq:
            raise RuntimeError("0004: could not locate async sequential readahead block in mm/readahead.c")
        call = (
            "\t\tif (!mapping_mapped(ractl->mapping) &&\n"
            "\t\t    ra->size >= max_pages &&\n"
            "\t\t    index >= CARNOT_DROPBEHIND_THRESH_PAGES) {\n"
            "\t\t\tcarnot_drop_behind_readonce(ractl->mapping, index);\n"
            "\t\t}\n"
        )
        txt = txt[:m_seq.end()] + call + txt[m_seq.end():]
        write_text(ra_c, txt)

    # 2. mm/vmscan.c: protect mapped VM_EXEC file folios under light/moderate reclaim
    vmscan_c = os.path.join(kdir, "mm/vmscan.c")
    txt = read_text(vmscan_c)
    if "CarnotOS: protect mapped VM_EXEC file pages" not in txt:
        m_fcr = re.search(
            r"(folio_check_references\s*\([\s\S]{0,4000}?)"
            r"([ \t]*/\*\s*Reclaim if clean[^\n]*\*/\n[ \t]*if\s*\([^\n]*folio_is_file_lru\(folio\)\))",
            txt,
        )
        if not m_fcr:
            # Broader anchor inside folio_check_references right before final FOLIOREF_RECLAIM_CLEAN
            m_fcr = re.search(
                r"(folio_check_references\s*\([\s\S]{0,4000}?)"
                r"([ \t]*if\s*\(referenced_(?:folio|page)\s*&&\s*folio_is_file_lru\(folio\)\))",
                txt,
            )
        if not m_fcr:
            raise RuntimeError("0004: could not locate folio_check_references() tail in mm/vmscan.c")
        guard = (
            "\t/* CarnotOS: protect mapped VM_EXEC file pages under moderate reclaim */\n"
            "\tif ((vm_flags & VM_EXEC) && folio_is_file_lru(folio) &&\n"
            "\t    folio_mapped(folio) && sc->priority > DEF_PRIORITY - 2) {\n"
            "\t\treturn FOLIOREF_KEEP;\n"
            "\t}\n\n"
        )
        insert_pos = m_fcr.start(2)
        txt = txt[:insert_pos] + guard + txt[insert_pos:]
        write_text(vmscan_c, txt)


PATCH_PLAN = [
    ("0001-carnot-mm-lowram-defaults.patch", apply_0001_anchor),
    ("0002-carnot-zram-multicomp-defaults.patch", apply_0002_anchor),
    ("0003-carnot-input-touch-uclamp-boost.patch", apply_0003_anchor),
    ("0004-carnot-mm-readonce-dropbehind.patch", apply_0004_anchor),
]

VERIFY_MARKERS = [
    ("mm/swap.c", "page_cluster = 0;"),
    ("mm/vmscan.c", "int vm_swappiness = 100;"),
    ("mm/vmscan.c", "= HZ;"),
    ("mm/vmscan.c", "VM_EXEC"),
    ("mm/vmscan.c", "FOLIOREF_KEEP"),
    ("drivers/block/zram/zram_drv.c", "default_recomp"),
    ("drivers/block/zram/zram_drv.c", "ZRAM_SECONDARY_COMP"),
    ("include/linux/sched.h", "carnot_notify_touch_boost"),
    ("drivers/input/input.c", "carnot_notify_touch_boost"),
    ("kernel/sched/core.c", "carnot_notify_touch_boost"),
    ("kernel/sched/core.c", "carnot_touch_boost_ms"),
    ("mm/readahead.c", "carnot_drop_behind_readonce"),
]


def verify_tree(kdir):
    missing = []
    for rel, marker in VERIFY_MARKERS:
        p = os.path.join(kdir, rel)
        if not os.path.exists(p) or marker not in read_text(p):
            missing.append(f"{rel} missing '{marker}'")
    if missing:
        for m in missing:
            print(f"[carnot-patches] VERIFY FAIL: {m}", file=sys.stderr)
        sys.exit(1)
    print(f"[carnot-patches] VERIFY PASS: all {len(VERIFY_MARKERS)} kernel markers present.")


def apply_all(kdir):
    for name, fallback_fn in PATCH_PLAN:
        pfile = os.path.join(patch_dir, name)
        if not os.path.exists(pfile):
            raise FileNotFoundError(f"Missing patch file: {pfile}")
        method = try_raw_patch(kdir, pfile)
        if method:
            print(f"[carnot-patches] {'DRY-RUN ' if dry_run else ''}OK {name} ({method})")
        else:
            fallback_fn(kdir)
            print(f"[carnot-patches] {'DRY-RUN ' if dry_run else ''}OK {name} (anchor-fallback)")


def run_self_test():
    tmp = tempfile.mkdtemp(prefix="carnot_kpatch_test_")
    try:
        subprocess.run(["git", "init", "-q"], cwd=tmp, check=True)
        # Create a drifted synthetic android15-6.6 tree matching real Linux 6.6 layouts
        files = {
            "mm/swap.c": (
                "#include <linux/mm.h>\n"
                "int page_cluster;\n"
                "void __init swap_setup(void)\n"
                "{\n"
                "\tunsigned long megs = totalram_pages() >> (20 - PAGE_SHIFT);\n"
                "\tif (megs < 16)\n"
                "\t\tpage_cluster = 2;\n"
                "\telse\n"
                "\t\tpage_cluster = 3;\n"
                "}\n"
            ),
            "include/linux/mmzone.h": (
                "struct lru_gen_folio {\n"
                "\tunsigned long max_seq;\n"
                "\tunsigned long min_ttl;\n"
                "};\n"
            ),
            "mm/vmscan.c": (
                "#include <linux/mm.h>\n"
                "int vm_swappiness = 60;\n"
                "static unsigned long lru_gen_min_ttl __read_mostly;\n"
                "void lru_gen_init_lruvec(struct lruvec *lruvec)\n"
                "{\n"
                "\tstruct lru_gen_folio *lrugen = &lruvec->lrugen;\n"
                "\tlrugen->max_seq = MIN_NR_GENS + 1;\n"
                "}\n"
                "static enum folio_references folio_check_references(struct folio *folio, struct scan_control *sc)\n"
                "{\n"
                "\tif (referenced_ptes) {\n"
                "\t\treturn FOLIOREF_KEEP;\n"
                "\t}\n"
                "\tif (referenced_folio && folio_is_file_lru(folio))\n"
                "\t\treturn FOLIOREF_RECLAIM_CLEAN;\n"
                "\treturn FOLIOREF_RECLAIM;\n"
                "}\n"
            ),
            "drivers/block/zram/zram_drv.h": "struct zram { s8 num_active_comps; };\n",
            "drivers/block/zram/zram_drv.c": (
                "static int zram_major;\n"
                "static const char *default_compressor = CONFIG_ZRAM_DEF_COMP;\n"
                "static int zram_add(void) {\n"
                "\tzram->comp_algs[ZRAM_PRIMARY_COMP] = default_compressor;\n"
                "\tzram->num_active_comps = 1;\n"
                "\treturn 0;\n"
                "}\n"
            ),
            "include/linux/sched.h": (
                "#ifndef _LINUX_SCHED_H\n"
                "#define _LINUX_SCHED_H\n"
                "struct task_struct {\n"
                "#ifdef CONFIG_LOCKDEP\n"
                "\tint lockdep_depth;\n"
                "#endif\n"
                "};\n"
                "#endif /* _LINUX_SCHED_H */\n"
            ),
            "include/linux/swap.h": "void deactivate_file_folio(struct folio *folio);\n",
            "drivers/input/input.c": (
                "#include <linux/mutex.h>\n"
                "static void input_handle_event(struct input_dev *dev, unsigned int type, unsigned int code, int value)\n"
                "{\n"
                "\tif ((disposition & INPUT_PASS_TO_DEVICE) && dev->event)\n"
                "\t\tdev->event(dev, type, code, value);\n"
                "}\n"
            ),
            "kernel/sched/core.c": (
                "#include <linux/sched.h>\n"
                "static struct ctl_table sched_core_sysctls[] = {\n"
                "\t{}\n"
                "};\n"
                "unsigned long uclamp_eff_value(struct task_struct *p, enum uclamp_id clamp_id)\n"
                "{\n"
                "\tstruct uclamp_se uc_eff = uclamp_eff_get(p, clamp_id);\n"
                "\treturn (unsigned long)uc_eff.value;\n"
                "}\n"
            ),
            "mm/readahead.c": (
                "#include <linux/pagemap.h>\n"
                "static void ondemand_readahead(struct readahead_control *ractl, struct file_ra_state *ra, bool hit, unsigned long req_size)\n"
                "{\n"
                "\tif (hit) {\n"
                "\t\tra->start += ra->size;\n"
                "\t\tra->size = get_next_ra_size(ra, max_pages);\n"
                "\t\tra->async_size = ra->size;\n"
                "\t\tgoto readit;\n"
                "\t}\n"
                "readit:\n"
                "\treturn;\n"
                "}\n"
            ),
        }
        for rel, body in files.items():
            full = os.path.join(tmp, rel)
            os.makedirs(os.path.dirname(full), exist_ok=True)
            with open(full, "w", encoding="utf-8") as f:
                f.write(body)

        # Pass 1: apply on drifted tree
        apply_all(tmp)
        verify_tree(tmp)
        # Pass 2: verify idempotency (second run must succeed without duplicating blocks)
        apply_all(tmp)
        verify_tree(tmp)
        if read_text(os.path.join(tmp, "kernel/sched/core.c")).count("void carnot_notify_touch_boost") != 1:
            raise RuntimeError("self-test: duplicate insertion detected on idempotency pass")
        sched_txt = read_text(os.path.join(tmp, "include/linux/sched.h"))
        if sched_txt.index("};") > sched_txt.index("carnot_notify_touch_boost"):
            raise RuntimeError("self-test: carnot_notify_touch_boost misplaced inside struct task_struct!")
        print("[carnot-patches] SELF-TEST PASS (drifted android15-6.6 anchor fallback + file-scope guard + idempotency verified)")
    finally:
        shutil.rmtree(tmp)


if self_test:
    run_self_test()
    sys.exit(0)

if not kernel_dir or not os.path.isdir(kernel_dir):
    print("[carnot-patches] ERROR: --kernel-dir must point to an existing Linux kernel tree", file=sys.stderr)
    sys.exit(1)

if verify_only:
    verify_tree(kernel_dir)
else:
    apply_all(kernel_dir)
    if not dry_run:
        verify_tree(kernel_dir)
PY
