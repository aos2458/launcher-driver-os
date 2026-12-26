//! Intelligent Android Car Head-Unit App Matcher in Rust.
//! Auto-detects factory DSP / Equalizer APKs (FYT/SYU, Topway TS7/TS10/TS18,
//! Microntek/HCT/PX5/PX6, Allwinner T3/T5, MTK AC8227L, XYAuto, NWD, Jancar,
//! AOSP MusicFX, Dolby, Viper4Android, Wavelet, JamesDSP), Navigation/Map apps,
//! CarPlay/Android Auto bridge apps, Radio/DAB, Bluetooth Music, and Phone apps.

use crate::config::{AppSlot, INTERNAL_SETTINGS_PKG, MAX_HOME_SLOTS, MAX_PAGE3_SLOTS};

#[derive(Debug, Clone)]
pub struct InstalledApp {
    pub package_name: String,
    pub label: String,
    pub is_system: bool,
}

/// Score an installed app for how likely it is to be the head unit's DSP / Equalizer app.
pub fn score_dsp_app(app: &InstalledApp) -> i32 {
    let pkg = app.package_name.to_ascii_lowercase();
    let lbl = app.label.to_ascii_lowercase();
    let mut score = 0;

    // Known Chinese/OEM Android Car Head Unit factory DSP & EQ packages
    const EXACT_KNOWN_DSP: &[&str] = &[
        "com.syu.eq",
        "com.tw.eq",
        "com.microntek.eq",
        "com.hct.eq",
        "com.xyauto.eq",
        "com.nwd.eq",
        "com.jancar.eq",
        "com.qf.eq",
        "com.autochips.eq",
        "com.ts.eq",
        "com.car.eq",
        "com.fyt.eq",
        "com.wt.eq",
        "com.zx.eq",
        "com.android.musicfx",
        "com.sec.android.app.soundalive",
        "com.motorola.dolby.dolbyui",
        "com.dolby.daxappui",
        "com.pittvandewitt.viperfx",
        "com.pittvandewitt.wavelet",
        "me.timschneeberger.rootlessjamesdsp",
        "com.maxmpz.equalizer",
        "com.jazibkhan.equalizer",
        "com.goodev.volume.booster",
    ];
    for &known in EXACT_KNOWN_DSP {
        if pkg == known {
            score += 120;
        }
    }

    // Substring heuristics on package name
    if pkg.contains(".dsp") || pkg.ends_with("dsp") || pkg.contains("dsp.") {
        score += 95;
    }
    if pkg.contains(".eq") || pkg.ends_with("eq") || pkg.contains("equalizer") {
        score += 90;
    }
    if pkg.contains("soundeffect") || pkg.contains("audiofx") || pkg.contains("musicfx") {
        score += 85;
    }
    if pkg.contains("amplifier") || pkg.contains("soundfield") || pkg.contains("dolby") {
        score += 75;
    }

    // Label heuristics (English + Thai!)
    if lbl == "dsp" || lbl == "eq" || lbl == "equalizer" || lbl == "อีควอไลเซอร์" {
        score += 110;
    } else if lbl.contains("dsp") || lbl.contains("equalizer") || lbl.contains("eq ") || lbl.ends_with(" eq") {
        score += 85;
    } else if lbl.contains("sound") || lbl.contains("audio") || lbl.contains("เสียง") || lbl.contains("ปรับเสียง") {
        score += 40;
    }

    // Factory head unit DSP apps are usually system apps
    if score > 0 && app.is_system {
        score += 15;
    }

    // Avoid matching unrelated apps (e.g. Android System Settings or Launcher itself)
    if pkg.contains("rustcar.launcher") || pkg == "com.android.settings" {
        return 0;
    }

    score
}

/// Find the best DSP/EQ app from the installed app list.
pub fn detect_best_dsp_app(apps: &[InstalledApp]) -> Option<&InstalledApp> {
    apps.iter()
        .map(|a| (score_dsp_app(a), a))
        .filter(|(s, _)| *s >= 40)
        .max_by_key(|(s, _)| *s)
        .map(|(_, a)| a)
}

