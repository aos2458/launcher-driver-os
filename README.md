# Launcher Driver OS

Ultra-lightweight **Rust-powered Android Car Head Unit Launcher** engineered for smooth, responsive performance from **Android 7.1 (API 25)** all the way through **Android 16 (API 36)** — including older 1 GB RAM 32-bit `armeabi-v7a` car head units and modern 64-bit `arm64-v8a` displays (with full 16 KB ELF page alignment).

## Design Inspiration / แรงบันดาลใจในการออกแบบ

**Launcher Driver OS** takes direct visual and ergonomic inspiration from flagship Japanese automotive head-unit interfaces — specifically **Pioneer DMH / AVH series** (such as the DMH-ZF9350BT smoked translucent glass cockpit) and **Kenwood DMX series** head units:

- **Neutral Translucent Smoked-Glass Surfaces:** Clean edge-lit dark acrylic panes with crisp 1px borders so your chosen background (Pure Black `#000000` on first launch, Pioneer Glass reflections, Carbon Fiber, or custom Gallery wallpaper) shines cleanly through every widget.
- **Divided 7-Slot Bottom Dock:** Inspired by Pioneer's classic bottom shortcut bar, with 6 etched vertical glass dividers cleanly separating all 7 customizable app slots.
- **Driver-First Minimalist Controls:** High-contrast typography, minimal left capacitive touch rail (Page Switch, All Apps, Volume `+`/`−`), uncluttered Now Playing deck, and glanceable right-hand status cards (Date/Clock, Weather, Bluetooth Phone, Recent Call).

> ได้แรงบันดาลใจด้านดีไซน์และเลย์เอาต์มาจากหน้าจอเครื่องเสียงรถยนต์ระดับเรือธงของญี่ปุ่น โดยเฉพาะ **Pioneer ตระกูล DMH / AVH** (สไตล์กระจกใสรมควัน + เส้นแบ่งช่องแอพ 7 ช่อง + แถบปุ่มสัมผัสแนวตั้งด้านซ้าย) และ **Kenwood ตระกูล DMX** โดยออกแบบใหม่ทั้งหมดด้วยภาษา **Rust** เพื่อให้เบา กินแรมน้อย และลื่นไหลแม้บนจอ Android 7.1 รุ่นเก่าครับ

---

## Features

- **3 Swipeable Pages (Rust Critically-Damped Spring Physics):**
  - **Page 1 — Home:** Now Playing Media Card (`MediaSession` + universal `AudioManager` fallback), 4 Stacked Status Cards (Date & Clock, Weather via Open-Meteo, Bluetooth status & quick call, Recent Call & quick dial), and a **strictly capped 7-slot divided App Dock** (users can freely remove or add installed apps up to the exact 7-slot grid).
  - **Page 2 — EQ / DSP:** Automatically detects and launches the head unit's factory **DSP / Equalizer app** (`com.syu.eq`, `com.tw.eq`, `com.microntek.eq`, `com.hct.eq`, `com.xyauto.eq`, `com.android.musicfx`, Dolby, Viper4Android, Wavelet, etc.) when settling on Page 2 (with a 400 ms swipe-through debounce so swiping `1 → 2 → 3` is never interrupted), plus a built-in real-time 5-band Graphic Equalizer (`Equalizer` + `BassBoost` + `Virtualizer`).
  - **Page 3 — Navigation / Map & Custom User Apps:** Live digital GPS Speedometer (`km/h`), compass, coordinates, auto-detected/user-selectable Map app launcher, and a second **7-slot divided custom app grid**.
- **Background Customization (Pure Black `#000000` First-Launch Default):**
  - Launches in **Pure Black (`#000000`)** by default (uses 0 bytes of background bitmap RAM!).
  - Switch in **Settings** between Pure Black, Pioneer Glass, Carbon Fiber, Crimson, Emerald, Solid Tints, or any **Custom Gallery Image** (automatically downsampled to screen resolution with a Rust vignette scrim to prevent OOM on 1 GB RAM units).

---

## Architecture & Optimization (Rust + Zero-Bloat Android Bridge)

| Layer | Implementation | Optimization Benefit |
|---|---|---|
| Core Engine (`rust-core/`) | Pure Rust (`opt-level="z"`, `lto=true`, `panic="abort"`, stripped) | Zero-dependency JNI core, deterministic 60fps spring physics, atomic config persistence, procedural `libjnigraphics` pixel shaders |
| Rendering (`LauncherView.java`) | Single hardware-accelerated `View` (`Canvas`/HWUI) | Zero ViewGroup hierarchy, zero per-frame heap allocations, **0% CPU when idle** (event-driven frame loop) |
| Platform Bridge (`android-app/`) | Pure Android Framework Java (`minSdk 25`, `targetSdk 34`) | **Zero AndroidX, zero Jetpack Compose, zero Kotlin stdlib, zero WebView** — `classes.dex` is only ~72 KB and the full 4-ABI universal APK is ~1.7 MB |
| Supported ABIs | `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64` | Runs on older 32-bit Android 7.1 head units (Allwinner T3, AC8227L, PX5) and modern 64-bit Android 15/16 units (16 KB ELF alignment verified) |

---

## Building from Source

### Prerequisites
- Rust toolchain with Android targets (`armv7-linux-androideabi`, `aarch64-linux-android`, `i686-linux-android`, `x86_64-linux-android`)
- Android SDK Build Tools 35+ & Android NDK (`ANDROID_HOME` / `ANDROID_NDK_HOME`)
- JDK 11+

### Build Command

```bash
# Run Rust core unit tests
cargo test --manifest-path rust-core/Cargo.toml

# Cross-compile all 4 ABIs and package/sign the APK
./build_apk.sh
```

The signed universal APK is generated at `DriveOS-Launcher-v1.0-android7.1+.apk` (also available prebuilt under **GitHub Releases**).

---

## Installation on Android Car Head Units

1. Download the latest `.apk` from **Releases** (or build via `./build_apk.sh`) and install it on your Android 7.1+ head unit.
2. Open **Settings** (bottom-right gear icon on the dock, or long-press the top-left `Pioneer` logo) → **Set Default Home** to make Launcher Driver OS your default launcher.
3. *(Optional)* Tap **Settings → Media Access** to grant Notification Listener permission for live Spotify / YouTube Music / Bluetooth AVRCP track metadata and album art.
