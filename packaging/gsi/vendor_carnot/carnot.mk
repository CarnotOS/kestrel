# CarnotOS Kestrel (v1.4) - Extended Material-Free Core Apps, Static Framework RRO & 10x Diet
# Inherited by treble_arm64_bvN.mk and treble_a64_bvN.mk alongside vendor/carnot/carnot_lowram.mk.
#
# Replaced stock twins suppressed via Soong overrides in vendor/carnot/Android.bp:
#   - Gallery2          (overridden by CarnotGallery)
#   - messaging         (overridden by CarnotMessages)
#   - Calendar          (overridden by CarnotClock)
#   - QuickSearchBox    (overridden by CarnotLauncher)
#   - DeviceDiagnostics (overridden by CarnotSettings)
# Strictly preserved for CTS/microG compliance:
#   - Stock Settings fallback (com.android.settings)
#   - Stock Dialer InCallService (com.android.dialer)
# Mainline APEX Privacy Sandbox services (OnDevicePersonalization, FederatedCompute)
# are silenced via global kill-switch properties below without breaking APEX bootclasspath,
# and vendor neuralnetworks-sample-* HALs are halted post-boot by carnot-debloat.rc.

PRODUCT_PACKAGES += \
    CarnotSettings \
    CarnotGallery \
    CarnotMessages \
    CarnotPhone \
    CarnotFrameworkOverlay \
    carnot-debloat.rc

# Mutable persist.* Privacy Sandbox kill switches placed in PRODUCT_PRODUCT_PROPERTIES
# so /product/etc/build.prop loads LAST after /vendor/build.prop on Android 15.
PRODUCT_PRODUCT_PROPERTIES += \
    persist.device_config.on_device_personalization.global_kill_switch?=true \
    persist.device_config.adservices.global_kill_switch?=true \
    persist.device_config.adservices.adservice_system_service_enabled?=false
