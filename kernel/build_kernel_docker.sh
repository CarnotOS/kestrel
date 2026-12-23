#!/usr/bin/env bash
# Reproducible native ARM64 Linux kernel build for CarnotOS 0.1 "Kestrel"
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_DIR="${SCRIPT_DIR}/out"
SRC_DIR="${SCRIPT_DIR}/src/common"
KERNEL_BRANCH="${KERNEL_BRANCH:-android15-6.6}"
KERNEL_REPO="${KERNEL_REPO:-https://android.googlesource.com/kernel/common}"

mkdir -p "${OUT_DIR}" "${SCRIPT_DIR}/src"

if ! docker info >/dev/null 2>&1; then
    echo "[carnot-kernel] ERROR: Docker daemon is not running."
    echo "  Start Docker Desktop / OrbStack / Colima and re-run this script."
    exit 1
fi

if [ ! -d "${SRC_DIR}/.git" ]; then
    echo "[carnot-kernel] Shallow-cloning Android Common Kernel (${KERNEL_BRANCH})..."
    git clone --depth=1 --branch "${KERNEL_BRANCH}" "${KERNEL_REPO}" "${SRC_DIR}"
fi

echo "[carnot-kernel] Building ARM64 kernel with carnot_arm64.fragment..."
docker run --rm --platform linux/arm64 \
    -v "${SCRIPT_DIR}:/carnot-kernel" \
    -w /carnot-kernel/src/common \
    debian:bookworm-slim \
    bash -lc '
        set -euo pipefail
        apt-get update -qq && apt-get install -y -qq --no-install-recommends \
            bc bison flex clang lld llvm libelf-dev libssl-dev make python3 kmod cpio git ca-certificates >/dev/null
        make ARCH=arm64 LLVM=1 O=/carnot-kernel/out gki_defconfig
        ./scripts/kconfig/merge_config.sh -m -O /carnot-kernel/out \
            /carnot-kernel/out/.config \
            /carnot-kernel/configs/carnot_arm64.fragment
        make ARCH=arm64 LLVM=1 O=/carnot-kernel/out olddefconfig
        make ARCH=arm64 LLVM=1 O=/carnot-kernel/out -j"$(nproc)" Image
        cp /carnot-kernel/out/arch/arm64/boot/Image /carnot-kernel/out/Image
        ls -lh /carnot-kernel/out/Image
    '

echo "[carnot-kernel] SUCCESS: Boot with CARNOT_KERNEL=${OUT_DIR}/Image ./bench/launch_sim.sh"
