<div align="center">

<h1><img src="docs/images/logo.png" width="64" height="64" alt="WatermarkCamera logo"><br>WatermarkCamera（水印相机）</h1>

**A minimal Android watermark camera for frontline work records**

[![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-7F52FF.svg)](https://kotlinlang.org)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84.svg)](https://developer.android.com)
[![CameraX](https://img.shields.io/badge/Camera-CameraX%201.4-4285F4.svg)](https://developer.android.com/media/camera/camerax)
[![License](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

[中文](README.md) · [English](README_en.md)

**[PRD](docs/PRD.md)** · **[Watermark templates](docs/WATERMARK_TEMPLATES.md)** · **[Architecture](docs/ARCHITECTURE.md)**

</div>

WatermarkCamera is a native Android camera app: open it, shoot, and the photo is saved. Before saving, every photo gets a time, date, and location watermark plus matching EXIF data. It suits security guards, property staff, cleaners, and inspectors who need to keep work records.

No ads, no sign-in, no subscription. Photos stay in the local gallery under `Pictures/水印相机/` and are never uploaded. The UI is available in Simplified Chinese and English (follows the system by default, switchable in Settings; watermark text and addresses switch too), with four font sizes for older users.

## Screens

| Camera | Watermark | Settings | On the photo |
|:---:|:---:|:---:|:---:|
| <img src="pic/拍照界面-EN.webp" width="200" alt="Camera"> | <img src="pic/水印界面-EN.webp" width="200" alt="Watermark styles"> | <img src="pic/设置界面-EN.webp" width="200" alt="Settings"> | <img src="pic/水印效果-EN.webp" width="200" alt="Watermark on the photo"> |

---

## Highlights

* **Open and shoot** — The splash screen moves to the viewfinder in about 1.4 s (tap to skip). The shutter, zoom chips, and latest-photo thumbnail sit within thumb reach.
* **Preview matches the photo** — Live preview and the saved photo share one watermark layout and renderer, scaled by the canvas short edge, so it never overflows in portrait, landscape, or any resolution.
* **Five watermark styles, four aspect ratios** — Classic check-in, big time, work card, info strip, and minimal corner; switch between 1:1, 4:3, 16:9, and full screen at any time.
* **Works in China and abroad** — Coordinates in China get Baidu reverse geocoding. Coordinates abroad skip Baidu and fall back to the system Geocoder, OpenStreetMap Nominatim, offline divisions, and plain coordinates. Losing the network never blocks the shutter.
* **Config-driven styles with a build gate** — Styles are JSON files in `assets/watermark_templates`. They are validated before packaging, and invalid data fails the build.

---

## Get started

**Requirements:** Windows 10+ / macOS / Linux · JDK 17 / 21 · Android SDK Platform 35 · Build-Tools 35.0.0 · `adb` (Platform-Tools) · a device on Android 8.0 or later.

### 1. SDK path and local keys

Copy `local.properties.template` to `local.properties`. Set the SDK path for your OS (skip it if `ANDROID_HOME` is set) and, optionally, a Baidu Maps Open Platform AK:

```properties
# Pick one: uncomment the line for your OS
# Windows: sdk.dir=C:/Users/<user>/AppData/Local/Android/Sdk
# macOS:   sdk.dir=/Users/<user>/Library/Android/sdk
# Linux:   sdk.dir=/home/<user>/Android/Sdk

BAIDU_AK=your-baidu-ak
```

`local.properties` is git-ignored. The build encodes the AK into `BuildConfig` and `KeyCipher` decodes it at runtime, so the plain AK never appears in source. Without an AK the app skips Baidu and uses the other fallbacks.

### 2. Build and test

```powershell
# Windows
.\gradlew.bat testDebugUnitTest           # JVM unit tests (including the template and privacy gates)
.\gradlew.bat assembleDebug               # Debug APK
.\gradlew.bat connectedDebugAndroidTest   # Instrumented tests on a device
```

```bash
# macOS / Linux (run chmod +x gradlew first if you get "Permission denied")
./gradlew testDebugUnitTest
./gradlew assembleDebug
./gradlew connectedDebugAndroidTest
```

Once dependencies have been downloaded, add `--offline` to build from the local cache only. Debug output: `app/build/outputs/apk/debug/app-debug.apk`.

### 3. Signed release (optional)

Copy `keystore.properties.template` to `keystore.properties` and fill in your local signing values (never committed; the env vars `ANDROID_KEYSTORE_PATH` / `ANDROID_KEYSTORE_PASSWORD` / `ANDROID_KEY_ALIAS` / `ANDROID_KEY_PASSWORD` also work), then run:

```bash
./gradlew assembleRelease        # Windows: .\gradlew.bat assembleRelease
```

Release APKs are named `WatermarkCamera_v<version>_<timestamp>.apk` and are shrunk with R8.

### 4. Install and use

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

1. On first launch, allow **Camera** (required) and **Location** (optional; with the permission denied or system location off you can still shoot, and the watermark uses a city-level address estimated from your network IP).
2. Use the top bar to change the aspect ratio and watermark style, and check the watermark in the viewfinder.
3. Tap the large shutter. The photo is saved to `Pictures/水印相机/`.
4. Tap the thumbnail at the bottom left to open the gallery to view, share, or delete. **设置** (Settings) at the top right adjusts font size, watermark position, and date/time display.

---

## Coverage

| Area     | Capability                                                        | Notes                                                                                          |
|:---------|:------------------------------------------------------------------|:-----------------------------------------------------------------------------------------------|
| Capture  | Front / back camera, flash, tap to focus, pinch and slider zoom   | Keeps the sensor's top resolution (no default 1080P downscale); front selfies are mirrored     |
| Frame    | 1:1, 4:3, 16:9, full screen                                       | Preview crop matches the saved photo                                                           |
| Watermark| 5 built-in styles, bottom-left / top-left                         | Date, weekday, and 24-hour clock can be toggled; long addresses wrap                           |
| Location | GMS fused, native GPS / network, IP fallback                      | IP results are for display only and never written as fake EXIF GPS                             |
| Address  | Baidu (China only) → system Geocoder → Nominatim → offline → lat/lng | Follows the app language: Chinese prefers Simplified Chinese (local-language or English abroad); English requests English addresses |
| Saving   | Atomic MediaStore publish, full EXIF                              | Capture time matches the watermark, `Orientation = NORMAL`, WGS-84 GPS only for real fixes     |
| Gallery  | Grouped by date, swipe viewer, multi-select, share, delete        | Delete asks for confirmation; handles Android 10 / 11+ delete permissions                      |
| Settings | Four font sizes, theme, quality, grid lines                      | Font size applies to both the UI and the saved watermark                                       |

---

## Key capabilities

**Camera** — CameraX `Preview` + `ImageCapture`. `ViewPort` uses the display rotation, so landscape shots are not cropped wrongly; failed bindings degrade step by step instead of going black. The shutter locks during bursts, and leaving the page or recreating the activity while saving never loses a photo.

**Watermark** — Styles live in `assets/watermark_templates/*.json` and are drawn by code layouts. Field, color, and metric rules are in [docs/WATERMARK_TEMPLATES.md](docs/WATERMARK_TEMPLATES.md). Before packaging, `validateWatermarkTemplates` checks duplicate keys, value ranges, text length, and color readability.

**Location and address** — Locating and address lookup are independent: a failed fix never blocks the shutter, and a failed lookup still keeps the real coordinates for EXIF. Online lookups check the network first and share an 8 s budget. Baidu has a quota breaker: an invalid AK disables it for the rest of the run, and an exhausted daily quota disables it until midnight Beijing time. Offline divisions cover China only; abroad without a network, the location line shows coordinates such as `48.8566°N, 2.3522°E`.

**Saving** — Capture to an internal temp file → rotate pixels by EXIF → draw the watermark → write EXIF → publish through MediaStore `IS_PENDING`. Failures roll back and clean temp files, and no unwatermarked copy is left behind.

---

## Layout

```
app/src/main/java/com/workstamp/camera/
  camera/               CameraX binding, capture, zoom
  location/             Location sources, geocoding chain, Baidu quota, fault injection (debug only)
  watermark/            Watermark layouts, template registry, JSON loading and validation
  data/                 MediaStore photo repository and DataStore settings
  ui/                   Splash, camera, gallery, preview, settings screens
  utils/                EXIF, coordinate conversion, logging, address formatting
app/src/main/assets/
  watermark_templates/  Watermark style JSON
  city_geo.json         Offline administrative divisions
app/src/test/           JVM unit tests and gates
app/src/androidTest/    Instrumented tests
docs/                   PRD, tech stack, architecture, plan, test plan, template rules
scripts/                Device regression, location fallback, startup timing (PowerShell, all three OSes)
```

---

## Documentation

| Doc                                                        | Audience          | Notes                                          |
|:-----------------------------------------------------------|:------------------|:-----------------------------------------------|
| This file                                                  | New users         | Build, install, and coverage                   |
| [docs/PRD.md](docs/PRD.md)                                 | Product / QA      | Requirements and watermark visual spec         |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)               | Developers        | Modules, location chain, rendering             |
| [docs/WATERMARK_TEMPLATES.md](docs/WATERMARK_TEMPLATES.md) | Style maintainers | Template fields, value ranges, adding a style  |
| [docs/TEST_PLAN.md](docs/TEST_PLAN.md)                     | QA                | Unit, device, and compatibility checklists     |
| [README.md](README.md)                                     | 中文              | Chinese readme                                 |

The docs under `docs/` are written in Chinese.

---

## FAQ

**The location always shows 「位置暂不可用」 (location unavailable)** — Grant the location permission and turn on system location. Indoors a satellite fix may take a while; move near a window. With no fix at all, the app never invents an address.

**The location shows coordinates** — This is the last fallback when no place name is available (for example abroad without a network, or more than 80 km from the nearest division center in China). It upgrades to a real address once online.

**Does it work without a Baidu AK?** — Yes. Baidu only enhances addresses in China. Without an AK, or when the AK is invalid or out of quota, the app uses the system Geocoder and the other fallbacks.

**`validateWatermarkTemplates` fails the build** — A template JSON file or the rules doc breaks the rules. Fix the file and reason named in the failure; rules are in [docs/WATERMARK_TEMPLATES.md](docs/WATERMARK_TEMPLATES.md).

**Where are photos saved?** — In the system gallery under `Pictures/水印相机/`, named `yyyyMMdd_HHmmss.jpg`; same-second bursts get milliseconds appended to avoid overwrites.

**How do I run the device regression?** — Build the debug APK, attach a device, then run:

```powershell
# Windows (built-in PowerShell 5.1 or PowerShell 7)
.\scripts\verify-devices.ps1 -Serial <serial>
.\scripts\verify-location-fallback.ps1 -Serial <serial>
```

```bash
# macOS / Linux: install PowerShell 7 first (macOS: brew install powershell; Linux: see Microsoft's install docs)
pwsh ./scripts/verify-devices.ps1 -Serial <serial>
pwsh ./scripts/verify-location-fallback.ps1 -Serial <serial>
```

The scripts delete only the photos they took and write reports to `build/verify/<serial>/`. Screenshot thumbnails use the system graphics library on Windows, `sips` on macOS, and ImageMagick on Linux; without ImageMagick the full-size images are kept.

**`./gradlew` fails with `Permission denied` or `bad interpreter` on macOS / Linux** — For the first, run `chmod +x gradlew`. The second means the script got CRLF line endings; `.gitattributes` pins `gradlew` to LF, so check it out again.

**adb not found** — Add the SDK `platform-tools` directory to `PATH` (usually `~/Library/Android/sdk/platform-tools` on macOS, `~/Android/Sdk/platform-tools` on Linux).

---

## License

This project is licensed under the [MIT License](LICENSE).

## Acknowledgments

- Address fallback uses [OpenStreetMap Nominatim](https://nominatim.org/). Map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors, available under the ODbL.
- Addresses in China are enhanced with the [Baidu Maps Open Platform](https://lbsyun.baidu.com/) web service API.
- IP fallback uses [ipwho.is](https://ipwho.is/).
- Camera, storage, and UI build on AndroidX (CameraX, DataStore, and more), Material Components, [Lottie](https://github.com/airbnb/lottie-android), and [Gson](https://github.com/google/gson), all under Apache 2.0.

---

This app is for work-record photography. When using location and third-party map services, follow local law and each service's terms of use.
