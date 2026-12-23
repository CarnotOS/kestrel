# Flashing CarnotOS Kestrel Project Treble GSI

This guide walks through checking Project Treble compatibility, choosing the right CarnotOS Kestrel image (`arm64_bvN` vs `a64_bvN`), unlocking your bootloader, flashing `system.img` via `fastbootd`, and optionally adding microG or minimal GApps Core.

> **Warning:** Unlocking a bootloader and flashing a GSI wipes `/data` (all user photos, apps, and accounts). Back up everything you care about before starting, and keep a copy of your device's stock firmware (`system.img` / `super.img` / `vbmeta.img`) so you can always revert.

---

## 1. Check Project Treble Support with Treble Info

Before downloading anything, install the open-source **Treble Info** app (available on F-Droid and Google Play) on your target phone and record four fields:

1. **Project Treble:** Must say **Supported**.
2. **Architecture:**
   - **ARM64 (64-bit userspace)** -> use `treble_arm64_bvN`.
   - **ARM32 with 64-bit binder (`Binder 64` / `A64`)** -> use `treble_a64_bvN`. This is very common on 2 GB Android Go budget phones (Redmi A1/A2/A3, Nokia C-series, Moto E-series, Unisoc SC9863A, MediaTek Helio A22/G36).
   - Pure 32-bit kernel (`arm_bvN`) devices are not targeted by Kestrel 15.
3. **System-as-Root / Seamless Updates (A/B):** Modern Android 10 to 15 Treble phones use System-as-Root (`b` images, even on single-slot A-only devices shipped with Android 10+). Both CarnotOS GSI targets are `bvN` (`b` = System-as-Root / A/B, `v` = vanilla base, `N` = no baked-in root).
4. **Dynamic Partitions:** Most Android 10+ devices store `system`, `product`, and `vendor` inside a `super` partition, which requires flashing from userspace **`fastbootd`** (`fastboot reboot fastboot`).

---

## 2. Choose Your Target and Variant

| Image Filename | Device Class | Userspace ABI | GMS / Push Layer | Recommended For |
|---|---|---|---|---|
| `carnot-kestrel-treble_arm64_bvN-vanilla.img.xz` | 3 GB to 8 GB ARM64 phones | 64-bit (`arm64-v8a`) | None (0 MB GMS) | Maximum free RAM, F-Droid / Aurora Store users |
| `carnot-kestrel-treble_arm64_bvN-microg.img.xz` | 3 GB to 8 GB ARM64 phones | 64-bit (`arm64-v8a`) | microG (~15 to 25 MB PSS) | WhatsApp/Signal FCM push & Maps without 213 MB stock GMS |
| `carnot-kestrel-treble_a64_bvN-vanilla.img.xz` | 2 GB Go-class budget phones | 32-bit (`armeabi-v7a`, 64-bit binder) | None (0 MB GMS) | Entry-level 2 GB phones needing minimal per-process DRAM |
| `carnot-kestrel-treble_a64_bvN-microg.img.xz` | 2 GB Go-class budget phones | 32-bit (`armeabi-v7a`, 64-bit binder) | microG (~15 to 25 MB PSS) | 2 GB Go phones needing push notifications & banking/Maps APIs |

**Which architecture should I pick?**
- If **Treble Info** says `arm64_bvN` (or `ARM64`), download `treble_arm64_bvN`.
- If **Treble Info** says `a64_bvN` (or `ARM32 (Binder 64)`), download `treble_a64_bvN`. Flashing `arm64_bvN` onto an `a64` vendor will fail to boot because the vendor HALs are 32-bit.

---

## 3. Verify Checksum and Decompress on Your Computer

Install Google's latest Android **Platform Tools** (`adb` and `fastboot`) on Linux, macOS, or Windows, then verify and unpack the downloaded GSI archive:

```bash
# 1. Verify integrity against the published .sha256 file
sha256sum -c carnot-kestrel-treble_arm64_bvN-vanilla.img.xz.sha256
# On macOS:
# shasum -a 256 -c carnot-kestrel-treble_arm64_bvN-vanilla.img.xz.sha256

# 2. Decompress the .img.xz archive to a raw/sparse .img file
unxz -k carnot-kestrel-treble_arm64_bvN-vanilla.img.xz
```

---

## 4. Unlock the Bootloader

1. On your phone, go to **Settings -> About phone** and tap **Build number** 7 times to unlock Developer Options.
2. Go to **Settings -> System -> Developer options** and enable:
   - **OEM unlocking**
   - **USB debugging**
3. Connect the phone via USB and reboot to bootloader:
   ```bash
   adb reboot bootloader
   fastboot devices
   ```
4. Unlock the bootloader (this wipes user data):
   - **Google Pixel, Nokia, Motorola, Generic AOSP / Unisoc:**
     ```bash
     fastboot flashing unlock
     ```
     Confirm on the phone screen using the Volume and Power keys.
   - **Xiaomi / Redmi / Poco:** Use the official Mi Unlock tool (or Xiaomi HyperOS unlock flow) after binding your account under Developer Options -> Mi Unlock status.
   - **Motorola:** Retrieve your unlock key from Motorola's official bootloader portal and run `fastboot oem unlock <KEY>`.
   - **Samsung:** Enable OEM unlocking, boot to Download Mode, and long-press Volume Up to unlock (note: Samsung devices flash via `odin`/`heimdall` or custom recovery rather than `fastboot`).

