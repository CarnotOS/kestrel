# CarnotOS Kestrel - AOSP Lunch Product Registration for Project Treble GSIs
# When TrebleDroid (device/phh/treble) is synced, register carnot_treble_* aliases
# so there is never a duplicate PRODUCT_NAME collision with device/phh/treble/*.mk.

ifeq ($(wildcard device/phh/treble/AndroidProducts.mk),)
PRODUCT_MAKEFILES := \
    $(LOCAL_DIR)/treble_arm64_bvN.mk \
    $(LOCAL_DIR)/treble_a64_bvN.mk

COMMON_LUNCH_CHOICES := \
    treble_arm64_bvN-userdebug \
    treble_arm64_bvN-user \
    treble_a64_bvN-userdebug \
    treble_a64_bvN-user
else
PRODUCT_MAKEFILES := \
    carnot_treble_arm64_bvN:$(LOCAL_DIR)/treble_arm64_bvN.mk \
    carnot_treble_a64_bvN:$(LOCAL_DIR)/treble_a64_bvN.mk

COMMON_LUNCH_CHOICES := \
    carnot_treble_arm64_bvN-userdebug \
    carnot_treble_arm64_bvN-user \
    carnot_treble_a64_bvN-userdebug \
    carnot_treble_a64_bvN-user
endif
