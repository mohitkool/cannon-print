# CleanPrint

Clean, ad-free, tracker-free Android printer app built with open printing standards after auditing the reference APKs with `REA` (`E:\git\rea` @ `6c5adb17e8`).

## Reference Audit Notes
- **`C:\Users\sai\Downloads\nokoprint.apk` (23 MB):** **NOT NokoPrint.** Manifest shows `com.aptoide.android.aptoidegames` (Aptoide Games ad SDK wrapper with `UPDATE_PACKAGES_WITHOUT_USER_ACTION`, `PACKAGE_USAGE_STATS`, `QUERY_ALL_PACKAGES`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, AppLovin, MBridge, InMobi, Unity Ads). Do not install.
- **`C:\Users\sai\Downloads\com.nokoprint_5.28.8.xapk` (67 MB):** Genuine `com.nokoprint` v5.28.8 (`minSdk 32`, `targetSdk 36`), bundling AppLovin, IronSource/LevelPlay, Meta Audience Network, BigoAds, BidMachine, Moloco, PubMatic, Billing, Firebase, `AD_ID`, `ACCESS_ADSERVICES_*`, and `INSTALL_PACKAGES`.
- **CleanPrint strips all ads, billing, analytics, and updater permissions.** Only open printing transports are implemented from scratch:
  - **Wi-Fi / LAN IPP/1.1** (`RFC 8011`, port `631`) with `mDNS`/`NSD` discovery (`_ipp._tcp.`).
  - **Wi-Fi Raw TCP / JetDirect** (port `9100`, `_pdl-datastream._tcp.`).
  - **Bluetooth Classic SPP ESC/POS** (`58 mm` / `80 mm` thermal printers, Floyd-Steinberg dithered raster images + text, auto-prompts enabling Bluetooth).
  - **USB OTG Printer Class (`0x07`)** bulk-OUT transfer.
  - **Android System Print Service** (`PrintManager` / Mopria / OEM plugins).
  - Share sheet (`ACTION_SEND` / `ACTION_VIEW`) for PDF, images, and plain text.

## Build APK
Push to GitHub — `.github/workflows/build-apk.yml` builds and uploads the signed `cleanprint-release-apk` artifact (JDK 17, Gradle 8.7, AGP 8.5.2, Kotlin 1.9.24).
