//! High-speed Rust Procedural Background & Image Processing Engine.
//! Renders directly into Android Bitmap memory (RGBA_8888 or RGB_565) with zero GC overhead!
//! Supports:
//! - Pure Black (#000000) — first-launch default, ultra-fast memset
//! - Midnight Blue — recreates the Kenwood/Pioneer glowing sapphire diagonal beam background
//! - Carbon Fiber — sleek dark automotive woven pattern with subtle top sheen
//! - Crimson Sport — dark racing crimson diagonal energy glow
//! - Emerald Night — deep dark cyan-emerald ambient glow
//! - Solid Color — arbitrary user-chosen ARGB color
//! - Vignette / Dark Scrim post-processor for user gallery images

use crate::config::BgMode;

/// Render procedural background directly into an RGBA_8888 byte buffer (row stride in bytes).
/// Note: Android RGBA_8888 stores bytes in memory order [R, G, B, A].
pub fn render_bg_rgba8888(
    buf: &mut [u8],
    width: u32,
    height: u32,
    stride: u32,
    mode: BgMode,
    solid_argb: u32,
) {
    let w = width as usize;
    let h = height as usize;
    let row_bytes = stride as usize;
    if w == 0 || h == 0 || row_bytes < w * 4 || buf.len() < row_bytes * h {
        return;
    }

    match mode {
        BgMode::PureBlack => {
            // Pitch black with alpha=255: fast tight loop
            for y in 0..h {
                let row = &mut buf[y * row_bytes..y * row_bytes + w * 4];
                for px in row.chunks_exact_mut(4) {
                    px[0] = 0;
                    px[1] = 0;
                    px[2] = 0;
                    px[3] = 255;
                }
            }
        }
        BgMode::SolidColor => {
            let r = ((solid_argb >> 16) & 0xFF) as u8;
            let g = ((solid_argb >> 8) & 0xFF) as u8;
            let b = (solid_argb & 0xFF) as u8;
            for y in 0..h {
                let row = &mut buf[y * row_bytes..y * row_bytes + w * 4];
                for px in row.chunks_exact_mut(4) {
                    px[0] = r;
                    px[1] = g;
                    px[2] = b;
                    px[3] = 255;
                }
            }
        }
        BgMode::MidnightBlue => {
            // Exact Pioneer smoked-charcoal architectural glass beams + subtle sapphire bottom reflection
            render_beam_theme(buf, w, h, row_bytes, (4.0, 5.0, 8.0), (26.0, 42.0, 68.0), (42.0, 148.0, 232.0));
        }
        BgMode::CrimsonSport => {
            render_beam_theme(buf, w, h, row_bytes, (8.0, 3.0, 5.0), (140.0, 22.0, 40.0), (220.0, 72.0, 62.0));
        }
        BgMode::EmeraldNight => {
            render_beam_theme(buf, w, h, row_bytes, (3.0, 9.0, 9.0), (14.0, 118.0, 102.0), (54.0, 200.0, 178.0));
        }
        BgMode::Galaxy => {
            render_beam_theme(buf, w, h, row_bytes, (7.0, 2.0, 12.0), (112.0, 24.0, 178.0), (206.0, 74.0, 248.0));
        }
        BgMode::CarbonFiber => {
            render_carbon_fiber(buf, w, h, row_bytes);
        }
        BgMode::CustomImage => {
            // Custom image is decoded by Android into Bitmap and then optionally dimmed via apply_scrim_rgba8888
            apply_scrim_rgba8888(buf, w, h, row_bytes);
        }
    }
}

