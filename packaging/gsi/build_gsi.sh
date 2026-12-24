#!/usr/bin/env bash
# CarnotOS Kestrel (v0.7) - Reproducible Project Treble GSI Builder
#
# Builds a flashable Android 15 Project Treble Generic System Image (GSI)
# bootable on unlockable budget smartphones via `fastboot flash system`:
#   - treble_arm64_bvN : 64-bit ARM64 phones (3-8 GB RAM)
#   - treble_a64_bvN   : 64-bit kernel + 32-bit binder/userspace (2 GB Go-class phones)
#
# Variants:
#   - vanilla : 100% de-Googled CarnotOS Kestrel (0 MB GMS overhead)
#   - microg  : Opt-in lightweight microG compatibility layer (~15-25 MB PSS)
#
# Host requirements for full AOSP build:
#   Ubuntu 22.04/24.04 x86_64, >= 32 GB RAM, >= 350 GB free SSD.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(cd "${SCRIPT_DIR}/../.." && pwd)"

TARGET="${TARGET:-treble_arm64_bvN}"
VARIANT="${VARIANT:-vanilla}"
AOSP_BRANCH="${AOSP_BRANCH:-android-15.0.0_r26}"
BUILD_TYPE="${BUILD_TYPE:-userdebug}"
WORK_DIR="${WORK_DIR:-$PWD/carnot-gsi-build}"
OUT_DIR="${OUT_DIR:-${REPO_DIR}/dist/gsi}"
SKIP_SYNC="${SKIP_SYNC:-0}"
STAGE_ONLY="${STAGE_ONLY:-0}"

usage() {
    cat <<EOF
Usage: $(basename "$0") [OPTIONS]

Options:
  --target=TARGET         GSI target: treble_arm64_bvN (default) or treble_a64_bvN
  --variant=VARIANT       GSI variant: vanilla (default) or microg
  --aosp-branch=BRANCH    AOSP manifest branch (default: android-15.0.0_r5)
  --build-type=TYPE       Build variant: userdebug (default) or user
  --work-dir=DIR          AOSP build workspace (default: \$PWD/carnot-gsi-build)
  --out-dir=DIR           Output directory for .img.xz and .sha256 (default: dist/gsi)
  --skip-sync             Skip repo init/sync (for incremental rebuilds)
  --stage-only            Stage vendor/carnot overlay and verify patches without syncing AOSP
  -h, --help              Show this help text
EOF
}

while [ $# -gt 0 ]; do
    case "$1" in
        --target=*) TARGET="${1#*=}" ;;
        --target) shift; TARGET="${1:-}" ;;
        --variant=*) VARIANT="${1#*=}" ;;
        --variant) shift; VARIANT="${1:-}" ;;
        --aosp-branch=*) AOSP_BRANCH="${1#*=}" ;;
        --aosp-branch) shift; AOSP_BRANCH="${1:-}" ;;
        --build-type=*) BUILD_TYPE="${1#*=}" ;;
        --build-type) shift; BUILD_TYPE="${1:-}" ;;
        --work-dir=*) WORK_DIR="${1#*=}" ;;
        --work-dir) shift; WORK_DIR="${1:-}" ;;
        --out-dir=*) OUT_DIR="${1#*=}" ;;
        --out-dir) shift; OUT_DIR="${1:-}" ;;
        --skip-sync) SKIP_SYNC=1 ;;
        --stage-only) STAGE_ONLY=1 ;;
        -h|--help) usage; exit 0 ;;
        *)
            echo "[carnot-gsi] ERROR: Unknown option: $1" >&2
            usage >&2
            exit 2
            ;;
    esac
    shift
done

case "${TARGET}" in
    treble_arm64_bvN|treble_a64_bvN) ;;
    *)
        echo "[carnot-gsi] ERROR: Unsupported --target='${TARGET}'. Must be treble_arm64_bvN or treble_a64_bvN." >&2
        exit 2
        ;;
esac

case "${VARIANT}" in
    vanilla|microg) ;;
    *)
        echo "[carnot-gsi] ERROR: Unsupported --variant='${VARIANT}'. Must be vanilla or microg." >&2
        exit 2
        ;;
