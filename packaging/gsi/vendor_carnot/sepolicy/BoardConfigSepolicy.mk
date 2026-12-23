# CarnotOS Kestrel - BoardConfig SELinux & EROFS Overlay
# Included from TrebleDroid / AOSP BoardConfig.mk by packaging/gsi/build_gsi.sh:
#   -include vendor/carnot/sepolicy/BoardConfigSepolicy.mk

# Ship carnot_memd SELinux policy inside system_ext (part of GSI system.img) so
# Project Treble devices require zero modifications to the vendor partition.
SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += vendor/carnot/sepolicy

# EROFS read-only compressed system image (fast eMMC random reads, tiny page cache)
BOARD_SYSTEMIMAGE_FILE_SYSTEM_TYPE := erofs
BOARD_EROFS_COMPRESSOR := lz4hc,9
BOARD_EROFS_PCLUSTER_SIZE := 262144
