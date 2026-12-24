#!/usr/bin/env python3
"""
CarnotOS Kestrel - Project Treble GSI Post-Build & Source Overlay Verifier.

Usage modes:
  1. Post-build verification of an AOSP product staging tree and/or system.img:
       python3 verify_gsi_image.py --staging-dir out/target/product/tdgsi_arm64_ab \
           --image out/target/product/tdgsi_arm64_ab/system.img \
           --target treble_arm64_bvN --variant vanilla [--json report.json]
  2. Static preflight check of the repository's GSI overlay, SELinux policy,
     makefiles, init rc, patches, and FLASHING.md:
       python3 verify_gsi_image.py --check-overlay /path/to/carnot-os
  3. Built-in unit tests against synthetic staging trees (positive + negative):
       python3 verify_gsi_image.py --self-test
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Dict, List, Optional, Tuple

REQUIRED_APKS = [
    "CarnotLauncher",
    "CarnotIME",
    "CarnotFiles",
    "CarnotClock",
    "CarnotCalc",
    "CarnotSystemUI",
]

REQUIRED_PROPS = {
    "ro.config.low_ram": "true",
    "persist.sys.sf.disable_blurs": "1",
    "ro.surface_flinger.supports_background_blur": "0",
    "ro.carnot.scudo.release_interval_ms": "250",
    "ro.dalvik.vm.enable_uffd_gc": "true",
    "dalvik.vm.heaptargetutilization": "0.78",
    "ro.carnot.compat_scale.enabled": "true",
    "ro.carnot.compat_scale.factor": "0.8",
    "ro.carnot.microg_sigspoof": "true",
}

EXPECTED_PATCHES = [
    "0001-frameworks-base-carnot-minimal-system-server.patch",
    "0002-frameworks-native-carnot-noblur-surfaceflinger.patch",
    "0003-frameworks-base-carnot-lean-systemui-config.patch",
    "0004-bionic-scudo-aggressive-release.patch",
    "0005-art-cmc-lowram-heap-utilization.patch",
    "0006-frameworks-base-compat-scale-policy.patch",
    "0007-frameworks-base-carnot-microg-sigspoof.patch",
]

REQUIRED_STATUS_PATH_FLAGS = (
    "--status-path /data/misc/carnot/status.txt",
    "--status-path=/data/misc/carnot/status.txt",
)

# ELF constants
ELF_MAGIC = b"\x7fELF"
ELFCLASS32 = 1
ELFCLASS64 = 2
EM_ARM = 40
EM_AARCH64 = 183

# Image magic constants
ANDROID_SPARSE_MAGIC = 0xED26FF3A
EROFS_SUPER_MAGIC = 0xE0F5E1E2
EXT4_SUPER_MAGIC = 0xEF53


@dataclass
class CheckResult:
    name: str
    passed: bool
    detail: str


@dataclass
class VerificationReport:
    mode: str
    target: str = ""
    variant: str = ""
    checks: List[CheckResult] = field(default_factory=list)

    def add(self, name: str, passed: bool, detail: str) -> None:
        self.checks.append(CheckResult(name=name, passed=passed, detail=detail))

    @property
    def ok(self) -> bool:
        return all(c.passed for c in self.checks)

    def to_dict(self) -> dict:
        return {
            "mode": self.mode,
            "target": self.target,
            "variant": self.variant,
            "ok": self.ok,
            "passed_count": sum(1 for c in self.checks if c.passed),
            "failed_count": sum(1 for c in self.checks if not c.passed),
            "checks": [
                {"name": c.name, "passed": c.passed, "detail": c.detail}
                for c in self.checks
            ],
        }


def strip_hash_comments(text: str) -> str:
    return "\n".join(line.split("#", 1)[0] for line in text.splitlines())


def file_contexts_matches_memd(fc_text: str) -> Tuple[bool, str]:
    """Verify file_contexts labels both /system_ext/bin/carnot-memd and /system/system_ext/bin/carnot-memd."""
    targets = (
        "/system_ext/bin/carnot-memd",
        "/system/system_ext/bin/carnot-memd",
    )
    matched_targets = set()
    matched_patterns: List[str] = []
    for raw_line in strip_hash_comments(fc_text).splitlines():
        parts = raw_line.strip().split()
        if len(parts) < 2:
            continue
        regex_str = parts[0]
        label = parts[-1]
        if label != "u:object_r:carnot_memd_exec:s0":
            continue
        try:
            rx = re.compile(regex_str)
        except re.error:
            continue
        hit = False
        for t in targets:
            if rx.fullmatch(t):
                matched_targets.add(t)
                hit = True
        if hit:
            matched_patterns.append(regex_str)

    missing = [t for t in targets if t not in matched_targets]
    if not missing:
        return True, f"carnot_memd_exec matches both system_ext and system/system_ext ({', '.join(matched_patterns)})"
    return False, f"file_contexts carnot_memd_exec does not match: {', '.join(missing)}"


def parse_erofs_xattr_selinux(dump_output: str) -> Optional[str]:
    """Extract security.selinux value from dump.erofs -e output."""
    m = re.search(r"security\.selinux\s*[:=]\s*([^\s,\x00]+)", dump_output)
    return m.group(1) if m else None


def verify_erofs_memd_xattr(image_path: Path) -> Optional[Tuple[bool, str]]:
    """
    When image_path is a real EROFS image and dump.erofs is available, verify
    /system/system_ext/bin/carnot-memd (or /system_ext/bin/carnot-memd) carries
    security.selinux=u:object_r:carnot_memd_exec:s0.
    Returns None if not a valid full EROFS image or dump.erofs is unavailable.
    """
    if not shutil.which("dump.erofs"):
        return None
    sb_proc = subprocess.run(
        ["dump.erofs", str(image_path)],
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
        check=False,
    )
    if sb_proc.returncode != 0:
        return None

    last_err = ""
    for candidate_path in ("/system/system_ext/bin/carnot-memd", "/system_ext/bin/carnot-memd"):
        proc = subprocess.run(
            ["dump.erofs", "-e", f"--path={candidate_path}", str(image_path)],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            check=False,
        )
        if proc.returncode != 0:
            last_err = (proc.stderr or proc.stdout).strip()
            continue
        combined = proc.stdout + "\n" + proc.stderr
        label = parse_erofs_xattr_selinux(combined)
        if label is None:
            # erofs-utils 1.7.x dump.erofs prints NID/Inode size/Xattr size without xattr values;
            # read the inline EROFS xattr block directly from the image using the superblock meta_blkaddr.
            m_nid = re.search(r"NID:\s*(\d+)", combined)
            m_isz = re.search(r"Inode size:\s*(\d+)", combined)
            m_xsz = re.search(r"Xattr size:\s*(\d+)", combined)
            if m_nid and m_isz and m_xsz and int(m_xsz.group(1)) > 0:
                with image_path.open("rb") as f:
                    f.seek(1024)
                    sb = f.read(64)
                    blkszbits = sb[12]
                    meta_blkaddr = struct.unpack("<I", sb[40:44])[0]
                    xoff = (meta_blkaddr << blkszbits) + int(m_nid.group(1)) * 32 + int(m_isz.group(1))
                    f.seek(xoff)
                    xraw = f.read(int(m_xsz.group(1)))
                m_lbl = re.search(rb"u:object_r:[A-Za-z0-9_]+:s0", xraw)
                if m_lbl:
                    label = m_lbl.group(0).decode("ascii")
        if label == "u:object_r:carnot_memd_exec:s0":
            return True, f"EROFS xattr OK: {candidate_path} -> {label}"
        return (
            False,
            f"EROFS xattr mismatch at {candidate_path}: got {label!r}, expected 'u:object_r:carnot_memd_exec:s0'",
        )

    return False, f"carnot-memd not found via dump.erofs -e ({last_err or 'missing path'})"


def find_first_existing(base: Path, candidates: List[str]) -> Optional[Path]:
    for rel in candidates:
        p = base / rel
        if p.is_file():
            return p
    return None


def inspect_elf(path: Path) -> Tuple[bool, str, Optional[int], Optional[int]]:
    data = path.read_bytes()
    if len(data) < 20 or data[:4] != ELF_MAGIC:
        return False, "Not a valid ELF binary (missing \\x7fELF header)", None, None
    ei_class = data[4]
    ei_data = data[5]
    endian = "<" if ei_data == 1 else ">"
    e_machine = struct.unpack(endian + "H", data[18:20])[0]
    arch_str = {
        (ELFCLASS64, EM_AARCH64): "ELF64 AArch64",
        (ELFCLASS32, EM_ARM): "ELF32 ARM",
    }.get((ei_class, e_machine), f"ELF class={ei_class} machine={e_machine}")
    return True, arch_str, ei_class, e_machine


def parse_build_props(staging_dir: Path) -> Tuple[Dict[str, str], List[str]]:
    prop_candidates = [
        "system/build.prop",
        "system/etc/build.prop",
        "system_ext/etc/build.prop",
        "system/system_ext/etc/build.prop",
        "product/etc/build.prop",
        "system/product/etc/build.prop",
        "build.prop",
    ]
    props: Dict[str, str] = {}
    found_files: List[str] = []
    for rel in prop_candidates:
        p = staging_dir / rel
        if not p.is_file():
            continue
        found_files.append(rel)
        for raw_line in p.read_text(encoding="utf-8", errors="replace").splitlines():
            line = raw_line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, val = line.split("=", 1)
            props[key.strip()] = val.strip()
    return props, found_files


def inspect_image_file(image_path: Path) -> Tuple[bool, str]:
    if not image_path.is_file():
        return False, f"Image file not found: {image_path}"
    size = image_path.stat().st_size
    if size < 4096:
        return False, f"Image too small ({size} bytes)"

    with image_path.open("rb") as f:
        header = f.read(2048)

    sparse_magic = struct.unpack("<I", header[0:4])[0]
    if sparse_magic == ANDROID_SPARSE_MAGIC:
        return True, f"Valid Android sparse image ({size} bytes)"

    if len(header) >= 1028:
        erofs_magic = struct.unpack("<I", header[1024:1028])[0]
        if erofs_magic == EROFS_SUPER_MAGIC:
            detail = f"Valid raw EROFS image ({size} bytes)"
            if shutil.which("dump.erofs"):
                proc = subprocess.run(
                    ["dump.erofs", str(image_path)],
                    stdout=subprocess.PIPE,
                    stderr=subprocess.PIPE,
                    text=True,
                    check=False,
                )
                if proc.returncode == 0:
                    detail += " (dump.erofs OK)"
            return True, detail

    if len(header) >= 1082:
        ext4_magic = struct.unpack("<H", header[1080:1082])[0]
        if ext4_magic == EXT4_SUPER_MAGIC:
            return True, f"Valid raw ext4 image ({size} bytes)"

    return False, "Unrecognized image header (expected Android sparse, EROFS, or ext4)"


def verify_staging_tree(
    staging_dir: Path,
    target: str = "treble_arm64_bvN",
    variant: str = "vanilla",
    image_path: Optional[Path] = None,
) -> VerificationReport:
    report = VerificationReport(mode="staging", target=target, variant=variant)

    if not staging_dir.is_dir():
        report.add("staging_dir", False, f"Staging directory does not exist: {staging_dir}")
        return report
    report.add("staging_dir", True, f"Inspecting {staging_dir}")

    # 1. Verify carnot-memd binary and ELF architecture
    memd_bin = find_first_existing(
        staging_dir,
        [
            "system_ext/bin/carnot-memd",
            "system/system_ext/bin/carnot-memd",
            "system/bin/carnot-memd",
        ],
    )
    if memd_bin is None:
        report.add("carnot_memd_binary", False, "Missing carnot-memd binary in system_ext/bin/")
    else:
        is_elf, arch_desc, ei_class, e_machine = inspect_elf(memd_bin)
        if not is_elf:
            report.add("carnot_memd_binary", False, f"{memd_bin.name}: {arch_desc}")
        else:
            arch_ok = True
            if target == "treble_arm64_bvN" and (ei_class != ELFCLASS64 or e_machine != EM_AARCH64):
                arch_ok = False
            elif target == "treble_a64_bvN" and (ei_class != ELFCLASS32 or e_machine != EM_ARM):
                arch_ok = False
            if arch_ok:
                report.add(
                    "carnot_memd_binary",
                    True,
                    f"Found {memd_bin.relative_to(staging_dir)} ({arch_desc}, {memd_bin.stat().st_size} B)",
                )
            else:
                report.add(
                    "carnot_memd_binary",
                    False,
                    f"Architecture mismatch for {target}: got {arch_desc}",
                )

    # 2. Verify carnot-memd.rc init service
    memd_rc = find_first_existing(
        staging_dir,
        [
            "system_ext/etc/init/carnot-memd.rc",
            "system/system_ext/etc/init/carnot-memd.rc",
            "system/etc/init/carnot-memd.rc",
        ],
    )
    if memd_rc is None:
        report.add("carnot_memd_rc", False, "Missing carnot-memd.rc in system_ext/etc/init/")
    else:
        rc_text = strip_hash_comments(memd_rc.read_text(encoding="utf-8", errors="replace"))
        has_service = "service carnot-memd /system_ext/bin/carnot-memd" in rc_text
        has_class = "class late_start" in rc_text
        has_status_path = any(flag in rc_text for flag in REQUIRED_STATUS_PATH_FLAGS)
        has_dac_override = "DAC_OVERRIDE" in rc_text
        if has_service and has_class and has_status_path and not has_dac_override:
            report.add("carnot_memd_rc", True, f"Valid init rc at {memd_rc.relative_to(staging_dir)}")
        else:
            reasons = []
            if not has_service:
                reasons.append("missing service carnot-memd /system_ext/bin/carnot-memd")
            if not has_class:
                reasons.append("missing class late_start")
            if not has_status_path:
                reasons.append("missing --status-path /data/misc/carnot/status.txt")
            if has_dac_override:
                reasons.append("forbidden DAC_OVERRIDE capability present")
            report.add("carnot_memd_rc", False, "; ".join(reasons))

    # 2b. Verify carnot-debloat.rc init telemetry & logd diet
    debloat_rc = find_first_existing(
        staging_dir,
        [
            "system_ext/etc/init/carnot-debloat.rc",
            "system/system_ext/etc/init/carnot-debloat.rc",
            "system/etc/init/carnot-debloat.rc",
        ],
    )
    if debloat_rc is None:
        report.add("carnot_debloat_rc", False, "Missing carnot-debloat.rc in system_ext/etc/init/")
    else:
        db_text = strip_hash_comments(debloat_rc.read_text(encoding="utf-8", errors="replace"))
        req_db = (
            "property:ro.carnot.trim_telemetry=true",
            "property:sys.boot_completed=1",
            "setprop persist.logd.size 65536",
            "stop traced",
            "stop traced_probes",
            "stop statsd",
            "stop incidentd",
            "stop storaged",
        )
        missing_db = [t for t in req_db if t not in db_text]
        stops_logd = bool(re.search(r"^\s*stop\s+logd\b", db_text, re.MULTILINE))
        db_ok = (len(missing_db) == 0) and (not stops_logd)
        report.add(
            "carnot_debloat_rc",
            db_ok,
            f"Valid telemetry/logd diet rc at {debloat_rc.relative_to(staging_dir)}"
            if db_ok
            else f"carnot-debloat.rc issues: missing={missing_db}, stops_logd={stops_logd}",
        )

    # 3. Verify all 6 Carnot APKs
    apk_search_roots = [
        "system_ext/app",
        "system_ext/priv-app",
        "product/app",
        "product/priv-app",
        "system/system_ext/app",
        "system/system_ext/priv-app",
        "system/product/app",
        "system/product/priv-app",
        "system/app",
        "system/priv-app",
    ]
    for app_name in REQUIRED_APKS:
        candidates = [f"{root}/{app_name}/{app_name}.apk" for root in apk_search_roots]
        apk_path = find_first_existing(staging_dir, candidates)
        if apk_path is None:
            report.add(f"apk_{app_name}", False, f"Missing {app_name}.apk in system_ext/product app dirs")
            continue
        raw = apk_path.read_bytes()
        if len(raw) < 22 or raw[:4] != b"PK\x03\x04":
            report.add(f"apk_{app_name}", False, f"Invalid ZIP/APK magic in {apk_path.relative_to(staging_dir)}")
        else:
            report.add(
                f"apk_{app_name}",
                True,
                f"Found {apk_path.relative_to(staging_dir)} ({len(raw)} B, valid APK)",
            )

    # 4. Verify build.prop values
    props, prop_files = parse_build_props(staging_dir)
    if not prop_files:
        report.add("build_props_files", False, "No build.prop files found in staging tree")
    else:
        report.add("build_props_files", True, f"Parsed {len(prop_files)} prop file(s): {', '.join(prop_files)}")

    version_val = props.get("ro.carnot.version", "")
    report.add(
        "prop_ro.carnot.version",
        bool(version_val),
        f"ro.carnot.version={version_val!r}" if version_val else "Missing ro.carnot.version",
    )

    for key, expected in REQUIRED_PROPS.items():
        actual = props.get(key)
        report.add(
            f"prop_{key}",
            actual == expected,
            f"{key}={actual}" if actual == expected else f"Expected {key}={expected}, got {actual!r}",
        )

    # 5. Verify SELinux file_contexts and enforcing policy
    fc_candidates = [
        "system_ext/etc/selinux/system_ext_file_contexts",
        "system/system_ext/etc/selinux/system_ext_file_contexts",
        "system/etc/selinux/plat_file_contexts",
        "etc/selinux/file_contexts",
    ]
    fc_found = [staging_dir / rel for rel in fc_candidates if (staging_dir / rel).is_file()]
    if not fc_found:
        report.add("selinux_file_contexts", False, "No SELinux file_contexts found in staging tree")
    else:
        matched = False
        matched_detail = ""
        for fc in fc_found:
            ok_fc, detail_fc = file_contexts_matches_memd(fc.read_text(encoding="utf-8", errors="replace"))
            if ok_fc:
                matched = True
                matched_detail = f"{fc.relative_to(staging_dir)}: {detail_fc}"
                break
            matched_detail = f"{fc.relative_to(staging_dir)}: {detail_fc}"
        report.add(
            "selinux_file_contexts",
            matched,
            matched_detail,
        )

    cil_candidates = [
        "system_ext/etc/selinux/system_ext_sepolicy.cil",
        "system/system_ext/etc/selinux/system_ext_sepolicy.cil",
    ]
    permissive_hit = None
    for rel in cil_candidates:
        p = staging_dir / rel
        if p.is_file():
            text = p.read_text(encoding="utf-8", errors="replace")
            if re.search(r"\(\s*typepermissive\s+carnot_memd\s*\)", text) or re.search(
                r"^\s*permissive\s+carnot_memd\s*;", text, re.MULTILINE
            ):
                permissive_hit = rel
                break
    report.add(
        "selinux_enforcing",
        permissive_hit is None,
        "No permissive carnot_memd domain found"
        if permissive_hit is None
        else f"CTS violation: permissive carnot_memd found in {permissive_hit}",
    )

    # 6. Variant compliance check
    if variant == "vanilla":
        gms_bloat = []
        for bloat in ("PrebuiltGmsCore", "Velvet"):
            cands = [f"{root}/{bloat}/{bloat}.apk" for root in apk_search_roots]
            hit = find_first_existing(staging_dir, cands)
            if hit is not None:
                gms_bloat.append(str(hit.relative_to(staging_dir)))
        report.add(
            "variant_vanilla_clean",
            len(gms_bloat) == 0,
            "Vanilla image free of stock GMS/Velvet bloat"
            if not gms_bloat
            else f"Unexpected GMS bloat in vanilla image: {', '.join(gms_bloat)}",
        )
    elif variant == "microg":
        microg_prop = props.get("ro.carnot.microg.enabled")
        gmscore_hit = find_first_existing(
            staging_dir, [f"{root}/GmsCore/GmsCore.apk" for root in apk_search_roots]
        )
        ok = (microg_prop == "true") or (gmscore_hit is not None)
        report.add(
            "variant_microg",
            ok,
            f"microG variant active (prop={microg_prop!r}, apk={'yes' if gmscore_hit else 'no'})"
            if ok
            else "microG variant selected but neither ro.carnot.microg.enabled=true nor GmsCore.apk found",
        )

    # 7. Optional image header & EROFS SELinux xattr check
    if image_path is not None:
        img_ok, img_detail = inspect_image_file(image_path)
        report.add("system_image_file", img_ok, img_detail)
        if img_ok:
            xattr_res = verify_erofs_memd_xattr(image_path)
            if xattr_res is not None:
                report.add("erofs_memd_selinux_xattr", xattr_res[0], xattr_res[1])

    return report


def check_balanced_delimiters(text: str) -> Tuple[bool, str]:
    """Validate balanced braces/brackets/quotes in Android.bp while ignoring // and /* comments."""
    i = 0
    n = len(text)
    stack: List[str] = []
    pairs = {"{": "}", "[": "]", "(": ")"}
    closing = set(pairs.values())
    in_str = False
    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if in_str:
            if ch == "\\" and i + 1 < n:
                i += 2
                continue
            if ch == '"':
                in_str = False
            i += 1
            continue
        if ch == "/" and nxt == "/":
            nl = text.find("\n", i)
            i = n if nl == -1 else nl + 1
            continue
        if ch == "/" and nxt == "*":
            end = text.find("*/", i + 2)
            if end == -1:
                return False, "Unterminated block comment /*"
            i = end + 2
            continue
        if ch == '"':
            in_str = True
            i += 1
            continue
        if ch in pairs:
            stack.append(pairs[ch])
        elif ch in closing:
            if not stack or stack[-1] != ch:
                return False, f"Unexpected closing delimiter {ch!r}"
            stack.pop()
        i += 1
    if in_str:
        return False, "Unterminated string literal"
    if stack:
        return False, f"Unclosed delimiter(s): {''.join(reversed(stack))}"
    return True, "Balanced braces, brackets, and quotes"


