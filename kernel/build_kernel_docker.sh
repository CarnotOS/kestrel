#!/usr/bin/env bash
# Reproducible native ARM64 Linux kernel build for CarnotOS 0.7 "Kestrel"
#
# Profiles:
#   KERNEL_PROFILE=6.6-emu  (default) - Bootable Android 15 (android15-6.6) GKI + Emulator 37
#   KERNEL_PROFILE=nokmi              - Production non-KMI 10x strip (HZ_100, no DEBUG_FS/FTRACE/KASAN)
#   KERNEL_PROFILE=6.12-scx           - Android 16 / Linux 6.12+ with SCHED_CLASS_EXT eBPF scheduler
#
# Usage:
#   ./kernel/build_kernel_docker.sh
#   KERNEL_PROFILE=nokmi ./kernel/build_kernel_docker.sh
#   KERNEL_PROFILE=6.12-scx ./kernel/build_kernel_docker.sh
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_DIR="${SCRIPT_DIR}/out"
KERNEL_PROFILE="${KERNEL_PROFILE:-6.6-emu}"
KERNEL_REPO="${KERNEL_REPO:-https://android.googlesource.com/kernel/common}"

case "${KERNEL_PROFILE}" in
    6.6-emu)
        KERNEL_BRANCH="${KERNEL_BRANCH:-android15-6.6}"
        FRAGMENT_REL="configs/carnot_arm64_6.6_emu.fragment"
        SRC_DIR="${SCRIPT_DIR}/src/common-6.6"
        ;;
    nokmi)
        KERNEL_BRANCH="${KERNEL_BRANCH:-android15-6.6}"
        FRAGMENT_REL="configs/carnot_arm64_nokmi.fragment"
        SRC_DIR="${SCRIPT_DIR}/src/common-6.6"
        ;;
    6.12-scx)
        KERNEL_BRANCH="${KERNEL_BRANCH:-android16-6.12}"
        FRAGMENT_REL="configs/carnot_arm64_6.12_scx.fragment"
        SRC_DIR="${SCRIPT_DIR}/src/common-6.12"
        ;;
    *)
        echo "[carnot-kernel] ERROR: unsupported KERNEL_PROFILE=${KERNEL_PROFILE} (use 6.6-emu, nokmi, or 6.12-scx)" >&2
        exit 1
        ;;
esac

mkdir -p "${OUT_DIR}" "${SCRIPT_DIR}/src"

if ! docker info >/dev/null 2>&1; then
    echo "[carnot-kernel] ERROR: Docker daemon is not running."
    echo "  Start Docker Desktop / OrbStack / Colima and re-run this script,"
    echo "  or trigger the cloud build via GitHub Actions (.github/workflows/build-kernel.yml)."
    exit 1
fi

if [ ! -d "${SRC_DIR}/.git" ]; then
    echo "[carnot-kernel] Shallow-cloning Android Common Kernel (${KERNEL_BRANCH})..."
    git clone --depth=1 --branch "${KERNEL_BRANCH}" "${KERNEL_REPO}" "${SRC_DIR}"
fi

echo "[carnot-kernel] Applying CarnotOS kernel patches (0001..0004)..."
"${SCRIPT_DIR}/apply_patches.sh" --kernel-dir "${SRC_DIR}"

echo "[carnot-kernel] Building ARM64 kernel (${KERNEL_PROFILE}, ${FRAGMENT_REL})..."
docker run --rm --platform linux/arm64 \
    -v "${SCRIPT_DIR}:/carnot-kernel" \
    -e "FRAGMENT_REL=${FRAGMENT_REL}" \
    -e "KERNEL_PROFILE=${KERNEL_PROFILE}" \
    -w "/carnot-kernel/src/$(basename "${SRC_DIR}")" \
    ubuntu:24.04 \
    bash -lc '
        set -euo pipefail
        export DEBIAN_FRONTEND=noninteractive
        apt-get update -qq && apt-get install -y -qq --no-install-recommends \
            bc bison flex clang lld llvm libelf-dev libssl-dev dwarves zstd lz4 \
            make python3 kmod cpio git ca-certificates openssl rsync >/dev/null
        make ARCH=arm64 LLVM=1 LLVM_IAS=1 O=/carnot-kernel/out gki_defconfig
        ./scripts/kconfig/merge_config.sh -m -O /carnot-kernel/out \
            /carnot-kernel/out/.config \
            "/carnot-kernel/${FRAGMENT_REL}"
        make ARCH=arm64 LLVM=1 LLVM_IAS=1 O=/carnot-kernel/out olddefconfig
        grep -E "^CONFIG_(ZRAM|ZRAM_MULTI_COMP|ZRAM_DEF_COMP_LZ4|CRYPTO_ZSTD|LRU_GEN|PSI|EROFS_FS|CMA|MODVERSIONS|SCHED_CLASS_EXT)=" /carnot-kernel/out/.config
        make ARCH=arm64 LLVM=1 LLVM_IAS=1 O=/carnot-kernel/out -j"$(nproc)" Image Image.gz
        cp /carnot-kernel/out/arch/arm64/boot/Image /carnot-kernel/out/Image
        cp /carnot-kernel/out/arch/arm64/boot/Image.gz /carnot-kernel/out/Image.gz
        cp /carnot-kernel/out/.config /carnot-kernel/out/carnot.config
        ls -lh /carnot-kernel/out/Image /carnot-kernel/out/Image.gz
    '

echo "[carnot-kernel] SUCCESS: Boot with CARNOT_KERNEL=${OUT_DIR}/Image ./bench/launch_sim.sh"