esac

case "${BUILD_TYPE}" in
    userdebug|user) ;;
    *)
        echo "[carnot-gsi] ERROR: Unsupported --build-type='${BUILD_TYPE}'. Must be userdebug or user." >&2
        exit 2
        ;;
esac

# Patch table: "patch_filename|aosp_subrepo|strip_level"
AOSP_PATCHES=(
    "0001-frameworks-base-carnot-minimal-system-server.patch|frameworks/base|1"
    "0002-frameworks-native-carnot-noblur-surfaceflinger.patch|frameworks/native|1"
    "0003-frameworks-base-carnot-lean-systemui-config.patch|frameworks/base|1"
    "0004-bionic-scudo-aggressive-release.patch|external/scudo|1"
    "0005-art-cmc-lowram-heap-utilization.patch|art|1"
    "0006-frameworks-base-compat-scale-policy.patch|frameworks/base|1"
    "0007-frameworks-base-carnot-microg-sigspoof.patch|frameworks/base|1"
)

# Carnot bare-metal app table: "SoongModuleName|relative_apk_path|relative_build_script"
CARNOT_APPS=(
    "CarnotLauncher|shell/carnot-launcher/build/carnot-launcher.apk|shell/carnot-launcher/build.sh"
    "CarnotIME|shell/carnot-ime/build/carnot-ime.apk|shell/carnot-ime/build.sh"
    "CarnotFiles|apps/carnot-files/build/carnot-files.apk|apps/carnot-files/build.sh"
    "CarnotClock|apps/carnot-clock/build/carnot-clock.apk|apps/carnot-clock/build.sh"
    "CarnotCalc|apps/carnot-calc/build/carnot-calc.apk|apps/carnot-calc/build.sh"
    "CarnotSystemUI|apps/carnot-sysui/build/carnot-sysui.apk|apps/carnot-sysui/build.sh"
    "CarnotSettings|apps/carnot-settings/build/carnot-settings.apk|apps/carnot-settings/build.sh"
    "CarnotGallery|apps/carnot-gallery/build/carnot-gallery.apk|apps/carnot-gallery/build.sh"
    "CarnotMessages|apps/carnot-messages/build/carnot-messages.apk|apps/carnot-messages/build.sh"
    "CarnotPhone|apps/carnot-phone/build/carnot-phone.apk|apps/carnot-phone/build.sh"
)

verify_patch_files_exist() {
    local missing=0
    for entry in "${AOSP_PATCHES[@]}"; do
        IFS='|' read -r patch_file subrepo strip_lvl <<< "${entry}"
        local full_path="${REPO_DIR}/aosp-patches/${patch_file}"
        if [ ! -f "${full_path}" ]; then
            echo "[carnot-gsi] ERROR: Missing patch file: ${full_path}" >&2
            missing=$((missing + 1))
        fi
    done
    if [ "${missing}" -gt 0 ]; then
        exit 1
    fi
    echo "[carnot-gsi] Verified all ${#AOSP_PATCHES[@]} AOSP patches in aosp-patches/."
}

