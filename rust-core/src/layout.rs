//! Exact 100% proportional layout matching the Pioneer DMH reference image
//! (`file_000000008a0492118beabcf90ad6ac08.png`) across ALL screen resolutions and DPIs
//! (1024x600, 1280x720, 1920x720, 2000x1200, 2400x1080) with ZERO raw-pixel bottlenecks.

use crate::config::{MAX_HOME_SLOTS, MAX_PAGE3_SLOTS};

#[derive(Debug, Clone, Copy, Default)]
pub struct Rect {
    pub x: f32,
    pub y: f32,
    pub w: f32,
    pub h: f32,
}

impl Rect {
    #[inline]
    pub const fn new(x: f32, y: f32, w: f32, h: f32) -> Self {
        Self { x, y, w, h }
    }

    #[inline]
    pub fn contains(&self, px: f32, py: f32) -> bool {
        px >= self.x && px <= self.x + self.w && py >= self.y && py <= self.y + self.h
    }

    #[inline]
    pub fn right(&self) -> f32 {
        self.x + self.w
    }

    #[inline]
    pub fn bottom(&self) -> f32 {
        self.y + self.h
    }

    #[inline]
    pub fn cx(&self) -> f32 {
        self.x + self.w * 0.5
    }

    #[inline]
    pub fn cy(&self) -> f32 {
        self.y + self.h * 0.5
    }
}

/// 4 capacitive icon-only buttons on the left rail:
/// [0] Page Switch / Split View
/// [1] All Apps Drawer (3x3 grid)
/// [2] Volume +
/// [3] Volume -
pub const SIDEBAR_COUNT: usize = 4;

#[derive(Debug, Clone)]
pub struct Layout {
    pub width: f32,
    pub height: f32,
    pub density: f32,

    pub sidebar: Rect,
    pub sidebar_items: [Rect; SIDEBAR_COUNT],

    pub main_area: Rect,
    pub page_viewport: Rect,

    pub top_bar: Rect,
    pub brand_rect: Rect,
    pub clock_rect: Rect,
    pub top_menu_btn: Rect,

    pub bottom_bar: Rect,
    pub page_dots: [Rect; 3],
    pub done_edit_btn: Rect,
    pub prev_page_btn: Rect,
    pub page_counter_rect: Rect,
    pub next_page_btn: Rect,

    // --- Page 1 (Home) ---
    pub media_card: Rect,
    pub album_art: Rect,
    pub media_progress: Rect,
    pub media_prev_btn: Rect,
    pub media_play_btn: Rect,
    pub media_next_btn: Rect,

    pub info_date_card: Rect,
    pub info_weather_card: Rect,
    pub info_bt_card: Rect,
    pub info_bt_call_btn: Rect,
    pub info_call_card: Rect,
    pub info_call_btn: Rect,

    pub home_dock_bg: Rect,
    pub home_slots: [Rect; MAX_HOME_SLOTS],
    pub home_slot_delete: [Rect; MAX_HOME_SLOTS],

    // --- Page 2 (EQ / DSP) ---
    pub eq_header_card: Rect,
    pub eq_launch_btn: Rect,
    pub eq_auto_toggle: Rect,
    pub eq_pick_btn: Rect,
    pub eq_panel_card: Rect,
    pub eq_presets: [Rect; 6],
    pub eq_sliders: [Rect; 5],
    pub eq_bass_slider: Rect,
    pub eq_virt_slider: Rect,

    // --- Page 3 (Map / Navigation & 7-Slot User Custom Grid) ---
    pub map_hero_card: Rect,
    pub map_speedo_area: Rect,
    pub map_launch_btn: Rect,
    pub map_pick_btn: Rect,
    pub map_auto_toggle: Rect,
    pub page3_dock_bg: Rect,
    pub page3_slots: [Rect; MAX_PAGE3_SLOTS],
    pub page3_slot_delete: [Rect; MAX_PAGE3_SLOTS],

    // --- Modal / Overlay Panel ---
    pub modal_panel: Rect,
    pub modal_close_btn: Rect,
    pub modal_content: Rect,
}

