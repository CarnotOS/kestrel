#!/usr/bin/env python3
"""
Non-destructive Android Emulator `super` dynamic-partition repacker for CarnotOS
Project Treble GSIs (treble_arm64_bvN / treble_a64_bvN).

How it works:
  1. Never modifies the Android SDK system-image directory in place.
  2. Creates an isolated temporary `--sysdir` (e.g. /tmp/carnot-emulator-sysdir)
     with symlinks to all read-only stock ranchu files, optional symlink of
     `kernel-ranchu` to a custom kernel `Image`, and a copy-on-write clone of
     stock `system.img` (a GPT disk containing `vbmeta` + `super`).
  3. Parses the GPT and Android `liblp` dynamic-partition metadata inside `super`,
     saves `system_dlkm` before writing, streams the raw or `.xz`-compressed
     Treble GSI into `system` at `super + sector 2048`, relocates `system_dlkm`
     right after `system` (1 MiB aligned), keeps stock `vendor` untouched, and
     sets `system_ext` and `product` to 0 extents so FirstStageMount uses the
     GSI's built-in `/system/system_ext` and `/system/product`.
  4. Recomputes exact SHA-256 `tables_checksum` and `header_checksum` across all
     primary and backup `liblp` metadata slots and verifies every partition and
     filesystem magic on read-back.
"""

import argparse
import hashlib
import lzma
import os
import platform
import shutil
import struct
import subprocess
import sys
import tempfile
from pathlib import Path
from typing import Dict, List, Optional, Tuple

SECTOR_SIZE = 512
DEFAULT_ALIGN_SECTORS = 2048  # 1 MiB alignment

GPT_SIGNATURE = b"EFI PART"
LP_GEOMETRY_MAGIC = 0x616C4467
LP_HEADER_MAGIC = 0x414C5030
LP_TARGET_TYPE_LINEAR = 0
LP_GEOMETRY_SIZE = 4096

EROFS_MAGIC = 0xE0F5E1E2
EXT4_MAGIC = 0xEF53


class RepackError(RuntimeError):
    """Raised on invalid input images, layout collisions, or checksum mismatches."""


def sha256_bytes(data: bytes) -> bytes:
    return hashlib.sha256(data).digest()


