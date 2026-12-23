# CarnotOS Kestrel - Opt-In microG Compatibility Overlay (CARNOT_VARIANT=microg)
# Provides lightweight (~15-25 MB PSS) FCM push notifications, Maps, and location APIs
# without the 213 MB+ idle DRAM footprint of stock Google Play Services.
#
# When vendor/partner_gms or vendor/microg prebuilts are synced by build_gsi.sh --variant=microg,
# this makefile pulls in the microG GmsCore / GsfProxy / FakeStore modules automatically.

PRODUCT_SYSTEM_EXT_PROPERTIES += \
    ro.carnot.microg.enabled=true \
    ro.carnot.memd.gms_compliant=true

ifneq ($(wildcard vendor/microg/microg.mk),)
$(call inherit-product, vendor/microg/microg.mk)
else ifneq ($(wildcard vendor/partner_gms/products/gms.mk),)
$(call inherit-product, vendor/partner_gms/products/gms.mk)
else
PRODUCT_PACKAGES += \
    GmsCore \
    GsfProxy \
    FakeStore
endif