/// Score an installed app for Navigation / Map suitability (Page 3 & Navi sidebar).
pub fn score_map_app(app: &InstalledApp) -> i32 {
    let pkg = app.package_name.to_ascii_lowercase();
    let lbl = app.label.to_ascii_lowercase();
    let mut score = 0;

    if pkg == "com.google.android.apps.maps" {
        score += 120;
    } else if pkg == "com.waze" {
        score += 115;
    } else if pkg.contains("sygic") || pkg.contains("here.app.maps") || pkg.contains("tomtom") {
        score += 100;
    } else if pkg.contains("osmand") || pkg.contains("mapsme") || pkg.contains("mapswithme") || pkg.contains("igo") || pkg.contains("navitel") {
        score += 95;
    } else if pkg.contains("navi") || pkg.contains(".maps") || pkg.ends_with("maps") {
        score += 70;
    }

    if lbl == "maps" || lbl == "waze" || lbl == "google maps" || lbl == "แผนที่" || lbl.contains("นำทาง") {
        score += 80;
    } else if lbl.contains("map") || lbl.contains("navi") || lbl.contains("gps") {
        score += 45;
    }

    if pkg.contains("rustcar.launcher") {
        return 0;
    }
    score
}

pub fn detect_best_map_app(apps: &[InstalledApp]) -> Option<&InstalledApp> {
    apps.iter()
        .map(|a| (score_map_app(a), a))
        .filter(|(s, _)| *s >= 45)
        .max_by_key(|(s, _)| *s)
        .map(|(_, a)| a)
}

fn find_best_matching<'a>(apps: &'a [InstalledApp], patterns: &[&str], label_patterns: &[&str]) -> Option<&'a InstalledApp> {
    let mut best: Option<(i32, &'a InstalledApp)> = None;
    for app in apps {
        let pkg = app.package_name.to_ascii_lowercase();
        let lbl = app.label.to_ascii_lowercase();
        if pkg.contains("rustcar.launcher") {
            continue;
        }
        let mut score = 0;
        for (idx, pat) in patterns.iter().enumerate() {
            if pkg.contains(pat) {
                score += 100 - (idx as i32 * 5).min(60);
            }
        }
        for pat in label_patterns {
            if lbl == *pat {
                score += 70;
            } else if lbl.contains(pat) {
                score += 40;
            }
        }
        if score > 0 {
            if best.map_or(true, |(bs, _)| score > bs) {
                best = Some((score, app));
            }
        }
    }
    best.map(|(_, a)| a)
}

