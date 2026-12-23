# Carnot SystemUI (`org.carnot.sysui`)

Ultra-lean, zero-AndroidX, zero-Compose, CPU-rendered (`PixelFormat.RGB_565`, `android:hardwareAccelerated="false"`) Quick Panel, Notification Shade, and AOSP SystemUI replacement blueprint for CarnotOS Kestrel.

## Why Carnot SystemUI Exists

Live Android 15 memory profiling shows stock `com.android.systemui` is the single largest userspace UI consumer on low-RAM phones:

| Metric | Stock Android 15 SystemUI | Carnot SystemUI (`org.carnot.sysui`) |
|---|---:|---:|
| Live View hierarchy | 1,288 Views across 6 ViewRootImpl windows | 19 static Views across 1 ViewRootImpl |
| Render pipeline | Hardware Skia/EGL/Vulkan + blur shaders | Software CPU `RGB_565` (zero GPU context, zero blur) |
| Dependencies | AndroidX, Dagger, Kotlin, Compose, Protobuf | Zero external libraries (pure Android SDK framework) |
| Signed APK size | > 50 MB | <= 24 KB |
| Physical DRAM (`smaps_rollup`) | 113.9 MB PSS (57 MB after ZRAM compaction) | < 12 MB target (~10x smaller than stock) |

## Mode 1: Live Companion on Any Android 10-15 Device

`CarnotSystemUI` works today without flashing a ROM:

1. Build the bare-metal APK (portable on macOS and Linux CI):
   ```bash
   ./apps/carnot-sysui/build.sh
   ```
2. Install and grant live Notification Listener access:
   ```bash
   adb install -r apps/carnot-sysui/build/carnot-sysui.apk
   adb shell cmd notification allow_listener org.carnot.sysui/org.carnot.sysui.CarnotNotificationListener
   ```
3. Launch directly or tap `[Panel]` on the CarnotLauncher header bar:
   ```bash
   adb shell am start -n org.carnot.sysui/.CarnotPanelActivity
   ```

### Features
- **OLED Status Header:** Live time, date, battery percentage + charging indicator, active Wi-Fi/Cellular/Offline transport.
- **carnot-memd v0.6/v0.7 Telemetry Strip:** Real-time free RAM, ZRAM usage, PSI stall pressure, `sysui_dram_kb`, `gms_dram_kb`, own `smaps_rollup` `Pss:`, and foreground boosted thread count.
- **2x3 Quick Settings Grid:** Wi-Fi Settings, Bluetooth Settings, live `-` / `+` Brightness stepper (window preview + system brightness when `WRITE_SETTINGS` is granted), Sound/Ringer mode toggle (DND-safe), Screen Timeout + Battery summary, and one-tap Memory Reclaim / Settings.
- **Zero-Bitmap Notification Shade:** Backed by `CarnotNotificationListener` (`NotificationListenerService`) with tap-to-open app, long-press to dismiss individual clearable notifications, `CLEAR ALL`, and one-tap `GRANT ACCESS` fallback when permission is not yet enabled.
- **Memory Discipline:** Drops transient formatters and hidden list buffers in `onTrimMemory(TRIM_MEMORY_UI_HIDDEN)` and holds zero cached notification `Bitmap`, `Icon`, or `PendingIntent` references.

## Mode 2: AOSP / Project Treble GSI Replacement Blueprint

When building a full CarnotOS AOSP / Project Treble GSI image, `org.carnot.sysui` replaces or pairs with lean SystemUI in two steps:

1. **Include the Soong module (`apps/carnot-sysui/Android.bp`)** in `PRODUCT_SOONG_NAMESPACES` or install the prebuilt APK into `/system_ext/priv-app/CarnotSystemUI/CarnotSystemUI.apk` (see `packaging/gsi/vendor_carnot/Android.bp`).
2. **Stage A (Incremental CTS-safe lean SystemUI):** Keep AOSP `SystemUI` trimmed via `aosp-patches/0003-frameworks-base-carnot-lean-systemui-config.patch` (disabling Doze/AOD, Smartspace, Bubbles, PIP chrome, and wallpaper blur) and ship `CarnotSystemUI` as the fast 19-View Quick Panel + Notification Shade integrated into `CarnotLauncher`.
3. **Stage B (Full `config_systemUIServiceComponent` replacement):** For minimal AOSP/GSI builds targeting 1-2 GB Go-class devices without stock `com.android.systemui`, overlay `frameworks/base/core/res/res/values/config.xml`:
   ```xml
   <resources>
       <string name="config_systemUIServiceComponent" translatable="false">
           org.carnot.sysui/org.carnot.sysui.CarnotSystemUIService
       </string>
   </resources>
   ```
   A privileged `platform`-signed `CarnotSystemUIService` binds `IStatusBarService` in `system_server`, hosts a single 1-line `RGB_565` status strip (`TYPE_STATUS_BAR`) plus `CarnotPanelActivity` for Quick Settings and notifications, eliminating stock SystemUI's 1,288-View hierarchy and 24 MB mapped resource footprint while preserving Android's `NotificationManagerService` and `WindowManagerService` contracts.