/// Render procedural background directly into an RGB_565 buffer (uses 50% less RAM on 1GB Android 7.1 units!).
pub fn render_bg_rgb565(
    buf: &mut [u8],
    width: u32,
    height: u32,
    stride: u32,
    mode: BgMode,
    solid_argb: u32,
) {
    let w = width as usize;
    let h = height as usize;
    let row_bytes = stride as usize;
    if w == 0 || h == 0 || row_bytes < w * 2 || buf.len() < row_bytes * h {
        return;
    }

    if mode == BgMode::PureBlack {
        buf[..row_bytes * h].fill(0);
        return;
    }

    if mode == BgMode::SolidColor {
        let r = ((solid_argb >> 16) & 0xFF) as u8;
        let g = ((solid_argb >> 8) & 0xFF) as u8;
        let b = (solid_argb & 0xFF) as u8;
        let p = pack_rgb565(r, g, b);
        let lo = (p & 0xFF) as u8;
        let hi = (p >> 8) as u8;
        for y in 0..h {
            let row = &mut buf[y * row_bytes..y * row_bytes + w * 2];
            for px in row.chunks_exact_mut(2) {
                px[0] = lo;
                px[1] = hi;
            }
        }
        return;
    }

    // Render row-by-row via a tiny stack/heap single-row RGBA buffer (uses ~4KB RAM!)
    let mut row_rgba = vec![0u8; w * 4];
    for y in 0..h {
        let ny = y as f32 / (h.max(1) as f32);
        match mode {
            BgMode::MidnightBlue => {
                fill_beam_row(&mut row_rgba, w, ny, (4.0, 5.0, 8.0), (26.0, 42.0, 68.0), (42.0, 148.0, 232.0));
            }
            BgMode::CrimsonSport => {
                fill_beam_row(&mut row_rgba, w, ny, (8.0, 3.0, 5.0), (140.0, 22.0, 40.0), (220.0, 72.0, 62.0));
            }
            BgMode::EmeraldNight => {
                fill_beam_row(&mut row_rgba, w, ny, (3.0, 9.0, 9.0), (14.0, 118.0, 102.0), (54.0, 200.0, 178.0));
            }
            BgMode::Galaxy => {
                fill_beam_row(&mut row_rgba, w, ny, (7.0, 2.0, 12.0), (112.0, 24.0, 178.0), (206.0, 74.0, 248.0));
            }
            BgMode::CarbonFiber => {
                fill_carbon_row(&mut row_rgba, w, y, ny);
            }
            BgMode::CustomImage => {
                // Darken existing RGB565 pixels for dashboard legibility
                let dst = &mut buf[y * row_bytes..y * row_bytes + w * 2];
                for px in dst.chunks_exact_mut(2) {
                    let v = u16::from_le_bytes([px[0], px[1]]);
                    let r = (((v >> 11) & 0x1F) * 160 / 256) as u16;
                    let g = (((v >> 5) & 0x3F) * 160 / 256) as u16;
                    let b = ((v & 0x1F) * 160 / 256) as u16;
                    let nv = (r << 11) | (g << 5) | b;
                    let bytes = nv.to_le_bytes();
                    px[0] = bytes[0];
                    px[1] = bytes[1];
                }
                continue;
            }
            _ => {}
        }

        let dst = &mut buf[y * row_bytes..y * row_bytes + w * 2];
        for x in 0..w {
            let p = pack_rgb565(row_rgba[x * 4], row_rgba[x * 4 + 1], row_rgba[x * 4 + 2]);
            dst[x * 2] = (p & 0xFF) as u8;
            dst[x * 2 + 1] = (p >> 8) as u8;
        }
    }
}

#[inline]
fn pack_rgb565(r: u8, g: u8, b: u8) -> u16 {
    (((r as u16) & 0xF8) << 8) | (((g as u16) & 0xFC) << 3) | ((b as u16) >> 3)
}

fn render_beam_theme(
    buf: &mut [u8],
    w: usize,
    h: usize,
    row_bytes: usize,
    base: (f32, f32, f32),
    primary: (f32, f32, f32),
    highlight: (f32, f32, f32),
) {
    let inv_h = 1.0 / (h.max(1) as f32);
    for y in 0..h {
        let ny = y as f32 * inv_h;
        let row = &mut buf[y * row_bytes..y * row_bytes + w * 4];
        fill_beam_row(row, w, ny, base, primary, highlight);
    }
}

