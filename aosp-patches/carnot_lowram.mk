# CarnotOS 1.4 "Kestrel" - AOSP Product Configuration Overlay (10x Low-RAM / Play-Store Compliant)
# Include from your device or Project Treble GSI product makefile:
#   $(call inherit-product, vendor/carnot/carnot_lowram.mk)
#
# Property Precedence Architecture (Android 15 PropertyLoadBootDefaults):
#   - Read-only (ro.*) properties are write-once; placing them in PRODUCT_SYSTEM_EXT_PROPERTIES
#     ensures CarnotOS defaults win before /vendor/build.prop is loaded.
#   - Mutable properties (dalvik.vm.*, persist.*, debug.*, pm.dexopt.*) are overwritten by later
#     partitions; placing them in PRODUCT_PRODUCT_PROPERTIES (/product/etc/build.prop, loaded LAST
#     after /vendor/build.prop) prevents stock vendor.img (e.g. 0.75 / 192m / traced=1 / 2M logd)
#     from overriding CarnotOS 10x memory and telemetry cuts, with zero post_process_props conflicts
#     against treble_a64_bvN.mk's PRODUCT_SYSTEM_EXT_PROPERTIES overrides.

PRODUCT_BRAND := CarnotOS
PRODUCT_ENABLE_UFFD_GC := true

# Target-aware heap and dex2oat sizing (96m/192m/1-thread on 2 GB Go a64; 128m/256m/2-thread on arm64).
# Check both TARGET_PRODUCT (set globally by AOSP lunch before inherit-product) and PRODUCT_NAME.
CARNOT_IS_A64 := $(findstring a64,$(TARGET_PRODUCT) $(PRODUCT_NAME))
CARNOT_HEAP_GROWTH_LIMIT := $(if $(CARNOT_IS_A64),96m,128m)
CARNOT_HEAP_SIZE := $(if $(CARNOT_IS_A64),192m,256m)
CARNOT_DEX2OAT_THREADS := $(if $(CARNOT_IS_A64),1,2)

PRODUCT_SYSTEM_EXT_PROPERTIES += \
    ro.carnot.version=1.4 \
    ro.carnot.codename=Kestrel \
    ro.carnot.minimal_services=true \
    ro.carnot.binder_max_threads=16 \
    ro.carnot.sysui.redirect_shade=true \
    ro.carnot.trim_telemetry=true \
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
    ro.sys.fw.bg_apps_limit=24 \
    ro.statsd.enable=false \
    ro.iorapd.enable=false \
    ro.lmk.use_psi=true \
    ro.lmk.psi_partial_stall_ms=50 \
    ro.lmk.psi_complete_stall_ms=70 \
    ro.surface_flinger.supports_background_blur=0 \
    ro.surface_flinger.use_color_management=false \
    ro.hwui.prime_shader_cache=false \
    ro.dalvik.vm.enable_uffd_gc=true \
    ro.hwui.texture_cache_size?=24 \
    ro.hwui.layer_cache_size?=16 \
    ro.hwui.r_buffer_cache_size=4 \
    ro.hwui.path_cache_size=8 \
    ro.hwui.gradient_cache_size=1 \
    ro.hwui.drop_shadow_cache_size=2 \
    ro.hwui.texture_cache_flushrate=0.4

# Loaded LAST by Android 15 init (after /vendor/build.prop) so vendor dalvik/logd/traced defaults
# never silently clobber CarnotOS CMC heap utilization (0.78), 64 KiB logd rings, or traced=0.
PRODUCT_PRODUCT_PROPERTIES += \
    persist.sys.sf.disable_blurs=1 \
    debug.sf.luma_sampling=0 \
    persist.traced.enable=0 \
    persist.device_config.runtime_native_boot.iorap_readahead_enable=false \
    persist.logd.size=65536 \
    persist.logd.size.main=65536 \
    persist.logd.size.system=65536 \
    persist.logd.size.events=65536 \
    persist.logd.size.crash=65536 \
    dalvik.vm.heapstartsize=6m \
    dalvik.vm.heapgrowthlimit=$(CARNOT_HEAP_GROWTH_LIMIT) \
    dalvik.vm.heapsize=$(CARNOT_HEAP_SIZE) \
    dalvik.vm.heaptargetutilization=0.78 \
    dalvik.vm.heapminfree=512k \
    dalvik.vm.heapmaxfree=4m \
    dalvik.vm.jitmaxsize=2M \
    dalvik.vm.madvise.odexfile.size=1048576 \
    dalvik.vm.madvise.vdexfile.size=1048576 \
    dalvik.vm.dex2oat-threads=$(CARNOT_DEX2OAT_THREADS) \
    dalvik.vm.boot-dex2oat-threads=2 \
    dalvik.vm.dex2oat-resolve-startup-strings=true \
    dalvik.vm.usejitprofiles=true \
    pm.dexopt.first-boot=verify \
    pm.dexopt.install=speed-profile \
    pm.dexopt.bg-dexopt=speed-profile

# Use EROFS compressed read-only partitions for faster eMMC random reads and minimal page cache.
# Note: vendor/carnot/sepolicy/BoardConfigSepolicy.mk mirrors these BOARD_* vars for BoardConfig.mk.
BOARD_SYSTEMIMAGE_FILE_SYSTEM_TYPE := erofs
BOARD_VENDORIMAGE_FILE_SYSTEM_TYPE := erofs
BOARD_PRODUCTIMAGE_FILE_SYSTEM_TYPE := erofs
BOARD_EROFS_COMPRESSOR := lz4hc,9
BOARD_EROFS_PCLUSTER_SIZE := 262144

# Kestrel bare-metal userspace stack (Soong modules in vendor/carnot/Android.bp).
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