stage_vendor_carnot() {
    local vendor_dst="${WORK_DIR}/vendor/carnot"
    echo "[carnot-gsi] Staging vendor/carnot overlay into ${vendor_dst}..."
    rm -rf "${vendor_dst}"
    mkdir -p "${vendor_dst}/daemons/carnot-memd" "${vendor_dst}/prebuilts/apps"

    cp -R "${SCRIPT_DIR}/vendor_carnot/." "${vendor_dst}/"
    # Exclude local standalone RRO build outputs so Soong compiles CarnotFrameworkOverlay cleanly from source
    rm -rf "${vendor_dst}/overlay/CarnotFrameworkOverlay/build"
    cp "${REPO_DIR}/aosp-patches/carnot_lowram.mk" "${vendor_dst}/carnot_lowram.mk"
    cp "${REPO_DIR}/daemons/carnot-memd/carnot_memd.c" "${vendor_dst}/daemons/carnot-memd/carnot_memd.c"

    local staged_apks=0
    local missing_apks=0
    for entry in "${CARNOT_APPS[@]}"; do
        IFS='|' read -r mod_name apk_rel build_rel <<< "${entry}"
        local apk_src="${REPO_DIR}/${apk_rel}"
        local build_sh="${REPO_DIR}/${build_rel}"
        local apk_dst_dir="${vendor_dst}/prebuilts/apps/${mod_name}"
        mkdir -p "${apk_dst_dir}"

        if [ ! -f "${apk_src}" ] && [ "${STAGE_ONLY}" != "1" ] && [ -x "${build_sh}" ]; then
            echo "[carnot-gsi] Building missing APK for ${mod_name} via ${build_rel}..."
            "${build_sh}"
        fi

        if [ -f "${apk_src}" ]; then
            cp "${apk_src}" "${apk_dst_dir}/${mod_name}.apk"
            staged_apks=$((staged_apks + 1))
        else
            missing_apks=$((missing_apks + 1))
            if [ "${STAGE_ONLY}" = "1" ]; then
                echo "[carnot-gsi] Note (--stage-only): APK not built yet for ${mod_name} (${apk_rel})"
            else
                echo "[carnot-gsi] ERROR: Required APK missing for ${mod_name}: ${apk_src}" >&2
                exit 1
            fi
        fi
    done

    echo "[carnot-gsi] Staged vendor/carnot (${staged_apks}/${#CARNOT_APPS[@]} APKs present, ${missing_apks} pending build)."
}

apply_aosp_patch() {
    local patch_file="$1"
    local subrepo="$2"
    local strip_lvl="$3"
    local full_patch="${REPO_DIR}/aosp-patches/${patch_file}"
    local target_dir="${WORK_DIR}/${subrepo}"

    if [ ! -d "${target_dir}" ]; then
        echo "[carnot-gsi] ERROR: Expected AOSP subrepo directory not found: ${target_dir}" >&2
        return 1
    fi

    echo "[carnot-gsi] Applying ${patch_file} -> ${subrepo} (-p${strip_lvl})..."
    (
        cd "${target_dir}"
        if git apply --reverse --check -p"${strip_lvl}" "${full_patch}" >/dev/null 2>&1; then
            echo "[carnot-gsi]   Already applied: ${patch_file}"
            exit 0
        fi
        if git apply --check -p"${strip_lvl}" "${full_patch}" >/dev/null 2>&1; then
            git apply -p"${strip_lvl}" "${full_patch}"
            echo "[carnot-gsi]   Applied cleanly: ${patch_file}"
            exit 0
        fi
        if git apply --3way -p"${strip_lvl}" "${full_patch}" >/dev/null 2>&1; then
            echo "[carnot-gsi]   Applied via 3-way merge: ${patch_file}"
            exit 0
        fi
        if command -v patch >/dev/null 2>&1 && patch --batch --forward -p"${strip_lvl}" --fuzz=3 < "${full_patch}"; then
            echo "[carnot-gsi]   Applied with fuzz=3: ${patch_file}"
            exit 0
        fi
        echo "[carnot-gsi] ERROR: Failed to apply ${patch_file} in ${subrepo} (rebase needed for ${AOSP_BRANCH})" >&2
        exit 1
    )
}

wire_board_sepolicy() {
    local include_line="-include vendor/carnot/sepolicy/BoardConfigSepolicy.mk"
    local board_candidates=(
        "${WORK_DIR}/device/phh/treble/BoardConfig.mk"
        "${WORK_DIR}/device/phh/treble/board-base.mk"
        "${WORK_DIR}/build/make/target/board/gsi_common.mk"
    )
    local wired=0
    for board_mk in "${board_candidates[@]}"; do
        if [ -f "${board_mk}" ]; then
            if ! grep -Fq "${include_line}" "${board_mk}"; then
                printf '\n# CarnotOS Kestrel SELinux & EROFS board overlay\n%s\n' "${include_line}" >> "${board_mk}"
                echo "[carnot-gsi] Wired BoardConfigSepolicy.mk into ${board_mk}"
            else
                echo "[carnot-gsi] BoardConfigSepolicy.mk already wired into ${board_mk}"
            fi
            wired=1
            break
        fi
    done
    if [ "${wired}" = "0" ]; then
        echo "[carnot-gsi] WARNING: Could not find BoardConfig.mk to auto-wire BoardConfigSepolicy.mk" >&2
    fi
}