/// Populate the initial 7-slot Home Dock Grid on first launch, closely mirroring the
/// 7 iconic car head unit slots from the reference image:
/// [0] CarPlay / ZLink / CarLink
/// [1] Android Auto / Maps
/// [2] Digital Radio / Spotify / YouTube Music
/// [3] Radio / FM
/// [4] Bluetooth Audio / Music
/// [5] Phone / BT Dialer
/// [6] Settings (always mapped to Launcher Settings by default)
pub fn build_default_home_slots(apps: &[InstalledApp]) -> [Option<AppSlot>; MAX_HOME_SLOTS] {
    let mut slots: [Option<AppSlot>; MAX_HOME_SLOTS] = [None, None, None, None, None, None, None];
    let mut used: Vec<String> = Vec::new();

    let pick = |apps: &[InstalledApp], used: &mut Vec<String>, pkgs: &[&str], lbls: &[&str]| -> Option<AppSlot> {
        let filtered: Vec<&InstalledApp> = apps
            .iter()
            .filter(|a| !used.contains(&a.package_name))
            .collect();
        let mut best: Option<(i32, &InstalledApp)> = None;
        for app in filtered {
            let pkg = app.package_name.to_ascii_lowercase();
            let lbl = app.label.to_ascii_lowercase();
            if pkg.contains("rustcar.launcher") {
                continue;
            }
            let mut score = 0;
            for (idx, p) in pkgs.iter().enumerate() {
                if pkg.contains(p) {
                    score += 100 - (idx as i32 * 4).min(60);
                }
            }
            for l in lbls {
                if lbl == *l {
                    score += 75;
                } else if lbl.contains(l) {
                    score += 40;
                }
            }
            if score > 0 && best.map_or(true, |(bs, _)| score > bs) {
                best = Some((score, app));
            }
        }
        best.map(|(_, a)| {
            used.push(a.package_name.clone());
            AppSlot::new(a.package_name.clone(), a.label.clone())
        })
    };

    // Slot 0: CarPlay / ZLink / CarLink / TLink / AutoKit / Headunit Reloaded
    slots[0] = pick(
        apps,
        &mut used,
        &["zlink", "carlink", "tlink", "autokit", "carplay", "speedplay", "phonelink", "easyconnection", "headunit"],
        &["carplay", "zlink", "carlink", "tlink", "autokit"],
    );

    // Slot 1: Android Auto / Navigation
    slots[1] = pick(
        apps,
        &mut used,
        &["projection.gearhead", "androidauto", "headunit", "apps.maps", "waze"],
        &["android auto", "maps", "waze"],
    );

    // Slot 2: Digital Radio / DAB / Streaming Music (Spotify, YouTube Music, Joox)
    slots[2] = pick(
        apps,
        &mut used,
        &["dab", "spotify", "youtube.music", "youtubemusic", "tunein", "joox", "apple.android.music"],
        &["dab", "digital radio", "spotify", "yt music", "youtube music"],
    );

    // Slot 3: Radio / FM
    slots[3] = pick(
        apps,
        &mut used,
        &[".radio", "fmradio", "syu.radio", "tw.radio", "microntek.radio", "ts.radio", "xyauto.radio"],
        &["radio", "fm", "วิทยุ"],
    );

    // Slot 4: Bluetooth Audio / Local Music
    slots[4] = pick(
        apps,
        &mut used,
        &["btmusic", "btav", "bluetoothmusic", "a2dp", "syu.music", "music", "poweramp", "vlc"],
        &["bt music", "bluetooth audio", "bluetooth music", "music", "เพลง"],
    );

    // Slot 5: Phone / BT Dialer
    slots[5] = pick(
        apps,
        &mut used,
        &["btphone", "syu.bt", "tw.bt", "dialer", "telecom", "contacts", "phone"],
        &["phone", "bluetooth", "dialer", "โทรศัพท์", "โทร"],
    );

    // Slot 6: Launcher Settings (always works out of the box!)
    slots[6] = Some(AppSlot::new(INTERNAL_SETTINGS_PKG, "Settings"));

    // Fill any still-empty slots (0..6) with top user-friendly media/browser/video apps if installed,
    // or leave empty so user sees clean "+ Add App" slots!
    let fallback_candidates = [
        (&["youtube", "netflix", "chrome", "browser", "camera", "dvr", "dashcam", "gallery"][..],
         &["youtube", "chrome", "dvr", "camera", "video"][..]),
    ];
    for i in 0..6 {
        if slots[i].is_none() {
            if let Some(found) = pick(apps, &mut used, fallback_candidates[0].0, fallback_candidates[0].1) {
                slots[i] = Some(found);
            }
        }
    }

    slots
}

/// Populate Page 3 user custom app grid with useful navigation/driving apps initially,
/// leaving remaining slots open for user customization.
pub fn build_default_page3_slots(apps: &[InstalledApp], primary_map_pkg: &str) -> [Option<AppSlot>; MAX_PAGE3_SLOTS] {
    let mut slots: [Option<AppSlot>; MAX_PAGE3_SLOTS] = [None, None, None, None, None, None, None];
    let mut idx = 0;

    // Put secondary map / travel / music / camera / OBD apps onto Page 3 initially
    let keywords = [
        "maps", "waze", "sygic", "here", "osmand", "spotify", "youtube", "dvr", "torque", "obd", "chrome",
    ];
    for app in apps {
        if idx >= 4 {
            // Leave slots 4..7 empty so user immediately sees they can add their own apps!
            break;
        }
        if app.package_name == primary_map_pkg || app.package_name.contains("rustcar.launcher") {
            continue;
        }
        let pkg = app.package_name.to_ascii_lowercase();
        if keywords.iter().any(|k| pkg.contains(k)) {
            slots[idx] = Some(AppSlot::new(app.package_name.clone(), app.label.clone()));
            idx += 1;
        }
    }
    slots
}

pub fn detect_best_phone_app(apps: &[InstalledApp]) -> Option<&InstalledApp> {
    find_best_matching(
        apps,
        &["btphone", "syu.bt", "tw.bt", "microntek.bt", "dialer", "android.phone", "telecom"],
        &["bt phone", "bluetooth", "phone", "dialer", "โทรศัพท์"],
    )
}

pub fn detect_best_voice_app(apps: &[InstalledApp]) -> Option<&InstalledApp> {
    find_best_matching(
        apps,
        &["googlequicksearchbox", "assistant", "voicecommand", "speech"],
        &["assistant", "voice", "google"],
    )
}
