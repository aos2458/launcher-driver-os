# Launcher Driver OS (v1.2)

Ultra-lightweight **Rust-powered Android Car Head Unit Launcher** engineered for smooth, responsive performance from **Android 7.1 (API 25)** all the way through **Android 16 (API 36)**, including older 1 GB RAM 32-bit `armeabi-v7a` car head units and modern 64-bit `arm64-v8a` displays (with full 16 KB ELF page alignment).

## Design Inspiration / แรงบันดาลใจในการออกแบบ

**Launcher Driver OS** takes visual and ergonomic inspiration from flagship automotive head-unit interfaces such as **Pioneer DMH / AVH series** and **Kenwood DMX series**:

- **Custom Driver-os Identity:** Clean metallic silver-and-blue `Driver-os` header emblem aligned flush-left above the media deck, paired with a high-contrast far-right clock & date display.
- **Neutral Translucent Smoked-Glass Surfaces:** Edge-lit dark glass panes with crisp 1px borders so your chosen background (Pure Black `#000000` on first launch, Pioneer Glass, Carbon Fiber, Crimson, Emerald, or Custom Gallery Wallpaper) shines cleanly through every widget.
- **Divided 7-Slot Bottom Dock:** 6 etched vertical glass dividers cleanly separating 7 customizable app slots with crisp automotive vector defaults and real installed app icons.
- **5-Button Left Capacitive Rail:** Screen Off (Display Blackout), Android Recent Apps, All Apps Drawer, Volume `+`, and Volume `-`.

---

## Features (v1.2)

- **3 Swipeable Pages (Rust Critically-Damped Spring Physics):**
  - **Page 1 (Home):**
    - **Universal Multi-App Media Player:** Captures live song title, artist, album, playback progress, and album cover art across all Android media apps (Spotify, YouTube Music, YouTube, Apple Music, JOOX, Chrome, VLC, Poweramp, BT AVRCP, OEM players) via `MediaSessionManager`, `NotificationListenerService`, and legacy media broadcast fallbacks.
    - **Interactive Seek / Replay Bar:** Tap or drag anywhere on the progress bar to seek or replay from `0:00`, with live elapsed (left) and total duration (right) timestamps. Automatically hides and disables touch when idle or playing unknown-duration streams.
    - **Album-Art-Only App Launch:** Tapping only the album cover opens the currently playing media app, preventing accidental jumps out of the launcher when reaching for transport controls.
    - **Right Status Stack:** Expanded **Weather Widget** (ACC/Screen-aware Open-Meteo sync on startup/ACC ON + every 50 min, stopping immediately on ACC OFF/Screen OFF/Display Blackout), **Bluetooth Status**, and **Recent Call / Quick Dial**.
    - **7-Slot Divided Home Dock:** Long-press to edit, remove, or assign any installed app.
  - **Page 2 (13-Band Graphic EQ / DSP):**
    - **13-Band Graphic Equalizer:** `50Hz`, `80Hz`, `125Hz`, `200Hz`, `315Hz`, `630Hz`, `1kHz`, `1.6kHz`, `2.5kHz`, `4kHz`, `6.3kHz`, `10kHz`, `16kHz` (`-12dB` to `+12dB`) with single-finger curve drawing.
    - **Real Hardware DSP Engine:** Uses Android 9+ `DynamicsProcessing` true 13-band Post-EQ + soft limiter (with automatic log-frequency `Equalizer` interpolation fallback on Android 7.1-8.1), plus real-time **Bass Boost** and **Surround (Virtualizer)**.
    - **8 Presets + 2 Saveable Custom Slots:** `Flat`, `Bass`, `Rock`, `Pop`, `Jazz`, `Vocal`, plus user-saveable `Custom 1` and `Custom 2` (`Save C1` / `Save C2` buttons or long-press on preset pills) persisted atomically across restarts.
    - **OEM DSP App Integration:** Auto-detects factory head-unit DSP/EQ apps (`com.syu.eq`, `com.tw.eq`, `com.microntek.eq`, `com.hct.eq`, `com.xyauto.eq`, `MusicFX`, Dolby, Wavelet, etc.).
  - **Page 3 (Full-Height GPS Speedometer & Navigation):**
    - Full-height digital GPS Speedometer (`km/h`), compass heading, live coordinates, and quick **Launch Map** / **Change Map App** controls.
- **Automotive Left Capacitive Rail:**
  - **Screen Off (`⏻`):** Instant pitch-black display blackout mode (tap anywhere to wake without triggering underlying buttons) that pauses weather/GPS sync while off.
  - **Recent Apps:** Opens Android's native Recent Apps switcher via zero-overhead `CarAccessibilityService` (`GLOBAL_ACTION_RECENTS`).
  - **Proportional App Drawer & App Picker:** Auto-scales across all car display sizes (`1024x600`, `1280x720`, `1920x720`, `1920x1080`, `2000x1200`, `2400x1080`) with ~3.15 visible rows and aspect-balanced smoked-glass touch cards.
- **Settings Overlay:**
  - Background themes (Pure Black default, Pioneer Glass, Carbon, Crimson, Emerald, Solid Tints, Custom Gallery Wallpaper), **Auto-Open DSP on Page 2** and **Auto-Open Map on Page 3** toggles (moved cleanly into Settings), Clock `24H/12H`, Temperature `°C/°F`, Default Home, Media Access, and Android System Settings.

---

## Architecture & Optimization (Rust + Zero-Bloat Android Bridge)

| Layer | Implementation | Optimization Benefit |
|---|---|---|
| Core Engine (`rust-core/`) | Pure Rust (`opt-level="z"`, `lto=true`, `panic="abort"`, stripped) | Zero-dependency JNI core, deterministic 60fps spring physics, atomic config persistence, procedural `libjnigraphics` pixel shaders |
| Rendering (`LauncherView.java`) | Single hardware-accelerated `View` (`Canvas`/HWUI) | Zero ViewGroup hierarchy, zero per-frame heap allocations, **0% CPU when idle** (event-driven frame loop) |
| Platform Bridge (`android-app/`) | Pure Android Framework Java (`minSdk 25`, `targetSdk 34`) | **Zero AndroidX, zero Jetpack Compose, zero Kotlin stdlib, zero WebView**, 4-ABI universal APK ~1.8 MB |
| Supported ABIs | `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64` | Runs on older 32-bit Android 7.1 head units and modern 64-bit Android 15/16 units (16 KB ELF alignment verified) |

---

## Building from Source

```bash
# Run Rust core unit tests
cargo test --manifest-path rust-core/Cargo.toml

# Cross-compile all 4 ABIs and package/sign the APK
./build_apk.sh
```

The signed universal APK is generated at `DriveOS-Launcher-v1.2-android7.1+.apk` (also available prebuilt under **GitHub Releases**).

---

## Installation on Android Car Head Units

1. Download `DriveOS-Launcher-v1.2-android7.1+.apk` from **Releases** and install it on your Android 7.1+ head unit.
2. Open **Settings** (bottom-right gear icon on the dock, or long-press the top-left `Driver-os` logo) -> **Set Default Home** to make Launcher Driver OS your default launcher.
3. *(Optional)* Tap **Settings -> Media Access** to grant Notification Listener permission for live track metadata, cover art, and seek control across all music apps.
4. *(Optional)* Tap the left-rail **Recent Apps** button once and enable **DriveOS Recent Apps** in Android Accessibility Settings for one-tap native Recent Apps access.
