# CarnotOS Kestrel - Project Treble A64 GSI Product Definition (treble_a64_bvN)
# Target devices: 64-bit kernel with 32-bit binder/userspace (2 GB Go-class budget smartphones).
# 32-bit userspace pointers and compact ART code cut per-process DRAM by ~25% vs arm64.

CARNOT_VARIANT ?= vanilla

ifneq ($(wildcard device/phh/treble/treble_a64_bvN.mk),)
$(call inherit-product, device/phh/treble/treble_a64_bvN.mk)
PRODUCT_NAME := carnot_treble_a64_bvN
else ifneq ($(wildcard $(SRC_TARGET_DIR)/product/treble_a64_bvN.mk),)
$(call inherit-product, $(SRC_TARGET_DIR)/product/treble_a64_bvN.mk)
PRODUCT_NAME := treble_a64_bvN
else
$(call inherit-product, $(SRC_TARGET_DIR)/product/aosp_arm.mk)
PRODUCT_NAME := treble_a64_bvN
endif

# Inherit full CarnotOS Kestrel Stage 3 low-RAM, Scudo, ART CMC, CompatScale, and EROFS profile
$(call inherit-product, vendor/carnot/carnot_lowram.mk)

# Inherit extended Material-free Carnot app suite & static Framework RRO
$(call inherit-product, vendor/carnot/carnot.mk)

# Optional microG compatibility variant (CARNOT_VARIANT=microg)
ifeq ($(CARNOT_VARIANT),microg)
$(call inherit-product, vendor/carnot/microg/microg.mk)
endif

PRODUCT_DEVICE := tdgsi_a64_ab
PRODUCT_BRAND := CarnotOS
PRODUCT_MANUFACTURER := CarnotOS
PRODUCT_MODEL := CarnotOS Kestrel A64 (2GB Go) GSI

# Tighter Dalvik heap and HWUI texture budgets calibrated for 2 GB Go-class phones
PRODUCT_SYSTEM_EXT_PROPERTIES += \
    ro.carnot.gsi.target=treble_a64_bvN \
    ro.carnot.gsi.arch=a64 \
    ro.carnot.gsi.variant=$(CARNOT_VARIANT) \
    ro.carnot.profile=go_2gb \
    dalvik.vm.heapgrowthlimit=96m \
    dalvik.vm.heapsize=192m \
    ro.hwui.texture_cache_size=16 \
    ro.hwui.layer_cache_size=12