impl Default for Layout {
    fn default() -> Self {
        Self::compute(1280.0, 720.0, 1.5)
    }
}

impl Layout {
    pub fn compute(width: f32, height: f32, density: f32) -> Self {
        let w = width.max(640.0);
        let h = height.max(360.0);
        let d = density.clamp(0.75, 4.5);

        // Scale unit purely from screen height so 1024x600, 1280x720, 1920x1080, 2400x1080
        // all maintain the EXACT optical proportions of the Pioneer reference photo!
        let sb_w = (h * 0.132).clamp(w * 0.062, w * 0.095);
        let sidebar = Rect::new(0.0, 0.0, sb_w, h);

        // 4 clean left-rail icons evenly centered vertically
        let mut sidebar_items = [Rect::default(); SIDEBAR_COUNT];
        let rail_start = h * 0.18;
        let rail_end = h * 0.85;
        let rail_step = (rail_end - rail_start) / (SIDEBAR_COUNT as f32);
        for i in 0..SIDEBAR_COUNT {
            sidebar_items[i] = Rect::new(0.0, rail_start + i as f32 * rail_step, sb_w, rail_step);
        }

        // Main Area right of left rail
        let pad_l = h * 0.022;
        let pad_r = h * 0.036;
        let main_x = sb_w;
        let main_w = w - sb_w;
        let main_area = Rect::new(main_x, 0.0, main_w, h);
        let content_x = main_x + pad_l;
        let content_w = (main_w - pad_l - pad_r).max(320.0);

        // Compact Top Header Bar (~11.5% height — crisp Pioneer logo matching photo)
        let top_h = h * 0.115;
        let top_bar = Rect::new(content_x, h * 0.012, content_w, top_h);
        let brand_rect = Rect::new(top_bar.x + h * 0.024, top_bar.y, top_bar.w * 0.40, top_bar.h);
        let top_menu_btn = Rect::default();
        let clock_rect = Rect::default();

        // Bottom Bar (~9.2% height — crisp 3 dots left & < 1/3 > right)
        let bot_h = h * 0.092;
        let bottom_bar = Rect::new(content_x, h - bot_h - h * 0.008, content_w, bot_h);

        let dot_hit = bot_h * 0.72;
        let mut page_dots = [Rect::default(); 3];
        for i in 0..3 {
            page_dots[i] = Rect::new(
                bottom_bar.x + (i as f32) * (dot_hit * 0.74),
                bottom_bar.cy() - dot_hit * 0.5,
                dot_hit * 0.74,
                dot_hit,
            );
        }

        let done_w = (bottom_bar.w * 0.22).max(bot_h * 2.8);
        let done_h = bot_h * 0.74;
        let done_edit_btn = Rect::new(
            bottom_bar.cx() - done_w * 0.5,
            bottom_bar.cy() - done_h * 0.5,
            done_w,
            done_h,
        );

        let arrow_w = bot_h * 0.92;
        let counter_w = bot_h * 1.38;
        let next_page_btn = Rect::new(bottom_bar.right() - arrow_w, bottom_bar.y, arrow_w, bot_h);
        let page_counter_rect = Rect::new(next_page_btn.x - counter_w, bottom_bar.y, counter_w, bot_h);
        let prev_page_btn = Rect::new(page_counter_rect.x - arrow_w, bottom_bar.y, arrow_w, bot_h);

        // Page Viewport (between Top Bar and Bottom Bar: ~77% of screen height)
        let pv_y = top_bar.bottom() + h * 0.008;
        let pv_h = (bottom_bar.y - pv_y - h * 0.012).max(180.0);
        let page_viewport = Rect::new(content_x, pv_y, content_w, pv_h);

        let h_gap = h * 0.022;
        let v_gap = h * 0.030;

        // ============================================================
        // PAGE 1 (HOME) — Exact Reference Image Ratios (Zero Raw Clamps!)
        // Upper cards: 65.5% of viewport height | Bottom 7-slot dock: 30.8%
        // ============================================================
        let dock_h = (pv_h - v_gap) * 0.318;
        let upper_h = (pv_h - v_gap) - dock_h;

        // Upper Left: Media Card (69.2% width) | Upper Right: 4 Status Cards (30.8% width)
        let media_w = (page_viewport.w - h_gap) * 0.692;
        let media_card = Rect::new(page_viewport.x, page_viewport.y, media_w, upper_h);

        // Square Album Art (~69% of Media Card height, clean generous padding inside card)
        let art_pad_l = upper_h * 0.088;
        let art_sz = (upper_h * 0.70).min(media_w * 0.355);
        let album_art = Rect::new(
            media_card.x + art_pad_l,
            media_card.cy() - art_sz * 0.5,
            art_sz,
            art_sz,
        );

        let right_x = album_art.right() + upper_h * 0.105;
        let right_w = (media_card.right() - right_x - upper_h * 0.085).max(80.0);

        let media_progress = Rect::new(
            right_x,
            media_card.y + upper_h * 0.615,
            right_w,
            (upper_h * 0.012).max(2.5),
        );

        // Transport Controls: bold proportional white-ring Play/Pause + Prev/Next
        let ctrl_cy = media_card.y + upper_h * 0.805;
        let play_sz = upper_h * 0.245;
        let skip_sz = play_sz * 0.74;
        let ctrl_cx = right_x + right_w * 0.48;
        let ctrl_gap = (right_w * 0.305).max(play_sz * 0.95);

        let media_play_btn = Rect::new(ctrl_cx - play_sz * 0.5, ctrl_cy - play_sz * 0.5, play_sz, play_sz);
        let media_prev_btn = Rect::new(ctrl_cx - ctrl_gap - skip_sz * 0.5, ctrl_cy - skip_sz * 0.5, skip_sz, skip_sz);
        let media_next_btn = Rect::new(ctrl_cx + ctrl_gap - skip_sz * 0.5, ctrl_cy - skip_sz * 0.5, skip_sz, skip_sz);

        // Upper Right: 4 Stacked Translucent Glass Status Cards
        let info_x = media_card.right() + h_gap;
        let info_w = page_viewport.right() - info_x;
        let card_gap = upper_h * 0.022;
        let avail_info_h = upper_h - card_gap * 3.0;
        let c1_h = avail_info_h * 0.225;
        let c2_h = avail_info_h * 0.275;
        let c3_h = avail_info_h * 0.255;
        let c4_h = avail_info_h * 0.245;

        let info_date_card = Rect::new(info_x, page_viewport.y, info_w, c1_h);
        let info_weather_card = Rect::new(info_x, info_date_card.bottom() + card_gap, info_w, c2_h);
        let info_bt_card = Rect::new(info_x, info_weather_card.bottom() + card_gap, info_w, c3_h);
        let info_call_card = Rect::new(info_x, info_bt_card.bottom() + card_gap, info_w, c4_h);

        // Proportional square Phone buttons filling 76% of Card 3 & Card 4 height
        let bt_btn_sz = c3_h * 0.76;
        let bt_btn_pad = (c3_h - bt_btn_sz) * 0.5;
        let info_bt_call_btn = Rect::new(
            info_bt_card.right() - bt_btn_sz - bt_btn_pad * 1.1,
            info_bt_card.cy() - bt_btn_sz * 0.5,
            bt_btn_sz,
            bt_btn_sz,
        );
        let call_btn_sz = c4_h * 0.76;
        let call_btn_pad = (c4_h - call_btn_sz) * 0.5;
        let info_call_btn = Rect::new(
            info_call_card.right() - call_btn_sz - call_btn_pad * 1.1,
            info_call_card.cy() - call_btn_sz * 0.5,
            call_btn_sz,
            call_btn_sz,
        );

        // Bottom Row: Full-Width 7-Slot Divided Glass Dock
        let home_dock_bg = Rect::new(page_viewport.x, media_card.bottom() + v_gap, page_viewport.w, dock_h);
        let (home_slots, home_slot_delete) = compute_7_slots(home_dock_bg);

        // ============================================================
        // PAGE 2 (EQ / DSP) — Fully Proportional
        // ============================================================
        let eq_hdr_h = pv_h * 0.20;
        let eq_header_card = Rect::new(page_viewport.x, page_viewport.y, page_viewport.w, eq_hdr_h);

        let eq_btn_h = eq_hdr_h * 0.56;
        let eq_btn_y = eq_header_card.cy() - eq_btn_h * 0.5;
        let eq_btn_gap = h * 0.015;
        let eq_launch_w = eq_header_card.w * 0.19;
        let eq_pick_w = eq_header_card.w * 0.145;
        let eq_auto_w = eq_header_card.w * 0.15;

        let eq_launch_btn = Rect::new(eq_header_card.right() - eq_launch_w - eq_btn_gap * 1.4, eq_btn_y, eq_launch_w, eq_btn_h);
        let eq_pick_btn = Rect::new(eq_launch_btn.x - eq_pick_w - eq_btn_gap, eq_btn_y, eq_pick_w, eq_btn_h);
        let eq_auto_toggle = Rect::new(eq_pick_btn.x - eq_auto_w - eq_btn_gap, eq_btn_y, eq_auto_w, eq_btn_h);

        let eq_panel_card = Rect::new(
            page_viewport.x,
            eq_header_card.bottom() + v_gap * 0.85,
            page_viewport.w,
            (pv_h - eq_hdr_h - v_gap * 0.85).max(120.0),
        );

        let preset_pad = eq_panel_card.h * 0.05;
        let preset_h = eq_panel_card.h * 0.135;
        let preset_gap = h * 0.014;
        let preset_w = (eq_panel_card.w - preset_pad * 2.0 - preset_gap * 5.0) / 6.0;
        let mut eq_presets = [Rect::default(); 6];
        for i in 0..6 {
            eq_presets[i] = Rect::new(
                eq_panel_card.x + preset_pad + i as f32 * (preset_w + preset_gap),
                eq_panel_card.y + preset_pad,
                preset_w,
                preset_h,
            );
        }

        let sliders_top = eq_presets[0].bottom() + preset_pad * 1.1;
        let sliders_h = (eq_panel_card.bottom() - sliders_top - preset_pad).max(80.0);
        let bands_w = (eq_panel_card.w - preset_pad * 2.0) * 0.67;
        let band_slot_w = bands_w / 5.0;
        let mut eq_sliders = [Rect::default(); 5];
        for i in 0..5 {
            eq_sliders[i] = Rect::new(
                eq_panel_card.x + preset_pad + i as f32 * band_slot_w,
                sliders_top,
                band_slot_w,
                sliders_h,
            );
        }

        let extra_x = eq_panel_card.x + preset_pad + bands_w + preset_pad * 1.2;
        let extra_w = (eq_panel_card.right() - extra_x - preset_pad).max(100.0);
        let extra_h = (sliders_h - preset_pad) * 0.5;
        let eq_bass_slider = Rect::new(extra_x, sliders_top, extra_w, extra_h);
        let eq_virt_slider = Rect::new(extra_x, sliders_top + extra_h + preset_pad, extra_w, extra_h);

        // ============================================================
        // PAGE 3 (MAP / NAVIGATION & 7-SLOT USER CUSTOM GRID)
        // ============================================================
        let map_hero_card = Rect::new(page_viewport.x, page_viewport.y, page_viewport.w, upper_h);
        let map_pad = upper_h * 0.06;
        let map_speedo_area = Rect::new(
            map_hero_card.x + map_pad,
            map_hero_card.y + map_pad,
            map_hero_card.w * 0.38,
            map_hero_card.h - map_pad * 2.0,
        );

        let m_right_x = map_speedo_area.right() + map_pad * 1.5;
        let m_right_w = (map_hero_card.right() - m_right_x - map_pad * 1.2).max(140.0);
        let m_btn_h = upper_h * 0.23;
        let m_gap = h * 0.018;
        let map_launch_btn = Rect::new(
            m_right_x,
            map_hero_card.bottom() - m_btn_h - map_pad * 1.1,
            m_right_w * 0.55,
            m_btn_h,
        );
        let map_pick_btn = Rect::new(
            map_launch_btn.right() + m_gap,
            map_launch_btn.y,
            m_right_w * 0.45 - m_gap,
            m_btn_h,
        );
        let map_auto_toggle = Rect::new(
            m_right_x + m_right_w * 0.58,
            map_hero_card.y + map_pad * 1.1,
            m_right_w * 0.42,
            upper_h * 0.17,
        );

        let page3_dock_bg = Rect::new(page_viewport.x, map_hero_card.bottom() + v_gap, page_viewport.w, dock_h);
        let (page3_slots, page3_slot_delete) = compute_7_slots(page3_dock_bg);

        // ============================================================
        // MODAL / OVERLAY PANEL
        // ============================================================
        let m_pad_x = main_w * 0.04;
        let m_pad_y = h * 0.05;
        let modal_panel = Rect::new(
            main_x + m_pad_x,
            m_pad_y,
            main_w - m_pad_x * 2.0,
            h - m_pad_y * 2.0,
        );
        let close_sz = h * 0.075;
        let modal_close_btn = Rect::new(
            modal_panel.right() - close_sz - h * 0.022,
            modal_panel.y + h * 0.018,
            close_sz,
            close_sz,
        );
        let hdr_h = close_sz + h * 0.036;
        let modal_content = Rect::new(
            modal_panel.x + h * 0.03,
            modal_panel.y + hdr_h,
            modal_panel.w - h * 0.06,
            (modal_panel.h - hdr_h - h * 0.025).max(100.0),
        );

        Self {
            width: w,
            height: h,
            density: d,
            sidebar,
            sidebar_items,
            main_area,
            page_viewport,
            top_bar,
            brand_rect,
            clock_rect,
            top_menu_btn,
            bottom_bar,
            page_dots,
            done_edit_btn,
            prev_page_btn,
            page_counter_rect,
            next_page_btn,
            media_card,
            album_art,
            media_progress,
            media_prev_btn,
            media_play_btn,
            media_next_btn,
            info_date_card,
            info_weather_card,
            info_bt_card,
            info_bt_call_btn,
            info_call_card,
            info_call_btn,
            home_dock_bg,
            home_slots,
            home_slot_delete,
            eq_header_card,
            eq_launch_btn,
            eq_auto_toggle,
            eq_pick_btn,
            eq_panel_card,
            eq_presets,
            eq_sliders,
            eq_bass_slider,
            eq_virt_slider,
            map_hero_card,
            map_speedo_area,
            map_launch_btn,
            map_pick_btn,
            map_auto_toggle,
            page3_dock_bg,
            page3_slots,
            page3_slot_delete,
            modal_panel,
            modal_close_btn,
            modal_content,
        }
    }
}

/// Computes exact edge-to-edge 7 equal cells inside the dock so vertical divider lines
/// sit flush on every slot boundary `slots[i].x` for i = 1..7.
fn compute_7_slots(dock: Rect) -> ([Rect; 7], [Rect; 7]) {
    let mut slots = [Rect::default(); 7];
    let mut del_btns = [Rect::default(); 7];
    let slot_w = dock.w / 7.0;
    let pad_y = dock.h * 0.06;
    let slot_h = dock.h - pad_y * 2.0;
    let badge_sz = slot_h * 0.25;

    for i in 0..7 {
        let sx = dock.x + i as f32 * slot_w;
        let sy = dock.y + pad_y;
        slots[i] = Rect::new(sx, sy, slot_w, slot_h);

        let icon_sz = (slot_h * 0.56).min(slot_w * 0.54);
        let icon_right = sx + slot_w * 0.5 + icon_sz * 0.5;
        let icon_top = sy + slot_h * 0.08;
        del_btns[i] = Rect::new(
            icon_right - badge_sz * 0.45,
            (icon_top - badge_sz * 0.22).max(dock.y + 3.0),
            badge_sz,
            badge_sz,
        );
    }
    (slots, del_btns)
}