def align_up(value: int, alignment: int) -> int:
    return ((value + alignment - 1) // alignment) * alignment


def detect_fs_magic(header_bytes: bytes) -> str:
    if len(header_bytes) >= 1028:
        erofs_magic = struct.unpack_from("<I", header_bytes, 1024)[0]
        if erofs_magic == EROFS_MAGIC:
            return "erofs"
    if len(header_bytes) >= 1082:
        ext4_magic = struct.unpack_from("<H", header_bytes, 1080)[0]
        if ext4_magic == EXT4_MAGIC:
            return "ext4"
    return "unknown"


def parse_gpt_super(img_path: Path) -> Tuple[int, int]:
    """Locate the `super` partition in a GPT disk image. Returns (byte_offset, byte_size)."""
    with img_path.open("rb") as f:
        f.seek(SECTOR_SIZE)
        hdr = f.read(92)
        if len(hdr) < 92 or hdr[:8] != GPT_SIGNATURE:
            raise RepackError(f"{img_path}: missing EFI GPT header at LBA 1")
        part_lba, num_parts, part_sz = struct.unpack_from("<QII", hdr, 72)
        if part_sz < 128 or num_parts == 0:
            raise RepackError(f"{img_path}: invalid GPT partition entry table")

        f.seek(part_lba * SECTOR_SIZE)
        for _ in range(num_parts):
            entry = f.read(part_sz)
            if len(entry) < 128:
                break
            if entry[:16] == b"\x00" * 16:
                continue
            start_lba, end_lba = struct.unpack_from("<QQ", entry, 32)
            name = entry[56:128].decode("utf-16le", errors="ignore").rstrip("\x00")
            if name == "super":
                return start_lba * SECTOR_SIZE, (end_lba - start_lba + 1) * SECTOR_SIZE
    raise RepackError(f"{img_path}: no GPT partition named 'super' found")


def parse_lp_geometry(f, super_off: int) -> Dict[str, int]:
    """Read and validate LpMetadataGeometry at super + 4096."""
    f.seek(super_off + LP_GEOMETRY_SIZE)
    geom = f.read(52)
    if len(geom) < 52:
        raise RepackError("Truncated LP geometry block")
    magic, struct_size = struct.unpack_from("<II", geom, 0)
    if magic != LP_GEOMETRY_MAGIC:
        raise RepackError(f"Bad LP geometry magic: {hex(magic)} (expected {hex(LP_GEOMETRY_MAGIC)})")
    checksum = geom[8:40]
    geom_zero = bytearray(geom[:struct_size])
    geom_zero[8:40] = b"\x00" * 32
    if sha256_bytes(bytes(geom_zero)) != checksum:
        raise RepackError("LP geometry SHA-256 checksum mismatch")
    metadata_max_size, metadata_slot_count, logical_block_size = struct.unpack_from("<III", geom, 40)
    return {
        "struct_size": struct_size,
        "metadata_max_size": metadata_max_size,
        "metadata_slot_count": metadata_slot_count,
        "logical_block_size": logical_block_size,
    }


def lp_slot_offsets(super_off: int, geom: Dict[str, int]) -> List[int]:
    """Return byte offsets of all primary and backup LP metadata header slots."""
    base = super_off + LP_GEOMETRY_SIZE * 3  # 4 KiB reserved + 4 KiB primary geom + 4 KiB backup geom
    step = geom["metadata_max_size"]
    total_slots = geom["metadata_slot_count"] * 2  # primary slots + backup slots
    return [base + i * step for i in range(total_slots)]


def parse_lp_slot(f, slot_off: int) -> Dict[str, object]:
    """Parse and checksum-verify one LpMetadata slot (header + tables)."""
    f.seek(slot_off)
    hdr_prefix = f.read(12)
    if len(hdr_prefix) < 12:
        raise RepackError(f"Truncated LP header at {slot_off}")
    magic, maj, minv, hdr_size = struct.unpack_from("<IHHI", hdr_prefix, 0)
    if magic != LP_HEADER_MAGIC:
        raise RepackError(f"Bad LP header magic at {slot_off}: {hex(magic)}")
    if hdr_size < 128 or hdr_size > 1024:
        raise RepackError(f"Unexpected LP header_size={hdr_size}")

    f.seek(slot_off)
    hdr = bytearray(f.read(hdr_size))
    hdr_chk = bytes(hdr[12:44])
    tables_size = struct.unpack_from("<I", hdr, 44)[0]
    tables_chk = bytes(hdr[48:80])

    descs = [struct.unpack_from("<III", hdr, 80 + i * 12) for i in range(4)]
    f.seek(slot_off + hdr_size)
    tables = bytearray(f.read(tables_size))
    if len(tables) != tables_size:
        raise RepackError(f"Truncated LP tables at {slot_off}")

    if sha256_bytes(bytes(tables)) != tables_chk:
        raise RepackError(f"LP tables SHA-256 mismatch at slot {slot_off}")
    hdr_zero = bytearray(hdr)
    hdr_zero[12:44] = b"\x00" * 32
    if sha256_bytes(bytes(hdr_zero)) != hdr_chk:
        raise RepackError(f"LP header SHA-256 mismatch at slot {slot_off}")

    part_off, part_cnt, part_sz = descs[0]
    ext_off, ext_cnt, ext_sz = descs[1]
    grp_off, grp_cnt, grp_sz = descs[2]
    bdev_off, bdev_cnt, bdev_sz = descs[3]

    partitions = []
    for i in range(part_cnt):
        raw = tables[part_off + i * part_sz : part_off + (i + 1) * part_sz]
        name = raw[:36].split(b"\x00", 1)[0].decode("ascii", errors="replace")
        attrs, first_ext, num_exts, grp_idx = struct.unpack_from("<IIII", raw, 36)
        partitions.append({
            "index": i,
            "name": name,
            "attrs": attrs,
            "first_ext": first_ext,
            "num_exts": num_exts,
            "group_index": grp_idx,
        })

    extents = []
    for i in range(ext_cnt):
        raw = tables[ext_off + i * ext_sz : ext_off + (i + 1) * ext_sz]
        num_sectors, target_type, target_data, target_source = struct.unpack_from("<QIQI", raw, 0)
        extents.append({
            "index": i,
            "num_sectors": num_sectors,
            "target_type": target_type,
            "target_data": target_data,
            "target_source": target_source,
        })

    groups = []
    for i in range(grp_cnt):
        raw = tables[grp_off + i * grp_sz : grp_off + (i + 1) * grp_sz]
        name = raw[:36].split(b"\x00", 1)[0].decode("ascii", errors="replace")
        flags, max_size = struct.unpack_from("<IQ", raw, 36)
        groups.append({
            "index": i,
            "name": name,
            "flags": flags,
            "maximum_size": max_size,
        })

    block_devices = []
    for i in range(bdev_cnt):
        raw = tables[bdev_off + i * bdev_sz : bdev_off + (i + 1) * bdev_sz]
        first_logical_sector, alignment, alignment_offset, size = struct.unpack_from("<QIIQ", raw, 0)
        part_name = raw[24:60].split(b"\x00", 1)[0].decode("ascii", errors="replace")
        block_devices.append({
            "first_logical_sector": first_logical_sector,
            "alignment": alignment,
            "alignment_offset": alignment_offset,
            "size": size,
            "partition_name": part_name,
        })

    return {
        "major": maj,
        "minor": minv,
        "header_size": hdr_size,
        "header": hdr,
        "tables": tables,
        "descs": descs,
        "partitions": partitions,
        "extents": extents,
        "groups": groups,
        "block_devices": block_devices,
    }


def inspect_gsi_source(gsi_path: Path) -> Tuple[int, str, bool]:
    """Inspect GSI file (raw .img or .img.xz). Returns (raw_size_bytes, fs_type, is_xz)."""
    if not gsi_path.is_file():
        raise RepackError(f"GSI file not found: {gsi_path}")
    with gsi_path.open("rb") as f:
        head = f.read(6)
    is_xz = head == b"\xfd7zXZ\x00"

    if is_xz:
        # Read first 4 KiB to validate filesystem magic, and compute exact decompressed size.
        with lzma.open(gsi_path, "rb") as xf:
            first_block = xf.read(4096)
            fs_type = detect_fs_magic(first_block)
            total = len(first_block)
            while True:
                chunk = xf.read(4 * 1024 * 1024)
                if not chunk:
                    break
                total += len(chunk)
        return total, fs_type, True

    raw_size = gsi_path.stat().st_size
    with gsi_path.open("rb") as f:
        fs_type = detect_fs_magic(f.read(4096))
    return raw_size, fs_type, False


def clone_file_non_destructive(src: Path, dst: Path) -> None:
    """Copy src to dst using APFS CoW on macOS or reflinks on Linux where available."""
    if dst.exists() or dst.is_symlink():
        dst.unlink()
    if platform.system() == "Darwin":
        res = subprocess.run(["cp", "-c", str(src), str(dst)], capture_output=True)
        if res.returncode == 0:
            return
    elif platform.system() == "Linux":
        res = subprocess.run(["cp", "--reflink=auto", str(src), str(dst)], capture_output=True)
        if res.returncode == 0:
            return
    shutil.copyfile(src, dst)


def prepare_sysdir(sdk_sysdir: Path, out_sysdir: Path, kernel_path: Optional[Path], dry_run: bool) -> Path:
    """Create isolated sysdir with symlinks to stock read-only files + cloned system.img."""
    sdk_real = sdk_sysdir.resolve()
    out_real = out_sysdir.resolve()
    if out_real == sdk_real or sdk_real in out_real.parents or out_real in sdk_real.parents:
        raise RepackError(
            f"Refusing unsafe sysdir={out_real}: overlaps SDK system image directory {sdk_real}"
        )

    stock_sysimg = sdk_real / "system.img"
    if not stock_sysimg.is_file():
        raise RepackError(f"Stock system.img not found in {sdk_real}")
    if kernel_path is not None and not kernel_path.is_file():
        raise RepackError(f"Custom kernel Image not found: {kernel_path}")

    out_sysimg = out_real / "system.img"
    if dry_run:
        return stock_sysimg

    out_real.mkdir(parents=True, exist_ok=True)
    for entry in sorted(sdk_real.iterdir()):
        target = out_real / entry.name
        if entry.name == "system.img":
            clone_file_non_destructive(entry, target)
            continue
        if entry.name == "kernel-ranchu" and kernel_path is not None:
            if target.exists() or target.is_symlink():
                target.unlink()
            target.symlink_to(kernel_path.resolve())
            continue
        if target.exists() or target.is_symlink():
            if target.is_dir() and not target.is_symlink():
                shutil.rmtree(target)
            else:
                target.unlink()
        target.symlink_to(entry)

    if kernel_path is not None:
        kr = out_real / "kernel-ranchu"
        if not kr.exists():
            kr.symlink_to(kernel_path.resolve())

    return out_sysimg


def compute_repack_plan(
    sysimg_path: Path,
    gsi_size_bytes: int,
    gsi_fs_type: str,
) -> Dict[str, object]:
    """Compute and validate the new `super` partition layout without modifying disk."""
    if gsi_fs_type not in ("erofs", "ext4"):
        raise RepackError(f"Unsupported or unrecognized GSI filesystem magic: {gsi_fs_type}")

    super_off, super_size = parse_gpt_super(sysimg_path)
    with sysimg_path.open("rb") as f:
        geom = parse_lp_geometry(f, super_off)
        slots = lp_slot_offsets(super_off, geom)
        slot0 = parse_lp_slot(f, slots[0])

    parts_by_name = {p["name"]: p for p in slot0["partitions"]}
    extents = slot0["extents"]
    bdevs = slot0["block_devices"]

    for req in ("system", "vendor"):
        if req not in parts_by_name:
            raise RepackError(f"Stock super missing required partition '{req}'")

    sys_part = parts_by_name["system"]
    if sys_part["num_exts"] < 1:
        raise RepackError("Stock 'system' partition has 0 extents")
    sys_ext = extents[sys_part["first_ext"]]
    first_sector = bdevs[0]["first_logical_sector"] if bdevs else DEFAULT_ALIGN_SECTORS
    align_sectors = (
        max(1, bdevs[0]["alignment"] // SECTOR_SIZE)
        if bdevs and bdevs[0]["alignment"] >= SECTOR_SIZE
        else DEFAULT_ALIGN_SECTORS
    )

    new_sys_start = sys_ext["target_data"]
    if new_sys_start < first_sector:
        new_sys_start = first_sector
    new_sys_sectors = (gsi_size_bytes + SECTOR_SIZE - 1) // SECTOR_SIZE

    dlkm_info = None
    if "system_dlkm" in parts_by_name and parts_by_name["system_dlkm"]["num_exts"] >= 1:
        dp = parts_by_name["system_dlkm"]
        de = extents[dp["first_ext"]]
        new_dlkm_start = align_up(new_sys_start + new_sys_sectors, align_sectors)
        dlkm_info = {
            "part_index": dp["index"],
            "ext_index": dp["first_ext"],
            "old_start": de["target_data"],
            "new_start": new_dlkm_start,
            "num_sectors": de["num_sectors"],
        }
        occupied_end = new_dlkm_start + de["num_sectors"]
    else:
        occupied_end = new_sys_start + new_sys_sectors

    vendor_part = parts_by_name["vendor"]
    vendor_ext = extents[vendor_part["first_ext"]]
    vendor_start = vendor_ext["target_data"]
    vendor_end = vendor_start + vendor_ext["num_sectors"]

    if occupied_end > vendor_start:
        raise RepackError(
            f"GSI + system_dlkm ends at sector {occupied_end}, colliding with vendor at sector {vendor_start} "
            f"(available runway: {(vendor_start - new_sys_start) * SECTOR_SIZE / (1024 * 1024):.1f} MiB)"
        )
    if vendor_end * SECTOR_SIZE > super_size:
        raise RepackError("Vendor extent exceeds super partition size")

    zero_parts = [name for name in ("system_ext", "product") if name in parts_by_name]

    return {
        "super_off": super_off,
        "super_size": super_size,
        "geom": geom,
        "slots": slots,
        "slot0": slot0,
        "gsi_size_bytes": gsi_size_bytes,
        "gsi_fs_type": gsi_fs_type,
        "sys_part_index": sys_part["index"],
        "sys_ext_index": sys_part["first_ext"],
        "sys_start": new_sys_start,
        "sys_sectors": new_sys_sectors,
        "dlkm": dlkm_info,
        "vendor_start": vendor_start,
        "vendor_sectors": vendor_ext["num_sectors"],
        "zero_parts": zero_parts,
        "headroom_mib": (vendor_start - occupied_end) * SECTOR_SIZE / (1024 * 1024),
    }


def apply_repack(sysimg_path: Path, gsi_path: Path, is_xz: bool, plan: Dict[str, object]) -> None:
    """Write GSI into `system`, relocate `system_dlkm`, update all LP metadata slots."""
    super_off = int(plan["super_off"])
    slot0 = plan["slot0"]
    slots = plan["slots"]
    dlkm = plan["dlkm"]

    with sysimg_path.open("r+b") as f:
        # 1. Read system_dlkm payload BEFORE writing system so overlap cannot clobber it.
        dlkm_bytes = None
        if dlkm is not None:
            f.seek(super_off + dlkm["old_start"] * SECTOR_SIZE)
            dlkm_bytes = f.read(dlkm["num_sectors"] * SECTOR_SIZE)
            if len(dlkm_bytes) != dlkm["num_sectors"] * SECTOR_SIZE:
                raise RepackError("Short read while backing up stock system_dlkm")

        # 2. Stream GSI image into system extent (raw or .xz).
        f.seek(super_off + plan["sys_start"] * SECTOR_SIZE)
        written = 0
        opener = (lambda p: lzma.open(p, "rb")) if is_xz else (lambda p: p.open("rb"))
        with opener(gsi_path) as src:
            while True:
                buf = src.read(4 * 1024 * 1024)
                if not buf:
                    break
                f.write(buf)
                written += len(buf)
        if written != plan["gsi_size_bytes"]:
            raise RepackError(f"GSI write mismatch: wrote {written} B, expected {plan['gsi_size_bytes']} B")
        pad = (SECTOR_SIZE - (written % SECTOR_SIZE)) % SECTOR_SIZE
        if pad:
            f.write(b"\x00" * pad)

        # 3. Write relocated system_dlkm cleanly right after system.
        if dlkm is not None and dlkm_bytes is not None:
            f.seek(super_off + dlkm["new_start"] * SECTOR_SIZE)
            f.write(dlkm_bytes)

        # 4. Patch LP partition/extent/group tables in memory.
        hdr = bytearray(slot0["header"])
        tables = bytearray(slot0["tables"])
        part_off, part_cnt, part_sz = slot0["descs"][0]
        ext_off, _, ext_sz = slot0["descs"][1]
        grp_off, grp_cnt, grp_sz = slot0["descs"][2]

        # Update `system` extent (num_sectors, target_type=LINEAR, target_data=sys_start, target_source=0)
        se_pos = ext_off + plan["sys_ext_index"] * ext_sz
        struct.pack_into("<QIQI", tables, se_pos, plan["sys_sectors"], LP_TARGET_TYPE_LINEAR, plan["sys_start"], 0)

        # Update `system_dlkm` extent if present
        if dlkm is not None:
            de_pos = ext_off + dlkm["ext_index"] * ext_sz
            struct.pack_into(
                "<QIQI", tables, de_pos, dlkm["num_sectors"], LP_TARGET_TYPE_LINEAR, dlkm["new_start"], 0
            )

        # Zero out num_extents on system_ext and product so FirstStageMount skips them
        parts_by_name = {p["name"]: p for p in slot0["partitions"]}
        for zname in plan["zero_parts"]:
            p = parts_by_name[zname]
            p_pos = part_off + p["index"] * part_sz
            struct.pack_into("<IIII", tables, p_pos + 36, p["attrs"], p["first_ext"], 0, p["group_index"])

        # Ensure group maximum_size (if non-zero) accommodates active partitions
        group_bytes: Dict[int, int] = {}
        for p in slot0["partitions"]:
            if p["name"] in plan["zero_parts"]:
                continue
            if p["name"] == "system":
                sz_bytes = plan["sys_sectors"] * SECTOR_SIZE
            elif p["name"] == "system_dlkm" and dlkm is not None:
                sz_bytes = dlkm["num_sectors"] * SECTOR_SIZE
            else:
                sz_bytes = sum(
                    slot0["extents"][j]["num_sectors"] * SECTOR_SIZE
                    for j in range(p["first_ext"], p["first_ext"] + p["num_exts"])
                )
            group_bytes[p["group_index"]] = group_bytes.get(p["group_index"], 0) + sz_bytes

        for g in slot0["groups"]:
            req = group_bytes.get(g["index"], 0)
            if g["maximum_size"] != 0 and req > g["maximum_size"]:
                g_pos = grp_off + g["index"] * grp_sz
                struct.pack_into("<Q", tables, g_pos + 40, align_up(req, 1024 * 1024))

        # Recompute SHA-256 tables_checksum and header_checksum
        tables_chk = sha256_bytes(bytes(tables))
        hdr[48:80] = tables_chk
        hdr[12:44] = b"\x00" * 32
        hdr_chk = sha256_bytes(bytes(hdr))
        hdr[12:44] = hdr_chk

        # Write identical verified metadata to ALL primary and backup slots
        for slot_off in slots:
            f.seek(slot_off)
            f.write(hdr)
            f.write(tables)
        f.flush()


def verify_repacked_image(sysimg_path: Path) -> Dict[str, object]:
    """Read-back verification of GPT, all LP metadata slots, and partition FS magics."""
    super_off, _ = parse_gpt_super(sysimg_path)
    with sysimg_path.open("rb") as f:
        geom = parse_lp_geometry(f, super_off)
        slots = lp_slot_offsets(super_off, geom)
        parsed_slots = [parse_lp_slot(f, s) for s in slots]
        slot0 = parsed_slots[0]
        parts_by_name = {p["name"]: p for p in slot0["partitions"]}
        extents = slot0["extents"]

        fs_report = {}
        for pname in ("system", "system_dlkm", "vendor"):
            if pname not in parts_by_name or parts_by_name[pname]["num_exts"] == 0:
                continue
            ext = extents[parts_by_name[pname]["first_ext"]]
            f.seek(super_off + ext["target_data"] * SECTOR_SIZE)
            fs_report[pname] = {
                "start_sector": ext["target_data"],
                "num_sectors": ext["num_sectors"],
                "fs": detect_fs_magic(f.read(4096)),
            }

        zeroed = [
            p["name"] for p in slot0["partitions"] if p["name"] in ("system_ext", "product") and p["num_exts"] == 0
        ]

    if fs_report.get("system", {}).get("fs") not in ("erofs", "ext4"):
        raise RepackError(f"Verified 'system' has unrecognized filesystem: {fs_report.get('system')}")
    if fs_report.get("vendor", {}).get("fs") not in ("erofs", "ext4"):
        raise RepackError(f"Verified 'vendor' has unrecognized filesystem: {fs_report.get('vendor')}")

    return {
        "verified_slots": len(parsed_slots),
        "filesystems": fs_report,
        "zeroed_partitions": zeroed,
    }


def detect_default_sdk_sysdir(sdk_root: Optional[Path]) -> Path:
    candidates = []
    roots = []
    if sdk_root:
        roots.append(sdk_root)
    env_sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if env_sdk:
        roots.append(Path(env_sdk))
    roots.extend([
        Path.home() / "Library" / "Android" / "sdk",
        Path.home() / "Android" / "Sdk",
    ])
    for r in roots:
        for variant in ("google_apis", "default", "google_apis_playstore"):
            p = r / "system-images" / "android-35" / variant / "arm64-v8a"
            candidates.append(p)
            if (p / "system.img").is_file():
                return p
    raise RepackError(
        "Could not auto-detect Android 15 arm64-v8a SDK system image. "
        f"Pass --sdk-sysdir explicitly (checked: {candidates[:3]})"
    )


def run_self_test() -> None:
    """Build a synthetic GPT + super LP disk + synthetic EROFS GSI and test full round-trip."""
    with tempfile.TemporaryDirectory(prefix="carnot-repack-selftest-") as td:
        root = Path(td)
        sdk_dir = root / "sdk_sysdir"
        out_dir = root / "out_sysdir"
        sdk_dir.mkdir()

        # Build a 16 MiB synthetic stock system.img with GPT (`super` at sector 2048..32700)
        disk_sectors = 32768
        super_start_lba = 2048
        super_end_lba = 32700
        super_off = super_start_lba * SECTOR_SIZE
        super_size = (super_end_lba - super_start_lba + 1) * SECTOR_SIZE

        img = bytearray(disk_sectors * SECTOR_SIZE)
        # GPT header at LBA 1
        struct.pack_into("<8sIIIIQQQQ", img, SECTOR_SIZE, GPT_SIGNATURE, 0x00010000, 92, 0, 0, 1, 0, 34, disk_sectors - 34)
        struct.pack_into("<QII", img, SECTOR_SIZE + 72, 2, 128, 128)
        # GPT entry 0: `super`
        ent_off = 2 * SECTOR_SIZE
        img[ent_off : ent_off + 16] = b"\x01" * 16
        struct.pack_into("<QQ", img, ent_off + 32, super_start_lba, super_end_lba)
        name_u16 = "super".encode("utf-16le")
        img[ent_off + 56 : ent_off + 56 + len(name_u16)] = name_u16

        # LP geometry at super + 4096 (and backup at super + 8192)
        geom = bytearray(52)
        struct.pack_into("<II", geom, 0, LP_GEOMETRY_MAGIC, 52)
        struct.pack_into("<III", geom, 40, 65536, 2, 4096)
        geom[8:40] = sha256_bytes(bytes(geom))
        img[super_off + 4096 : super_off + 4096 + 52] = geom
        img[super_off + 8192 : super_off + 8192 + 52] = geom

        # Build synthetic LP tables: system (2048..4096), system_dlkm (4096..4608), system_ext, product, vendor (24576..26624)
        p_specs = [
            ("system", 0, 1, 1),
            ("system_dlkm", 1, 1, 1),
            ("system_ext", 2, 1, 1),
            ("product", 3, 1, 1),
            ("vendor", 4, 1, 1),
        ]
        e_specs = [
            (2048, 0, 2048, 0),
            (512, 0, 4096, 0),
            (2048, 0, 6144, 0),
            (4096, 0, 8192, 0),
            (2048, 0, 24576, 0),
        ]
        tables = bytearray()
        for name, fext, nexts, gidx in p_specs:
            p = bytearray(52)
            nb = name.encode("ascii")
            p[: len(nb)] = nb
            struct.pack_into("<IIII", p, 36, 1, fext, nexts, gidx)
            tables.extend(p)
        ext_off = len(tables)
        for nsect, ttype, tdata, tsrc in e_specs:
            tables.extend(struct.pack("<QIQI", nsect, ttype, tdata, tsrc))
        grp_off = len(tables)
        for gname, max_sz in (("default", 0), ("main", 12 * 1024 * 1024)):
            g = bytearray(48)
            gb = gname.encode("ascii")
            g[: len(gb)] = gb
            struct.pack_into("<IQ", g, 36, 0, max_sz)
            tables.extend(g)
        bdev_off = len(tables)
        bd = bytearray(64)
        struct.pack_into("<QIIQ", bd, 0, 2048, 1024 * 1024, 0, super_size)
        bd[24:29] = b"super"
        tables.extend(bd)

        hdr = bytearray(128)
        struct.pack_into("<IHHI", hdr, 0, LP_HEADER_MAGIC, 10, 0, 128)
        struct.pack_into("<I", hdr, 44, len(tables))
        hdr[48:80] = sha256_bytes(bytes(tables))
        struct.pack_into("<III", hdr, 80, 0, len(p_specs), 52)
        struct.pack_into("<III", hdr, 92, ext_off, len(e_specs), 24)
        struct.pack_into("<III", hdr, 104, grp_off, 2, 48)
        struct.pack_into("<III", hdr, 116, bdev_off, 1, 64)
        hdr[12:44] = sha256_bytes(bytes(hdr))

        for s_idx in range(4):
            off = super_off + 4096 * 3 + s_idx * 65536
            img[off : off + 128] = hdr
            img[off + 128 : off + 128 + len(tables)] = tables

        # Stamp EROFS magic on stock system_dlkm (with unique sentinel) and ext4 magic on stock vendor
        dlkm_off = super_off + 4096 * SECTOR_SIZE
        struct.pack_into("<I", img, dlkm_off + 1024, EROFS_MAGIC)
        img[dlkm_off + 2048 : dlkm_off + 2060] = b"DLKM_SENTINL"
        vendor_off = super_off + 24576 * SECTOR_SIZE
        struct.pack_into("<H", img, vendor_off + 1080, EXT4_MAGIC)
        img[vendor_off + 2048 : vendor_off + 2060] = b"VEND_SENTINL"

        stock_sysimg = sdk_dir / "system.img"
        stock_sysimg.write_bytes(bytes(img))
        (sdk_dir / "ramdisk.img").write_bytes(b"FAKE_RAMDISK")
        (sdk_dir / "kernel-ranchu").write_bytes(b"STOCK_KERNEL")
        stock_sha = hashlib.sha256(stock_sysimg.read_bytes()).hexdigest()

        # Build a 3 MiB (larger than stock 1 MiB system!) synthetic EROFS GSI compressed with .xz
        gsi_raw = bytearray(3 * 1024 * 1024)
        struct.pack_into("<I", gsi_raw, 1024, EROFS_MAGIC)
        gsi_raw[2048:2064] = b"CARNOT_GSI_HELLO"
        gsi_xz = root / "carnot-test.img.xz"
        with lzma.open(gsi_xz, "wb") as xf:
            xf.write(gsi_raw)

        custom_kernel = root / "Image"
        custom_kernel.write_bytes(b"CARNOT_CUSTOM_KERNEL")

        # 1. Non-destructive safety check: refuse writing inside sdk_dir
        try:
            prepare_sysdir(sdk_dir, sdk_dir, custom_kernel, dry_run=False)
            raise AssertionError("Expected overlap guard to fail")
        except RepackError:
            pass

        # 2. Full repack + verify
        raw_sz, fs_type, is_xz = inspect_gsi_source(gsi_xz)
        assert raw_sz == len(gsi_raw) and fs_type == "erofs" and is_xz is True
        out_sysimg = prepare_sysdir(sdk_dir, out_dir, custom_kernel, dry_run=False)
        plan = compute_repack_plan(out_sysimg, raw_sz, fs_type)
        apply_repack(out_sysimg, gsi_xz, is_xz, plan)
        ver = verify_repacked_image(out_sysimg)

        assert ver["verified_slots"] == 4
        assert ver["filesystems"]["system"]["fs"] == "erofs"
        assert ver["filesystems"]["system_dlkm"]["fs"] == "erofs"
        assert ver["filesystems"]["vendor"]["fs"] == "ext4"
        assert set(ver["zeroed_partitions"]) == {"system_ext", "product"}
        assert (out_dir / "kernel-ranchu").resolve() == custom_kernel.resolve()
        assert (out_dir / "ramdisk.img").is_symlink()

        # Confirm relocated system_dlkm sentinel & untouched vendor sentinel & untouched SDK stock system.img
        with out_sysimg.open("rb") as f:
            f.seek(super_off + ver["filesystems"]["system"]["start_sector"] * SECTOR_SIZE + 2048)
            assert f.read(16) == b"CARNOT_GSI_HELLO"
            f.seek(super_off + ver["filesystems"]["system_dlkm"]["start_sector"] * SECTOR_SIZE + 2048)
            assert f.read(12) == b"DLKM_SENTINL"
            f.seek(super_off + ver["filesystems"]["vendor"]["start_sector"] * SECTOR_SIZE + 2048)
            assert f.read(12) == b"VEND_SENTINL"
        assert hashlib.sha256(stock_sysimg.read_bytes()).hexdigest() == stock_sha
        print("[repack_super_gsi] SELF-TEST PASS (GPT + 4 LP slots + EROFS .xz + system_dlkm relocation + SDK untouched)")


def main() -> int:
    ap = argparse.ArgumentParser(
        description="Non-destructively repack an Android Emulator super image with a CarnotOS Treble GSI."
    )
    ap.add_argument("--gsi", type=Path, help="Path to CarnotOS Treble GSI (.img or .img.xz)")
    ap.add_argument("--kernel", type=Path, default=None, help="Optional custom ARM64 kernel Image")
    ap.add_argument("--sdk", type=Path, default=None, help="Android SDK root (used to locate stock system image)")
    ap.add_argument("--sdk-sysdir", type=Path, default=None, help="Explicit stock SDK system-image directory (read-only)")
    ap.add_argument(
        "--sysdir",
        type=Path,
        default=Path("/tmp/carnot-emulator-sysdir"),
        help="Output temporary emulator sysdir (default: /tmp/carnot-emulator-sysdir)",
    )
    ap.add_argument("--dry-run", action="store_true", help="Inspect stock super + GSI and print layout plan without writing")
    ap.add_argument("--verify-only", action="store_true", help="Verify an existing --sysdir/system.img without modifying")
    ap.add_argument("--self-test", action="store_true", help="Run synthetic unit self-test and exit")
    args = ap.parse_args()

    try:
        if args.self_test:
            run_self_test()
            return 0

        if args.verify_only:
            target_img = args.sysdir / "system.img"
            ver = verify_repacked_image(target_img)
            print(f"[repack_super_gsi] VERIFY OK: {target_img}")
            print(f"  LP metadata slots verified : {ver['verified_slots']}")
            print(f"  Zeroed partitions          : {', '.join(ver['zeroed_partitions']) or 'none'}")
            for pname, info in ver["filesystems"].items():
                mib = info["num_sectors"] * SECTOR_SIZE / (1024 * 1024)
                print(f"  {pname:<12s} : sector {info['start_sector']:>8d}  {info['num_sectors']:>8d} sectors ({mib:6.1f} MiB)  fs={info['fs']}")
            return 0

        if args.gsi is None:
            ap.error("--gsi is required unless --verify-only or --self-test is specified")

        sdk_sysdir = args.sdk_sysdir if args.sdk_sysdir is not None else detect_default_sdk_sysdir(args.sdk)
        raw_size, fs_type, is_xz = inspect_gsi_source(args.gsi)
        target_sysimg = prepare_sysdir(sdk_sysdir, args.sysdir, args.kernel, dry_run=args.dry_run)
        plan = compute_repack_plan(target_sysimg, raw_size, fs_type)

        print(f"[repack_super_gsi] Stock SDK sysdir : {sdk_sysdir.resolve()} (read-only)")
        print(f"[repack_super_gsi] Output sysdir    : {args.sysdir.resolve()}")
        print(f"[repack_super_gsi] GSI source       : {args.gsi} ({raw_size / (1024 * 1024):.1f} MiB raw, fs={fs_type}, xz={is_xz})")
        if args.kernel:
            print(f"[repack_super_gsi] Custom kernel    : {args.kernel.resolve()}")
        print(
            f"[repack_super_gsi] Layout plan      : system@{plan['sys_start']} ({plan['sys_sectors']} sectors), "
            + (
                f"system_dlkm@{plan['dlkm']['new_start']} ({plan['dlkm']['num_sectors']} sectors), "
                if plan["dlkm"]
                else ""
            )
            + f"vendor@{plan['vendor_start']} ({plan['vendor_sectors']} sectors), "
            + f"zeroed={','.join(plan['zero_parts'])}, headroom={plan['headroom_mib']:.1f} MiB"
        )

        if args.dry_run:
            print("[repack_super_gsi] DRY-RUN OK (no files written; stock SDK untouched)")
            return 0

        apply_repack(target_sysimg, args.gsi, is_xz, plan)
        ver = verify_repacked_image(target_sysimg)
        print(
            f"[repack_super_gsi] REPACK + VERIFY OK: {ver['verified_slots']} LP slots valid, "
            f"system={ver['filesystems']['system']['fs']}, vendor={ver['filesystems']['vendor']['fs']}"
        )
        return 0
    except RepackError as exc:
        print(f"[repack_super_gsi] ERROR: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
