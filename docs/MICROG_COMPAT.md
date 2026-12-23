# Opt-In microG Compatibility Layer for CarnotOS Kestrel

## Why Opt-In?
Stock Google Play Services (`com.google.android.gms` + `vending` + `gsf`) consumes **213 MB+ PSS** at idle across 4 to 6 persistent processes on a 2 GB phone.

CarnotOS Kestrel ships completely clean by default (0 MB GMS overhead). For users who rely on push notifications (FCM for WhatsApp, Signal, banking alerts) or apps that check for Google Play Services APIs, **microG** provides an open-source drop-in implementation at roughly **15 to 25 MB PSS** (a ~90% RAM reduction vs stock GMS).

## Supported Integration Paths

### 1. Rooted Phones (Magisk / KernelSU alongside `carnot-kestrel-module.zip`)
1. Flash `carnot-kestrel-module.zip` in Magisk/KernelSU.
2. Flash the official **microG Installer Revived** module (or `minMicroG` minimal build).
3. `carnot-memd` automatically recognizes `com.google.android.gms` (microG's package identity) so FCM push delivery stays reliable while unused background services stay compacted.

### 2. CarnotOS Kestrel Treble GSI (`packaging/gsi/build_gsi.sh`)
Future Kestrel GSI builds include signature-spoofing hooks restricted strictly to the microG GmsCore package (following the LineageOS-for-microG security model) so users can choose between:
- `kestrel-vanilla`: 0 MB GMS footprint
- `kestrel-microg`: ~20 MB FCM + Maps + location compatibility out of the box
