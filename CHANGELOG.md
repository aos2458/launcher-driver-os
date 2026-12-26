# Changelog

## v1.2 (2026-12-26)

### UI & Layout
- **Brand Identity:** Replaced the header wordmark with the custom metallic silver-and-blue **Driver-os** emblem (`drawable-nodpi/brand_logo.png`) aligned flush-left above the media deck without colliding with the centered Volume OSD or clock.
- **Decluttered Cockpit Proportions:** Aligned card ratios, smoked-glass borders, and 7-slot dock icons; removed redundant top-left exit icon, top-right 6-dot menu, duplicate right-column clock card, and Bluetooth card phone button; moved header clock flush far-right and expanded the Weather widget upward.
- **Full-Height Page 3 Navigation Widget:** Removed the bottom dock on Page 3 and expanded the GPS Speedometer, compass heading, coordinates, and Map controls to fill the viewport cleanly.
- **Proportional App Drawer & App Picker Grid:** Replaced fixed raw-pixel row caps with resolution-independent math (`~3.15` visible rows, auto `4-7` balanced smoked-glass columns) so app tiles stay comfortable to tap across every car display (`1024x600` to `2400x1080`).
- **Moved Auto Toggles to Settings:** Removed `Auto: ON/OFF` buttons from Page 2 (EQ/DSP) and Page 3 (Map) so auto-launch behavior is managed cleanly inside Settings.

### Media Player
- **Universal Multi-App Now Playing:** Tracks active song title, artist, album, live progress, and cover art across all Android media apps (`MediaSessionManager` + `CarNotificationListener` artwork fallback + OEM media broadcasts).
- **Interactive Seek / Replay Bar & Timestamps:** Tap or drag the progress bar to seek or replay to `0:00` via `TransportControls.seekTo`, with zero-allocation elapsed (left) and total duration (right) timestamps.
- **Smart Idle State:** Automatically hides the seek bar and timestamps and disables seek touch capture when no seekable track is active, allowing smooth horizontal page swipes over the card.
- **Album-Art-Only App Launch:** Restricted opening the active music app strictly to tapping the album cover area so taps on song text or near transport buttons never jump out of the launcher.

### Audio & 13-Band Graphic EQ
- **13-Band Graphic EQ (`50Hz` - `16kHz`):** Upgraded from 5 bands to 13 exact automotive frequencies (`50Hz`, `80Hz`, `125Hz`, `200Hz`, `315Hz`, `630Hz`, `1kHz`, `1.6kHz`, `2.5kHz`, `4kHz`, `6.3kHz`, `10kHz`, `16kHz`) with single-finger curve drawing.
- **2 Saveable Custom Presets:** Added `Custom 1` and `Custom 2` preset pills alongside `Save C1` / `Save C2` buttons (plus long-press save on preset pills), persisting all 13 bands, Bass Boost, and Surround atomically in `car_launcher.cfg`.
- **True 13-Band Android DSP:** Added `Api28EqHelper` (`DynamicsProcessing` 13-band Post-EQ + soft anti-clipping limiter for Android 9-16) with automatic log-frequency `Equalizer` interpolation fallback for Android 7.1-8.1.

### Hardware & Automotive Controls
- **Screen Off (Display Blackout):** Replaced the top left-rail mic icon with a Power/Screen Off button (`⏻`) that blacks out the screen cleanly and wakes on tap without triggering underlying widgets.
- **Recent Apps Button:** Repurposed the second left-rail icon (overlapping cards) to trigger Android's native Recent Apps switcher via zero-overhead `CarAccessibilityService` (`GLOBAL_ACTION_RECENTS`).
- **ACC / Screen-Aware Weather Sync:** Syncs weather automatically on startup/ACC ON/Screen ON and every 50 minutes, and halts sync immediately on ACC OFF, Screen OFF, Shutdown, or Display Blackout.

### Build & CI
- Added GitHub Actions CI (`.github/workflows/build-apk.yml`) running Rust unit tests (`15/15`) and building signed 4-ABI (`armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64`), 16 KB page-aligned APKs (`versionCode 12`, `versionName 1.2`).
