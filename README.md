# CleanPrint

Clean, ad-free, tracker-free Android printer app built with open printing standards after auditing the reference APKs with `REA` (`E:\git\rea` @ `6c5adb17e8`).

## Reference Audit Notes
- **`C:\Users\sai\Downloads\nokoprint.apk` (23 MB):** **NOT NokoPrint.** Manifest shows `com.aptoide.android.aptoidegames` (Aptoide Games ad SDK wrapper with `UPDATE_PACKAGES_WITHOUT_USER_ACTION`, `PACKAGE_USAGE_STATS`, `QUERY_ALL_PACKAGES`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, AppLovin, MBridge, InMobi, Unity Ads). Do not install.
- **`C:\Users\sai\Downloads\com.nokoprint_5.32.0.xapk` (59.7 MB, SHA-256 `DC631329CD1325BBBCD8080BBF03164C3186F33C80EC1FB8B5F6FBC20BA445F5`):** Genuine latest `com.nokoprint` v5.32.0 (`version_code: 53200`, `minSdk 32`, `targetSdk 36`). Zero Aptoide/disguised adware, zero integrity contradictions, **but** bundles heavy ad/tracking SDKs (`applovin`, `inmobi`, `mbridge`, `moloco`, `pubmatic`, `unity3d`, `vungle`, `tappxinit`, `bidmachine`, `bigoads`, ByteDance Pangle `libapminsight*.so`/`libpglarmor.so`/`libtt_ugen_layout.so`, Huawei/Honor `sec.MDM.v2` & `ACCESS_UDID`, Billing, `CHECK_LICENSE`, `INSTALL_PACKAGES`). Zero proprietary printer `.so` libs in `config.arm64_v8a.apk`.
- **CleanPrint strips all ads, billing, analytics, MDM/UDID, and updater permissions.** Implements open printing standards from scratch:
  - **Wi-Fi / LAN IPP/1.1** (`RFC 8011`, port `631`) with `print-color-mode: monochrome` option and `mDNS`/`NSD` discovery (`_ipp._tcp.`).
  - **Wi-Fi Raw TCP / JetDirect** (port `9100`, `_pdl-datastream._tcp.`).
  - **Bluetooth Classic SPP ESC/POS** (`58 mm` / `80 mm` thermal printers, Floyd-Steinberg dithered raster images + text, auto-prompts enabling Bluetooth).
  - **USB OTG Printer Class (`0x07`)** bulk-OUT transfer.
  - **Web Page Print** (locked-down `WebView` with JS/file/content access disabled, delegates to Android `PrintManager`).
  - **Android System Print Service** (`PrintManager` / Mopria / OEM plugins).
  - Share sheet (`ACTION_SEND` / `ACTION_VIEW`) for PDF, images, and plain text.

## Build APK
Push to GitHub — `.github/workflows/build-apk.yml` builds and uploads the signed `cleanprint-release-apk` artifact (JDK 17, Gradle 8.7, AGP 8.5.2, Kotlin 1.9.24).
