# CarnotOS 0.6 "Kestrel" - AOSP Product Configuration Overlay (Low-RAM / Play-Store Compliant)
# Include from your device or Treble GSI product makefile:
#   $(call inherit-product, vendor/carnot/carnot_lowram.mk)

PRODUCT_BRAND := CarnotOS
PRODUCT_ENABLE_UFFD_GC := true

PRODUCT_PROPERTY_OVERRIDES += \
    ro.carnot.version=0.6 \
    ro.carnot.codename=Kestrel \
    ro.carnot.minimal_services=true \
    ro.carnot.memd.grace=4 \
    ro.carnot.memd.swappiness=160 \
    ro.carnot.memd.ttl_ms=1500 \
    ro.carnot.scudo.release_interval_ms=250 \
    ro.carnot.compat_scale.enabled=true \
    ro.carnot.compat_scale.factor=0.8 \
    ro.carnot.compat_scale.min_short_edge_px=1080 \
    ro.config.low_ram=true \
    ro.lmk.use_psi=true \
    ro.lmk.psi_partial_stall_ms=50 \
    ro.lmk.psi_complete_stall_ms=70 \
    ro.surface_flinger.supports_background_blur=0 \
    persist.sys.sf.disable_blurs=1 \
    ro.dalvik.vm.enable_uffd_gc=true \
    dalvik.vm.heapstartsize=6m \
    dalvik.vm.heapgrowthlimit=128m \
    dalvik.vm.heapsize=256m \
    dalvik.vm.heaptargetutilization=0.78 \
    dalvik.vm.heapminfree=512k \
    dalvik.vm.heapmaxfree=4m \
    dalvik.vm.dex2oat-threads=2 \
    dalvik.vm.boot-dex2oat-threads=2 \
    dalvik.vm.dex2oat-resolve-startup-strings=true \
    dalvik.vm.usejitprofiles=true \
    pm.dexopt.first-boot=verify \
    pm.dexopt.install=speed-profile \
    pm.dexopt.bg-dexopt=speed-profile \
    ro.hwui.texture_cache_size=24 \
    ro.hwui.layer_cache_size=16 \
    ro.hwui.r_buffer_cache_size=4 \
    ro.hwui.path_cache_size=8 \
    ro.hwui.gradient_cache_size=1 \
    ro.hwui.drop_shadow_cache_size=2 \
    ro.hwui.texture_cache_flushrate=0.4

# Use EROFS compressed read-only partitions for faster eMMC random reads & tiny page cache
BOARD_SYSTEMIMAGE_FILE_SYSTEM_TYPE := erofs
BOARD_VENDORIMAGE_FILE_SYSTEM_TYPE := erofs
BOARD_PRODUCTIMAGE_FILE_SYSTEM_TYPE := erofs
BOARD_EROFS_COMPRESSOR := lz4hc,9
BOARD_EROFS_PCLUSTER_SIZE := 262144

# Replace bloated system shell & keyboard with Carnot bare-metal stack
PRODUCT_PACKAGES += \
    carnot-memd \
    CarnotLauncher \
    CarnotIME

# Native init service for carnot-memd v0.6 (--grace 4 --swappiness 160 --ttl-ms 1500)
PRODUCT_COPY_FILES += \
    vendor/carnot/aosp-patches/carnot-memd.rc:$(TARGET_COPY_OUT_SYSTEM_EXT)/etc/init/carnot-memd.rc
