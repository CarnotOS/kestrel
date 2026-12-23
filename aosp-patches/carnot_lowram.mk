# CarnotOS 0.7 "Kestrel" - AOSP Product Configuration Overlay (Low-RAM / Play-Store Compliant)
# Include from your device or Project Treble GSI product makefile:
#   $(call inherit-product, vendor/carnot/carnot_lowram.mk)

PRODUCT_BRAND := CarnotOS
PRODUCT_ENABLE_UFFD_GC := true

PRODUCT_SYSTEM_EXT_PROPERTIES += \
    ro.carnot.version=0.7 \
    ro.carnot.codename=Kestrel \
    ro.carnot.minimal_services=true \
    ro.carnot.memd.grace=4 \
    ro.carnot.memd.swappiness=160 \
    ro.carnot.memd.ttl_ms=1500 \
    ro.carnot.memd.gms_compliant=true \
    ro.carnot.memd.compute_sched=true \
    ro.carnot.scudo.release_interval_ms=250 \
    ro.carnot.compat_scale.enabled=true \
    ro.carnot.compat_scale.factor=0.8 \
    ro.carnot.compat_scale.min_short_edge_px=1080 \
    ro.carnot.microg_sigspoof=true \
    ro.config.low_ram=true \
    ro.lmk.use_psi=true \
    ro.lmk.psi_partial_stall_ms=50 \
    ro.lmk.psi_complete_stall_ms=70 \
    ro.surface_flinger.supports_background_blur=0 \
    persist.sys.sf.disable_blurs=1 \
    ro.dalvik.vm.enable_uffd_gc=true \
    dalvik.vm.heapstartsize=6m \
    dalvik.vm.heapgrowthlimit?=128m \
    dalvik.vm.heapsize?=256m \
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
    ro.hwui.texture_cache_size?=24 \
    ro.hwui.layer_cache_size?=16 \
    ro.hwui.r_buffer_cache_size=4 \
    ro.hwui.path_cache_size=8 \
    ro.hwui.gradient_cache_size=1 \
    ro.hwui.drop_shadow_cache_size=2 \
    ro.hwui.texture_cache_flushrate=0.4

# Use EROFS compressed read-only partitions for faster eMMC random reads and minimal page cache.
# Note: vendor/carnot/sepolicy/BoardConfigSepolicy.mk mirrors these BOARD_* vars for BoardConfig.mk.
BOARD_SYSTEMIMAGE_FILE_SYSTEM_TYPE := erofs
BOARD_VENDORIMAGE_FILE_SYSTEM_TYPE := erofs
BOARD_PRODUCTIMAGE_FILE_SYSTEM_TYPE := erofs
BOARD_EROFS_COMPRESSOR := lz4hc,9
BOARD_EROFS_PCLUSTER_SIZE := 262144

# Kestrel Stage 3 bare-metal userspace stack (Soong modules in vendor/carnot/Android.bp).
# carnot-memd.rc is installed to /system_ext/etc/init/carnot-memd.rc via prebuilt_etc.
PRODUCT_PACKAGES += \
    carnot-memd \
    carnot-memd.rc \
    CarnotLauncher \
    CarnotIME \
    CarnotFiles \
    CarnotClock \
    CarnotCalc \
    CarnotSystemUI