/// Fast analytical diagonal smoked-glass & sapphire light-beam shader matching the Pioneer DMH photo.
fn fill_beam_row(
    row: &mut [u8],
    w: usize,
    ny: f32,
    base: (f32, f32, f32),
    primary: (f32, f32, f32),
    highlight: (f32, f32, f32),
) {
    let inv_w = 1.0 / (w.max(1) as f32);
    let bottom_glow = ((ny - 0.76).max(0.0) / 0.24).powi(2);

    for x in 0..w {
        let nx = x as f32 * inv_w;

        // Top-left glossy architectural glass plane (crisp diagonal cut sweeping down-left)
        let cut = nx * 0.84 + ny * 0.41;
        let glass_plane = if cut < 0.44 {
            let edge = 1.0 - (0.44 - cut).min(0.44) / 0.44;
            let left_lift = (1.0 - (nx / 0.14).min(1.0)).powi(2) * 0.35;
            (0.18 + edge * 0.42 + left_lift) * (1.0 - ny * 0.45)
        } else {
            0.0
        };

        // Two subtle diagonal smoked-silver glass beams sweeping across center and right
        let d1 = (nx * 0.72 + ny * 0.56 - 0.84).abs();
        let b1 = (1.0 - (d1 * 4.4).min(1.0)).powi(3) * 0.58;
        let d2 = (nx * 0.68 + ny * 0.62 - 1.12).abs();
        let b2 = (1.0 - (d2 * 5.2).min(1.0)).powi(2) * 0.36;

        // Soft sapphire ambient bloom along bottom-right edge (centered around x ~ 0.68)
        let dx_bot = (nx - 0.68).abs();
        let bot = bottom_glow * (1.0 - (dx_bot * 2.2).min(1.0)).max(0.0).powi(2);
        // Secondary faint blue shimmer near bottom-left under Media Card
        let dx_bl = (nx - 0.26).abs();
        let bl = ((ny - 0.55).max(0.0) / 0.45) * (1.0 - (dx_bl * 3.0).min(1.0)).max(0.0).powi(2) * 0.22;

        let p_amt = (b1 + b2 + glass_plane * 0.62).clamp(0.0, 1.0);
        let h_amt = (bot * 0.95 + bl).clamp(0.0, 1.0);

        let r = (base.0 + primary.0 * p_amt + highlight.0 * h_amt + glass_plane * 24.0).clamp(0.0, 255.0) as u8;
        let g = (base.1 + primary.1 * p_amt + highlight.1 * h_amt + glass_plane * 26.0).clamp(0.0, 255.0) as u8;
        let b = (base.2 + primary.2 * p_amt + highlight.2 * h_amt + glass_plane * 30.0).clamp(0.0, 255.0) as u8;

        let o = x * 4;
        row[o] = r;
        row[o + 1] = g;
        row[o + 2] = b;
        row[o + 3] = 255;
    }
}

fn render_carbon_fiber(buf: &mut [u8], w: usize, h: usize, row_bytes: usize) {
    let inv_h = 1.0 / (h.max(1) as f32);
    for y in 0..h {
        let ny = y as f32 * inv_h;
        let row = &mut buf[y * row_bytes..y * row_bytes + w * 4];
        fill_carbon_row(row, w, y, ny);
    }
}

fn fill_carbon_row(row: &mut [u8], w: usize, y: usize, ny: f32) {
    let inv_w = 1.0 / (w.max(1) as f32);
    let cy = y % 8;
    for x in 0..w {
        let nx = x as f32 * inv_w;
        let cx = x % 8;
        // 2x2 diagonal twill carbon weave
        let phase = (cx + cy) % 8;
        let shade: f32 = if phase < 3 {
            16.0
        } else if phase == 3 {
            28.0
        } else if phase < 6 {
            10.0
        } else {
            21.0
        };
        // Subtle cyan sheen near bottom edge
        let sheen = ((ny - 0.7).max(0.0) * 3.3).powi(2) * (1.0 - (nx - 0.5).abs() * 1.6).max(0.0);
        let r = (shade + sheen * 8.0).clamp(0.0, 255.0) as u8;
        let g = (shade + 1.0 + sheen * 28.0).clamp(0.0, 255.0) as u8;
        let b = (shade + 4.0 + sheen * 55.0).clamp(0.0, 255.0) as u8;

        let o = x * 4;
        row[o] = r;
        row[o + 1] = g;
        row[o + 2] = b;
        row[o + 3] = 255;
    }
}

/// Apply subtle automotive dark vignette scrim over custom user wallpapers so white UI text stays crisp.
pub fn apply_scrim_rgba8888(buf: &mut [u8], w: usize, h: usize, row_bytes: usize) {
    let inv_w = 1.0 / (w.max(1) as f32);
    let inv_h = 1.0 / (h.max(1) as f32);
    for y in 0..h {
        let ny = y as f32 * inv_h;
        let row = &mut buf[y * row_bytes..y * row_bytes + w * 4];
        for x in 0..w {
            let nx = x as f32 * inv_w;
            let dist = ((nx - 0.5).powi(2) + (ny - 0.5).powi(2)).sqrt();
            let factor = (0.72 - dist * 0.35).clamp(0.38, 0.72);
            let o = x * 4;
            row[o] = (row[o] as f32 * factor) as u8;
            row[o + 1] = (row[o + 1] as f32 * factor) as u8;
            row[o + 2] = (row[o + 2] as f32 * factor) as u8;
            row[o + 3] = 255;
        }
    }
}
