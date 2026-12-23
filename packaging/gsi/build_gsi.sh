#!/usr/bin/env bash
# CarnotOS Kestrel — Reproducible Project Treble GSI Builder (Linux x86_64 Build Host)
#
# Builds a real flashable Android 15 Project Treble Generic System Image (GSI)
# bootable on hundreds of unlockable budget smartphones via `fastboot flash system`:
#   - target arm64_bvN : 64-bit ARM64 phones (3-4 GB RAM)
#   - target a64_bvN   : 64-bit kernel + 32-bit binder/userspace (2 GB Go-class budget phones!)
#
# Host requirements: Ubuntu 22.04/24.04 x86_64, >= 32 GB RAM, >= 350 GB free SSD.
set -euo pipefail

TARGET="${TARGET:-treble_arm64_bvN}"   # or treble_a64_bvN for 2 GB Go-class phones
AOSP_BRANCH="${AOSP_BRANCH:-android-15.0.0_r5}"
WORK_DIR="${WORK_DIR:-$PWD/carnot-gsi-build}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "${SCRIPT_DIR}/../.." && pwd)"

echo "[carnot-gsi] Target=${TARGET} | AOSP=${AOSP_BRANCH} | Workspace=${WORK_DIR}"
mkdir -p "${WORK_DIR}"
cd "${WORK_DIR}"

if [ "$(uname -s)" != "Linux" ]; then
    echo "[carnot-gsi] ERROR: Full AOSP GSI compilation requires a Linux x86_64 host (32 GB RAM, 350 GB SSD)."
    echo "  Run this script on a cloud Linux VM (e.g. Hetzner/GCP/AWS spot) to produce flashable .img.xz images."
    exit 1
fi

# 1. Initialize AOSP + TrebleDroid local manifests
if [ ! -d ".repo" ]; then
    repo init -u https://android.googlesource.com/platform/manifest -b "${AOSP_BRANCH}" --depth=1
    mkdir -p .repo/local_manifests
    git clone https://github.com/TrebleDroid/treble_manifest .repo/local_manifests -b android-15.0 --depth=1 || true
    repo sync -c --no-clone-bundle --no-tags -j"$(nproc)"
fi

# 2. Vendor in CarnotOS Kestrel overlay, daemon, bare-metal shell & IME
mkdir -p vendor/carnot
cp -r "${REPO_DIR}/aosp-patches" vendor/carnot/
cp -r "${REPO_DIR}/daemons/carnot-memd" vendor/carnot/
cp -r "${REPO_DIR}/shell" vendor/carnot/

# 3. Apply surgical CarnotOS AOSP core patches
(cd frameworks/base && git apply --check "${REPO_DIR}/aosp-patches/0001-frameworks-base-carnot-minimal-system-server.patch" && git apply "${REPO_DIR}/aosp-patches/0001-frameworks-base-carnot-minimal-system-server.patch") || echo "[carnot-gsi] Note: rebase SystemServer patch for exact AOSP revision"
(cd frameworks/native && git apply --check "${REPO_DIR}/aosp-patches/0002-frameworks-native-carnot-noblur-surfaceflinger.patch" && git apply "${REPO_DIR}/aosp-patches/0002-frameworks-native-carnot-noblur-surfaceflinger.patch") || echo "[carnot-gsi] Note: rebase SurfaceFlinger patch for exact AOSP revision"

# 4. Build Treble GSI system.img
set +u
source build/envsetup.sh
lunch "${TARGET}-userdebug"
set -u
make -j"$(nproc)" systemimage

OUT_IMG="out/target/product/*/system.img"
xz -T0 -9 -c ${OUT_IMG} > "${WORK_DIR}/carnot-kestrel-${TARGET}.img.xz"
ls -lh "${WORK_DIR}/carnot-kestrel-${TARGET}.img.xz"
echo "[carnot-gsi] Flash on unlocked Treble phone:"
echo "  unxz carnot-kestrel-${TARGET}.img.xz"
echo "  fastboot reboot fastboot"
echo "  fastboot flash system carnot-kestrel-${TARGET}.img"
echo "  fastboot -w && fastboot reboot"
