<div align="center">
  <img src="docs/icon.svg" width="84" height="84" alt="tiny-home icon" />
  <h1>tiny-home</h1>
  <p><b>A 15.19 KB (15,552 B) pure-Java Android home screen launcher with zero dependencies, zero Kotlin, and zero internet permission.</b></p>
  <blockquote>Smaller than a screenshot of itself. Ranked #1 smallest full-featured Android launcher (and yes, we kept the icons).</blockquote>
</div>

## Screenshots

<table>
  <tr>
    <td align="center"><b>Home Screen</b></td>
    <td align="center"><b>Quick Actions</b></td>
    <td align="center"><b>Swipe Shortcuts</b></td>
  </tr>
  <tr>
    <td><img src="docs/screenshot.png" width="220" alt="tiny-home home screen" /></td>
    <td><img src="docs/screenshot-3.jpg" width="220" alt="tiny-home long-press quick actions menu" /></td>
    <td><img src="docs/screenshot-4.jpg" width="220" alt="tiny-home swipe left and right custom shortcuts" /></td>
  </tr>
</table>

## Why tiny-home?

Most "minimal" launchers are still megabytes of Jetpack Compose or AndroidX bloat, and the ultra-tiny ones drop app icons completely. **tiny-home** keeps full app icons, labels, swipe shortcuts, and long-press app shortcuts in **`15,552 bytes`** (~290 to 430 ms cold start on a MediaTek Helio G96).

*(My phone was running out of space, so I put my launcher on a diet. It's now mostly vibes and 5 classes.)*

### APK Size Comparison

| Launcher | APK Size | Style / Notes |
|---|---:|---|
| **tiny-home v0.5.13** | **15.19 KB** (`15,552 B`) | Full app icons + labels + thumb-arc + shortcuts |
| [KBLauncher-15kB](https://github.com/nikanm32/KBLauncher-15kB) | ~15.4 to 17 KB | Text-only (no icons, no app shortcuts) |
| Ultra Launcher | ~22 KB | Text-only + gestures |
| LiteLauncher | ~41 KB | Text-only offline |
| Megabyte Launcher | ~183 KB | Minimalist |
| Olauncher | 1.3 to 3.0 MB | Minimalist text launcher |
| KISS Launcher | 2.0 to 2.9 MB | Search-first launcher |

## Inside the 15,552-Byte APK

Only **2 files** live inside the entire signed APK:

| Component | Compressed | Raw |
|---|---:|---:|
| `classes.dex` | `13,948 B` | `28,548 B` |
| `AndroidManifest.xml` | `763 B` | `2,280 B` |
| ECDSA P-256 v2 signature + ZIP overhead | `841 B` | `841 B` |
| **Total** | **`15,552 B` (`15.19 KB`)** | **`31,669 B`** |

How it got this small (from `26,228 B` down to `15,552 B`, `-40.7%` with zero features cut):
- Single-file pure Java (`MainActivity.java`), zero Kotlin, zero external libraries, zero `resources.arsc`
- 0 lambdas, 5 total classes in `classes.dex` (`-Dcom.android.tools.r8.disableApiModeling=1`)
- Direct `aapt2 --no-compile-sdk-metadata --no-xml-namespaces` + [`TinyAxmlOpt.java`](TinyAxmlOpt.java) (UTF-8 AXML string pool + zeroed line numbers)
- Gradle R8 + `7z -mx=9` + `ECT -9 -zip` DEFLATE optimization
- Custom zero-padding pure-Java APK Signature Scheme v2 signer ([`TinyV2Sign.java`](TinyV2Sign.java)) with ECDSA P-256 (`sigBlock = 607 B`)

## Features

- **Pure `#000000` OLED black** background (portrait locked)
- **One single screen:** all unhidden apps auto-scaled to fit, zero left/right page swiping
- **Zero clutter:** no widgets, clock, date, or calendar
- **Zero animations:** instant app launches, instant menus, and frame-0 touch feedback
- **Radial thumb-zone ranking:** most-used apps automatically form a bottom-right ergonomic arc (stored locally, no `UsageStats` permission needed)
- **Swipe Left / Right shortcuts:** assign any app or quick action to swipe left or right
- **Swipe up:** open roomy Settings & Hidden Apps sheet (swipe down anywhere, press Back, or press Home to close)
- **Swipe down:** pull down the Android notification shade
- **Fast long-press menu (`160 ms`):** preloaded quick actions (with icons), App info, Hide app (with Undo), and Uninstall
- **2 display styles:** *Icons Only* (default) or *Icons + Text*
- **Offline by design:** no `INTERNET` permission; Settings includes a 1-tap `Releases ↗` link to open GitHub Releases in your browser
  *(Can't leak your data if you don't even know how to spell HTTP.)*
- **Play Store friendly:** uses `<queries>` instead of `QUERY_ALL_PACKAGES`

## Download & Install

Download the latest signed APK from [**GitHub Releases**](https://github.com/cutbypham/tiny-home/releases/latest) (**15.19 KB**) and open it on your Android 8.0+ device.

## Build from Source

Requires JDK 17 + Android SDK (`platforms;android-35`, `build-tools;35.0.0`).

### Ultra-small release build (`15.19 KB`, Windows / PowerShell)
```powershell
gradle :app:minifyReleaseWithR8 --no-daemon '-Dcom.android.tools.r8.disableApiModeling=1'
.\build-tiny.ps1 -Install
```
Uses `7z` (optional `ECT` in `build-tiny/ect/ect.exe` for the final `-334 B` DEFLATE pass) and signs with [`TinyV2Sign.java`](TinyV2Sign.java).

### Standard Gradle build
```bash
gradle assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

## Tech Stack

- **Pure Java 17** (`app/src/main/java/com/cutbypham/tinyhome/MainActivity.java`)
- **Pure Android Views** (zero Compose, zero AndroidX, zero third-party deps)
- **Min SDK:** 26 (Android 8.0) · **Target SDK:** 35
- **Permissions:** `EXPAND_STATUS_BAR`, `REQUEST_DELETE_PACKAGES`, `VIBRATE` (no internet, no telemetry)

## License

MIT © [cutbypham](https://github.com/cutbypham)