---

## 5. Flash CarnotOS Kestrel via `fastbootd`

Reboot from the bootloader into userspace **`fastbootd`** so dynamic partitions (`super`) can be resized and flashed cleanly:

```bash
# 1. Enter userspace fastbootd (required for Android 10+ dynamic partitions)
fastboot reboot fastboot
fastboot devices

# 2. (Optional, only if your device rejects system due to low super partition space)
#    On A/B devices, check your active slot (`fastboot getvar current-slot`), e.g. _a:
# fastboot delete-logical-partition product_a

# 3. Flash CarnotOS Kestrel system image
fastboot flash system carnot-kestrel-treble_arm64_bvN-vanilla.img

# 4. (Only if your vendor enforces AVB dm-verity on modified system partitions)
#    Flash stock vbmeta with verification disabled from bootloader mode:
# fastboot reboot bootloader
# fastboot --disable-verity --disable-verification flash vbmeta vbmeta.img

# 5. Wipe userdata (mandatory when switching from stock OEM ROM to GSI) and reboot
fastboot -w
fastboot reboot
```

First boot normally takes 60 to 120 seconds while ART initializes caches.

---

## 6. Verify CarnotOS Kestrel After First Boot

Once the phone reaches Carnot Launcher, enable USB Debugging again and confirm the core CarnotOS stack is active:

```bash
adb shell getprop ro.carnot.version
# Expected: 0.7

adb shell getprop ro.config.low_ram
# Expected: true

adb shell getprop persist.sys.sf.disable_blurs
# Expected: 1

adb shell "pidof carnot-memd && ls -l /system_ext/bin/carnot-memd"
```

What is included out of the box:
- **`carnot-memd`** running automatically at boot under enforcing SELinux (`u:r:carnot_memd:s0`)
- All 6 CTS-compliant AOSP optimizations (pruned `SystemServer`, zero-blur `SurfaceFlinger`, lean `SystemUI`, 250 ms Scudo release, ART CMC 0.78 utilization, transparent 0.8x CompatScale on 1080p+ screens)
- EROFS LZ4HC compressed read-only partitions
- Carnot bare-metal app suite: `CarnotLauncher`, `CarnotIME`, `CarnotFiles`, `CarnotClock`, `CarnotCalc`, and `CarnotSystemUI`

---

## 7. Opting Into microG or Minimal GApps Core

CarnotOS Kestrel defaults to `-vanilla` (0 MB GMS overhead) so 2 GB phones stay fast. If you need push notifications or Play Store access, you have two clean options:

### Option A: microG (Recommended for 2 GB to 3 GB Phones, ~15 to 25 MB PSS)
- **Easiest path:** Flash the pre-built **`-microg`** GSI image (`carnot-kestrel-<target>-microg.img.xz`). Open **microG Settings**, run the Self-Check, enable **Google device registration** and **Cloud Messaging (FCM)**, and install **Aurora Store** for anonymous Play Store app downloads.
- **On a `-vanilla` image with root (Magisk / KernelSU):** Flash the official **microG Installer Revived** module. `carnot-memd` automatically recognizes `com.google.android.gms` to keep FCM push delivery reliable.

### Option B: Minimal GApps Core (Full Google Play Store on 3 GB+ Phones)
If you specifically need official Google Play Store / paid app licensing:
1. Keep stock `CarnotLauncher` and `CarnotIME` (do not install full GApps bundles containing Velvet/Google Search, Wellbeing, or Gboard, which consume 400+ MB idle RAM).
2. Flash a **Core-only** Android 15 GApps package matching your ABI (`arm64` for `treble_arm64_bvN`, `arm` for `treble_a64_bvN`), such as **NikGapps Core** or **MindTheGapps Minimal**, via custom recovery (TWRP / Lineage Recovery) right after flashing `system.img` and before first boot.
3. Because `carnot-memd` ships with `--gms-compliant` enabled by default, it keeps `com.google.android.gms.persistent` alive for push notifications while aggressively compressing idle Play Store (`com.android.vending`) and GMS UI/worker heaps into ZRAM.

---

## 8. Troubleshooting and Hardware Quirks

- **Stuck on OEM boot logo / bootloop:**
  1. Ensure you ran `fastboot -w` (encrypted OEM `/data` cannot be decrypted by a new GSI).
  2. Disable AVB verification with `fastboot --disable-verity --disable-verification flash vbmeta vbmeta.img` using your device's exact stock `vbmeta.img`.
  3. Double-check `arm64_bvN` vs `a64_bvN` in Treble Info.
- **Brightness slider, Bluetooth audio, or VoLTE quirk on a specific OEM vendor:**
  Open **Phh Treble Settings** inside Android Settings (provided by the TrebleDroid base) to toggle device-specific vendor workarounds (e.g., *Force alternative backlight scale*, *Disable A2DP offload*, or *IMS APK*).
- **Returning to stock firmware:**
  Reboot to `fastbootd`, run `fastboot flash system stock_system.img` (or restore your vendor's stock ROM package), then `fastboot -w && fastboot reboot`.
