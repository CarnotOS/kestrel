# CarnotOS Kestrel - Project Treble ARM64 GSI Product Definition (treble_arm64_bvN)
# Target devices: 64-bit ARM64 smartphones (typically 3 GB to 8 GB RAM, A/B System-as-Root).

CARNOT_VARIANT ?= vanilla

ifneq ($(wildcard device/phh/treble/treble_arm64_bvN.mk),)
$(call inherit-product, device/phh/treble/treble_arm64_bvN.mk)
PRODUCT_NAME := carnot_treble_arm64_bvN
else ifneq ($(wildcard $(SRC_TARGET_DIR)/product/treble_arm64_bvN.mk),)
$(call inherit-product, $(SRC_TARGET_DIR)/product/treble_arm64_bvN.mk)
PRODUCT_NAME := treble_arm64_bvN
else
$(call inherit-product, $(SRC_TARGET_DIR)/product/aosp_arm64.mk)
PRODUCT_NAME := treble_arm64_bvN
endif

# Inherit full CarnotOS Kestrel Stage 3 low-RAM, Scudo, ART CMC, CompatScale, and EROFS profile
$(call inherit-product, vendor/carnot/carnot_lowram.mk)

# Inherit extended Material-free Carnot app suite & static Framework RRO
$(call inherit-product, vendor/carnot/carnot.mk)

# Optional microG compatibility variant (CARNOT_VARIANT=microg)
ifeq ($(CARNOT_VARIANT),microg)
$(call inherit-product, vendor/carnot/microg/microg.mk)
endif

PRODUCT_DEVICE := tdgsi_arm64_ab
PRODUCT_BRAND := CarnotOS
PRODUCT_MANUFACTURER := CarnotOS
PRODUCT_MODEL := CarnotOS Kestrel ARM64 GSI

PRODUCT_SYSTEM_EXT_PROPERTIES += \
    ro.carnot.gsi.target=treble_arm64_bvN \
    ro.carnot.gsi.arch=arm64 \
    ro.carnot.gsi.variant=$(CARNOT_VARIANT) \
    ro.carnot.profile=arm64_standard