def verify_source_overlay(repo_root: Path) -> VerificationReport:
    report = VerificationReport(mode="overlay")
    gsi_dir = repo_root / "packaging" / "gsi"
    vendor_dir = gsi_dir / "vendor_carnot"

    # 1. Android.bp checks
    bp_path = vendor_dir / "Android.bp"
    if not bp_path.is_file():
        report.add("android_bp_exists", False, f"Missing {bp_path}")
    else:
        bp_text = bp_path.read_text(encoding="utf-8")
        bal_ok, bal_msg = check_balanced_delimiters(bp_text)
        report.add("android_bp_syntax", bal_ok, bal_msg)

        no_parent_paths = '"..' not in bp_text
        report.add(
            "android_bp_no_parent_paths",
            no_parent_paths,
            "No illegal '..' relative paths in Android.bp"
            if no_parent_paths
            else "Soong forbids '..' in Android.bp paths",
        )

        required_bp_tokens = [
            "cc_binary",
            'name: "carnot-memd"',
            '"daemons/carnot-memd/carnot_memd.c"',
            '"-Oz"',
            "lto:",
            "prebuilt_etc",
            'name: "carnot-memd.rc"',
            'name: "carnot-debloat.rc"',
            'name: "CarnotLauncher"',
            '"Launcher3QuickStep"',
            '"QuickSearchBox"',
            'name: "CarnotIME"',
            '"LatinIME"',
            'name: "CarnotFiles"',
            'name: "CarnotClock"',
            '"DeskClock"',
            '"Calendar"',
            'name: "CarnotCalc"',
            '"ExactCalculator"',
            'name: "CarnotSystemUI"',
            'name: "CarnotSettings"',
            '"DeviceDiagnostics"',
            'name: "CarnotGallery"',
            '"Gallery2"',
            'name: "CarnotMessages"',
            '"messaging"',
            'name: "CarnotPhone"',
        ]
        missing_tokens = [t for t in required_bp_tokens if t not in bp_text]
        # Verify CTS-critical stock Settings and Dialer are NOT overridden
        overrides_blocks = re.findall(r"overrides\s*:\s*\[([^\]]*)\]", bp_text, re.DOTALL)
        all_overrides = " ".join(overrides_blocks)
        forbidden_overrides = [
            mod for mod in ('"Settings"', '"Dialer"') if mod in all_overrides
        ]
        # Verify prebuilt_etc blocks never use unsupported 'overrides:' property
        prebuilt_blocks = re.findall(r"prebuilt_etc\s*\{([^}]*)\}", bp_text, re.DOTALL)
        bad_prebuilt_override = any("overrides:" in blk for blk in prebuilt_blocks)
        bp_mod_ok = (len(missing_tokens) == 0) and (len(forbidden_overrides) == 0) and (not bad_prebuilt_override)
        report.add(
            "android_bp_modules",
            bp_mod_ok,
            "All required Soong modules, flags, and CTS-safe overrides present"
            if bp_mod_ok
            else f"Android.bp issues: missing={missing_tokens}, forbidden_overrides={forbidden_overrides}, prebuilt_override={bad_prebuilt_override}",
        )

    # 2. SELinux policy checks
    te_path = vendor_dir / "sepolicy" / "carnot_memd.te"
    fc_path = vendor_dir / "sepolicy" / "file_contexts"
    bc_path = vendor_dir / "sepolicy" / "BoardConfigSepolicy.mk"

    if not te_path.is_file():
        report.add("sepolicy_te", False, f"Missing {te_path}")
    else:
        te_text = strip_hash_comments(te_path.read_text(encoding="utf-8"))
        has_permissive = bool(re.search(r"^\s*permissive\b", te_text, re.MULTILINE))
        has_dac_override = bool(re.search(r"\bdac_override\b", te_text))
        req_te = [
            "type carnot_memd",
            "coredomain",
            "mlstrustedsubject",
            "mlstrustedobject",
            "init_daemon_domain(carnot_memd)",
            "sys_nice",
            "sys_ptrace",
            "sys_resource",
            "proc_pressure_mem:file rw_file_perms",
            "sysfs_zram",
            "sysfs_lru_gen_enabled",
            "cgroup_v2",
            "getsched",
            "setsched",
        ]
        missing_te = [t for t in req_te if t not in te_text]
        ok = (not has_permissive) and (not has_dac_override) and (len(missing_te) == 0)
        detail = "Enforcing least-privilege SELinux policy verified"
        if not ok:
            errs = []
            if has_permissive:
                errs.append("permissive statement forbidden for CTS")
            if has_dac_override:
                errs.append("dac_override violates AOSP neverallow")
            if missing_te:
                errs.append(f"missing rules: {', '.join(missing_te)}")
            detail = "; ".join(errs)
        report.add("sepolicy_te", ok, detail)

        # Verify /proc scan dontaudit rules to prevent logd avc denial spam
        has_kernel_dontaudit = bool(
            re.search(r"^\s*dontaudit\s+carnot_memd\s+kernel:dir\s+\{[^}]*search[^}]*\};", te_text, re.MULTILINE)
        )
        has_domain_dontaudit = bool(
            re.search(r"^\s*dontaudit\s+carnot_memd\s+domain:dir\s+\{[^}]*search[^}]*\};", te_text, re.MULTILINE)
        )
        da_ok = has_kernel_dontaudit and has_domain_dontaudit
        report.add(
            "sepolicy_te_dontaudit",
            da_ok,
            "carnot_memd.te suppresses harmless /proc scan avc denials on kernel:dir and domain:dir"
            if da_ok
            else f"Missing dontaudit rules in carnot_memd.te (kernel={has_kernel_dontaudit}, domain={has_domain_dontaudit})",
        )

    if not fc_path.is_file():
        report.add("sepolicy_file_contexts", False, f"Missing {fc_path}")
    else:
        fc_text = fc_path.read_text(encoding="utf-8")
        fc_ok, fc_detail = file_contexts_matches_memd(fc_text)
        report.add("sepolicy_file_contexts", fc_ok, fc_detail)

    if not bc_path.is_file():
        report.add("sepolicy_boardconfig", False, f"Missing {bc_path}")
    else:
        bc_text = bc_path.read_text(encoding="utf-8")
        bc_ok = "SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += vendor/carnot/sepolicy" in bc_text and "erofs" in bc_text
        report.add(
            "sepolicy_boardconfig",
            bc_ok,
            "BoardConfigSepolicy.mk wires SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS and EROFS"
            if bc_ok
            else "BoardConfigSepolicy.mk missing SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS or EROFS",
        )

    # 3. Init rc check
    rc_path = vendor_dir / "etc" / "init" / "carnot-memd.rc"
    if not rc_path.is_file():
        report.add("init_rc", False, f"Missing {rc_path}")
    else:
        rc_text = strip_hash_comments(rc_path.read_text(encoding="utf-8"))
        has_status_path = any(flag in rc_text for flag in REQUIRED_STATUS_PATH_FLAGS)
        has_misc_dir = "mkdir /data/misc/carnot 0755 root system" in rc_text
        has_sys_resource = "SYS_RESOURCE" in rc_text
        rc_ok = (
            "service carnot-memd /system_ext/bin/carnot-memd" in rc_text
            and "class late_start" in rc_text
            and has_status_path
            and has_misc_dir
            and has_sys_resource
            and "DAC_OVERRIDE" not in rc_text
        )
        report.add(
            "init_rc",
            rc_ok,
            "carnot-memd.rc valid, CTS-clean, grants SYS_RESOURCE for PSI epoll, and uses --status-path /data/misc/carnot/status.txt"
            if rc_ok
            else f"Invalid carnot-memd.rc (status_path={has_status_path}, misc_dir={has_misc_dir}, sys_resource={has_sys_resource})",
        )

    # 3b. PID 1 telemetry & logd diet init rc check (carnot-debloat.rc)
    debloat_rc_path = vendor_dir / "carnot-debloat.rc"
    if not debloat_rc_path.is_file():
        report.add("carnot_debloat_rc", False, f"Missing {debloat_rc_path}")
    else:
        db_raw = debloat_rc_path.read_text(encoding="utf-8")
        db_text = strip_hash_comments(db_raw)
        req_db = (
            "property:ro.carnot.trim_telemetry=true",
            "property:sys.boot_completed=1",
            "setprop persist.traced.enable 0",
            "setprop persist.logd.size 65536",
            "stop traced",
            "stop traced_probes",
            "stop statsd",
            "stop incidentd",
            "stop storaged",
        )
        missing_db = [t for t in req_db if t not in db_text]
        stops_logd = bool(re.search(r"^\s*stop\s+logd\b", db_text, re.MULTILINE))
        has_em_dash_db = "\u2014" in db_raw
        db_ok = (len(missing_db) == 0) and (not stops_logd) and (not has_em_dash_db)
        report.add(
            "carnot_debloat_rc",
            db_ok,
            "carnot-debloat.rc trims telemetry daemons and shrinks logd rings to 64 KiB while keeping logd alive"
            if db_ok
            else f"carnot-debloat.rc issues: missing={missing_db}, stops_logd={stops_logd}, em_dash={has_em_dash_db}",
        )

    # 4. Makefiles check (carnot_lowram.mk + treble_arm64_bvN.mk + treble_a64_bvN.mk + AndroidProducts.mk)
    lowram_mk = repo_root / "aosp-patches" / "carnot_lowram.mk"
    if not lowram_mk.is_file():
        report.add("carnot_lowram_mk", False, f"Missing {lowram_mk}")
    else:
        mk_text = lowram_mk.read_text(encoding="utf-8")
        req_mk = [
            "ro.carnot.version=",
            "ro.config.low_ram=true",
            "persist.sys.sf.disable_blurs=1",
            "ro.carnot.scudo.release_interval_ms=250",
            "dalvik.vm.heaptargetutilization=0.78",
            "ro.carnot.compat_scale.factor=0.8",
            "ro.carnot.microg_sigspoof=true",
            "BOARD_SYSTEMIMAGE_FILE_SYSTEM_TYPE := erofs",
            "BOARD_EROFS_COMPRESSOR := lz4hc,9",
            "carnot-memd.rc",
            *REQUIRED_APKS,
        ]
        missing_mk = [t for t in req_mk if t not in mk_text]
        trailing_bs = mk_text.rstrip().endswith("\\")
        dup_rc_copy = "PRODUCT_COPY_FILES" in mk_text and "carnot-memd.rc" in mk_text.split("PRODUCT_COPY_FILES", 1)[1]
        ok = (len(missing_mk) == 0) and (not trailing_bs) and (not dup_rc_copy)
        report.add(
            "carnot_lowram_mk",
            ok,
            "aosp-patches/carnot_lowram.mk synced with Stage 3 packages, props, and EROFS"
            if ok
            else f"Issues in carnot_lowram.mk: missing={missing_mk}, trailing_bs={trailing_bs}, dup_rc_copy={dup_rc_copy}",
        )

    for target_mk in ("treble_arm64_bvN.mk", "treble_a64_bvN.mk"):
        p = vendor_dir / target_mk
        if not p.is_file():
            report.add(f"mk_{target_mk}", False, f"Missing {p}")
            continue
        t = p.read_text(encoding="utf-8")
        ok = (
            "$(call inherit-product, vendor/carnot/carnot_lowram.mk)" in t
            and not t.rstrip().endswith("\\")
            and target_mk.replace(".mk", "") in t
        )
        report.add(
            f"mk_{target_mk}",
            ok,
            f"{target_mk} cleanly inherits vendor/carnot/carnot_lowram.mk"
            if ok
            else f"{target_mk} missing inherit-product or syntax issue",
        )

    # 5. All 6 AOSP patches exist and contain valid diff headers
    missing_patches = []
    bad_patches = []
    for p_name in EXPECTED_PATCHES:
        pp = repo_root / "aosp-patches" / p_name
        if not pp.is_file():
            missing_patches.append(p_name)
        else:
            if "diff --git " not in pp.read_text(encoding="utf-8", errors="replace"):
                bad_patches.append(p_name)
    report.add(
        "aosp_patches_0001_0007",
        not missing_patches and not bad_patches,
        "All 7 AOSP patches (0001..0007) present with valid unified diff headers"
        if not missing_patches and not bad_patches
        else f"missing={missing_patches}, invalid={bad_patches}",
    )

    # 5b. Regression guard for Bug #1: Patch 0001 MUST NOT skip DreamManagerService
    p0001 = repo_root / "aosp-patches" / "0001-frameworks-base-carnot-minimal-system-server.patch"
    if p0001.is_file():
        p0001_text = p0001.read_text(encoding="utf-8", errors="replace")
        diff_lines = [
            ln for ln in p0001_text.splitlines()
            if (ln.startswith("+") or ln.startswith("-"))
            and not ln.startswith("+++")
            and not ln.startswith("---")
        ]
        skips_dream = any(
            ("StartDreamManager" in ln)
            or ("startService(DreamManagerService.class)" in ln)
            or ("skipped DreamManagerService" in ln)
            for ln in diff_lines
        )
        expected_pruned = (
            "startContentCaptureService",
            "startAttentionService",
            "startWearableSensingService",
            "startOnDeviceIntelligenceService",
            "AmbientContextManagerService",
        )
        missing_pruned = [svc for svc in expected_pruned if svc not in p0001_text]
        ok_p0001 = (not skips_dream) and (len(missing_pruned) == 0)
        report.add(
            "patch_0001_keeps_dream_manager",
            ok_p0001,
            "Patch 0001 preserves DreamManagerService while pruning optional ambient/ML services"
            if ok_p0001
            else f"Patch 0001 regression: skips_dream={skips_dream}, missing_pruned={missing_pruned}",
        )

    # 5c. Security guard for Patch 0007: certificate-pinned microG spoofing only (no unrestricted permission)
    p0007 = repo_root / "aosp-patches" / "0007-frameworks-base-carnot-microg-sigspoof.patch"
    if p0007.is_file():
        p0007_text = p0007.read_text(encoding="utf-8", errors="replace")
        req_0007 = (
            "MICROG_REAL_SIGNATURE",
            "MICROG_FAKE_SIGNATURE",
            "com.google.android.gms",
            "com.android.vending",
            "Signature.areExactMatch",
            "isRunningInUserTestHarness()",
            "ro.carnot.microg_sigspoof",
            "GET_SIGNING_CERTIFICATES",
            "hasCertificate(certificate)",
        )
        missing_0007 = [tok for tok in req_0007 if tok not in p0007_text]
        unrestricted_perm = "android.permission.FAKE_PACKAGE_SIGNATURE" in p0007_text
        ok_p0007 = (len(missing_0007) == 0) and (not unrestricted_perm)
        report.add(
            "patch_0007_microg_sigspoof_pinned",
            ok_p0007,
            "Patch 0007 enforces certificate-pinned microG GmsCore/Companion spoofing only"
            if ok_p0007
            else f"Patch 0007 issue: missing={missing_0007}, unrestricted_perm={unrestricted_perm}",
        )

    # 6. Static Framework RRO (CarnotFrameworkOverlay) & carnot.mk check
    rro_dir = vendor_dir / "overlay" / "CarnotFrameworkOverlay"
    rro_bp = rro_dir / "Android.bp"
    rro_manifest = rro_dir / "AndroidManifest.xml"
    rro_config = rro_dir / "res" / "values" / "config.xml"
    rro_colors = rro_dir / "res" / "values" / "colors.xml"
    rro_webview = rro_dir / "res" / "xml" / "config_webview_packages.xml"
    rro_missing = [p.name for p in (rro_bp, rro_manifest, rro_config, rro_colors, rro_webview) if not p.is_file()]
    if rro_missing:
        report.add("framework_rro_overlay", False, f"Missing CarnotFrameworkOverlay files: {', '.join(rro_missing)}")
    else:
        bp_rro_txt = rro_bp.read_text(encoding="utf-8")
        man_txt = rro_manifest.read_text(encoding="utf-8")
        cfg_txt = rro_config.read_text(encoding="utf-8")
        col_txt = rro_colors.read_text(encoding="utf-8")
        wv_txt = rro_webview.read_text(encoding="utf-8")
        rro_bal_ok, _ = check_balanced_delimiters(bp_rro_txt)
        rro_ok = (
            rro_bal_ok
            and "runtime_resource_overlay" in bp_rro_txt
            and 'name: "CarnotFrameworkOverlay"' in bp_rro_txt
            and 'package="org.carnot.overlay.framework"' in man_txt
            and 'android:targetPackage="android"' in man_txt
            and 'android:isStatic="true"' in man_txt
            and "config_dialogCornerRadius" in cfg_txt
            and "config_wallpaperMaxScale" in cfg_txt
            and "system_accent1_500" in col_txt
            and "accent_device_default_dark" in col_txt
            and 'packageName="com.android.webview"' in wv_txt
            and 'availableByDefault="true"' in wv_txt
        )
        report.add(
            "framework_rro_overlay",
            rro_ok,
            "CarnotFrameworkOverlay static RRO (Soong + Manifest + config/colors + WebView provider) verified"
            if rro_ok
            else "CarnotFrameworkOverlay missing required RRO declaration, WebView provider, or keys",
        )

    carnot_mk = vendor_dir / "carnot.mk"
    if not carnot_mk.is_file():
        report.add("mk_carnot_mk", False, f"Missing {carnot_mk}")
    else:
        cmk_txt = carnot_mk.read_text(encoding="utf-8")
        req_cmk = (
            "CarnotSettings",
            "CarnotGallery",
            "CarnotMessages",
            "CarnotPhone",
            "CarnotFrameworkOverlay",
            "carnot-debloat.rc",
        )
        missing_cmk = [t for t in req_cmk if t not in cmk_txt]
        report.add(
            "mk_carnot_mk",
            len(missing_cmk) == 0 and not cmk_txt.rstrip().endswith("\\"),
            "carnot.mk registers all 4 extended Carnot apps, CarnotFrameworkOverlay, and carnot-debloat.rc"
            if not missing_cmk
            else f"carnot.mk missing: {', '.join(missing_cmk)}",
        )

    # 6b. Live 10x tuning script check (system/apply_carnot_10x_live.sh)
    live_sh = repo_root / "system" / "apply_carnot_10x_live.sh"
    if not live_sh.is_file():
        report.add("live_10x_script", False, f"Missing {live_sh}")
    else:
        ltext = live_sh.read_text(encoding="utf-8")
        is_exec = os.access(live_sh, os.X_OK)
        has_em = "\u2014" in ltext
        req_live = (
            "--revert",
            "logcat -G 64K",
            "persist.traced.enable",
            "max_cached_processes 24",
            "cached_apps_freezer enabled",
            "set-webview-implementation com.android.webview",
            "neuralnetworks",
            "carnot-memd",
            "com.android.federatedcompute.services",
            "com.android.ondevicepersonalization.services",
        )
        missing_live = [t for t in req_live if t not in ltext]
        # Verify SAFE_DISABLE_PKGS block never includes protected CTS/microG packages
        m_safe = re.search(r'SAFE_DISABLE_PKGS="([^"]*)"', ltext, re.DOTALL)
        safe_pkgs = set(m_safe.group(1).split()) if m_safe else set()
        protected_hit = [
            p for p in safe_pkgs
            if p in (
                "com.android.settings",
                "com.android.phone",
                "com.android.systemui",
                "com.android.dialer",
                "com.android.webview",
                "com.google.android.gms",
            )
            or p.startswith("com.android.providers.")
        ]
        live_ok = is_exec and (not has_em) and (len(missing_live) == 0) and (len(protected_hit) == 0)
        report.add(
            "live_10x_script",
            live_ok,
            "system/apply_carnot_10x_live.sh executable, reversible, and CTS/microG-safe"
            if live_ok
            else f"apply_carnot_10x_live.sh issues: exec={is_exec}, em_dash={has_em}, missing={missing_live}, protected_hit={protected_hit}",
        )

    # 7. FLASHING.md check (exists + no em dashes)
    flashing_md = gsi_dir / "FLASHING.md"
    if not flashing_md.is_file():
        report.add("flashing_md", False, f"Missing {flashing_md}")
    else:
        ftext = flashing_md.read_text(encoding="utf-8")
        has_em_dash = "\u2014" in ftext
        req_sections = ["Treble Info", "fastboot reboot fastboot", "fastboot flash system", "arm64_bvN", "a64_bvN", "microG"]
        missing_sec = [s for s in req_sections if s not in ftext]
        ok = (not has_em_dash) and (len(missing_sec) == 0)
        report.add(
            "flashing_md",
            ok,
            "FLASHING.md complete and free of em dashes"
            if ok
            else f"FLASHING.md issues: em_dash={has_em_dash}, missing={missing_sec}",
        )

    return report