detect_lunch_target() {
    local lunch_product="${TARGET}"
    if [ -f "${WORK_DIR}/device/phh/treble/AndroidProducts.mk" ]; then
        lunch_product="carnot_${TARGET}"
    fi

    # Android 14 QPR2+ / Android 15 uses 3-tuple lunch: <product>-<release>-<build_type>
    local rel=""
    for cand in bp1a ap4a ap3a trunk_staging ap2a; do
        if [ -f "${WORK_DIR}/build/release/release_configs/${cand}.textproto" ] || \
           [ -f "${WORK_DIR}/build/release/build_config/${cand}.scl" ] || \
           [ -f "${WORK_DIR}/build/release/build_config/${cand}.textproto" ]; then
            rel="${cand}"
            break
        fi
    done

    if [ -n "${rel}" ]; then
        echo "${lunch_product}-${rel}-${BUILD_TYPE}"
    else
        echo "${lunch_product}-${BUILD_TYPE}"
    fi
}

write_sha256() {
    local file_path="$1"
    local dir_name
    local base_name
    dir_name="$(dirname "${file_path}")"
    base_name="$(basename "${file_path}")"
    (
        cd "${dir_name}"
        if command -v sha256sum >/dev/null 2>&1; then
            sha256sum "${base_name}" > "${base_name}.sha256"
        else
            shasum -a 256 "${base_name}" > "${base_name}.sha256"
        fi
    )
}

echo "[carnot-gsi] Target=${TARGET} | Variant=${VARIANT} | BuildType=${BUILD_TYPE} | AOSP=${AOSP_BRANCH}"
echo "[carnot-gsi] Workspace=${WORK_DIR} | Output=${OUT_DIR}"

verify_patch_files_exist
mkdir -p "${WORK_DIR}" "${OUT_DIR}"

if [ "${STAGE_ONLY}" = "1" ]; then
    stage_vendor_carnot
    echo "[carnot-gsi] --stage-only complete. Overlay staged at ${WORK_DIR}/vendor/carnot"
    exit 0
fi

if [ "$(uname -s)" != "Linux" ]; then
    echo "[carnot-gsi] ERROR: Full AOSP GSI compilation requires a Linux x86_64 host (>= 32 GB RAM, >= 350 GB SSD)." >&2
    echo "  Use --stage-only to test overlay staging locally, or run this script on a Linux builder / GitHub self-hosted runner." >&2
    exit 1
fi

cd "${WORK_DIR}"

# 1. Initialize AOSP + TrebleDroid manifests
if [ "${SKIP_SYNC}" != "1" ]; then
    if [ ! -d ".repo" ]; then
        echo "[carnot-gsi] Initializing AOSP manifest (${AOSP_BRANCH})..."
        repo init -u https://android.googlesource.com/platform/manifest -b "${AOSP_BRANCH}" --depth=1
        mkdir -p .repo/local_manifests
        git clone https://github.com/TrebleDroid/treble_manifest .repo/local_manifests -b android-15.0 --depth=1
        # TrebleDroid/vendor_hardware_overlay migrated default branch from pie -> main
        if [ -f .repo/local_manifests/manifest.xml ]; then
            sed -i 's|name="vendor_hardware_overlay" remote="td" revision="pie"|name="vendor_hardware_overlay" remote="td" revision="main"|g' .repo/local_manifests/manifest.xml
        fi
        if [ "${VARIANT}" = "microg" ]; then
            cat > .repo/local_manifests/carnot_microg.xml <<'XML'
<?xml version="1.0" encoding="UTF-8"?>
<manifest>
  <remote name="microg-github" fetch="https://github.com/" />
  <project path="vendor/partner_gms" name="lineageos4microg/android_prebuilts_prebuiltapks" remote="microg-github" revision="master" depth="1" />
</manifest>
XML
            echo "[carnot-gsi] Added microG local manifest (.repo/local_manifests/carnot_microg.xml)."
        fi
    fi
    echo "[carnot-gsi] Syncing AOSP + TrebleDroid sources..."
    repo sync -c --no-clone-bundle --no-tags --force-sync -j"$(nproc)"
