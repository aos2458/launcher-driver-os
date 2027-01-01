package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Pixel-accurate Pioneer DMH Smoked-Glass Renderer driven directly by the Rust Core Engine.
 * - 100% proportional sizing from viewport height (looks identical on 600p head units AND 1080p+ high-DPI displays)
 * - Neutral crystal-clear smoked glass with crisp 1px white translucent borders
 * - Exact 7-slot dock with 6 etched vertical glass dividers & crisp real Android app icons
 * - Zero ViewGroup overhead, zero per-frame heap allocations, 0% CPU when idle
 * - First launch defaults to Pure Black (#000000) with 0 bytes background bitmap RAM
 */
public final class LauncherView extends View {

    public interface ActionDispatcher {
        void dispatch(int kind, String arg);
    }

    private static final String[] EQ_PRESETS = {
            "Flat", "Bass", "Rock", "Pop", "Jazz", "Vocal", "Custom 1", "Custom 2"
    };
    private static final String[] EQ_BAND_LABELS = {
            "50Hz", "80Hz", "125Hz", "200Hz", "315Hz", "630Hz", "1kHz",
            "1.6kHz", "2.5kHz", "4kHz", "6.3kHz", "10kHz", "16kHz"
    };
    private static final int[] SOLID_SWATCHES = {
            0xFF000000, 0xFF061224, 0xFF14161A, 0xFF1E080E, 0xFF061B17, 0xFF120B24
    };
    private static final String[] SOLID_SWATCH_LABELS = {
            "OLED Black", "Midnight", "Gunmetal", "Burgundy", "Forest", "Indigo"
    };
    private static final String[] SETTINGS_TAB_LABELS = {
            "General", "Display", "Audio", "Navigation", "Bluetooth", "Car", "System", "About"
    };
    private static final String[] SETTINGS_TAB_SUBTITLES = {
            "Customize your driving experience",
            "Wallpapers, theme tints & widgets",
            "DSP routing, equalizer & boost",
            "Google Maps, route options, arrow size & GPS",
            "Phone bridge, Bluetooth & Wi-Fi",
            "Driving automation & home dock",
            "Updates, permissions & defaults",
            "System details & software version"
    };
    private static final String[] COMPASS_DIRS = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};

    private final SystemBridge bridge;
    private final ActionDispatcher dispatcher;
    private final float density;

    // Pre-allocated JNI transfer buffers (0 allocations per frame)
    private final float[] rects = new float[512];
    private final float[] fState = new float[16];
    private final int[] iState = new int[96];
    private final float[] settingsItems = new float[240];
    private int settingsItemCount = 0;

    // Cached strings snapshot
    private final String[] strSnap = new String[42];
    private boolean liveWallpaperOpaque = false;
    private LiveMapTileRenderer liveMapTileRenderer;
    private NativeRouteManager nativeRouteManager;
    private TrafficIncidentManager trafficIncidentManager;
    private Runnable mapSearchTrigger;
    private Runnable trafficReportTrigger;
    private boolean navUseMiles = false;
    private boolean navShowSpeedometer = true;
    private boolean navTrafficAlertsEnabled = true;
    private boolean recentAppsOpen = false;

    // 60 FPS Built-in Google Maps touch state (0 allocations per touch)
    private static final int MAP_TOUCH_NONE = 0;
    private static final int MAP_TOUCH_MINI = 1;
    private static final int MAP_TOUCH_PAGE3 = 2;
    private static final int P3_HUD_NONE = 0;
    private static final int P3_HUD_COMPASS = 1;
    private static final int P3_HUD_ZOOM_IN = 2;
    private static final int P3_HUD_ZOOM_OUT = 3;
    private static final int P3_HUD_FULLSCREEN = 4;
    private static final int P3_HUD_MINI_RECENTER = 5;
    private static final int P3_HUD_SEARCH = 6;
    private static final int P3_HUD_CANCEL_ROUTE = 7;
    private static final int P3_HUD_LAYERS = 8;
    private static final int P3_HUD_START_NAV = 9;
    private static final int P3_HUD_VOICE = 10;
    private static final int P3_HUD_3D = 11;
    private static final int P3_HUD_TRAFFIC_REPORT = 12;
    private static final int P3_HUD_ALERT_YES = 13;
    private static final int P3_HUD_ALERT_NO = 14;
    private static final int P3_HUD_ALERT_CLOSE = 15;
    private static final int P3_HUD_ALERT_BODY = 16;
    private static final int P3_HUD_HAZARD_PILL = 17;
    private static final int P3_HUD_RECENTER_PILL = 18;
    private static final int P3_HUD_CLOSED_EXIT = 19;
    private static final int P3_HUD_CLOSED_CONT = 20;
    private static final int P3_HUD_CHIP_0 = 21;
    private static final int P3_HUD_CHIP_1 = 22;
    private static final int P3_HUD_CHIP_2 = 23;
    private static final int P3_HUD_CHIP_3 = 24;
    private static final String[][] MAP_QUICK_CHIPS = {
            {"ปั๊มน้ำมัน", "ปั๊มน้ำมันใกล้ฉัน"},
            {"ร้านอาหาร", "ร้านอาหารใกล้ฉัน"},
            {"คาเฟ่", "คาเฟ่ใกล้ฉัน"},
            {"โรงแรม", "โรงแรมใกล้ฉัน"}
    };
    private int activeMapTouchTarget = MAP_TOUCH_NONE;
    private int activeMapHudBtn = P3_HUD_NONE;
    private final RectF activeMapBounds = new RectF();
    private final RectF miniRecenterRect = new RectF();
    private final RectF page3FullScreenBtnRect = new RectF();
    private final RectF page3CompassBtnRect = new RectF();
    private final RectF page3Toggle3dBtnRect = new RectF();
    private final RectF page3ZoomInBtnRect = new RectF();
    private final RectF page3ZoomOutBtnRect = new RectF();
    private final RectF page3LayersBtnRect = new RectF();
    private final RectF page3TrafficBtnRect = new RectF();
    private final RectF page3HazardAlertRect = new RectF();
    private final RectF page3AlertCardRect = new RectF();
    private final RectF page3AlertYesRect = new RectF();
    private final RectF page3AlertNoRect = new RectF();
    private final RectF page3AlertCloseRect = new RectF();
    private final RectF page3RecenterPillRect = new RectF();
    private final RectF page3ClosedExitRect = new RectF();
    private final RectF page3ClosedContRect = new RectF();
    private final RectF[] page3QuickChipRects = { new RectF(), new RectF(), new RectF(), new RectF() };
    private final RectF page3SearchBtnRect = new RectF();
    private final RectF page3CancelRouteRect = new RectF();
    private final RectF page3StartNavBtnRect = new RectF();
    private final RectF page3VoiceBtnRect = new RectF();
    private final RectF fullScreenBoundsTmp = new RectF();
    private final RectF tmpCircleBounds = new RectF();
    private float p3TouchDownX = 0f;
    private float p3TouchDownY = 0f;
    private boolean p3TouchMoved = false;
    private float p3SingleTapX = 0f;
    private float p3SingleTapY = 0f;
    private final Runnable p3SingleTapInspectRunnable = new Runnable() {
        @Override
        public void run() {
            if (liveMapTileRenderer == null || mapLongPressListener == null
                    || iState[1] != 0 || iState[32] != 0 || recentAppsOpen
                    || (mapZoomMode != MAP_ZOOM_FULLSCREEN && iState[0] != 2)) {
                return;
            }
            LiveMapTileRenderer.MapCamera cam = getActiveWorkspaceCamera();
            if (cam == null || activeMapBounds.isEmpty()) return;
            cam.screenToLatLon(p3SingleTapX, p3SingleTapY, activeMapBounds, pinLatLonBuf);
            mapLongPressListener.onMapLongPressed(pinLatLonBuf[0], pinLatLonBuf[1], cam.getZoomInt());
        }
    };
    public interface MapLongPressListener {
        void onMapLongPressed(double lat, double lon, int mapZoomInt);
    }

    public interface QuickSearchListener {
        void onQuickSearch(String query);
    }

    private MapLongPressListener mapLongPressListener;
    private QuickSearchListener quickSearchListener;
    private Runnable mapLayersTrigger;
    private final double[] pinLatLonBuf = new double[2];
    private float p3LongPressX = 0f;
    private float p3LongPressY = 0f;
    private boolean p3LongPressArmed = false;
    private final Runnable p3LongPressRunnable = new Runnable() {
        @Override
        public void run() {
            if (!p3LongPressArmed || activeMapTouchTarget != MAP_TOUCH_PAGE3
                    || liveMapTileRenderer == null || nativeRouteManager == null) {
                return;
            }
            p3LongPressArmed = false;
            activeMapTouchTarget = MAP_TOUCH_NONE;
            LiveMapTileRenderer.MapCamera cam = getActiveWorkspaceCamera();
            if (cam == null) return;
            cam.cancelTouch();
            cam.screenToLatLon(p3LongPressX, p3LongPressY, activeMapBounds, pinLatLonBuf);
            try {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            } catch (Throwable ignored) {}
            if (mapLongPressListener != null) {
                mapLongPressListener.onMapLongPressed(
                        pinLatLonBuf[0], pinLatLonBuf[1], cam.getZoomInt());
            } else {
                nativeRouteManager.navigateToPinnedLocation(
                        bridge.getLastLat(), bridge.getLastLon(), pinLatLonBuf[0], pinLatLonBuf[1]);
                cam.focusForNavigation(bridge.getLastLat(), bridge.getLastLon(), Math.max(14.5f, cam.getZoom()));
                liveMapTileRenderer.getMiniCamera().focusForNavigation(bridge.getLastLat(), bridge.getLastLon(), 14.5f);
            }
            kickAnimation();
            invalidate();
        }
    };

    // Built-in Full-Screen Google Maps App State Machine (silky 60 FPS Zoom-In / Zoom-Out!)
    private static final int MAP_ZOOM_NONE = 0;
    private static final int MAP_ZOOM_IN = 1;
    private static final int MAP_ZOOM_FULLSCREEN = 2;
    private static final int MAP_ZOOM_OUT = 3;
    private static final long MAP_ZOOM_IN_MS = 285L;
    private static final long MAP_ZOOM_OUT_MS = 275L;
    private int mapZoomMode = MAP_ZOOM_NONE;
    private boolean mapFsFromPage3 = true;
    private long mapZoomStartMs = 0L;
    private final RectF mapZoomOrigin = new RectF();
    private final RectF mapZoomCur = new RectF();
    private Runnable mapZoomFinishAction = null;
    private final Runnable mapZoomFrameRunnable = new Runnable() {
        @Override
        public void run() {
            if (mapZoomMode != MAP_ZOOM_IN && mapZoomMode != MAP_ZOOM_OUT) return;
            long dur = (mapZoomMode == MAP_ZOOM_IN) ? MAP_ZOOM_IN_MS : MAP_ZOOM_OUT_MS;
            long elapsed = Math.max(0L, SystemClock.uptimeMillis() - mapZoomStartMs);
            if (elapsed >= dur) {
                int completedMode = mapZoomMode;
                Runnable finishCb = mapZoomFinishAction;
                mapZoomFinishAction = null;
                if (completedMode == MAP_ZOOM_IN) {
                    mapZoomMode = (finishCb != null) ? MAP_ZOOM_NONE : MAP_ZOOM_FULLSCREEN;
                } else {
                    mapZoomMode = MAP_ZOOM_NONE;
                }
                invalidate();
                if (finishCb != null) {
                    finishCb.run();
                }
                return;
            }
            invalidate();
            postOnAnimation(this);
        }
    };
    private final String[] homePkgs = new String[7];
    private final String[] homeLabels = new String[7];
    private final String[] page3Pkgs = new String[7];
    private final String[] page3Labels = new String[7];

    // Pre-allocated drawing tools (100% zero GC churn per frame)
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface tfLight;
    private final Typeface tfRegular;
    private final Typeface tfBold;
    private final Typeface tfItalic;
    private final Typeface tfBoldItalic;
    private final RectF rTmp = new RectF();
    private final RectF rTmp2 = new RectF();
    private final RectF rTmp3 = new RectF();
    private final RectF rTmp4 = new RectF();
    private final android.graphics.Rect bgSrcRect = new android.graphics.Rect();
    private final Matrix shaderMtx = new Matrix();
    private final Path pathTmp = new Path();
    private final Path eqCurvePath = new Path();
    private final StringBuilder timeSb = new StringBuilder(10);
    private final StringBuilder weatherMetaSb = new StringBuilder(16);
    private final StringBuilder otaSb = new StringBuilder(64);
    private final Paint.FontMetrics fmTmp = new Paint.FontMetrics();
    private final Date dateTmp = new Date();
    private final SimpleDateFormat fmtTime24 = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat fmtTime12 = new SimpleDateFormat("h:mm", Locale.getDefault());
    private final SimpleDateFormat fmtDay = new SimpleDateFormat("EEE", Locale.getDefault());
    private final SimpleDateFormat fmtDate = new SimpleDateFormat("dd/MM", Locale.getDefault());

    // Cached neutral smoked-glass gradients (rebuilt only on resize)
    private Bitmap bgBitmap;
    private Bitmap albumArtBitmap;
    private Bitmap brandLogoBitmap;
    private LinearGradient leftRailGrad;
    private LinearGradient mediaGlassGrad;
    private LinearGradient heroFullGlassGrad;
    private LinearGradient tileGlassGrad;
    private LinearGradient dockGlassGrad;
    private LinearGradient slotDividerGrad;
    private LinearGradient eqFillGrad;
    private LinearGradient carPlayDockGrad;
    private LinearGradient gearDockGrad;
    private LinearGradient updateMetalGrad;
    private LinearGradient updateDockGrad;
    // Pre-baked 2010-2018 dimensional glossy weather icon shaders (rebuilt only on resize, 0 allocs per frame)
    private RadialGradient sunGlossGrad;
    private RadialGradient hotSunGlossGrad;
    private RadialGradient partlySunGlossGrad;
    private LinearGradient moonGlossGrad;
    private LinearGradient cloudLightGrad;
    private LinearGradient cloudRainGrad;
    private LinearGradient cloudStormGrad;
    private LinearGradient boltGlossGrad;
    private LinearGradient frostGlossGrad;

    // Pre-baked Smoked-Glass Settings UI shaders & 6 procedural wallpaper preview bitmaps (0 allocs per frame)
    private final Bitmap[] wpPreviewBmps = new Bitmap[6];
    private LinearGradient settingsActiveTabGrad;
    private LinearGradient settingsResetBtnGrad;
    private LinearGradient settingsResetConfirmGrad;
    private LinearGradient settingsCardGrad;
    private LinearGradient settingsSwatchSelGrad;
    private LinearGradient settingsOverVolGrad;
    private LinearGradient settingsAmberPillGrad;
    private LinearGradient settingsDangerGrad;
    private LinearGradient settingsOtaBarGrad;
    private LinearGradient settingsCheckBtnGrad;
    private LinearGradient settingsBlueBadgeGrad;
    private LinearGradient settingsBlueBadgeBrightGrad;
    private LinearGradient settingsSwitchOnGrad;
    private LinearGradient settingsSlashGrad;
    private LinearGradient settingsHeaderDivGrad;
    // Unified Kenwood + Pioneer Smoked-Glass & Frosted-Mist Map HUD unit [0..1] shaders (0 allocs per frame)
    private LinearGradient mapGlassGrad;
    private LinearGradient mapGlassActiveGrad;
    private LinearGradient mapGlassNavGreenGrad;
    private LinearGradient mapGlassAmberGrad;
    private LinearGradient mapGlassCrimsonGrad;
    private LinearGradient mapGlassTopSpecGrad;
    private LinearGradient mapMistGreenGrad;
    private LinearGradient mapMistEtaGrad;
    private LinearGradient mapMistSheerGrad;
    private LinearGradient mapMistActiveGrad;
    private LinearGradient mapMistVeilGrad;
    private LinearGradient mapMistSheerVeilGrad;
    private final RectF rightRailBounds = new RectF();
    private Bitmap activeMapFrostedBmp;
    private final RectF activeMapFrostedBounds = new RectF();

    // Viewport-proportional scale unit (h / 720f) so strokes/radii/text scale identically at any resolution
    private float sc = 1f;

    private long lastTickMs = 0L;
    private boolean animScheduled = false;
    private int lastSyncedOverlay = 0;

    private final Runnable frameRunnable = new Runnable() {
        @Override
        public void run() {
            animScheduled = false;
            long now = SystemClock.uptimeMillis();
            float dt = lastTickMs > 0 ? Math.min(0.05f, Math.max(0.001f, (now - lastTickMs) / 1000f)) : 0.016f;
            lastTickMs = now;

            boolean keepGoing = NativeBridge.nativeTick(dt, now);
            drainRustActions();
            NativeBridge.nativeGetFrameState(fState, iState);
            if (liveMapTileRenderer != null && iState[32] == 0 && iState[1] == 0) {
                double gLat = bridge.getLastLat();
                double gLon = bridge.getLastLon();
                float gBear = fState[4];
                boolean gFix = (iState[14] == 1);
                if (mapZoomMode != MAP_ZOOM_NONE) {
                    LiveMapTileRenderer.MapCamera fsCam = getActiveWorkspaceCamera();
                    if (fsCam != null) {
                        keepGoing |= fsCam.tick(now, gLat, gLon, gBear, gFix);
                    }
                } else {
                    if (iState[74] == 2 && fState[0] < 0.72f) {
                        keepGoing |= liveMapTileRenderer.getMiniCamera().tick(now, gLat, gLon, gBear, gFix);
                    }
                    if (fState[0] > 1.28f) {
                        keepGoing |= liveMapTileRenderer.getPage3Camera().tick(now, gLat, gLon, gBear, gFix);
                    }
                }
                keepGoing |= liveMapTileRenderer.hasActiveTileFades();
                if (navTrafficAlertsEnabled && trafficIncidentManager != null
                        && trafficIncidentManager.getActiveAheadPrompt() != null
                        && (mapZoomMode == MAP_ZOOM_FULLSCREEN || fState[0] > 1.28f)) {
                    keepGoing = true;
                }
            }
            invalidate();

            if (keepGoing) {
                scheduleNextFrame();
            } else {
                lastTickMs = 0L;
            }
        }
    };

    public LauncherView(Context context, SystemBridge bridge, ActionDispatcher dispatcher) {
        super(context);
        this.bridge = bridge;
        this.dispatcher = dispatcher;
        this.density = context.getResources().getDisplayMetrics().density;

        tfLight = Typeface.create("sans-serif-light", Typeface.NORMAL);
        tfRegular = Typeface.create("sans-serif", Typeface.NORMAL);
        tfBold = Typeface.create("sans-serif", Typeface.BOLD);
        tfItalic = Typeface.create("sans-serif", Typeface.ITALIC);
        tfBoldItalic = Typeface.create("sans-serif", Typeface.BOLD_ITALIC);

        initUnitSettingsShaders();

        strokePaint.setStyle(Paint.Style.STROKE);
        dashPaint.setStyle(Paint.Style.STROKE);
        textPaint.setTypeface(tfRegular);

        for (int i = 0; i < strSnap.length; i++) strSnap[i] = "";
        for (int i = 0; i < 7; i++) {
            homePkgs[i] = ""; homeLabels[i] = "";
            page3Pkgs[i] = ""; page3Labels[i] = "";
        }

        setFocusable(true);
        setFocusableInTouchMode(true);

        try {
            BitmapFactory.Options logoOpts = new BitmapFactory.Options();
            logoOpts.inScaled = false;
            brandLogoBitmap = BitmapFactory.decodeResource(context.getResources(), R.drawable.brand_logo, logoOpts);
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w <= 0 || h <= 0) return;
        sc = Math.max(0.55f, h / 720f);
        dashPaint.setPathEffect(new DashPathEffect(new float[]{6f * sc, 5f * sc}, 0f));

        NativeBridge.nativeResize(w, h, density);
        NativeBridge.nativeGetLayoutRects(rects);
        settingsItemCount = NativeBridge.nativeGetSettingsItems(settingsItems) / 5;
        buildCachedShaders();
        syncFromRust();
        rebuildBackgroundBitmap();
    }

    private void buildCachedShaders() {
        // Subtle glossy smoked-glass reflection along the left capacitive rail
        leftRailGrad = new LinearGradient(
                0, 0, Math.max(1f, rects[2]), 0,
                new int[]{0x48383C44, 0x22161A22, 0x00080A0E},
                new float[]{0f, 0.55f, 1f},
                Shader.TileMode.CLAMP);

        // Pure neutral Pioneer smoked-glass panes
        mediaGlassGrad = new LinearGradient(
                0, rects[89], 0, rects[89] + rects[91],
                0x22FFFFFF, 0x16070B12, Shader.TileMode.CLAMP);

        heroFullGlassGrad = new LinearGradient(
                0, rects[265], 0, rects[265] + rects[267],
                0x22FFFFFF, 0x16070B12, Shader.TileMode.CLAMP);

        tileGlassGrad = new LinearGradient(
                0, rects[117], 0, rects[125] + rects[127],
                0x1EFFFFFF, 0x20070B12, Shader.TileMode.CLAMP);

        dockGlassGrad = new LinearGradient(
                0, rects[133], 0, rects[133] + rects[135],
                0x1EFFFFFF, 0x24070B12, Shader.TileMode.CLAMP);

        // Crisp vertical etched glass divider between each of the 7 app slots
        slotDividerGrad = new LinearGradient(
                0, rects[133] + 4f * sc, 0, rects[133] + rects[135] - 4f * sc,
                new int[]{0x04FFFFFF, 0x22FFFFFF, 0x22FFFFFF, 0x04FFFFFF},
                new float[]{0f, 0.14f, 0.86f, 1f},
                Shader.TileMode.CLAMP);

        // Pre-baked gradients aligned to dock icon vertical span (zero per-frame allocs)
        float dockIconTop = rects[133] + rects[135] * 0.135f;
        float dockIconSpan = Math.max(1f, rects[135] * 0.49f);
        float dockIconBot = dockIconTop + dockIconSpan;
        carPlayDockGrad = new LinearGradient(
                0, dockIconTop, 0, dockIconBot,
                0xFF28DB3B, 0xFF04B918, Shader.TileMode.CLAMP);
        gearDockGrad = new LinearGradient(
                0, dockIconTop, 0, dockIconBot,
                0xFFCFD6DE, 0xFF8C96A2, Shader.TileMode.CLAMP);
        updateMetalGrad = new LinearGradient(
                0, dockIconTop, 0, dockIconBot,
                new int[]{0xFFE8EEF6, 0xFFC4CDD8, 0xFF909AA8, 0xFF7A8492},
                new float[]{0f, 0.46f, 0.84f, 1f},
                Shader.TileMode.CLAMP);
        updateDockGrad = new LinearGradient(
                0, dockIconTop + dockIconSpan * 0.25f, 0, dockIconTop + dockIconSpan * 0.82f,
                new int[]{0xFF40C0FF, 0xFF128AF2, 0xFF0862CC},
                new float[]{0f, 0.50f, 1f},
                Shader.TileMode.CLAMP);

        float eqTop = rects[361] + rects[363] * 0.10f;
        float eqBot = rects[361] + rects[363] * 0.885f;
        eqFillGrad = new LinearGradient(
                0, eqTop, 0, Math.max(eqTop + 1f, eqBot),
                0x3638B6FF, 0x02000000, Shader.TileMode.CLAMP);

        // Pre-baked 2010-2018 glossy 3D weather icon shaders anchored to the weather icon zone (zero per-frame allocs)
        float wcL = rects[116], wcT = rects[117], wcW = Math.max(40f, rects[118]), wcH = Math.max(40f, rects[119]);
        float wPad = wcW * 0.058f;
        float wR = Math.max(12f, Math.min(wcH * 0.215f, wcW * 0.140f));
        float wCx = wcL + wPad + wR * 1.04f;
        float wCy = wcT + wcH * 0.3725f;
        float[] triStops = {0f, 0.52f, 1f};

        sunGlossGrad = new RadialGradient(
                wCx - wR * 0.18f, wCy - wR * 0.20f, wR * 0.80f,
                new int[]{0xFFFFF8B0, 0xFFFFCC00, 0xFFE07B00}, triStops, Shader.TileMode.CLAMP);
        hotSunGlossGrad = new RadialGradient(
                wCx - wR * 0.18f, wCy - wR * 0.20f, wR * 0.82f,
                new int[]{0xFFFFF3A8, 0xFFFF8F00, 0xFFD83C0E}, triStops, Shader.TileMode.CLAMP);
        partlySunGlossGrad = new RadialGradient(
                wCx - wR * 0.36f, wCy - wR * 0.36f, wR * 0.58f,
                new int[]{0xFFFFF8B0, 0xFFFFCC00, 0xFFE07B00}, triStops, Shader.TileMode.CLAMP);
        moonGlossGrad = new LinearGradient(
                wCx - wR * 0.65f, wCy - wR * 0.82f, wCx + wR * 0.65f, wCy + wR * 0.82f,
                new int[]{0xFFFFFFFF, 0xFFD8E4F2, 0xFF839AB8}, triStops, Shader.TileMode.CLAMP);
        cloudLightGrad = new LinearGradient(
                0f, wCy - wR * 0.88f, 0f, wCy + wR * 0.66f,
                new int[]{0xFFFFFFFF, 0xFFE4ECF4, 0xFF99ABC0}, triStops, Shader.TileMode.CLAMP);
        cloudRainGrad = new LinearGradient(
                0f, wCy - wR * 0.90f, 0f, wCy + wR * 0.45f,
                new int[]{0xFFCFDCE8, 0xFF8FA4BA, 0xFF596D82}, triStops, Shader.TileMode.CLAMP);
        cloudStormGrad = new LinearGradient(
                0f, wCy - wR * 0.92f, 0f, wCy + wR * 0.42f,
                new int[]{0xFF9EB0C4, 0xFF5D7086, 0xFF334152}, triStops, Shader.TileMode.CLAMP);
        boltGlossGrad = new LinearGradient(
                0f, wCy + wR * 0.08f, 0f, wCy + wR * 1.04f,
                new int[]{0xFFFFFDE0, 0xFFFFD400, 0xFFE68400}, triStops, Shader.TileMode.CLAMP);
        frostGlossGrad = new LinearGradient(
                wCx - wR * 0.70f, wCy - wR * 0.80f, wCx + wR * 0.70f, wCy + wR * 0.80f,
                new int[]{0xFFFFFFFF, 0xFFA2E6FF, 0xFF289CE0}, triStops, Shader.TileMode.CLAMP);

        buildSettingsShellShadersAndPreviews();
    }

    private void initUnitSettingsShaders() {
        // Transparent Pioneer smoked-glass unit [0..1] shaders matching Home widgets (0 allocs per frame)
        settingsActiveTabGrad = new LinearGradient(
                0f, 0f, 1f, 1f,
                new int[]{0x7A1C74E4, 0x5C0A388C, 0x4A052058},
                new float[]{0f, 0.56f, 1f}, Shader.TileMode.CLAMP);
        settingsResetBtnGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                0x36FFFFFF, 0x20070B12, Shader.TileMode.CLAMP);
        settingsResetConfirmGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                0x80902032, 0x6A4C101B, Shader.TileMode.CLAMP);
        settingsCardGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                0x1EFFFFFF, 0x16070B12, Shader.TileMode.CLAMP);
        settingsSwatchSelGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                0x3438B6FF, 0x220A2040, Shader.TileMode.CLAMP);
        settingsOverVolGrad = new LinearGradient(
                0f, 0f, 1f, 0f,
                0x3CFFA726, 0x243A260C, Shader.TileMode.CLAMP);
        settingsAmberPillGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                0xC8B68A2C, 0xB886621A, Shader.TileMode.CLAMP);
        settingsDangerGrad = new LinearGradient(
                0f, 0f, 1f, 0f,
                0x3AE53945, 0x242A0C14, Shader.TileMode.CLAMP);
        settingsOtaBarGrad = new LinearGradient(
                0f, 0f, 1f, 0f,
                new int[]{0x24FFFFFF, 0x18070B12, 0x321456A8},
                new float[]{0f, 0.64f, 1f}, Shader.TileMode.CLAMP);
        settingsCheckBtnGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0xDF2A92F5, 0xD8166CD2, 0xD80F53AE},
                new float[]{0f, 0.56f, 1f}, Shader.TileMode.CLAMP);
        settingsBlueBadgeGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                0xA81B6DC4, 0x98114B8E, Shader.TileMode.CLAMP);
        settingsBlueBadgeBrightGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                0xC02182E2, 0xB0145CB4, Shader.TileMode.CLAMP);
        settingsSwitchOnGrad = new LinearGradient(
                0f, 0f, 1f, 0f,
                0xE8007EF5, 0xEE14A8FF, Shader.TileMode.CLAMP);
        settingsSlashGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                0xFF5CE0FF, 0xFF0D92FF, Shader.TileMode.CLAMP);
        settingsHeaderDivGrad = new LinearGradient(
                0f, 0f, 1f, 0f,
                new int[]{0x10FFFFFF, 0x44FFFFFF, 0x10FFFFFF},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);

        // Unified Kenwood + Pioneer Neutral Smoked-Obsidian Glass (matches Home Media / Weather / Dock 1:1)
        mapGlassGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0xB2141922, 0xBF0B0E14, 0xCA06080D},
                new float[]{0f, 0.44f, 1f}, Shader.TileMode.CLAMP);
        mapGlassActiveGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0xC4113966, 0xCE0A2346, 0xD806152C},
                new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP);
        mapGlassNavGreenGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0xC80A522C, 0xD4063A1E, 0xDE042614},
                new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP);
        mapGlassAmberGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0xBC2B1C0B, 0xC61A1107, 0xD2100A04},
                new float[]{0f, 0.50f, 1f}, Shader.TileMode.CLAMP);
        mapGlassCrimsonGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0xBC3C131C, 0xC6260B12, 0xD218070B},
                new float[]{0f, 0.50f, 1f}, Shader.TileMode.CLAMP);
        mapGlassTopSpecGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0x22FFFFFF, 0x07FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.32f, 1f}, Shader.TileMode.CLAMP);

        // True Frosted-Matte Acrylic Glass Shaders (beta gmap 16):
        // Paired with real 2-pass blurred map backdrop for authentic cloudy frosted glass ("กระจกขุ่น")
        // with effortless automotive legibility over bright daylight, satellite & dark night maps!
        mapMistGreenGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0xBC105834, 0xC80C4529, 0xD208331E},
                new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP);
        mapMistEtaGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0xC217202B, 0xCC111821, 0xD40C1119},
                new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP);
        mapMistSheerGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0xB81C2532, 0xC4141C27, 0xCE0F151E},
                new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP);
        mapMistActiveGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0xC413487E, 0xCE0C325B, 0xD6082140},
                new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP);
        mapMistVeilGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0x22EEF5FC, 0x10E4EEF8, 0x05FFFFFF},
                new float[]{0f, 0.44f, 1f}, Shader.TileMode.CLAMP);
        mapMistSheerVeilGrad = new LinearGradient(
                0f, 0f, 0f, 1f,
                new int[]{0x28F2F7FC, 0x14E6EFF8, 0x06FFFFFF},
                new float[]{0f, 0.46f, 1f}, Shader.TileMode.CLAMP);
    }

    private void buildSettingsShellShadersAndPreviews() {
        // Build 6 procedural wallpaper preview bitmaps once (reused at 60 FPS with 0 per-frame allocs)
        if (wpPreviewBmps[0] == null || wpPreviewBmps[0].isRecycled()) {
            wpPreviewBmps[0] = makeSilkPreviewBitmap(0xFF01040B, 0xFF020E24, 0xFF01040B, 0xFF0B78F0, 0xFF24B8FF, 0xFF9EF2FF);
            wpPreviewBmps[1] = makeSilkPreviewBitmap(0xFF02081C, 0xFF051846, 0xFF020618, 0xFF155BE6, 0xFF2E94FF, 0xFF92D8FF);
            wpPreviewBmps[2] = makeCarbonPreviewBitmap();
            wpPreviewBmps[3] = makeSilkPreviewBitmap(0xFF140206, 0xFF30050F, 0xFF0E0104, 0xFFB8122C, 0xFFF02B48, 0xFFFF96A8);
            wpPreviewBmps[4] = makeSilkPreviewBitmap(0xFF011212, 0xFF032927, 0xFF010E0E, 0xFF0CA08E, 0xFF24DEC6, 0xFFA2FFF2);
            wpPreviewBmps[5] = makeSilkPreviewBitmap(0xFF0E0318, 0xFF200738, 0xFF0A0214, 0xFF8F1EE4, 0xFFCE46FF, 0xFFF4B0FF);
        }
    }

    private static Bitmap makeSilkPreviewBitmap(int bg0, int bg1, int bg2, int mid, int bright, int hot) {
        final int w = 220, h = 106;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        p.setShader(new LinearGradient(0f, 0f, w, h, new int[]{bg0, bg1, bg2}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0f, 0f, w, h, p);

        p.setShader(new RadialGradient(w * 0.24f, h * 0.88f, w * 0.65f,
                new int[]{(mid & 0x00FFFFFF) | 0x8C000000, 0x00000000}, null, Shader.TileMode.CLAMP));
        c.drawRect(0f, 0f, w, h, p);

        p.setShader(new RadialGradient(w * 0.78f, h * 0.18f, w * 0.52f,
                new int[]{(bright & 0x00FFFFFF) | 0x6E000000, 0x00000000}, null, Shader.TileMode.CLAMP));
        c.drawRect(0f, 0f, w, h, p);

        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SCREEN));

        Path ribbon = new Path();
        // Wide luminous aurora veil
        ribbon.reset();
        ribbon.moveTo(-20f, h * 1.08f);
        ribbon.cubicTo(w * 0.22f, h * 0.90f, w * 0.54f, h * 0.56f, w * 0.98f, -h * 0.12f);
        p.setColor((mid & 0x00FFFFFF) | 0x44000000);
        p.setStrokeWidth(36f);
        p.setMaskFilter(new BlurMaskFilter(11f, BlurMaskFilter.Blur.NORMAL));
        c.drawPath(ribbon, p);

        ribbon.reset();
        ribbon.moveTo(-14f, h * 0.96f);
        ribbon.cubicTo(w * 0.26f, h * 0.76f, w * 0.56f, h * 0.30f, w * 1.06f, -h * 0.02f);
        p.setColor((bright & 0x00FFFFFF) | 0x52000000);
        p.setStrokeWidth(22f);
        p.setMaskFilter(new BlurMaskFilter(8f, BlurMaskFilter.Blur.NORMAL));
        c.drawPath(ribbon, p);

        // Crisp glowing diagonal silk strands
        ribbon.reset();
        ribbon.moveTo(-12f, h * 1.02f);
        ribbon.cubicTo(w * 0.25f, h * 0.83f, w * 0.53f, h * 0.48f, w * 0.94f, -h * 0.10f);
        p.setColor((bright & 0x00FFFFFF) | 0x90000000);
        p.setStrokeWidth(7.5f);
        p.setMaskFilter(new BlurMaskFilter(2.8f, BlurMaskFilter.Blur.NORMAL));
        c.drawPath(ribbon, p);

        p.setColor((hot & 0x00FFFFFF) | 0xDC000000);
        p.setStrokeWidth(2.6f);
        p.setMaskFilter(new BlurMaskFilter(0.9f, BlurMaskFilter.Blur.NORMAL));
        c.drawPath(ribbon, p);

        p.setColor(0xEBFFFFFF);
        p.setStrokeWidth(1.1f);
        p.setMaskFilter(null);
        c.drawPath(ribbon, p);

        // Secondary weaving filament
        ribbon.reset();
        ribbon.moveTo(w * 0.05f, h * 1.12f);
        ribbon.cubicTo(w * 0.37f, h * 0.70f, w * 0.67f, h * 0.36f, w * 1.04f, -h * 0.04f);
        p.setColor((bright & 0x00FFFFFF) | 0x76000000);
        p.setStrokeWidth(5.5f);
        p.setMaskFilter(new BlurMaskFilter(2.2f, BlurMaskFilter.Blur.NORMAL));
        c.drawPath(ribbon, p);

        p.setColor((hot & 0x00FFFFFF) | 0xB8000000);
        p.setStrokeWidth(1.6f);
        p.setMaskFilter(null);
        c.drawPath(ribbon, p);

        // Dark OLED corner vignette for crisp edge contrast
        p.setXfermode(null);
        p.setStyle(Paint.Style.FILL);
        p.setShader(new RadialGradient(0f, 0f, w * 0.52f, 0xAD000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(0f, 0f, w, h, p);
        p.setShader(new RadialGradient(w, h, w * 0.50f, 0xB8000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(0f, 0f, w, h, p);
        return bmp;
    }

    private static Bitmap makeCarbonPreviewBitmap() {
        final int w = 220, h = 106;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        Canvas c = new Canvas(bmp);
        c.drawColor(0xFF090B0F);
        Paint p = new Paint();
        final int step = 3;
        for (int y = 0; y < h; y += step) {
            int iy = y / step;
            for (int x = 0; x < w; x += step) {
                int ix = x / step;
                int phase = (ix + iy) & 3;
                int shade = (phase == 0) ? 36 : (phase == 1 ? 25 : (phase == 2 ? 11 : 18));
                p.setColor(Color.rgb(shade, shade + 1, shade + 4));
                c.drawRect(x, y, x + step - 0.3f, y + step - 0.3f, p);
            }
        }
        p.setShader(new LinearGradient(
                0f, h, w, 0f,
                new int[]{0x7A000000, 0x08FFFFFF, 0x2EC8D7EB, 0x06FFFFFF, 0x8F000000},
                new float[]{0f, 0.35f, 0.50f, 0.66f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0f, 0f, w, h, p);
        return bmp;
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(frameRunnable);
        removeCallbacks(mapZoomFrameRunnable);
        disarmPage3LongPress();
        animScheduled = false;
        mapZoomMode = MAP_ZOOM_NONE;
        mapZoomFinishAction = null;
        super.onDetachedFromWindow();
    }

    public void setLiveMapTileRenderer(LiveMapTileRenderer renderer) {
        this.liveMapTileRenderer = renderer;
    }

    public void onMapTileReady() {
        kickAnimation();
        invalidate();
    }

    public void setNativeRouteManager(NativeRouteManager routeManager, Runnable searchTrigger) {
        this.nativeRouteManager = routeManager;
        this.mapSearchTrigger = searchTrigger;
    }

    public void setMapLongPressListener(MapLongPressListener listener) {
        this.mapLongPressListener = listener;
    }

    public void setQuickSearchListener(QuickSearchListener listener) {
        this.quickSearchListener = listener;
    }

    public void setMapLayersTrigger(Runnable trigger) {
        this.mapLayersTrigger = trigger;
    }

    public String getConfiguredMapPackage() {
        return (strSnap != null && strSnap.length > 10 && strSnap[10] != null) ? strSnap[10] : "";
    }

    public void setTrafficIncidentManager(TrafficIncidentManager manager, Runnable reportTrigger) {
        this.trafficIncidentManager = manager;
        this.trafficReportTrigger = reportTrigger;
    }

    public void applyNavDisplayFlags(boolean useMiles, boolean showSpeedo, boolean trafficAlerts) {
        this.navUseMiles = useMiles;
        this.navShowSpeedometer = showSpeedo;
        this.navTrafficAlertsEnabled = trafficAlerts;
    }

    public void handleMapControlAction(String arg) {
        if (liveMapTileRenderer == null || arg == null) return;
        LiveMapTileRenderer.MapCamera p3 = liveMapTileRenderer.getPage3Camera();
        if ("recenter".equals(arg)) {
            p3.recenterOnGps(bridge.getLastLat(), bridge.getLastLon(), true);
            kickAnimation();
        } else if (arg.startsWith("zoom|")) {
            try {
                float targetZ = Float.parseFloat(arg.substring(5));
                p3.stepZoom(targetZ - p3.getZoom());
                kickAnimation();
            } catch (Throwable ignored) {}
        }
    }

    public void setRecentAppsOpen(boolean open) {
        if (this.recentAppsOpen != open) {
            this.recentAppsOpen = open;
            invalidate();
        }
    }

    public int getCurrentPage() {
        return iState[0];
    }

    private LiveMapTileRenderer.MapCamera getActiveWorkspaceCamera() {
        if (liveMapTileRenderer == null) return null;
        if (mapZoomMode != MAP_ZOOM_NONE && !mapFsFromPage3) {
            return liveMapTileRenderer.getMiniCamera();
        }
        return liveMapTileRenderer.getPage3Camera();
    }

    public boolean isBuiltInFullScreenMapActive() {
        return mapZoomMode == MAP_ZOOM_FULLSCREEN || mapZoomMode == MAP_ZOOM_IN;
    }

    public void enterBuiltInFullScreenMap(boolean fromPage3) {
        if (mapZoomMode == MAP_ZOOM_FULLSCREEN || mapZoomMode == MAP_ZOOM_IN) return;
        disarmPage3LongPress();
        activeMapTouchTarget = MAP_TOUCH_NONE;
        activeMapHudBtn = P3_HUD_NONE;
        mapFsFromPage3 = fromPage3;
        RectF origin = getMapZoomSourceRect(fromPage3 ? "page3" : "mini");
        if (origin.width() < 24f || origin.height() < 24f) {
            mapZoomMode = MAP_ZOOM_FULLSCREEN;
            invalidate();
            return;
        }
        removeCallbacks(mapZoomFrameRunnable);
        mapZoomOrigin.set(origin);
        mapZoomMode = MAP_ZOOM_IN;
        mapZoomStartMs = SystemClock.uptimeMillis();
        mapZoomFinishAction = null;
        invalidate();
        postOnAnimation(mapZoomFrameRunnable);
    }

    public void exitBuiltInFullScreenMap() {
        if (mapZoomMode == MAP_ZOOM_NONE || mapZoomMode == MAP_ZOOM_OUT) return;
        disarmPage3LongPress();
        activeMapTouchTarget = MAP_TOUCH_NONE;
        activeMapHudBtn = P3_HUD_NONE;
        RectF target = getMapZoomSourceRect(mapFsFromPage3 ? "page3" : "mini");
        if (target.width() < 24f || target.height() < 24f) {
            cancelMapZoomAnimation();
            return;
        }
        removeCallbacks(mapZoomFrameRunnable);
        mapZoomOrigin.set(target);
        mapZoomMode = MAP_ZOOM_OUT;
        mapZoomStartMs = SystemClock.uptimeMillis();
        mapZoomFinishAction = null;
        invalidate();
        postOnAnimation(mapZoomFrameRunnable);
    }

    public RectF getMapZoomSourceRect(String sourceTag) {
        if ("mini".equals(sourceTag)) {
            return new RectF(rects[464], rects[465], rects[464] + rects[466], rects[465] + rects[467]);
        }
        return new RectF(rects[264], rects[265], rects[264] + rects[266], rects[265] + rects[267]);
    }

    public void startMapZoomIn(RectF sourceRect, Runnable onLaunchReady) {
        if (sourceRect == null || sourceRect.width() < 20f || sourceRect.height() < 20f) {
            if (onLaunchReady != null) onLaunchReady.run();
            return;
        }
        removeCallbacks(mapZoomFrameRunnable);
        mapZoomOrigin.set(sourceRect);
        mapZoomMode = MAP_ZOOM_IN;
        mapZoomStartMs = SystemClock.uptimeMillis();
        mapZoomFinishAction = onLaunchReady;
        invalidate();
        postOnAnimation(mapZoomFrameRunnable);
    }

    public void startMapZoomOut(RectF targetRect) {
        if (targetRect == null || targetRect.width() < 20f || targetRect.height() < 20f) {
            cancelMapZoomAnimation();
            return;
        }
        removeCallbacks(mapZoomFrameRunnable);
        mapZoomOrigin.set(targetRect);
        mapZoomMode = MAP_ZOOM_OUT;
        mapZoomStartMs = SystemClock.uptimeMillis();
        mapZoomFinishAction = null;
        invalidate();
        postOnAnimation(mapZoomFrameRunnable);
    }

    public void cancelMapZoomAnimation() {
        removeCallbacks(mapZoomFrameRunnable);
        mapZoomMode = MAP_ZOOM_NONE;
        mapZoomFinishAction = null;
        invalidate();
    }

    public void setAlbumArt(Bitmap bmp) {
        this.albumArtBitmap = bmp;
        invalidate();
    }

    public void setLiveWallpaperOpaque(boolean opaque) {
        if (this.liveWallpaperOpaque != opaque) {
            this.liveWallpaperOpaque = opaque;
            invalidate();
        }
    }

    public void syncFromRust() {
        NativeBridge.nativeGetFrameState(fState, iState);
        String raw = NativeBridge.nativeGetStringsSnapshot();
        if (raw != null) {
            String[] lines = raw.split("\n", -1);
            int n = Math.min(lines.length, strSnap.length);
            for (int i = 0; i < n; i++) strSnap[i] = lines[i];
            for (int i = 0; i < 7; i++) {
                parseSlotLine(15 + i < lines.length ? lines[15 + i] : "", homePkgs, homeLabels, i);
                parseSlotLine(22 + i < lines.length ? lines[22 + i] : "", page3Pkgs, page3Labels, i);
            }
            bridge.setKnownBtPackages(strSnap[29], strSnap[31], homePkgs[4]);
            bridge.setKnownMapPackage(strSnap[10]);
            bridge.prewarmIcons(homePkgs);
        }
        int curOverlay = iState[1];
        if (curOverlay == 1) {
            settingsItemCount = NativeBridge.nativeGetSettingsItems(settingsItems) / 5;
            if (EditionConfig.IS_CAR_STEREO && iState[62] == 4) {
                bridge.refreshCarBtDiagAsync();
            }
        } else if (curOverlay != lastSyncedOverlay && curOverlay >= 2 && curOverlay <= 7) {
            // Ensure newly installed APKs always appear immediately when opening App Drawer or App Picker
            bridge.loadInstalledAppsAsync();
        }
        lastSyncedOverlay = curOverlay;
        navUseMiles = (iState[81] == 1);
        navShowSpeedometer = (iState[88] != 0);
        navTrafficAlertsEnabled = (iState[90] != 0);
        boolean gpsGlide = false;
        if (liveMapTileRenderer != null && iState[32] == 0) {
            double gLat = bridge.getLastLat();
            double gLon = bridge.getLastLon();
            float gBear = fState[4];
            boolean gFix = (iState[14] == 1);
            if (nativeRouteManager != null) {
                nativeRouteManager.updateLiveGps(gLat, gLon, gFix);
            }
            if (trafficIncidentManager != null) {
                NativeRouteManager.ActiveRoute curRt = (nativeRouteManager != null)
                        ? nativeRouteManager.getActiveRoute() : null;
                TrafficIncidentManager.NearbyAlert voiceAlert =
                        trafficIncidentManager.updateProximityAndAlerts(
                                gLat, gLon, fState[3], gBear, gFix, curRt);
                if (navTrafficAlertsEnabled && voiceAlert != null && nativeRouteManager != null) {
                    nativeRouteManager.speakTrafficHazard(
                            voiceAlert.incident.getVoiceWarningTh(), voiceAlert.distanceMeters);
                }
                if (navTrafficAlertsEnabled && trafficIncidentManager.getActiveAheadPrompt() != null) {
                    gpsGlide = true;
                }
            }
            boolean miniGlide = liveMapTileRenderer.getMiniCamera().onGpsUpdate(gLat, gLon, gBear, gFix);
            boolean p3Glide = liveMapTileRenderer.getPage3Camera().onGpsUpdate(gLat, gLon, gBear, gFix);
            if (iState[1] == 0) {
                gpsGlide = (iState[74] == 2 && fState[0] < 0.72f && miniGlide)
                        || (fState[0] > 1.28f && p3Glide);
            }
        }
        if ((gpsGlide || fState[5] > 0f || (!EditionConfig.IS_CAR_STEREO && fState[6] > 0f)) && !animScheduled) {
            kickAnimation();
        }
    }

    private static void parseSlotLine(String line, String[] pkgs, String[] labels, int idx) {
        if (line == null || line.isEmpty()) {
            pkgs[idx] = "";
            labels[idx] = "";
            return;
        }
        int tab = line.indexOf('\t');
        if (tab >= 0) {
            pkgs[idx] = line.substring(0, tab);
            labels[idx] = line.substring(tab + 1);
        } else {
            pkgs[idx] = line;
            labels[idx] = line;
        }
    }

    public void drainRustActions() {
        while (true) {
            String act = NativeBridge.nativePollAction();
            if (act == null || act.isEmpty()) break;
            int bar = act.indexOf('|');
            if (bar <= 0) continue;
            try {
                int kind = Integer.parseInt(act.substring(0, bar));
                String arg = act.substring(bar + 1);
                dispatcher.dispatch(kind, arg);
            } catch (Throwable ignored) {}
        }
    }

    public void kickAnimation() {
        if (!animScheduled) {
            lastTickMs = SystemClock.uptimeMillis();
            scheduleNextFrame();
        }
    }

    private void scheduleNextFrame() {
        if (!animScheduled) {
            animScheduled = true;
            postOnAnimation(frameRunnable);
        }
    }

    public void rebuildBackgroundBitmap() {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        syncFromRust();
        int bgMode = iState[5];
        String bgPath = strSnap[14];

        if (bgMode == 0 || bgMode == 5) {
            if (bgBitmap != null) {
                bgBitmap.recycle();
                bgBitmap = null;
            }
            invalidate();
            return;
        }

        if (bgMode == 6 && bgPath != null && !bgPath.isEmpty()) {
            File f = new File(bgPath);
            if (f.exists()) {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inPreferredConfig = Bitmap.Config.RGB_565;
                Bitmap loaded = BitmapFactory.decodeFile(bgPath, opts);
                if (loaded != null) {
                    if (bgBitmap != null) bgBitmap.recycle();
                    bgBitmap = loaded;
                    invalidate();
                    return;
                }
            }
        }

        int bw = (bgMode == 2) ? Math.min(w, 1280) : Math.max(320, Math.min(w / 2, 640));
        int bh = (bgMode == 2) ? Math.min(h, 720) : Math.max(180, Math.min(h / 2, 360));
        if (bgBitmap == null || bgBitmap.getWidth() != bw || bgBitmap.getHeight() != bh) {
            if (bgBitmap != null) bgBitmap.recycle();
            bgBitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.RGB_565);
        }
        NativeBridge.nativeRenderBackground(bgBitmap, bgMode);
        invalidate();
    }

    public void releaseBitmaps() {
        if (bgBitmap != null) {
            bgBitmap.recycle();
            bgBitmap = null;
        }
        if (brandLogoBitmap != null) {
            brandLogoBitmap.recycle();
            brandLogoBitmap = null;
        }
        for (int i = 0; i < wpPreviewBmps.length; i++) {
            if (wpPreviewBmps[i] != null) {
                wpPreviewBmps[i].recycle();
                wpPreviewBmps[i] = null;
            }
        }
        albumArtBitmap = null;
    }

    private boolean hitRectIdx(int idx, float x, float y) {
        float rx = rects[idx];
        float ry = rects[idx + 1];
        float rw = rects[idx + 2];
        float rh = rects[idx + 3];
        return rw > 0f && rh > 0f && x >= rx && x <= (rx + rw) && y >= ry && y <= (ry + rh);
    }

    private boolean isPointInActiveMapHud(int hudId, float x, float y) {
        switch (hudId) {
            case P3_HUD_FULLSCREEN: return !page3FullScreenBtnRect.isEmpty() && page3FullScreenBtnRect.contains(x, y);
            case P3_HUD_COMPASS: return !page3CompassBtnRect.isEmpty() && page3CompassBtnRect.contains(x, y);
            case P3_HUD_3D: return !page3Toggle3dBtnRect.isEmpty() && page3Toggle3dBtnRect.contains(x, y);
            case P3_HUD_ZOOM_IN: return !page3ZoomInBtnRect.isEmpty() && page3ZoomInBtnRect.contains(x, y);
            case P3_HUD_ZOOM_OUT: return !page3ZoomOutBtnRect.isEmpty() && page3ZoomOutBtnRect.contains(x, y);
            case P3_HUD_MINI_RECENTER: return !miniRecenterRect.isEmpty() && miniRecenterRect.contains(x, y);
            case P3_HUD_SEARCH: return !page3SearchBtnRect.isEmpty() && page3SearchBtnRect.contains(x, y);
            case P3_HUD_CANCEL_ROUTE: return !page3CancelRouteRect.isEmpty() && page3CancelRouteRect.contains(x, y);
            case P3_HUD_LAYERS: return !page3LayersBtnRect.isEmpty() && page3LayersBtnRect.contains(x, y);
            case P3_HUD_START_NAV: return !page3StartNavBtnRect.isEmpty() && page3StartNavBtnRect.contains(x, y);
            case P3_HUD_VOICE: return !page3VoiceBtnRect.isEmpty() && page3VoiceBtnRect.contains(x, y);
            case P3_HUD_TRAFFIC_REPORT:
                return !page3TrafficBtnRect.isEmpty() && page3TrafficBtnRect.contains(x, y);
            case P3_HUD_HAZARD_PILL:
                return !page3HazardAlertRect.isEmpty() && page3HazardAlertRect.contains(x, y);
            case P3_HUD_ALERT_YES:
                return !page3AlertYesRect.isEmpty() && page3AlertYesRect.contains(x, y);
            case P3_HUD_ALERT_NO:
                return !page3AlertNoRect.isEmpty() && page3AlertNoRect.contains(x, y);
            case P3_HUD_ALERT_CLOSE:
                return !page3AlertCloseRect.isEmpty() && page3AlertCloseRect.contains(x, y);
            case P3_HUD_ALERT_BODY:
                return !page3AlertCardRect.isEmpty() && page3AlertCardRect.contains(x, y);
            case P3_HUD_RECENTER_PILL:
                return !page3RecenterPillRect.isEmpty() && page3RecenterPillRect.contains(x, y);
            case P3_HUD_CLOSED_EXIT:
                return !page3ClosedExitRect.isEmpty() && page3ClosedExitRect.contains(x, y);
            case P3_HUD_CLOSED_CONT:
                return !page3ClosedContRect.isEmpty() && page3ClosedContRect.contains(x, y);
            case P3_HUD_CHIP_0:
                return !page3QuickChipRects[0].isEmpty() && page3QuickChipRects[0].contains(x, y);
            case P3_HUD_CHIP_1:
                return !page3QuickChipRects[1].isEmpty() && page3QuickChipRects[1].contains(x, y);
            case P3_HUD_CHIP_2:
                return !page3QuickChipRects[2].isEmpty() && page3QuickChipRects[2].contains(x, y);
            case P3_HUD_CHIP_3:
                return !page3QuickChipRects[3].isEmpty() && page3QuickChipRects[3].contains(x, y);
            default: return false;
        }
    }

    private void disarmPage3LongPress() {
        if (p3LongPressArmed) {
            p3LongPressArmed = false;
            removeCallbacks(p3LongPressRunnable);
        }
        removeCallbacks(p3SingleTapInspectRunnable);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        final int masked = event.getActionMasked();
        final float x = event.getX();
        final float y = event.getY();

        // Consume touches cleanly while Zoom-In / Zoom-Out animation is running
        if (mapZoomMode == MAP_ZOOM_IN || mapZoomMode == MAP_ZOOM_OUT) {
            return true;
        }

        // Built-in 60 FPS Google Maps touch routing (BOTH Edge-to-Edge Full Screen AND Page 3 / Mini Map!)
        boolean fsOpen = (mapZoomMode == MAP_ZOOM_FULLSCREEN);
        if (liveMapTileRenderer != null && iState[32] == 0 && (fsOpen || (iState[1] == 0 && !recentAppsOpen))) {
            if (masked == MotionEvent.ACTION_DOWN) {
                disarmPage3LongPress();
                activeMapTouchTarget = MAP_TOUCH_NONE;
                activeMapHudBtn = P3_HUD_NONE;

                boolean onPage1Settled = !fsOpen && (iState[0] == 0 && Math.abs(fState[0]) < 0.04f && iState[74] == 2);
                boolean onPage3Settled = !fsOpen && (iState[0] == 2 && Math.abs(fState[0] - 2f) < 0.04f);

                if (onPage1Settled && hitRectIdx(464, x, y) && !hitRectIdx(472, x, y)) {
                    LiveMapTileRenderer.MapCamera miniCam = liveMapTileRenderer.getMiniCamera();
                    if (!miniCam.isFollowingGps() && isPointInActiveMapHud(P3_HUD_MINI_RECENTER, x, y)) {
                        activeMapHudBtn = P3_HUD_MINI_RECENTER;
                        invalidate();
                        return true;
                    }
                    activeMapTouchTarget = MAP_TOUCH_MINI;
                    setRect(activeMapBounds, 464);
                    miniCam.onTouchEvent(event, activeMapBounds);
                    kickAnimation();
                    invalidate();
                    return true;
                }

                if (fsOpen || (onPage3Settled && hitRectIdx(264, x, y))) {
                    if (isPointInActiveMapHud(P3_HUD_ALERT_YES, x, y)) {
                        activeMapHudBtn = P3_HUD_ALERT_YES;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_ALERT_NO, x, y)) {
                        activeMapHudBtn = P3_HUD_ALERT_NO;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_ALERT_CLOSE, x, y)) {
                        activeMapHudBtn = P3_HUD_ALERT_CLOSE;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_ALERT_BODY, x, y)) {
                        activeMapHudBtn = P3_HUD_ALERT_BODY;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_CLOSED_EXIT, x, y)) {
                        activeMapHudBtn = P3_HUD_CLOSED_EXIT;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_CLOSED_CONT, x, y)) {
                        activeMapHudBtn = P3_HUD_CLOSED_CONT;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_RECENTER_PILL, x, y)) {
                        activeMapHudBtn = P3_HUD_RECENTER_PILL;
                        invalidate();
                        return true;
                    }
                    for (int ci = 0; ci < 4; ci++) {
                        int chipId = P3_HUD_CHIP_0 + ci;
                        if (isPointInActiveMapHud(chipId, x, y)) {
                            activeMapHudBtn = chipId;
                            invalidate();
                            return true;
                        }
                    }
                    if (isPointInActiveMapHud(P3_HUD_HAZARD_PILL, x, y)) {
                        activeMapHudBtn = P3_HUD_HAZARD_PILL;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_FULLSCREEN, x, y)) {
                        activeMapHudBtn = P3_HUD_FULLSCREEN;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_START_NAV, x, y)) {
                        activeMapHudBtn = P3_HUD_START_NAV;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_CANCEL_ROUTE, x, y)) {
                        activeMapHudBtn = P3_HUD_CANCEL_ROUTE;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_VOICE, x, y)) {
                        activeMapHudBtn = P3_HUD_VOICE;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_SEARCH, x, y)) {
                        activeMapHudBtn = P3_HUD_SEARCH;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_COMPASS, x, y)) {
                        activeMapHudBtn = P3_HUD_COMPASS;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_3D, x, y)) {
                        activeMapHudBtn = P3_HUD_3D;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_ZOOM_IN, x, y)) {
                        activeMapHudBtn = P3_HUD_ZOOM_IN;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_ZOOM_OUT, x, y)) {
                        activeMapHudBtn = P3_HUD_ZOOM_OUT;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_LAYERS, x, y)) {
                        activeMapHudBtn = P3_HUD_LAYERS;
                        invalidate();
                        return true;
                    }
                    if (isPointInActiveMapHud(P3_HUD_TRAFFIC_REPORT, x, y)) {
                        activeMapHudBtn = P3_HUD_TRAFFIC_REPORT;
                        invalidate();
                        return true;
                    }
                    activeMapTouchTarget = MAP_TOUCH_PAGE3;
                    if (fsOpen) {
                        activeMapBounds.set(0f, 0f, getWidth(), getHeight());
                    } else {
                        setRect(activeMapBounds, 264);
                    }
                    LiveMapTileRenderer.MapCamera cam = getActiveWorkspaceCamera();
                    if (cam != null) {
                        cam.onTouchEvent(event, activeMapBounds);
                    }
                    if (nativeRouteManager != null) {
                        p3LongPressX = x;
                        p3LongPressY = y;
                        p3TouchDownX = x;
                        p3TouchDownY = y;
                        p3TouchMoved = false;
                        p3LongPressArmed = true;
                        postDelayed(p3LongPressRunnable, 500L);
                    }
                    kickAnimation();
                    invalidate();
                    return true;
                }
            } else if (activeMapHudBtn != P3_HUD_NONE) {
                if (masked == MotionEvent.ACTION_UP) {
                    int btn = activeMapHudBtn;
                    activeMapHudBtn = P3_HUD_NONE;
                    if (isPointInActiveMapHud(btn, x, y)) {
                        LiveMapTileRenderer.MapCamera wsCam = getActiveWorkspaceCamera();
                        if (btn == P3_HUD_FULLSCREEN) {
                            if (fsOpen) {
                                exitBuiltInFullScreenMap();
                            } else {
                                enterBuiltInFullScreenMap(true);
                            }
                            return true;
                        } else if (btn == P3_HUD_START_NAV) {
                            if (nativeRouteManager != null && nativeRouteManager.startActiveNavigation()) {
                                if (wsCam != null) {
                                    wsCam.startActiveNavigation(bridge.getLastLat(), bridge.getLastLon(), fState[4], 16.8f);
                                }
                                liveMapTileRenderer.getMiniCamera().startActiveNavigation(
                                        bridge.getLastLat(), bridge.getLastLon(), fState[4], 15.2f);
                                bridge.startLocationUpdates();
                            }
                        } else if (btn == P3_HUD_VOICE) {
                            if (nativeRouteManager != null) {
                                boolean mutedNow = nativeRouteManager.toggleVoiceMute();
                                NativeBridge.nativeSyncNavQuickState(
                                        liveMapTileRenderer.getMapLayer(),
                                        liveMapTileRenderer.is3dEnabled(),
                                        nativeRouteManager.getVoiceMode());
                                syncFromRust();
                                try {
                                    android.widget.Toast.makeText(getContext(),
                                            mutedNow ? "ปิดเสียงนำทาง" : "เปิดเสียงนำทางภาษาไทย",
                                            android.widget.Toast.LENGTH_SHORT).show();
                                } catch (Throwable ignored) {}
                            }
                        } else if (btn == P3_HUD_SEARCH) {
                            if (mapSearchTrigger != null) mapSearchTrigger.run();
                        } else if (btn == P3_HUD_CANCEL_ROUTE) {
                            if (nativeRouteManager != null) nativeRouteManager.clearRoute();
                        } else if (btn == P3_HUD_COMPASS) {
                            if (wsCam != null) {
                                wsCam.onCompassOrRecenterTapped(bridge.getLastLat(), bridge.getLastLon(), fState[4]);
                            }
                            bridge.startLocationUpdates();
                        } else if (btn == P3_HUD_3D) {
                            boolean is3dNow = liveMapTileRenderer.toggle3dMode();
                            NativeBridge.nativeSyncNavQuickState(
                                    liveMapTileRenderer.getMapLayer(),
                                    is3dNow,
                                    nativeRouteManager != null ? nativeRouteManager.getVoiceMode() : 0);
                            syncFromRust();
                            try {
                                android.widget.Toast.makeText(getContext(),
                                        is3dNow ? "มุมมองแผนที่ 3 มิติ (3D)" : "มุมมองแผนที่ 2 มิติ (2D)",
                                        android.widget.Toast.LENGTH_SHORT).show();
                            } catch (Throwable ignored) {}
                        } else if (btn == P3_HUD_ZOOM_IN) {
                            if (wsCam != null) wsCam.stepZoom(1.0f);
                        } else if (btn == P3_HUD_ZOOM_OUT) {
                            if (wsCam != null) wsCam.stepZoom(-1.0f);
                        } else if (btn == P3_HUD_LAYERS) {
                            if (mapLayersTrigger != null) {
                                mapLayersTrigger.run();
                            } else {
                                String nextLbl = liveMapTileRenderer.cycleMapLayer();
                                NativeBridge.nativeSyncNavQuickState(
                                        liveMapTileRenderer.getMapLayer(),
                                        liveMapTileRenderer.is3dEnabled(),
                                        nativeRouteManager != null ? nativeRouteManager.getVoiceMode() : 0);
                                syncFromRust();
                                try {
                                    android.widget.Toast.makeText(getContext(),
                                            "Google Maps: " + nextLbl, android.widget.Toast.LENGTH_SHORT).show();
                                } catch (Throwable ignored) {}
                            }
                        } else if (btn == P3_HUD_RECENTER_PILL) {
                            if (wsCam != null) {
                                wsCam.recenterOnGps(bridge.getLastLat(), bridge.getLastLon(), false);
                            }
                            bridge.startLocationUpdates();
                        } else if (btn == P3_HUD_CLOSED_EXIT) {
                            if (nativeRouteManager != null) nativeRouteManager.clearRoute();
                        } else if (btn == P3_HUD_CLOSED_CONT) {
                            if (nativeRouteManager != null) nativeRouteManager.dismissClosedArrivalWarning();
                        } else if (btn >= P3_HUD_CHIP_0 && btn <= P3_HUD_CHIP_3) {
                            int ci = btn - P3_HUD_CHIP_0;
                            if (quickSearchListener != null) {
                                quickSearchListener.onQuickSearch(MAP_QUICK_CHIPS[ci][1]);
                            } else if (mapSearchTrigger != null) {
                                mapSearchTrigger.run();
                            }
                        } else if (btn == P3_HUD_TRAFFIC_REPORT) {
                            if (trafficReportTrigger != null) trafficReportTrigger.run();
                        } else if (btn == P3_HUD_HAZARD_PILL) {
                            if (trafficIncidentManager != null) {
                                TrafficIncidentManager.NearbyAlert na = trafficIncidentManager.getActiveNearbyAlert();
                                if (na != null && na.incident != null) {
                                    trafficIncidentManager.openPromptForIncident(
                                            na.incident, bridge.getLastLat(), bridge.getLastLon());
                                } else if (trafficReportTrigger != null) {
                                    trafficReportTrigger.run();
                                }
                            }
                        } else if (btn == P3_HUD_ALERT_YES) {
                            if (trafficIncidentManager != null) {
                                String fb = trafficIncidentManager.voteActivePromptYes(
                                        bridge.getLastLat(), bridge.getLastLon());
                                if (fb != null && !fb.isEmpty()) {
                                    try {
                                        android.widget.Toast.makeText(getContext(), fb, android.widget.Toast.LENGTH_SHORT).show();
                                    } catch (Throwable ignored) {}
                                }
                            }
                        } else if (btn == P3_HUD_ALERT_NO) {
                            if (trafficIncidentManager != null) {
                                String fb = trafficIncidentManager.voteActivePromptNo();
                                if (fb != null && !fb.isEmpty()) {
                                    try {
                                        android.widget.Toast.makeText(getContext(), fb, android.widget.Toast.LENGTH_SHORT).show();
                                    } catch (Throwable ignored) {}
                                }
                            }
                        } else if (btn == P3_HUD_ALERT_CLOSE) {
                            if (trafficIncidentManager != null) {
                                trafficIncidentManager.snoozeActivePrompt();
                            }
                        } else if (btn == P3_HUD_ALERT_BODY) {
                            // Deliberately absorb stray tap on alert card surface without moving map
                        } else if (btn == P3_HUD_MINI_RECENTER) {
                            liveMapTileRenderer.getMiniCamera().recenterOnGps(
                                    bridge.getLastLat(), bridge.getLastLon(), true);
                            bridge.startLocationUpdates();
                        }
                        kickAnimation();
                    }
                    invalidate();
                    return true;
                } else if (masked == MotionEvent.ACTION_CANCEL) {
                    activeMapHudBtn = P3_HUD_NONE;
                    invalidate();
                    return true;
                }
                return true;
            } else if (activeMapTouchTarget != MAP_TOUCH_NONE) {
                boolean wasTapBeforeUp = (activeMapTouchTarget == MAP_TOUCH_PAGE3 && !p3TouchMoved && p3LongPressArmed);
                if (!p3TouchMoved) {
                    float tdx = x - p3TouchDownX;
                    float tdy = y - p3TouchDownY;
                    if (masked == MotionEvent.ACTION_POINTER_DOWN
                            || (tdx * tdx + tdy * tdy) > (12f * density) * (12f * density)) {
                        p3TouchMoved = true;
                        wasTapBeforeUp = false;
                    }
                }
                if (p3LongPressArmed) {
                    float mdx = x - p3LongPressX;
                    float mdy = y - p3LongPressY;
                    if (masked == MotionEvent.ACTION_POINTER_DOWN
                            || masked == MotionEvent.ACTION_UP
                            || masked == MotionEvent.ACTION_CANCEL
                            || (mdx * mdx + mdy * mdy) > (16f * density) * (16f * density)) {
                        disarmPage3LongPress();
                    }
                }
                LiveMapTileRenderer.MapCamera cam = (activeMapTouchTarget == MAP_TOUCH_MINI)
                        ? liveMapTileRenderer.getMiniCamera()
                        : getActiveWorkspaceCamera();
                int camTapRes = 0;
                if (cam != null) {
                    camTapRes = cam.onTouchEvent(event, activeMapBounds);
                }
                if (masked == MotionEvent.ACTION_UP) {
                    if (wasTapBeforeUp && cam != null) {
                        boolean handledTap = false;
                        NativeRouteManager.ActiveRoute curRt = (nativeRouteManager != null)
                                ? nativeRouteManager.getActiveRoute() : null;
                        // 1. Alternate Route Pill tap -> switch primary route immediately!
                        if (curRt != null && nativeRouteManager != null) {
                            int hitAlt = liveMapTileRenderer.findTappedAltRoute(x, y, activeMapBounds, cam, curRt);
                            if (hitAlt >= 0 && nativeRouteManager.selectAlternateRoute(hitAlt)) {
                                handledTap = true;
                                try {
                                    android.widget.Toast.makeText(getContext(),
                                            "เปลี่ยนเป็นเส้นทางเลือกแล้ว", android.widget.Toast.LENGTH_SHORT).show();
                                } catch (Throwable ignored) {}
                            }
                        }
                        // 2. Incident / Road Sign warning pin tap -> open Google Maps Yes/No alert card
                        if (!handledTap && trafficIncidentManager != null) {
                            List<TrafficIncidentManager.Incident> incSnap =
                                    trafficIncidentManager.getActiveIncidentsSnapshot();
                            TrafficIncidentManager.Incident hitInc = liveMapTileRenderer.findTappedIncident(
                                    x, y, activeMapBounds, cam, incSnap);
                            if (hitInc != null) {
                                trafficIncidentManager.openPromptForIncident(
                                        hitInc, bridge.getLastLat(), bridge.getLastLon());
                                handledTap = true;
                            } else if (curRt != null) {
                                NativeRouteManager.RoadSign hitSign = liveMapTileRenderer.findTappedRoadSign(
                                        x, y, activeMapBounds, cam, curRt);
                                if (hitSign != null) {
                                    trafficIncidentManager.openPromptForRoadSign(
                                            hitSign, bridge.getLastLat(), bridge.getLastLon());
                                    handledTap = true;
                                }
                            }
                        }
                        // 3. Single-tap on Google Maps POI/road (debounced 250ms so double-tap zoom works cleanly!)
                        if (!handledTap && camTapRes == 1 && mapLongPressListener != null) {
                            p3SingleTapX = x;
                            p3SingleTapY = y;
                            removeCallbacks(p3SingleTapInspectRunnable);
                            postDelayed(p3SingleTapInspectRunnable, 250L);
                        }
                    }
                    activeMapTouchTarget = MAP_TOUCH_NONE;
                } else if (masked == MotionEvent.ACTION_CANCEL) {
                    activeMapTouchTarget = MAP_TOUCH_NONE;
                }
                kickAnimation();
                invalidate();
                return true;
            } else if (fsOpen) {
                return true;
            }
        } else {
            disarmPage3LongPress();
            activeMapTouchTarget = MAP_TOUCH_NONE;
            activeMapHudBtn = P3_HUD_NONE;
        }

        int act;
        switch (masked) {
            case MotionEvent.ACTION_DOWN: act = 0; break;
            case MotionEvent.ACTION_MOVE: act = 1; break;
            case MotionEvent.ACTION_UP: act = 2; break;
            default: act = 3; break;
        }
        long now = SystemClock.uptimeMillis();
        NativeBridge.nativeOnTouch(act, x, y, now);
        drainRustActions();
        syncFromRust();
        kickAnimation();
        invalidate();
        return true;
    }

    // =========================================================================
    // Main Hardware-Accelerated Render Pass
    // =========================================================================

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        // Display Blackout / Screen Off mode: pure #000000 with zero UI overdraw (tap anywhere to wake)
        if (iState[32] == 1) {
            canvas.drawColor(Color.BLACK);
            return;
        }

        // Edge-to-Edge Built-In Full-Screen Google Maps App Mode (0% launcher overdraw!)
        if (mapZoomMode == MAP_ZOOM_FULLSCREEN) {
            fullScreenBoundsTmp.set(0f, 0f, w, h);
            drawGoogleMapsWorkspace(canvas, fullScreenBoundsTmp, 0f, true, true);
            if (!EditionConfig.IS_CAR_STEREO && fState[6] > 0f) {
                drawVolumeOsd(canvas);
            }
            if (fState[5] > 0f && strSnap[13] != null && !strSnap[13].isEmpty()) {
                drawToast(canvas, strSnap[13], Math.min(1f, fState[5] * 2.5f));
            }
            return;
        }

        // 1. Background Layer (Transparent when Live Wallpaper renders underneath; Pure Black #000000 by default)
        if (!liveWallpaperOpaque && iState[67] != 1) {
            int bgMode = iState[5];
            if (bgMode == 0) {
                canvas.drawColor(Color.BLACK);
            } else if (bgMode == 5) {
                canvas.drawColor(iState[6] | 0xFF000000);
            } else if (bgBitmap != null && !bgBitmap.isRecycled()) {
                // True aspect-fill (CENTER_CROP) so custom Gallery wallpapers ALWAYS fit any screen ratio with zero stretch
                int bw = bgBitmap.getWidth();
                int bh = bgBitmap.getHeight();
                if (bw > 0 && bh > 0) {
                    float viewAspect = (float) w / h;
                    float bmpAspect = (float) bw / bh;
                    if (bmpAspect > viewAspect) {
                        int cropW = Math.max(1, Math.round(bh * viewAspect));
                        int left = (bw - cropW) / 2;
                        bgSrcRect.set(left, 0, left + cropW, bh);
                    } else {
                        int cropH = Math.max(1, Math.round(bw / viewAspect));
                        int top = (bh - cropH) / 2;
                        bgSrcRect.set(0, top, bw, top + cropH);
                    }
                    rTmp.set(0, 0, w, h);
                    canvas.drawBitmap(bgBitmap, bgSrcRect, rTmp, bmpPaint);
                } else {
                    rTmp.set(0, 0, w, h);
                    canvas.drawBitmap(bgBitmap, null, rTmp, bmpPaint);
                }
            } else {
                canvas.drawColor(Color.BLACK);
            }
        }

        // 2. 5-Button Icon-Only Left Capacitive Rail
        drawLeftRail(canvas);

        // 3. Top Header Bar (Driver-os logo left + Date/Clock flush far-right)
        drawTopBar(canvas);

        int overlay = iState[1];

        // 4. Swipable 3-Page Viewport (skipped when full-viewport Settings cockpit is open to avoid overdraw)
        if (overlay != 1) {
            float pvX = rects[52], pvY = rects[53], pvW = rects[54], pvH = rects[55];
            float scrollX = fState[0];

            canvas.save();
            canvas.clipRect(pvX - 4f, pvY - 4f, pvX + pvW + 4f, pvY + pvH + 4f);
            for (int page = 0; page < 3; page++) {
                float offset = (page - scrollX) * (pvW + 24f * sc);
                if (Math.abs(offset) > pvW + 40f * sc) continue;
                canvas.save();
                canvas.translate(offset, 0f);
                if (page == 0) drawPage1Home(canvas);
                else if (page == 1) drawPage2EqDsp(canvas);
                else drawPage3MapApps(canvas);
                canvas.restore();
            }
            canvas.restore();
        }

        // 5. Bottom Pagination Bar (3 Dots left, < 1/3 > right)
        drawBottomBar(canvas);

        // 6. Active Overlay: Redesigned Sapphire Glass Settings Cockpit OR App Drawer / App Picker Modal
        if (overlay == 1) {
            drawSettingsCockpit(canvas);
        } else if (overlay != 0) {
            drawOverlay(canvas, overlay);
        }

        // 7. Standard Edition Top-Center Volume OSD (suppressed on Car Stereo) & Toast
        if (!EditionConfig.IS_CAR_STEREO && fState[6] > 0f) {
            drawVolumeOsd(canvas);
        }
        if (fState[5] > 0f && strSnap[13] != null && !strSnap[13].isEmpty()) {
            drawToast(canvas, strSnap[13], Math.min(1f, fState[5] * 2.5f));
        }

        // 8. Hardware-Accelerated Zoom-In / Zoom-Out Full-Screen Google Maps Transition
        if (mapZoomMode == MAP_ZOOM_IN || mapZoomMode == MAP_ZOOM_OUT) {
            drawMapZoomTransitionOverlay(canvas, w, h);
        }
    }

    private void drawMapZoomTransitionOverlay(Canvas canvas, int viewW, int viewH) {
        long dur = (mapZoomMode == MAP_ZOOM_IN) ? MAP_ZOOM_IN_MS : MAP_ZOOM_OUT_MS;
        float rawT = Math.max(0f, Math.min(1f, (SystemClock.uptimeMillis() - mapZoomStartMs) / (float) dur));
        // Smooth automotive cubic ease-out
        float inv = 1f - rawT;
        float eased = 1f - inv * inv * inv;
        float expand = (mapZoomMode == MAP_ZOOM_IN) ? eased : (1f - eased);

        // Soft background scrim fades smoothly in/out during transition
        int scrimA = Math.round(expand * 238f);
        fillPaint.setShader(null);
        fillPaint.setColor((scrimA << 24) | 0x05080F);
        canvas.drawRect(0f, 0f, viewW, viewH, fillPaint);

        // Interpolate exact card bounds <-> 100% full-screen bounds
        float left = mapZoomOrigin.left * (1f - expand);
        float top = mapZoomOrigin.top * (1f - expand);
        float right = mapZoomOrigin.right + (viewW - mapZoomOrigin.right) * expand;
        float bottom = mapZoomOrigin.bottom + (viewH - mapZoomOrigin.bottom) * expand;
        float rad = Math.max(0f, (18f * sc) * (1f - expand));
        mapZoomCur.set(left, top, right, bottom);

        if (liveMapTileRenderer != null) {
            LiveMapTileRenderer.MapCamera cam = getActiveWorkspaceCamera();
            NativeRouteManager.ActiveRoute activeRt = (nativeRouteManager != null)
                    ? nativeRouteManager.getActiveRoute() : null;
            List<TrafficIncidentManager.Incident> incList = (trafficIncidentManager != null)
                    ? trafficIncidentManager.getActiveIncidentsSnapshot() : null;
            liveMapTileRenderer.drawInteractiveMap(
                    canvas,
                    mapZoomCur,
                    rad,
                    cam,
                    bridge.getLastLat(),
                    bridge.getLastLon(),
                    fState[4],
                    iState[14] == 1,
                    false,
                    activeRt,
                    incList);
        } else {
            fillPaint.setColor(0xFF0A111B);
            canvas.drawRoundRect(mapZoomCur, rad, rad, fillPaint);
        }

        // Restrained luminous instrument border that settles cleanly into fullscreen / card rim
        int rimA = Math.round((1f - Math.abs(expand - 0.5f) * 1.6f) * 195f);
        if (rimA > 8) {
            strokePaint.setShader(null);
            strokePaint.setColor((rimA << 24) | 0x38B6FF);
            strokePaint.setStrokeWidth(Math.max(1.5f, 2.2f * sc));
            canvas.drawRoundRect(mapZoomCur, rad, rad, strokePaint);
        }
    }

    // -------------------------------------------------------------------------
    // 5-Button Icon-Only Left Capacitive Rail (Screen Off, Recent Apps, App Grid, Vol+, Vol-)
    // -------------------------------------------------------------------------

    private void drawLeftRail(Canvas canvas) {
        setRect(rTmp, 0);
        if (leftRailGrad != null) {
            fillPaint.setShader(leftRailGrad);
            canvas.drawRect(rTmp, fillPaint);
            fillPaint.setShader(null);
        }

        int overlay = iState[1];
        int pressed = iState[4];
        float screenH = Math.max(360f, rects[3]);

        // Top-left live Wi-Fi signal status icon (aligned vertically with Driver-os logo & clock)
        setRect(rTmp, 452);
        if (rTmp.width() > 10f && rTmp.height() > 10f) {
            drawWifiStatusGlyph(canvas, rTmp.centerX(), rTmp.centerY(), screenH, iState[51]);
        }

        for (int i = 0; i < 5; i++) {
            setRect(rTmp, 4 + i * 4);
            boolean isPressed = (pressed == i);
            boolean active = (overlay == 2 && i == 2);

            if (isPressed || active) {
                fillPaint.setShader(null);
                fillPaint.setColor(isPressed ? 0x28FFFFFF : 0x1AFFFFFF);
                float padX = rTmp.width() * 0.14f;
                float padY = rTmp.height() * 0.10f;
                canvas.drawRoundRect(
                        rTmp.left + padX, rTmp.top + padY,
                        rTmp.right - padX, rTmp.bottom - padY,
                        10f * sc, 10f * sc, fillPaint);
            }

            float cx = rTmp.centerX();
            float cy = rTmp.centerY();
            int fg = (isPressed || active) ? 0xFFFFFFFF : 0xF0FFFFFF;
            drawLeftRailGlyph(canvas, i, cx, cy, screenH, fg);
        }
    }

    private void drawWifiStatusGlyph(Canvas c, float cx, float cy, float screenH, int level) {
        // Real head-unit Wi-Fi signal icon: -1=OFF (dim+slash), 0=ON/disconnected (all dim), 1..4=signal arcs
        float maxR = screenH * 0.032f;
        float dotY = cy + maxR * 0.42f;
        float sw = Math.max(2.0f, screenH * 0.0040f);
        int litColor = 0xF5FFFFFF;
        int dimColor = (level < 0) ? 0x38FFFFFF : 0x3EFFFFFF;

        fillPaint.setShader(null);
        fillPaint.setColor(level >= 1 ? litColor : dimColor);
        c.drawCircle(cx, dotY, Math.max(2.2f, sw * 0.72f), fillPaint);

        strokePaint.setShader(null);
        strokePaint.setStrokeWidth(sw);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);

        float r1 = maxR * 0.42f;
        rTmp3.set(cx - r1, dotY - r1, cx + r1, dotY + r1);
        strokePaint.setColor(level >= 2 ? litColor : dimColor);
        c.drawArc(rTmp3, -135f, 90f, false, strokePaint);

        float r2 = maxR * 0.72f;
        rTmp3.set(cx - r2, dotY - r2, cx + r2, dotY + r2);
        strokePaint.setColor(level >= 3 ? litColor : dimColor);
        c.drawArc(rTmp3, -135f, 90f, false, strokePaint);

        float r3 = maxR * 1.02f;
        rTmp3.set(cx - r3, dotY - r3, cx + r3, dotY + r3);
        strokePaint.setColor(level >= 4 ? litColor : dimColor);
        c.drawArc(rTmp3, -135f, 90f, false, strokePaint);

        if (level < 0) {
            // Diagonal slash when Wi-Fi is turned OFF
            strokePaint.setColor(0xA8FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.8f, sw * 0.88f));
            c.drawLine(cx - maxR * 0.68f, dotY - maxR * 0.96f, cx + maxR * 0.68f, dotY + maxR * 0.14f, strokePaint);
        }
    }

    private void drawLeftRailGlyph(Canvas c, int idx, float cx, float cy, float screenH, int color) {
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        switch (idx) {
            case 0: { // Screen Off / Display Blackout (Automotive Power icon)
                float pr = screenH * 0.0215f;
                float sw = Math.max(2.2f, screenH * 0.0044f);
                strokePaint.setStrokeWidth(sw);
                strokePaint.setStrokeCap(Paint.Cap.ROUND);
                float arcCy = cy + pr * 0.08f;
                rTmp3.set(cx - pr, arcCy - pr, cx + pr, arcCy + pr);
                c.drawArc(rTmp3, -52f, 284f, false, strokePaint);
                c.drawLine(cx, cy - pr * 1.12f, cx, cy - pr * 0.08f, strokePaint);
                break;
            }
            case 1: { // Overlapping Tilted Cards (Recent Apps, clean occlusion)
                float ch = screenH * 0.052f;
                float cw = screenH * 0.040f;
                strokePaint.setStrokeWidth(Math.max(2.0f, screenH * 0.0038f));
                // Front slanted card (left-lower)
                pathTmp.reset();
                pathTmp.moveTo(cx - cw * 0.44f, cy - ch * 0.36f);
                pathTmp.lineTo(cx + cw * 0.04f, cy - ch * 0.12f);
                pathTmp.lineTo(cx + cw * 0.04f, cy + ch * 0.48f);
                pathTmp.lineTo(cx - cw * 0.44f, cy + ch * 0.22f);
                pathTmp.close();
                c.drawPath(pathTmp, strokePaint);
                // Back slanted card (right-upper, occluded behind front card)
                pathTmp.reset();
                pathTmp.moveTo(cx - cw * 0.14f, cy - ch * 0.21f);
                pathTmp.lineTo(cx - cw * 0.14f, cy - ch * 0.46f);
                pathTmp.lineTo(cx + cw * 0.38f, cy - ch * 0.20f);
                pathTmp.lineTo(cx + cw * 0.38f, cy + ch * 0.38f);
                pathTmp.lineTo(cx + cw * 0.04f, cy + ch * 0.20f);
                c.drawPath(pathTmp, strokePaint);
                break;
            }
            case 2: { // Pioneer Asymmetric App Drawer Grid
                float gs = screenH * 0.041f;
                float colW = gs * 0.275f;
                float gap = gs * 0.0875f;
                float x0 = cx - gs * 0.5f;
                float y0 = cy - gs * 0.5f;
                float cr = gs * 0.045f;
                // Top row: 3 equal squares
                for (int col = 0; col < 3; col++) {
                    float lx = x0 + col * (colW + gap);
                    c.drawRoundRect(lx, y0, lx + colW, y0 + colW, cr, cr, fillPaint);
                }
                // Bottom section: col 0 & col 2 tall vertical bars; col 1 two stacked squares
                float by = y0 + colW + gap;
                float tallH = gs - (colW + gap);
                c.drawRoundRect(x0, by, x0 + colW, by + tallH, cr, cr, fillPaint);
                float midX = x0 + colW + gap;
                c.drawRoundRect(midX, by, midX + colW, by + colW, cr, cr, fillPaint);
                float midY2 = by + colW + gap;
                c.drawRoundRect(midX, midY2, midX + colW, by + tallH, cr, cr, fillPaint);
                float rightX = x0 + 2f * (colW + gap);
                c.drawRoundRect(rightX, by, rightX + colW, by + tallH, cr, cr, fillPaint);
                break;
            }
            case 3: { // Volume +
                float ps = screenH * 0.0175f;
                strokePaint.setStrokeWidth(Math.max(2.2f, screenH * 0.0052f));
                strokePaint.setStrokeCap(Paint.Cap.BUTT);
                c.drawLine(cx - ps, cy, cx + ps, cy, strokePaint);
                c.drawLine(cx, cy - ps, cx, cy + ps, strokePaint);
                strokePaint.setStrokeCap(Paint.Cap.ROUND);
                break;
            }
            case 4: { // Volume -
                float ms = screenH * 0.0170f;
                strokePaint.setStrokeWidth(Math.max(2.2f, screenH * 0.0052f));
                strokePaint.setStrokeCap(Paint.Cap.BUTT);
                c.drawLine(cx - ms, cy, cx + ms, cy, strokePaint);
                strokePaint.setStrokeCap(Paint.Cap.ROUND);
                break;
            }
        }
    }

    // -------------------------------------------------------------------------
    // Top Header Bar (Driver-os Logo left + Date/Clock flush far right)
    // -------------------------------------------------------------------------

    private void drawTopBar(Canvas canvas) {
        float topH = rects[39];

        // 1. Crisp Driver-os Stacked Emblem + Wordmark Logo aligned flush-left to Album Art edge
        setRect(rTmp, 40);
        if (brandLogoBitmap != null && !brandLogoBitmap.isRecycled()) {
            float aspect = (float) brandLogoBitmap.getWidth() / Math.max(1f, (float) brandLogoBitmap.getHeight());
            float maxW = Math.max(40f, rTmp.width());
            float drawH = Math.min(topH * 0.72f, maxW / aspect);
            float drawW = drawH * aspect;
            float cy = rTmp.centerY();
            rTmp2.set(rTmp.left, cy - drawH * 0.5f, rTmp.left + drawW, cy + drawH * 0.5f);
            canvas.drawBitmap(brandLogoBitmap, null, rTmp2, bmpPaint);
        } else {
            textPaint.setTypeface(tfBold);
            textPaint.setTextScaleX(1.24f);
            textPaint.setTextSkewX(-0.24f);
            textPaint.setColor(0xF8FFFFFF);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setLetterSpacing(0.01f);
            textPaint.setTextSize(topH * 0.365f);
            String brand = (strSnap[0] == null || strSnap[0].isEmpty()) ? "Driver-os" : strSnap[0];
            canvasDrawCenteredText(canvas, brand, rTmp.left, rTmp.centerY());
            textPaint.setTextScaleX(1.0f);
            textPaint.setTextSkewX(0f);
            textPaint.setLetterSpacing(0f);
            textPaint.setTypeface(tfRegular);
        }

        // 2. Far-Right Date Stack (26/12 over Sat) + Large Crisp Clock (16:50)
        setRect(rTmp, 44);
        if (rTmp.width() > 20f) {
            dateTmp.setTime(System.currentTimeMillis());
            String timeStr = (iState[17] == 1) ? fmtTime24.format(dateTmp) : fmtTime12.format(dateTmp);
            String dateStr = fmtDate.format(dateTmp);
            String dayStr = fmtDay.format(dateTmp);

            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(0xFFFFFFFF);
            textPaint.setTextSize(topH * 0.65f);
            canvasDrawCenteredText(canvas, timeStr, rTmp.right, rTmp.centerY());
            float timeW = textPaint.measureText(timeStr);

            float dateRightX = rTmp.right - timeW - topH * 0.14f;
            textPaint.setColor(0xDCE4ECF4);
            textPaint.setTextSize(topH * 0.255f);
            canvas.drawText(dateStr, dateRightX, rTmp.centerY() - topH * 0.03f, textPaint);
            canvas.drawText(dayStr, dateRightX, rTmp.centerY() + topH * 0.26f, textPaint);
        }
    }

    // -------------------------------------------------------------------------
    // Shared Crystal Neutral Pioneer Smoked-Glass Panel
    // -------------------------------------------------------------------------

    private void drawSmokedGlass(Canvas c, RectF r, float rad, Shader grad, int borderColor) {
        if (grad != null) {
            fillPaint.setShader(grad);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(0x32141820);
        }
        c.drawRoundRect(r, rad, rad, fillPaint);
        fillPaint.setShader(null);

        strokePaint.setColor(borderColor);
        strokePaint.setStrokeWidth(Math.max(1.2f, 1.3f * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);
    }

    // -------------------------------------------------------------------------
    // PAGE 1: HOME (Exact Proportions & Icons of Reference Photo!)
    // -------------------------------------------------------------------------

    private void drawPage1Home(Canvas canvas) {
        drawMediaCard(canvas);
        drawStatusCards(canvas);
        drawSevenSlotDock(canvas, 132, 136, 164, homePkgs, homeLabels, iState[3] == 1);
    }

    private void drawMediaCard(Canvas canvas) {
        setRect(rTmp, 88);
        float cardH = rTmp.height();
        float rad = cardH * 0.050f;
        drawSmokedGlass(canvas, rTmp, rad, mediaGlassGrad, 0x34FFFFFF);

        // Crisp Square Album Art (positioned near top of card matching reference photo)
        setRect(rTmp2, 92);
        if (albumArtBitmap != null && !albumArtBitmap.isRecycled()) {
            canvas.drawBitmap(albumArtBitmap, null, rTmp2, bmpPaint);
        } else {
            drawMinimalAlbumPlaceholder(canvas, rTmp2);
        }
        strokePaint.setColor(0x2CFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
        canvas.drawRect(rTmp2, strokePaint);

        // Track Title (with filled curved Eighth-Note glyph), Artist, Album
        // Reclaims full right-side card width + auto-fits font size + wraps ultra-long titles to 2 lines cleanly
        float tx = rects[96];
        float titleX = tx + cardH * 0.115f;
        float textRight = rTmp.right - cardH * 0.060f;
        float textMaxW = Math.max(80f, textRight - titleX);
        float noteH = cardH * 0.112f;

        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setTypeface(tfRegular);
        textPaint.setColor(0xFFFFFFFF);
        String title = strSnap[1].isEmpty() ? "No Media Playing" : strSnap[1];
        float noteCy = drawAutoFitMediaTitle(canvas, title, titleX, rTmp.top, cardH, textMaxW);
        drawMusicNoteGlyph(canvas, tx + noteH * 0.34f, noteCy, noteH * 0.48f, 0xF8FFFFFF);

        textPaint.setTypeface(tfLight);
        textPaint.setColor(0xE0DCE4EC);
        drawAutoFitMediaLine(canvas, strSnap[2], titleX, rTmp.top + cardH * 0.420f, textMaxW, cardH * 0.068f, cardH * 0.044f);

        textPaint.setColor(0xC0C4CED8);
        drawAutoFitMediaLine(canvas, strSnap[3], titleX, rTmp.top + cardH * 0.520f, textMaxW, cardH * 0.063f, cardH * 0.042f);
        textPaint.setTypeface(tfRegular);

        // Proportional Interactive Scrub Bar + Elapsed/Total Timestamps
        // Hidden completely when no active seekable media track is loaded (durSec == 0)
        int durSec = Math.max(0, iState[35]);
        if (durSec > 0) {
            setRect(rTmp2, 96);
            boolean isSeeking = iState[33] == 1;
            float barCy = rTmp2.centerY();
            float halfH = Math.max(1.8f, rTmp2.height() * (isSeeking ? 0.65f : 0.50f));
            fillPaint.setShader(null);
            fillPaint.setColor(isSeeking ? 0x5EFFFFFF : 0x48FFFFFF);
            canvas.drawRoundRect(rTmp2.left, barCy - halfH, rTmp2.right, barCy + halfH, halfH, halfH, fillPaint);

            float prog = Math.max(0f, Math.min(1f, fState[2]));
            float fillRight = rTmp2.left + rTmp2.width() * prog;
            fillPaint.setColor(0xFF52C6F0);
            if (fillRight > rTmp2.left + 0.5f) {
                canvas.drawRoundRect(rTmp2.left, barCy - halfH, fillRight, barCy + halfH, halfH, halfH, fillPaint);
            }

            // Layered soft white-cyan horizontal optical flare at tip (expands slightly when scrubbing)
            float flareMul = isSeeking ? 1.35f : 1.0f;
            fillPaint.setColor(isSeeking ? 0x4C52C6F0 : 0x3652C6F0);
            canvas.drawOval(fillRight - halfH * 9.5f * flareMul, barCy - halfH * 2.8f * flareMul,
                    fillRight + halfH * 9.5f * flareMul, barCy + halfH * 2.8f * flareMul, fillPaint);
            fillPaint.setColor(0x90B8ECFF);
            canvas.drawOval(fillRight - halfH * 5.2f * flareMul, barCy - halfH * 1.7f * flareMul,
                    fillRight + halfH * 5.2f * flareMul, barCy + halfH * 1.7f * flareMul, fillPaint);
            fillPaint.setColor(0xFFFFFFFF);
            canvas.drawOval(fillRight - halfH * 2.4f * flareMul, barCy - halfH * 1.15f * flareMul,
                    fillRight + halfH * 2.4f * flareMul, barCy + halfH * 1.15f * flareMul, fillPaint);

            // Elapsed time (left corner) and Total duration (right corner) directly beneath scrub bar
            int posSec = Math.max(0, iState[34]);
            float timeY = barCy + cardH * 0.058f;
            textPaint.setTypeface(tfRegular);
            textPaint.setTextSize(cardH * 0.047f);

            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(isSeeking ? 0xFF52C6F0 : 0xDCDCE6F0);
            formatTimeSeconds(posSec, false);
            canvas.drawText(timeSb, 0, timeSb.length(), rTmp2.left, timeY, textPaint);

            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(0xB4B0BCC8);
            formatTimeSeconds(durSec, false);
            canvas.drawText(timeSb, 0, timeSb.length(), rTmp2.right, timeY, textPaint);
        }

        // Transport Buttons: Solid White Prev | Glowing White-Ring Play/Pause | Solid White Next
        float skipW = cardH * 0.044f;
        float skipH = cardH * 0.0375f;
        setRect(rTmp2, 100);
        drawPrevIcon(canvas, rTmp2.centerX(), rTmp2.centerY(), skipW, skipH);

        setRect(rTmp2, 104);
        float pr = rTmp2.width() * 0.485f;
        float pcx = rTmp2.centerX(), pcy = rTmp2.centerY();
        // Subtle outer luminous halo matching reference Play/Pause ring
        strokePaint.setShader(null);
        strokePaint.setColor(0x2268C8FF);
        strokePaint.setStrokeWidth(Math.max(4f, pr * 0.22f));
        canvas.drawCircle(pcx, pcy, pr, strokePaint);
        strokePaint.setColor(0x34FFFFFF);
        strokePaint.setStrokeWidth(Math.max(2.6f, pr * 0.12f));
        canvas.drawCircle(pcx, pcy, pr, strokePaint);
        fillPaint.setColor(0x10FFFFFF);
        canvas.drawCircle(pcx, pcy, pr, fillPaint);
        strokePaint.setColor(0xF8FFFFFF);
        strokePaint.setStrokeWidth(Math.max(2.2f, pr * 0.072f));
        canvas.drawCircle(pcx, pcy, pr, strokePaint);
        drawPlayPauseIcon(canvas, pcx, pcy, pr * 0.37f, iState[7] == 1);

        setRect(rTmp2, 108);
        drawNextIcon(canvas, rTmp2.centerX(), rTmp2.centerY(), skipW, skipH);
    }

    private float drawAutoFitMediaTitle(Canvas c, String title, float x, float cardTop, float cardH, float maxW) {
        float maxSz = cardH * 0.106f;
        float minSingleSz = cardH * 0.068f;
        float singleBaseY = cardTop + cardH * 0.295f;

        textPaint.setTextSize(maxSz);
        float w = textPaint.measureText(title);
        if (w <= maxW || w <= 1f) {
            c.drawText(title, x, singleBaseY, textPaint);
            return singleBaseY - maxSz * 0.33f;
        }

        float fittedSingle = maxSz * (maxW / w);
        if (fittedSingle >= minSingleSz) {
            textPaint.setTextSize(fittedSingle);
            c.drawText(title, x, singleBaseY, textPaint);
            return singleBaseY - fittedSingle * 0.33f;
        }

        // Ultra-long title: auto-fit onto 2 clean lines using top headroom (zero substring allocs)
        float twoSz = cardH * 0.068f;
        float minTwoSz = cardH * 0.050f;
        textPaint.setTextSize(twoSz);
        float wTwo = textPaint.measureText(title);
        if (wTwo > maxW * 1.90f && wTwo > 1f) {
            twoSz = Math.max(minTwoSz, twoSz * ((maxW * 1.90f) / wTwo));
            textPaint.setTextSize(twoSz);
        }

        int len = title.length();
        int split = textPaint.breakText(title, 0, len, true, maxW, null);
        if (split <= 0) split = len;
        if (split < len) {
            int minBack = Math.max(1, (int) (split * 0.65f));
            for (int k = split; k >= minBack; k--) {
                char ch = title.charAt(k - 1);
                if (ch == ' ' || ch == '-' || ch == '/' || ch == '|' || ch == '(') {
                    split = (ch == '(') ? k - 1 : k;
                    break;
                }
            }
        }

        int end1 = split;
        while (end1 > 0 && title.charAt(end1 - 1) == ' ') end1--;
        int start2 = split;
        while (start2 < len && title.charAt(start2) == ' ') start2++;

        float y1 = cardTop + cardH * 0.212f;
        float y2 = cardTop + cardH * 0.304f;
        if (end1 > 0) {
            c.drawText(title, 0, end1, x, y1, textPaint);
        }
        if (start2 < len) {
            float w2 = textPaint.measureText(title, start2, len);
            if (w2 <= maxW) {
                c.drawText(title, start2, len, x, y2, textPaint);
            } else {
                CharSequence ell2 = TextUtils.ellipsize(title.subSequence(start2, len), textPaint, maxW, TextUtils.TruncateAt.END);
                c.drawText(ell2, 0, ell2.length(), x, y2, textPaint);
            }
        }
        return (y1 + y2) * 0.5f - twoSz * 0.34f;
    }

    private void drawAutoFitMediaLine(Canvas c, String text, float x, float baseY, float maxW, float maxSz, float minSz) {
        if (text == null || text.isEmpty()) return;
        textPaint.setTextSize(maxSz);
        float w = textPaint.measureText(text);
        if (w <= maxW || w <= 1f) {
            c.drawText(text, x, baseY, textPaint);
            return;
        }
        float fitted = Math.max(minSz, maxSz * (maxW / w));
        textPaint.setTextSize(fitted);
        if (textPaint.measureText(text) <= maxW) {
            c.drawText(text, x, baseY, textPaint);
        } else {
            CharSequence ell = TextUtils.ellipsize(text, textPaint, maxW, TextUtils.TruncateAt.END);
            c.drawText(ell, 0, ell.length(), x, baseY, textPaint);
        }
    }

    private void drawMusicNoteGlyph(Canvas c, float cx, float cy, float r, int color) {
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        // Tilted filled oval notehead
        c.save();
        c.translate(cx - r * 0.22f, cy + r * 0.62f);
        c.rotate(-22f);
        c.drawOval(-r * 0.42f, -r * 0.30f, r * 0.42f, r * 0.30f, fillPaint);
        c.restore();
        // Crisp thick vertical stem + bold sweeping tapered flag
        float stemX = cx + r * 0.06f;
        float stemW = Math.max(2.2f, r * 0.18f);
        c.drawRect(stemX, cy - r * 0.92f, stemX + stemW, cy + r * 0.54f, fillPaint);
        pathTmp.reset();
        pathTmp.moveTo(stemX + stemW * 0.5f, cy - r * 0.92f);
        pathTmp.cubicTo(stemX + r * 0.30f, cy - r * 0.62f, stemX + r * 0.88f, cy - r * 0.34f, stemX + r * 0.56f, cy + r * 0.14f);
        pathTmp.cubicTo(stemX + r * 0.64f, cy - r * 0.22f, stemX + r * 0.32f, cy - r * 0.42f, stemX + stemW * 0.5f, cy - r * 0.54f);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
    }

    private void drawMinimalAlbumPlaceholder(Canvas c, RectF box) {
        fillPaint.setShader(null);
        fillPaint.setColor(0x4C12161E);
        c.drawRect(box, fillPaint);

        float cx = box.centerX(), cy = box.centerY(), rad = box.width() * 0.32f;
        strokePaint.setColor(0x24FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.2f, box.width() * 0.008f));
        c.drawCircle(cx, cy, rad, strokePaint);
        c.drawCircle(cx, cy, rad * 0.66f, strokePaint);
        drawMusicNoteGlyph(c, cx, cy, box.width() * 0.15f, 0x55FFFFFF);
    }

    private void drawPrevIcon(Canvas c, float cx, float cy, float hw, float hh) {
        fillPaint.setShader(null);
        fillPaint.setColor(0xF8FFFFFF);
        float barW = hw * 0.28f;
        c.drawRoundRect(cx - hw, cy - hh, cx - hw + barW, cy + hh, barW * 0.20f, barW * 0.20f, fillPaint);
        pathTmp.reset();
        pathTmp.moveTo(cx - hw + barW * 1.15f, cy);
        pathTmp.lineTo(cx + hw, cy - hh);
        pathTmp.lineTo(cx + hw, cy + hh);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
    }

    private void drawNextIcon(Canvas c, float cx, float cy, float hw, float hh) {
        fillPaint.setShader(null);
        fillPaint.setColor(0xF8FFFFFF);
        float barW = hw * 0.28f;
        c.drawRoundRect(cx + hw - barW, cy - hh, cx + hw, cy + hh, barW * 0.20f, barW * 0.20f, fillPaint);
        pathTmp.reset();
        pathTmp.moveTo(cx + hw - barW * 1.15f, cy);
        pathTmp.lineTo(cx - hw, cy - hh);
        pathTmp.lineTo(cx - hw, cy + hh);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
    }

    private void drawPlayPauseIcon(Canvas c, float cx, float cy, float s, boolean isPlaying) {
        fillPaint.setShader(null);
        fillPaint.setColor(0xFFFFFFFF);
        if (isPlaying) {
            float bw = s * 0.31f;
            float gap = s * 0.26f;
            float cr = bw * 0.28f;
            c.drawRoundRect(cx - gap - bw, cy - s, cx - gap, cy + s, cr, cr, fillPaint);
            c.drawRoundRect(cx + gap, cy - s, cx + gap + bw, cy + s, cr, cr, fillPaint);
        } else {
            pathTmp.reset();
            pathTmp.moveTo(cx - s * 0.50f, cy - s);
            pathTmp.lineTo(cx + s * 0.94f, cy);
            pathTmp.lineTo(cx - s * 0.50f, cy + s);
            pathTmp.close();
            c.drawPath(pathTmp, fillPaint);
        }
    }

    private static String weatherConditionLabel(int cond, int wmo, int tempDisp, boolean useCelsius, int windKmh) {
        int tempC = useCelsius ? tempDisp : Math.round((tempDisp - 32f) * 5f / 9f);
        switch (cond) {
            case 0: return "Clear Sky";
            case 1: return "Clear Night";
            case 2: return "Partly Cloudy";
            case 3: return "Overcast";
            case 4: return (wmo == 48) ? "Freezing Fog" : "Foggy";
            case 5: return (wmo >= 55) ? "Dense Drizzle" : "Light Drizzle";
            case 6:
                if (wmo == 65 || wmo == 82) return "Heavy Rain";
                if (wmo == 66 || wmo == 67) return "Freezing Rain";
                if (wmo == 80 || wmo == 81) return "Rain Showers";
                return "Rain";
            case 7: return (wmo == 96 || wmo == 99) ? "Storm & Hail" : "Thunderstorm";
            case 8: return (wmo == 75 || wmo == 86) ? "Heavy Snow" : "Snowfall";
            case 9: return (tempC >= 38) ? "Extreme Heat" : "Hot Weather";
            case 10:
                if (tempC <= 5) return "Freezing Cold";
                if (tempC <= 13) return "Cold Weather";
                return "Cool & Chilly";
            case 11: return (windKmh >= 45) ? "High Gale" : "Strong Wind";
            default: return "Local Weather";
        }
    }

    private void drawStatusCards(Canvas canvas) {
        float upperH = rects[91];
        float rad = upperH * 0.038f;

        // Card 1: Static 2010-2018 Dimensional Weather Widget on Transparent Smoked Glass (0% idle CPU)
        setRect(rTmp, 116);
        drawWeatherCard(canvas, rTmp, rad);

        // Lower-Right Widget Slot (3 User-Selectable Modes in Settings -> Display):
        // 0 = Original BT Connected + Recent Call, 1 = Merged GPS Speed + Trip Odometer, 2 = Merged Mini Live Map
        int rwMode = iState[74];
        if (rwMode == 1) {
            drawMergedGpsTripWidget(canvas, rad);
            return;
        }
        if (rwMode == 2) {
            drawMergedMiniMapWidget(canvas, rad);
            return;
        }

        // Card 2: Bluetooth Status (full-width device name, duplicate square phone button removed)
        setRect(rTmp, 120);
        float c3h = rTmp.height();
        drawSmokedGlass(canvas, rTmp, rad, tileGlassGrad, 0x32FFFFFF);

        boolean btConnected = iState[11] == 1;
        boolean showBatSig = !EditionConfig.IS_CAR_STEREO || btConnected;
        float c3p = c3h * 0.20f;
        float bx = rTmp.left + c3p + c3h * 0.10f;
        float by = rTmp.top + c3h * 0.35f;
        drawBluetoothGlyph(canvas, bx, by, c3h * 0.20f, btConnected ? 0xFF00ACFD : 0x6E8AA0B8);
        drawBatteryAndSignal(canvas, bx + c3h * 0.34f, by, c3h * 0.16f, showBatSig, iState[12], iState[50]);

        float btTextW = Math.max(40f, rTmp.width() - c3p * 2.0f);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(btConnected ? 0xFF0EDCF7 : 0xA89AB0C4);
        textPaint.setTextSize(c3h * 0.30f);
        String btLabel = btConnected
                ? (strSnap[5] == null || strSnap[5].isEmpty() ? "Phone Connected" : strSnap[5])
                : "No-devices";
        CharSequence ellBt = TextUtils.ellipsize(btLabel, textPaint, btTextW, TextUtils.TruncateAt.END);
        canvas.drawText(ellBt, 0, ellBt.length(), rTmp.left + c3p, rTmp.bottom - c3h * 0.17f, textPaint);

        // Card 3: Latest Received/Dialed Call (shown ONLY when Bluetooth is connected; blank when disconnected)
        setRect(rTmp, 124);
        float c4h = rTmp.height();
        drawSmokedGlass(canvas, rTmp, rad, tileGlassGrad, 0x32FFFFFF);
        setRect(rTmp2, 128);
        drawSquarePhoneButton(canvas, rTmp2);

        boolean showCall = !EditionConfig.IS_CAR_STEREO || btConnected;
        if (showCall
                && (iState[13] == 1 || iState[13] == 2)
                && CarStereoBridge.isValidCallDisplay(strSnap[6])) {
            float c4p = c3p;
            float callTextW = Math.max(40f, rTmp2.left - rTmp.left - c4p * 1.4f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xF8FFFFFF);
            drawAutoFitCenteredLine(
                    canvas,
                    strSnap[6],
                    rTmp.left + c4p,
                    rTmp.top + c4h * 0.34f,
                    callTextW,
                    c4h * 0.31f,
                    c4h * 0.19f);

            if (strSnap[7] != null && !strSnap[7].isEmpty()) {
                float subY = rTmp.top + c4h * 0.80f;
                float dateX = rTmp.left + c4p;
                textPaint.setColor(0xCCD2DAE4);
                textPaint.setTextSize(c4h * 0.25f);
                CharSequence ellDate = TextUtils.ellipsize(
                        strSnap[7],
                        textPaint,
                        Math.max(30f, rTmp2.left - dateX - c4p * 0.6f),
                        TextUtils.TruncateAt.END);
                canvas.drawText(ellDate, 0, ellDate.length(), dateX, subY, textPaint);
            }
        }
    }

    /**
     * Mode 2 (GPS Speed + Trip Odometer + Reset pill above Trip) matching user reference image 1.
     */
    private void drawMergedGpsTripWidget(Canvas canvas, float rad) {
        setRect(rTmp, 464); // info_merged_card
        float w = rTmp.width();
        float h = rTmp.height();
        if (w < 40f || h < 40f) return;

        drawSmokedGlass(canvas, rTmp, rad, tileGlassGrad, 0x36FFFFFF);

        // Subtle restrained Pioneer bottom-right blue edge reflection matching reference instrument card
        strokePaint.setShader(null);
        strokePaint.setColor(0x5226A8FF);
        strokePaint.setStrokeWidth(Math.max(1.3f, 1.5f * sc));
        canvas.drawLine(rTmp.left + w * 0.56f, rTmp.bottom - 1f, rTmp.right - rad * 0.85f, rTmp.bottom - 1f, strokePaint);

        // Etched vertical hairline divider separating GPS Speed (left) and Trip Odometer (right)
        float divX = rTmp.left + w * 0.465f;
        strokePaint.setColor(0x28FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.0f, 1.1f * sc));
        canvas.drawLine(divX, rTmp.top + h * 0.16f, divX, rTmp.bottom - h * 0.14f, strokePaint);

        // Left Column: Crisp Large GPS Speed + km/h or mph
        float leftCx = rTmp.left + (divX - rTmp.left) * 0.50f;
        float leftMaxW = Math.max(40f, (divX - rTmp.left) - w * 0.08f);
        int speedVal = navUseMiles
                ? Math.max(0, Math.round(fState[3] * 0.621371f))
                : Math.max(0, Math.round(fState[3]));
        timeSb.setLength(0);
        timeSb.append(speedVal);

        textPaint.setTypeface(tfRegular);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(0xFFFFFFFF);
        float spdSz = Math.min(h * 0.365f, leftMaxW * 0.48f);
        textPaint.setTextSize(spdSz);
        while (spdSz > 18f && textPaint.measureText(timeSb, 0, timeSb.length()) > leftMaxW) {
            spdSz -= 1f;
            textPaint.setTextSize(spdSz);
        }
        textPaint.getFontMetrics(fmTmp);
        float spdCy = rTmp.top + h * 0.515f;
        canvas.drawText(timeSb, 0, timeSb.length(), leftCx, spdCy - (fmTmp.ascent + fmTmp.descent) * 0.5f, textPaint);

        textPaint.setColor(0xC8D4DEE8);
        textPaint.setTextSize(Math.max(12f, h * 0.115f));
        canvasDrawCenteredText(canvas, navUseMiles ? "mph" : "km/h", leftCx, rTmp.top + h * 0.765f);

        // Right Column Top: Sleek Pill Reset Button above Trip distance (rects[468..472])
        setRect(rTmp2, 468);
        float resetRad = rTmp2.height() * 0.5f;
        fillPaint.setShader(null);
        fillPaint.setColor(0x880B182C);
        canvas.drawRoundRect(rTmp2, resetRad, resetRad, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0xD82CA8FF);
        strokePaint.setStrokeWidth(Math.max(1.3f, 1.55f * sc));
        canvas.drawRoundRect(rTmp2, resetRad, resetRad, strokePaint);

        float rFontSz = Math.max(11f, Math.min(rTmp2.height() * 0.46f, rTmp2.width() * 0.19f));
        textPaint.setTypeface(tfBold);
        textPaint.setTextSize(rFontSz);
        float rLblW = textPaint.measureText("Reset");
        float iconR = rTmp2.height() * 0.24f;
        float rGap = Math.max(5f, rTmp2.height() * 0.18f);
        float rTotal = iconR * 2f + rGap + rLblW;
        float rStartX = rTmp2.centerX() - rTotal * 0.5f;
        drawRefreshCircleIcon(canvas, rStartX + iconR, rTmp2.centerY(), iconR, 0xFF6CD2FF, Math.max(1.7f, rTmp2.height() * 0.068f));
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFF2F8FF);
        canvasDrawCenteredText(canvas, "Reset", rStartX + iconR * 2f + rGap, rTmp2.centerY());
        textPaint.setTypeface(tfRegular);

        // Right Column Body: "Trip" Label + Real Persisted Trip Distance + "km"
        float rightPad = w * 0.042f;
        float rightCx = divX + (rTmp.right - divX) * 0.50f;
        float rightMaxW = Math.max(48f, (rTmp.right - divX) - rightPad * 1.6f);

        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xD4D2DCE8);
        textPaint.setTextSize(Math.max(11f, h * 0.110f));
        canvasDrawCenteredText(canvas, "Trip", divX + rightPad, rTmp2.bottom + h * 0.088f);

        float tripDisp = Math.max(0f, fState[8]) * (navUseMiles ? 0.621371f : 1.0f);
        formatTripKm(tripDisp);
        textPaint.setTypeface(tfRegular);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(0xFFFFFFFF);
        float tripSz = Math.min(h * 0.275f, rightMaxW * 0.34f);
        textPaint.setTextSize(tripSz);
        while (tripSz > 15f && textPaint.measureText(timeSb, 0, timeSb.length()) > rightMaxW) {
            tripSz -= 0.8f;
            textPaint.setTextSize(tripSz);
        }
        textPaint.getFontMetrics(fmTmp);
        float tripCy = rTmp.top + h * 0.625f;
        canvas.drawText(timeSb, 0, timeSb.length(), rightCx, tripCy - (fmTmp.ascent + fmTmp.descent) * 0.5f, textPaint);

        textPaint.setColor(0xC8D4DEE8);
        textPaint.setTextSize(Math.max(12f, h * 0.115f));
        canvasDrawCenteredText(canvas, navUseMiles ? "mi" : "km", rightCx, rTmp.top + h * 0.815f);
    }

    /**
     * Mode 3 (Mini Live Map + Top-Right Full screen button + Real Nav/GPS strip) matching reference image 3.
     */
    private void drawMergedMiniMapWidget(Canvas canvas, float rad) {
        setRect(rTmp, 464); // info_merged_card
        float w = rTmp.width();
        float h = rTmp.height();
        if (w < 40f || h < 40f) return;

        boolean hasFix = iState[14] == 1;
        boolean extNavActive = iState[75] == 1;
        NativeRouteManager.ActiveRoute builtInRt = (nativeRouteManager != null)
                ? nativeRouteManager.getActiveRoute() : null;
        boolean navActive = (builtInRt != null) || extNavActive;
        boolean allowFetch = (iState[1] == 0 && iState[32] == 0 && Math.abs(fState[0]) < 0.85f);

        if (liveMapTileRenderer != null) {
            List<TrafficIncidentManager.Incident> incList = (trafficIncidentManager != null)
                    ? trafficIncidentManager.getActiveIncidentsSnapshot() : null;
            liveMapTileRenderer.drawInteractiveMap(
                    canvas,
                    rTmp,
                    rad,
                    liveMapTileRenderer.getMiniCamera(),
                    bridge.getLastLat(),
                    bridge.getLastLon(),
                    fState[4],
                    hasFix,
                    allowFetch,
                    builtInRt,
                    incList);
            activeMapFrostedBmp = liveMapTileRenderer.getFrostedBackdrop(
                    rTmp, liveMapTileRenderer.getMiniCamera(), builtInRt);
            activeMapFrostedBounds.set(rTmp);
        } else {
            activeMapFrostedBmp = null;
            drawSmokedGlass(canvas, rTmp, rad, tileGlassGrad, 0x36FFFFFF);
        }

        // Smoked-glass frame border matching Weather & Media widgets
        strokePaint.setShader(null);
        strokePaint.setColor(0x46FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.2f, 1.35f * sc));
        canvas.drawRoundRect(rTmp, rad, rad, strokePaint);

        // Top-Left compact architectural Recenter GPS tile when user panned Mini Map away
        float topPadL = Math.max(8f, w * 0.032f);
        float topPadT = Math.max(7f, h * 0.065f);
        float leftCursorX = rTmp.left + topPadL;
        float miniBtnRad = Math.max(7f, 8.5f * sc);
        if (liveMapTileRenderer != null && !liveMapTileRenderer.getMiniCamera().isFollowingGps()) {
            float recSz = Math.max(28f, Math.min(h * 0.225f, 38f * sc));
            miniRecenterRect.set(leftCursorX, rTmp.top + topPadT, leftCursorX + recSz, rTmp.top + topPadT + recSz);
            boolean recPressed = (activeMapHudBtn == P3_HUD_MINI_RECENTER);
            drawKpGlassCard(canvas, miniRecenterRect, miniBtnRad,
                    recPressed ? mapGlassActiveGrad : mapGlassGrad,
                    recPressed ? 0xCC38B6FF : 0x3EFFFFFF, Math.max(1.0f, 1.15f * sc),
                    0x7026A8FF);
            drawGpsTargetGlyph(canvas, miniRecenterRect.centerX(), miniRecenterRect.centerY(), recSz * 0.27f, 0xFF5CCEFF);
            leftCursorX = miniRecenterRect.right + Math.max(5f, w * 0.018f);
        } else {
            miniRecenterRect.setEmpty();
        }

        // Top-Left compact Frosted-Mist Emerald Turn Tile on Mini Map when built-in route is active
        if (builtInRt != null) {
            float maxTurnW = (rects[472] - Math.max(6f, w * 0.022f)) - leftCursorX;
            if (maxTurnW >= 54f) {
                float th = Math.max(24f, Math.min(rects[475], h * 0.21f));
                String distTxt = builtInRt.getDisplayTurnDistance();
                textPaint.setTypeface(tfBold);
                textPaint.setTextSize(Math.max(10f, Math.min(th * 0.46f, 13.5f * sc)));
                float tw = Math.min(maxTurnW, textPaint.measureText(distTxt) + th * 1.45f);
                rTmp4.set(leftCursorX, rTmp.top + topPadT, leftCursorX + tw, rTmp.top + topPadT + th);
                drawKpMistCard(canvas, rTmp4, miniBtnRad, mapMistGreenGrad, mapMistVeilGrad,
                        0x7886EFAC, Math.max(1.0f, 1.1f * sc), 0x8C34D399);
                drawTurnManeuverGlyph(canvas, rTmp4.left + th * 0.50f, rTmp4.centerY(), th * 0.26f, builtInRt.getDisplayArrowKind());
                applyMistTextShadow();
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xFFFFFFFF);
                CharSequence ellD = TextUtils.ellipsize(distTxt, textPaint, Math.max(20f, tw - th * 1.15f), TextUtils.TruncateAt.END);
                canvasDrawCenteredText(canvas, ellD.toString(), rTmp4.left + th * 0.92f, rTmp4.centerY());
                clearMistTextShadow();
                textPaint.setTypeface(tfRegular);
            }
        }

        // Top-Right "[ ] Full screen" architectural smoked-glass tile (matches Home widgets 1:1)
        setRect(rTmp2, 472);
        drawFullScreenMapPill(canvas, rTmp2);

        // Bottom-Right Architectural Live Telemetry Tile (built-in ETA / external nav / GPS speed)
        float bPad = Math.max(8f, w * 0.032f);
        float pillH = Math.max(22f, h * 0.165f);
        float pillBot = rTmp.bottom - Math.max(6f, h * 0.042f);
        float pillTop = pillBot - pillH;

        String pillText;
        int dotColor;
        if (builtInRt != null) {
            pillText = builtInRt.getMiniEtaSummary();
            dotColor = 0xFF34D399;
        } else if (extNavActive && strSnap[40] != null && !strSnap[40].isEmpty()) {
            pillText = strSnap[40];
            dotColor = 0xFF34D399;
        } else if (extNavActive && strSnap[38] != null && !strSnap[38].isEmpty()) {
            pillText = strSnap[38];
            dotColor = 0xFF34D399;
        } else if (hasFix) {
            timeSb.setLength(0);
            int dispSpd = navUseMiles
                    ? Math.max(0, Math.round(fState[3] * 0.621371f))
                    : Math.max(0, Math.round(fState[3]));
            timeSb.append(dispSpd).append(navUseMiles ? " mph | GPS" : " km/h | GPS");
            pillText = timeSb.toString();
            dotColor = 0xFF38B6FF;
        } else {
            pillText = "GPS Standby";
            dotColor = 0xFF8C9BAE;
        }

        float pillFont = Math.max(10f, Math.min(pillH * 0.48f, 14f * sc));
        textPaint.setTypeface(tfBold);
        textPaint.setTextSize(pillFont);
        float maxPillW = w * 0.68f;
        float dotR = Math.max(2.6f, pillH * 0.13f);
        float txtAvail = Math.max(30f, maxPillW - dotR * 2f - pillH * 0.85f);
        CharSequence ellPill = TextUtils.ellipsize(pillText, textPaint, txtAvail, TextUtils.TruncateAt.END);
        float pillW = Math.min(maxPillW, textPaint.measureText(ellPill, 0, ellPill.length()) + dotR * 2f + pillH * 0.85f);

        rTmp3.set(rTmp.right - bPad - pillW, pillTop, rTmp.right - bPad, pillBot);
        drawKpMistCard(canvas, rTmp3, miniBtnRad,
                navActive ? mapMistEtaGrad : mapMistSheerGrad,
                navActive ? mapMistVeilGrad : mapMistSheerVeilGrad,
                navActive ? 0x765EEAD4 : 0x58FFFFFF, Math.max(1f, 1.1f * sc),
                navActive ? 0x7C34D399 : 0x5C26A8FF);

        float dCx = rTmp3.left + pillH * 0.42f;
        fillPaint.setColor(dotColor);
        canvas.drawCircle(dCx, rTmp3.centerY(), dotR, fillPaint);
        applyMistTextShadow();
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(navActive ? 0xFF6EE7B7 : 0xFFF8FBFF);
        canvasDrawCenteredText(canvas, ellPill.toString(), dCx + dotR + Math.max(5f, pillH * 0.18f), rTmp3.centerY());
        clearMistTextShadow();
        textPaint.setTypeface(tfRegular);

        // Bottom-Left subtle architectural map label tile
        float brandAvail = (rTmp3.left - rTmp.left) - bPad * 1.8f;
        if (brandAvail > 36f) {
            String mapLbl = (strSnap[11] != null && !strSnap[11].isEmpty()
                    && !"Select Map / Navigation App".equals(strSnap[11]))
                    ? strSnap[11] : "Google Maps";
            boolean trafficOn = (liveMapTileRenderer != null && liveMapTileRenderer.isTrafficLayerActive());
            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setTextSize(Math.max(10f, Math.min(pillH * 0.46f, 13f * sc)));
            float dotLead = trafficOn ? (9f * sc) : 0f;
            CharSequence ellLbl = TextUtils.ellipsize(mapLbl, textPaint,
                    Math.max(24f, brandAvail - 14f * sc - dotLead), TextUtils.TruncateAt.END);
            float bw = textPaint.measureText(ellLbl, 0, ellLbl.length()) + 14f * sc + dotLead;
            float bpH = pillH * 0.88f;
            rTmp4.set(rTmp.left + bPad - 2f, rTmp3.centerY() - bpH * 0.5f,
                    rTmp.left + bPad - 2f + bw, rTmp3.centerY() + bpH * 0.5f);
            drawKpGlassCard(canvas, rTmp4, miniBtnRad * 0.9f, mapGlassGrad, 0x34FFFFFF, Math.max(0.9f, 1.0f * sc), 0);
            if (trafficOn) {
                fillPaint.setColor(0xFF22C55E);
                canvas.drawCircle(rTmp4.left + 8.5f * sc, rTmp3.centerY(), 2.5f * sc, fillPaint);
            }
            textPaint.setColor(0xFFE6EFF8);
            canvasDrawCenteredText(canvas, ellLbl.toString(), rTmp4.left + 7f * sc + dotLead, rTmp3.centerY());
        }
        activeMapFrostedBmp = null;
    }

    private void drawFullScreenMapPill(Canvas c, RectF r) {
        float rad = Math.min(r.height() * 0.28f, 10f * sc);
        drawKpGlassCard(c, r, rad, mapGlassGrad, 0x3EFFFFFF, Math.max(1.05f, 1.2f * sc), 0x5826A8FF);

        final String lbl = "Full screen";
        float iconSz = r.height() * 0.42f;
        float gap = Math.max(6f, r.height() * 0.18f);
        float maxW = Math.max(30f, r.width() - r.height() * 0.46f);
        float fSz = Math.max(10.5f, Math.min(r.height() * 0.40f, 16f * sc));
        textPaint.setTypeface(tfRegular);
        textPaint.setTextSize(fSz);
        float lblW = textPaint.measureText(lbl);
        while (fSz > 9.5f && (iconSz + gap + lblW) > maxW) {
            fSz -= 0.4f;
            textPaint.setTextSize(fSz);
            lblW = textPaint.measureText(lbl);
        }
        float startX = r.centerX() - (iconSz + gap + lblW) * 0.5f;
        drawFullScreenCornersGlyph(c, startX + iconSz * 0.5f, r.centerY(), iconSz, 0xFFF2F6FA);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFF6F9FC);
        canvasDrawCenteredText(c, lbl, startX + iconSz + gap, r.centerY());
    }

    private void drawFullScreenCornersGlyph(Canvas c, float cx, float cy, float sz, int color) {
        float h = sz * 0.45f;
        float arm = sz * 0.30f;
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(Math.max(1.6f, sz * 0.135f));
        strokePaint.setStrokeCap(Paint.Cap.SQUARE);
        strokePaint.setStrokeJoin(Paint.Join.MITER);

        // Razor-sharp 90-deg automotive corner brackets
        c.drawLine(cx - h, cy - h + arm, cx - h, cy - h, strokePaint);
        c.drawLine(cx - h, cy - h, cx - h + arm, cy - h, strokePaint);
        c.drawLine(cx + h - arm, cy - h, cx + h, cy - h, strokePaint);
        c.drawLine(cx + h, cy - h, cx + h, cy - h + arm, strokePaint);
        c.drawLine(cx - h, cy + h - arm, cx - h, cy + h, strokePaint);
        c.drawLine(cx - h, cy + h, cx - h + arm, cy + h, strokePaint);
        c.drawLine(cx + h - arm, cy + h, cx + h, cy + h, strokePaint);
        c.drawLine(cx + h, cy + h, cx + h, cy + h - arm, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
    }

    private void formatTripKm(float km) {
        timeSb.setLength(0);
        int tenths = Math.max(0, Math.round(km * 10f));
        int whole = tenths / 10;
        int frac = tenths % 10;
        timeSb.append(whole).append('.').append(frac);
    }

    private void drawMissedCallGlyph(Canvas c, float cx, float cy, float r) {
        // Red (#EC2741) tilted phone handset on left + horizontal left-arrow pointing into it
        drawPhoneGlyph(c, cx - r * 0.48f, cy, r * 0.80f, 0xFFEC2741);
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFEC2741);
        strokePaint.setStrokeWidth(Math.max(1.6f, r * 0.24f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        float tipX = cx + r * 0.14f;
        float tailX = cx + r * 1.05f;
        c.drawLine(tailX, cy - r * 0.08f, tipX, cy - r * 0.08f, strokePaint);
        c.drawLine(tipX + r * 0.34f, cy - r * 0.40f, tipX, cy - r * 0.08f, strokePaint);
        c.drawLine(tipX + r * 0.34f, cy + r * 0.24f, tipX, cy - r * 0.08f, strokePaint);
    }

    private void drawSquarePhoneButton(Canvas c, RectF box) {
        float rad = box.width() * 0.15f;
        fillPaint.setShader(null);
        fillPaint.setColor(0x16FFFFFF);
        c.drawRoundRect(box, rad, rad, fillPaint);
        strokePaint.setColor(0x2EFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.1f, box.width() * 0.016f));
        c.drawRoundRect(box, rad, rad, strokePaint);
        drawPhoneGlyph(c, box.centerX(), box.centerY(), Math.min(box.width(), box.height()) * 0.31f, 0xF8FFFFFF);
    }

    private void drawAutoFitCenteredLine(Canvas c, String text, float x, float centerY, float maxW, float maxSz, float minSz) {
        if (text == null || text.isEmpty()) return;
        textPaint.setTextSize(maxSz);
        float w = textPaint.measureText(text);
        if (w > maxW && w > 1f) {
            float fitted = Math.max(minSz, maxSz * (maxW / w));
            textPaint.setTextSize(fitted);
        }
        textPaint.getFontMetrics(fmTmp);
        float baseY = centerY - (fmTmp.ascent + fmTmp.descent) * 0.5f;
        if (textPaint.measureText(text) <= maxW) {
            c.drawText(text, x, baseY, textPaint);
        } else {
            CharSequence ell = TextUtils.ellipsize(text, textPaint, maxW, TextUtils.TruncateAt.END);
            c.drawText(ell, 0, ell.length(), x, baseY, textPaint);
        }
    }

    private void drawWeatherCard(Canvas canvas, RectF card, float rad) {
        int cond = Math.max(0, Math.min(11, iState[9]));
        boolean isDay = iState[52] == 1;
        int windKmh = iState[53];
        int humidity = iState[54];
        int feelsDisp = iState[55];
        int wmo = iState[56];
        boolean hasData = iState[57] == 1;
        boolean useCelsius = iState[18] == 1;

        float wH = card.height();
        float wp = card.width() * 0.058f;
        float sepY = card.bottom - wH * 0.255f;

        // 1. 100% Transparent Smoked-Glass Card — identical to Bluetooth, Quick Dial & Media widgets
        drawSmokedGlass(canvas, card, rad, tileGlassGrad, 0x32FFFFFF);

        // 2. Static Classic 2010-2018 Dimensional Glossy Weather Icon (left zone, 0% idle CPU)
        float glyphR = Math.min(wH * 0.215f, card.width() * 0.140f);
        float glyphCx = card.left + wp + glyphR * 1.04f;
        float glyphCy = card.top + (sepY - card.top) * 0.50f;
        drawWeatherGlyph(canvas, glyphCx, glyphCy, glyphR, cond, isDay, windKmh);

        // 3. Auto-Fit Temperature, Top-Right Telemetry & Condition Label (every character visible on all screens)
        float wx = glyphCx + glyphR * 1.38f;
        float rightEdge = card.right - wp;
        float rightMaxW = Math.max(56f, rightEdge - wx);
        float shOff = Math.max(1.2f, 1.5f * sc);

        weatherMetaSb.setLength(0);
        if (hasData) {
            if (cond == 11 || windKmh >= 18) {
                weatherMetaSb.append(windKmh).append(" km/h");
            } else if ((cond == 9 || cond == 10) && Math.abs(feelsDisp - iState[8]) >= 2) {
                weatherMetaSb.append("Feels ").append(feelsDisp).append('°');
            } else if (humidity >= 0) {
                weatherMetaSb.append("RH ").append(humidity).append('%');
            }
        }

        // Measure temperature + unit and auto-scale down cleanly if narrow screen or 3-digit temp
        timeSb.setLength(0);
        timeSb.append(iState[8]);
        String tempUnit = useCelsius ? "°C" : "°F";
        float tempSz = wH * 0.335f;
        float minTempSz = wH * 0.235f;
        textPaint.setTypeface(tfRegular);
        textPaint.setTextSize(tempSz);
        float numW = textPaint.measureText(timeSb, 0, timeSb.length());
        textPaint.setTextSize(tempSz * 0.60f);
        float unitW = textPaint.measureText(tempUnit);
        float unitGap = wH * 0.015f;
        float totalTempW = numW + unitGap + unitW;

        // Reserve room for top-right meta if it fits cleanly alongside temp
        float metaSz = wH * 0.102f;
        float minMetaSz = wH * 0.080f;
        float metaW = 0f;
        boolean metaOnTopRow = false;
        if (weatherMetaSb.length() > 0) {
            textPaint.setTextSize(metaSz);
            metaW = textPaint.measureText(weatherMetaSb, 0, weatherMetaSb.length());
            float metaGap = wH * 0.055f;
            if (totalTempW + metaGap + metaW <= rightMaxW) {
                metaOnTopRow = true;
            } else if (totalTempW > 1f) {
                // Slightly scale temp & meta together so both stay crystal clear on narrow screens
                float scaleNeeded = (rightMaxW - metaGap) / (totalTempW + metaW);
                if (tempSz * scaleNeeded >= minTempSz && metaSz * scaleNeeded >= minMetaSz) {
                    tempSz *= scaleNeeded;
                    metaSz *= scaleNeeded;
                    textPaint.setTextSize(tempSz);
                    numW = textPaint.measureText(timeSb, 0, timeSb.length());
                    textPaint.setTextSize(tempSz * 0.60f);
                    unitW = textPaint.measureText(tempUnit);
                    totalTempW = numW + unitGap + unitW;
                    textPaint.setTextSize(metaSz);
                    metaW = textPaint.measureText(weatherMetaSb, 0, weatherMetaSb.length());
                    metaOnTopRow = true;
                }
            }
        }
        if (totalTempW > rightMaxW && totalTempW > 1f) {
            tempSz = Math.max(minTempSz, tempSz * (rightMaxW / totalTempW));
            textPaint.setTextSize(tempSz);
            numW = textPaint.measureText(timeSb, 0, timeSb.length());
            textPaint.setTextSize(tempSz * 0.60f);
            unitW = textPaint.measureText(tempUnit);
        }

        float numY = card.top + wH * 0.455f;
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setTextSize(tempSz);
        textPaint.setColor(0x5A000000);
        canvas.drawText(timeSb, 0, timeSb.length(), wx, numY + shOff, textPaint);
        textPaint.setColor(0xFFFFFFFF);
        canvas.drawText(timeSb, 0, timeSb.length(), wx, numY, textPaint);

        float unitX = wx + numW + unitGap;
        textPaint.setTextSize(tempSz * 0.60f);
        textPaint.setColor(0x52000000);
        canvas.drawText(tempUnit, unitX, numY + shOff, textPaint);
        textPaint.setColor(0xEBE8F0F8);
        canvas.drawText(tempUnit, unitX, numY, textPaint);

        float condCenterY = card.top + wH * 0.605f;
        float condMaxW = rightMaxW;
        if (weatherMetaSb.length() > 0) {
            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(0xA6A6B6C6);
            textPaint.setTextSize(metaSz);
            if (metaOnTopRow) {
                canvas.drawText(weatherMetaSb, 0, weatherMetaSb.length(), rightEdge, card.top + wH * 0.225f, textPaint);
            } else {
                // Fallback row opposite condition label, auto-fitting both cleanly
                float maxMetaW = rightMaxW * 0.40f;
                if (metaW > maxMetaW && metaW > 1f) {
                    metaSz = Math.max(minMetaSz, metaSz * (maxMetaW / metaW));
                    textPaint.setTextSize(metaSz);
                    metaW = textPaint.measureText(weatherMetaSb, 0, weatherMetaSb.length());
                }
                textPaint.getFontMetrics(fmTmp);
                float mBaseY = condCenterY - (fmTmp.ascent + fmTmp.descent) * 0.5f;
                canvas.drawText(weatherMetaSb, 0, weatherMetaSb.length(), rightEdge, mBaseY, textPaint);
                condMaxW = Math.max(40f, rightMaxW - metaW - wH * 0.045f);
            }
        }

        // Auto-fit condition label so full text ("Thunderstorm", "Partly Cloudy", "Freezing Rain") never truncates
        String condLabel = weatherConditionLabel(cond, wmo, iState[8], useCelsius, windKmh);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xD4A4CBE4);
        drawAutoFitCenteredLine(canvas, condLabel, wx, condCenterY, condMaxW, wH * 0.130f, wH * 0.078f);

        // 4. Hairline Divider & Auto-Fit Full-Width Location Bar (never cuts off long city/subdistrict names)
        strokePaint.setShader(null);
        strokePaint.setColor(0x18FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.0f * sc));
        canvas.drawLine(card.left + wp, sepY, rightEdge, sepY, strokePaint);

        String locStr = strSnap[4].isEmpty() ? "Your Location" : strSnap[4];
        float locCenterY = sepY + (card.bottom - sepY) * 0.50f;
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xE2DCE4EE);
        drawAutoFitCenteredLine(canvas, locStr, card.left + wp, locCenterY, Math.max(40f, card.width() - wp * 2f), wH * 0.132f, wH * 0.075f);
    }

    private void drawOutlineCloud(Canvas c, float cx, float cy, float r) {
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFAAB2BC);
        strokePaint.setStrokeWidth(Math.max(1.5f, r * 0.135f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.80f, cy + r * 0.46f);
        pathTmp.cubicTo(cx - r * 1.24f, cy + r * 0.46f, cx - r * 1.22f, cy - r * 0.24f, cx - r * 0.66f, cy - r * 0.22f);
        pathTmp.cubicTo(cx - r * 0.50f, cy - r * 0.98f, cx + r * 0.42f, cy - r * 0.96f, cx + r * 0.54f, cy - r * 0.20f);
        pathTmp.cubicTo(cx + r * 1.14f, cy - r * 0.18f, cx + r * 1.16f, cy + r * 0.46f, cx + r * 0.66f, cy + r * 0.46f);
        pathTmp.close();
        c.drawPath(pathTmp, strokePaint);
    }

    private void drawPuffyCloud3D(Canvas c, float cx, float cy, float r, Shader fillShader, int fallbackColor, int rimHighlight) {
        // Classic 2010-2018 plump cumulus cloud with soft drop shadow, vertical 3D gradient & sunlit upper puff rim
        float shY = Math.max(1.8f, r * 0.075f);
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.74f, cy + r * 0.44f);
        pathTmp.cubicTo(cx - r * 1.16f, cy + r * 0.44f, cx - r * 1.18f, cy - r * 0.18f, cx - r * 0.62f, cy - r * 0.20f);
        pathTmp.cubicTo(cx - r * 0.50f, cy - r * 0.92f, cx + r * 0.34f, cy - r * 0.94f, cx + r * 0.48f, cy - r * 0.22f);
        pathTmp.cubicTo(cx + r * 0.98f, cy - r * 0.24f, cx + r * 1.16f, cy + r * 0.44f, cx + r * 0.68f, cy + r * 0.44f);
        pathTmp.close();

        // Soft 2010-2018 depth shadow underneath
        c.save();
        c.translate(0f, shY);
        fillPaint.setShader(null);
        fillPaint.setColor(0x44000000);
        c.drawPath(pathTmp, fillPaint);
        c.restore();

        // Main 3D glossy cloud volume
        if (fillShader != null) {
            fillPaint.setShader(fillShader);
            fillPaint.setColor(0xFFFFFFFF);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(fallbackColor);
        }
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);

        // Crisp subtle sunlit upper rim sheen (classic HTC Sense / Sony / Pioneer tactile highlight)
        if ((rimHighlight >>> 24) != 0) {
            strokePaint.setShader(null);
            strokePaint.setColor(rimHighlight);
            strokePaint.setStrokeWidth(Math.max(1.0f, r * 0.048f));
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            pathTmp.reset();
            pathTmp.moveTo(cx - r * 0.56f, cy - r * 0.22f);
            pathTmp.cubicTo(cx - r * 0.42f, cy - r * 0.80f, cx + r * 0.26f, cy - r * 0.82f, cx + r * 0.40f, cy - r * 0.24f);
            c.drawPath(pathTmp, strokePaint);
        }
    }

    private void drawGlossyTeardrop(Canvas c, float cx, float topY, float len, float slant, int bodyColor, int highlightAlpha) {
        // Classic 2010-2018 pointed glossy water droplet with specular pinpoint
        float tipX = cx;
        float tipY = topY;
        float botX = cx - len * slant;
        float botY = topY + len;
        float w = len * 0.28f;
        float midX = (tipX + botX) * 0.5f;
        float midY = topY + len * 0.62f;

        pathTmp.reset();
        pathTmp.moveTo(tipX, tipY);
        pathTmp.cubicTo(midX + w * 1.15f, midY, botX + w * 1.05f, botY, botX, botY);
        pathTmp.cubicTo(botX - w * 1.05f, botY, midX - w * 1.15f, midY, tipX, tipY);
        pathTmp.close();

        fillPaint.setShader(null);
        fillPaint.setColor(bodyColor);
        c.drawPath(pathTmp, fillPaint);

        // Tiny bright glossy water reflection dot
        if (highlightAlpha > 0) {
            fillPaint.setColor((highlightAlpha << 24) | 0xFFFFFF);
            c.drawCircle(botX - w * 0.24f, botY - len * 0.26f, Math.max(1.0f, w * 0.30f), fillPaint);
        }
    }

    private void drawMiniThermometer(Canvas c, float cx, float cy, float h) {
        // Classic 2010-2018 glass & red-mercury heat indicator bulb
        float tubeW = h * 0.22f;
        float bulbR = h * 0.26f;
        float topY = cy - h * 0.48f;
        float bulbY = cy + h * 0.30f;

        // Soft drop shadow
        fillPaint.setShader(null);
        fillPaint.setColor(0x55000000);
        c.drawRoundRect(cx - tubeW * 0.62f + 1.2f, topY + 1.5f, cx + tubeW * 0.62f + 1.2f, bulbY + 1.5f, tubeW * 0.5f, tubeW * 0.5f, fillPaint);
        c.drawCircle(cx + 1.2f, bulbY + 1.5f, bulbR * 1.08f, fillPaint);

        // Glossy metallic glass casing
        fillPaint.setColor(0xF2E6EEF6);
        c.drawRoundRect(cx - tubeW * 0.62f, topY, cx + tubeW * 0.62f, bulbY, tubeW * 0.5f, tubeW * 0.5f, fillPaint);
        c.drawCircle(cx, bulbY, bulbR * 1.08f, fillPaint);

        // Red-orange mercury column & bulb
        fillPaint.setColor(0xFFFF3B2F);
        c.drawRoundRect(cx - tubeW * 0.32f, topY + h * 0.16f, cx + tubeW * 0.32f, bulbY, tubeW * 0.3f, tubeW * 0.3f, fillPaint);
        c.drawCircle(cx, bulbY, bulbR * 0.76f, fillPaint);

        // Crisp 2010-2018 specular white shine dot on bulb
        fillPaint.setColor(0xD8FFFFFF);
        c.drawCircle(cx - bulbR * 0.26f, bulbY - bulbR * 0.26f, Math.max(1.1f, bulbR * 0.24f), fillPaint);
    }

    private void drawCrescentMoon(Canvas c, float cx, float cy, float r, Shader shader, int fallbackColor) {
        pathTmp.reset();
        pathTmp.moveTo(cx + r * 0.28f, cy - r * 0.86f);
        pathTmp.cubicTo(cx - r * 0.78f, cy - r * 0.78f, cx - r * 0.94f, cy + r * 0.44f, cx + r * 0.08f, cy + r * 0.84f);
        pathTmp.cubicTo(cx + r * 0.46f, cy + r * 0.96f, cx + r * 0.78f, cy + r * 0.66f, cx + r * 0.86f, cy + r * 0.34f);
        pathTmp.cubicTo(cx + r * 0.36f, cy + r * 0.54f, cx - r * 0.20f, cy + r * 0.12f, cx - r * 0.08f, cy - r * 0.40f);
        pathTmp.cubicTo(cx - r * 0.02f, cy - r * 0.62f, cx + r * 0.12f, cy - r * 0.78f, cx + r * 0.28f, cy - r * 0.86f);
        pathTmp.close();

        // Soft drop shadow
        c.save();
        c.translate(1.2f, Math.max(1.6f, r * 0.07f));
        fillPaint.setShader(null);
        fillPaint.setColor(0x40000000);
        c.drawPath(pathTmp, fillPaint);
        c.restore();

        if (shader != null) {
            fillPaint.setShader(shader);
            fillPaint.setColor(0xFFFFFFFF);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(fallbackColor);
        }
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);
    }

    private void drawSnowflake(Canvas c, float cx, float cy, float r, float rotRad, int color, float sw) {
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(sw);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        for (int i = 0; i < 3; i++) {
            double ang = rotRad + i * Math.PI / 3.0;
            float dx = (float) Math.cos(ang) * r;
            float dy = (float) Math.sin(ang) * r;
            c.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, strokePaint);
        }
    }

    private void drawMiniStar(Canvas c, float cx, float cy, float r, int color) {
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        float ir = r * 0.26f;
        pathTmp.reset();
        pathTmp.moveTo(cx, cy - r);
        pathTmp.lineTo(cx + ir, cy - ir);
        pathTmp.lineTo(cx + r, cy);
        pathTmp.lineTo(cx + ir, cy + ir);
        pathTmp.lineTo(cx, cy + r);
        pathTmp.lineTo(cx - ir, cy + ir);
        pathTmp.lineTo(cx - r, cy);
        pathTmp.lineTo(cx - ir, cy - ir);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
    }

    private void drawWindRibbon(Canvas c, float x0, float y0, float len, float amp, float curlR, int color, float sw) {
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(sw);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        pathTmp.reset();
        pathTmp.moveTo(x0, y0);
        pathTmp.cubicTo(x0 + len * 0.35f, y0 - amp, x0 + len * 0.65f, y0 + amp, x0 + len, y0);
        c.drawPath(pathTmp, strokePaint);

        if (Math.abs(curlR) > 1.2f) {
            float absR = Math.abs(curlR);
            float cy = (curlR > 0f) ? (y0 - absR) : (y0 + absR);
            rTmp3.set(x0 + len - absR, cy - absR, x0 + len + absR, cy + absR);
            c.drawArc(rTmp3, curlR > 0f ? 90f : 270f, curlR > 0f ? -240f : 240f, false, strokePaint);
        }
    }

    private void drawSolidLightningBolt(Canvas c, float cx, float topY, float h, Shader shader, int fallbackColor) {
        float w = h * 0.58f;
        pathTmp.reset();
        pathTmp.moveTo(cx + w * 0.14f, topY);
        pathTmp.lineTo(cx - w * 0.36f, topY + h * 0.54f);
        pathTmp.lineTo(cx + w * 0.02f, topY + h * 0.54f);
        pathTmp.lineTo(cx - w * 0.18f, topY + h);
        pathTmp.lineTo(cx + w * 0.44f, topY + h * 0.40f);
        pathTmp.lineTo(cx + w * 0.04f, topY + h * 0.40f);
        pathTmp.close();

        // 2010-2018 dimensional drop shadow
        c.save();
        c.translate(1.2f, 1.8f);
        fillPaint.setShader(null);
        fillPaint.setColor(0x58000000);
        c.drawPath(pathTmp, fillPaint);
        c.restore();

        if (shader != null) {
            fillPaint.setShader(shader);
            fillPaint.setColor(0xFFFFFFFF);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(fallbackColor);
        }
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);
    }

    private void drawWeatherGlyph(Canvas c, float cx, float cy, float r, int cond, boolean isDay, int windKmh) {
        fillPaint.setShader(null);
        strokePaint.setShader(null);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        switch (cond) {
            case 0: { // Clear Day: static 2010-2018 3D glossy golden sun orb + 8 symmetrical rays
                strokePaint.setStrokeWidth(Math.max(2.0f, r * 0.145f));
                for (int k = 0; k < 8; k++) {
                    double ang = k * Math.PI / 4.0;
                    float x1 = cx + (float) Math.cos(ang) * r * 0.78f;
                    float y1 = cy + (float) Math.sin(ang) * r * 0.78f;
                    float x2 = cx + (float) Math.cos(ang) * r * 1.06f;
                    float y2 = cy + (float) Math.sin(ang) * r * 1.06f;
                    strokePaint.setColor(0x40000000);
                    c.drawLine(x1, y1 + 1.4f, x2, y2 + 1.4f, strokePaint);
                    strokePaint.setColor(0xFFFFBD00);
                    c.drawLine(x1, y1, x2, y2, strokePaint);
                }
                fillPaint.setColor(0x44000000);
                c.drawCircle(cx, cy + Math.max(1.5f, r * 0.06f), r * 0.60f, fillPaint);
                if (sunGlossGrad != null) {
                    fillPaint.setShader(sunGlossGrad);
                    fillPaint.setColor(0xFFFFFFFF);
                } else {
                    fillPaint.setColor(0xFFFFCC00);
                }
                c.drawCircle(cx, cy, r * 0.60f, fillPaint);
                fillPaint.setShader(null);
                fillPaint.setColor(0x70FFFFFF);
                rTmp3.set(cx - r * 0.38f, cy - r * 0.44f, cx + r * 0.14f, cy - r * 0.06f);
                c.drawOval(rTmp3, fillPaint);
                break;
            }
            case 1: { // Clear Night: static 2010-2018 satin-silver crescent moon + 2 crisp stars
                drawCrescentMoon(c, cx - r * 0.06f, cy, r * 0.80f, moonGlossGrad, 0xFFE2ECF8);
                drawMiniStar(c, cx + r * 0.62f, cy - r * 0.48f, r * 0.22f, 0xECFFF2B8);
                drawMiniStar(c, cx + r * 0.36f, cy - r * 0.80f, r * 0.14f, 0xD4DCEAFF);
                break;
            }
            case 2: { // Partly Cloudy: static 3D glossy sun (day) or satin crescent (night) behind puffy 3D cloud
                if (isDay) {
                    float sx = cx - r * 0.26f, sy = cy - r * 0.26f;
                    strokePaint.setColor(0xFFFFBD00);
                    strokePaint.setStrokeWidth(Math.max(1.5f, r * 0.105f));
                    for (int k = 0; k < 8; k++) {
                        double ang = k * Math.PI / 4.0;
                        c.drawLine(
                                sx + (float) Math.cos(ang) * r * 0.56f,
                                sy + (float) Math.sin(ang) * r * 0.56f,
                                sx + (float) Math.cos(ang) * r * 0.74f,
                                sy + (float) Math.sin(ang) * r * 0.74f,
                                strokePaint);
                    }
                    if (partlySunGlossGrad != null) {
                        fillPaint.setShader(partlySunGlossGrad);
                        fillPaint.setColor(0xFFFFFFFF);
                    } else {
                        fillPaint.setColor(0xFFFFCC00);
                    }
                    c.drawCircle(sx, sy, r * 0.44f, fillPaint);
                    fillPaint.setShader(null);
                } else {
                    drawCrescentMoon(c, cx - r * 0.24f, cy - r * 0.24f, r * 0.54f, moonGlossGrad, 0xFFDCE7F5);
                }
                drawPuffyCloud3D(c, cx + r * 0.10f, cy + r * 0.20f, r * 0.78f, cloudLightGrad, 0xF2EEF3F8, 0x90FFFFFF);
                break;
            }
            case 3: { // Overcast: static dual-layer 2010-2018 3D puffy shaded clouds
                drawPuffyCloud3D(c, cx - r * 0.18f, cy - r * 0.16f, r * 0.66f, cloudRainGrad, 0xFF8A9FB5, 0x44FFFFFF);
                drawPuffyCloud3D(c, cx + r * 0.14f, cy + r * 0.16f, r * 0.80f, cloudLightGrad, 0xFFE6EEF6, 0x8CFFFFFF);
                break;
            }
            case 4: { // Fog / Haze: static 3D puffy cloud over 3 shaded silver mist bars
                drawPuffyCloud3D(c, cx, cy - r * 0.22f, r * 0.76f, cloudLightGrad, 0xFFE2EAF2, 0x80FFFFFF);
                strokePaint.setStrokeWidth(Math.max(2.0f, r * 0.12f));
                for (int i = 0; i < 3; i++) {
                    float my = cy + r * (0.40f + i * 0.26f);
                    float hw = r * (0.74f - i * 0.12f);
                    strokePaint.setColor(0x40000000);
                    c.drawLine(cx - hw, my + 1.4f, cx + hw, my + 1.4f, strokePaint);
                    strokePaint.setColor(i == 0 ? 0xDCE0EAF4 : 0xB8A8BACD);
                    c.drawLine(cx - hw, my, cx + hw, my, strokePaint);
                }
                break;
            }
            case 5: // Drizzle
            case 6: { // Rain: static 3D cloud + classic glossy 2010-2018 cyan teardrop water drops
                boolean isRain = (cond == 6);
                drawPuffyCloud3D(
                        c, cx, cy - r * 0.24f, r * 0.82f,
                        isRain ? cloudRainGrad : cloudLightGrad,
                        isRain ? 0xFF93A8BE : 0xFFDCE6F0,
                        isRain ? 0x62FFFFFF : 0x88FFFFFF);
                float slant = 0.20f + Math.min(0.36f, windKmh * 0.009f);
                int drops = isRain ? 4 : 3;
                int bodyCol = isRain ? 0xF01FB2FF : 0xE666D6FF;
                float dl = r * (isRain ? 0.38f : 0.28f);
                for (int i = 0; i < drops; i++) {
                    float dx = cx + (i - (drops - 1) * 0.5f) * r * 0.44f;
                    float dy = cy + r * ((i % 2 == 0) ? 0.34f : 0.48f);
                    drawGlossyTeardrop(c, dx, dy, dl, slant, bodyCol, 215);
                }
                break;
            }
            case 7: { // Thunderstorm: static dark 3D storm cloud + glossy 3D gold lightning bolt + glossy raindrops
                drawPuffyCloud3D(c, cx, cy - r * 0.24f, r * 0.84f, cloudStormGrad, 0xFF5D7086, 0x58FFFFFF);
                drawSolidLightningBolt(c, cx, cy + r * 0.10f, r * 0.94f, boltGlossGrad, 0xFFFFD400);
                drawGlossyTeardrop(c, cx - r * 0.50f, cy + r * 0.36f, r * 0.30f, 0.24f, 0xE81FB2FF, 200);
                drawGlossyTeardrop(c, cx + r * 0.52f, cy + r * 0.44f, r * 0.30f, 0.24f, 0xE81FB2FF, 200);
                break;
            }
            case 8: { // Snow: static 3D frosty cloud + 3 crisp white-ice snow crystals
                drawPuffyCloud3D(c, cx, cy - r * 0.24f, r * 0.82f, cloudLightGrad, 0xFFE6F0FA, 0x94FFFFFF);
                for (int i = 0; i < 3; i++) {
                    float sx = cx + (i - 1) * r * 0.48f;
                    float sy = cy + r * ((i == 1) ? 0.62f : 0.48f);
                    drawSnowflake(c, sx, sy + 1.2f, r * 0.18f, 0f, 0x50000000, Math.max(1.4f, r * 0.085f));
                    drawSnowflake(c, sx, sy, r * 0.18f, 0f, 0xF0E8F6FF, Math.max(1.3f, r * 0.080f));
                }
                break;
            }
            case 9: { // Hot / Extreme Heat: static fiery glossy 3D sun + classic red-mercury glass thermometer
                strokePaint.setStrokeWidth(Math.max(1.9f, r * 0.135f));
                for (int k = 0; k < 8; k++) {
                    double ang = k * Math.PI / 4.0;
                    float x1 = cx - r * 0.08f + (float) Math.cos(ang) * r * 0.72f;
                    float y1 = cy + (float) Math.sin(ang) * r * 0.72f;
                    float x2 = cx - r * 0.08f + (float) Math.cos(ang) * r * 1.02f;
                    float y2 = cy + (float) Math.sin(ang) * r * 1.02f;
                    strokePaint.setColor(0xFFFF7A00);
                    c.drawLine(x1, y1, x2, y2, strokePaint);
                }
                fillPaint.setColor(0x44000000);
                c.drawCircle(cx - r * 0.08f, cy + Math.max(1.5f, r * 0.06f), r * 0.56f, fillPaint);
                if (hotSunGlossGrad != null) {
                    fillPaint.setShader(hotSunGlossGrad);
                    fillPaint.setColor(0xFFFFFFFF);
                } else {
                    fillPaint.setColor(0xFFFF8F00);
                }
                c.drawCircle(cx - r * 0.08f, cy, r * 0.56f, fillPaint);
                fillPaint.setShader(null);
                fillPaint.setColor(0x68FFFFFF);
                rTmp3.set(cx - r * 0.42f, cy - r * 0.40f, cx + r * 0.04f, cy - r * 0.06f);
                c.drawOval(rTmp3, fillPaint);

                drawMiniThermometer(c, cx + r * 0.62f, cy + r * 0.24f, r * 1.06f);
                break;
            }
            case 10: { // Cold / Chilly: static 2010-2018 3D beveled metallic frosted-ice snowflake crystal
                float swMain = Math.max(2.2f, r * 0.125f);
                float swBarb = Math.max(1.5f, r * 0.088f);
                drawSnowflake(c, cx + 1.0f, cy + 1.8f, r * 0.88f, 0f, 0x900369A1, swMain);
                strokePaint.setShader(frostGlossGrad);
                strokePaint.setColor(0xFFFFFFFF);
                strokePaint.setStrokeWidth(swMain);
                for (int i = 0; i < 3; i++) {
                    double ang = i * Math.PI / 3.0;
                    float dx = (float) Math.cos(ang) * r * 0.88f;
                    float dy = (float) Math.sin(ang) * r * 0.88f;
                    c.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, strokePaint);
                }
                strokePaint.setStrokeWidth(swBarb);
                for (int i = 0; i < 6; i++) {
                    double ang = i * Math.PI / 3.0;
                    float bx = cx + (float) Math.cos(ang) * r * 0.54f;
                    float by = cy + (float) Math.sin(ang) * r * 0.54f;
                    c.drawLine(bx, by, bx + (float) Math.cos(ang + 0.72) * r * 0.26f, by + (float) Math.sin(ang + 0.72) * r * 0.26f, strokePaint);
                    c.drawLine(bx, by, bx + (float) Math.cos(ang - 0.72) * r * 0.26f, by + (float) Math.sin(ang - 0.72) * r * 0.26f, strokePaint);
                }
                strokePaint.setShader(null);
                fillPaint.setColor(0xFFFFFFFF);
                c.drawCircle(cx, cy, r * 0.14f, fillPaint);
                break;
            }
            case 11: { // Strong Wind: static 2010-2018 3D puffy cloud + glossy shaded curling wind gusts
                drawPuffyCloud3D(c, cx - r * 0.22f, cy - r * 0.24f, r * 0.62f, cloudLightGrad, 0xFFE4ECF4, 0x86FFFFFF);
                float sw = Math.max(2.0f, r * 0.125f);
                drawWindRibbon(c, cx - r * 0.52f, cy + r * 0.14f + 1.5f, r * 1.18f, r * 0.06f, r * 0.24f, 0x40000000, sw);
                drawWindRibbon(c, cx - r * 0.52f, cy + r * 0.14f, r * 1.18f, r * 0.06f, r * 0.24f, 0xF5E8F2FC, sw);
                drawWindRibbon(c, cx - r * 0.76f, cy + r * 0.44f + 1.5f, r * 1.40f, r * 0.07f, -r * 0.22f, 0x40000000, sw * 0.96f);
                drawWindRibbon(c, cx - r * 0.76f, cy + r * 0.44f, r * 1.40f, r * 0.07f, -r * 0.22f, 0xEB6BD8FF, sw * 0.96f);
                drawWindRibbon(c, cx - r * 0.28f, cy - r * 0.12f, r * 0.96f, r * 0.05f, r * 0.20f, 0xD8D4E6F6, sw * 0.86f);
                break;
            }
            default:
                drawPuffyCloud3D(c, cx, cy, r * 0.80f, cloudLightGrad, 0xFFE6EEF6, 0x88FFFFFF);
                break;
        }
    }

    private void drawBluetoothGlyph(Canvas c, float cx, float cy, float r, int color) {
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(Math.max(1.8f, r * 0.22f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.46f, cy - r * 0.44f);
        pathTmp.lineTo(cx + r * 0.50f, cy + r * 0.44f);
        pathTmp.lineTo(cx, cy + r);
        pathTmp.lineTo(cx, cy - r);
        pathTmp.lineTo(cx + r * 0.50f, cy - r * 0.44f);
        pathTmp.lineTo(cx - r * 0.46f, cy + r * 0.44f);
        c.drawPath(pathTmp, strokePaint);
    }

    private void drawBatteryAndSignal(Canvas c, float x, float cy, float r, boolean on, int batPct, int sigBars) {
        float bw = r * 2.10f;
        float bh = r * 1.32f;
        boolean hasBat = on && batPct >= 0;
        strokePaint.setShader(null);
        strokePaint.setColor(hasBat ? 0xFFD4DCE6 : 0x589AA6B4);
        strokePaint.setStrokeWidth(Math.max(1.4f, r * 0.12f));
        c.drawRect(x, cy - bh * 0.5f, x + bw, cy + bh * 0.5f, strokePaint);

        fillPaint.setShader(null);
        if (hasBat) {
            float fillFrac = Math.max(0.06f, Math.min(1f, batPct / 100f));
            float innerPad = r * 0.22f;
            int batColor = (batPct <= 20) ? 0xFFFF5252 : ((batPct <= 40) ? 0xFFFFB74D : 0xFF4ADE80);
            fillPaint.setColor(batColor);
            c.drawRect(
                    x + innerPad,
                    cy - bh * 0.5f + innerPad,
                    x + innerPad + (bw - innerPad * 2f) * fillFrac,
                    cy + bh * 0.5f - innerPad,
                    fillPaint);
        }
        // Battery terminal nub
        fillPaint.setColor(hasBat ? 0xFFD4DCE6 : 0x589AA6B4);
        c.drawRect(x + bw, cy - bh * 0.22f, x + bw + r * 0.22f, cy + bh * 0.22f, fillPaint);

        float nextX = x + bw + r * 0.65f;
        if (hasBat) {
            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xE8DCE6F0);
            textPaint.setTextSize(r * 1.15f);
            timeSb.setLength(0);
            timeSb.append(batPct).append('%');
            textPaint.getFontMetrics(fmTmp);
            float baseY = cy - (fmTmp.ascent + fmTmp.descent) * 0.5f;
            c.drawText(timeSb, 0, timeSb.length(), nextX, baseY, textPaint);
            nextX += textPaint.measureText(timeSb, 0, timeSb.length()) + r * 0.72f;
        } else {
            nextX += r * 0.30f;
        }

        // 4 ascending vertical signal bars driven strictly by real connected device signal (0..4)
        boolean hasSig = on && sigBars >= 0;
        float baseY = cy + bh * 0.55f;
        float maxBarH = r * 1.82f;
        float barW = Math.max(1.5f, r * 0.21f);
        float step = r * 0.41f;
        for (int b = 0; b < 4; b++) {
            float bhCurr = maxBarH * (0.24f + b * 0.253f);
            boolean lit = hasSig && (b < sigBars);
            fillPaint.setColor(lit ? 0xFFE4EEF8 : 0x3C8A96A4);
            c.drawRect(nextX + b * step, baseY - bhCurr, nextX + b * step + barW, baseY, fillPaint);
        }
    }

    private void drawPhoneGlyph(Canvas c, float cx, float cy, float r, int color) {
        // Sleek curved Pioneer ergonomic telephone handset (slender crescent waist + distinct rounded earpiece/mouthpiece)
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.68f, cy - r * 0.92f);
        pathTmp.quadTo(cx - r * 0.48f, cy - r * 1.00f, cx - r * 0.34f, cy - r * 0.80f);
        pathTmp.lineTo(cx - r * 0.20f, cy - r * 0.42f);
        pathTmp.quadTo(cx - r * 0.14f, cy - r * 0.26f, cx - r * 0.28f, cy - r * 0.16f);
        pathTmp.lineTo(cx - r * 0.40f, cy - r * 0.08f);
        pathTmp.cubicTo(cx - r * 0.34f, cy + r * 0.14f, cx - r * 0.10f, cy + r * 0.38f, cx + r * 0.14f, cy + r * 0.42f);
        pathTmp.lineTo(cx + r * 0.22f, cy + r * 0.30f);
        pathTmp.quadTo(cx + r * 0.32f, cy + r * 0.16f, cx + r * 0.48f, cy + r * 0.22f);
        pathTmp.lineTo(cx + r * 0.84f, cy + r * 0.38f);
        pathTmp.quadTo(cx + r * 1.00f, cy + r * 0.48f, cx + r * 0.92f, cy + r * 0.72f);
        pathTmp.quadTo(cx + r * 0.82f, cy + r * 0.96f, cx + r * 0.54f, cy + r * 0.94f);
        pathTmp.cubicTo(cx - r * 0.22f, cy + r * 0.88f, cx - r * 0.84f, cy + r * 0.26f, cx - r * 0.88f, cy - r * 0.54f);
        pathTmp.quadTo(cx - r * 0.88f, cy - r * 0.82f, cx - r * 0.68f, cy - r * 0.92f);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
    }

    // -------------------------------------------------------------------------
    // Exact 7-Slot Translucent Glass Dock WITH 6 Crisp Vertical Dividers & Pioneer Icons
    // -------------------------------------------------------------------------

    private void drawSevenSlotDock(
            Canvas canvas,
            int bgOffset,
            int slotsOffset,
            int delOffset,
            String[] pkgs,
            String[] labels,
            boolean editMode) {

        setRect(rTmp, bgOffset);
        float dockH = rTmp.height();
        float rad = dockH * 0.155f;
        float dockTop = rTmp.top;
        float dockBot = rTmp.bottom;

        drawSmokedGlass(canvas, rTmp, rad, dockGlassGrad, editMode ? 0xD8EF5350 : 0x34FFFFFF);

        // Exact 6 vertical etched glass divider lines separating all 7 app slots
        strokePaint.setShader(slotDividerGrad);
        strokePaint.setStrokeWidth(Math.max(1f, 1.2f * sc));
        for (int i = 1; i < 7; i++) {
            float divX = rects[slotsOffset + i * 4];
            canvas.drawLine(divX, dockTop + dockH * 0.04f, divX, dockBot - dockH * 0.04f, strokePaint);
        }
        strokePaint.setShader(null);

        for (int i = 0; i < 7; i++) {
            setRect(rTmp, slotsOffset + i * 4);
            float slotH = rTmp.height();
            float iconSz = Math.min(slotH * 0.49f, rTmp.width() * 0.54f);
            float ix = rTmp.centerX() - iconSz * 0.5f;
            float iy = rTmp.top + slotH * 0.135f;
            rTmp2.set(ix, iy, ix + iconSz, iy + iconSz);

            String pkg = pkgs[i];
            String lbl = labels[i];
            boolean filled = pkg != null && !pkg.isEmpty();

            if (filled) {
                boolean isSettingsUpdate = NativeBridge.INTERNAL_SETTINGS_PKG.equals(pkg)
                        && (iState[58] == 3 || iState[58] == 4 || iState[58] == 5);
                if (isSettingsUpdate) {
                    drawDockUpdateIcon(canvas, rTmp2, true);
                } else if (!drawPioneerDockVectorIcon(canvas, rTmp2, pkg, lbl, true)) {
                    Bitmap icon = bridge.getAppIcon(pkg);
                    if (icon != null && !icon.isRecycled()) {
                        canvas.drawBitmap(icon, null, rTmp2, bmpPaint);
                    } else {
                        drawFallbackAppIcon(canvas, rTmp2, lbl);
                    }
                }

                // Single-line or 2-line centered label matching Pioneer dock typography
                // When an OTA update is available, Settings transforms into "Update" + crisp orange circle!
                if (isSettingsUpdate) {
                    final String updLbl = "Update";
                    textPaint.setTypeface(tfBold);
                    textPaint.setTextSize(slotH * 0.136f);
                    float lblW = textPaint.measureText(updLbl);
                    float dotR = Math.max(3.6f * sc, slotH * 0.044f);
                    float gap = Math.max(4.5f * sc, dotR * 1.15f);
                    float totalW = lblW + gap + dotR * 2f;
                    float startX = rTmp.centerX() - totalW * 0.5f;
                    float baseY = rTmp.top + slotH * 0.86f;

                    textPaint.setTextAlign(Paint.Align.LEFT);
                    textPaint.setColor(0xFFFFFFFF);
                    canvas.drawText(updLbl, startX, baseY, textPaint);

                    textPaint.getFontMetrics(fmTmp);
                    float dotCy = baseY + (fmTmp.ascent + fmTmp.descent) * 0.5f;
                    float dotCx = startX + lblW + gap + dotR;
                    // Single crisp solid automotive amber-orange dot ONLY beside "Update" (zero glow slop)
                    fillPaint.setShader(null);
                    fillPaint.setColor(0xFFFF8400);
                    canvas.drawCircle(dotCx, dotCy, dotR, fillPaint);
                    textPaint.setTypeface(tfRegular);
                } else {
                    textPaint.setTypeface(tfRegular);
                    textPaint.setTextAlign(Paint.Align.CENTER);
                    textPaint.setColor(0xF2F2F6FA);
                    textPaint.setTextSize(slotH * 0.136f);
                    float maxLblW = rTmp.width() - 14f * sc;
                    if ("Bluetooth Audio".equals(lbl)) {
                        canvas.drawText("Bluetooth", rTmp.centerX(), rTmp.top + slotH * 0.78f, textPaint);
                        canvas.drawText("Audio", rTmp.centerX(), rTmp.top + slotH * 0.925f, textPaint);
                    } else if (textPaint.measureText(lbl) > maxLblW && lbl.indexOf(' ') > 0) {
                        int sp = lbl.indexOf(' ');
                        CharSequence l1 = TextUtils.ellipsize(lbl.substring(0, sp), textPaint, maxLblW, TextUtils.TruncateAt.END);
                        CharSequence l2 = TextUtils.ellipsize(lbl.substring(sp + 1), textPaint, maxLblW, TextUtils.TruncateAt.END);
                        canvas.drawText(l1, 0, l1.length(), rTmp.centerX(), rTmp.top + slotH * 0.78f, textPaint);
                        canvas.drawText(l2, 0, l2.length(), rTmp.centerX(), rTmp.top + slotH * 0.925f, textPaint);
                    } else {
                        CharSequence ell = TextUtils.ellipsize(lbl, textPaint, maxLblW, TextUtils.TruncateAt.END);
                        canvas.drawText(ell, 0, ell.length(), rTmp.centerX(), rTmp.top + slotH * 0.86f, textPaint);
                    }
                }

                if (editMode) {
                    setRect(rTmp2, delOffset + i * 4);
                    fillPaint.setShader(null);
                    fillPaint.setColor(0xECD9383A);
                    canvas.drawCircle(rTmp2.centerX(), rTmp2.centerY(), rTmp2.width() * 0.46f, fillPaint);
                    strokePaint.setColor(0xFFFFFFFF);
                    strokePaint.setStrokeWidth(Math.max(1.8f, rTmp2.width() * 0.09f));
                    float xOff = rTmp2.width() * 0.19f;
                    canvas.drawLine(rTmp2.centerX() - xOff, rTmp2.centerY() - xOff,
                            rTmp2.centerX() + xOff, rTmp2.centerY() + xOff, strokePaint);
                    canvas.drawLine(rTmp2.centerX() + xOff, rTmp2.centerY() - xOff,
                            rTmp2.centerX() - xOff, rTmp2.centerY() + xOff, strokePaint);
                }
            } else {
                float cr = iconSz * 0.22f;
                fillPaint.setShader(null);
                fillPaint.setColor(0x14FFFFFF);
                canvas.drawRoundRect(rTmp2, cr, cr, fillPaint);
                dashPaint.setColor(editMode ? 0xC8FFFFFF : 0x45FFFFFF);
                dashPaint.setStrokeWidth(Math.max(1.2f, 1.4f * sc));
                canvas.drawRoundRect(rTmp2, cr, cr, dashPaint);

                strokePaint.setColor(editMode ? 0xFFFFFFFF : 0x8CFFFFFF);
                strokePaint.setStrokeWidth(Math.max(1.8f, iconSz * 0.036f));
                float pr = iconSz * 0.19f;
                canvas.drawLine(rTmp2.centerX() - pr, rTmp2.centerY(), rTmp2.centerX() + pr, rTmp2.centerY(), strokePaint);
                canvas.drawLine(rTmp2.centerX(), rTmp2.centerY() - pr, rTmp2.centerX(), rTmp2.centerY() + pr, strokePaint);

                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0x88DCE2EA);
                textPaint.setTextSize(slotH * 0.136f);
                canvas.drawText("Add App", rTmp.centerX(), rTmp.top + slotH * 0.86f, textPaint);
            }
        }
    }

    /**
     * Draws authentic Pioneer vector icons for the 7 automotive dock slots.
     * Returns false for user-pinned third-party apps so their real APK icons render instead.
     */
    private boolean drawPioneerDockVectorIcon(Canvas c, RectF box, String pkg, String lbl, boolean inDock) {
        if (NativeBridge.INTERNAL_CARPLAY_PKG.equals(pkg) || "Apple CarPlay".equals(lbl)) {
            drawCarPlayIcon(c, box, inDock);
            return true;
        }
        if (NativeBridge.INTERNAL_ANDROID_AUTO_PKG.equals(pkg) || "Android Auto".equals(lbl)) {
            drawAndroidAutoIcon(c, box);
            return true;
        }
        if (NativeBridge.INTERNAL_DAB_PKG.equals(pkg) || "Digital Radio".equals(lbl)) {
            drawDabIcon(c, box);
            return true;
        }
        if (NativeBridge.INTERNAL_RADIO_PKG.equals(pkg) || "Radio".equals(lbl)) {
            drawRadioIcon(c, box);
            return true;
        }
        if (NativeBridge.INTERNAL_BT_AUDIO_PKG.equals(pkg) || "Bluetooth Audio".equals(lbl)) {
            drawBluetoothAudioIcon(c, box);
            return true;
        }
        if (NativeBridge.INTERNAL_PHONE_PKG.equals(pkg) || "Phone".equals(lbl)) {
            drawDockPhoneIcon(c, box);
            return true;
        }
        if (NativeBridge.INTERNAL_SETTINGS_PKG.equals(pkg) || "Settings".equals(lbl)) {
            drawSettingsGearIcon(c, box, inDock);
            return true;
        }
        return false;
    }

    private void drawCarPlayIcon(Canvas c, RectF box, boolean useDockGrad) {
        float cr = box.width() * 0.23f;
        if (useDockGrad && carPlayDockGrad != null) {
            fillPaint.setShader(carPlayDockGrad);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(0xFF0BCC1E);
        }
        c.drawRoundRect(box, cr, cr, fillPaint);
        fillPaint.setShader(null);

        // Crisp white open C-arc (~296 deg, gap on right)
        float cx = box.centerX(), cy = box.centerY();
        float ar = box.width() * 0.315f;
        rTmp3.set(cx - ar, cy - ar, cx + ar, cy + ar);
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFFFFFFF);
        strokePaint.setStrokeWidth(Math.max(2.2f, box.width() * 0.068f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        c.drawArc(rTmp3, 32f, 296f, false, strokePaint);

        // Solid white play triangle centered inside the C-arc
        fillPaint.setColor(0xFFFFFFFF);
        pathTmp.reset();
        pathTmp.moveTo(cx - ar * 0.22f, cy - ar * 0.44f);
        pathTmp.lineTo(cx + ar * 0.50f, cy);
        pathTmp.lineTo(cx - ar * 0.22f, cy + ar * 0.44f);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
        strokePaint.setStrokeWidth(Math.max(1.6f, box.width() * 0.036f));
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        c.drawPath(pathTmp, strokePaint);
    }

    private void drawAndroidAutoIcon(Canvas c, RectF box) {
        float cx = box.centerX();
        float w = box.width();
        float h = box.height();
        float topY = box.top + h * 0.03f;
        float botY = box.bottom - h * 0.10f;

        // Outer sky-blue (#00A9F7) rounded arrowhead triangle
        fillPaint.setShader(null);
        fillPaint.setColor(0xFF00A9F7);
        pathTmp.reset();
        pathTmp.moveTo(cx - w * 0.06f, topY + h * 0.06f);
        pathTmp.quadTo(cx, topY - h * 0.02f, cx + w * 0.06f, topY + h * 0.06f);
        pathTmp.lineTo(cx + w * 0.47f, botY - h * 0.06f);
        pathTmp.quadTo(cx + w * 0.50f, botY + h * 0.03f, cx + w * 0.39f, botY + h * 0.03f);
        pathTmp.lineTo(cx - w * 0.39f, botY + h * 0.03f);
        pathTmp.quadTo(cx - w * 0.50f, botY + h * 0.03f, cx - w * 0.47f, botY - h * 0.06f);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);

        // Inner tall crisp white upward navigation chevron extending subtly below the blue edge
        float innerTop = box.top + h * 0.34f;
        float innerBot = box.bottom + h * 0.01f;
        float notchY = botY - h * 0.06f;

        // Subtle right-side depth shadow on white chevron
        fillPaint.setColor(0xFFE6EEF6);
        pathTmp.reset();
        pathTmp.moveTo(cx, innerTop);
        pathTmp.lineTo(cx + w * 0.35f, innerBot - h * 0.03f);
        pathTmp.quadTo(cx + w * 0.38f, innerBot + h * 0.03f, cx + w * 0.31f, innerBot + h * 0.01f);
        pathTmp.lineTo(cx, notchY);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);

        fillPaint.setColor(0xFFFFFFFF);
        pathTmp.reset();
        pathTmp.moveTo(cx, innerTop);
        pathTmp.lineTo(cx + w * 0.33f, innerBot - h * 0.03f);
        pathTmp.quadTo(cx + w * 0.36f, innerBot + h * 0.02f, cx + w * 0.29f, innerBot);
        pathTmp.lineTo(cx, notchY);
        pathTmp.lineTo(cx - w * 0.29f, innerBot);
        pathTmp.quadTo(cx - w * 0.36f, innerBot + h * 0.02f, cx - w * 0.33f, innerBot - h * 0.03f);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
    }

    private void drawDabIcon(Canvas c, RectF box) {
        float w = box.width() * 1.14f;
        float ph = box.height() * 0.56f;
        float pLeft = box.centerX() - w * 0.5f;
        float pRight = box.centerX() + w * 0.5f;
        float pTop = box.top + box.height() * 0.36f;
        float pBot = pTop + ph;
        float cr = ph * 0.34f;
        float splitX = pLeft + w * 0.67f;

        // Sleek low-angled white telescopic antenna above pill
        strokePaint.setShader(null);
        strokePaint.setColor(0xF5FFFFFF);
        strokePaint.setStrokeWidth(Math.max(2.0f, box.height() * 0.048f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(pLeft + w * 0.14f, pTop + 1f, pRight - w * 0.07f, box.top + box.height() * 0.13f, strokePaint);

        // Dark pill background
        fillPaint.setShader(null);
        fillPaint.setColor(0xE010141B);
        rTmp3.set(pLeft, pTop, pRight, pBot);
        c.drawRoundRect(rTmp3, cr, cr, fillPaint);

        // Left 67% solid white rounded panel (clipped to pill rounded rect)
        c.save();
        pathTmp.reset();
        pathTmp.addRoundRect(rTmp3, cr, cr, Path.Direction.CW);
        c.clipPath(pathTmp);
        fillPaint.setColor(0xF8FFFFFF);
        c.drawRect(pLeft, pTop, splitX, pBot, fillPaint);
        c.restore();

        // Crisp white pill outline
        strokePaint.setStrokeWidth(Math.max(1.8f, box.height() * 0.044f));
        c.drawRoundRect(rTmp3, cr, cr, strokePaint);

        // Bold dark "dab" cut-out text in white left panel
        textPaint.setTypeface(tfBold);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(0xFF10141B);
        textPaint.setTextScaleX(0.95f);
        textPaint.setTextSize(ph * 0.64f);
        canvasDrawCenteredText(c, "dab", (pLeft + splitX) * 0.5f, (pTop + pBot) * 0.5f);
        textPaint.setTextScaleX(1.0f);
        textPaint.setTypeface(tfRegular);

        // Crisp white "+" cleanly centered inside dark right section
        float pcx = (splitX + pRight) * 0.50f;
        float pcy = (pTop + pBot) * 0.50f;
        float pr = ph * 0.20f;
        strokePaint.setColor(0xFFFFFFFF);
        strokePaint.setStrokeWidth(Math.max(2.0f, ph * 0.088f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(pcx - pr, pcy, pcx + pr, pcy, strokePaint);
        c.drawLine(pcx, pcy - pr, pcx, pcy + pr, strokePaint);
    }

    private void drawRadioIcon(Canvas c, RectF box) {
        float cx = box.centerX(), cy = box.centerY();
        float w = box.width();
        fillPaint.setShader(null);
        fillPaint.setColor(0xFFFF233A);
        c.drawCircle(cx, cy, w * 0.125f, fillPaint);

        strokePaint.setShader(null);
        strokePaint.setColor(0xFFFF233A);
        strokePaint.setStrokeWidth(Math.max(2.4f, w * 0.072f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);

        float r1 = w * 0.275f;
        rTmp3.set(cx - r1, cy - r1, cx + r1, cy + r1);
        c.drawArc(rTmp3, -48f, 96f, false, strokePaint);
        c.drawArc(rTmp3, 132f, 96f, false, strokePaint);

        float r2 = w * 0.440f;
        rTmp3.set(cx - r2, cy - r2, cx + r2, cy + r2);
        c.drawArc(rTmp3, -48f, 96f, false, strokePaint);
        c.drawArc(rTmp3, 132f, 96f, false, strokePaint);
    }

    private void drawBluetoothAudioIcon(Canvas c, RectF box) {
        float cx = box.centerX(), cy = box.centerY();
        float pw = box.width() * 0.67f;
        float ph = box.height() * 1.02f;
        rTmp3.set(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f);
        fillPaint.setShader(null);
        fillPaint.setColor(0xFF0082F1);
        c.drawRoundRect(rTmp3, pw * 0.5f, pw * 0.5f, fillPaint);

        // Bold white Bluetooth rune inside pill
        float br = ph * 0.35f;
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFFFFFFF);
        strokePaint.setStrokeWidth(Math.max(2.2f, pw * 0.105f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.MITER);
        pathTmp.reset();
        pathTmp.moveTo(cx - br * 0.46f, cy - br * 0.44f);
        pathTmp.lineTo(cx + br * 0.48f, cy + br * 0.44f);
        pathTmp.lineTo(cx, cy + br);
        pathTmp.lineTo(cx, cy - br);
        pathTmp.lineTo(cx + br * 0.48f, cy - br * 0.44f);
        pathTmp.lineTo(cx - br * 0.46f, cy + br * 0.44f);
        c.drawPath(pathTmp, strokePaint);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
    }

    private void drawDockPhoneIcon(Canvas c, RectF box) {
        drawPhoneGlyph(c, box.centerX(), box.centerY(), box.width() * 0.45f, 0xFF0CE06B);
    }

    /**
     * Draws an authentic Kenwood eXcelon + Pioneer DMH Firmware Update icon (1.3.H9):
     * - Floating brushed satin-aluminum dual-sweep ring with CNC tangent-aligned arrowheads
     *   (same visual mass & brushed metal finish as the Pioneer Settings gear, zero AI blue box)
     * - Solid machined Kenwood/Pioneer instrument-blue firmware download arrow + load bar in center
     * - Zero orange badge on the icon itself (orange dot appears ONLY beside the "Update" label)
     */
    private void drawDockUpdateIcon(Canvas c, RectF box, boolean useDockGrad) {
        float cx = box.centerX();
        float cy = box.centerY();
        float sz = box.width();
        float rOut = sz * 0.478f;
        float rIn = sz * 0.348f;
        float rMid = (rOut + rIn) * 0.5f;
        float headFlare = sz * 0.068f;
        float headLen = sz * 0.175f;

        rTmp3.set(cx - rOut, cy - rOut, cx + rOut, cy + rOut);
        rTmp4.set(cx - rIn, cy - rIn, cx + rIn, cy + rIn);

        // 1. Brushed Satin-Aluminum Outer Sweep Ring + Tangent-Aligned CNC Arrowheads
        pathTmp.reset();
        pathTmp.setFillType(Path.FillType.WINDING);
        for (int s = 0; s < 2; s++) {
            float startDeg = (s == 0) ? -156f : 24f;
            float endDeg = (s == 0) ? -34f : 146f;
            float sweepDeg = endDeg - startDeg;

            double sa = Math.toRadians(startDeg);
            double ea = Math.toRadians(endDeg);
            float sxOut = cx + (float) Math.cos(sa) * rOut;
            float syOut = cy + (float) Math.sin(sa) * rOut;
            float exIn = cx + (float) Math.cos(ea) * rIn;
            float eyIn = cy + (float) Math.sin(ea) * rIn;

            // Thick circular arc band (outer clockwise -> inner counter-clockwise)
            pathTmp.moveTo(sxOut, syOut);
            pathTmp.arcTo(rTmp3, startDeg, sweepDeg, false);
            pathTmp.lineTo(exIn, eyIn);
            pathTmp.arcTo(rTmp4, endDeg, -sweepDeg, false);
            pathTmp.close();

            // True tangent-aligned CNC triangular arrowhead at endDeg
            float radX = (float) Math.cos(ea);
            float radY = (float) Math.sin(ea);
            float tanX = -radY;
            float tanY = radX;
            float bx = cx + radX * rMid - tanX * (sz * 0.015f);
            float by = cy + radY * rMid - tanY * (sz * 0.015f);
            float halfBase = (rOut - rIn) * 0.5f + headFlare;

            pathTmp.moveTo(bx + radX * halfBase, by + radY * halfBase);
            pathTmp.lineTo(bx + tanX * headLen, by + tanY * headLen);
            pathTmp.lineTo(bx - radX * halfBase, by - radY * halfBase);
            pathTmp.close();
        }

        if (useDockGrad && updateMetalGrad != null) {
            fillPaint.setShader(updateMetalGrad);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(0xFFC4CDD8);
        }
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);

        // Crisp subtle machined top bevel edge along upper aluminum sweep arc
        float bevelR = rOut - sz * 0.009f;
        rTmp3.set(cx - bevelR, cy - bevelR, cx + bevelR, cy + bevelR);
        strokePaint.setShader(null);
        strokePaint.setColor(0xA6FAFCFF);
        strokePaint.setStrokeWidth(Math.max(1.0f, sz * 0.015f));
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        c.drawArc(rTmp3, -154f, 119f, false, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);

        // 2. Solid Machined Kenwood/Pioneer Instrument-Blue Firmware Download Arrow + Load Bar
        float stemHw = sz * 0.066f;
        float headHw = sz * 0.172f;
        float stemTop = cy - sz * 0.215f;
        float shoulderY = cy - sz * 0.015f;
        float tipY = cy + sz * 0.148f;

        pathTmp.reset();
        pathTmp.moveTo(cx - stemHw, stemTop);
        pathTmp.lineTo(cx + stemHw, stemTop);
        pathTmp.lineTo(cx + stemHw, shoulderY);
        pathTmp.lineTo(cx + headHw, shoulderY);
        pathTmp.lineTo(cx, tipY);
        pathTmp.lineTo(cx - headHw, shoulderY);
        pathTmp.lineTo(cx - stemHw, shoulderY);
        pathTmp.close();

        if (useDockGrad && updateDockGrad != null) {
            fillPaint.setShader(updateDockGrad);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(0xFF128AF2);
        }
        c.drawPath(pathTmp, fillPaint);

        float barHw = sz * 0.180f;
        rTmp3.set(cx - barHw, cy + sz * 0.194f, cx + barHw, cy + sz * 0.248f);
        float barCr = sz * 0.020f;
        c.drawRoundRect(rTmp3, barCr, barCr, fillPaint);
        fillPaint.setShader(null);
    }

    private void drawSettingsGearIcon(Canvas c, RectF box, boolean useDockGrad) {
        // Precision matte-silver 8-tooth gear with genuine transparent EVEN_ODD center hole
        float cx = box.centerX(), cy = box.centerY();
        float rOuter = box.width() * 0.485f;
        float rRoot = box.width() * 0.365f;
        float rHole = box.width() * 0.215f;

        pathTmp.reset();
        pathTmp.setFillType(Path.FillType.EVEN_ODD);
        int teeth = 8;
        double step = (2.0 * Math.PI) / teeth;
        for (int k = 0; k < teeth; k++) {
            double base = k * step - Math.PI * 0.5;
            double a0 = base - step * 0.31;
            double a1 = base - step * 0.20;
            double a2 = base + step * 0.20;
            double a3 = base + step * 0.31;
            float x0 = cx + (float) Math.cos(a0) * rRoot;
            float y0 = cy + (float) Math.sin(a0) * rRoot;
            float x1 = cx + (float) Math.cos(a1) * rOuter;
            float y1 = cy + (float) Math.sin(a1) * rOuter;
            float x2 = cx + (float) Math.cos(a2) * rOuter;
            float y2 = cy + (float) Math.sin(a2) * rOuter;
            float x3 = cx + (float) Math.cos(a3) * rRoot;
            float y3 = cy + (float) Math.sin(a3) * rRoot;
            if (k == 0) pathTmp.moveTo(x0, y0);
            else pathTmp.lineTo(x0, y0);
            pathTmp.lineTo(x1, y1);
            pathTmp.lineTo(x2, y2);
            pathTmp.lineTo(x3, y3);
        }
        pathTmp.close();
        pathTmp.addCircle(cx, cy, rHole, Path.Direction.CCW);

        if (useDockGrad && gearDockGrad != null) {
            fillPaint.setShader(gearDockGrad);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(0xFFB4BDC7);
        }
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);
        pathTmp.setFillType(Path.FillType.WINDING);
    }

    private void drawFallbackAppIcon(Canvas c, RectF box, String label) {
        float r = box.width() * 0.22f;
        fillPaint.setShader(null);
        fillPaint.setColor(0x28FFFFFF);
        c.drawRoundRect(box, r, r, fillPaint);
        strokePaint.setColor(0x38FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
        c.drawRoundRect(box, r, r, strokePaint);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTypeface(tfLight);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(box.width() * 0.42f);
        String ch = (label != null && !label.isEmpty()) ? label.substring(0, 1).toUpperCase(Locale.getDefault()) : "?";
        canvasDrawCenteredText(c, ch, box.centerX(), box.centerY());
        textPaint.setTypeface(tfRegular);
    }

    // -------------------------------------------------------------------------
    // PAGE 2: 13-BAND GRAPHIC EQ / DSP + 2 USER CUSTOM PRESETS (Auto moved to Settings)
    // -------------------------------------------------------------------------

    private void drawPage2EqDsp(Canvas canvas) {
        setRect(rTmp, 192);
        float hdrH = rTmp.height();
        drawSmokedGlass(canvas, rTmp, hdrH * 0.16f, tileGlassGrad, 0x42FFFFFF);

        // Left tappable EQ/DSP App Logo button (replaces the removed "Open DSP / EQ" button)
        setRect(rTmp2, 196);
        float logoBoxSz = rTmp2.width();
        float logoRad = logoBoxSz * 0.22f;
        fillPaint.setShader(null);
        fillPaint.setColor(0x1EFFFFFF);
        canvas.drawRoundRect(rTmp2, logoRad, logoRad, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0x5238B6FF);
        strokePaint.setStrokeWidth(Math.max(1.1f, 1.25f * sc));
        canvas.drawRoundRect(rTmp2, logoRad, logoRad, strokePaint);

        float iconInset = logoBoxSz * 0.09f;
        rTmp3.set(rTmp2.left + iconInset, rTmp2.top + iconInset, rTmp2.right - iconInset, rTmp2.bottom - iconInset);
        Bitmap dspIcon = bridge.getAppIcon(strSnap[8]);
        if (dspIcon != null && !dspIcon.isRecycled()) {
            canvas.drawBitmap(dspIcon, null, rTmp3, bmpPaint);
        } else {
            strokePaint.setColor(0xE8FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.8f, logoBoxSz * 0.048f));
            for (int b = -1; b <= 1; b++) {
                float bx = rTmp2.centerX() + b * logoBoxSz * 0.21f;
                canvas.drawLine(bx, rTmp2.top + logoBoxSz * 0.26f, bx, rTmp2.bottom - logoBoxSz * 0.26f, strokePaint);
            }
        }

        boolean eqOn = iState[64] == 1;
        boolean dspDetected = iState[65] == 1 && strSnap[35] != null && !strSnap[35].isEmpty();

        float tx = rTmp2.right + hdrH * 0.18f;
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0x98CFD6DE);
        textPaint.setTextSize(hdrH * 0.18f);
        canvas.drawText(eqOn ? "13-Band Graphic EQ · ON" : "13-Band Graphic EQ · Bypassed",
                tx, rTmp.top + hdrH * 0.38f, textPaint);

        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(hdrH * 0.26f);
        float hdrRightLimit = (rects[460] > tx + 40f) ? rects[460] : rects[204];
        float maxW = Math.max(70f, hdrRightLimit - tx - 14f * sc);
        CharSequence ellDsp = TextUtils.ellipsize(strSnap[9], textPaint, maxW, TextUtils.TruncateAt.END);
        canvas.drawText(ellDsp, 0, ellDsp.length(), tx, rTmp.top + hdrH * 0.74f, textPaint);

        setRect(rTmp2, 460);
        drawGlassButton(canvas, rTmp2, eqOn ? "EQ: ON" : "EQ: OFF", eqOn, eqOn);

        setRect(rTmp2, 204);
        drawGlassButton(canvas, rTmp2, "Select App", false, false);

        setRect(rTmp, 208);
        drawSmokedGlass(canvas, rTmp, rTmp.height() * 0.045f, mediaGlassGrad, 0x42FFFFFF);

        // 8 Preset Buttons: Flat, Bass, Rock, Pop, Jazz, Vocal, Custom 1, Custom 2 (rects[412..444])
        int activePreset = iState[20];
        boolean eqSaveMode = iState[49] == 1;
        for (int i = 0; i < 8; i++) {
            setRect(rTmp2, 412 + i * 4);
            if (eqSaveMode && i == 6) {
                drawGlassButton(canvas, rTmp2, "Save -> C1", true, true);
            } else if (eqSaveMode && i == 7) {
                drawGlassButton(canvas, rTmp2, "Save -> C2", true, true);
            } else {
                drawGlassButton(canvas, rTmp2, EQ_PRESETS[i], eqOn && activePreset == i, false);
            }
        }

        // 13-Band Graphic EQ area (rects[360..412], values iState[36..49])
        float firstBandCx = rects[360] + rects[362] * 0.5f;
        float lastBandCx = rects[360 + 12 * 4] + rects[360 + 12 * 4 + 2] * 0.5f;
        float slTop = rects[361] + rects[363] * 0.10f;
        float slBot = rects[361] + rects[363] * 0.885f;
        float slMid = (slTop + slBot) * 0.5f;

        strokePaint.setShader(null);
        strokePaint.setColor(0x1CFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.0f * sc));
        canvas.drawLine(firstBandCx, slTop, lastBandCx, slTop, strokePaint);
        strokePaint.setColor(0x2CFFFFFF);
        canvas.drawLine(firstBandCx, slMid, lastBandCx, slMid, strokePaint);
        strokePaint.setColor(0x1CFFFFFF);
        canvas.drawLine(firstBandCx, slBot, lastBandCx, slBot, strokePaint);

        eqCurvePath.reset();
        for (int i = 0; i < 13; i++) {
            setRect(rTmp2, 360 + i * 4);
            float cx = rTmp2.centerX();
            float norm = (iState[36 + i] + 100f) / 200f;
            float ky = slBot - norm * (slBot - slTop);
            if (i == 0) {
                eqCurvePath.moveTo(cx, ky);
            } else {
                eqCurvePath.lineTo(cx, ky);
            }
        }
        if (eqOn) {
            pathTmp.set(eqCurvePath);
            pathTmp.lineTo(lastBandCx, slBot);
            pathTmp.lineTo(firstBandCx, slBot);
            pathTmp.close();
            fillPaint.setShader(eqFillGrad);
            canvas.drawPath(pathTmp, fillPaint);
            fillPaint.setShader(null);
        }

        strokePaint.setColor(eqOn ? 0xE838B6FF : 0x528094A8);
        strokePaint.setStrokeWidth(Math.max(1.8f, 2.0f * sc));
        canvas.drawPath(eqCurvePath, strokePaint);

        float slotW = Math.max(24f, rects[362]);
        float slotH = Math.max(80f, rects[363]);
        float capW = Math.min(slotW * 0.34f, 15f * sc);
        float capH = Math.min(slotH * 0.024f, 6.8f * sc);
        float dbFont = Math.min(slotW * 0.225f, 12.5f * sc);
        float freqFont = Math.min(slotW * 0.245f, 13.8f * sc);
        boolean showDbUnit = slotW >= 58f;

        for (int i = 0; i < 13; i++) {
            setRect(rTmp2, 360 + i * 4);
            int val = iState[36 + i];
            float norm = (val + 100f) / 200f;
            float cx = rTmp2.centerX();
            float knobY = slBot - norm * (slBot - slTop);

            fillPaint.setShader(null);
            fillPaint.setColor(eqOn ? 0x30FFFFFF : 0x1EFFFFFF);
            canvas.drawRect(cx - 1.2f * sc, slTop, cx + 1.2f * sc, slBot, fillPaint);

            fillPaint.setColor(eqOn ? 0xFF38B6FF : 0x4C7C90A4);
            canvas.drawRect(cx - 1.5f * sc, knobY, cx + 1.5f * sc, slBot, fillPaint);

            fillPaint.setColor(eqOn ? 0xEA14181F : 0xCC14181F);
            canvas.drawRoundRect(cx - capW, knobY - capH, cx + capW, knobY + capH, 3f * sc, 3f * sc, fillPaint);
            strokePaint.setColor(eqOn ? 0xD8FFFFFF : 0x70A8B4C2);
            strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
            canvas.drawRoundRect(cx - capW, knobY - capH, cx + capW, knobY + capH, 3f * sc, 3f * sc, strokePaint);
            canvas.drawLine(cx - capW * 0.45f, knobY, cx + capW * 0.45f, knobY, strokePaint);

            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(eqOn ? (val == 0 ? 0x90B8C4D0 : 0xD8E2EEF8) : 0x6A90A0B0);
            textPaint.setTextSize(dbFont);
            formatDbValue(Math.round(val * 0.12f), showDbUnit);
            canvas.drawText(timeSb, 0, timeSb.length(), cx, rTmp2.top + slotH * 0.062f, textPaint);

            textPaint.setColor(eqOn ? 0xE0E4EAEF : 0x8AA0B0C0);
            textPaint.setTextSize(freqFont);
            canvas.drawText(EQ_BAND_LABELS[i], cx, rTmp2.bottom - slotH * 0.022f, textPaint);
        }

        // Subtle passthrough banner when EQ is OFF so user knows native DSP / audio is 100% untouched
        if (!eqOn) {
            otaSb.setLength(0);
            if (dspDetected) {
                otaSb.append("EQ OFF · ").append(strSnap[35]).append(" Active (No Drop)");
            } else {
                otaSb.append("EQ OFF · Native Audio / DSP Passthrough");
            }
            float bH = Math.max(24f, slotH * 0.115f);
            float bFont = Math.max(11f, Math.min(bH * 0.48f, 16f * sc));
            textPaint.setTypeface(tfBold);
            textPaint.setTextSize(bFont);
            float bandsMidX = (firstBandCx + lastBandCx) * 0.5f;
            float maxPillW = Math.max(120f, (lastBandCx - firstBandCx) * 0.88f);
            CharSequence ellBypass = TextUtils.ellipsize(otaSb, textPaint, maxPillW - bH, TextUtils.TruncateAt.END);
            float bW = Math.min(maxPillW, textPaint.measureText(ellBypass, 0, ellBypass.length()) + bH * 1.15f);
            float bCy = slTop + (slBot - slTop) * 0.24f;
            rTmp3.set(bandsMidX - bW * 0.5f, bCy - bH * 0.5f, bandsMidX + bW * 0.5f, bCy + bH * 0.5f);
            fillPaint.setShader(null);
            fillPaint.setColor(0xD80A111D);
            canvas.drawRoundRect(rTmp3, bH * 0.5f, bH * 0.5f, fillPaint);
            strokePaint.setShader(null);
            strokePaint.setColor(0x8A38B6FF);
            strokePaint.setStrokeWidth(Math.max(1.0f, 1.2f * sc));
            canvas.drawRoundRect(rTmp3, bH * 0.5f, bH * 0.5f, strokePaint);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFFE6F6FF);
            canvasDrawCenteredText(canvas, ellBypass.toString(), bandsMidX, bCy);
            textPaint.setTypeface(tfRegular);
        }

        // Right Column: Bass Boost, Surround, and unified full-width Save button
        setRect(rTmp2, 256);
        drawHorizontalAudioSlider(canvas, rTmp2, "Bass Boost", iState[26]);

        setRect(rTmp2, 260);
        drawHorizontalAudioSlider(canvas, rTmp2, "Surround", iState[27]);

        boolean hasUnsaved = (activePreset == 8);
        setRect(rTmp2, 444);
        drawGlassButton(canvas, rTmp2, eqSaveMode ? "Cancel" : "Save", eqSaveMode || hasUnsaved, eqSaveMode);
    }

    private void drawHorizontalAudioSlider(Canvas c, RectF r, String title, int valPct) {
        drawSmokedGlass(c, r, r.height() * 0.12f, tileGlassGrad, 0x38FFFFFF);

        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xE8FFFFFF);
        textPaint.setTextSize(r.height() * 0.18f);
        c.drawText(title, r.left + r.height() * 0.18f, r.top + r.height() * 0.38f, textPaint);

        textPaint.setTextAlign(Paint.Align.RIGHT);
        textPaint.setColor(0xFF38B6FF);
        c.drawText(valPct + "%", r.right - r.height() * 0.18f, r.top + r.height() * 0.38f, textPaint);

        float pad = r.height() * 0.18f;
        float lx = r.left + pad, rx = r.right - pad, cy = r.top + r.height() * 0.72f;
        float barH = Math.max(1.8f, 2.0f * sc);
        fillPaint.setColor(0x38FFFFFF);
        c.drawRect(lx, cy - barH, rx, cy + barH, fillPaint);
        float kx = lx + (rx - lx) * (valPct / 100f);
        fillPaint.setColor(0xFF38B6FF);
        c.drawRect(lx, cy - barH, kx, cy + barH, fillPaint);
        fillPaint.setColor(0xFFFFFFFF);
        c.drawCircle(kx, cy, 6.5f * sc, fillPaint);
    }

    // -------------------------------------------------------------------------
    // PAGE 3 & FULL-SCREEN: KENWOOD + PIONEER FROSTED-MATTE 3D MAP (beta gmap 18)
    // (Real 2-pass blurred map backdrop + cloudy frosted-matte acrylic finish,
    //  Google-Maps 3D on-road turn arrows, stacked "ถัดไป" next-turn strip,
    //  highway warning signs & interactive Yes/No ahead alert card, zero AI slop!)
    // -------------------------------------------------------------------------

    private void applyMistTextShadow() {
        textPaint.setShadowLayer(Math.max(1.5f, 1.9f * sc), 0f, Math.max(0.7f, 0.9f * sc), 0xA802060B);
    }

    private void clearMistTextShadow() {
        textPaint.clearShadowLayer();
    }

    private void drawFrostedBackdropClip(Canvas c, RectF r, float rad) {
        if (activeMapFrostedBmp == null || activeMapFrostedBmp.isRecycled() || activeMapFrostedBounds.isEmpty()) {
            return;
        }
        c.save();
        pathTmp.reset();
        pathTmp.addRoundRect(r, rad, rad, Path.Direction.CW);
        c.clipPath(pathTmp);
        bmpPaint.setAlpha(255);
        bmpPaint.setColorFilter(null);
        c.drawBitmap(activeMapFrostedBmp, null, activeMapFrostedBounds, bmpPaint);
        c.restore();
    }

    private void drawKpMistCard(
            Canvas c, RectF r, float rad, Shader mistGrad, Shader mistVeilGrad,
            int rimColor, float rimW, int edgeReflectionColor) {
        // 1. Real physically-blurred map backdrop clipped cleanly to this card ("กระจกขุ่นของแท้")
        drawFrostedBackdropClip(c, r, rad);

        // 2. Cloudy frosted-matte tint + soft satin diffusion veil
        if (mistGrad != null) {
            applyUnitShader(mistGrad, r);
        } else {
            fillPaint.setShader(null);
            fillPaint.setAlpha(255);
            fillPaint.setColor(0xC2141C27);
        }
        c.drawRoundRect(r, rad, rad, fillPaint);
        if (mistVeilGrad != null) {
            applyUnitShader(mistVeilGrad, r);
            c.drawRoundRect(r, rad, rad, fillPaint);
        }
        fillPaint.setShader(null);

        // 3. Crisp satin frosted outer hairline rim
        strokePaint.setShader(null);
        strokePaint.setColor(rimColor);
        strokePaint.setStrokeWidth(rimW);
        c.drawRoundRect(r, rad, rad, strokePaint);

        // 4. Restrained top frosted bevel hairline (matte optical depth, zero AI glow)
        if (r.width() > 32f) {
            float topPad = Math.max(rad * 0.85f, 6f * sc);
            if (r.right - topPad > r.left + topPad + 6f) {
                strokePaint.setColor(0x2EFFFFFF);
                strokePaint.setStrokeWidth(Math.max(0.85f, 1.0f * sc));
                strokePaint.setStrokeCap(Paint.Cap.ROUND);
                c.drawLine(r.left + topPad, r.top + 1.15f, r.right - topPad, r.top + 1.15f, strokePaint);
            }
        }

        // 5. Subtle Pioneer signature bottom-right optical edge reflection
        if (edgeReflectionColor != 0 && r.width() > 42f) {
            float rx0 = r.left + r.width() * 0.50f;
            float rx1 = r.right - Math.max(rad * 0.85f, 6f * sc);
            if (rx1 > rx0 + 8f) {
                strokePaint.setColor(edgeReflectionColor);
                strokePaint.setStrokeWidth(Math.max(1.2f, 1.45f * sc));
                strokePaint.setStrokeCap(Paint.Cap.ROUND);
                c.drawLine(rx0, r.bottom - 0.9f, rx1, r.bottom - 0.9f, strokePaint);
            }
        }
    }

    private void drawKpGlassCard(
            Canvas c, RectF r, float rad, Shader glassGrad, int rimColor, float rimW, int edgeReflectionColor) {
        drawFrostedBackdropClip(c, r, rad);
        if (glassGrad != null) {
            applyUnitShader(glassGrad, r);
        } else {
            fillPaint.setShader(null);
            fillPaint.setAlpha(255);
            fillPaint.setColor(0xCC0D131D);
        }
        c.drawRoundRect(r, rad, rad, fillPaint);
        if (mapGlassTopSpecGrad != null) {
            applyUnitShader(mapGlassTopSpecGrad, r);
            c.drawRoundRect(r, rad, rad, fillPaint);
        }
        fillPaint.setShader(null);

        // Neutral frosted hairline border matching Home Media / Weather / Dock widgets
        strokePaint.setShader(null);
        strokePaint.setColor(rimColor);
        strokePaint.setStrokeWidth(rimW);
        c.drawRoundRect(r, rad, rad, strokePaint);

        // Subtle Pioneer signature bottom-right optical edge reflection (exact match to Home GPS/Trip card)
        if (edgeReflectionColor != 0 && r.width() > 42f) {
            float rx0 = r.left + r.width() * 0.50f;
            float rx1 = r.right - Math.max(rad * 0.85f, 6f * sc);
            if (rx1 > rx0 + 8f) {
                strokePaint.setColor(edgeReflectionColor);
                strokePaint.setStrokeWidth(Math.max(1.2f, 1.45f * sc));
                strokePaint.setStrokeCap(Paint.Cap.ROUND);
                c.drawLine(rx0, r.bottom - 0.9f, rx1, r.bottom - 0.9f, strokePaint);
            }
        }
    }

    /**
     * Unified Right-Edge Kenwood + Pioneer Vertical Glass Instrument Rail (exact vertical twin of Home Dock!).
     * Houses Compass/Recenter, 3D/2D Perspective, Zoom +, Zoom -, and Map Layers inside ONE sleek smoked-glass chassis.
     */
    private void drawKpInstrumentRail(Canvas c, LiveMapTileRenderer.MapCamera cam) {
        if (page3CompassBtnRect.isEmpty() || page3ZoomOutBtnRect.isEmpty()) return;
        RectF bottomCell = !page3LayersBtnRect.isEmpty() ? page3LayersBtnRect : page3ZoomOutBtnRect;
        rightRailBounds.set(
                page3CompassBtnRect.left,
                page3CompassBtnRect.top,
                page3CompassBtnRect.right,
                bottomCell.bottom);
        float railRad = Math.min(rightRailBounds.width() * 0.24f, 12f * sc);
        drawKpGlassCard(c, rightRailBounds, railRad, mapGlassGrad, 0x3EFFFFFF, Math.max(1.1f, 1.25f * sc), 0);

        boolean recenterNeeded = (cam != null && !cam.isFollowingGps());
        boolean headingMode = (cam != null && cam.isFollowingGps() && cam.isHeadingUp());
        boolean is3d = (cam != null && cam.is3dEnabled());
        boolean trafficOn = (liveMapTileRenderer != null && liveMapTileRenderer.isTrafficLayerActive());
        boolean satOn = (liveMapTileRenderer != null && liveMapTileRenderer.isSatelliteLayer());

        c.save();
        pathTmp.reset();
        pathTmp.addRoundRect(rightRailBounds, railRad, railRad, Path.Direction.CW);
        c.clipPath(pathTmp);

        drawKpRailCellState(c, page3CompassBtnRect,
                activeMapHudBtn == P3_HUD_COMPASS, recenterNeeded || headingMode, 0xFF38B6FF);
        drawKpRailCellState(c, page3Toggle3dBtnRect,
                activeMapHudBtn == P3_HUD_3D, is3d, 0xFF38B6FF);
        drawKpRailCellState(c, page3ZoomInBtnRect,
                activeMapHudBtn == P3_HUD_ZOOM_IN, false, 0xFF38B6FF);
        drawKpRailCellState(c, page3ZoomOutBtnRect,
                activeMapHudBtn == P3_HUD_ZOOM_OUT, false, 0xFF38B6FF);
        if (!page3LayersBtnRect.isEmpty()) {
            drawKpRailCellState(c, page3LayersBtnRect,
                    activeMapHudBtn == P3_HUD_LAYERS, satOn || trafficOn,
                    satOn ? 0xFF34D399 : 0xFF38B6FF);
        }
        c.restore();

        float divInset = rightRailBounds.width() * 0.18f;
        strokePaint.setShader(null);
        strokePaint.setColor(0x2AFFFFFF);
        strokePaint.setStrokeWidth(Math.max(0.95f, 1.05f * sc));
        c.drawLine(rightRailBounds.left + divInset, page3CompassBtnRect.bottom,
                rightRailBounds.right - divInset, page3CompassBtnRect.bottom, strokePaint);
        c.drawLine(rightRailBounds.left + divInset, page3Toggle3dBtnRect.bottom,
                rightRailBounds.right - divInset, page3Toggle3dBtnRect.bottom, strokePaint);
        c.drawLine(rightRailBounds.left + divInset, page3ZoomInBtnRect.bottom,
                rightRailBounds.right - divInset, page3ZoomInBtnRect.bottom, strokePaint);
        if (!page3LayersBtnRect.isEmpty()) {
            c.drawLine(rightRailBounds.left + divInset, page3ZoomOutBtnRect.bottom,
                    rightRailBounds.right - divInset, page3ZoomOutBtnRect.bottom, strokePaint);
        }

        drawKpCompassGlyph(c, page3CompassBtnRect, cam, activeMapHudBtn == P3_HUD_COMPASS);
        drawKp3dGlyph(c, page3Toggle3dBtnRect, is3d, activeMapHudBtn == P3_HUD_3D);

        // Precision Flat-Cap + / - Glyphs (exact twin of Left Capacitive Rail Volume + / -)
        float zArm = Math.min(page3ZoomInBtnRect.width(), page3ZoomInBtnRect.height()) * 0.21f;
        strokePaint.setShader(null);
        strokePaint.setStrokeWidth(Math.max(2.0f, page3ZoomInBtnRect.width() * 0.058f));
        strokePaint.setStrokeCap(Paint.Cap.BUTT);

        strokePaint.setColor(activeMapHudBtn == P3_HUD_ZOOM_IN ? 0xFF66D4FF : 0xFFF2F6FA);
        c.drawLine(page3ZoomInBtnRect.centerX() - zArm, page3ZoomInBtnRect.centerY(),
                page3ZoomInBtnRect.centerX() + zArm, page3ZoomInBtnRect.centerY(), strokePaint);
        c.drawLine(page3ZoomInBtnRect.centerX(), page3ZoomInBtnRect.centerY() - zArm,
                page3ZoomInBtnRect.centerX(), page3ZoomInBtnRect.centerY() + zArm, strokePaint);

        strokePaint.setColor(activeMapHudBtn == P3_HUD_ZOOM_OUT ? 0xFF66D4FF : 0xFFF2F6FA);
        c.drawLine(page3ZoomOutBtnRect.centerX() - zArm, page3ZoomOutBtnRect.centerY(),
                page3ZoomOutBtnRect.centerX() + zArm, page3ZoomOutBtnRect.centerY(), strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);

        if (!page3LayersBtnRect.isEmpty()) {
            drawKpLayersGlyph(c, page3LayersBtnRect, satOn, trafficOn, activeMapHudBtn == P3_HUD_LAYERS);
        }
    }

    private void drawKpRailCellState(Canvas c, RectF cell, boolean pressed, boolean active, int indicatorColor) {
        if (cell == null || cell.isEmpty()) return;
        if (pressed) {
            applyUnitShader(mapGlassActiveGrad, cell);
            c.drawRect(cell, fillPaint);
            fillPaint.setShader(null);
        } else if (active) {
            fillPaint.setShader(null);
            fillPaint.setColor(0x1E38B6FF);
            c.drawRect(cell, fillPaint);
        }
        if (active || pressed) {
            float barH = cell.height() * 0.42f;
            float barW = Math.max(2.2f, 2.5f * sc);
            fillPaint.setShader(null);
            fillPaint.setColor(pressed ? 0xFF7CE2FF : indicatorColor);
            c.drawRoundRect(
                    cell.right - barW - 1.4f, cell.centerY() - barH * 0.5f,
                    cell.right - 1.4f, cell.centerY() + barH * 0.5f,
                    barW * 0.5f, barW * 0.5f, fillPaint);
        }
    }

    private void drawPage3MapApps(Canvas canvas) {
        setRect(rTmp, 264); // map_hero_card (100% of Page 3 frame)
        float cardRad = rTmp.height() * 0.036f;
        boolean allowFetch = (iState[1] == 0 && iState[32] == 0 && fState[0] > 1.15f && mapZoomMode == MAP_ZOOM_NONE);
        drawGoogleMapsWorkspace(canvas, rTmp, cardRad, false, allowFetch);

        // Crisp outer smoked-glass frame matching Home Media/Weather/Dock widgets 1:1
        strokePaint.setShader(null);
        strokePaint.setColor(0x3AFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.2f, 1.3f * sc));
        canvas.drawRoundRect(rTmp, cardRad, cardRad, strokePaint);
    }

    private void drawGoogleMapsWorkspace(
            Canvas canvas, RectF bounds, float cornerRad, boolean isFullScreen, boolean allowFetch) {
        float cardW = bounds.width();
        float cardH = bounds.height();
        if (cardW < 40f || cardH < 40f) return;

        boolean hasFix = iState[14] == 1;
        boolean extNavActive = iState[75] == 1;
        NativeRouteManager.ActiveRoute builtInRt = (nativeRouteManager != null)
                ? nativeRouteManager.getActiveRoute() : null;
        boolean routingBusy = (nativeRouteManager != null && nativeRouteManager.isRoutingInProgress());
        boolean activeNav = (builtInRt != null && builtInRt.navigatingStarted);
        int speed = Math.max(0, Math.round(fState[3]));
        LiveMapTileRenderer.MapCamera wsCam = isFullScreen
                ? getActiveWorkspaceCamera()
                : (liveMapTileRenderer != null ? liveMapTileRenderer.getPage3Camera() : null);
        List<TrafficIncidentManager.Incident> incList = (trafficIncidentManager != null)
                ? trafficIncidentManager.getActiveIncidentsSnapshot() : null;
        TrafficIncidentManager.NearbyAlert nearbyAlert = (trafficIncidentManager != null)
                ? trafficIncidentManager.getActiveNearbyAlert() : null;
        int activeIncCount = (incList != null) ? incList.size() : 0;

        canvas.save();
        if (cornerRad > 0.5f) {
            pathTmp.reset();
            pathTmp.addRoundRect(bounds, cornerRad, cornerRad, Path.Direction.CW);
            canvas.clipPath(pathTmp);
        } else {
            canvas.clipRect(bounds);
        }

        // 1. Live 60 FPS HiDPI Retina 2D/3D Google Maps Canvas + Real Frosted Backdrop Snapshot
        if (liveMapTileRenderer != null && wsCam != null) {
            liveMapTileRenderer.drawInteractiveMap(
                    canvas,
                    bounds,
                    0f,
                    wsCam,
                    bridge.getLastLat(),
                    bridge.getLastLon(),
                    fState[4],
                    hasFix,
                    allowFetch,
                    builtInRt,
                    incList);
            activeMapFrostedBmp = liveMapTileRenderer.getFrostedBackdrop(bounds, wsCam, builtInRt);
            activeMapFrostedBounds.set(bounds);
        } else {
            activeMapFrostedBmp = null;
            fillPaint.setShader(null);
            fillPaint.setAlpha(255);
            fillPaint.setColor(0xFF0A111B);
            canvas.drawRect(bounds, fillPaint);
        }

        float mapPad = Math.max(12f, Math.min(cardH * (isFullScreen ? 0.026f : 0.030f), 18f * sc));
        float cardUiRad = Math.max(9f, 12f * sc);
        float tileUiRad = Math.max(8f, 10.5f * sc);

        // 2. Top-Right "[ ] Full screen" <-> "[>< ย่อจอ]" Architectural Smoked-Glass Tile
        if (isFullScreen) {
            float fsH = Math.max(38f, Math.min(cardH * 0.068f, 48f * sc));
            float fsW = Math.max(fsH * 2.45f, Math.min(cardW * 0.140f, 146f * sc));
            page3FullScreenBtnRect.set(bounds.right - mapPad - fsW, bounds.top + mapPad,
                    bounds.right - mapPad, bounds.top + mapPad + fsH);
        } else {
            setRect(page3FullScreenBtnRect, 480);
        }
        drawFullScreenOrExitPill(canvas, page3FullScreenBtnRect, isFullScreen, activeMapHudBtn == P3_HUD_FULLSCREEN);

        // 3. Bottom-Right Architectural Traffic Report Tile (matches Home square-rounded Phone button!)
        float trSz = Math.max(46f, Math.min(cardH * (isFullScreen ? 0.090f : 0.104f), 58f * sc));
        page3TrafficBtnRect.set(
                bounds.right - mapPad - trSz,
                bounds.bottom - mapPad - trSz,
                bounds.right - mapPad,
                bounds.bottom - mapPad);
        drawTrafficReportTile(canvas, page3TrafficBtnRect, activeIncCount, activeMapHudBtn == P3_HUD_TRAFFIC_REPORT);

        // 4. Right-Edge Unified Kenwood + Pioneer Vertical Glass Instrument Rail (Compass | 3D | + | - | Layers)
        float cY0 = page3FullScreenBtnRect.bottom + mapPad * 0.65f;
        float stackMaxBot = page3TrafficBtnRect.top - mapPad * 0.65f;
        float availStackH = Math.max(140f, stackMaxBot - cY0);
        float railW = isFullScreen
                ? Math.max(42f, Math.min(cardH * 0.076f, 52f * sc))
                : Math.max(38f, Math.min(rects[486], 48f * sc));
        float cellH = Math.max(32f, Math.min(railW * 1.04f, availStackH / 5f));
        float totalRailH = cellH * 5f;
        float railTop = cY0 + Math.max(0f, (availStackH - totalRailH) * 0.35f);
        float cX = bounds.right - mapPad - railW;

        page3CompassBtnRect.set(cX, railTop, cX + railW, railTop + cellH);
        page3Toggle3dBtnRect.set(cX, railTop + cellH, cX + railW, railTop + cellH * 2f);
        page3ZoomInBtnRect.set(cX, railTop + cellH * 2f, cX + railW, railTop + cellH * 3f);
        page3ZoomOutBtnRect.set(cX, railTop + cellH * 3f, cX + railW, railTop + cellH * 4f);
        if (railTop + totalRailH <= stackMaxBot + 2f) {
            page3LayersBtnRect.set(cX, railTop + cellH * 4f, cX + railW, railTop + cellH * 5f);
        } else {
            page3LayersBtnRect.setEmpty();
        }
        drawKpInstrumentRail(canvas, wsCam);

        // 5. Top-Left HUD: Architectural Smoked-Emerald Turn Banner OR Architectural Smoked-Glass Search Card
        float topRightLimit = page3FullScreenBtnRect.left - mapPad;
        float bannerMaxW = Math.max(150f, topRightLimit - (bounds.left + mapPad));
        page3SearchBtnRect.setEmpty();
        page3CancelRouteRect.setEmpty();
        page3StartNavBtnRect.setEmpty();
        page3VoiceBtnRect.setEmpty();
        page3HazardAlertRect.setEmpty();
        page3AlertCardRect.setEmpty();
        page3AlertYesRect.setEmpty();
        page3AlertNoRect.setEmpty();
        page3AlertCloseRect.setEmpty();
        page3RecenterPillRect.setEmpty();
        page3ClosedExitRect.setEmpty();
        page3ClosedContRect.setEmpty();
        for (int ci = 0; ci < 4; ci++) page3QuickChipRects[ci].setEmpty();

        float topHudBottomY = bounds.top + mapPad;

        if (activeNav) {
            float bh = Math.max(54f, Math.min(cardH * 0.140f, 84f * sc));
            float actBtnSz = Math.max(42f, Math.min(bh * 0.82f, 52f * sc));
            float actGap = Math.max(8f, mapPad * 0.55f);
            float bw = Math.min(Math.max(170f, bannerMaxW - actBtnSz - actGap), cardW * 0.48f);
            rTmp3.set(bounds.left + mapPad, bounds.top + mapPad, bounds.left + mapPad + bw, bounds.top + mapPad + bh);
            topHudBottomY = rTmp3.bottom;
            drawKpMistCard(canvas, rTmp3, cardUiRad, mapMistGreenGrad, mapMistVeilGrad,
                    0x7886EFAC, Math.max(1.1f, 1.25f * sc), 0x9034D399);

            drawTurnManeuverGlyph(canvas, rTmp3.left + bh * 0.45f, rTmp3.centerY(), bh * 0.28f, builtInRt.getDisplayArrowKind());

            strokePaint.setShader(null);
            strokePaint.setColor(0x3CFFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.0f, 1.05f * sc));
            float divX = rTmp3.left + bh * 0.86f;
            canvas.drawLine(divX, rTmp3.top + bh * 0.18f, divX, rTmp3.bottom - bh * 0.18f, strokePaint);

            float tx = divX + Math.max(11f, bh * 0.16f);
            float tAvail = Math.max(50f, rTmp3.right - tx - mapPad * 0.7f);

            // Optional Thai Highway Route Shield Badge (e.g. [1017] / [1013]) inline on Row 1
            String hwRef = builtInRt.getDisplayHighwayRef();
            float shieldAdv = 0f;
            if (hwRef != null && !hwRef.isEmpty() && hwRef.length() <= 8) {
                textPaint.setTypeface(tfBold);
                textPaint.setTextSize(Math.max(10.5f, bh * 0.21f));
                float sw = textPaint.measureText(hwRef) + 12f * sc;
                float sh = Math.max(18f, bh * 0.30f);
                if (sw < tAvail * 0.42f) {
                    rTmp4.set(tx, rTmp3.top + bh * 0.36f - sh * 0.5f, tx + sw, rTmp3.top + bh * 0.36f + sh * 0.5f);
                    fillPaint.setShader(null);
                    fillPaint.setAlpha(255);
                    fillPaint.setColor(0xEB2277E8);
                    canvas.drawRoundRect(rTmp4, 4.5f * sc, 4.5f * sc, fillPaint);
                    strokePaint.setShader(null);
                    strokePaint.setColor(0xEEFFFFFF);
                    strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
                    canvas.drawRoundRect(rTmp4, 4.5f * sc, 4.5f * sc, strokePaint);
                    textPaint.setTextAlign(Paint.Align.CENTER);
                    textPaint.setColor(0xFFFFFFFF);
                    canvasDrawCenteredText(canvas, hwRef, rTmp4.centerX(), rTmp4.centerY());
                    shieldAdv = sw + 7f * sc;
                }
            }

            applyMistTextShadow();
            textPaint.setTypeface(tfBold);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFFFFFFF);
            textPaint.setTextSize(Math.max(14f, bh * 0.30f));
            CharSequence ellIns = TextUtils.ellipsize(builtInRt.getDisplayInstruction(), textPaint,
                    Math.max(36f, tAvail - shieldAdv), TextUtils.TruncateAt.END);
            canvasDrawCenteredText(canvas, ellIns.toString(), tx + shieldAdv, rTmp3.top + bh * 0.36f);

            textPaint.setTypeface(tfRegular);
            textPaint.setColor(0xF6ECFDF5);
            textPaint.setTextSize(Math.max(12.5f, bh * 0.23f));
            String subLine = builtInRt.getDisplayTurnDistance() + "  |  " + builtInRt.destName;
            CharSequence ellSub = TextUtils.ellipsize(subLine, textPaint, tAvail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(canvas, ellSub.toString(), tx, rTmp3.top + bh * 0.72f);
            clearMistTextShadow();

            float btnTop = rTmp3.centerY() - actBtnSz * 0.5f;
            page3SearchBtnRect.set(rTmp3.right + actGap, btnTop, rTmp3.right + actGap + actBtnSz, btnTop + actBtnSz);
            boolean sPr = (activeMapHudBtn == P3_HUD_SEARCH);
            drawKpMistCard(canvas, page3SearchBtnRect, tileUiRad,
                    sPr ? mapMistActiveGrad : mapMistSheerGrad, mapMistSheerVeilGrad,
                    sPr ? 0xCC58C4FF : 0x60FFFFFF, Math.max(1.1f, 1.2f * sc), 0);
            drawSearchMagnifierGlyph(canvas, page3SearchBtnRect.centerX(), page3SearchBtnRect.centerY(), actBtnSz * 0.24f, 0xFFFFFFFF);

            // Google-Maps-Style Stacked "ถัดไป" (Then Turn) Sub-Strip right below the Green Turn Banner
            NativeRouteManager.RouteStep nextStep = builtInRt.getNextAfterDisplayStep();
            if (nextStep != null && !builtInRt.arrived) {
                float ntH = Math.max(28f, Math.min(bh * 0.44f, 35f * sc));
                float ntTop = rTmp3.bottom + Math.max(4f, 4.5f * sc);
                String ntPrefix = "ถัดไป";
                String ntRoad = nextStep.getShortActionLabel();
                textPaint.setTypeface(tfBold);
                textPaint.setTextSize(Math.max(10.5f, ntH * 0.39f));
                float preW = textPaint.measureText(ntPrefix);
                textPaint.setTypeface(tfRegular);
                float roadW = textPaint.measureText(ntRoad);
                float iconBox = ntH * 0.85f;
                float ntW = Math.min(bw * 0.82f, preW + iconBox + roadW + ntH * 0.95f);
                rTmp4.set(rTmp3.left, ntTop, rTmp3.left + ntW, ntTop + ntH);
                topHudBottomY = rTmp4.bottom;
                drawKpMistCard(canvas, rTmp4, Math.max(7f, cardUiRad * 0.78f),
                        mapMistGreenGrad, mapMistVeilGrad, 0x5C86EFAC, Math.max(1.0f, 1.1f * sc), 0);
                applyMistTextShadow();
                textPaint.setTypeface(tfBold);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xD8D1FAE5);
                textPaint.setTextSize(Math.max(10.5f, ntH * 0.39f));
                float ntX = rTmp4.left + ntH * 0.36f;
                canvasDrawCenteredText(canvas, ntPrefix, ntX, rTmp4.centerY());
                float ntIcX = ntX + preW + iconBox * 0.56f;
                drawTurnManeuverGlyph(canvas, ntIcX, rTmp4.centerY(), ntH * 0.27f, nextStep.arrowKind);
                textPaint.setTypeface(tfRegular);
                textPaint.setColor(0xFFF4FFF8);
                float ntTxtX = ntIcX + iconBox * 0.50f;
                float ntAvail = Math.max(30f, rTmp4.right - ntTxtX - ntH * 0.30f);
                CharSequence ellNt = TextUtils.ellipsize(ntRoad, textPaint, ntAvail, TextUtils.TruncateAt.END);
                canvasDrawCenteredText(canvas, ellNt.toString(), ntTxtX, rTmp4.centerY());
                clearMistTextShadow();
            }
        } else if (routingBusy) {
            float bh = Math.max(40f, Math.min(cardH * 0.088f, 50f * sc));
            String busyTxt = (nativeRouteManager != null && !nativeRouteManager.getRoutingStatusLabel().isEmpty())
                    ? nativeRouteManager.getRoutingStatusLabel() : "กำลังคำนวณเส้นทาง...";
            float cancelSz = bh;
            float gap = Math.max(7f, mapPad * 0.5f);
            textPaint.setTypeface(tfRegular);
            textPaint.setTextSize(Math.max(12.5f, bh * 0.36f));
            float bw = Math.min(bannerMaxW - cancelSz - gap, textPaint.measureText(busyTxt) + bh * 1.10f);
            rTmp3.set(bounds.left + mapPad, bounds.top + mapPad, bounds.left + mapPad + bw, bounds.top + mapPad + bh);
            topHudBottomY = rTmp3.bottom;
            drawKpMistCard(canvas, rTmp3, cardUiRad, mapMistActiveGrad, mapMistVeilGrad,
                    0x9458C4FF, Math.max(1.1f, 1.25f * sc), 0x8038B6FF);
            applyMistTextShadow();
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFF6FBFF);
            CharSequence ellB = TextUtils.ellipsize(busyTxt, textPaint, Math.max(40f, bw - bh * 0.85f), TextUtils.TruncateAt.END);
            canvasDrawCenteredText(canvas, ellB.toString(), rTmp3.left + bh * 0.42f, rTmp3.centerY());
            clearMistTextShadow();

            page3CancelRouteRect.set(rTmp3.right + gap, rTmp3.top, rTmp3.right + gap + cancelSz, rTmp3.bottom);
            drawCancelCrossTile(canvas, page3CancelRouteRect, activeMapHudBtn == P3_HUD_CANCEL_ROUTE, false);
        } else if (extNavActive && builtInRt == null && strSnap[38] != null && !strSnap[38].isEmpty()) {
            float bh = Math.max(52f, Math.min(cardH * 0.135f, 82f * sc));
            float actBtnSz = Math.max(40f, Math.min(bh * 0.82f, 50f * sc));
            float actGap = Math.max(7f, mapPad * 0.55f);
            float bw = Math.min(Math.max(150f, bannerMaxW - actBtnSz - actGap), cardW * 0.44f);
            rTmp3.set(bounds.left + mapPad, bounds.top + mapPad, bounds.left + mapPad + bw, bounds.top + mapPad + bh);
            topHudBottomY = rTmp3.bottom;
            drawKpMistCard(canvas, rTmp3, cardUiRad, mapMistGreenGrad, mapMistVeilGrad,
                    0x7886EFAC, Math.max(1.1f, 1.25f * sc), 0x9034D399);
            drawTurnManeuverGlyph(canvas, rTmp3.left + bh * 0.44f, rTmp3.centerY(), bh * 0.24f, NativeRouteManager.ARROW_STRAIGHT);

            strokePaint.setShader(null);
            strokePaint.setColor(0x3CFFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.0f, 1.05f * sc));
            float divX = rTmp3.left + bh * 0.84f;
            canvas.drawLine(divX, rTmp3.top + bh * 0.18f, divX, rTmp3.bottom - bh * 0.18f, strokePaint);

            float tx = divX + Math.max(10f, bh * 0.16f);
            float tAvail = Math.max(40f, rTmp3.right - tx - mapPad * 0.7f);
            applyMistTextShadow();
            textPaint.setTypeface(tfBold);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFFFFFFF);
            textPaint.setTextSize(Math.max(14f, bh * 0.30f));
            CharSequence ellIns = TextUtils.ellipsize(strSnap[38], textPaint, tAvail, TextUtils.TruncateAt.END);
            boolean hasDist = strSnap[39] != null && !strSnap[39].isEmpty();
            canvasDrawCenteredText(canvas, ellIns.toString(), tx, hasDist ? (rTmp3.top + bh * 0.36f) : rTmp3.centerY());
            if (hasDist) {
                textPaint.setTypeface(tfRegular);
                textPaint.setColor(0xF6ECFDF5);
                textPaint.setTextSize(Math.max(12f, bh * 0.23f));
                CharSequence ellDist = TextUtils.ellipsize(strSnap[39], textPaint, tAvail, TextUtils.TruncateAt.END);
                canvasDrawCenteredText(canvas, ellDist.toString(), tx, rTmp3.top + bh * 0.71f);
            }
            clearMistTextShadow();
            textPaint.setTypeface(tfRegular);

            float btnTop = rTmp3.centerY() - actBtnSz * 0.5f;
            page3SearchBtnRect.set(rTmp3.right + actGap, btnTop, rTmp3.right + actGap + actBtnSz, btnTop + actBtnSz);
            drawKpMistCard(canvas, page3SearchBtnRect, tileUiRad, mapMistSheerGrad, mapMistSheerVeilGrad,
                    0x60FFFFFF, Math.max(1.1f, 1.2f * sc), 0);
            drawSearchMagnifierGlyph(canvas, page3SearchBtnRect.centerX(), page3SearchBtnRect.centerY(), actBtnSz * 0.24f, 0xFFFFFFFF);
        } else {
            // Sheer Frosted-Mist Search Bar (airy translucent frosted glass, high contrast over bright & dark maps)
            float bh = Math.max(40f, Math.min(cardH * 0.084f, 48f * sc));
            float searchW = Math.min(bannerMaxW, Math.max(bh * 5.2f, cardW * 0.33f));
            page3SearchBtnRect.set(bounds.left + mapPad, bounds.top + mapPad,
                    bounds.left + mapPad + searchW, bounds.top + mapPad + bh);
            topHudBottomY = page3SearchBtnRect.bottom;
            boolean sPr = (activeMapHudBtn == P3_HUD_SEARCH);
            drawKpMistCard(canvas, page3SearchBtnRect, cardUiRad,
                    sPr ? mapMistActiveGrad : mapMistSheerGrad, mapMistSheerVeilGrad,
                    sPr ? 0xCC58C4FF : 0x62FFFFFF, Math.max(1.1f, 1.2f * sc), 0x6838B6FF);

            drawSearchMagnifierGlyph(canvas, page3SearchBtnRect.left + bh * 0.48f, page3SearchBtnRect.centerY(), bh * 0.21f, 0xFFFFFFFF);

            // Subtle etched vertical hairline separating Search Icon cell from query field
            float sDivX = page3SearchBtnRect.left + bh * 0.92f;
            strokePaint.setShader(null);
            strokePaint.setColor(0x38FFFFFF);
            strokePaint.setStrokeWidth(Math.max(0.95f, 1.0f * sc));
            canvas.drawLine(sDivX, page3SearchBtnRect.top + bh * 0.22f, sDivX, page3SearchBtnRect.bottom - bh * 0.22f, strokePaint);

            boolean hasDest = (builtInRt != null && builtInRt.destName != null && !builtInRt.destName.isEmpty());
            applyMistTextShadow();
            textPaint.setTypeface(hasDest ? tfBold : tfRegular);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(hasDest ? 0xFFFFFFFF : 0xF5F2F7FF);
            textPaint.setTextSize(Math.max(12.5f, bh * 0.35f));
            String sHint = hasDest ? builtInRt.destName : "ค้นหาสถานที่ / ปลายทาง...";
            float tx = sDivX + Math.max(10f, bh * 0.24f);
            CharSequence ellS = TextUtils.ellipsize(sHint, textPaint,
                    Math.max(40f, page3SearchBtnRect.right - tx - bh * 0.30f), TextUtils.TruncateAt.END);
            canvasDrawCenteredText(canvas, ellS.toString(), tx, page3SearchBtnRect.centerY());
            clearMistTextShadow();
            textPaint.setTypeface(tfRegular);

            // Google-Maps-Style Quick-Category Filter Chips beside Search Bar (ปั๊มน้ำมัน | ร้านอาหาร | คาเฟ่ | โรงแรม)
            if (builtInRt == null) {
                float chipCursorX = page3SearchBtnRect.right + Math.max(8f, mapPad * 0.55f);
                float chipH = Math.max(32f, bh * 0.80f);
                float chipTop = page3SearchBtnRect.centerY() - chipH * 0.5f;
                float chipGap = Math.max(6f, 7f * sc);
                float chipRad = Math.min(chipH * 0.32f, 10f * sc);
                textPaint.setTypeface(tfBold);
                textPaint.setTextSize(Math.max(11f, chipH * 0.36f));
                for (int ci = 0; ci < MAP_QUICK_CHIPS.length; ci++) {
                    String cLbl = MAP_QUICK_CHIPS[ci][0];
                    float cw = textPaint.measureText(cLbl) + 22f * sc;
                    if (chipCursorX + cw > topRightLimit) break;
                    page3QuickChipRects[ci].set(chipCursorX, chipTop, chipCursorX + cw, chipTop + chipH);
                    boolean cPr = (activeMapHudBtn == (P3_HUD_CHIP_0 + ci));
                    drawKpMistCard(canvas, page3QuickChipRects[ci], chipRad,
                            cPr ? mapMistActiveGrad : mapMistSheerGrad, mapMistSheerVeilGrad,
                            cPr ? 0xCC58C4FF : 0x54FFFFFF, Math.max(1.0f, 1.1f * sc), 0);
                    applyMistTextShadow();
                    textPaint.setTextAlign(Paint.Align.CENTER);
                    textPaint.setColor(0xFFF6FAFF);
                    canvasDrawCenteredText(canvas, cLbl, page3QuickChipRects[ci].centerX(), page3QuickChipRects[ci].centerY());
                    clearMistTextShadow();
                    chipCursorX += cw + chipGap;
                }
                textPaint.setTypeface(tfRegular);
            }
        }

        // 6. Compact Top Hazard Pill (shown when an incident is nearby & full Yes/No verification card is closed)
        TrafficIncidentManager.AheadPrompt activePrompt =
                (navTrafficAlertsEnabled && trafficIncidentManager != null)
                        ? trafficIncidentManager.getActiveAheadPrompt() : null;
        if (activePrompt == null && navTrafficAlertsEnabled && nearbyAlert != null && nearbyAlert.incident != null) {
            float alH = Math.max(36f, Math.min(cardH * 0.078f, 44f * sc));
            float alTop = topHudBottomY + Math.max(7f, mapPad * 0.5f);
            String alertTxt = nearbyAlert.incident.getAlertHeadlineTh() + "  |  อีก "
                    + NativeRouteManager.formatDistanceTh(nearbyAlert.distanceMeters);
            textPaint.setTypeface(tfBold);
            textPaint.setTextSize(Math.max(11.5f, alH * 0.35f));
            float maxAlW = Math.min(bannerMaxW, cardW * 0.50f);
            float alW = Math.min(maxAlW, textPaint.measureText(alertTxt) + alH * 1.55f);
            if (alTop + alH < bounds.bottom - mapPad * 5f && alW > 90f) {
                page3HazardAlertRect.set(bounds.left + mapPad, alTop, bounds.left + mapPad + alW, alTop + alH);
                int accent = nearbyAlert.incident.getAccentColor();
                drawKpMistCard(canvas, page3HazardAlertRect, tileUiRad, mapMistEtaGrad, mapMistVeilGrad,
                        (accent & 0x00FFFFFF) | 0x9C000000, Math.max(1.1f, 1.25f * sc), accent);
                drawKpIncidentSignGlyph(canvas, page3HazardAlertRect.left + alH * 0.50f, page3HazardAlertRect.centerY(),
                        alH * 0.27f, nearbyAlert.incident.type, accent);
                applyMistTextShadow();
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xFFFFF8F0);
                CharSequence ellAl = TextUtils.ellipsize(alertTxt, textPaint,
                        Math.max(50f, alW - alH * 1.15f), TextUtils.TruncateAt.END);
                canvasDrawCenteredText(canvas, ellAl.toString(), page3HazardAlertRect.left + alH * 0.94f, page3HazardAlertRect.centerY());
                clearMistTextShadow();
            }
            textPaint.setTypeface(tfRegular);
        }

        // 7 & 8. Bottom Kenwood + Pioneer Instrument Console (matches Home GPS/Trip Widget 1:1!)
        float botRightBeforeTraffic = page3TrafficBtnRect.left - Math.max(10f, mapPad * 0.70f);
        int dispSpeed = navUseMiles ? Math.max(0, Math.round(fState[3] * 0.621371f)) : speed;
        float maxDial = navUseMiles ? 90f : 140f;
        float spdFrac = hasFix ? Math.max(0.03f, Math.min(1f, dispSpeed / maxDial)) : 0f;
        int spdBarColor = dispSpeed > (navUseMiles ? 75 : 120) ? 0xFFF59E0B : 0xFF2EB5FF;

        boolean routeBarActive = (builtInRt != null);
        if (!routeBarActive) {
            // IDLE: ONE Unified Kenwood + Pioneer Architectural Instrument Pod (Speedometer | Map Layer & 3D/Zoom)
            float podH = Math.max(50f, Math.min(cardH * 0.118f, 64f * sc));
            boolean is3d = (wsCam != null && wsCam.is3dEnabled());
            int zDisp = (wsCam != null) ? wsCam.getZoomInt() : 16;
            String layerTitle = (liveMapTileRenderer != null ? liveMapTileRenderer.getMapLayerShortLabel() : "Google Maps");
            String metaSub = (is3d ? "3D View" : "2D View") + "  |  Z" + zDisp;
            boolean trafficOn = (liveMapTileRenderer != null && liveMapTileRenderer.isTrafficLayerActive());

            float spdColW = navShowSpeedometer ? Math.max(66f, podH * 1.24f) : 0f;
            textPaint.setTypeface(tfBold);
            textPaint.setTextSize(Math.max(11.5f, podH * 0.245f));
            float titleW = textPaint.measureText(layerTitle);
            textPaint.setTypeface(tfRegular);
            textPaint.setTextSize(Math.max(10f, podH * 0.195f));
            float subW = textPaint.measureText(metaSub);
            float dotLead = trafficOn ? (12f * sc) : 0f;
            float rightPadX = Math.max(14f, podH * 0.26f);
            float infoColW = Math.max(titleW + dotLead, subW) + rightPadX * 1.85f;
            float maxPodW = Math.max(120f, botRightBeforeTraffic - (bounds.left + mapPad));
            float podW = Math.min(maxPodW, spdColW + infoColW);

            rTmp3.set(bounds.left + mapPad, bounds.bottom - mapPad - podH,
                    bounds.left + mapPad + podW, bounds.bottom - mapPad);
            drawKpMistCard(canvas, rTmp3, cardUiRad, mapMistSheerGrad, mapMistSheerVeilGrad,
                    0x62FFFFFF, Math.max(1.1f, 1.25f * sc), 0x6638B6FF);

            applyMistTextShadow();
            float infoStartX = rTmp3.left + rightPadX * 0.85f;
            if (navShowSpeedometer) {
                float divX = rTmp3.left + spdColW;
                float spdCx = rTmp3.left + spdColW * 0.50f;
                textPaint.setTypeface(tfBold);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xFFFFFFFF);
                textPaint.setTextSize(Math.max(18f, podH * 0.42f));
                canvasDrawCenteredText(canvas, String.valueOf(dispSpeed), spdCx, rTmp3.top + podH * 0.40f);

                textPaint.setTypeface(tfRegular);
                textPaint.setColor(0xE8E2EEFA);
                textPaint.setTextSize(Math.max(9.5f, podH * 0.18f));
                canvasDrawCenteredText(canvas, navUseMiles ? "mph" : "km/h", spdCx, rTmp3.top + podH * 0.74f);

                float barPad = spdColW * 0.16f;
                float barY = rTmp3.bottom - Math.max(4.5f, podH * 0.085f);
                float barW = spdColW - barPad * 2f;
                strokePaint.setShader(null);
                strokePaint.setStrokeCap(Paint.Cap.ROUND);
                strokePaint.setStrokeWidth(Math.max(2.0f, 2.2f * sc));
                strokePaint.setColor(0x36FFFFFF);
                canvas.drawLine(rTmp3.left + barPad, barY, rTmp3.left + barPad + barW, barY, strokePaint);
                if (hasFix && spdFrac > 0.01f) {
                    strokePaint.setColor(spdBarColor);
                    canvas.drawLine(rTmp3.left + barPad, barY, rTmp3.left + barPad + barW * spdFrac, barY, strokePaint);
                }

                strokePaint.setColor(0x3CFFFFFF);
                strokePaint.setStrokeWidth(Math.max(1.0f, 1.05f * sc));
                canvas.drawLine(divX, rTmp3.top + podH * 0.18f, divX, rTmp3.bottom - podH * 0.18f, strokePaint);
                infoStartX = divX + rightPadX * 0.85f;
            }

            float availInfoW = Math.max(40f, rTmp3.right - infoStartX - rightPadX * 0.75f);
            float row1Y = rTmp3.top + podH * 0.36f;
            float row2Y = rTmp3.top + podH * 0.69f;
            if (trafficOn) {
                fillPaint.setShader(null);
                fillPaint.setColor(0xFF22C55E);
                canvas.drawCircle(infoStartX + 3.2f * sc, row1Y, 3.0f * sc, fillPaint);
            }
            textPaint.setTypeface(tfBold);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFFFFFFF);
            textPaint.setTextSize(Math.max(11.5f, podH * 0.245f));
            CharSequence ellTitle = TextUtils.ellipsize(layerTitle, textPaint,
                    Math.max(30f, availInfoW - dotLead), TextUtils.TruncateAt.END);
            canvasDrawCenteredText(canvas, ellTitle.toString(), infoStartX + dotLead, row1Y);

            textPaint.setTypeface(tfRegular);
            textPaint.setColor(0xE8D8E8F8);
            textPaint.setTextSize(Math.max(10f, podH * 0.195f));
            CharSequence ellMeta = TextUtils.ellipsize(metaSub, textPaint, availInfoW, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(canvas, ellMeta.toString(), infoStartX, row2Y);
            clearMistTextShadow();

            // Subtle Frosted-Matte Live Weather Readout beside idle pod (matches Google Maps "Local vibe" in video!)
            if (iState[57] == 1) {
                String unitStr = (iState[18] == 1) ? "°C" : "°F";
                String wxLine1 = iState[8] + unitStr;
                int hum = iState[54];
                String wxLine2 = (hum >= 0) ? ("RH " + hum + "%") : ((iState[52] == 1) ? "กลางวัน" : "กลางคืน");
                textPaint.setTypeface(tfBold);
                textPaint.setTextSize(Math.max(12f, podH * 0.255f));
                float w1 = textPaint.measureText(wxLine1);
                textPaint.setTypeface(tfRegular);
                textPaint.setTextSize(Math.max(9.5f, podH * 0.185f));
                float w2 = textPaint.measureText(wxLine2);
                float wxW = Math.max(w1, w2) + Math.max(22f, podH * 0.44f);
                float wxL = rTmp3.right + Math.max(8f, mapPad * 0.55f);
                if (wxL + wxW <= botRightBeforeTraffic) {
                    rTmp2.set(wxL, rTmp3.top, wxL + wxW, rTmp3.bottom);
                    drawKpMistCard(canvas, rTmp2, cardUiRad, mapMistSheerGrad, mapMistSheerVeilGrad,
                            0x5CFFFFFF, Math.max(1.05f, 1.15f * sc), 0x5238B6FF);
                    applyMistTextShadow();
                    textPaint.setTextAlign(Paint.Align.CENTER);
                    textPaint.setTypeface(tfBold);
                    textPaint.setColor(0xFFFFFFFF);
                    textPaint.setTextSize(Math.max(12f, podH * 0.255f));
                    canvasDrawCenteredText(canvas, wxLine1, rTmp2.centerX(), row1Y);
                    textPaint.setTypeface(tfRegular);
                    textPaint.setColor(0xE8CFE0F2);
                    textPaint.setTextSize(Math.max(9.5f, podH * 0.185f));
                    canvasDrawCenteredText(canvas, wxLine2, rTmp2.centerX(), row2Y);
                    clearMistTextShadow();
                }
            }
        } else {
            // ROUTE PREVIEW / ACTIVE NAVIGATION: Sheer Frosted-Mist Speedometer (left) + Frosted-Mist ETA Console
            float barH = !builtInRt.navigatingStarted
                    ? Math.max(58f, Math.min(cardH * 0.140f, 74f * sc))
                    : Math.max(54f, Math.min(cardH * 0.130f, 68f * sc));
            float botLeftAfterSpd = bounds.left + mapPad;
            if (navShowSpeedometer) {
                float spdW = Math.max(56f, barH * 1.05f);
                rTmp2.set(bounds.left + mapPad, bounds.bottom - mapPad - barH,
                        bounds.left + mapPad + spdW, bounds.bottom - mapPad);
                drawKpMistCard(canvas, rTmp2, cardUiRad, mapMistSheerGrad, mapMistSheerVeilGrad,
                        0x62FFFFFF, Math.max(1.1f, 1.25f * sc), 0);

                applyMistTextShadow();
                textPaint.setTypeface(tfBold);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xFFFFFFFF);
                textPaint.setTextSize(Math.max(18f, barH * 0.38f));
                canvasDrawCenteredText(canvas, String.valueOf(dispSpeed), rTmp2.centerX(), rTmp2.top + barH * 0.40f);
                textPaint.setTypeface(tfRegular);
                textPaint.setColor(0xE8E2EEFA);
                textPaint.setTextSize(Math.max(9.5f, barH * 0.17f));
                canvasDrawCenteredText(canvas, navUseMiles ? "mph" : "km/h", rTmp2.centerX(), rTmp2.top + barH * 0.74f);
                clearMistTextShadow();

                float barPad = spdW * 0.16f;
                float barY = rTmp2.bottom - Math.max(4.5f, barH * 0.085f);
                float barW = spdW - barPad * 2f;
                strokePaint.setShader(null);
                strokePaint.setStrokeCap(Paint.Cap.ROUND);
                strokePaint.setStrokeWidth(Math.max(2.0f, 2.2f * sc));
                strokePaint.setColor(0x36FFFFFF);
                canvas.drawLine(rTmp2.left + barPad, barY, rTmp2.left + barPad + barW, barY, strokePaint);
                if (hasFix && spdFrac > 0.01f) {
                    strokePaint.setColor(spdBarColor);
                    canvas.drawLine(rTmp2.left + barPad, barY, rTmp2.left + barPad + barW * spdFrac, barY, strokePaint);
                }
                botLeftAfterSpd = rTmp2.right + Math.max(8f, mapPad * 0.58f);
            }

            if (!builtInRt.navigatingStarted) {
                float maxBarW = Math.max(210f, botRightBeforeTraffic - botLeftAfterSpd);
                float barW = Math.min(maxBarW, Math.max(cardW * 0.54f, 350f * sc));
                rTmp3.set(botLeftAfterSpd, bounds.bottom - mapPad - barH,
                        botLeftAfterSpd + barW, bounds.bottom - mapPad);
                drawKpMistCard(canvas, rTmp3, cardUiRad, mapMistEtaGrad, mapMistVeilGrad,
                        0x62FFFFFF, Math.max(1.1f, 1.25f * sc), 0x7838B6FF);

                float padIn = Math.max(9f, barH * 0.16f);
                float cancelSz = Math.max(36f, barH * 0.66f);
                page3CancelRouteRect.set(
                        rTmp3.right - padIn - cancelSz, rTmp3.centerY() - cancelSz * 0.5f,
                        rTmp3.right - padIn, rTmp3.centerY() + cancelSz * 0.5f);
                drawCancelCrossTile(canvas, page3CancelRouteRect, activeMapHudBtn == P3_HUD_CANCEL_ROUTE, true);

                float startH = Math.max(38f, barH * 0.66f);
                float startW = Math.max(startH * 2.45f, Math.min(barW * 0.34f, 150f * sc));
                page3StartNavBtnRect.set(
                        page3CancelRouteRect.left - padIn * 0.72f - startW, rTmp3.centerY() - startH * 0.5f,
                        page3CancelRouteRect.left - padIn * 0.72f, rTmp3.centerY() + startH * 0.5f);
                boolean stPr = (activeMapHudBtn == P3_HUD_START_NAV);
                drawKpGlassCard(canvas, page3StartNavBtnRect, tileUiRad,
                        stPr ? settingsBlueBadgeGrad : settingsCheckBtnGrad,
                        0xB094DEFF, Math.max(1.1f, 1.2f * sc), 0);

                float navIcR = startH * 0.21f;
                float navIcX = page3StartNavBtnRect.left + startH * 0.45f;
                float navIcY = page3StartNavBtnRect.centerY();
                pathTmp.reset();
                pathTmp.moveTo(navIcX + navIcR, navIcY);
                pathTmp.lineTo(navIcX - navIcR * 0.85f, navIcY - navIcR * 0.76f);
                pathTmp.lineTo(navIcX - navIcR * 0.34f, navIcY);
                pathTmp.lineTo(navIcX - navIcR * 0.85f, navIcY + navIcR * 0.76f);
                pathTmp.close();
                fillPaint.setColor(0xFFFFFFFF);
                canvas.drawPath(pathTmp, fillPaint);

                textPaint.setTypeface(tfBold);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xFFFFFFFF);
                textPaint.setTextSize(Math.max(12.5f, startH * 0.38f));
                float stTxtL = navIcX + navIcR + Math.max(5f, startH * 0.14f);
                CharSequence ellStart = TextUtils.ellipsize("เริ่มนำทาง", textPaint,
                        Math.max(40f, page3StartNavBtnRect.right - stTxtL - padIn * 0.45f), TextUtils.TruncateAt.END);
                canvasDrawCenteredText(canvas, ellStart.toString(), stTxtL, navIcY);

                float sepX = page3StartNavBtnRect.left - padIn * 0.70f;
                strokePaint.setShader(null);
                strokePaint.setColor(0x3CFFFFFF);
                strokePaint.setStrokeWidth(Math.max(1.0f, 1.05f * sc));
                canvas.drawLine(sepX, rTmp3.top + barH * 0.18f, sepX, rTmp3.bottom - barH * 0.18f, strokePaint);

                float infoL = rTmp3.left + padIn * 1.15f;
                float infoAvail = Math.max(60f, sepX - infoL - padIn * 0.6f);
                applyMistTextShadow();
                textPaint.setTypeface(tfBold);
                textPaint.setColor(0xFF5EEAA0);
                textPaint.setTextSize(Math.max(15f, barH * 0.32f));
                String durStr = builtInRt.getEtaDurationLabel();
                float durW = textPaint.measureText(durStr);
                canvasDrawCenteredText(canvas, durStr, infoL, rTmp3.top + barH * 0.35f);

                textPaint.setTypeface(tfRegular);
                textPaint.setColor(0xFFF6FAFF);
                textPaint.setTextSize(Math.max(11.5f, barH * 0.22f));
                float detailL = infoL + durW + Math.max(8f, barH * 0.14f);
                if (sepX - detailL > 56f) {
                    CharSequence ellDet = TextUtils.ellipsize(builtInRt.getEtaDistanceAndClockLabel(), textPaint,
                            sepX - detailL - padIn * 0.6f, TextUtils.TruncateAt.END);
                    canvasDrawCenteredText(canvas, ellDet.toString(), detailL, rTmp3.top + barH * 0.36f);
                }
                textPaint.setColor(0xE8DCEAF8);
                textPaint.setTextSize(Math.max(11.5f, barH * 0.22f));
                CharSequence ellDest = TextUtils.ellipsize(builtInRt.destName, textPaint, infoAvail, TextUtils.TruncateAt.END);
                canvasDrawCenteredText(canvas, ellDest.toString(), infoL, rTmp3.top + barH * 0.72f);
                clearMistTextShadow();
            } else {
                float maxBarW = Math.max(200f, botRightBeforeTraffic - botLeftAfterSpd);
                float barW = Math.min(maxBarW, Math.max(cardW * 0.38f, 286f * sc));
                rTmp3.set(botLeftAfterSpd, bounds.bottom - mapPad - barH,
                        botLeftAfterSpd + barW, bounds.bottom - mapPad);
                drawKpMistCard(canvas, rTmp3, cardUiRad, mapMistEtaGrad, mapMistVeilGrad,
                        0x745EEAD4, Math.max(1.1f, 1.25f * sc), 0x8C34D399);

                float btnSz = Math.max(36f, barH * 0.68f);
                float padIn = (barH - btnSz) * 0.5f;
                page3CancelRouteRect.set(
                        rTmp3.left + padIn, rTmp3.centerY() - btnSz * 0.5f,
                        rTmp3.left + padIn + btnSz, rTmp3.centerY() + btnSz * 0.5f);
                drawCancelCrossTile(canvas, page3CancelRouteRect, activeMapHudBtn == P3_HUD_CANCEL_ROUTE, true);

                page3VoiceBtnRect.set(
                        rTmp3.right - padIn - btnSz, rTmp3.centerY() - btnSz * 0.5f,
                        rTmp3.right - padIn, rTmp3.centerY() + btnSz * 0.5f);
                boolean voiceMuted = (nativeRouteManager != null && nativeRouteManager.isVoiceMuted());
                drawVoiceMuteTile(canvas, page3VoiceBtnRect, voiceMuted, activeMapHudBtn == P3_HUD_VOICE, true);

                strokePaint.setShader(null);
                strokePaint.setColor(0x3CFFFFFF);
                strokePaint.setStrokeWidth(Math.max(1.0f, 1.05f * sc));
                float ldX = page3CancelRouteRect.right + padIn * 0.55f;
                float rdX = page3VoiceBtnRect.left - padIn * 0.55f;
                canvas.drawLine(ldX, rTmp3.top + barH * 0.20f, ldX, rTmp3.bottom - barH * 0.20f, strokePaint);
                canvas.drawLine(rdX, rTmp3.top + barH * 0.20f, rdX, rTmp3.bottom - barH * 0.20f, strokePaint);

                float midCx = (ldX + rdX) * 0.5f;
                float midAvail = Math.max(60f, (rdX - ldX) - 10f * sc);
                applyMistTextShadow();
                textPaint.setTypeface(tfBold);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xFF5EEAA0);
                textPaint.setTextSize(Math.max(14.5f, barH * 0.34f));
                CharSequence ellDur = TextUtils.ellipsize(builtInRt.getEtaDurationLabel(), textPaint, midAvail, TextUtils.TruncateAt.END);
                canvasDrawCenteredText(canvas, ellDur.toString(), midCx, rTmp3.top + barH * 0.35f);

                textPaint.setTypeface(tfRegular);
                textPaint.setColor(0xFFF6FAFF);
                textPaint.setTextSize(Math.max(11.5f, barH * 0.22f));
                CharSequence ellDet = TextUtils.ellipsize(builtInRt.getEtaDistanceAndClockLabel(), textPaint, midAvail, TextUtils.TruncateAt.END);
                canvasDrawCenteredText(canvas, ellDet.toString(), midCx, rTmp3.top + barH * 0.72f);
                clearMistTextShadow();

                // Floating "จัดกึ่งกลาง (Re-center)" Frosted Pill when user pans/tilts away during active nav!
                if (wsCam != null && !wsCam.isFollowingGps()) {
                    float recH = Math.max(36f, barH * 0.66f);
                    String recTxt = "จัดกึ่งกลาง";
                    textPaint.setTypeface(tfBold);
                    textPaint.setTextSize(Math.max(11.5f, recH * 0.36f));
                    float recW = textPaint.measureText(recTxt) + recH * 1.15f;
                    float recL = rTmp3.right + Math.max(8f, mapPad * 0.55f);
                    if (recL + recW <= botRightBeforeTraffic) {
                        page3RecenterPillRect.set(recL, rTmp3.centerY() - recH * 0.5f,
                                recL + recW, rTmp3.centerY() + recH * 0.5f);
                        boolean rPr = (activeMapHudBtn == P3_HUD_RECENTER_PILL);
                        drawKpMistCard(canvas, page3RecenterPillRect, tileUiRad,
                                rPr ? mapMistActiveGrad : mapMistSheerGrad, mapMistSheerVeilGrad,
                                rPr ? 0xCC58C4FF : 0x66FFFFFF, Math.max(1.05f, 1.2f * sc), 0x7038B6FF);
                        drawGpsTargetGlyph(canvas, page3RecenterPillRect.left + recH * 0.48f,
                                page3RecenterPillRect.centerY(), recH * 0.25f, 0xFF66D4FF);
                        applyMistTextShadow();
                        textPaint.setTextAlign(Paint.Align.LEFT);
                        textPaint.setColor(0xFFFFFFFF);
                        canvasDrawCenteredText(canvas, recTxt,
                                page3RecenterPillRect.left + recH * 0.86f, page3RecenterPillRect.centerY());
                        clearMistTextShadow();
                    }
                    textPaint.setTypeface(tfRegular);
                }
            }
        }

        // 8.5 Dynamic Calibrated Distance Scale Bar (50 m / 100 m / 200 m / 500 m / 1 km) & Current Road Name Pill
        float botConsoleH = !routeBarActive
                ? Math.max(50f, Math.min(cardH * 0.118f, 64f * sc))
                : (!builtInRt.navigatingStarted
                        ? Math.max(58f, Math.min(cardH * 0.140f, 74f * sc))
                        : Math.max(54f, Math.min(cardH * 0.130f, 68f * sc)));
        float consoleTopY = bounds.bottom - mapPad - botConsoleH;

        if (liveMapTileRenderer != null && wsCam != null) {
            drawMapDistanceScaleBar(canvas, wsCam,
                    page3TrafficBtnRect.left - Math.max(12f, mapPad * 0.75f),
                    bounds.bottom - mapPad - 4f * sc);
        }

        // Current Road Name Callout Pill during active navigation (e.g. นม.1017 / Rural Rd นม.1013)
        if (activeNav && activePrompt == null && !builtInRt.shouldShowClosedArrivalWarning()) {
            String curRoad = builtInRt.getCurrentRoadName();
            if (curRoad != null && !curRoad.isEmpty()) {
                float rdH = Math.max(26f, 30f * sc);
                textPaint.setTypeface(tfBold);
                textPaint.setTextSize(Math.max(11f, rdH * 0.42f));
                float rdW = Math.min(cardW * 0.36f, textPaint.measureText(curRoad) + 24f * sc);
                float rdCx = bounds.centerX();
                float rdBot = consoleTopY - Math.max(8f, mapPad * 0.55f);
                if (rdBot - rdH > topHudBottomY + 12f) {
                    rTmp4.set(rdCx - rdW * 0.5f, rdBot - rdH, rdCx + rdW * 0.5f, rdBot);
                    drawKpMistCard(canvas, rTmp4, rdH * 0.34f, mapMistEtaGrad, mapMistVeilGrad,
                            0x62FFFFFF, Math.max(1.0f, 1.15f * sc), 0);
                    applyMistTextShadow();
                    textPaint.setTextAlign(Paint.Align.CENTER);
                    textPaint.setColor(0xFFFFFFFF);
                    CharSequence ellRd = TextUtils.ellipsize(curRoad, textPaint,
                            Math.max(40f, rdW - 18f * sc), TextUtils.TruncateAt.END);
                    canvasDrawCenteredText(canvas, ellRd.toString(), rTmp4.centerX(), rTmp4.centerY());
                    clearMistTextShadow();
                }
                textPaint.setTypeface(tfRegular);
            }
        }

        // 9. Google-Maps-Style Frosted-Matte Ahead Alert Verification Card OR Closed-on-Arrival Warning Card
        if (activePrompt != null) {
            drawMapAheadAlertCard(
                    canvas, bounds, activePrompt,
                    bounds.left + mapPad, botRightBeforeTraffic,
                    topHudBottomY + Math.max(6f, mapPad * 0.45f),
                    consoleTopY - Math.max(8f, mapPad * 0.58f),
                    cardUiRad, tileUiRad);
        } else if (activeNav && builtInRt.shouldShowClosedArrivalWarning()) {
            drawClosedArrivalWarningCard(
                    canvas, bounds, builtInRt,
                    bounds.left + mapPad, botRightBeforeTraffic,
                    topHudBottomY + Math.max(6f, mapPad * 0.45f),
                    consoleTopY - Math.max(8f, mapPad * 0.58f),
                    cardUiRad, tileUiRad);
        }

        activeMapFrostedBmp = null;
        canvas.restore();
    }

    /** Calibrated Google-Maps dynamic metric/imperial distance scale bar (bottom-right). */
    private void drawMapDistanceScaleBar(
            Canvas c, LiveMapTileRenderer.MapCamera cam, float rightX, float bottomY) {
        double mpp = liveMapTileRenderer.getMetersPerPixel(cam);
        if (mpp <= 0.001) return;
        float targetPx = Math.max(58f, Math.min(108f, 78f * sc));
        String label;
        float barPx;
        if (navUseMiles) {
            double ftPerPx = mpp * 3.28084;
            double rawFt = targetPx * ftPerPx;
            double[] stepsFt = {50, 100, 200, 500, 1000, 2640, 5280, 10560, 26400};
            double chosen = stepsFt[0];
            for (double s : stepsFt) {
                if (s <= rawFt * 1.35) chosen = s;
            }
            barPx = (float) Math.max(34.0, Math.min(120.0 * sc, chosen / ftPerPx));
            label = (chosen >= 5280) ? (Math.round(chosen / 5280.0) + " mi") : (Math.round(chosen) + " ft");
        } else {
            double rawM = targetPx * mpp;
            double[] stepsM = {20, 50, 100, 200, 500, 1000, 2000, 5000, 10000};
            double chosen = stepsM[0];
            for (double s : stepsM) {
                if (s <= rawM * 1.35) chosen = s;
            }
            barPx = (float) Math.max(34.0, Math.min(120.0 * sc, chosen / mpp));
            label = (chosen >= 1000) ? (Math.round(chosen / 1000.0) + " กม.") : (Math.round(chosen) + " ม.");
        }
        float leftX = rightX - barPx;
        float tickH = Math.max(4.5f, 5.5f * sc);

        // Subtle dark halo + crisp white scale bracket
        strokePaint.setShader(null);
        strokePaint.setStrokeCap(Paint.Cap.SQUARE);
        strokePaint.setColor(0xC003070E);
        strokePaint.setStrokeWidth(Math.max(3.2f, 3.5f * sc));
        c.drawLine(leftX, bottomY, rightX, bottomY, strokePaint);
        c.drawLine(leftX, bottomY - tickH, leftX, bottomY, strokePaint);
        c.drawLine(rightX, bottomY - tickH, rightX, bottomY, strokePaint);

        strokePaint.setColor(0xF2FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.5f, 1.65f * sc));
        c.drawLine(leftX, bottomY, rightX, bottomY, strokePaint);
        c.drawLine(leftX, bottomY - tickH, leftX, bottomY, strokePaint);
        c.drawLine(rightX, bottomY - tickH, rightX, bottomY, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);

        applyMistTextShadow();
        textPaint.setTypeface(tfBold);
        textPaint.setTextAlign(Paint.Align.RIGHT);
        textPaint.setColor(0xF5FFFFFF);
        textPaint.setTextSize(Math.max(9.5f, 10.5f * sc));
        canvasDrawCenteredText(c, label, rightX, bottomY - tickH - 6.5f * sc);
        clearMistTextShadow();
        textPaint.setTypeface(tfRegular);
    }

    /**
     * Google-Maps-Style Destination Closed-on-Arrival Warning Card (beta gmap 18):
     * "<ชื่อสถานที่> (ปิดอยู่) / คาดว่าจะถึงเวลา HH:mm น." with "ออก" & "เดินทางต่อ" buttons.
     */
    private void drawClosedArrivalWarningCard(
            Canvas c,
            RectF mapBounds,
            NativeRouteManager.ActiveRoute rt,
            float availLeft,
            float availRight,
            float minTopY,
            float maxBotY,
            float cardRad,
            float btnRad) {
        float availW = availRight - availLeft;
        float availH = maxBotY - minTopY;
        if (availW < 230f || availH < 86f) return;

        float cardW = Math.min(availW, Math.max(mapBounds.width() * 0.44f, 360f * sc));
        float cardH = Math.min(availH, Math.max(96f, Math.min(mapBounds.height() * 0.22f, 116f * sc)));
        page3AlertCardRect.set(availLeft, maxBotY - cardH, availLeft + cardW, maxBotY);

        drawKpMistCard(c, page3AlertCardRect, cardRad, mapMistEtaGrad, mapMistVeilGrad,
                0x88F87171, Math.max(1.15f, 1.3f * sc), 0x80F87171);

        float padX = Math.max(12f, cardH * 0.12f);
        float topH = cardH * 0.48f;
        float icR = Math.max(9f, topH * 0.24f);
        float icCx = page3AlertCardRect.left + padX + icR;
        float icCy = page3AlertCardRect.top + topH * 0.54f;

        // Crisp Clock Warning Vector
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFFCA5A5);
        strokePaint.setStrokeWidth(Math.max(1.7f, 1.85f * sc));
        c.drawCircle(icCx, icCy, icR, strokePaint);
        c.drawLine(icCx, icCy, icCx, icCy - icR * 0.52f, strokePaint);
        c.drawLine(icCx, icCy, icCx + icR * 0.42f, icCy + icR * 0.24f, strokePaint);

        float txtL = icCx + icR + 10f * sc;
        float txtAvail = Math.max(60f, page3AlertCardRect.right - padX - txtL);
        applyMistTextShadow();
        textPaint.setTypeface(tfBold);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(Math.max(12.5f, cardH * 0.135f));
        String line1 = rt.destName + "  (" + rt.destOpenStatus + ")";
        CharSequence ell1 = TextUtils.ellipsize(line1, textPaint, txtAvail, TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ell1.toString(), txtL, page3AlertCardRect.top + topH * 0.36f);

        textPaint.setTypeface(tfRegular);
        textPaint.setColor(0xE8D8E6F4);
        textPaint.setTextSize(Math.max(11f, cardH * 0.112f));
        String line2 = "คาดว่าจะถึงเวลา " + rt.getArrivalClockOnly();
        CharSequence ell2 = TextUtils.ellipsize(line2, textPaint, txtAvail, TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ell2.toString(), txtL, page3AlertCardRect.top + topH * 0.78f);
        clearMistTextShadow();

        float btnTop = page3AlertCardRect.top + topH + Math.max(8f, cardH * 0.08f);
        float btnBot = page3AlertCardRect.bottom - Math.max(9f, cardH * 0.09f);
        float btnGap = Math.max(9f, 10f * sc);
        float halfW = (cardW - padX * 2f - btnGap) * 0.5f;
        page3ClosedExitRect.set(page3AlertCardRect.left + padX, btnTop,
                page3AlertCardRect.left + padX + halfW, btnBot);
        page3ClosedContRect.set(page3ClosedExitRect.right + btnGap, btnTop,
                page3AlertCardRect.right - padX, btnBot);

        boolean exPr = (activeMapHudBtn == P3_HUD_CLOSED_EXIT);
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);
        fillPaint.setColor(exPr ? 0xE65C1C28 : 0xC426141A);
        c.drawRoundRect(page3ClosedExitRect, btnRad, btnRad, fillPaint);
        strokePaint.setColor(0x8CF87171);
        strokePaint.setStrokeWidth(Math.max(1.05f, 1.15f * sc));
        c.drawRoundRect(page3ClosedExitRect, btnRad, btnRad, strokePaint);
        applyMistTextShadow();
        textPaint.setTypeface(tfBold);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(0xFFFDE4E7);
        textPaint.setTextSize(Math.max(12f, (btnBot - btnTop) * 0.39f));
        canvasDrawCenteredText(c, "ออก", page3ClosedExitRect.centerX(), page3ClosedExitRect.centerY());
        clearMistTextShadow();

        boolean ctPr = (activeMapHudBtn == P3_HUD_CLOSED_CONT);
        fillPaint.setColor(ctPr ? 0xEE1884E8 : 0xDC1164B8);
        c.drawRoundRect(page3ClosedContRect, btnRad, btnRad, fillPaint);
        strokePaint.setColor(0xAA78DCFF);
        c.drawRoundRect(page3ClosedContRect, btnRad, btnRad, strokePaint);
        applyMistTextShadow();
        textPaint.setColor(0xFFFFFFFF);
        canvasDrawCenteredText(c, "เดินทางต่อ", page3ClosedContRect.centerX(), page3ClosedContRect.centerY());
        clearMistTextShadow();
        textPaint.setTypeface(tfRegular);
    }

    /**
     * Kenwood + Pioneer Frosted-Matte Google-Maps Ahead Alert Verification Card (beta gmap 18).
     * Shows exact traffic congestion reason / road hazard ahead, live distance, "ยังเกิดขึ้นอยู่หรือไม่?",
     * big automotive "ใช่" / "ไม่ใช่" buttons, and a calm 16s auto-dismiss countdown track.
     */
    private void drawMapAheadAlertCard(
            Canvas c,
            RectF mapBounds,
            TrafficIncidentManager.AheadPrompt prompt,
            float availLeft,
            float availRight,
            float minTopY,
            float maxBotY,
            float cardRad,
            float btnRad) {
        float availW = availRight - availLeft;
        float availH = maxBotY - minTopY;
        if (availW < 230f || availH < 88f) return;

        float cardW = Math.min(availW, Math.max(mapBounds.width() * 0.49f, 405f * sc));
        float cardH = Math.min(availH, Math.max(106f, Math.min(mapBounds.height() * 0.255f, 134f * sc)));
        page3AlertCardRect.set(availLeft, maxBotY - cardH, availLeft + cardW, maxBotY);

        int accent = prompt.accentColor;
        drawKpMistCard(c, page3AlertCardRect, cardRad, mapMistEtaGrad, mapMistVeilGrad,
                (accent & 0x00FFFFFF) | 0xA4000000, Math.max(1.2f, 1.35f * sc), accent);

        float padX = Math.max(12f, cardH * 0.115f);
        float padY = Math.max(9f, cardH * 0.095f);
        float topAreaH = cardH * 0.50f;

        // Top-Right Close X Button
        float closeSz = Math.max(26f, Math.min(34f * sc, topAreaH * 0.56f));
        page3AlertCloseRect.set(
                page3AlertCardRect.right - padX - closeSz,
                page3AlertCardRect.top + padY,
                page3AlertCardRect.right - padX,
                page3AlertCardRect.top + padY + closeSz);
        boolean clPr = (activeMapHudBtn == P3_HUD_ALERT_CLOSE);
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);
        fillPaint.setColor(clPr ? 0x90364254 : 0x52090D14);
        float clRad = Math.min(closeSz * 0.26f, 8f * sc);
        c.drawRoundRect(page3AlertCloseRect, clRad, clRad, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0x36FFFFFF);
        strokePaint.setStrokeWidth(Math.max(0.95f, 1.05f * sc));
        c.drawRoundRect(page3AlertCloseRect, clRad, clRad, strokePaint);
        float cxr = closeSz * 0.20f;
        strokePaint.setColor(0xFFE6EFF8);
        strokePaint.setStrokeWidth(Math.max(1.5f, 1.65f * sc));
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        c.drawLine(page3AlertCloseRect.centerX() - cxr, page3AlertCloseRect.centerY() - cxr,
                page3AlertCloseRect.centerX() + cxr, page3AlertCloseRect.centerY() + cxr, strokePaint);
        c.drawLine(page3AlertCloseRect.centerX() + cxr, page3AlertCloseRect.centerY() - cxr,
                page3AlertCloseRect.centerX() - cxr, page3AlertCloseRect.centerY() + cxr, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);

        // Left Machined Warning Sign Socket
        float sockSz = Math.max(36f, Math.min(46f * sc, topAreaH * 0.78f));
        float sockTop = page3AlertCardRect.top + (topAreaH - sockSz) * 0.5f + padY * 0.25f;
        rTmp4.set(page3AlertCardRect.left + padX, sockTop, page3AlertCardRect.left + padX + sockSz, sockTop + sockSz);
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);
        fillPaint.setColor(0x78070B12);
        float sockRad = Math.min(sockSz * 0.24f, 9.5f * sc);
        c.drawRoundRect(rTmp4, sockRad, sockRad, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor((accent & 0x00FFFFFF) | 0x80000000);
        strokePaint.setStrokeWidth(Math.max(1.05f, 1.15f * sc));
        c.drawRoundRect(rTmp4, sockRad, sockRad, strokePaint);
        drawKpIncidentSignGlyph(c, rTmp4.centerX(), rTmp4.centerY(), sockSz * 0.31f, prompt.visualType, accent);

        // Center Telemetry: Headline + Live Distance Badge + Exact Cause Line
        float txtL = rTmp4.right + Math.max(10f, padX * 0.85f);
        float txtR = page3AlertCloseRect.left - Math.max(8f, padX * 0.65f);
        float row1Y = rTmp4.top + sockSz * 0.31f;
        float row2Y = rTmp4.top + sockSz * 0.75f;

        String distBadge = (prompt.distanceMeters >= 15f)
                ? ("อีก " + NativeRouteManager.formatDistanceTh(prompt.distanceMeters))
                : "";
        float badgeW = 0f;
        if (!distBadge.isEmpty()) {
            textPaint.setTypeface(tfBold);
            textPaint.setTextSize(Math.max(10.5f, cardH * 0.095f));
            badgeW = textPaint.measureText(distBadge) + 12f * sc;
            float badgeH = Math.max(18f, cardH * 0.165f);
            rTmp2.set(txtR - badgeW, row1Y - badgeH * 0.5f, txtR, row1Y + badgeH * 0.5f);
            fillPaint.setShader(null);
            fillPaint.setAlpha(255);
            fillPaint.setColor((accent & 0x00FFFFFF) | 0x30000000);
            c.drawRoundRect(rTmp2, badgeH * 0.32f, badgeH * 0.32f, fillPaint);
            strokePaint.setShader(null);
            strokePaint.setColor((accent & 0x00FFFFFF) | 0x84000000);
            strokePaint.setStrokeWidth(Math.max(0.9f, 1.0f * sc));
            c.drawRoundRect(rTmp2, badgeH * 0.32f, badgeH * 0.32f, strokePaint);
            applyMistTextShadow();
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFFFFFFFF);
            canvasDrawCenteredText(c, distBadge, rTmp2.centerX(), rTmp2.centerY());
            clearMistTextShadow();
            badgeW += 7f * sc;
        }

        applyMistTextShadow();
        textPaint.setTypeface(tfBold);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(Math.max(13f, cardH * 0.125f));
        float headAvail = Math.max(50f, (txtR - badgeW) - txtL);
        CharSequence ellHead = TextUtils.ellipsize(prompt.headlineTh, textPaint, headAvail, TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ellHead.toString(), txtL, row1Y);

        textPaint.setTypeface(tfRegular);
        textPaint.setColor(0xE8D6E4F2);
        textPaint.setTextSize(Math.max(10.8f, cardH * 0.098f));
        CharSequence ellCause = TextUtils.ellipsize(prompt.causeTh, textPaint, Math.max(60f, txtR - txtL), TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ellCause.toString(), txtL, row2Y);
        clearMistTextShadow();

        // Etched Divider between Telemetry and Verification Row
        float divY = page3AlertCardRect.top + topAreaH + padY * 0.32f;
        strokePaint.setShader(null);
        strokePaint.setColor(0x28FFFFFF);
        strokePaint.setStrokeWidth(Math.max(0.95f, 1.0f * sc));
        c.drawLine(page3AlertCardRect.left + padX, divY, page3AlertCardRect.right - padX, divY, strokePaint);

        // Bottom Row: Question Prompt (left) + Big Tactile "ใช่" / "ไม่ใช่" Controls (right)
        float botTop = divY + Math.max(6f, cardH * 0.055f);
        float botBot = page3AlertCardRect.bottom - Math.max(9f, cardH * 0.085f);
        float btnH = Math.max(30f, botBot - botTop);
        float btnGap = Math.max(7f, 8f * sc);

        textPaint.setTypeface(tfBold);
        textPaint.setTextSize(Math.max(11.5f, btnH * 0.38f));
        float yesW = Math.max(btnH * 2.15f, textPaint.measureText(prompt.yesLabelTh) + btnH * 1.10f);
        float noW = Math.max(btnH * 2.15f, textPaint.measureText(prompt.noLabelTh) + btnH * 1.05f);
        float maxBtnsW = cardW * 0.56f;
        if (yesW + noW + btnGap > maxBtnsW) {
            float k = (maxBtnsW - btnGap) / Math.max(1f, yesW + noW);
            yesW *= k;
            noW *= k;
        }

        page3AlertNoRect.set(page3AlertCardRect.right - padX - noW, botTop,
                page3AlertCardRect.right - padX, botBot);
        page3AlertYesRect.set(page3AlertNoRect.left - btnGap - yesW, botTop,
                page3AlertNoRect.left - btnGap, botBot);

        // Left Question Prompt
        float qAvail = Math.max(40f, page3AlertYesRect.left - (page3AlertCardRect.left + padX) - 8f * sc);
        applyMistTextShadow();
        textPaint.setTypeface(tfRegular);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xF0E6F0FA);
        textPaint.setTextSize(Math.max(11f, btnH * 0.35f));
        CharSequence ellQ = TextUtils.ellipsize(prompt.questionTh, textPaint, qAvail, TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ellQ.toString(), page3AlertCardRect.left + padX, (botTop + botBot) * 0.5f);
        clearMistTextShadow();

        // "ใช่ / ยังอยู่" Frosted Emerald Tactile Tile
        boolean yesPr = (activeMapHudBtn == P3_HUD_ALERT_YES);
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);
        fillPaint.setColor(yesPr ? 0xEE14804B : 0xD40E5A35);
        c.drawRoundRect(page3AlertYesRect, btnRad, btnRad, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(yesPr ? 0xEE86EFAC : 0x8E6EE7B7);
        strokePaint.setStrokeWidth(Math.max(1.05f, 1.15f * sc));
        c.drawRoundRect(page3AlertYesRect, btnRad, btnRad, strokePaint);
        float yIcX = page3AlertYesRect.left + btnH * 0.42f;
        float yIcY = page3AlertYesRect.centerY();
        float yIr = btnH * 0.19f;
        strokePaint.setColor(0xFFFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.75f, 1.9f * sc));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        pathTmp.reset();
        pathTmp.moveTo(yIcX - yIr, yIcY + yIr * 0.05f);
        pathTmp.lineTo(yIcX - yIr * 0.22f, yIcY + yIr * 0.72f);
        pathTmp.lineTo(yIcX + yIr, yIcY - yIr * 0.65f);
        c.drawPath(pathTmp, strokePaint);
        applyMistTextShadow();
        textPaint.setTypeface(tfBold);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(Math.max(11.5f, btnH * 0.37f));
        float yTxtL = yIcX + yIr + 5f * sc;
        CharSequence ellYes = TextUtils.ellipsize(prompt.yesLabelTh, textPaint,
                Math.max(24f, page3AlertYesRect.right - yTxtL - 5f * sc), TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ellYes.toString(), yTxtL, yIcY);
        clearMistTextShadow();

        // "ไม่ใช่ / เคลียร์แล้ว" Frosted Dark-Crimson Tactile Tile
        boolean noPr = (activeMapHudBtn == P3_HUD_ALERT_NO);
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);
        fillPaint.setColor(noPr ? 0xE6641E2B : 0xC62C151D);
        c.drawRoundRect(page3AlertNoRect, btnRad, btnRad, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(noPr ? 0xEEFCA5A5 : 0x86F87171);
        strokePaint.setStrokeWidth(Math.max(1.05f, 1.15f * sc));
        c.drawRoundRect(page3AlertNoRect, btnRad, btnRad, strokePaint);
        float nIcX = page3AlertNoRect.left + btnH * 0.42f;
        float nIcY = page3AlertNoRect.centerY();
        float nIr = btnH * 0.16f;
        strokePaint.setColor(0xFFFDE4E7);
        strokePaint.setStrokeWidth(Math.max(1.75f, 1.9f * sc));
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        c.drawLine(nIcX - nIr, nIcY - nIr, nIcX + nIr, nIcY + nIr, strokePaint);
        c.drawLine(nIcX + nIr, nIcY - nIr, nIcX - nIr, nIcY + nIr, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        applyMistTextShadow();
        textPaint.setTypeface(tfBold);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFFFF2F4);
        textPaint.setTextSize(Math.max(11.5f, btnH * 0.37f));
        float nTxtL = nIcX + nIr + 5f * sc;
        CharSequence ellNo = TextUtils.ellipsize(prompt.noLabelTh, textPaint,
                Math.max(24f, page3AlertNoRect.right - nTxtL - 5f * sc), TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ellNo.toString(), nTxtL, nIcY);
        clearMistTextShadow();
        textPaint.setTypeface(tfRegular);

        // Calm Shrinking 16s Auto-Dismiss Countdown Hairline along Bottom Edge
        float remFrac = prompt.getRemainingFraction(SystemClock.uptimeMillis());
        float barL = page3AlertCardRect.left + cardRad;
        float barR = page3AlertCardRect.right - cardRad;
        float barY = page3AlertCardRect.bottom - 2.6f * sc;
        if (barR > barL + 10f) {
            strokePaint.setShader(null);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeWidth(Math.max(2.0f, 2.3f * sc));
            strokePaint.setColor(0x22FFFFFF);
            c.drawLine(barL, barY, barR, barY, strokePaint);
            if (remFrac > 0.005f) {
                strokePaint.setColor(accent);
                c.drawLine(barL, barY, barL + (barR - barL) * remFrac, barY, strokePaint);
            }
        }
    }

    /** Bespoke geometric automotive warning glyphs matching all 8 Google Maps incident types (zero emoji). */
    private void drawKpIncidentSignGlyph(Canvas c, float cx, float cy, float r, int type, int accentColor) {
        strokePaint.setShader(null);
        strokePaint.setStrokeWidth(Math.max(1.65f, 1.8f * sc));
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        strokePaint.setStrokeJoin(Paint.Join.MITER);
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);

        switch (type) {
            case TrafficIncidentManager.TYPE_JAM: {
                strokePaint.setColor(0xFFEAF2FA);
                c.drawLine(cx - r, cy - r * 0.58f, cx + r * 0.42f, cy - r * 0.58f, strokePaint);
                strokePaint.setColor(accentColor);
                c.drawLine(cx - r * 0.45f, cy, cx + r, cy, strokePaint);
                strokePaint.setColor(0xFFEAF2FA);
                c.drawLine(cx - r, cy + r * 0.58f, cx + r * 0.55f, cy + r * 0.58f, strokePaint);
                fillPaint.setColor(accentColor);
                c.drawRect(cx + r * 0.62f, cy - r * 0.74f, cx + r, cy - r * 0.42f, fillPaint);
                break;
            }
            case TrafficIncidentManager.TYPE_CRASH: {
                strokePaint.setColor(0x46FFFFFF);
                strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
                c.drawCircle(cx, cy, r * 0.94f, strokePaint);
                strokePaint.setStrokeWidth(Math.max(1.9f, 2.05f * sc));
                strokePaint.setColor(accentColor);
                float cr = r * 0.56f;
                c.drawLine(cx - cr, cy - cr, cx + cr, cy + cr, strokePaint);
                c.drawLine(cx + cr, cy - cr, cx - cr, cy + cr, strokePaint);
                break;
            }
            case TrafficIncidentManager.TYPE_POLICE: {
                pathTmp.reset();
                pathTmp.moveTo(cx, cy - r * 0.94f);
                pathTmp.lineTo(cx + r * 0.80f, cy - r * 0.46f);
                pathTmp.lineTo(cx + r * 0.62f, cy + r * 0.52f);
                pathTmp.lineTo(cx, cy + r * 0.96f);
                pathTmp.lineTo(cx - r * 0.62f, cy + r * 0.52f);
                pathTmp.lineTo(cx - r * 0.80f, cy - r * 0.46f);
                pathTmp.close();
                strokePaint.setColor(0xFFEAF2FA);
                c.drawPath(pathTmp, strokePaint);
                fillPaint.setColor(accentColor);
                c.drawCircle(cx, cy - r * 0.04f, r * 0.26f, fillPaint);
                break;
            }
            case TrafficIncidentManager.TYPE_ROADWORK: {
                pathTmp.reset();
                pathTmp.moveTo(cx - r * 0.22f, cy - r * 0.86f);
                pathTmp.lineTo(cx + r * 0.22f, cy - r * 0.86f);
                pathTmp.lineTo(cx + r * 0.70f, cy + r * 0.74f);
                pathTmp.lineTo(cx - r * 0.70f, cy + r * 0.74f);
                pathTmp.close();
                strokePaint.setColor(0xFFEAF2FA);
                c.drawPath(pathTmp, strokePaint);
                strokePaint.setColor(accentColor);
                c.drawLine(cx - r * 0.44f, cy - r * 0.12f, cx + r * 0.44f, cy - r * 0.12f, strokePaint);
                c.drawLine(cx - r * 0.56f, cy + r * 0.34f, cx + r * 0.56f, cy + r * 0.34f, strokePaint);
                break;
            }
            case TrafficIncidentManager.TYPE_SPEED_CAMERA: {
                rTmp2.set(cx - r * 0.84f, cy - r * 0.50f, cx + r * 0.84f, cy + r * 0.58f);
                strokePaint.setColor(0xFFEAF2FA);
                c.drawRoundRect(rTmp2, r * 0.22f, r * 0.22f, strokePaint);
                strokePaint.setColor(accentColor);
                c.drawCircle(cx, cy + r * 0.04f, r * 0.32f, strokePaint);
                fillPaint.setColor(accentColor);
                c.drawCircle(cx, cy + r * 0.04f, r * 0.13f, fillPaint);
                break;
            }
            case TrafficIncidentManager.TYPE_LANE_CLOSED: {
                strokePaint.setColor(0xFFEAF2FA);
                c.drawLine(cx - r * 0.58f, cy - r * 0.84f, cx - r * 0.58f, cy + r * 0.84f, strokePaint);
                c.drawLine(cx + r * 0.58f, cy + r * 0.84f, cx + r * 0.58f, cy + r * 0.12f, strokePaint);
                c.drawLine(cx + r * 0.58f, cy + r * 0.12f, cx + r * 0.06f, cy - r * 0.42f, strokePaint);
                strokePaint.setColor(accentColor);
                c.drawLine(cx + r * 0.24f, cy - r * 0.78f, cx + r * 0.84f, cy - r * 0.18f, strokePaint);
                c.drawLine(cx + r * 0.84f, cy - r * 0.78f, cx + r * 0.24f, cy - r * 0.18f, strokePaint);
                break;
            }
            case TrafficIncidentManager.TYPE_FLOOD: {
                strokePaint.setColor(accentColor);
                c.drawLine(cx - r, cy - r * 0.22f, cx, cy - r * 0.56f, strokePaint);
                c.drawLine(cx, cy - r * 0.56f, cx + r, cy - r * 0.22f, strokePaint);
                strokePaint.setColor(0xFFEAF2FA);
                c.drawLine(cx - r, cy + r * 0.42f, cx, cy + r * 0.08f, strokePaint);
                c.drawLine(cx, cy + r * 0.08f, cx + r, cy + r * 0.42f, strokePaint);
                break;
            }
            default: {
                drawKpHazardGlyph(c, cx, cy, r, accentColor);
                break;
            }
        }
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
    }

    private void drawFullScreenOrExitPill(Canvas c, RectF r, boolean isFullScreen, boolean pressed) {
        if (!isFullScreen) {
            drawFullScreenMapPill(c, r);
            return;
        }
        float rad = Math.min(r.height() * 0.28f, 10f * sc);
        drawKpGlassCard(c, r, rad,
                pressed ? mapGlassActiveGrad : mapGlassGrad,
                pressed ? 0xCC38B6FF : 0x3EFFFFFF, Math.max(1.05f, 1.2f * sc),
                pressed ? 0x9038B6FF : 0x5826A8FF);

        final String lbl = "ย่อจอ";
        float iconSz = r.height() * 0.42f;
        float gap = Math.max(6f, r.height() * 0.18f);
        float maxW = Math.max(30f, r.width() - r.height() * 0.46f);
        float fSz = Math.max(11f, Math.min(r.height() * 0.40f, 16f * sc));
        textPaint.setTypeface(tfRegular);
        textPaint.setTextSize(fSz);
        float lblW = textPaint.measureText(lbl);
        while (fSz > 9.5f && (iconSz + gap + lblW) > maxW) {
            fSz -= 0.4f;
            textPaint.setTextSize(fSz);
            lblW = textPaint.measureText(lbl);
        }
        float startX = r.centerX() - (iconSz + gap + lblW) * 0.5f;
        float icx = startX + iconSz * 0.5f;
        float icy = r.centerY();
        float hh = iconSz * 0.44f;
        float in = iconSz * 0.13f;
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFF2F6FA);
        strokePaint.setStrokeWidth(Math.max(1.6f, iconSz * 0.135f));
        strokePaint.setStrokeCap(Paint.Cap.SQUARE);
        strokePaint.setStrokeJoin(Paint.Join.MITER);
        c.drawLine(icx - hh, icy - in, icx - in, icy - in, strokePaint);
        c.drawLine(icx - in, icy - hh, icx - in, icy - in, strokePaint);
        c.drawLine(icx + hh, icy - in, icx + in, icy - in, strokePaint);
        c.drawLine(icx + in, icy - hh, icx + in, icy - in, strokePaint);
        c.drawLine(icx - hh, icy + in, icx - in, icy + in, strokePaint);
        c.drawLine(icx - in, icy + hh, icx - in, icy + in, strokePaint);
        c.drawLine(icx + hh, icy + in, icx + in, icy + in, strokePaint);
        c.drawLine(icx + in, icy + hh, icx + in, icy + in, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFF6F9FC);
        canvasDrawCenteredText(c, lbl, startX + iconSz + gap, r.centerY());
    }

    private void drawCancelCrossTile(Canvas c, RectF r, boolean pressed, boolean insetInsideBar) {
        float rad = Math.min(r.width() * 0.24f, 10f * sc);
        if (insetInsideBar) {
            fillPaint.setShader(null);
            fillPaint.setAlpha(255);
            fillPaint.setColor(pressed ? 0xA44A1622 : 0x58090D14);
            c.drawRoundRect(r, rad, rad, fillPaint);
            strokePaint.setShader(null);
            strokePaint.setColor(pressed ? 0xE0F87171 : 0x4CF87171);
            strokePaint.setStrokeWidth(Math.max(1.0f, 1.15f * sc));
            c.drawRoundRect(r, rad, rad, strokePaint);
        } else {
            drawKpMistCard(c, r, rad,
                    pressed ? mapGlassCrimsonGrad : mapMistSheerGrad, mapMistVeilGrad,
                    pressed ? 0xD8F87171 : 0x5CF87171, Math.max(1.05f, 1.2f * sc), 0);
        }
        float xr = r.width() * 0.19f;
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFFDE4E7);
        strokePaint.setStrokeWidth(Math.max(1.9f, r.width() * 0.062f));
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        c.drawLine(r.centerX() - xr, r.centerY() - xr, r.centerX() + xr, r.centerY() + xr, strokePaint);
        c.drawLine(r.centerX() + xr, r.centerY() - xr, r.centerX() - xr, r.centerY() + xr, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
    }

    private void drawVoiceMuteTile(Canvas c, RectF r, boolean muted, boolean pressed, boolean insetInsideBar) {
        float rad = Math.min(r.width() * 0.24f, 10f * sc);
        if (insetInsideBar) {
            fillPaint.setShader(null);
            fillPaint.setAlpha(255);
            fillPaint.setColor(pressed ? 0x9C13467D : 0x58090D14);
            c.drawRoundRect(r, rad, rad, fillPaint);
            strokePaint.setShader(null);
            strokePaint.setColor(pressed ? 0xD858C4FF : 0x38FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.0f, 1.15f * sc));
            c.drawRoundRect(r, rad, rad, strokePaint);
        } else {
            drawKpGlassCard(c, r, rad,
                    pressed ? mapGlassActiveGrad : mapGlassGrad,
                    pressed ? 0xCC38B6FF : 0x3EFFFFFF, Math.max(1.05f, 1.2f * sc),
                    muted ? 0 : 0x6026A8FF);
        }

        float cx = r.centerX();
        float cy = r.centerY();
        float s = r.width() * 0.23f;
        pathTmp.reset();
        pathTmp.moveTo(cx - s * 0.85f, cy - s * 0.40f);
        pathTmp.lineTo(cx - s * 0.34f, cy - s * 0.40f);
        pathTmp.lineTo(cx + s * 0.20f, cy - s * 0.88f);
        pathTmp.lineTo(cx + s * 0.20f, cy + s * 0.88f);
        pathTmp.lineTo(cx - s * 0.34f, cy + s * 0.40f);
        pathTmp.lineTo(cx - s * 0.85f, cy + s * 0.40f);
        pathTmp.close();
        fillPaint.setShader(null);
        fillPaint.setColor(muted ? 0xFF94A4B8 : 0xFFF4F8FC);
        c.drawPath(pathTmp, fillPaint);

        strokePaint.setShader(null);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        strokePaint.setStrokeWidth(Math.max(1.7f, r.width() * 0.055f));
        if (muted) {
            strokePaint.setColor(0xFFEF5350);
            c.drawLine(cx + s * 0.46f, cy - s * 0.38f, cx + s * 1.02f, cy + s * 0.38f, strokePaint);
            c.drawLine(cx + s * 1.02f, cy - s * 0.38f, cx + s * 0.46f, cy + s * 0.38f, strokePaint);
        } else {
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setColor(0xFF56CCFF);
            rTmp4.set(cx - s * 0.04f, cy - s * 0.52f, cx + s * 0.68f, cy + s * 0.52f);
            c.drawArc(rTmp4, -48f, 96f, false, strokePaint);
            rTmp4.set(cx + s * 0.14f, cy - s * 0.88f, cx + s * 1.04f, cy + s * 0.88f);
            c.drawArc(rTmp4, -46f, 92f, false, strokePaint);
        }
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
    }

    private void drawKp3dGlyph(Canvas c, RectF rect, boolean is3d, boolean pressed) {
        if (rect == null || rect.isEmpty()) return;
        float cx = rect.centerX();
        float cy = rect.centerY();
        float s = Math.min(rect.width(), rect.height());
        int fg = (pressed || is3d) ? 0xFF66D4FF : 0xFFEAF2FA;

        float gy = cy - s * 0.16f;
        float gw = s * 0.24f;
        float gh = s * 0.11f;
        strokePaint.setShader(null);
        strokePaint.setColor(fg);
        strokePaint.setStrokeWidth(Math.max(1.35f, s * 0.036f));
        strokePaint.setStrokeJoin(Paint.Join.MITER);
        pathTmp.reset();
        if (is3d) {
            pathTmp.moveTo(cx - gw * 0.62f, gy - gh);
            pathTmp.lineTo(cx + gw * 0.62f, gy - gh);
            pathTmp.lineTo(cx + gw, gy + gh);
            pathTmp.lineTo(cx - gw, gy + gh);
            pathTmp.close();
            fillPaint.setShader(null);
            fillPaint.setColor(0x2A38B6FF);
            c.drawPath(pathTmp, fillPaint);
            c.drawPath(pathTmp, strokePaint);
        } else {
            pathTmp.addRect(cx - gw * 0.78f, gy - gh * 0.85f, cx + gw * 0.78f, gy + gh * 0.85f, Path.Direction.CW);
            c.drawPath(pathTmp, strokePaint);
        }
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        textPaint.setTypeface(tfBold);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(fg);
        textPaint.setTextSize(Math.max(10f, s * 0.28f));
        canvasDrawCenteredText(c, is3d ? "3D" : "2D", cx, cy + s * 0.21f);
        textPaint.setTypeface(tfRegular);
    }

    private void drawKpHazardGlyph(Canvas c, float cx, float cy, float r, int accentColor) {
        pathTmp.reset();
        pathTmp.moveTo(cx, cy - r * 0.94f);
        pathTmp.lineTo(cx + r * 0.96f, cy + r * 0.78f);
        pathTmp.lineTo(cx - r * 0.96f, cy + r * 0.78f);
        pathTmp.close();
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFF2F6FA);
        strokePaint.setStrokeWidth(Math.max(1.75f, r * 0.145f));
        strokePaint.setStrokeJoin(Paint.Join.MITER);
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        c.drawPath(pathTmp, strokePaint);

        strokePaint.setColor(accentColor);
        strokePaint.setStrokeWidth(Math.max(2.0f, r * 0.17f));
        c.drawLine(cx, cy - r * 0.30f, cx, cy + r * 0.24f, strokePaint);
        fillPaint.setShader(null);
        fillPaint.setColor(accentColor);
        float dSz = Math.max(1.6f, r * 0.105f);
        c.drawRect(cx - dSz, cy + r * 0.42f, cx + dSz, cy + r * 0.42f + dSz * 1.9f, fillPaint);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
    }

    private void drawTrafficReportTile(Canvas c, RectF rect, int activeCount, boolean pressed) {
        if (rect == null || rect.isEmpty()) return;
        float rad = Math.min(rect.width() * 0.24f, 11.5f * sc);
        boolean hasReports = activeCount > 0;

        drawKpGlassCard(c, rect, rad,
                pressed ? mapGlassAmberGrad : mapGlassGrad,
                pressed ? 0xD8F59E0B : (hasReports ? 0x88F59E0B : 0x3EFFFFFF),
                Math.max(1.1f, 1.25f * sc),
                0x88F59E0B);

        drawKpHazardGlyph(c, rect.centerX(), rect.centerY(), rect.width() * 0.245f, 0xFFF5A623);

        if (activeCount > 0) {
            float bh = Math.max(15f, rect.width() * 0.30f);
            String cntTxt = activeCount > 9 ? "9+" : String.valueOf(activeCount);
            textPaint.setTypeface(tfBold);
            textPaint.setTextSize(bh * 0.68f);
            float bw = Math.max(bh, textPaint.measureText(cntTxt) + bh * 0.48f);
            rTmp4.set(rect.right - bw + 2f * sc, rect.top - 2f * sc, rect.right + 2f * sc, rect.top - 2f * sc + bh);
            fillPaint.setShader(null);
            fillPaint.setColor(0xFFDC2626);
            c.drawRoundRect(rTmp4, bh * 0.35f, bh * 0.35f, fillPaint);
            strokePaint.setColor(0xE8FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.0f, 1.1f * sc));
            c.drawRoundRect(rTmp4, bh * 0.35f, bh * 0.35f, strokePaint);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFFFFFFFF);
            canvasDrawCenteredText(c, cntTxt, rTmp4.centerX(), rTmp4.centerY());
            textPaint.setTypeface(tfRegular);
        }
    }

    private void drawKpLayersGlyph(Canvas c, RectF rect, boolean satOn, boolean trafficOn, boolean pressed) {
        if (rect == null || rect.isEmpty()) return;
        float cx = rect.centerX();
        float cy = rect.centerY();
        float s = Math.min(rect.width(), rect.height());
        float dw = s * 0.26f;
        float dh = s * 0.13f;
        int fg = pressed ? 0xFF66D4FF : (satOn ? 0xFF6EE7B7 : 0xFFF2F6FA);

        float topY = cy - s * 0.08f;
        pathTmp.reset();
        pathTmp.moveTo(cx, topY - dh);
        pathTmp.lineTo(cx + dw, topY);
        pathTmp.lineTo(cx, topY + dh);
        pathTmp.lineTo(cx - dw, topY);
        pathTmp.close();
        fillPaint.setShader(null);
        fillPaint.setColor(satOn ? 0x3634D399 : (trafficOn ? 0x2A38B6FF : 0x1EFFFFFF));
        c.drawPath(pathTmp, fillPaint);

        strokePaint.setShader(null);
        strokePaint.setColor(fg);
        strokePaint.setStrokeWidth(Math.max(1.45f, s * 0.038f));
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        strokePaint.setStrokeJoin(Paint.Join.MITER);
        c.drawPath(pathTmp, strokePaint);

        float midY = cy + s * 0.08f;
        pathTmp.reset();
        pathTmp.moveTo(cx - dw * 0.92f, midY - dh * 0.22f);
        pathTmp.lineTo(cx, midY + dh * 0.72f);
        pathTmp.lineTo(cx + dw * 0.92f, midY - dh * 0.22f);
        c.drawPath(pathTmp, strokePaint);

        float botY = cy + s * 0.20f;
        pathTmp.reset();
        pathTmp.moveTo(cx - dw * 0.76f, botY - dh * 0.18f);
        pathTmp.lineTo(cx, botY + dh * 0.62f);
        pathTmp.lineTo(cx + dw * 0.76f, botY - dh * 0.18f);
        c.drawPath(pathTmp, strokePaint);

        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
    }

    private void drawKpCompassGlyph(Canvas c, RectF rect, LiveMapTileRenderer.MapCamera cam, boolean pressed) {
        if (rect == null || rect.isEmpty()) return;
        float cx = rect.centerX();
        float cy = rect.centerY();
        float r = Math.min(rect.width(), rect.height()) * 0.28f;
        boolean recenterNeeded = (cam != null && !cam.isFollowingGps());

        if (recenterNeeded) {
            drawGpsTargetGlyph(c, cx, cy, r * 1.02f, pressed ? 0xFF8CE2FF : 0xFF56CCFF);
            return;
        }

        strokePaint.setShader(null);
        strokePaint.setColor(0x42FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.1f, r * 0.09f));
        c.drawCircle(cx, cy, r * 1.02f, strokePaint);

        c.save();
        if (cam != null && cam.isHeadingUp()) {
            c.rotate(-cam.getDisplayBearingDeg(), cx, cy);
        }
        float nr = r * 0.84f;
        float nw = r * 0.30f;
        fillPaint.setShader(null);
        fillPaint.setColor(0xFFEF4444);
        pathTmp.reset();
        pathTmp.moveTo(cx, cy - nr);
        pathTmp.lineTo(cx + nw, cy);
        pathTmp.lineTo(cx - nw, cy);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);

        fillPaint.setColor(0xFFE6EEF6);
        pathTmp.reset();
        pathTmp.moveTo(cx, cy + nr);
        pathTmp.lineTo(cx + nw, cy);
        pathTmp.lineTo(cx - nw, cy);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);

        fillPaint.setColor(0xFF0A0F18);
        c.drawCircle(cx, cy, Math.max(1.5f, r * 0.14f), fillPaint);
        c.restore();
    }

    private void drawGpsTargetGlyph(Canvas c, float cx, float cy, float r, int color) {
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(Math.max(1.6f, r * 0.15f));
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        c.drawCircle(cx, cy, r * 0.64f, strokePaint);
        float tickIn = r * 0.64f;
        float tickOut = r * 1.08f;
        c.drawLine(cx, cy - tickOut, cx, cy - tickIn, strokePaint);
        c.drawLine(cx, cy + tickIn, cx, cy + tickOut, strokePaint);
        c.drawLine(cx - tickOut, cy, cx - tickIn, cy, strokePaint);
        c.drawLine(cx + tickIn, cy, cx + tickOut, cy, strokePaint);
        fillPaint.setShader(null);
        fillPaint.setColor(color);
        c.drawCircle(cx, cy, Math.max(2.2f, r * 0.22f), fillPaint);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
    }

    private void drawSearchMagnifierGlyph(Canvas c, float cx, float cy, float r, int color) {
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(Math.max(1.75f, r * 0.20f));
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        float lr = r * 0.66f;
        float lcx = cx - r * 0.16f;
        float lcy = cy - r * 0.16f;
        c.drawCircle(lcx, lcy, lr, strokePaint);
        c.drawLine(lcx + lr * 0.72f, lcy + lr * 0.72f, cx + r * 0.96f, cy + r * 0.96f, strokePaint);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
    }

    private void drawTurnManeuverGlyph(Canvas c, float cx, float cy, float r, int arrowKind) {
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFFFFFFF);
        strokePaint.setStrokeWidth(Math.max(2.4f, r * 0.24f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);
        fillPaint.setColor(0xFFFFFFFF);

        switch (arrowKind) {
            case NativeRouteManager.ARROW_LEFT: {
                pathTmp.reset();
                pathTmp.moveTo(cx + r * 0.30f, cy + r * 0.90f);
                pathTmp.lineTo(cx + r * 0.30f, cy + r * 0.06f);
                pathTmp.quadTo(cx + r * 0.30f, cy - r * 0.20f, cx + r * 0.04f, cy - r * 0.20f);
                pathTmp.lineTo(cx - r * 0.40f, cy - r * 0.20f);
                c.drawPath(pathTmp, strokePaint);
                // Crisp filled Google-Maps triangular arrowhead pointing left
                pathTmp.reset();
                pathTmp.moveTo(cx - r * 0.90f, cy - r * 0.20f);
                pathTmp.lineTo(cx - r * 0.32f, cy - r * 0.62f);
                pathTmp.lineTo(cx - r * 0.32f, cy + r * 0.22f);
                pathTmp.close();
                c.drawPath(pathTmp, fillPaint);
                break;
            }
            case NativeRouteManager.ARROW_SLIGHT_LEFT: {
                pathTmp.reset();
                pathTmp.moveTo(cx + r * 0.26f, cy + r * 0.90f);
                pathTmp.lineTo(cx + r * 0.26f, cy + r * 0.06f);
                pathTmp.lineTo(cx - r * 0.38f, cy - r * 0.56f);
                c.drawPath(pathTmp, strokePaint);
                pathTmp.reset();
                pathTmp.moveTo(cx - r * 0.72f, cy - r * 0.88f);
                pathTmp.lineTo(cx - r * 0.06f, cy - r * 0.76f);
                pathTmp.lineTo(cx - r * 0.60f, cy - r * 0.22f);
                pathTmp.close();
                c.drawPath(pathTmp, fillPaint);
                break;
            }
            case NativeRouteManager.ARROW_RIGHT: {
                pathTmp.reset();
                pathTmp.moveTo(cx - r * 0.30f, cy + r * 0.90f);
                pathTmp.lineTo(cx - r * 0.30f, cy + r * 0.06f);
                pathTmp.quadTo(cx - r * 0.30f, cy - r * 0.20f, cx - r * 0.04f, cy - r * 0.20f);
                pathTmp.lineTo(cx + r * 0.40f, cy - r * 0.20f);
                c.drawPath(pathTmp, strokePaint);
                pathTmp.reset();
                pathTmp.moveTo(cx + r * 0.90f, cy - r * 0.20f);
                pathTmp.lineTo(cx + r * 0.32f, cy - r * 0.62f);
                pathTmp.lineTo(cx + r * 0.32f, cy + r * 0.22f);
                pathTmp.close();
                c.drawPath(pathTmp, fillPaint);
                break;
            }
            case NativeRouteManager.ARROW_SLIGHT_RIGHT: {
                pathTmp.reset();
                pathTmp.moveTo(cx - r * 0.26f, cy + r * 0.90f);
                pathTmp.lineTo(cx - r * 0.26f, cy + r * 0.06f);
                pathTmp.lineTo(cx + r * 0.38f, cy - r * 0.56f);
                c.drawPath(pathTmp, strokePaint);
                pathTmp.reset();
                pathTmp.moveTo(cx + r * 0.72f, cy - r * 0.88f);
                pathTmp.lineTo(cx + r * 0.06f, cy - r * 0.76f);
                pathTmp.lineTo(cx + r * 0.60f, cy - r * 0.22f);
                pathTmp.close();
                c.drawPath(pathTmp, fillPaint);
                break;
            }
            case NativeRouteManager.ARROW_UTURN: {
                c.drawLine(cx + r * 0.44f, cy + r * 0.86f, cx + r * 0.44f, cy - r * 0.24f, strokePaint);
                rTmp4.set(cx - r * 0.44f, cy - r * 0.70f, cx + r * 0.44f, cy + r * 0.20f);
                c.drawArc(rTmp4, 0f, -180f, false, strokePaint);
                c.drawLine(cx - r * 0.44f, cy - r * 0.24f, cx - r * 0.44f, cy + r * 0.38f, strokePaint);
                pathTmp.reset();
                pathTmp.moveTo(cx - r * 0.44f, cy + r * 0.88f);
                pathTmp.lineTo(cx - r * 0.84f, cy + r * 0.30f);
                pathTmp.lineTo(cx - r * 0.04f, cy + r * 0.30f);
                pathTmp.close();
                c.drawPath(pathTmp, fillPaint);
                break;
            }
            case NativeRouteManager.ARROW_ROUNDABOUT: {
                c.drawCircle(cx - r * 0.04f, cy - r * 0.04f, r * 0.42f, strokePaint);
                c.drawLine(cx - r * 0.04f, cy + r * 0.90f, cx - r * 0.04f, cy + r * 0.38f, strokePaint);
                c.drawLine(cx + r * 0.28f, cy - r * 0.34f, cx + r * 0.62f, cy - r * 0.68f, strokePaint);
                pathTmp.reset();
                pathTmp.moveTo(cx + r * 0.90f, cy - r * 0.92f);
                pathTmp.lineTo(cx + r * 0.30f, cy - r * 0.82f);
                pathTmp.lineTo(cx + r * 0.78f, cy - r * 0.34f);
                pathTmp.close();
                c.drawPath(pathTmp, fillPaint);
                break;
            }
            case NativeRouteManager.ARROW_ARRIVE: {
                c.drawCircle(cx, cy - r * 0.25f, r * 0.46f, fillPaint);
                pathTmp.reset();
                pathTmp.moveTo(cx - r * 0.38f, cy - r * 0.04f);
                pathTmp.lineTo(cx, cy + r * 0.88f);
                pathTmp.lineTo(cx + r * 0.38f, cy - r * 0.04f);
                pathTmp.close();
                c.drawPath(pathTmp, fillPaint);
                fillPaint.setColor(0xFF0E4B2E);
                c.drawCircle(cx, cy - r * 0.25f, r * 0.18f, fillPaint);
                break;
            }
            default: {
                c.drawLine(cx, cy + r * 0.90f, cx, cy - r * 0.36f, strokePaint);
                pathTmp.reset();
                pathTmp.moveTo(cx, cy - r * 0.92f);
                pathTmp.lineTo(cx - r * 0.46f, cy - r * 0.28f);
                pathTmp.lineTo(cx + r * 0.46f, cy - r * 0.28f);
                pathTmp.close();
                c.drawPath(pathTmp, fillPaint);
                break;
            }
        }
    }

    // -------------------------------------------------------------------------
    // Bottom Navigation Bar (3 Crisp Dots Left, Vector < 1/3 > Right)
    // -------------------------------------------------------------------------

    private void drawBottomBar(Canvas canvas) {
        int page = iState[0];
        float botH = rects[59];

        // 3 Crisp Page Dots Left (active #00BDFF with soft glow, inactive #767E8A)
        float dotR = botH * 0.125f;
        for (int i = 0; i < 3; i++) {
            setRect(rTmp, 60 + i * 4);
            boolean active = (i == page);
            fillPaint.setShader(null);
            if (active) {
                fillPaint.setColor(0x3800BDFF);
                canvas.drawCircle(rTmp.centerX(), rTmp.centerY(), dotR * 1.70f, fillPaint);
                fillPaint.setColor(0xFF00BDFF);
            } else {
                fillPaint.setColor(0xFF767E8A);
            }
            canvas.drawCircle(rTmp.centerX(), rTmp.centerY(), dotR, fillPaint);
        }

        if (iState[3] == 1) {
            setRect(rTmp, 72);
            drawGlassButton(canvas, rTmp, "Done Editing", true, true);
        }

        // Thin crisp white chevrons < and > flanking #1A97EA "1/3"
        float chH = botH * 0.24f;
        float chW = chH * 0.56f;
        strokePaint.setShader(null);
        strokePaint.setStrokeWidth(Math.max(1.9f, botH * 0.044f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        setRect(rTmp, 76);
        strokePaint.setColor(page > 0 ? 0xF5FFFFFF : 0xB8FFFFFF);
        pathTmp.reset();
        pathTmp.moveTo(rTmp.centerX() + chW * 0.5f, rTmp.centerY() - chH);
        pathTmp.lineTo(rTmp.centerX() - chW * 0.5f, rTmp.centerY());
        pathTmp.lineTo(rTmp.centerX() + chW * 0.5f, rTmp.centerY() + chH);
        canvas.drawPath(pathTmp, strokePaint);

        setRect(rTmp, 80);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(tfRegular);
        textPaint.setColor(0xFF1A97EA);
        textPaint.setTextSize(botH * 0.44f);
        canvasDrawCenteredText(canvas, (page + 1) + "/3", rTmp.centerX(), rTmp.centerY());

        setRect(rTmp, 84);
        strokePaint.setColor(page < 2 ? 0xF5FFFFFF : 0xB8FFFFFF);
        pathTmp.reset();
        pathTmp.moveTo(rTmp.centerX() - chW * 0.5f, rTmp.centerY() - chH);
        pathTmp.lineTo(rTmp.centerX() + chW * 0.5f, rTmp.centerY());
        pathTmp.lineTo(rTmp.centerX() - chW * 0.5f, rTmp.centerY() + chH);
        canvas.drawPath(pathTmp, strokePaint);
    }

    // -------------------------------------------------------------------------
    // Redesigned Sapphire Smoked-Glass Settings Cockpit (v1.3.4)
    // -------------------------------------------------------------------------

    private void applyUnitShader(Shader grad, RectF r) {
        shaderMtx.setScale(Math.max(1f, r.width()), Math.max(1f, r.height()));
        shaderMtx.postTranslate(r.left, r.top);
        grad.setLocalMatrix(shaderMtx);
        fillPaint.setAlpha(255);
        fillPaint.setShader(grad);
    }

    private void drawSlantedSlashes(Canvas c, float x, float cy, float h, float barW, float gap) {
        float skew = h * 0.30f;
        float top = cy - h * 0.5f;
        float bot = cy + h * 0.5f;
        rTmp4.set(x, top, x + barW * 2f + gap + skew, bot);
        applyUnitShader(settingsSlashGrad, rTmp4);
        for (int k = 0; k < 2; k++) {
            float bx = x + k * (barW + gap);
            pathTmp.reset();
            pathTmp.moveTo(bx + skew, top);
            pathTmp.lineTo(bx + skew + barW, top);
            pathTmp.lineTo(bx + barW, bot);
            pathTmp.lineTo(bx, bot);
            pathTmp.close();
            c.drawPath(pathTmp, fillPaint);
        }
        fillPaint.setShader(null);
    }

    private void drawChevronRight(Canvas c, float cx, float cy, float halfH, int color, float sw) {
        float halfW = halfH * 0.56f;
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(sw);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        pathTmp.reset();
        pathTmp.moveTo(cx - halfW * 0.55f, cy - halfH);
        pathTmp.lineTo(cx + halfW * 0.65f, cy);
        pathTmp.lineTo(cx - halfW * 0.55f, cy + halfH);
        c.drawPath(pathTmp, strokePaint);
    }

    private void drawCheckMark(Canvas c, float cx, float cy, float size, int color, float sw) {
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(sw);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        pathTmp.reset();
        pathTmp.moveTo(cx - size * 0.42f, cy + size * 0.04f);
        pathTmp.lineTo(cx - size * 0.08f, cy + size * 0.38f);
        pathTmp.lineTo(cx + size * 0.46f, cy - size * 0.34f);
        c.drawPath(pathTmp, strokePaint);
    }

    private void drawSettingsCockpit(Canvas canvas) {
        setRect(rTmp, 52); // page_viewport = exact cockpit Settings container
        if (rTmp.width() < 120f || rTmp.height() < 120f) return;

        float sx = rTmp.left, sy = rTmp.top, sw = rTmp.width(), sh = rTmp.height();
        float shellRad = sh * 0.036f;
        float railW = Math.max(sh * 0.24f, Math.min(sw * 0.22f, sw * 0.1723f));
        int activeTab = Math.max(0, Math.min(SETTINGS_TAB_LABELS.length - 1, iState[62]));
        boolean resetConfirm = (iState[63] == 1);

        // Exact Home widget smoked-glass panel & hairline border (identical to Page 3 full-height widget)
        drawSmokedGlass(canvas, rTmp, shellRad, heroFullGlassGrad, 0x34FFFFFF);

        // Vertical etched frosted-glass divider matching 7-slot dock dividers
        strokePaint.setShader(null);
        strokePaint.setColor(0x26FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.05f * sc));
        canvas.drawLine(sx + railW, sy + Math.max(1f, 1.3f * sc), sx + railW, sy + sh - Math.max(1f, 1.3f * sc), strokePaint);

        // 5. Right Pane Inner Header (// Settings + Italic Subtitle + Header Divider)
        setRect(rTmp3, 456); // Rust exact settings_content_rect
        float contentLeft = rTmp3.left;
        float contentRight = rTmp3.right;
        float hdrTop = sy + Math.max(8f, sh * 0.017f);
        float hdrH = Math.max(34f, sh * 0.072f);
        float hdrCy = hdrTop + hdrH * 0.46f;
        float divY = hdrTop + hdrH + sh * 0.002f;

        float slashH = Math.max(15f, hdrH * 0.48f);
        float slashW = Math.max(3.2f, slashH * 0.21f);
        float slashGap = Math.max(2f, slashW * 0.58f);
        drawSlantedSlashes(canvas, contentLeft, hdrCy, slashH, slashW, slashGap);

        float titleX = contentLeft + slashW * 2f + slashGap + slashH * 0.30f + Math.max(8f, hdrH * 0.18f);
        String hdrTitle = (activeTab == 0) ? "Settings"
                : (activeTab == 3 ? "Navigation Setting" : SETTINGS_TAB_LABELS[activeTab]);
        String hdrSub = SETTINGS_TAB_SUBTITLES[activeTab];

        textPaint.setTypeface(tfBoldItalic);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFF7FAFF);
        float titleSz = Math.max(18f, Math.min(hdrH * 0.66f, 38f * sc));
        textPaint.setTextSize(titleSz);
        textPaint.getFontMetrics(fmTmp);
        float titleBaseY = hdrCy - (fmTmp.ascent + fmTmp.descent) * 0.5f;
        canvas.drawText(hdrTitle, titleX, titleBaseY, textPaint);
        float titleW = textPaint.measureText(hdrTitle);

        float subX = titleX + titleW + Math.max(12f, hdrH * 0.28f);
        float resetReserve = (contentRight - contentLeft) * 0.20f;
        float subAvail = (contentRight - resetReserve) - subX;
        if (subAvail > 60f) {
            textPaint.setTypeface(tfItalic);
            textPaint.setColor(0xFF8B98AB);
            textPaint.setTextSize(Math.max(11f, Math.min(hdrH * 0.31f, 18f * sc)));
            CharSequence ellSub = TextUtils.ellipsize(hdrSub, textPaint, subAvail, TextUtils.TruncateAt.END);
            canvas.drawText(ellSub, 0, ellSub.length(), subX, titleBaseY - titleSz * 0.06f, textPaint);
        }
        textPaint.setTypeface(tfRegular);

        // Subtle luminous horizontal header divider
        rTmp4.set(contentLeft, divY, contentRight, divY + Math.max(1f, 1.2f * sc));
        applyUnitShader(settingsHeaderDivGrad, rTmp4);
        canvas.drawRect(rTmp4, fillPaint);
        fillPaint.setShader(null);

        // 6. Fixed Chrome Items: 8 Left Category Tabs (400..407) & Top-Right Close Pill (313)
        for (int i = 0; i < settingsItemCount; i++) {
            int id = Math.round(settingsItems[i * 5]);
            rTmp2.set(
                    settingsItems[i * 5 + 1],
                    settingsItems[i * 5 + 2],
                    settingsItems[i * 5 + 1] + settingsItems[i * 5 + 3],
                    settingsItems[i * 5 + 2] + settingsItems[i * 5 + 4]);
            if (id >= 400 && id < 408) {
                drawSettingsTabItem(canvas, rTmp2, id - 400, (id - 400) == activeTab);
            } else if (id == 313) {
                drawCloseSettingsPill(canvas, rTmp2);
            }
        }

        // 7. Scrollable Active Category Content Pane
        setRect(rTmp, 456);
        canvas.save();
        canvas.clipRect(rTmp.left - 4f, rTmp.top - 4f, rTmp.right + 4f, rTmp.bottom + 4f);
        canvas.translate(0f, -fState[1]);
        drawSettingsTabContent(canvas, rTmp, activeTab);
        canvas.restore();

        // 8. Factory Reset Confirmation Dialog (when Reset All is tapped in System tab)
        if (resetConfirm) {
            setRect(rTmp, 52);
            drawResetConfirmDialog(canvas, rTmp, shellRad);
        }
    }

    private void drawSettingsTabItem(Canvas c, RectF r, int tabIdx, boolean active) {
        float rad = Math.max(9f * sc, r.height() * 0.18f);
        if (active) {
            // Soft outer blue glow + rich sapphire active pill + bright cyan-blue border
            strokePaint.setShader(null);
            strokePaint.setColor(0x300A8CFF);
            strokePaint.setStrokeWidth(Math.max(4f, 6f * sc));
            c.drawRoundRect(r, rad, rad, strokePaint);

            applyUnitShader(settingsActiveTabGrad, r);
            c.drawRoundRect(r, rad, rad, fillPaint);
            fillPaint.setShader(null);

            strokePaint.setColor(0xEA4EBEFF);
            strokePaint.setStrokeWidth(Math.max(1.3f, 1.6f * sc));
            c.drawRoundRect(r, rad, rad, strokePaint);

            // Subtle top inner glass specular gleam
            strokePaint.setColor(0x66AFEBFF);
            strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
            c.drawLine(r.left + rad * 0.7f, r.top + 1.2f, r.right - rad * 0.7f, r.top + 1.2f, strokePaint);
        }

        float iconSz = Math.max(16f, Math.min(r.height() * 0.39f, r.width() * 0.16f));
        float iconCx = r.left + Math.max(14f, r.width() * 0.145f) + iconSz * 0.35f;
        float cy = r.centerY();
        drawSettingsTabIcon(c, tabIdx, iconCx, cy, iconSz, active ? 0xFFFFFFFF : 0xE6E0E8F4);

        float chevSpace = active ? Math.max(18f, r.width() * 0.14f) : Math.max(8f, r.width() * 0.05f);
        boolean showTabUpdateDot = (tabIdx == 6) && (iState[58] == 3 || iState[58] == 4 || iState[58] == 5);
        if (active) {
            drawChevronRight(c, r.right - Math.max(14f, r.width() * 0.095f), cy,
                    Math.max(5.5f, r.height() * 0.115f), 0xFF6CD0FF, Math.max(1.8f, 2.2f * sc));
        }
        if (showTabUpdateDot) {
            float udR = Math.max(4.0f * sc, r.height() * 0.085f);
            float udCx = active
                    ? (r.right - Math.max(14f, r.width() * 0.095f) - udR * 3.0f)
                    : (r.right - Math.max(14f, r.width() * 0.095f));
            fillPaint.setShader(null);
            fillPaint.setColor(0xFFFF8400);
            c.drawCircle(udCx, cy, udR, fillPaint);
            chevSpace += udR * 2.8f;
        }

        float txtLeft = iconCx + iconSz * 0.55f + Math.max(10f, r.width() * 0.065f);
        float txtAvail = Math.max(30f, r.right - chevSpace - txtLeft);
        textPaint.setTypeface(active ? tfBold : tfRegular);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(active ? 0xFFFFFFFF : 0xE0DDE5F0);
        float txtSz = Math.max(12f, Math.min(r.height() * 0.275f, 21f * sc));
        textPaint.setTextSize(txtSz);
        CharSequence ell = TextUtils.ellipsize(SETTINGS_TAB_LABELS[tabIdx], textPaint, txtAvail, TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ell.toString(), txtLeft, cy);
        textPaint.setTypeface(tfRegular);
    }

    private void drawSettingsTabIcon(Canvas c, int tabIdx, float cx, float cy, float sz, int color) {
        float r = sz * 0.48f;
        float sw = Math.max(1.5f, sz * 0.082f);
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(sw);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        fillPaint.setShader(null);
        fillPaint.setColor(color);

        switch (tabIdx) {
            case 0: { // General: 8-tooth gear outline
                c.drawCircle(cx, cy, r * 0.42f, strokePaint);
                c.drawCircle(cx, cy, r * 0.78f, strokePaint);
                for (int k = 0; k < 8; k++) {
                    double ang = k * Math.PI * 0.25;
                    float cos = (float) Math.cos(ang);
                    float sin = (float) Math.sin(ang);
                    c.drawLine(cx + cos * r * 0.78f, cy + sin * r * 0.78f,
                            cx + cos * r * 1.06f, cy + sin * r * 1.06f, strokePaint);
                }
                break;
            }
            case 1: { // Display: Monitor outline + stand
                rTmp4.set(cx - r * 0.96f, cy - r * 0.76f, cx + r * 0.96f, cy + r * 0.42f);
                c.drawRoundRect(rTmp4, r * 0.18f, r * 0.18f, strokePaint);
                c.drawLine(cx, cy + r * 0.42f, cx, cy + r * 0.80f, strokePaint);
                c.drawLine(cx - r * 0.44f, cy + r * 0.80f, cx + r * 0.44f, cy + r * 0.80f, strokePaint);
                break;
            }
            case 2: { // Audio: Speaker cone + 2 waves
                pathTmp.reset();
                pathTmp.moveTo(cx - r * 0.86f, cy - r * 0.30f);
                pathTmp.lineTo(cx - r * 0.38f, cy - r * 0.30f);
                pathTmp.lineTo(cx + r * 0.16f, cy - r * 0.78f);
                pathTmp.lineTo(cx + r * 0.16f, cy + r * 0.78f);
                pathTmp.lineTo(cx - r * 0.38f, cy + r * 0.30f);
                pathTmp.lineTo(cx - r * 0.86f, cy + r * 0.30f);
                pathTmp.close();
                c.drawPath(pathTmp, strokePaint);
                rTmp4.set(cx - r * 0.08f, cy - r * 0.44f, cx + r * 0.62f, cy + r * 0.44f);
                c.drawArc(rTmp4, -48f, 96f, false, strokePaint);
                rTmp4.set(cx - r * 0.20f, cy - r * 0.76f, cx + r * 0.96f, cy + r * 0.76f);
                c.drawArc(rTmp4, -52f, 104f, false, strokePaint);
                break;
            }
            case 3: { // Navigation: Crisp automotive GPS directional chevron arrow
                pathTmp.reset();
                pathTmp.moveTo(cx, cy - r * 0.94f);
                pathTmp.lineTo(cx + r * 0.78f, cy + r * 0.84f);
                pathTmp.lineTo(cx, cy + r * 0.36f);
                pathTmp.lineTo(cx - r * 0.78f, cy + r * 0.84f);
                pathTmp.close();
                c.drawPath(pathTmp, strokePaint);
                break;
            }
            case 4: { // Bluetooth: Circle outline with bold "BT" inside
                c.drawCircle(cx, cy, r * 0.96f, strokePaint);
                textPaint.setTypeface(tfBold);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(color);
                textPaint.setTextSize(sz * 0.42f);
                canvasDrawCenteredText(c, "BT", cx, cy);
                textPaint.setTypeface(tfRegular);
                break;
            }
            case 5: { // Car: Front car silhouette with roof, body, headlights, wheels
                pathTmp.reset();
                pathTmp.moveTo(cx - r * 0.72f, cy - r * 0.06f);
                pathTmp.lineTo(cx - r * 0.48f, cy - r * 0.66f);
                pathTmp.lineTo(cx + r * 0.48f, cy - r * 0.66f);
                pathTmp.lineTo(cx + r * 0.72f, cy - r * 0.06f);
                c.drawPath(pathTmp, strokePaint);
                rTmp4.set(cx - r * 0.92f, cy - r * 0.10f, cx + r * 0.92f, cy + r * 0.56f);
                c.drawRoundRect(rTmp4, r * 0.22f, r * 0.22f, fillPaint);
                fillPaint.setColor(0x9E050B18);
                c.drawCircle(cx - r * 0.52f, cy + r * 0.22f, r * 0.16f, fillPaint);
                c.drawCircle(cx + r * 0.52f, cy + r * 0.22f, r * 0.16f, fillPaint);
                fillPaint.setColor(color);
                rTmp4.set(cx - r * 0.78f, cy + r * 0.52f, cx - r * 0.42f, cy + r * 0.84f);
                c.drawRoundRect(rTmp4, r * 0.08f, r * 0.08f, fillPaint);
                rTmp4.set(cx + r * 0.42f, cy + r * 0.52f, cx + r * 0.78f, cy + r * 0.84f);
                c.drawRoundRect(rTmp4, r * 0.08f, r * 0.08f, fillPaint);
                break;
            }
            case 6: { // System: CPU chip with inner square + 12 pins
                rTmp4.set(cx - r * 0.56f, cy - r * 0.56f, cx + r * 0.56f, cy + r * 0.56f);
                c.drawRoundRect(rTmp4, r * 0.14f, r * 0.14f, strokePaint);
                rTmp4.set(cx - r * 0.24f, cy - r * 0.24f, cx + r * 0.24f, cy + r * 0.24f);
                c.drawRoundRect(rTmp4, r * 0.06f, r * 0.06f, fillPaint);
                for (int p = -1; p <= 1; p++) {
                    float off = p * r * 0.34f;
                    c.drawLine(cx + off, cy - r * 0.92f, cx + off, cy - r * 0.56f, strokePaint);
                    c.drawLine(cx + off, cy + r * 0.56f, cx + off, cy + r * 0.92f, strokePaint);
                    c.drawLine(cx - r * 0.92f, cy + off, cx - r * 0.56f, cy + off, strokePaint);
                    c.drawLine(cx + r * 0.56f, cy + off, cx + r * 0.92f, cy + off, strokePaint);
                }
                break;
            }
            default: { // About: Info (i) circle
                c.drawCircle(cx, cy, r * 0.94f, strokePaint);
                c.drawCircle(cx, cy - r * 0.38f, Math.max(1.3f, sw * 0.65f), fillPaint);
                c.drawLine(cx, cy - r * 0.06f, cx, cy + r * 0.48f, strokePaint);
                break;
            }
        }
    }

    private void drawCloseSettingsPill(Canvas c, RectF r) {
        float rad = r.height() * 0.5f;
        applyUnitShader(settingsResetBtnGrad, r);
        c.drawRoundRect(r, rad, rad, fillPaint);
        fillPaint.setShader(null);

        strokePaint.setShader(null);
        strokePaint.setColor(0x4AFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.1f, 1.25f * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);

        String lbl = "Close";
        float txtSz = Math.max(11.5f, Math.min(r.height() * 0.42f, 19f * sc));
        textPaint.setTypeface(tfBold);
        textPaint.setTextSize(txtSz);
        float lblW = textPaint.measureText(lbl);
        float xr = r.height() * 0.16f;
        float gap = Math.max(7f, r.height() * 0.22f);
        float totalW = xr * 2f + gap + lblW;
        float startX = r.centerX() - totalW * 0.5f;

        float xcx = startX + xr;
        float xcy = r.centerY();
        strokePaint.setColor(0xE8F0F6FC);
        strokePaint.setStrokeWidth(Math.max(1.9f, r.height() * 0.058f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(xcx - xr, xcy - xr, xcx + xr, xcy + xr, strokePaint);
        c.drawLine(xcx + xr, xcy - xr, xcx - xr, xcy + xr, strokePaint);

        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFEFF5FC);
        canvasDrawCenteredText(c, lbl, startX + xr * 2f + gap, xcy);
        textPaint.setTypeface(tfRegular);
    }

    private void drawResetConfirmDialog(Canvas c, RectF shell, float shellRad) {
        // Smooth anti-aliased dark translucent scrim covering the Settings shell
        fillPaint.setShader(null);
        fillPaint.setColor(0xBC04060C);
        c.drawRoundRect(shell, shellRad, shellRad, fillPaint);

        // Exact 1:1 mirror of Rust reset_dialog_rect() stored in locals (immune to helper rTmp4 reuse)
        float maxW = Math.max(240f, shell.width() - 28f);
        float maxH = Math.max(180f, shell.height() - 28f);
        float dh = Math.min(maxH, Math.max(210f, shell.height() * 0.52f));
        float dw = Math.min(maxW, Math.max(320f, Math.min(shell.width() * 0.58f, dh * 1.82f)));
        float dl = shell.centerX() - dw * 0.5f;
        float dt = shell.centerY() - dh * 0.5f;
        float dCx = dl + dw * 0.5f;
        float dBot = dt + dh;
        float dRad = Math.max(16f, dh * 0.085f);

        rTmp4.set(dl, dt, dl + dw, dBot);
        fillPaint.setShader(null);
        fillPaint.setColor(0xF20B0F18);
        c.drawRoundRect(rTmp4, dRad, dRad, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0x78EF5350);
        strokePaint.setStrokeWidth(Math.max(1.3f, 1.5f * sc));
        c.drawRoundRect(rTmp4, dRad, dRad, strokePaint);
        // Subtle inner top specular rim matching DriveOS smoked glass
        strokePaint.setColor(0x2AFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.0f, 1.1f * sc));
        c.drawLine(dl + dRad * 0.85f, dt + 1.2f, dl + dw - dRad * 0.85f, dt + 1.2f, strokePaint);

        // Top warning/reset emblem (note: drawRefreshCircleIcon mutates rTmp4, so use dCx/dBot below)
        float iconR = Math.max(17f, dh * 0.095f);
        float iconCy = dt + dh * 0.195f;
        fillPaint.setShader(null);
        fillPaint.setColor(0x2AEF5350);
        c.drawCircle(dCx, iconCy, iconR, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0x88EF5350);
        strokePaint.setStrokeWidth(Math.max(1.1f, 1.25f * sc));
        c.drawCircle(dCx, iconCy, iconR, strokePaint);
        drawRefreshCircleIcon(c, dCx, iconCy, iconR * 0.48f, 0xFFFF6E7E, Math.max(2.0f, iconR * 0.12f));

        // Bold title (auto-fitted cleanly inside dialog padding, 0 allocs)
        float padX = Math.max(16f, dw * 0.065f);
        float maxMsgW = Math.max(80f, dw - padX * 2f);
        final String title = "Reset All Settings?";
        float titleSz = Math.max(16f, Math.min(dh * 0.095f, 30f * sc));
        textPaint.setTypeface(tfBold);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(titleSz);
        while (titleSz > 12f && textPaint.measureText(title) > maxMsgW) {
            titleSz -= 0.5f;
            textPaint.setTextSize(titleSz);
        }
        canvasDrawCenteredText(c, title, dCx, dt + dh * 0.395f);

        // Clear 2-line factory-reset description (auto-fitted, never truncates or collides with buttons)
        final String line1 = "Restore wallpaper, theme, dock, EQ, automation, clock,";
        final String line2 = "temp & volume settings back to factory defaults?";
        float msgSz = Math.max(11.5f, Math.min(dh * 0.055f, 18.5f * sc));
        textPaint.setTypeface(tfRegular);
        textPaint.setColor(0xFFC2CEDE);
        textPaint.setTextSize(msgSz);
        while (msgSz > 10f && (textPaint.measureText(line1) > maxMsgW || textPaint.measureText(line2) > maxMsgW)) {
            msgSz -= 0.5f;
            textPaint.setTextSize(msgSz);
        }
        canvasDrawCenteredText(c, line1, dCx, dt + dh * 0.515f);
        canvasDrawCenteredText(c, line2, dCx, dt + dh * 0.595f);

        // Exact 1:1 mirror of Rust reset_dialog_buttons() anchored to dBot
        float padB = Math.max(14f, dh * 0.088f);
        float gap = Math.max(12f, dw * 0.045f);
        float btnH = Math.min(dh * 0.23f, Math.max(38f, dh * 0.195f));
        float btnW = Math.max(80f, (dw - padX * 2f - gap) * 0.5f);
        float btnY = dBot - padB - btnH;
        float btnRad = btnH * 0.5f;

        // Cancel button (left)
        rTmp3.set(dl + padX, btnY, dl + padX + btnW, btnY + btnH);
        applyUnitShader(settingsResetBtnGrad, rTmp3);
        c.drawRoundRect(rTmp3, btnRad, btnRad, fillPaint);
        fillPaint.setShader(null);
        strokePaint.setShader(null);
        strokePaint.setColor(0x48FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
        c.drawRoundRect(rTmp3, btnRad, btnRad, strokePaint);
        textPaint.setTypeface(tfBold);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(Math.max(13f, Math.min(btnH * 0.38f, 20f * sc)));
        textPaint.setColor(0xFFEFF5FC);
        canvasDrawCenteredText(c, "Cancel", rTmp3.centerX(), rTmp3.centerY());

        // Reset button (right, crimson factory-reset accent)
        rTmp3.set(dl + padX + btnW + gap, btnY, dl + padX + btnW * 2f + gap, btnY + btnH);
        applyUnitShader(settingsResetConfirmGrad, rTmp3);
        c.drawRoundRect(rTmp3, btnRad, btnRad, fillPaint);
        fillPaint.setShader(null);
        strokePaint.setColor(0xDDFF5A6E);
        strokePaint.setStrokeWidth(Math.max(1.2f, 1.4f * sc));
        c.drawRoundRect(rTmp3, btnRad, btnRad, strokePaint);
        textPaint.setColor(0xFFFFFFFF);
        canvasDrawCenteredText(c, "Reset", rTmp3.centerX(), rTmp3.centerY());
        textPaint.setTypeface(tfRegular);
    }

    private void drawRefreshCircleIcon(Canvas c, float cx, float cy, float r, int color, float sw) {
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(sw);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        rTmp4.set(cx - r, cy - r, cx + r, cy + r);
        c.drawArc(rTmp4, -38f, 305f, false, strokePaint);
        // Crisp arrowhead at top-right of open circle
        float ax = cx + r * 0.78f;
        float ay = cy - r * 0.62f;
        pathTmp.reset();
        pathTmp.moveTo(ax, ay - r * 0.44f);
        pathTmp.lineTo(ax, ay + r * 0.04f);
        pathTmp.lineTo(ax - r * 0.48f, ay + r * 0.04f);
        c.drawPath(pathTmp, strokePaint);
    }

    private void drawSettingsSectionHeader(Canvas c, float x, float baseY, float fontSz, String title) {
        float slashH = fontSz * 0.84f;
        float slashW = Math.max(2.6f, slashH * 0.22f);
        float slashGap = Math.max(1.8f, slashW * 0.62f);
        float cy = baseY - fontSz * 0.34f;
        drawSlantedSlashes(c, x, cy, slashH, slashW, slashGap);

        float tx = x + slashW * 2f + slashGap + slashH * 0.30f + Math.max(6f, fontSz * 0.36f);
        textPaint.setTypeface(tfBoldItalic);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFEEF4FC);
        textPaint.setTextSize(fontSz);
        c.drawText(title, tx, baseY, textPaint);
        textPaint.setTypeface(tfRegular);
    }

    private void drawSettingsTabContent(Canvas canvas, RectF content, int activeTab) {
        int bgMode = iState[5];
        int solidColor = iState[6];
        float ch = Math.max(240f, content.height());
        float secFontSz = Math.max(12f, Math.min(ch * 0.0285f, 20f * sc));
        float secBaseOff = Math.max(6f, ch * 0.015f);

        if (activeTab == 7) {
            drawAboutHeroCard(canvas, content);
        } else if (EditionConfig.IS_CAR_STEREO && activeTab == 4) {
            drawBtDiagnosticsCard(canvas, content);
        }

        for (int i = 0; i < settingsItemCount; i++) {
            int id = Math.round(settingsItems[i * 5]);
            if ((id >= 400 && id < 408) || id == 313) continue;

            rTmp2.set(
                    settingsItems[i * 5 + 1],
                    settingsItems[i * 5 + 2],
                    settingsItems[i * 5 + 1] + settingsItems[i * 5 + 3],
                    settingsItems[i * 5 + 2] + settingsItems[i * 5 + 4]);

            // Section headings positioned accurately above first card of each section
            if (activeTab == 0) {
                if (id == 100) {
                    float hdr1Cy = (content.top + rTmp2.top - Math.max(5f, ch * 0.012f)) * 0.5f;
                    drawSettingsSectionHeader(canvas, content.left, hdr1Cy + secFontSz * 0.34f, secFontSz, "Appearance & Wallpaper");
                } else if (id == 200) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "Automation & Apps");
                }
            } else if (activeTab == 1) {
                if (id == 100) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "Appearance & Wallpaper");
                } else if (id == 220) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "Home Right Widget");
                } else if (id == 210) {
                    float hdrBaseY = rTmp2.top - secBaseOff;
                    drawSettingsSectionHeader(canvas, content.left, hdrBaseY, secFontSz, "Live Wallpaper (Video)");
                    // Right-aligned Hardware Status Info pill (RAM Profile + Max HW Decode resolution)
                    String ramBadge = (strSnap[37] != null && !strSnap[37].isEmpty())
                            ? strSnap[37]
                            : (iState[70] == 1 ? "Low-RAM | Max HW: 720p" : "Standard | Max HW: 4K");
                    float badgeH = Math.max(17f, secFontSz * 1.24f);
                    textPaint.setTypeface(tfBold);
                    textPaint.setTextSize(Math.max(9.2f, secFontSz * 0.76f));
                    float badgeW = Math.min(content.width() * 0.58f, textPaint.measureText(ramBadge) + badgeH * 1.05f);
                    float badgeCy = hdrBaseY - secFontSz * 0.32f;
                    rTmp3.set(content.right - badgeW, badgeCy - badgeH * 0.5f, content.right, badgeCy + badgeH * 0.5f);
                    fillPaint.setShader(null);
                    fillPaint.setColor(iState[70] == 1 ? 0x38FFA726 : 0x3238B6FF);
                    canvas.drawRoundRect(rTmp3, badgeH * 0.5f, badgeH * 0.5f, fillPaint);
                    strokePaint.setShader(null);
                    strokePaint.setColor(iState[70] == 1 ? 0x88FFB74D : 0x7A56CCFF);
                    strokePaint.setStrokeWidth(Math.max(0.9f, 1.0f * sc));
                    canvas.drawRoundRect(rTmp3, badgeH * 0.5f, badgeH * 0.5f, strokePaint);
                    textPaint.setTextAlign(Paint.Align.CENTER);
                    textPaint.setColor(iState[70] == 1 ? 0xFFFFE0A3 : 0xFFC8ECFF);
                    CharSequence ellRam = TextUtils.ellipsize(ramBadge, textPaint, badgeW - badgeH * 0.55f, TextUtils.TruncateAt.END);
                    canvasDrawCenteredText(canvas, ellRam.toString(), rTmp3.centerX(), rTmp3.centerY());
                    textPaint.setTypeface(tfRegular);
                } else if (id == 300) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "Display & System");
                }
            } else if (activeTab == 2) {
                if (id == 207) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "DSP & Equalizer");
                } else if (id == 208) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "Detected Hardware / System DSP");
                } else if (id == 205 || id == 306) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz,
                            (id == 205) ? "Universal Over-Volume Boost" : "Android Sound Settings");
                }
            } else if (activeTab == 3) {
                if (id == 230) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "Route Options");
                } else if (id == 236) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "Map Display & Navigation Arrow");
                } else if (id == 202) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "GPS & External Map App");
                }
            } else if (activeTab == 4 && id == 309) {
                drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "Bluetooth, Phone & Wi-Fi");
            } else if (activeTab == 5) {
                if (id == 200) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "Driving Automation & Phone");
                } else if (id == 300) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "Cockpit Dock & Launcher");
                }
            } else if (activeTab == 6) {
                if (id == 308) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "GitHub Over-The-Air Update");
                } else if (id == 304) {
                    drawSettingsSectionHeader(canvas, content.left, rTmp2.top - secBaseOff, secFontSz, "Permissions & System");
                }
            }

            if (id >= 100 && id <= 105) {
                drawBgThemeTile(canvas, rTmp2, id, bgMode);
            } else if (id >= 120 && id < 126) {
                drawTintSwatchChip(canvas, rTmp2, id - 120, bgMode, solidColor);
            } else {
                drawSettingsActionButton(canvas, rTmp2, id, activeTab);
            }
        }
    }

    private void drawBtDiagnosticsCard(Canvas c, RectF content) {
        float h = content.height();
        float cardL = content.left;
        float cardT = content.top + h * 0.440f;
        float cardR = content.right;
        float cardB = content.bottom;
        float cardH = cardB - cardT;
        if (cardH < 90f) return;

        rTmp4.set(cardL, cardT, cardR, cardB);
        float rad = Math.max(10f * sc, cardH * 0.055f);
        applyUnitShader(settingsCardGrad, rTmp4);
        c.drawRoundRect(rTmp4, rad, rad, fillPaint);
        fillPaint.setShader(null);
        strokePaint.setShader(null);
        strokePaint.setColor(0x4638B6FF);
        strokePaint.setStrokeWidth(Math.max(1.0f, 1.15f * sc));
        c.drawRoundRect(rTmp4, rad, rad, strokePaint);

        float padX = Math.max(12f, content.width() * 0.018f);
        float padT = Math.max(8f, cardH * 0.060f);
        float hdrSz = Math.max(11.5f, Math.min(cardH * 0.068f, 16f * sc));
        textPaint.setTypeface(tfBold);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFF70D6FF);
        textPaint.setTextSize(hdrSz);
        textPaint.getFontMetrics(fmTmp);
        float hdrY = cardT + padT - fmTmp.ascent;
        c.drawText("BT Diagnostics (Live Head-Unit Probe)", cardL + padX, hdrY, textPaint);

        String[] lines = bridge.getCarBtDiagLines();
        if (lines == null || lines.length == 0) {
            textPaint.setTypeface(tfRegular);
            return;
        }
        float bodyTop = hdrY + fmTmp.descent + Math.max(4f, cardH * 0.025f);
        float bodyAvailH = Math.max(40f, cardB - bodyTop - Math.max(6f, cardH * 0.035f));
        float rowStep = bodyAvailH / Math.max(1, lines.length);
        float baseLineSz = Math.max(9.0f, Math.min(rowStep * 0.64f, 13.5f * sc));
        float maxW = Math.max(80f, (cardR - cardL) - padX * 2f);

        c.save();
        c.clipRect(cardL + padX * 0.5f, bodyTop - 2f, cardR - padX * 0.5f, cardB - 2f);
        textPaint.setTypeface(tfRegular);
        textPaint.setTextAlign(Paint.Align.LEFT);
        for (int i = 0; i < lines.length; i++) {
            String ln = lines[i];
            if (ln == null || ln.isEmpty()) continue;
            float sz = baseLineSz;
            textPaint.setTextSize(sz);
            while (sz > 8.2f && textPaint.measureText(ln) > maxW) {
                sz -= 0.4f;
                textPaint.setTextSize(sz);
            }
            textPaint.setColor((i % 2 == 0) ? 0xFFE6F0FA : 0xFFB8CCE2);
            canvasDrawCenteredText(c, ln, cardL + padX, bodyTop + rowStep * (i + 0.5f));
        }
        c.restore();
    }

    private void drawAboutHeroCard(Canvas c, RectF content) {
        float h = content.height();
        float cardL = content.left;
        float cardT = content.top + h * 0.025f;
        float cardR = content.right;
        float cardB = content.bottom - h * 0.158f;
        float cardW = Math.max(160f, cardR - cardL);
        float cardH = Math.max(160f, cardB - cardT);
        float cx = cardL + cardW * 0.5f;
        float maxTxtW = Math.max(80f, cardW - Math.max(28f, cardW * 0.08f));

        rTmp4.set(cardL, cardT, cardR, cardB);
        float rad = Math.max(12f * sc, cardH * 0.045f);
        applyUnitShader(settingsCardGrad, rTmp4);
        c.drawRoundRect(rTmp4, rad, rad, fillPaint);
        fillPaint.setShader(null);
        strokePaint.setShader(null);
        strokePaint.setColor(0x36FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
        c.drawRoundRect(rTmp4, rad, rad, strokePaint);

        float curY = cardT + cardH * 0.068f;
        if (brandLogoBitmap != null && !brandLogoBitmap.isRecycled()) {
            float logoH = Math.min(cardH * 0.225f, 88f * sc);
            float logoW = logoH * ((float) brandLogoBitmap.getWidth() / Math.max(1, brandLogoBitmap.getHeight()));
            rTmp3.set(cx - logoW * 0.5f, curY, cx + logoW * 0.5f, curY + logoH);
            c.drawBitmap(brandLogoBitmap, null, rTmp3, bmpPaint);
            curY = rTmp3.bottom + cardH * 0.042f;
        } else {
            curY += cardH * 0.14f;
        }

        // Edition + Installed Version pill badge
        otaSb.setLength(0);
        otaSb.append(EditionConfig.EDITION_BADGE_PREFIX);
        if (strSnap[32] != null && !strSnap[32].isEmpty()) {
            otaSb.append(strSnap[32]);
        } else {
            otaSb.append("beta gmap 18");
        }
        boolean hasDsp = (iState[65] == 1 && strSnap[35] != null && !strSnap[35].isEmpty());
        float bh = Math.max(26f, cardH * (hasDsp ? 0.096f : 0.105f));
        textPaint.setTypeface(tfBold);
        textPaint.setTextSize(bh * 0.52f);
        float bw = Math.max(bh * 4.8f, textPaint.measureText(otaSb, 0, otaSb.length()) + bh * 1.1f);
        rTmp3.set(cx - bw * 0.5f, curY, cx + bw * 0.5f, curY + bh);
        applyUnitShader(settingsBlueBadgeBrightGrad, rTmp3);
        c.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, fillPaint);
        fillPaint.setShader(null);
        strokePaint.setColor(0xA670C4FF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
        c.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, strokePaint);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.getFontMetrics(fmTmp);
        float vBaseY = rTmp3.centerY() - (fmTmp.ascent + fmTmp.descent) * 0.5f;
        c.drawText(otaSb, 0, otaSb.length(), rTmp3.centerX(), vBaseY, textPaint);

        // Feature summary line (auto-fitted, 0 allocs)
        final String tagLine = "Rust Native Core Engine · 13-Band Graphic EQ · GitHub OTA";
        curY = rTmp3.bottom + cardH * (hasDsp ? 0.068f : 0.082f);
        float tagSz = Math.max(12.5f, Math.min(cardH * 0.050f, 20f * sc));
        textPaint.setTypeface(tfRegular);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(0xFFD8E4F2);
        textPaint.setTextSize(tagSz);
        while (tagSz > 10f && textPaint.measureText(tagLine) > maxTxtW) {
            tagSz -= 0.5f;
            textPaint.setTextSize(tagSz);
        }
        canvasDrawCenteredText(c, tagLine, cx, curY);

        // Edition + Android OS environment line (built into otaSb for 0 per-frame allocs)
        curY += cardH * (hasDsp ? 0.070f : 0.084f);
        otaSb.setLength(0);
        otaSb.append(EditionConfig.IS_CAR_STEREO
                ? "Android Car Stereo Head Unit Edition"
                : "Standard Android Edition (Over-Volume Ready)");
        otaSb.append("  ·  Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(')');
        float envSz = Math.max(11.5f, Math.min(cardH * 0.043f, 17f * sc));
        textPaint.setColor(0xFF8AA0BC);
        textPaint.setTextSize(envSz);
        while (envSz > 9.5f && textPaint.measureText(otaSb, 0, otaSb.length()) > maxTxtW) {
            envSz -= 0.5f;
            textPaint.setTextSize(envSz);
        }
        textPaint.getFontMetrics(fmTmp);
        float envBaseY = curY - (fmTmp.ascent + fmTmp.descent) * 0.5f;
        c.drawText(otaSb, 0, otaSb.length(), cx, envBaseY, textPaint);

        // Strictly conditional Audio DSP info row: shown ONLY when a real hardware/system DSP is detected!
        if (hasDsp) {
            curY += cardH * 0.072f;
            otaSb.setLength(0);
            otaSb.append("Audio DSP: ").append(strSnap[35]);
            otaSb.append(iState[64] == 1 ? "  ·  Built-in EQ ON" : "  ·  Native Passthrough");
            float dspSz = Math.max(11.5f, Math.min(cardH * 0.043f, 17f * sc));
            textPaint.setTypeface(tfBold);
            textPaint.setColor(0xFF6CD6FF);
            textPaint.setTextSize(dspSz);
            while (dspSz > 9.5f && textPaint.measureText(otaSb, 0, otaSb.length()) > maxTxtW) {
                dspSz -= 0.5f;
                textPaint.setTextSize(dspSz);
            }
            textPaint.getFontMetrics(fmTmp);
            float dspBaseY = curY - (fmTmp.ascent + fmTmp.descent) * 0.5f;
            c.drawText(otaSb, 0, otaSb.length(), cx, dspBaseY, textPaint);
            textPaint.setTypeface(tfRegular);
        }

        // Subtle luminous horizontal divider separating system info from Author / Source Credits
        float divY = cardT + cardH * (hasDsp ? 0.728f : 0.700f);
        float divHalfW = cardW * 0.34f;
        rTmp4.set(cx - divHalfW, divY, cx + divHalfW, divY + Math.max(1f, 1.2f * sc));
        applyUnitShader(settingsHeaderDivGrad, rTmp4);
        c.drawRect(rTmp4, fillPaint);
        fillPaint.setShader(null);

        // Creator & Source Code Owner Credits (zero allocations)
        final String creditPrefix = "Created & Maintained by  ";
        final String creditOwner = "aos2458";
        float creditSz = Math.max(12.5f, Math.min(cardH * 0.050f, 19f * sc));
        textPaint.setTextSize(creditSz);
        textPaint.setTypeface(tfRegular);
        float preW = textPaint.measureText(creditPrefix);
        textPaint.setTypeface(tfBold);
        float ownW = textPaint.measureText(creditOwner);
        while (creditSz > 10f && (preW + ownW) > maxTxtW) {
            creditSz -= 0.5f;
            textPaint.setTextSize(creditSz);
            textPaint.setTypeface(tfRegular);
            preW = textPaint.measureText(creditPrefix);
            textPaint.setTypeface(tfBold);
            ownW = textPaint.measureText(creditOwner);
        }
        float creditY = cardT + cardH * 0.785f;
        float creditStartX = cx - (preW + ownW) * 0.5f;
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setTypeface(tfRegular);
        textPaint.setColor(0xFF9DB2CC);
        canvasDrawCenteredText(c, creditPrefix, creditStartX, creditY);
        textPaint.setTypeface(tfBold);
        textPaint.setColor(0xFF70D6FF);
        canvasDrawCenteredText(c, creditOwner, creditStartX + preW, creditY);

        final String creditRepo = "Source Code: github.com/aos2458/launcher-driver-os";
        float repoSz = Math.max(11f, Math.min(cardH * 0.042f, 16f * sc));
        textPaint.setTypeface(tfRegular);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(0xFF8AA4C4);
        textPaint.setTextSize(repoSz);
        while (repoSz > 9.5f && textPaint.measureText(creditRepo) > maxTxtW) {
            repoSz -= 0.5f;
            textPaint.setTextSize(repoSz);
        }
        canvasDrawCenteredText(c, creditRepo, cx, cardT + cardH * 0.882f);
    }

    private void drawBgThemeTile(Canvas c, RectF r, int id, int activeMode) {
        int mode, bmpIdx;
        String label;
        switch (id) {
            case 100: mode = 0; bmpIdx = 0; label = "Pure Black"; break;
            case 101: mode = 1; bmpIdx = 1; label = "Pioneer Glass"; break;
            case 102: mode = 2; bmpIdx = 2; label = "Carbon"; break;
            case 103: mode = 3; bmpIdx = 3; label = "Crimson"; break;
            case 104: mode = 4; bmpIdx = 4; label = "Emerald"; break;
            default:  mode = 7; bmpIdx = 5; label = "Galaxy"; break;
        }
        boolean selected = (activeMode == mode);
        float rad = Math.max(9f * sc, r.height() * 0.11f);

        // Transparent smoked-glass outer tile frame matching Home widgets
        fillPaint.setShader(null);
        fillPaint.setColor(selected ? 0x2A38B6FF : 0x16FFFFFF);
        c.drawRoundRect(r, rad, rad, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(selected ? 0x6A38C4FF : 0x2EFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.0f * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);

        // Upper rounded wallpaper thumbnail artwork (71% of card height)
        float pad = Math.max(3f, r.height() * 0.036f);
        float prevBot = r.top + r.height() * 0.745f;
        rTmp3.set(r.left + pad, r.top + pad, r.right - pad, prevBot);
        float pRad = Math.max(7f * sc, rad * 0.78f);

        if (selected) {
            // Outer neon cyan glow hugging selected thumbnail
            strokePaint.setColor(0x5222D6FF);
            strokePaint.setStrokeWidth(Math.max(4.5f, 6.2f * sc));
            c.drawRoundRect(rTmp3, pRad, pRad, strokePaint);
        }

        Bitmap preview = wpPreviewBmps[bmpIdx];
        if (preview != null && !preview.isRecycled()) {
            c.save();
            pathTmp.reset();
            pathTmp.addRoundRect(rTmp3, pRad, pRad, Path.Direction.CW);
            c.clipPath(pathTmp);
            c.drawBitmap(preview, null, rTmp3, bmpPaint);
            c.restore();
        } else {
            fillPaint.setColor(0xFF040914);
            c.drawRoundRect(rTmp3, pRad, pRad, fillPaint);
        }

        // Crisp luminous cyan border on selected thumbnail, subtle glass rim on unselected
        strokePaint.setColor(selected ? 0xFF7CF2FF : 0x5C728AB0);
        strokePaint.setStrokeWidth(Math.max(1.1f, (selected ? 2.4f : 1.05f) * sc));
        c.drawRoundRect(rTmp3, pRad, pRad, strokePaint);

        // Top-right glowing blue circle checkmark badge on selected wallpaper
        if (selected) {
            float cr = Math.max(7f, rTmp3.height() * 0.145f);
            float cx = rTmp3.right - cr - Math.max(4f, pad * 1.4f);
            float cy = rTmp3.top + cr + Math.max(4f, pad * 1.4f);
            fillPaint.setShader(null);
            fillPaint.setColor(0xFF1D94F2);
            c.drawCircle(cx, cy, cr, fillPaint);
            strokePaint.setColor(0xE6D4F8FF);
            strokePaint.setStrokeWidth(Math.max(1.1f, 1.3f * sc));
            c.drawCircle(cx, cy, cr, strokePaint);
            drawCheckMark(c, cx, cy, cr * 1.15f, 0xFFFFFFFF, Math.max(1.6f, cr * 0.22f));
        }

        // Crisp centered wallpaper title below preview
        textPaint.setTypeface(selected ? tfBold : tfRegular);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(selected ? 0xFFFFFFFF : 0xFFE4EBF5);
        float maxSz = Math.max(10.5f, Math.min(r.height() * 0.145f, r.width() * 0.115f));
        textPaint.setTextSize(maxSz);
        CharSequence ell = TextUtils.ellipsize(label, textPaint, Math.max(24f, r.width() - pad * 2f), TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ell.toString(), r.centerX(), (prevBot + r.bottom) * 0.5f);
        textPaint.setTypeface(tfRegular);
    }

    private void drawTintSwatchChip(Canvas c, RectF r, int swIdx, int bgMode, int solidColor) {
        int cVal = SOLID_SWATCHES[swIdx];
        boolean sel = (bgMode == 5 && solidColor == cVal) || (bgMode == 0 && swIdx == 0);
        float rad = Math.max(8f * sc, r.height() * 0.26f);

        applyUnitShader(sel ? settingsSwatchSelGrad : settingsCardGrad, r);
        c.drawRoundRect(r, rad, rad, fillPaint);
        fillPaint.setShader(null);

        strokePaint.setShader(null);
        strokePaint.setColor(sel ? 0x9438B6FF : 0x30FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.05f, (sel ? 1.35f : 1.05f) * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);

        // Left swatch circle (checked glowing blue circle when selected; solid dark tint dot otherwise)
        float dotR = r.height() * 0.285f;
        float dotCx = r.left + Math.max(10f, r.height() * 0.30f) + dotR;
        float dotCy = r.centerY();

        if (sel) {
            fillPaint.setColor(0xFF188AE8);
            c.drawCircle(dotCx, dotCy, dotR, fillPaint);
            strokePaint.setColor(0xFF7AE2FF);
            strokePaint.setStrokeWidth(Math.max(1.2f, 1.4f * sc));
            c.drawCircle(dotCx, dotCy, dotR, strokePaint);
            drawCheckMark(c, dotCx, dotCy, dotR * 1.12f, 0xFFFFFFFF, Math.max(1.5f, dotR * 0.22f));
        } else {
            int dotFill;
            int dotRim;
            switch (swIdx) {
                case 1: dotFill = 0xFF0C1732; dotRim = 0xFF485E88; break;
                case 2: dotFill = 0xFF2C313B; dotRim = 0xFF6B7484; break;
                case 3: dotFill = 0xFF48101C; dotRim = 0xFF8A3548; break;
                case 4: dotFill = 0xFF0D3629; dotRim = 0xFF2E7C64; break;
                case 5: dotFill = 0xFF211847; dotRim = 0xFF615096; break;
                default: dotFill = 0xFF000000; dotRim = 0xFF566678; break;
            }
            fillPaint.setColor(dotFill);
            c.drawCircle(dotCx, dotCy, dotR, fillPaint);
            strokePaint.setColor(dotRim);
            strokePaint.setStrokeWidth(Math.max(1.2f, 1.35f * sc));
            c.drawCircle(dotCx, dotCy, dotR, strokePaint);
        }

        float txtLeft = dotCx + dotR + Math.max(7f, r.height() * 0.22f);
        float availW = Math.max(20f, r.right - txtLeft - Math.max(6f, r.height() * 0.16f));
        textPaint.setTypeface(sel ? tfBold : tfRegular);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(sel ? 0xFFFFFFFF : 0xFFDBE3EE);
        float maxSz = Math.max(10.5f, Math.min(r.height() * 0.40f, availW * 0.185f));
        textPaint.setTextSize(maxSz);
        CharSequence ell = TextUtils.ellipsize(SOLID_SWATCH_LABELS[swIdx], textPaint, availW, TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ell.toString(), txtLeft, dotCy);
        textPaint.setTypeface(tfRegular);
    }

    private void drawSettingsActionButton(Canvas c, RectF r, int id, int activeTab) {
        float rad = Math.max(9f * sc, r.height() * 0.22f);
        float padX = Math.max(11f, r.height() * 0.27f);
        float txtSz = Math.max(12f, Math.min(r.height() * 0.315f, 19.5f * sc));
        float iconSz = Math.max(16f, Math.min(r.height() * 0.45f, 28f * sc));

        // 0. Home Right Widget Mode Selector Cards inside Display Tab (220 = BT & Call, 221 = GPS & Trip, 222 = Mini Map)
        if (id == 220 || id == 221 || id == 222) {
            int modeIdx = id - 220;
            boolean sel = (iState[74] == modeIdx);
            applyUnitShader(sel ? settingsSwatchSelGrad : settingsCardGrad, r);
            c.drawRoundRect(r, rad, rad, fillPaint);
            fillPaint.setShader(null);
            strokePaint.setShader(null);
            strokePaint.setColor(sel ? 0xD848C8FF : 0x32FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.1f, (sel ? 1.55f : 1.1f) * sc));
            c.drawRoundRect(r, rad, rad, strokePaint);

            float icx = r.left + padX + iconSz * 0.44f;
            if (modeIdx == 0) drawSettingsTabIcon(c, 4, icx, r.centerY(), iconSz, sel ? 0xFF7CE2FF : 0xFFB8CCE0);
            else if (modeIdx == 1) drawSpeedoIcon(c, icx, r.centerY(), iconSz);
            else drawColorMapPinIcon(c, icx, r.centerY(), iconSz);

            float rightLimit = r.right - padX * 0.75f;
            if (sel) {
                float cr = Math.max(8f, r.height() * 0.21f);
                float checkCx = r.right - padX * 0.72f - cr;
                fillPaint.setShader(null);
                fillPaint.setColor(0xFF188AE8);
                c.drawCircle(checkCx, r.centerY(), cr, fillPaint);
                strokePaint.setColor(0xFF8CE8FF);
                strokePaint.setStrokeWidth(Math.max(1.1f, 1.3f * sc));
                c.drawCircle(checkCx, r.centerY(), cr, strokePaint);
                drawCheckMark(c, checkCx, r.centerY(), cr * 1.12f, 0xFFFFFFFF, Math.max(1.5f, cr * 0.22f));
                rightLimit = checkCx - cr - Math.max(6f, padX * 0.45f);
            }

            String title = (modeIdx == 0) ? "1. BT & Call" : ((modeIdx == 1) ? "2. GPS & Trip" : "3. Mini Map");
            String sub = (modeIdx == 0) ? "Default widget" : ((modeIdx == 1) ? "Speed + Reset" : "Live map + Full");
            float txtLeft = icx + iconSz * 0.52f + Math.max(7f, padX * 0.50f);
            float avail = Math.max(32f, rightLimit - txtLeft);

            textPaint.setTypeface(sel ? tfBold : tfRegular);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(sel ? 0xFFFFFFFF : 0xFFEEF3FA);
            textPaint.setTextSize(Math.max(11f, Math.min(r.height() * 0.30f, avail * 0.16f)));
            CharSequence ellT = TextUtils.ellipsize(title, textPaint, avail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(c, ellT.toString(), txtLeft, r.top + r.height() * 0.36f);

            textPaint.setTypeface(tfRegular);
            textPaint.setColor(sel ? 0xFF9AD8FF : 0xFF8EA2BA);
            textPaint.setTextSize(Math.max(9.5f, Math.min(r.height() * 0.22f, avail * 0.135f)));
            CharSequence ellS = TextUtils.ellipsize(sub, textPaint, avail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(c, ellS.toString(), txtLeft, r.top + r.height() * 0.70f);
            return;
        }

        // 1. Toggle Switch Cards (DSP, Map, EQ, OTA, Live WP, BT Audio BG + Navigation Setting Toggles 230..242)
        if (id == 200 || id == 202 || id == 207 || id == 209 || id == 210 || id == 215
                || id == 230 || id == 231 || id == 232 || id == 235
                || id == 238 || id == 239 || id == 240 || id == 241 || id == 242) {
            boolean on;
            String title;
            switch (id) {
                case 200: on = (iState[15] == 1); title = (activeTab == 0) ? "Auto-Open DSP" : "Auto-Open DSP (Page 2)"; break;
                case 202: on = (iState[16] == 1); title = "Auto-Open Map (Page 3)"; break;
                case 207: on = (iState[64] == 1); title = "Built-in Equalizer"; break;
                case 209: on = (iState[66] == 1); title = "Auto Check Update"; break;
                case 210: on = (iState[67] == 1); title = "Live Wallpaper"; break;
                case 215: on = (iState[73] == 1); title = "BT Audio BG Keep-Alive"; break;
                case 230: on = (iState[78] == 1); title = "Avoid Tolls"; break;
                case 231: on = (iState[79] == 1); title = "Avoid Highways"; break;
                case 232: on = (iState[80] == 1); title = "Avoid Ferries"; break;
                case 235: on = (iState[83] == 1); title = "Auto-Reroute"; break;
                case 238: on = (iState[86] == 1); title = "3D Perspective"; break;
                case 239: on = (iState[87] == 1); title = "Keep North-Up"; break;
                case 240: on = (iState[88] == 1); title = "Speedometer"; break;
                case 241: on = (iState[89] == 1); title = "Live Traffic"; break;
                case 242: on = (iState[90] == 1); title = "Hazard Alerts"; break;
                default:  on = false; title = ""; break;
            }

            applyUnitShader(settingsCardGrad, r);
            c.drawRoundRect(r, rad, rad, fillPaint);
            fillPaint.setShader(null);
            strokePaint.setShader(null);
            strokePaint.setColor(on ? 0x7A4498E8 : 0x32FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.05f, 1.15f * sc));
            c.drawRoundRect(r, rad, rad, strokePaint);

            // Left crisp vector icon
            float icx = r.left + padX + iconSz * 0.45f;
            if (id == 207) drawEqSlidersIcon(c, icx, r.centerY(), iconSz);
            else if (id == 209) drawOtaSyncIcon(c, icx, r.centerY(), iconSz, on ? 0xFF76D4FF : 0xFFA0B2C8);
            else if (id == 210) drawWaveletPulseIcon(c, icx, r.centerY(), iconSz);
            else if (id == 215) drawSettingsTabIcon(c, 4, icx, r.centerY(), iconSz, on ? 0xFF66CCFF : 0xFFA0B2C8);
            else if (id == 200 || id == 240) drawSpeedoIcon(c, icx, r.centerY(), iconSz);
            else if (id == 230) drawAvoidCircleIcon(c, icx, r.centerY(), iconSz, 0, on);
            else if (id == 231) drawAvoidCircleIcon(c, icx, r.centerY(), iconSz, 1, on);
            else if (id == 232) drawAvoidCircleIcon(c, icx, r.centerY(), iconSz, 2, on);
            else if (id == 235) drawRefreshCircleIcon(c, icx, r.centerY(), iconSz * 0.38f, on ? 0xFF76D4FF : 0xFF9CB0C8, Math.max(1.7f, iconSz * 0.095f));
            else if (id == 238) draw3dRoadIcon(c, icx, r.centerY(), iconSz, on);
            else if (id == 239) drawCompassMiniIcon(c, icx, r.centerY(), iconSz);
            else if (id == 241) drawLiveTrafficBarsIcon(c, icx, r.centerY(), iconSz, on);
            else if (id == 242) drawHazardTriangleIcon(c, icx, r.centerY(), iconSz, on);
            else drawMapPinRingIcon(c, icx, r.centerY(), iconSz);

            // Right glowing electric-blue ON / sleek dark OFF pill switch
            float swH = r.height() * 0.50f;
            float swW = swH * 1.94f;
            float swRight = r.right - padX * 0.85f;
            float swLeft = swRight - swW;
            rTmp3.set(swLeft, r.centerY() - swH * 0.5f, swRight, r.centerY() + swH * 0.5f);
            if (on) {
                strokePaint.setColor(0x400A9AFF);
                strokePaint.setStrokeWidth(Math.max(4f, 5.5f * sc));
                c.drawRoundRect(rTmp3, swH * 0.5f, swH * 0.5f, strokePaint);

                applyUnitShader(settingsSwitchOnGrad, rTmp3);
                c.drawRoundRect(rTmp3, swH * 0.5f, swH * 0.5f, fillPaint);
                fillPaint.setShader(null);

                strokePaint.setColor(0xC774DAFF);
                strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
                c.drawRoundRect(rTmp3, swH * 0.5f, swH * 0.5f, strokePaint);
            } else {
                fillPaint.setColor(0xFF1A2232);
                c.drawRoundRect(rTmp3, swH * 0.5f, swH * 0.5f, fillPaint);
                strokePaint.setColor(0x555E7294);
                strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
                c.drawRoundRect(rTmp3, swH * 0.5f, swH * 0.5f, strokePaint);
            }

            float knobR = swH * 0.405f;
            float knobCx = on ? (swRight - swH * 0.5f) : (swLeft + swH * 0.5f);
            fillPaint.setColor(on ? 0xFFFFFFFF : 0xB8B8C6DA);
            c.drawCircle(knobCx, r.centerY(), knobR, fillPaint);

            float txtLeft = icx + iconSz * 0.52f + Math.max(6f, padX * 0.48f);
            float avail = Math.max(36f, swLeft - txtLeft - padX * 0.40f);
            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFEEF3FA);
            float fitSz = Math.min(txtSz, Math.max(10.5f, r.height() * 0.305f));
            textPaint.setTextSize(fitSz);
            while (fitSz > 9.8f && textPaint.measureText(title) > avail) {
                fitSz -= 0.4f;
                textPaint.setTextSize(fitSz);
            }
            CharSequence ell = TextUtils.ellipsize(title, textPaint, avail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(c, ell.toString(), txtLeft, r.centerY());
            return;
        }

        // 1.5 Strictly Conditional Detected Hardware / System DSP Status Card (208)
        if (id == 208) {
            boolean eqOn = (iState[64] == 1);
            applyUnitShader(settingsSwatchSelGrad, r);
            c.drawRoundRect(r, rad, rad, fillPaint);
            fillPaint.setShader(null);
            strokePaint.setShader(null);
            strokePaint.setColor(eqOn ? 0x99FFA726 : 0x8C38B6FF);
            strokePaint.setStrokeWidth(Math.max(1.15f, 1.3f * sc));
            c.drawRoundRect(r, rad, rad, strokePaint);

            float icx = r.left + padX + iconSz * 0.45f;
            drawWaveletPulseIcon(c, icx, r.centerY(), iconSz);

            float chCx = r.right - padX * 0.72f;
            drawChevronRight(c, chCx, r.centerY(), Math.max(4.5f, r.height() * 0.135f),
                    0xFF7CD4FF, Math.max(1.5f, 1.8f * sc));

            String statusLbl = eqOn ? "Active · Dual EQ" : "Active · Bypass";
            float bh = r.height() * 0.50f;
            textPaint.setTypeface(tfBold);
            textPaint.setTextSize(Math.max(10.5f, Math.min(bh * 0.52f, 16f * sc)));
            float bw = Math.max(bh * 2.4f, textPaint.measureText(statusLbl) + bh * 0.85f);
            float bRight = chCx - Math.max(10f, padX * 0.78f);
            float bLeft = bRight - bw;
            rTmp3.set(bLeft, r.centerY() - bh * 0.5f, bRight, r.centerY() + bh * 0.5f);
            applyUnitShader(eqOn ? settingsAmberPillGrad : settingsBlueBadgeBrightGrad, rTmp3);
            c.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, fillPaint);
            fillPaint.setShader(null);
            strokePaint.setColor(eqOn ? 0x90F8D276 : 0xA670C4FF);
            strokePaint.setStrokeWidth(Math.max(0.95f, 1.05f * sc));
            c.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, strokePaint);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFFFFFFFF);
            canvasDrawCenteredText(c, statusLbl, rTmp3.centerX(), rTmp3.centerY());

            float txtLeft = icx + iconSz * 0.52f + Math.max(8f, padX * 0.60f);
            float avail = Math.max(40f, bLeft - txtLeft - Math.max(8f, padX * 0.50f));
            String dspTitle = (strSnap[35] != null && !strSnap[35].isEmpty()) ? strSnap[35] : "Hardware DSP";
            String dspSub = (strSnap[36] != null && !strSnap[36].isEmpty()) ? strSnap[36] : "Tap to open DSP";
            textPaint.setTypeface(tfBold);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFFFFFFF);
            textPaint.setTextSize(txtSz * 0.96f);
            CharSequence ellT = TextUtils.ellipsize(dspTitle, textPaint, avail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(c, ellT.toString(), txtLeft, r.top + r.height() * 0.36f);

            textPaint.setTypeface(tfRegular);
            textPaint.setColor(0xFF9AC8EA);
            textPaint.setTextSize(Math.max(10f, txtSz * 0.74f));
            CharSequence ellS = TextUtils.ellipsize(dspSub, textPaint, avail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(c, ellS.toString(), txtLeft, r.top + r.height() * 0.72f);
            return;
        }

        // 2. Large Tap-Friendly Gallery Pill on General tab header
        if (id == 106 && activeTab == 0) {
            boolean galleryActive = (iState[5] == 6);
            float pillRad = r.height() * 0.5f;
            applyUnitShader(galleryActive ? settingsSwatchSelGrad : settingsResetBtnGrad, r);
            c.drawRoundRect(r, pillRad, pillRad, fillPaint);
            fillPaint.setShader(null);
            strokePaint.setShader(null);
            strokePaint.setColor(galleryActive ? 0xE05CE0FF : 0x7264C8FF);
            strokePaint.setStrokeWidth(Math.max(1.15f, (galleryActive ? 1.55f : 1.25f) * sc));
            c.drawRoundRect(r, pillRad, pillRad, strokePaint);

            final String lbl = galleryActive ? "Gallery ✓" : "+ Gallery";
            float gIconSz = Math.max(16f, Math.min(r.height() * 0.54f, 30f * sc));
            float gGap = Math.max(7f, r.height() * 0.20f);
            float maxContentW = Math.max(40f, r.width() - Math.max(18f, r.height() * 0.55f));
            float gTxtSz = Math.max(12.5f, Math.min(r.height() * 0.44f, 21f * sc));
            textPaint.setTypeface(tfBold);
            textPaint.setTextSize(gTxtSz);
            float lblW = textPaint.measureText(lbl);
            while (gTxtSz > 10.5f && (gIconSz + gGap + lblW) > maxContentW) {
                gTxtSz -= 0.5f;
                textPaint.setTextSize(gTxtSz);
                lblW = textPaint.measureText(lbl);
            }
            float startX = r.centerX() - (gIconSz + gGap + lblW) * 0.5f;
            drawGalleryPhotoIcon(c, startX + gIconSz * 0.5f, r.centerY(), gIconSz);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(galleryActive ? 0xFFFFFFFF : 0xFFF0F6FF);
            canvasDrawCenteredText(c, lbl, startX + gIconSz + gGap, r.centerY());
            textPaint.setTypeface(tfRegular);
            return;
        }

        // 2b. Automation Row 2 Action Cards: DSP/EQ (201), Wavelet (206), Map App (203), Phone App (204), Gallery (106)
        if (id == 201 || id == 206 || id == 203 || id == 204 || id == 106) {
            applyUnitShader(settingsCardGrad, r);
            c.drawRoundRect(r, rad, rad, fillPaint);
            fillPaint.setShader(null);
            strokePaint.setShader(null);
            boolean galleryActive = (id == 106 && iState[5] == 6);
            strokePaint.setColor(galleryActive ? 0xB838B6FF : 0x32FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.05f, (galleryActive ? 1.5f : 1.1f) * sc));
            c.drawRoundRect(r, rad, rad, strokePaint);

            float compactPad = (activeTab == 0) ? Math.max(9f, r.height() * 0.21f) : padX;
            float icx = r.left + compactPad + iconSz * 0.42f;
            if (id == 201) drawEqSlidersIcon(c, icx, r.centerY(), iconSz);
            else if (id == 206) drawWaveletPulseIcon(c, icx, r.centerY(), iconSz);
            else if (id == 203) drawColorMapPinIcon(c, icx, r.centerY(), iconSz);
            else if (id == 204) drawGreenPhoneIcon(c, icx, r.centerY(), iconSz);
            else drawGalleryPhotoIcon(c, icx, r.centerY(), iconSz);

            float chCx = r.right - compactPad * 0.78f;
            drawChevronRight(c, chCx, r.centerY(), Math.max(4.5f, r.height() * 0.135f),
                    0xFF7D8DA6, Math.max(1.5f, 1.8f * sc));

            String label;
            String subVal = null;
            if (id == 201) {
                label = "DSP / EQ";
                if (activeTab != 0) subVal = strSnap[9];
            } else if (id == 206) {
                label = "Wavelet";
                if (activeTab != 0) subVal = "Quick Launch";
            } else if (id == 203) {
                label = "Map App";
                if (activeTab != 0) subVal = strSnap[11];
            } else if (id == 204) {
                label = "Phone App";
                if (activeTab != 0) subVal = strSnap[30];
            } else {
                label = "Custom Gallery Wallpaper";
                subVal = galleryActive ? "Custom photo active" : "Pick from storage";
            }

            float txtLeft = icx + iconSz * 0.50f + Math.max(6f, compactPad * 0.60f);
            float rightLimit = chCx - Math.max(10f, compactPad * 0.85f);

            if (subVal != null && !subVal.isEmpty() && r.width() > r.height() * 3.8f) {
                textPaint.setTypeface(tfRegular);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xFFEEF3FA);
                textPaint.setTextSize(txtSz);
                float lw = textPaint.measureText(label);
                canvasDrawCenteredText(c, label, txtLeft, r.centerY());

                float valAvail = Math.max(40f, rightLimit - (txtLeft + lw + padX * 0.7f));
                textPaint.setTextAlign(Paint.Align.RIGHT);
                textPaint.setColor(0xFF72D2FF);
                textPaint.setTextSize(txtSz * 0.92f);
                CharSequence ellV = TextUtils.ellipsize(subVal, textPaint, valAvail, TextUtils.TruncateAt.END);
                canvasDrawCenteredText(c, ellV.toString(), rightLimit, r.centerY());
            } else {
                float avail = Math.max(24f, rightLimit - txtLeft);
                textPaint.setTypeface(tfRegular);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xFFEEF3FA);
                float szFit = Math.min(txtSz, Math.max(10.5f, avail * 0.215f));
                textPaint.setTextSize(szFit);
                CharSequence ell = TextUtils.ellipsize(label, textPaint, avail, TextUtils.TruncateAt.END);
                canvasDrawCenteredText(c, ell.toString(), txtLeft, r.centerY());
            }
            return;
        }

        // 2.5 Amber Highlight Card: Over Vol (205 on Standard) / 13-Band EQ (311 on Car Stereo & Audio tab)
        if (id == 205 || id == 311) {
            boolean isOverVol = (id == 205);
            int effMax = Math.max(100, Math.min(400, iState[60]));
            int cfgMax = iState[61];
            boolean amberActive = !isOverVol || (effMax > 100);

            applyUnitShader(amberActive ? settingsOverVolGrad : settingsCardGrad, r);
            c.drawRoundRect(r, rad, rad, fillPaint);
            fillPaint.setShader(null);
            strokePaint.setShader(null);
            strokePaint.setColor(amberActive ? 0xAAFFA726 : 0x32FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.2f, 1.3f * sc));
            c.drawRoundRect(r, rad, rad, strokePaint);

            float icx = r.left + padX + iconSz * 0.45f;
            drawAmberSpeakerWaveIcon(c, icx, r.centerY(), iconSz, amberActive);

            otaSb.setLength(0);
            if (isOverVol) {
                if (cfgMax <= 0) otaSb.append("Auto ").append(effMax).append('%');
                else if (cfgMax <= 100) otaSb.append("Off");
                else otaSb.append(effMax).append('%');
            } else {
                otaSb.append("Open DSP");
            }

            float bh = r.height() * 0.56f;
            textPaint.setTypeface(tfBold);
            textPaint.setTextSize(Math.max(10.5f, Math.min(bh * 0.52f, 17f * sc)));
            float bw = Math.max(bh * 2.1f, textPaint.measureText(otaSb, 0, otaSb.length()) + bh * 0.85f);
            float bRight = r.right - padX * 0.72f;
            float bLeft = bRight - bw;
            rTmp3.set(bLeft, r.centerY() - bh * 0.5f, bRight, r.centerY() + bh * 0.5f);
            if (amberActive) {
                applyUnitShader(settingsAmberPillGrad, rTmp3);
                c.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, fillPaint);
                fillPaint.setShader(null);
                strokePaint.setColor(0x90F8D276);
                strokePaint.setStrokeWidth(Math.max(1f, 1.05f * sc));
                c.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, strokePaint);
            } else {
                fillPaint.setColor(0x28FFFFFF);
                c.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, fillPaint);
            }
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(amberActive ? 0xFFFFF9EC : 0xFFDCE6F2);
            textPaint.getFontMetrics(fmTmp);
            float bBaseY = rTmp3.centerY() - (fmTmp.ascent + fmTmp.descent) * 0.5f;
            c.drawText(otaSb, 0, otaSb.length(), rTmp3.centerX(), bBaseY, textPaint);

            float txtLeft = icx + iconSz * 0.55f + Math.max(7f, padX * 0.55f);
            float avail = Math.max(30f, bLeft - txtLeft - 6f * sc);
            textPaint.setTypeface(tfBold);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFFFFFFF);
            textPaint.setTextSize(Math.min(txtSz, Math.max(11f, avail * 0.20f)));
            CharSequence ell = TextUtils.ellipsize(isOverVol ? "Over Vol" : "13-Band EQ", textPaint, avail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(c, ell.toString(), txtLeft, r.centerY());
            textPaint.setTypeface(tfRegular);
            return;
        }

        // 3. Full-Width GitHub OTA Software Update Bar (308)
        if (id == 308) {
            drawOtaSettingsCard(c, r, rad, padX, txtSz);
            return;
        }

        // 4. Display, Video Live Wallpaper, Navigation Setting Selectors & System Tiles (212..214, 233, 234, 236, 237, 300..312)
        String label;
        String badge = null;
        boolean brightBadge = false;
        boolean showChev = false;
        boolean danger = false;
        switch (id) {
            case 212:
                label = "Video";
                badge = (iState[71] == 1) ? "Change" : "Select";
                brightBadge = (iState[71] == 1);
                break;
            case 214:
                label = "Res";
                badge = WallpaperProfileManager.presetShortLabel(iState[72]);
                brightBadge = (iState[72] == WallpaperProfileManager.RES_ORIGINAL
                        || iState[72] >= WallpaperProfileManager.RES_1080P);
                break;
            case 213:
                label = "FPS";
                badge = (iState[69] <= 30) ? "30 FPS" : "60 FPS";
                brightBadge = true;
                break;
            case 233:
                label = "Distance";
                badge = (iState[81] == 1) ? "Miles" : "km";
                brightBadge = true;
                showChev = true;
                break;
            case 234:
                label = "Voice";
                badge = (iState[82] == 1) ? "Alerts" : (iState[82] == 2 ? "Muted" : "All Voice");
                brightBadge = (iState[82] == 0);
                showChev = true;
                break;
            case 236:
                label = "Navigation Arrow Size";
                switch (iState[84]) {
                    case 0:  badge = "Small"; break;
                    case 2:  badge = "Large"; break;
                    case 3:  badge = "XL"; break;
                    default: badge = "Normal"; break;
                }
                brightBadge = true;
                showChev = true;
                break;
            case 237:
                label = "Map Style";
                switch (iState[85]) {
                    case 1:  badge = "Night Road"; break;
                    case 2:  badge = "Sat · Traffic"; break;
                    case 3:  badge = "Satellite"; break;
                    case 4:  badge = "Day · Traffic"; break;
                    default: badge = "Night · Traffic"; break;
                }
                brightBadge = true;
                showChev = true;
                break;
            case 300:
                label = "Edit Home Dock";
                timeSb.setLength(0);
                timeSb.append(iState[30]).append("/7");
                badge = timeSb.toString();
                showChev = true;
                break;
            case 301:
                label = "Refresh Weather";
                showChev = true;
                break;
            case 302:
                label = "Clock";
                badge = (iState[17] == 1) ? "24H" : "12H";
                brightBadge = true;
                showChev = true;
                break;
            case 303:
                label = "Temp";
                badge = (iState[18] == 1) ? "°C" : "°F";
                brightBadge = true;
                showChev = true;
                break;
            case 304:
                label = "Set Default Home";
                break;
            case 305:
                label = "Media Access";
                break;
            case 306:
                label = "Android Settings";
                break;
            case 307:
                label = "Reset Home Dock";
                danger = true;
                showChev = true;
                break;
            case 312:
                label = "Reset All Settings (Factory Reset)";
                danger = true;
                showChev = true;
                break;
            case 309:
                label = "Bluetooth Settings";
                badge = (iState[11] == 1 && strSnap[5] != null && !strSnap[5].isEmpty()) ? strSnap[5] : "No-devices";
                brightBadge = (iState[11] == 1);
                showChev = true;
                break;
            case 310:
                label = "Wi-Fi Settings";
                badge = (iState[51] > 0) ? "Connected" : (iState[51] == 0 ? "Not Connected" : "Off");
                brightBadge = (iState[51] > 0);
                showChev = true;
                break;
            default:
                label = "";
                break;
        }

        applyUnitShader(danger ? settingsDangerGrad : settingsCardGrad, r);
        c.drawRoundRect(r, rad, rad, fillPaint);
        fillPaint.setShader(null);
        strokePaint.setShader(null);
        strokePaint.setColor(danger ? 0xA8EF5350 : 0x32FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.05f, (danger ? 1.25f : 1.1f) * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);

        // Left custom vector icon
        float tilePad = Math.max(10f, r.height() * 0.24f);
        float icx = r.left + tilePad + iconSz * 0.44f;
        switch (id) {
            case 212:
                drawPlayOutlineIcon(c, icx, r.centerY(), iconSz);
                break;
            case 214:
                drawSettingsTabIcon(c, 1, icx, r.centerY(), iconSz, 0xFF7CE2FF);
                break;
            case 213:
                drawSpeedoIcon(c, icx, r.centerY(), iconSz);
                break;
            case 233:
                drawRulerUnitIcon(c, icx, r.centerY(), iconSz);
                break;
            case 234:
                drawSettingsTabIcon(c, 2, icx, r.centerY(), iconSz, (iState[82] == 2) ? 0xFF8C9EB4 : 0xFF7CE2FF);
                break;
            case 236:
                drawLiveArrowPreviewIcon(c, icx, r.centerY(), r.height(), iState[84]);
                break;
            case 237:
                drawMapLayersMiniIcon(c, icx, r.centerY(), iconSz);
                break;
            case 300:
            case 304:
                drawHomeHouseIcon(c, icx, r.centerY(), iconSz);
                break;
            case 301:
                drawSunCloudMiniIcon(c, icx, r.centerY(), iconSz);
                break;
            case 302:
                drawClockMiniIcon(c, icx, r.centerY(), iconSz);
                break;
            case 303:
                drawThermometerIcon(c, icx, r.centerY(), iconSz);
                break;
            case 305:
                drawPlayOutlineIcon(c, icx, r.centerY(), iconSz);
                break;
            case 306:
                drawAndroidRobotIcon(c, icx, r.centerY(), iconSz);
                break;
            case 307:
            case 312:
                drawRefreshCircleIcon(c, icx, r.centerY(), iconSz * 0.38f, 0xFFF45468, Math.max(2.0f, iconSz * 0.115f));
                break;
            case 309:
                drawSettingsTabIcon(c, 4, icx, r.centerY(), iconSz, 0xFF66CCFF);
                break;
            case 310:
                drawWifiStatusGlyph(c, icx, r.centerY(), r.height() * 5.8f, Math.max(3, iState[51]));
                break;
            default:
                break;
        }

        float rightLimit = r.right - tilePad * 0.85f;
        if (showChev) {
            float chCx = r.right - tilePad * 0.72f;
            drawChevronRight(c, chCx, r.centerY(), Math.max(4.5f, r.height() * 0.135f),
                    danger ? 0xFFB46C78 : 0xFF7D8DA6, Math.max(1.5f, 1.8f * sc));
            rightLimit = chCx - Math.max(10f, tilePad * 0.78f);
        }

        if (badge != null) {
            float bh = r.height() * 0.49f;
            textPaint.setTypeface(tfBold);
            textPaint.setTextSize(Math.max(9.6f, Math.min(bh * 0.53f, 16.0f * sc)));
            float badgeCapFrac = (id == 211 || id == 212 || id == 213 || id == 214 || id == 233 || id == 234 || id == 236 || id == 237) ? 0.54f : 0.36f;
            float maxBadgeW = Math.max(bh * 1.55f, r.width() * badgeCapFrac);
            CharSequence ellB = TextUtils.ellipsize(badge, textPaint, maxBadgeW - bh * 0.44f, TextUtils.TruncateAt.END);
            float bw = Math.max(bh * 1.55f, textPaint.measureText(ellB, 0, ellB.length()) + bh * 0.66f);
            float bLeft = rightLimit - bw;
            rTmp3.set(bLeft, r.centerY() - bh * 0.5f, rightLimit, r.centerY() + bh * 0.5f);
            applyUnitShader(brightBadge ? settingsBlueBadgeBrightGrad : settingsBlueBadgeGrad, rTmp3);
            c.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, fillPaint);
            fillPaint.setShader(null);
            strokePaint.setColor(brightBadge ? 0xA670C4FF : 0x8C56AEFF);
            strokePaint.setStrokeWidth(Math.max(0.95f, 1.0f * sc));
            c.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, strokePaint);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(brightBadge ? 0xFFFFFFFF : 0xFFEAF5FF);
            canvasDrawCenteredText(c, ellB.toString(), rTmp3.centerX(), rTmp3.centerY());
            rightLimit = bLeft - Math.max(6f, tilePad * 0.45f);
        }

        float txtLeft = icx + iconSz * 0.52f + Math.max(7f, tilePad * 0.55f);
        float avail = Math.max(24f, rightLimit - txtLeft);
        textPaint.setTypeface(tfRegular);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFEEF3FA);
        float maxTileSz = Math.min(txtSz * 0.96f, Math.max(10.5f, avail * 0.165f));
        textPaint.setTextSize(maxTileSz);
        CharSequence ell = TextUtils.ellipsize(label, textPaint, avail, TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ell.toString(), txtLeft, r.centerY());
    }

    // -------------------------------------------------------------------------
    // Crisp Vector Icons for Redesigned Settings Tiles (zero external drawables)
    // -------------------------------------------------------------------------

    private void drawLiveArrowPreviewIcon(Canvas c, float cx, float cy, float rowH, int sizePreset) {
        // Real live-scaled replica of the map's blue GPS navigation puck (visually resizes Small -> XL!)
        float scaleFrac;
        switch (sizePreset) {
            case 0:  scaleFrac = 0.21f; break; // Small (75%)
            case 2:  scaleFrac = 0.31f; break; // Large (130%)
            case 3:  scaleFrac = 0.37f; break; // XL (160%)
            default: scaleFrac = 0.26f; break; // Normal (100%)
        }
        float r = Math.max(7.5f, Math.min(rowH * 0.39f, rowH * scaleFrac));
        fillPaint.setShader(null);
        fillPaint.setColor(0x3C1C94FF);
        c.drawCircle(cx, cy, r * 1.32f, fillPaint);
        fillPaint.setColor(0xFF1A84F8);
        c.drawCircle(cx, cy, r, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFEAF7FF);
        strokePaint.setStrokeWidth(Math.max(1.2f, r * 0.14f));
        c.drawCircle(cx, cy, r, strokePaint);
        float aw = r * 0.48f;
        float ah = r * 0.56f;
        pathTmp.reset();
        pathTmp.moveTo(cx, cy - ah);
        pathTmp.lineTo(cx + aw, cy + ah * 0.76f);
        pathTmp.lineTo(cx, cy + ah * 0.32f);
        pathTmp.lineTo(cx - aw, cy + ah * 0.76f);
        pathTmp.close();
        fillPaint.setColor(0xFFFFFFFF);
        c.drawPath(pathTmp, fillPaint);
    }

    private void drawAvoidCircleIcon(Canvas c, float cx, float cy, float sz, int kind, boolean active) {
        float r = sz * 0.43f;
        strokePaint.setShader(null);
        strokePaint.setColor(active ? 0xFF7CE2FF : 0xFFA4B8CE);
        strokePaint.setStrokeWidth(Math.max(1.5f, sz * 0.082f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        if (kind == 0) { // Avoid Tolls: coin/gate circle + diagonal slash
            c.drawCircle(cx, cy, r * 0.86f, strokePaint);
            c.drawLine(cx - r * 0.52f, cy - r * 0.52f, cx + r * 0.52f, cy + r * 0.52f, strokePaint);
        } else if (kind == 1) { // Avoid Highways: dual lane highway rails + divider
            c.drawLine(cx - r * 0.62f, cy + r * 0.82f, cx - r * 0.30f, cy - r * 0.82f, strokePaint);
            c.drawLine(cx + r * 0.62f, cy + r * 0.82f, cx + r * 0.30f, cy - r * 0.82f, strokePaint);
            c.drawLine(cx, cy - r * 0.62f, cx, cy - r * 0.14f, strokePaint);
            c.drawLine(cx, cy + r * 0.22f, cx, cy + r * 0.68f, strokePaint);
        } else { // Avoid Ferries: vessel hull + water wave
            pathTmp.reset();
            pathTmp.moveTo(cx - r * 0.72f, cy + r * 0.18f);
            pathTmp.lineTo(cx - r * 0.48f, cy - r * 0.46f);
            pathTmp.lineTo(cx + r * 0.48f, cy - r * 0.46f);
            pathTmp.lineTo(cx + r * 0.72f, cy + r * 0.18f);
            c.drawPath(pathTmp, strokePaint);
            c.drawLine(cx - r * 0.82f, cy + r * 0.58f, cx, cy + r * 0.32f, strokePaint);
            c.drawLine(cx, cy + r * 0.32f, cx + r * 0.82f, cy + r * 0.58f, strokePaint);
        }
    }

    private void drawRulerUnitIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.44f;
        strokePaint.setShader(null);
        strokePaint.setColor(0xFF7CE2FF);
        strokePaint.setStrokeWidth(Math.max(1.5f, sz * 0.082f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        rTmp4.set(cx - r * 0.92f, cy - r * 0.42f, cx + r * 0.92f, cy + r * 0.42f);
        c.drawRoundRect(rTmp4, r * 0.16f, r * 0.16f, strokePaint);
        c.drawLine(cx - r * 0.42f, cy - r * 0.42f, cx - r * 0.42f, cy + r * 0.02f, strokePaint);
        c.drawLine(cx, cy - r * 0.42f, cx, cy + r * 0.14f, strokePaint);
        c.drawLine(cx + r * 0.42f, cy - r * 0.42f, cx + r * 0.42f, cy + r * 0.02f, strokePaint);
    }

    private void drawMapLayersMiniIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.46f;
        strokePaint.setShader(null);
        strokePaint.setColor(0xFF7CE2FF);
        strokePaint.setStrokeWidth(Math.max(1.5f, sz * 0.082f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        pathTmp.reset();
        pathTmp.moveTo(cx, cy - r * 0.78f);
        pathTmp.lineTo(cx + r * 0.84f, cy - r * 0.22f);
        pathTmp.lineTo(cx, cy + r * 0.28f);
        pathTmp.lineTo(cx - r * 0.84f, cy - r * 0.22f);
        pathTmp.close();
        c.drawPath(pathTmp, strokePaint);
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.80f, cy + r * 0.28f);
        pathTmp.lineTo(cx, cy + r * 0.76f);
        pathTmp.lineTo(cx + r * 0.80f, cy + r * 0.28f);
        c.drawPath(pathTmp, strokePaint);
    }

    private void draw3dRoadIcon(Canvas c, float cx, float cy, float sz, boolean active) {
        float r = sz * 0.44f;
        strokePaint.setShader(null);
        strokePaint.setColor(active ? 0xFF7CE2FF : 0xFFA4B8CE);
        strokePaint.setStrokeWidth(Math.max(1.5f, sz * 0.082f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.46f, cy - r * 0.66f);
        pathTmp.lineTo(cx + r * 0.46f, cy - r * 0.66f);
        pathTmp.lineTo(cx + r * 0.90f, cy + r * 0.68f);
        pathTmp.lineTo(cx - r * 0.90f, cy + r * 0.68f);
        pathTmp.close();
        c.drawPath(pathTmp, strokePaint);
        c.drawLine(cx, cy - r * 0.36f, cx, cy - r * 0.04f, strokePaint);
        c.drawLine(cx, cy + r * 0.22f, cx, cy + r * 0.50f, strokePaint);
    }

    private void drawCompassMiniIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.44f;
        strokePaint.setShader(null);
        strokePaint.setColor(0xA69AC4E8);
        strokePaint.setStrokeWidth(Math.max(1.3f, sz * 0.07f));
        c.drawCircle(cx, cy, r * 0.90f, strokePaint);
        fillPaint.setShader(null);
        fillPaint.setColor(0xFFEF4444);
        pathTmp.reset();
        pathTmp.moveTo(cx, cy - r * 0.66f);
        pathTmp.lineTo(cx + r * 0.28f, cy);
        pathTmp.lineTo(cx - r * 0.28f, cy);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setColor(0xFFEAF4FF);
        pathTmp.reset();
        pathTmp.moveTo(cx, cy + r * 0.66f);
        pathTmp.lineTo(cx + r * 0.28f, cy);
        pathTmp.lineTo(cx - r * 0.28f, cy);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
    }

    private void drawLiveTrafficBarsIcon(Canvas c, float cx, float cy, float sz, boolean active) {
        float r = sz * 0.44f;
        float barH = Math.max(2.6f, sz * 0.14f);
        float barW = r * 1.56f;
        int[] cols = active ? new int[]{0xFF22C55E, 0xFFF59E0B, 0xFFEF4444} : new int[]{0xFF7B8FA6, 0xFF7B8FA6, 0xFF7B8FA6};
        fillPaint.setShader(null);
        for (int k = 0; k < 3; k++) {
            float by = cy + (k - 1) * (r * 0.56f);
            fillPaint.setColor(cols[k]);
            rTmp4.set(cx - barW * 0.5f, by - barH * 0.5f, cx + barW * 0.5f, by + barH * 0.5f);
            c.drawRoundRect(rTmp4, barH * 0.5f, barH * 0.5f, fillPaint);
        }
    }

    private void drawHazardTriangleIcon(Canvas c, float cx, float cy, float sz, boolean active) {
        float r = sz * 0.44f;
        strokePaint.setShader(null);
        strokePaint.setColor(active ? 0xFFFBBF24 : 0xFF9EB0C6);
        strokePaint.setStrokeWidth(Math.max(1.5f, sz * 0.085f));
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        pathTmp.reset();
        pathTmp.moveTo(cx, cy - r * 0.84f);
        pathTmp.lineTo(cx + r * 0.86f, cy + r * 0.72f);
        pathTmp.lineTo(cx - r * 0.86f, cy + r * 0.72f);
        pathTmp.close();
        c.drawPath(pathTmp, strokePaint);
        c.drawLine(cx, cy - r * 0.26f, cx, cy + r * 0.22f, strokePaint);
        fillPaint.setShader(null);
        fillPaint.setColor(active ? 0xFFFBBF24 : 0xFF9EB0C6);
        c.drawCircle(cx, cy + r * 0.48f, Math.max(1.4f, sz * 0.065f), fillPaint);
    }

    private void drawSpeedoIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.43f;
        strokePaint.setShader(null);
        strokePaint.setColor(0xFF76D4FF);
        strokePaint.setStrokeWidth(Math.max(1.6f, sz * 0.088f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        rTmp4.set(cx - r, cy - r * 0.85f, cx + r, cy + r * 1.15f);
        c.drawArc(rTmp4, 155f, 230f, false, strokePaint);
        strokePaint.setColor(0xFFFFFFFF);
        c.drawLine(cx, cy + r * 0.22f, cx + r * 0.52f, cy - r * 0.36f, strokePaint);
        fillPaint.setShader(null);
        fillPaint.setColor(0xFF92E4FF);
        c.drawCircle(cx, cy + r * 0.22f, Math.max(1.8f, r * 0.20f), fillPaint);
        strokePaint.setColor(0xFF58B8F8);
        strokePaint.setStrokeWidth(Math.max(1.2f, sz * 0.065f));
        c.drawLine(cx - r * 0.65f, cy + r * 0.62f, cx + r * 0.65f, cy + r * 0.62f, strokePaint);
    }

    private void drawMapPinRingIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.44f;
        fillPaint.setShader(null);
        fillPaint.setColor(0xFFE2F2FF);
        float headCy = cy - r * 0.28f;
        float headR = r * 0.52f;
        c.drawCircle(cx, headCy, headR, fillPaint);
        pathTmp.reset();
        pathTmp.moveTo(cx - headR * 0.88f, headCy + headR * 0.36f);
        pathTmp.lineTo(cx, cy + r * 0.68f);
        pathTmp.lineTo(cx + headR * 0.88f, headCy + headR * 0.36f);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setColor(0xFF11223D);
        c.drawCircle(cx, headCy, headR * 0.42f, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0xFF8CD4FF);
        strokePaint.setStrokeWidth(Math.max(1.3f, sz * 0.065f));
        rTmp4.set(cx - r * 0.68f, cy + r * 0.50f, cx + r * 0.68f, cy + r * 0.90f);
        c.drawOval(rTmp4, strokePaint);
    }

    private void drawEqSlidersIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.42f;
        float sw = Math.max(1.7f, sz * 0.095f);
        strokePaint.setShader(null);
        strokePaint.setColor(0xFF36A8FF);
        strokePaint.setStrokeWidth(sw);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        fillPaint.setShader(null);
        fillPaint.setColor(0xFF82E4FF);
        float[] xs = {cx - r * 0.68f, cx, cx + r * 0.68f};
        float[] knobs = {cy + r * 0.12f, cy - r * 0.34f, cy + r * 0.28f};
        for (int i = 0; i < 3; i++) {
            c.drawLine(xs[i], cy - r * 0.84f, xs[i], cy + r * 0.84f, strokePaint);
            rTmp4.set(xs[i] - r * 0.24f, knobs[i] - r * 0.14f, xs[i] + r * 0.24f, knobs[i] + r * 0.14f);
            c.drawRoundRect(rTmp4, r * 0.07f, r * 0.07f, fillPaint);
        }
    }

    private void drawWaveletPulseIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.46f;
        strokePaint.setShader(null);
        strokePaint.setColor(0xFF48DDFF);
        strokePaint.setStrokeWidth(Math.max(1.7f, sz * 0.095f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        pathTmp.reset();
        pathTmp.moveTo(cx - r, cy + r * 0.08f);
        pathTmp.lineTo(cx - r * 0.58f, cy + r * 0.08f);
        pathTmp.lineTo(cx - r * 0.34f, cy - r * 0.52f);
        pathTmp.lineTo(cx - r * 0.06f, cy + r * 0.68f);
        pathTmp.lineTo(cx + r * 0.22f, cy - r * 0.72f);
        pathTmp.lineTo(cx + r * 0.50f, cy + r * 0.34f);
        pathTmp.lineTo(cx + r * 0.70f, cy);
        pathTmp.lineTo(cx + r, cy);
        c.drawPath(pathTmp, strokePaint);
    }

    private void drawColorMapPinIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.44f;
        float headCy = cy - r * 0.22f;
        float headR = r * 0.60f;
        fillPaint.setShader(null);
        // Green lower-left & base
        fillPaint.setColor(0xFF34A853);
        pathTmp.reset();
        pathTmp.moveTo(cx - headR * 0.90f, headCy + headR * 0.32f);
        pathTmp.lineTo(cx, cy + r * 0.86f);
        pathTmp.lineTo(cx + headR * 0.90f, headCy + headR * 0.32f);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
        // Red top-left quadrant
        rTmp4.set(cx - headR, headCy - headR, cx + headR, headCy + headR);
        fillPaint.setColor(0xFFEA4335);
        c.drawArc(rTmp4, 150f, 120f, true, fillPaint);
        // Blue top-right quadrant
        fillPaint.setColor(0xFF4285F4);
        c.drawArc(rTmp4, 270f, 130f, true, fillPaint);
        // Yellow bottom-left accent
        fillPaint.setColor(0xFFFBBC05);
        c.drawArc(rTmp4, 40f, 110f, true, fillPaint);
        // Crisp white inner circle
        fillPaint.setColor(0xFFFFFFFF);
        c.drawCircle(cx, headCy, headR * 0.44f, fillPaint);
    }

    private void drawGreenPhoneIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.40f;
        fillPaint.setShader(null);
        fillPaint.setColor(0xFF4BD466);
        c.save();
        c.translate(cx, cy);
        c.rotate(-42f);
        rTmp4.set(-r * 0.36f, -r * 0.92f, r * 0.36f, r * 0.92f);
        c.drawRoundRect(rTmp4, r * 0.28f, r * 0.28f, fillPaint);
        rTmp4.set(-r * 0.56f, -r * 0.92f, r * 0.08f, -r * 0.30f);
        c.drawRoundRect(rTmp4, r * 0.20f, r * 0.20f, fillPaint);
        rTmp4.set(-r * 0.56f, r * 0.30f, r * 0.08f, r * 0.92f);
        c.drawRoundRect(rTmp4, r * 0.20f, r * 0.20f, fillPaint);
        c.restore();
    }

    private void drawAmberSpeakerWaveIcon(Canvas c, float cx, float cy, float sz, boolean active) {
        float r = sz * 0.44f;
        int mainCol = active ? 0xFFEFB244 : 0xFF94A4BA;
        int waveCol = active ? 0xFFF9C65C : 0xFF7B8CA4;
        fillPaint.setShader(null);
        fillPaint.setColor(mainCol);
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.94f, cy - r * 0.30f);
        pathTmp.lineTo(cx - r * 0.46f, cy - r * 0.30f);
        pathTmp.lineTo(cx + r * 0.08f, cy - r * 0.78f);
        pathTmp.lineTo(cx + r * 0.08f, cy + r * 0.78f);
        pathTmp.lineTo(cx - r * 0.46f, cy + r * 0.30f);
        pathTmp.lineTo(cx - r * 0.94f, cy + r * 0.30f);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);

        strokePaint.setShader(null);
        strokePaint.setColor(waveCol);
        strokePaint.setStrokeWidth(Math.max(1.5f, sz * 0.078f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        rTmp4.set(cx - r * 0.14f, cy - r * 0.38f, cx + r * 0.44f, cy + r * 0.38f);
        c.drawArc(rTmp4, -48f, 96f, false, strokePaint);
        rTmp4.set(cx - r * 0.24f, cy - r * 0.66f, cx + r * 0.74f, cy + r * 0.66f);
        c.drawArc(rTmp4, -52f, 104f, false, strokePaint);
        rTmp4.set(cx - r * 0.32f, cy - r * 0.92f, cx + r * 1.02f, cy + r * 0.92f);
        c.drawArc(rTmp4, -54f, 108f, false, strokePaint);
    }

    private void drawHomeHouseIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.44f;
        fillPaint.setShader(null);
        fillPaint.setColor(0xFF9FD2FF);
        pathTmp.reset();
        pathTmp.moveTo(cx, cy - r * 0.88f);
        pathTmp.lineTo(cx + r * 0.92f, cy - r * 0.04f);
        pathTmp.lineTo(cx + r * 0.70f, cy - r * 0.04f);
        pathTmp.lineTo(cx + r * 0.70f, cy + r * 0.84f);
        pathTmp.lineTo(cx + r * 0.22f, cy + r * 0.84f);
        pathTmp.lineTo(cx + r * 0.22f, cy + r * 0.26f);
        pathTmp.lineTo(cx - r * 0.22f, cy + r * 0.26f);
        pathTmp.lineTo(cx - r * 0.22f, cy + r * 0.84f);
        pathTmp.lineTo(cx - r * 0.70f, cy + r * 0.84f);
        pathTmp.lineTo(cx - r * 0.70f, cy - r * 0.04f);
        pathTmp.lineTo(cx - r * 0.92f, cy - r * 0.04f);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
    }

    private void drawSunCloudMiniIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.45f;
        fillPaint.setShader(null);
        fillPaint.setColor(0xFFFFC42E);
        c.drawCircle(cx - r * 0.24f, cy - r * 0.24f, r * 0.44f, fillPaint);
        fillPaint.setColor(0xFFEEF4FC);
        c.drawCircle(cx + r * 0.14f, cy + r * 0.06f, r * 0.42f, fillPaint);
        c.drawCircle(cx - r * 0.30f, cy + r * 0.28f, r * 0.32f, fillPaint);
        c.drawCircle(cx + r * 0.54f, cy + r * 0.28f, r * 0.30f, fillPaint);
        c.drawRect(cx - r * 0.30f, cy + r * 0.18f, cx + r * 0.54f, cy + r * 0.60f, fillPaint);
    }

    private void drawClockMiniIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.42f;
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFEEF4FC);
        strokePaint.setStrokeWidth(Math.max(1.5f, sz * 0.082f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        c.drawCircle(cx, cy, r, strokePaint);
        c.drawLine(cx, cy - r * 0.52f, cx, cy, strokePaint);
        c.drawLine(cx, cy, cx + r * 0.42f, cy + r * 0.24f, strokePaint);
    }

    private void drawThermometerIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.45f;
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFF0F5FC);
        strokePaint.setStrokeWidth(Math.max(1.4f, sz * 0.072f));
        fillPaint.setShader(null);
        fillPaint.setColor(0xFF2C1D28);
        rTmp4.set(cx - r * 0.24f, cy - r * 0.90f, cx + r * 0.24f, cy + r * 0.36f);
        c.drawRoundRect(rTmp4, r * 0.24f, r * 0.24f, fillPaint);
        c.drawRoundRect(rTmp4, r * 0.24f, r * 0.24f, strokePaint);
        c.drawCircle(cx, cy + r * 0.50f, r * 0.40f, fillPaint);
        c.drawCircle(cx, cy + r * 0.50f, r * 0.40f, strokePaint);
        fillPaint.setColor(0xFFFF4454);
        c.drawCircle(cx, cy + r * 0.50f, r * 0.28f, fillPaint);
        rTmp4.set(cx - r * 0.12f, cy - r * 0.38f, cx + r * 0.12f, cy + r * 0.46f);
        c.drawRoundRect(rTmp4, r * 0.12f, r * 0.12f, fillPaint);
    }

    private void drawPlayOutlineIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.42f;
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.56f, cy - r * 0.78f);
        pathTmp.lineTo(cx + r * 0.76f, cy);
        pathTmp.lineTo(cx - r * 0.56f, cy + r * 0.78f);
        pathTmp.close();
        fillPaint.setShader(null);
        fillPaint.setColor(0x3D4BC0FF);
        c.drawPath(pathTmp, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0xFF82D8FF);
        strokePaint.setStrokeWidth(Math.max(1.6f, sz * 0.088f));
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        c.drawPath(pathTmp, strokePaint);
    }

    private void drawAndroidRobotIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.44f;
        int green = 0xFFA6DF38;
        strokePaint.setShader(null);
        strokePaint.setColor(green);
        strokePaint.setStrokeWidth(Math.max(1.4f, sz * 0.068f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        c.drawLine(cx - r * 0.30f, cy - r * 0.56f, cx - r * 0.50f, cy - r * 0.88f, strokePaint);
        c.drawLine(cx + r * 0.30f, cy - r * 0.56f, cx + r * 0.50f, cy - r * 0.88f, strokePaint);
        fillPaint.setShader(null);
        fillPaint.setColor(green);
        rTmp4.set(cx - r * 0.52f, cy - r * 0.66f, cx + r * 0.52f, cy + r * 0.24f);
        c.drawArc(rTmp4, 180f, 180f, true, fillPaint);
        fillPaint.setColor(0xFF111622);
        c.drawCircle(cx - r * 0.22f, cy - r * 0.40f, Math.max(1.1f, r * 0.085f), fillPaint);
        c.drawCircle(cx + r * 0.22f, cy - r * 0.40f, Math.max(1.1f, r * 0.085f), fillPaint);
        fillPaint.setColor(green);
        // Body
        rTmp4.set(cx - r * 0.52f, cy - r * 0.14f, cx + r * 0.52f, cy + r * 0.64f);
        c.drawRoundRect(rTmp4, r * 0.14f, r * 0.14f, fillPaint);
        // Arms
        rTmp4.set(cx - r * 0.84f, cy - r * 0.14f, cx - r * 0.60f, cy + r * 0.48f);
        c.drawRoundRect(rTmp4, r * 0.12f, r * 0.12f, fillPaint);
        rTmp4.set(cx + r * 0.60f, cy - r * 0.14f, cx + r * 0.84f, cy + r * 0.48f);
        c.drawRoundRect(rTmp4, r * 0.12f, r * 0.12f, fillPaint);
        // Legs
        rTmp4.set(cx - r * 0.34f, cy + r * 0.58f, cx - r * 0.10f, cy + r * 0.94f);
        c.drawRoundRect(rTmp4, r * 0.10f, r * 0.10f, fillPaint);
        rTmp4.set(cx + r * 0.10f, cy + r * 0.58f, cx + r * 0.34f, cy + r * 0.94f);
        c.drawRoundRect(rTmp4, r * 0.10f, r * 0.10f, fillPaint);
    }

    private void drawGalleryPhotoIcon(Canvas c, float cx, float cy, float sz) {
        float r = sz * 0.44f;
        strokePaint.setShader(null);
        strokePaint.setColor(0xFF7DD4FF);
        strokePaint.setStrokeWidth(Math.max(1.5f, sz * 0.08f));
        rTmp4.set(cx - r * 0.88f, cy - r * 0.68f, cx + r * 0.88f, cy + r * 0.68f);
        c.drawRoundRect(rTmp4, r * 0.18f, r * 0.18f, strokePaint);
        fillPaint.setShader(null);
        fillPaint.setColor(0xFF7DD4FF);
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.66f, cy + r * 0.52f);
        pathTmp.lineTo(cx - r * 0.14f, cy - r * 0.12f);
        pathTmp.lineTo(cx + r * 0.24f, cy + r * 0.34f);
        pathTmp.lineTo(cx + r * 0.44f, cy + r * 0.12f);
        pathTmp.lineTo(cx + r * 0.72f, cy + r * 0.52f);
        pathTmp.close();
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setColor(0xFFFFD046);
        c.drawCircle(cx + r * 0.38f, cy - r * 0.26f, r * 0.16f, fillPaint);
    }

    private void drawOtaSyncIcon(Canvas c, float cx, float cy, float sz, int color) {
        float r = sz * 0.42f;
        float sw = Math.max(2.1f, sz * 0.095f);
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(sw);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        rTmp4.set(cx - r, cy - r, cx + r, cy + r);
        c.drawArc(rTmp4, 195f, 128f, false, strokePaint);
        c.drawArc(rTmp4, 15f, 128f, false, strokePaint);
        // Top-right arrow
        pathTmp.reset();
        pathTmp.moveTo(cx + r * 0.74f, cy - r * 0.84f);
        pathTmp.lineTo(cx + r * 0.78f, cy - r * 0.28f);
        pathTmp.lineTo(cx + r * 0.24f, cy - r * 0.32f);
        c.drawPath(pathTmp, strokePaint);
        // Bottom-left arrow
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.74f, cy + r * 0.84f);
        pathTmp.lineTo(cx - r * 0.78f, cy + r * 0.28f);
        pathTmp.lineTo(cx - r * 0.24f, cy + r * 0.32f);
        c.drawPath(pathTmp, strokePaint);
    }

    private void drawDownloadTrayIcon(Canvas c, float cx, float cy, float sz, int color) {
        float r = sz * 0.42f;
        strokePaint.setShader(null);
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(Math.max(1.8f, sz * 0.105f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        c.drawLine(cx, cy - r * 0.82f, cx, cy + r * 0.36f, strokePaint);
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.48f, cy - r * 0.08f);
        pathTmp.lineTo(cx, cy + r * 0.40f);
        pathTmp.lineTo(cx + r * 0.48f, cy - r * 0.08f);
        c.drawPath(pathTmp, strokePaint);
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.78f, cy + r * 0.46f);
        pathTmp.lineTo(cx - r * 0.78f, cy + r * 0.82f);
        pathTmp.lineTo(cx + r * 0.78f, cy + r * 0.82f);
        pathTmp.lineTo(cx + r * 0.78f, cy + r * 0.46f);
        c.drawPath(pathTmp, strokePaint);
    }

    private void drawOtaSettingsCard(Canvas c, RectF r, float rad, float padX, float txtSz) {
        int otaSt = iState[58];
        int otaProg = Math.max(0, Math.min(100, iState[59]));
        boolean highlight = (otaSt == 3 || otaSt == 4 || otaSt == 5);
        boolean isErr = (otaSt == 6);

        applyUnitShader(isErr ? settingsDangerGrad : settingsOtaBarGrad, r);
        c.drawRoundRect(r, rad, rad, fillPaint);
        fillPaint.setShader(null);

        // Live download progress bar along bottom edge of card
        if (otaSt == 4) {
            float barH = Math.max(3f, r.height() * 0.075f);
            float frac = Math.max(0.03f, otaProg / 100f);
            fillPaint.setColor(0x30FFFFFF);
            c.drawRoundRect(r.left + padX * 0.7f, r.bottom - barH - 2f, r.right - padX * 0.7f, r.bottom - 2f,
                    barH * 0.5f, barH * 0.5f, fillPaint);
            float fillW = (r.width() - padX * 1.4f) * frac;
            fillPaint.setColor(0xFF2CC8FF);
            c.drawRoundRect(r.left + padX * 0.7f, r.bottom - barH - 2f, r.left + padX * 0.7f + fillW, r.bottom - 2f,
                    barH * 0.5f, barH * 0.5f, fillPaint);
        }

        strokePaint.setShader(null);
        strokePaint.setColor(isErr ? 0x99EF5350 : (highlight ? 0xC838C8FF : 0x38FFFFFF));
        strokePaint.setStrokeWidth(Math.max(1.1f, (highlight ? 1.5f : 1.15f) * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);

        // Left glowing cyan twin-arrow sync icon
        float iconSz = Math.max(22f, Math.min(r.height() * 0.48f, 38f * sc));
        float icx = r.left + padX + iconSz * 0.46f;
        drawOtaSyncIcon(c, icx, r.centerY(), iconSz, isErr ? 0xFFFF7A88 : 0xFF75D4FF);

        // Build crisp right-hand action button label into pre-allocated StringBuilder (zero GC)
        otaSb.setLength(0);
        if (otaSt == 1) {
            otaSb.append("Checking...");
        } else if (otaSt == 2) {
            otaSb.append("Up to date");
        } else if (otaSt == 3) {
            otaSb.append("Update");
            if (strSnap[33] != null && !strSnap[33].isEmpty()) {
                otaSb.append(" v").append(strSnap[33]);
            }
        } else if (otaSt == 4) {
            otaSb.append(otaProg).append('%');
        } else if (otaSt == 5) {
            otaSb.append("Install Now");
        } else if (otaSt == 6) {
            otaSb.append("Retry");
        } else {
            otaSb.append("Check Update");
        }

        float bh = Math.max(30f, r.height() * 0.62f);
        float btnRad = Math.max(8f * sc, bh * 0.24f);
        float dlIconSz = bh * 0.44f;
        float btnGap = Math.max(6f, bh * 0.18f);
        textPaint.setTypeface(tfBold);
        textPaint.setTextSize(Math.max(12f, Math.min(bh * 0.40f, 19.5f * sc)));
        float lblW = textPaint.measureText(otaSb, 0, otaSb.length());
        float bw = Math.max(bh * 3.4f, dlIconSz + btnGap + lblW + bh * 0.96f);
        float bRight = r.right - padX * 0.85f;
        float bLeft = bRight - bw;
        rTmp3.set(bLeft, r.centerY() - bh * 0.5f, bRight, r.centerY() + bh * 0.5f);

        // Luminous electric-blue Check Update button with soft glow + cyan rim
        strokePaint.setColor(isErr ? 0x38EF5350 : 0x451896FF);
        strokePaint.setStrokeWidth(Math.max(4f, 6f * sc));
        c.drawRoundRect(rTmp3, btnRad, btnRad, strokePaint);

        applyUnitShader(isErr ? settingsResetConfirmGrad : settingsCheckBtnGrad, rTmp3);
        c.drawRoundRect(rTmp3, btnRad, btnRad, fillPaint);
        fillPaint.setShader(null);

        strokePaint.setColor(isErr ? 0xCCFF8896 : 0xEB7CD6FF);
        strokePaint.setStrokeWidth(Math.max(1.2f, 1.45f * sc));
        c.drawRoundRect(rTmp3, btnRad, btnRad, strokePaint);

        float contentW = dlIconSz + btnGap + lblW;
        float btnStart = rTmp3.centerX() - contentW * 0.5f;
        drawDownloadTrayIcon(c, btnStart + dlIconSz * 0.5f, rTmp3.centerY(), dlIconSz, 0xFFFFFFFF);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.getFontMetrics(fmTmp);
        float pillBaseY = rTmp3.centerY() - (fmTmp.ascent + fmTmp.descent) * 0.5f;
        c.drawText(otaSb, 0, otaSb.length(), btnStart + dlIconSz + btnGap, pillBaseY, textPaint);

        // Left Title + Live OTA Subtitle
        float leftX = icx + iconSz * 0.54f + Math.max(10f, padX * 0.72f);
        float textAvail = Math.max(60f, bLeft - leftX - padX * 0.75f);
        textPaint.setTypeface(tfBold);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFF3F8FF);
        textPaint.setTextSize(Math.max(13f, Math.min(r.height() * 0.275f, 21.5f * sc)));
        CharSequence ellTitle = TextUtils.ellipsize("Software Update (GitHub OTA)", textPaint, textAvail, TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ellTitle.toString(), leftX, r.top + r.height() * 0.35f);

        textPaint.setTypeface(tfRegular);
        textPaint.setColor(isErr ? 0xFFFFB4B2 : (highlight ? 0xFF8BE2FF : 0xFF8496B0));
        textPaint.setTextSize(Math.max(11f, Math.min(r.height() * 0.21f, 16.5f * sc)));
        String sub = (strSnap[34] != null && !strSnap[34].isEmpty()) ? strSnap[34] : "GitHub OTA · Tap to check";
        CharSequence ellSub = TextUtils.ellipsize(sub, textPaint, textAvail, TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ellSub.toString(), leftX, r.top + r.height() * 0.68f);
    }

    // -------------------------------------------------------------------------
    // Overlays: All Apps Drawer & App Picker
    // -------------------------------------------------------------------------

    private void drawOverlay(Canvas canvas, int overlayCode) {
        fillPaint.setShader(null);
        fillPaint.setColor(0xBC000000);
        canvas.drawRect(rects[2], 0, getWidth(), getHeight(), fillPaint);

        setRect(rTmp, 344);
        float panelRad = Math.max(14f * sc, rTmp.height() * 0.028f);
        fillPaint.setColor(0xF2090C11);
        canvas.drawRoundRect(rTmp, panelRad, panelRad, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0x3CFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.2f, 1.3f * sc));
        canvas.drawRoundRect(rTmp, panelRad, panelRad, strokePaint);

        String title;
        if (overlayCode == 2) title = "All Apps  (Long-press to pin to Grid)";
        else if (overlayCode == 3) title = "Select App - Home Slot " + (iState[2] + 1) + " / 7";
        else if (overlayCode == 4) title = "Select App - Page 3 Slot " + (iState[2] + 1) + " / 7";
        else if (overlayCode == 5) title = "Select Android DSP / Equalizer App";
        else if (overlayCode == 6) title = "Select GPS / Map App  (Google Maps, iGO, Waze, Sygic...)";
        else title = "Select Car BT / Phone App";

        setRect(rTmp2, 348);
        fillPaint.setShader(null);
        fillPaint.setColor(0x1EFFFFFF);
        canvas.drawCircle(rTmp2.centerX(), rTmp2.centerY(), rTmp2.width() * 0.43f, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0x36FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
        canvas.drawCircle(rTmp2.centerX(), rTmp2.centerY(), rTmp2.width() * 0.43f, strokePaint);
        strokePaint.setColor(0xF0FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.8f, rTmp2.width() * 0.042f));
        float xr = rTmp2.width() * 0.16f;
        canvas.drawLine(rTmp2.centerX() - xr, rTmp2.centerY() - xr, rTmp2.centerX() + xr, rTmp2.centerY() + xr, strokePaint);
        canvas.drawLine(rTmp2.centerX() + xr, rTmp2.centerY() - xr, rTmp2.centerX() - xr, rTmp2.centerY() + xr, strokePaint);

        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setTypeface(tfBold);
        textPaint.setColor(0xFFFFFFFF);
        float titleSz = Math.min(rTmp2.height() * 0.46f, 32f * sc);
        textPaint.setTextSize(titleSz);
        canvasDrawCenteredText(canvas, title, rects[352], rTmp2.centerY());
        textPaint.setTypeface(tfRegular);

        strokePaint.setColor(0x22FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
        canvas.drawLine(rTmp.left + 18f * sc, rects[353] - 6f * sc, rTmp.right - 18f * sc, rects[353] - 6f * sc, strokePaint);

        setRect(rTmp, 352);
        canvas.save();
        canvas.clipRect(rTmp);
        canvas.translate(0f, -fState[1]);
        drawAppGridContent(canvas, rTmp);
        canvas.restore();
    }

    private void drawAppGridContent(Canvas canvas, RectF content) {
        List<SystemBridge.AppEntry> apps = bridge.getInstalledApps();
        int cols = Math.max(1, iState[28]);
        int extra = iState[29];
        float cellW = content.width() / cols;
        // Use Rust's exact cell height so touch hit-testing and visuals stay 100% aligned across all screens
        float cellH = Math.max(40f, fState[7]);
        float scrollY = fState[1];
        int total = apps.size() + extra;

        int firstRow = Math.max(0, (int) (scrollY / cellH) - 1);
        int lastRow = Math.min((total + cols - 1) / cols, (int) ((scrollY + content.height()) / cellH) + 2);

        float padX = cellW * 0.055f;
        float padY = cellH * 0.052f;
        float tileW = cellW - padX * 2f;
        float tileH = cellH - padY * 2f;
        float tileRad = tileH * 0.13f;
        float iconSz = Math.min(tileW * 0.50f, tileH * 0.54f);
        float lblSz = Math.min(tileH * 0.145f, tileW * 0.135f);

        for (int row = firstRow; row < lastRow; row++) {
            for (int col = 0; col < cols; col++) {
                int idx = row * cols + col;
                if (idx >= total) break;
                float cx = content.left + col * cellW;
                float cy = content.top + row * cellH;
                float tx0 = cx + padX;
                float ty0 = cy + padY;
                float tx1 = tx0 + tileW;
                float ty1 = ty0 + tileH;

                // Subtle automotive smoked-glass touch card per app slot
                rTmp3.set(tx0, ty0, tx1, ty1);
                fillPaint.setShader(null);
                fillPaint.setColor((extra > 0 && idx == 0) ? 0x1EE53935 : 0x12FFFFFF);
                canvas.drawRoundRect(rTmp3, tileRad, tileRad, fillPaint);
                strokePaint.setShader(null);
                strokePaint.setColor((extra > 0 && idx == 0) ? 0x55EF5350 : 0x20FFFFFF);
                strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
                canvas.drawRoundRect(rTmp3, tileRad, tileRad, strokePaint);

                float iconTop = ty0 + tileH * 0.13f;
                rTmp2.set(
                        tx0 + (tileW - iconSz) * 0.5f,
                        iconTop,
                        tx0 + (tileW + iconSz) * 0.5f,
                        iconTop + iconSz);

                String lbl;
                if (extra > 0 && idx == 0) {
                    fillPaint.setColor(0x36E53935);
                    canvas.drawRoundRect(rTmp2, iconSz * 0.22f, iconSz * 0.22f, fillPaint);
                    strokePaint.setColor(0xDCEF5350);
                    strokePaint.setStrokeWidth(Math.max(2.0f, iconSz * 0.045f));
                    float xr = iconSz * 0.21f;
                    canvas.drawLine(rTmp2.centerX() - xr, rTmp2.centerY() - xr, rTmp2.centerX() + xr, rTmp2.centerY() + xr, strokePaint);
                    canvas.drawLine(rTmp2.centerX() + xr, rTmp2.centerY() - xr, rTmp2.centerX() - xr, rTmp2.centerY() + xr, strokePaint);
                    lbl = "Remove Slot";
                } else if (extra > 0 && idx == 1) {
                    drawSettingsGearIcon(canvas, rTmp2, false);
                    lbl = "Settings";
                } else {
                    SystemBridge.AppEntry app = apps.get(idx - extra);
                    lbl = app.label;
                    Bitmap icon = bridge.getAppIcon(app.packageName);
                    if (icon != null && !icon.isRecycled()) {
                        canvas.drawBitmap(icon, null, rTmp2, bmpPaint);
                    } else {
                        drawFallbackAppIcon(canvas, rTmp2, app.label);
                    }
                }

                textPaint.setTypeface(tfRegular);
                textPaint.setTextAlign(Paint.Align.CENTER);
                textPaint.setColor(0xF2F2F6FA);
                textPaint.setTextSize(lblSz);
                CharSequence ell = TextUtils.ellipsize(lbl, textPaint, Math.max(24f, tileW - 14f * sc), TextUtils.TruncateAt.END);
                canvas.drawText(ell, 0, ell.length(), cx + cellW * 0.5f, ty1 - tileH * 0.11f, textPaint);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Minimalist Volume OSD (Standard Edition), Toast, and Smoked-Glass Buttons
    // -------------------------------------------------------------------------

    private void drawVolumeOsd(Canvas c) {
        int volPct = Math.max(0, Math.min(400, iState[19]));
        int maxVolPct = Math.max(100, Math.min(400, iState[60]));
        boolean isBoost = volPct > 100;
        boolean isHighBoost = volPct >= 250;

        float w = (isBoost ? 292f : 268f) * sc;
        float h = 48f * sc;
        float x = rects[2] + (getWidth() - rects[2] - w) * 0.5f;
        float y = 20f * sc;
        float alpha = Math.max(0f, Math.min(1f, fState[6] / 0.35f));
        int bgA = Math.round(224f * alpha);
        int brA = Math.round((isBoost ? 190f : 72f) * alpha);
        int fgA = Math.round(255f * alpha);
        int trA = Math.round(54f * alpha);
        int accentRgb = isHighBoost ? 0xFF6D3B : (isBoost ? 0xFFA726 : 0x38B6FF);

        rTmp.set(x, y, x + w, y + h);
        fillPaint.setShader(null);
        fillPaint.setColor((bgA << 24) | 0x0A0D12);
        c.drawRoundRect(rTmp, 12f * sc, 12f * sc, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor((brA << 24) | (isBoost ? accentRgb : 0xFFFFFF));
        strokePaint.setStrokeWidth(Math.max(1f, (isBoost ? 1.6f : 1.2f) * sc));
        c.drawRoundRect(rTmp, 12f * sc, 12f * sc, strokePaint);

        timeSb.setLength(0);
        timeSb.append("VOL ").append(volPct).append('%');
        textPaint.setTypeface(isBoost ? tfBold : tfRegular);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor((fgA << 24) | (isBoost ? accentRgb : 0xFFFFFF));
        textPaint.setTextSize(15.5f * sc);
        textPaint.getFontMetrics(fmTmp);
        float baseY = rTmp.centerY() - (fmTmp.ascent + fmTmp.descent) * 0.5f;
        c.drawText(timeSb, 0, timeSb.length(), x + 16f * sc, baseY, textPaint);
        textPaint.setTypeface(tfRegular);

        float bx = x + 110f * sc;
        float bw = w - 128f * sc;
        float barH = 2.4f * sc;
        float cy = rTmp.centerY();
        fillPaint.setColor((trA << 24) | 0xFFFFFF);
        c.drawRoundRect(bx, cy - barH, bx + bw, cy + barH, barH, barH, fillPaint);

        if (maxVolPct > 100 && isBoost) {
            // Adaptive two-zone bar scaled to this device's Over-Volume ceiling (150%/200%/300%/400%)
            float normSplit = 100f / (float) maxVolPct;
            float splitX = bx + bw * normSplit;
            fillPaint.setColor((fgA << 24) | 0x38B6FF);
            c.drawRoundRect(bx, cy - barH, splitX, cy + barH, barH, barH, fillPaint);

            float totalFrac = Math.min(1f, volPct / (float) maxVolPct);
            float fillEndX = bx + bw * totalFrac;
            if (fillEndX > splitX) {
                fillPaint.setColor((fgA << 24) | accentRgb);
                c.drawRoundRect(splitX, cy - barH, fillEndX, cy + barH, barH, barH, fillPaint);
            }
            // Subtle crisp tick marking the 100% native ceiling
            fillPaint.setColor((fgA << 24) | 0xFFFFFF);
            c.drawRect(splitX - 1f, cy - barH * 2.1f, splitX + 1f, cy + barH * 2.1f, fillPaint);
        } else {
            float frac = Math.min(1f, volPct / 100f);
            fillPaint.setColor((fgA << 24) | 0x38B6FF);
            if (bw * frac > 0.5f) {
                c.drawRoundRect(bx, cy - barH, bx + bw * frac, cy + barH, barH, barH, fillPaint);
            }
        }
    }

    private void drawToast(Canvas c, String msg, float alpha) {
        textPaint.setTextSize(17f * sc);
        textPaint.setTextAlign(Paint.Align.CENTER);
        float tw = textPaint.measureText(msg) + 46f * sc;
        float th = 42f * sc;
        float cx = rects[2] + (getWidth() - rects[2]) * 0.5f;
        float by = getHeight() - 88f * sc;
        rTmp.set(cx - tw * 0.5f, by - th * 0.5f, cx + tw * 0.5f, by + th * 0.5f);

        int a = Math.round(alpha * 228f);
        fillPaint.setColor((a << 24) | 0x0A0D12);
        c.drawRoundRect(rTmp, 10f * sc, 10f * sc, fillPaint);
        strokePaint.setColor((Math.round(alpha * 120f) << 24) | 0xFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.2f * sc));
        c.drawRoundRect(rTmp, 10f * sc, 10f * sc, strokePaint);

        textPaint.setColor((a << 24) | 0xFFFFFF);
        canvasDrawCenteredText(c, msg, cx, by);
    }

    private void drawGlassButton(Canvas c, RectF r, String label, boolean active, boolean primary) {
        float rad = r.height() * 0.20f;
        fillPaint.setShader(null);
        if (primary) {
            fillPaint.setColor(0x3CFFFFFF);
        } else {
            fillPaint.setColor(active ? 0x3238B6FF : 0x1EFFFFFF);
        }
        c.drawRoundRect(r, rad, rad, fillPaint);

        strokePaint.setColor(primary ? 0xC8FFFFFF : (active ? 0xB838B6FF : 0x38FFFFFF));
        strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);

        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(0xFFFFFFFF);
        float maxTextSz = Math.min(r.height() * 0.32f, 30f * sc);
        textPaint.setTextSize(maxTextSz);
        float availW = Math.max(20f, r.width() - 24f * sc);
        float measured = textPaint.measureText(label);
        if (measured > availW && measured > 1f) {
            textPaint.setTextSize(Math.max(12f * sc, maxTextSz * (availW / measured)));
        }
        CharSequence ell = TextUtils.ellipsize(label, textPaint, availW, TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ell.toString(), r.centerX(), r.centerY());
    }

    private void formatDbValue(int db, boolean includeUnit) {
        timeSb.setLength(0);
        if (db > 0) timeSb.append('+');
        timeSb.append(db);
        if (includeUnit) timeSb.append("dB");
    }

    private void formatTimeSeconds(int totalSec, boolean unknown) {
        timeSb.setLength(0);
        if (unknown) {
            timeSb.append("--:--");
            return;
        }
        int s = Math.max(0, totalSec);
        int hrs = s / 3600;
        int mins = (s % 3600) / 60;
        int secs = s % 60;
        if (hrs > 0) {
            timeSb.append(hrs).append(':');
            if (mins < 10) timeSb.append('0');
        }
        timeSb.append(mins).append(':');
        if (secs < 10) timeSb.append('0');
        timeSb.append(secs);
    }

    private void canvasDrawCenteredText(Canvas c, String text, float cx, float cy) {
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) * 0.5f;
        c.drawText(text, cx, baseline, textPaint);
    }

    private void setRect(RectF dst, int idx) {
        dst.set(rects[idx], rects[idx + 1], rects[idx] + rects[idx + 2], rects[idx + 1] + rects[idx + 3]);
    }
}