def _make_fake_elf(arch: str) -> bytes:
    header = bytearray(64)
    header[0:4] = ELF_MAGIC
    header[4] = ELFCLASS64 if arch == "arm64" else ELFCLASS32
    header[5] = 1  # little-endian
    header[6] = 1  # EV_CURRENT
    struct.pack_into("<H", header, 16, 3)  # ET_DYN (PIE)
    struct.pack_into("<H", header, 18, EM_AARCH64 if arch == "arm64" else EM_ARM)
    return bytes(header)


def _make_fake_apk() -> bytes:
    # Minimal valid ZIP local file header magic + padding
    return b"PK\x03\x04" + b"\x14\x00" + (b"\x00" * 64)


def _make_fake_erofs_image(path: Path) -> None:
    buf = bytearray(4096)
    struct.pack_into("<I", buf, 1024, EROFS_SUPER_MAGIC)
    path.write_bytes(bytes(buf))


def _make_fake_sparse_image(path: Path) -> None:
    buf = bytearray(4096)
    struct.pack_into("<I", buf, 0, ANDROID_SPARSE_MAGIC)
    path.write_bytes(bytes(buf))


def _build_synthetic_tree(root: Path, target: str = "treble_arm64_bvN", variant: str = "vanilla") -> None:
    arch = "arm64" if target == "treble_arm64_bvN" else "a64"
    memd_path = root / "system_ext" / "bin" / "carnot-memd"
    memd_path.parent.mkdir(parents=True, exist_ok=True)
    memd_path.write_bytes(_make_fake_elf(arch))
    memd_path.chmod(0o755)

    rc_path = root / "system_ext" / "etc" / "init" / "carnot-memd.rc"
    rc_path.parent.mkdir(parents=True, exist_ok=True)
    rc_path.write_text(
        "on post-fs-data\n"
        "    mkdir /data/misc/carnot 0755 root system\n"
        "    restorecon_recursive /data/misc/carnot\n\n"
        "service carnot-memd /system_ext/bin/carnot-memd --gms-compliant --compute-sched --grace 4 --status-path /data/misc/carnot/status.txt\n"
        "    class late_start\n"
        "    user root\n"
        "    group root system readproc\n"
        "    capabilities SYS_NICE SYS_PTRACE SYS_RESOURCE\n",
        encoding="utf-8",
    )

    debloat_path = root / "system_ext" / "etc" / "init" / "carnot-debloat.rc"
    debloat_path.write_text(
        "on property:sys.boot_completed=1 && property:ro.carnot.trim_telemetry=true\n"
        "    setprop persist.traced.enable 0\n"
        "    setprop persist.logd.size 65536\n"
        "    stop traced\n"
        "    stop traced_probes\n"
        "    stop statsd\n"
        "    stop incidentd\n"
        "    stop storaged\n",
        encoding="utf-8",
    )

    app_partitions = {
        "CarnotLauncher": "system_ext/app",
        "CarnotIME": "system_ext/app",
        "CarnotSystemUI": "system_ext/priv-app",
        "CarnotFiles": "product/app",
        "CarnotClock": "product/app",
        "CarnotCalc": "product/app",
    }
    for app, rel_root in app_partitions.items():
        p = root / rel_root / app / f"{app}.apk"
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(_make_fake_apk())

    prop_lines = [
        "ro.carnot.version=0.7",
        "ro.carnot.codename=Kestrel",
        f"ro.carnot.gsi.target={target}",
        f"ro.carnot.gsi.variant={variant}",
    ] + [f"{k}={v}" for k, v in REQUIRED_PROPS.items()]
    if variant == "microg":
        prop_lines.append("ro.carnot.microg.enabled=true")
        gmscore = root / "product" / "priv-app" / "GmsCore" / "GmsCore.apk"
        gmscore.parent.mkdir(parents=True, exist_ok=True)
        gmscore.write_bytes(_make_fake_apk())

    prop_path = root / "system_ext" / "etc" / "build.prop"
    prop_path.parent.mkdir(parents=True, exist_ok=True)
    prop_path.write_text("\n".join(prop_lines) + "\n", encoding="utf-8")

    fc_path = root / "system_ext" / "etc" / "selinux" / "system_ext_file_contexts"
    fc_path.parent.mkdir(parents=True, exist_ok=True)
    fc_path.write_text(
        "/(system_ext|system/system_ext)/bin/carnot-memd u:object_r:carnot_memd_exec:s0\n"
        "/data/misc/carnot(/.*)? u:object_r:carnot_memd_data_file:s0\n",
        encoding="utf-8",
    )

    cil_path = root / "system_ext" / "etc" / "selinux" / "system_ext_sepolicy.cil"
    cil_path.write_text("(type carnot_memd)\n(type carnot_memd_exec)\n", encoding="utf-8")