fi

if [ -f "${WORK_DIR}/device/phh/treble/generate.sh" ] && [ ! -f "${WORK_DIR}/device/phh/treble/${TARGET}.mk" ]; then
    echo "[carnot-gsi] Generating TrebleDroid product makefiles via device/phh/treble/generate.sh..."
    (cd "${WORK_DIR}/device/phh/treble" && bash generate.sh)
fi

# 2. Stage CarnotOS vendor overlay, carnot-memd source, and bare-metal APKs
stage_vendor_carnot
wire_board_sepolicy

# 3. Apply all 7 CTS/Play-Store-compliant CarnotOS AOSP patches (0001..0007)
echo "[carnot-gsi] Applying all ${#AOSP_PATCHES[@]} CarnotOS AOSP patches..."
for entry in "${AOSP_PATCHES[@]}"; do
    IFS='|' read -r patch_file subrepo strip_lvl <<< "${entry}"
    apply_aosp_patch "${patch_file}" "${subrepo}" "${strip_lvl}"
done

# 4. Configure AOSP lunch environment and compile systemimage
export CARNOT_VARIANT="${VARIANT}"
LUNCH_TARGET="$(detect_lunch_target)"
echo "[carnot-gsi] Launching build for ${LUNCH_TARGET} (CARNOT_VARIANT=${CARNOT_VARIANT})..."

set +u
# shellcheck disable=SC1091
source build/envsetup.sh
if ! lunch "${LUNCH_TARGET}"; then
    # Fallback to 2-tuple product-variant format if release config tuple is not recognized
    FALLBACK_LUNCH="${LUNCH_TARGET%%-*}-${BUILD_TYPE}"
    echo "[carnot-gsi] Retrying lunch with ${FALLBACK_LUNCH}..."
    lunch "${FALLBACK_LUNCH}"
fi
set -u

m -j"$(nproc)" systemimage

PRODUCT_OUT="${ANDROID_PRODUCT_OUT:-}"
if [ -z "${PRODUCT_OUT}" ] || [ ! -f "${PRODUCT_OUT}/system.img" ]; then
    SYSTEM_IMG="$(find "${WORK_DIR}/out/target/product" -maxdepth 2 -name "system.img" | head -n 1)"
    PRODUCT_OUT="$(dirname "${SYSTEM_IMG}")"
else
    SYSTEM_IMG="${PRODUCT_OUT}/system.img"
fi

if [ ! -f "${SYSTEM_IMG}" ]; then
    echo "[carnot-gsi] ERROR: system.img not found after build!" >&2
    exit 1
fi

# 5. Post-build sanity verification
VERIFY_REPORT="${OUT_DIR}/verify-${TARGET}-${VARIANT}.json"
echo "[carnot-gsi] Verifying built GSI staging tree and system.img..."
python3 "${SCRIPT_DIR}/verify_gsi_image.py" \
    --staging-dir "${PRODUCT_OUT}" \
    --image "${SYSTEM_IMG}" \
    --target "${TARGET}" \
    --variant "${VARIANT}" \
    --json "${VERIFY_REPORT}"

# 6. Compress system.img and write SHA-256 checksum
OUT_XZ="${OUT_DIR}/carnot-kestrel-${TARGET}-${VARIANT}.img.xz"
echo "[carnot-gsi] Compressing ${SYSTEM_IMG} -> ${OUT_XZ}..."
xz -T0 -9 -c "${SYSTEM_IMG}" > "${OUT_XZ}"
write_sha256 "${OUT_XZ}"

ls -lh "${OUT_XZ}" "${OUT_XZ}.sha256"
cat "${OUT_XZ}.sha256"
echo "[carnot-gsi] Build verified and complete! See packaging/gsi/FLASHING.md for flashing instructions:"
echo "  sha256sum -c $(basename "${OUT_XZ}.sha256")"
echo "  unxz $(basename "${OUT_XZ}")"
echo "  fastboot reboot fastboot"
echo "  fastboot flash system carnot-kestrel-${TARGET}-${VARIANT}.img"
echo "  fastboot -w && fastboot reboot"