def run_self_test() -> int:
    tests: List[Tuple[str, bool, str]] = []

    with tempfile.TemporaryDirectory(prefix="carnot_gsi_selftest_") as tmp:
        tmp_path = Path(tmp)

        # 1. Valid treble_arm64_bvN vanilla + raw EROFS image
        t1 = tmp_path / "arm64_vanilla"
        _build_synthetic_tree(t1, target="treble_arm64_bvN", variant="vanilla")
        img1 = tmp_path / "arm64_erofs.img"
        _make_fake_erofs_image(img1)
        r1 = verify_staging_tree(t1, target="treble_arm64_bvN", variant="vanilla", image_path=img1)
        tests.append(("pass_arm64_vanilla_erofs", r1.ok, f"passed={r1.ok}"))

        # 2. Valid treble_a64_bvN vanilla + Android sparse image
        t2 = tmp_path / "a64_vanilla"
        _build_synthetic_tree(t2, target="treble_a64_bvN", variant="vanilla")
        img2 = tmp_path / "a64_sparse.img"
        _make_fake_sparse_image(img2)
        r2 = verify_staging_tree(t2, target="treble_a64_bvN", variant="vanilla", image_path=img2)
        tests.append(("pass_a64_vanilla_sparse", r2.ok, f"passed={r2.ok}"))

        # 3. Valid treble_arm64_bvN microg
        t3 = tmp_path / "arm64_microg"
        _build_synthetic_tree(t3, target="treble_arm64_bvN", variant="microg")
        r3 = verify_staging_tree(t3, target="treble_arm64_bvN", variant="microg")
        tests.append(("pass_arm64_microg", r3.ok, f"passed={r3.ok}"))

        # 4. Negative: missing carnot-memd binary
        t4 = tmp_path / "neg_missing_memd"
        _build_synthetic_tree(t4)
        (t4 / "system_ext" / "bin" / "carnot-memd").unlink()
        r4 = verify_staging_tree(t4)
        failed4 = {c.name for c in r4.checks if not c.passed}
        tests.append(("neg_missing_memd", (not r4.ok) and "carnot_memd_binary" in failed4, f"failed={sorted(failed4)}"))

        # 5. Negative: wrong ELF arch (ELF64 binary inside a64 target)
        t5 = tmp_path / "neg_wrong_arch"
        _build_synthetic_tree(t5, target="treble_arm64_bvN")
        r5 = verify_staging_tree(t5, target="treble_a64_bvN")
        failed5 = {c.name for c in r5.checks if not c.passed}
        tests.append(("neg_wrong_elf_arch", (not r5.ok) and "carnot_memd_binary" in failed5, f"failed={sorted(failed5)}"))

        # 6. Negative: missing persist.sys.sf.disable_blurs=1
        t6 = tmp_path / "neg_no_blur_prop"
        _build_synthetic_tree(t6)
        p6 = t6 / "system_ext" / "etc" / "build.prop"
        p6.write_text(p6.read_text().replace("persist.sys.sf.disable_blurs=1\n", ""), encoding="utf-8")
        r6 = verify_staging_tree(t6)
        failed6 = {c.name for c in r6.checks if not c.passed}
        tests.append(("neg_missing_blur_prop", (not r6.ok) and "prop_persist.sys.sf.disable_blurs" in failed6, f"failed={sorted(failed6)}"))

        # 7. Negative: wrong ro.config.low_ram
        t7 = tmp_path / "neg_low_ram"
        _build_synthetic_tree(t7)
        p7 = t7 / "system_ext" / "etc" / "build.prop"
        p7.write_text(p7.read_text().replace("ro.config.low_ram=true", "ro.config.low_ram=false"), encoding="utf-8")
        r7 = verify_staging_tree(t7)
        failed7 = {c.name for c in r7.checks if not c.passed}
        tests.append(("neg_low_ram_false", (not r7.ok) and "prop_ro.config.low_ram" in failed7, f"failed={sorted(failed7)}"))

        # 8. Negative: missing CarnotClock.apk
        t8 = tmp_path / "neg_missing_apk"
        _build_synthetic_tree(t8)
        (t8 / "product" / "app" / "CarnotClock" / "CarnotClock.apk").unlink()
        r8 = verify_staging_tree(t8)
        failed8 = {c.name for c in r8.checks if not c.passed}
        tests.append(("neg_missing_clock_apk", (not r8.ok) and "apk_CarnotClock" in failed8, f"failed={sorted(failed8)}"))

        # 9. Negative: corrupt APK bytes
        t9 = tmp_path / "neg_corrupt_apk"
        _build_synthetic_tree(t9)
        (t9 / "system_ext" / "app" / "CarnotIME" / "CarnotIME.apk").write_bytes(b"NOT_A_ZIP_ARCHIVE_DATA!!")
        r9 = verify_staging_tree(t9)
        failed9 = {c.name for c in r9.checks if not c.passed}
        tests.append(("neg_corrupt_apk", (not r9.ok) and "apk_CarnotIME" in failed9, f"failed={sorted(failed9)}"))

        # 10. Negative: missing SELinux file_contexts label
        t10 = tmp_path / "neg_missing_fc"
        _build_synthetic_tree(t10)
        (t10 / "system_ext" / "etc" / "selinux" / "system_ext_file_contexts").write_text("# empty\n", encoding="utf-8")
        r10 = verify_staging_tree(t10)
        failed10 = {c.name for c in r10.checks if not c.passed}
        tests.append(("neg_missing_selinux_fc", (not r10.ok) and "selinux_file_contexts" in failed10, f"failed={sorted(failed10)}"))

        # 11. Negative: permissive carnot_memd in CIL
        t11 = tmp_path / "neg_permissive_cil"
        _build_synthetic_tree(t11)
        (t11 / "system_ext" / "etc" / "selinux" / "system_ext_sepolicy.cil").write_text(
            "(typepermissive carnot_memd)\n", encoding="utf-8"
        )
        r11 = verify_staging_tree(t11)
        failed11 = {c.name for c in r11.checks if not c.passed}
        tests.append(("neg_permissive_selinux", (not r11.ok) and "selinux_enforcing" in failed11, f"failed={sorted(failed11)}"))

        # 12. Negative: stock PrebuiltGmsCore leaked into vanilla variant
        t12 = tmp_path / "neg_vanilla_gms"
        _build_synthetic_tree(t12, variant="vanilla")
        bloat = t12 / "product" / "priv-app" / "PrebuiltGmsCore" / "PrebuiltGmsCore.apk"
        bloat.parent.mkdir(parents=True, exist_ok=True)
        bloat.write_bytes(_make_fake_apk())
        r12 = verify_staging_tree(t12, variant="vanilla")
        failed12 = {c.name for c in r12.checks if not c.passed}
        tests.append(("neg_vanilla_gms_leak", (not r12.ok) and "variant_vanilla_clean" in failed12, f"failed={sorted(failed12)}"))

        # 13. Negative: invalid garbage system.img
        t13 = tmp_path / "neg_bad_img"
        _build_synthetic_tree(t13)
        bad_img = tmp_path / "bad.img"
        bad_img.write_bytes(b"\x00" * 4096)
        r13 = verify_staging_tree(t13, image_path=bad_img)
        failed13 = {c.name for c in r13.checks if not c.passed}
        tests.append(("neg_bad_image_magic", (not r13.ok) and "system_image_file" in failed13, f"failed={sorted(failed13)}"))

        # 14. Negative: bare /system_ext/bin/carnot-memd missing /system/system_ext prefix (Bug #2 guard)
        t14 = tmp_path / "neg_bare_fc"
        _build_synthetic_tree(t14)
        (t14 / "system_ext" / "etc" / "selinux" / "system_ext_file_contexts").write_text(
            "/system_ext/bin/carnot-memd u:object_r:carnot_memd_exec:s0\n", encoding="utf-8"
        )
        r14 = verify_staging_tree(t14)
        failed14 = {c.name for c in r14.checks if not c.passed}
        tests.append(("neg_bare_system_ext_fc", (not r14.ok) and "selinux_file_contexts" in failed14, f"failed={sorted(failed14)}"))

        # 15. Negative: carnot-memd.rc missing --status-path /data/misc/carnot/status.txt (Bug #3 guard)
        t15 = tmp_path / "neg_missing_status_path"
        _build_synthetic_tree(t15)
        rc15 = t15 / "system_ext" / "etc" / "init" / "carnot-memd.rc"
        rc15.write_text(rc15.read_text().replace(" --status-path /data/misc/carnot/status.txt", ""), encoding="utf-8")
        r15 = verify_staging_tree(t15)
        failed15 = {c.name for c in r15.checks if not c.passed}
        tests.append(("neg_missing_status_path_rc", (not r15.ok) and "carnot_memd_rc" in failed15, f"failed={sorted(failed15)}"))

        # 16. EROFS dump.erofs -e xattr parser (good vs regressed system_file label)
        lbl_ok = parse_erofs_xattr_selinux("File: /system/system_ext/bin/carnot-memd\nsecurity.selinux: u:object_r:carnot_memd_exec:s0\n")
        tests.append(("pass_erofs_xattr_parser", lbl_ok == "u:object_r:carnot_memd_exec:s0", f"label={lbl_ok!r}"))
        lbl_bad = parse_erofs_xattr_selinux("File: /system/system_ext/bin/carnot-memd\nsecurity.selinux: u:object_r:system_file:s0\n")
        tests.append(("neg_erofs_xattr_wrong_label", lbl_bad == "u:object_r:system_file:s0" and lbl_bad != "u:object_r:carnot_memd_exec:s0", f"label={lbl_bad!r}"))

        # 17. Negative: missing carnot-debloat.rc
        t17 = tmp_path / "neg_missing_debloat_rc"
        _build_synthetic_tree(t17)
        (t17 / "system_ext" / "etc" / "init" / "carnot-debloat.rc").unlink()
        r17 = verify_staging_tree(t17)
        failed17 = {c.name for c in r17.checks if not c.passed}
        tests.append(("neg_missing_debloat_rc", (not r17.ok) and "carnot_debloat_rc" in failed17, f"failed={sorted(failed17)}"))

        # 18. Negative: carnot-debloat.rc illegally stopping logd
        t18 = tmp_path / "neg_debloat_stops_logd"
        _build_synthetic_tree(t18)
        db18 = t18 / "system_ext" / "etc" / "init" / "carnot-debloat.rc"
        db18.write_text(db18.read_text() + "    stop logd\n", encoding="utf-8")
        r18 = verify_staging_tree(t18)
        failed18 = {c.name for c in r18.checks if not c.passed}
        tests.append(("neg_debloat_stops_logd", (not r18.ok) and "carnot_debloat_rc" in failed18, f"failed={sorted(failed18)}"))

    passed = sum(1 for _, ok, _ in tests if ok)
    print(f"[verify_gsi_image] Self-test suite: {passed}/{len(tests)} passed")
    for name, ok, detail in tests:
        status = "PASS" if ok else "FAIL"
        print(f"  [{status}] {name}: {detail}")
    return 0 if passed == len(tests) else 1


def print_report(report: VerificationReport) -> None:
    passed = sum(1 for c in report.checks if c.passed)
    total = len(report.checks)
    print(f"[verify_gsi_image] mode={report.mode} result={'PASS' if report.ok else 'FAIL'} ({passed}/{total} checks passed)")
    for c in report.checks:
        tag = "PASS" if c.passed else "FAIL"
        print(f"  [{tag}] {c.name}: {c.detail}")


def main() -> int:
    parser = argparse.ArgumentParser(description="CarnotOS Kestrel Treble GSI Verifier")
    parser.add_argument("--staging-dir", type=Path, help="Built AOSP product staging dir (e.g. out/target/product/<dev>)")
    parser.add_argument("--image", type=Path, help="Optional built system.img path to inspect header magic")
    parser.add_argument("--target", default="treble_arm64_bvN", choices=["treble_arm64_bvN", "treble_a64_bvN"])
    parser.add_argument("--variant", default="vanilla", choices=["vanilla", "microg"])
    parser.add_argument("--check-overlay", type=Path, help="Validate repository GSI overlay, SELinux, makefiles, and patches")
    parser.add_argument("--self-test", action="store_true", help="Run built-in unit tests against synthetic staging trees")
    parser.add_argument("--json", type=Path, dest="json_out", help="Optional path to write JSON verification report")
    args = parser.parse_args()

    if args.self_test:
        return run_self_test()

    if args.check_overlay is not None:
        report = verify_source_overlay(args.check_overlay.resolve())
    elif args.staging_dir is not None:
        report = verify_staging_tree(
            args.staging_dir.resolve(),
            target=args.target,
            variant=args.variant,
            image_path=args.image.resolve() if args.image else None,
        )
    elif args.image is not None:
        report = VerificationReport(mode="image", target=args.target, variant=args.variant)
        img_path = args.image.resolve()
        img_ok, img_detail = inspect_image_file(img_path)
        report.add("system_image_file", img_ok, img_detail)
        if img_ok:
            xattr_res = verify_erofs_memd_xattr(img_path)
            if xattr_res is not None:
                report.add("erofs_memd_selinux_xattr", xattr_res[0], xattr_res[1])
    else:
        parser.error("Provide one of --staging-dir, --image, --check-overlay, or --self-test")
        return 2

    print_report(report)
    if args.json_out is not None:
        args.json_out.parent.mkdir(parents=True, exist_ok=True)
        args.json_out.write_text(json.dumps(report.to_dict(), indent=2) + "\n", encoding="utf-8")

    return 0 if report.ok else 1


if __name__ == "__main__":
    sys.exit(main())
