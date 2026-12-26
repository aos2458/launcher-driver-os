package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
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
    private static final String[] COMPASS_DIRS = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};

    private final SystemBridge bridge;
    private final ActionDispatcher dispatcher;
    private final float density;

    // Pre-allocated JNI transfer buffers (0 allocations per frame)
    private final float[] rects = new float[460];
    private final float[] fState = new float[16];
    private final int[] iState = new int[58];
    private final float[] settingsItems = new float[160];
    private int settingsItemCount = 0;

    // Cached strings snapshot
    private final String[] strSnap = new String[30];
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
    private final RectF rTmp = new RectF();
    private final RectF rTmp2 = new RectF();
    private final RectF rTmp3 = new RectF();
    private final Path pathTmp = new Path();
    private final Path glossClipPath = new Path();
    private final Path eqCurvePath = new Path();
    private final StringBuilder timeSb = new StringBuilder(10);
    private final StringBuilder weatherMetaSb = new StringBuilder(16);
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
    // Pre-baked 2010-2018 Pioneer AVIC / Kenwood DNX glossy 3D weather shaders (zero per-frame allocs)
    private final LinearGradient[] weatherSkyGrads = new LinearGradient[5];
    private LinearGradient weatherGlassGlossGrad;
    private RadialGradient sunSphereGrad;
    private RadialGradient hotSunSphereGrad;
    private LinearGradient cloudLightGrad;
    private LinearGradient cloudDarkGrad;
    private LinearGradient cloudBackGrad;
    private LinearGradient moonSphereGrad;
    private LinearGradient rainDropGrad;
    private LinearGradient boltGoldGrad;
    private LinearGradient frostCrystalGrad;
    private LinearGradient windChromeGrad;

    // Viewport-proportional scale unit (h / 720f) so strokes/radii/text scale identically at any resolution
    private float sc = 1f;

    private long lastTickMs = 0L;
    private boolean animScheduled = false;
    private boolean hostResumed = true;
    private boolean weatherAnimScheduled = false;

    private final Runnable weatherAnimRunnable = new Runnable() {
        @Override
        public void run() {
            weatherAnimScheduled = false;
            if (shouldAnimateWeather()) {
                invalidate();
            }
        }
    };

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
        float dockIconBot = dockIconTop + rects[135] * 0.49f;
        carPlayDockGrad = new LinearGradient(
                0, dockIconTop, 0, Math.max(dockIconTop + 1f, dockIconBot),
                0xFF28DB3B, 0xFF04B918, Shader.TileMode.CLAMP);
        gearDockGrad = new LinearGradient(
                0, dockIconTop, 0, Math.max(dockIconTop + 1f, dockIconBot),
                0xFFCFD6DE, 0xFF8C96A2, Shader.TileMode.CLAMP);

        float eqTop = rects[361] + rects[363] * 0.10f;
        float eqBot = rects[361] + rects[363] * 0.885f;
        eqFillGrad = new LinearGradient(
                0, eqTop, 0, Math.max(eqTop + 1f, eqBot),
                0x3638B6FF, 0x02000000, Shader.TileMode.CLAMP);

        // Pre-baked 2010-2018 Pioneer AVIC / Kenwood DNX glossy LCD & 3D shaded weather icon shaders
        float wl = rects[116];
        float wt = rects[117];
        float ww = Math.max(40f, rects[118]);
        float wh = Math.max(40f, rects[119]);
        float wb = wt + wh;
        float[] skyStops = {0f, 0.54f, 1f};
        // Deep glossy automotive LCD panel backings (dark smoked metallic tone, never pastel)
        weatherSkyGrads[0] = new LinearGradient(0, wt, 0, wb, new int[]{0xE615273E, 0xEE0B1420, 0xF5070A10}, skyStops, Shader.TileMode.CLAMP); // Clear Day
        weatherSkyGrads[1] = new LinearGradient(0, wt, 0, wb, new int[]{0xEC0E1930, 0xF2080E1B, 0xF805070C}, skyStops, Shader.TileMode.CLAMP); // Clear Night
        weatherSkyGrads[2] = new LinearGradient(0, wt, 0, wb, new int[]{0xE81A2430, 0xF00E151E, 0xF6070A0F}, skyStops, Shader.TileMode.CLAMP); // Cloud/Rain/Storm/Fog
        weatherSkyGrads[3] = new LinearGradient(0, wt, 0, wb, new int[]{0xE82A1A0E, 0xF0170E09, 0xF6090706}, skyStops, Shader.TileMode.CLAMP); // Hot Weather
        weatherSkyGrads[4] = new LinearGradient(0, wt, 0, wb, new int[]{0xE80F2435, 0xF0091622, 0xF6060B12}, skyStops, Shader.TileMode.CLAMP); // Cold/Snow/Wind

        // Signature 2010-2018 curved upper glass specular reflection sheen
        weatherGlassGlossGrad = new LinearGradient(
                0, wt, 0, wt + wh * 0.48f,
                new int[]{0x22FFFFFF, 0x0CFFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.62f, 1f},
                Shader.TileMode.CLAMP);

        // Icon-local 3D glossy shaders anchored to weather glyph center
        float wp = ww * 0.062f;
        float gR = Math.max(12f, Math.min(wh * 0.220f, ww * 0.145f));
        float gCx = wl + wp + gR * 1.08f;
        float gCy = wt + wh * 0.395f;

        sunSphereGrad = new RadialGradient(
                gCx - gR * 0.18f, gCy - gR * 0.20f, Math.max(4f, gR * 0.80f),
                new int[]{0xFFFFF8C2, 0xFFFFD000, 0xFFE68400},
                new float[]{0f, 0.56f, 1f},
                Shader.TileMode.CLAMP);
        hotSunSphereGrad = new RadialGradient(
                gCx - gR * 0.18f, gCy - gR * 0.20f, Math.max(4f, gR * 0.80f),
                new int[]{0xFFFFF9C4, 0xFFFF9800, 0xFFD84315},
                new float[]{0f, 0.52f, 1f},
                Shader.TileMode.CLAMP);
        cloudLightGrad = new LinearGradient(
                0, gCy - gR * 0.85f, 0, gCy + gR * 0.55f,
                new int[]{0xFFFFFFFF, 0xFFE3ECF5, 0xFF9EB0C5},
                new float[]{0f, 0.54f, 1f},
                Shader.TileMode.CLAMP);
        cloudDarkGrad = new LinearGradient(
                0, gCy - gR * 0.85f, 0, gCy + gR * 0.55f,
                new int[]{0xFFA2B3C6, 0xFF6B7F96, 0xFF3A495C},
                new float[]{0f, 0.50f, 1f},
                Shader.TileMode.CLAMP);
        cloudBackGrad = new LinearGradient(
                0, gCy - gR * 0.90f, 0, gCy + gR * 0.40f,
                new int[]{0xFFC0CEDC, 0xFF8395A8, 0xFF536375},
                new float[]{0f, 0.52f, 1f},
                Shader.TileMode.CLAMP);
        moonSphereGrad = new LinearGradient(
                gCx - gR * 0.70f, gCy - gR * 0.80f, gCx + gR * 0.70f, gCy + gR * 0.80f,
                new int[]{0xFFFFFFFF, 0xFFD7E4F4, 0xFF8FA5BE},
                new float[]{0f, 0.55f, 1f},
                Shader.TileMode.CLAMP);
        rainDropGrad = new LinearGradient(
                0, gCy + gR * 0.15f, 0, gCy + gR * 0.98f,
                new int[]{0xFFA8ECFF, 0xFF28B8FF, 0xFF0074C8},
                new float[]{0f, 0.50f, 1f},
                Shader.TileMode.CLAMP);
        boltGoldGrad = new LinearGradient(
                0, gCy + gR * 0.08f, 0, gCy + gR * 1.02f,
                new int[]{0xFFFFFFDC, 0xFFFFD600, 0xFFF57F17},
                new float[]{0f, 0.45f, 1f},
                Shader.TileMode.CLAMP);
        frostCrystalGrad = new LinearGradient(
                0, gCy - gR * 0.90f, 0, gCy + gR * 0.90f,
                new int[]{0xFFFFFFFF, 0xFF8EE2FF, 0xFF0091DC},
                new float[]{0f, 0.52f, 1f},
                Shader.TileMode.CLAMP);
        windChromeGrad = new LinearGradient(
                0, gCy - gR * 0.65f, 0, gCy + gR * 0.65f,
                new int[]{0xFFFFFFFF, 0xFFCDE0F2, 0xFF6BAEE0},
                new float[]{0f, 0.55f, 1f},
                Shader.TileMode.CLAMP);
    }

    public void setHostResumed(boolean resumed) {
        this.hostResumed = resumed;
        if (!resumed) {
            removeCallbacks(weatherAnimRunnable);
            weatherAnimScheduled = false;
        } else {
            scheduleWeatherTickIfNeeded();
        }
    }

    private boolean shouldAnimateWeather() {
        return hostResumed
                && isAttachedToWindow()
                && iState[32] == 0
                && iState[1] == 0
                && fState[0] < 0.95f;
    }

    private void scheduleWeatherTickIfNeeded() {
        if (!animScheduled && !weatherAnimScheduled && shouldAnimateWeather()) {
            weatherAnimScheduled = true;
            postDelayed(weatherAnimRunnable, 33L);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(frameRunnable);
        removeCallbacks(weatherAnimRunnable);
        animScheduled = false;
        weatherAnimScheduled = false;
        super.onDetachedFromWindow();
    }

    public void setAlbumArt(Bitmap bmp) {
        this.albumArtBitmap = bmp;
        invalidate();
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
            bridge.prewarmIcons(homePkgs);
        }
        if (iState[1] == 1) {
            settingsItemCount = NativeBridge.nativeGetSettingsItems(settingsItems) / 5;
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
        albumArtBitmap = null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int act;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: act = 0; break;
            case MotionEvent.ACTION_MOVE: act = 1; break;
            case MotionEvent.ACTION_UP: act = 2; break;
            default: act = 3; break;
        }
        long now = SystemClock.uptimeMillis();
        NativeBridge.nativeOnTouch(act, event.getX(), event.getY(), now);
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

        // 1. Background Layer (Pure Black #000000 by default on first launch)
        int bgMode = iState[5];
        if (bgMode == 0) {
            canvas.drawColor(Color.BLACK);
        } else if (bgMode == 5) {
            canvas.drawColor(iState[6] | 0xFF000000);
        } else if (bgBitmap != null && !bgBitmap.isRecycled()) {
            rTmp.set(0, 0, w, h);
            canvas.drawBitmap(bgBitmap, null, rTmp, bmpPaint);
        } else {
            canvas.drawColor(Color.BLACK);
        }

        // 2. 5-Button Icon-Only Left Capacitive Rail
        drawLeftRail(canvas);

        // 3. Top Header Bar (Pioneer logo left + Date/Clock flush far-right)
        drawTopBar(canvas);

        // 4. Swipable 3-Page Viewport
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

        // 5. Bottom Pagination Bar (3 Dots left, < 1/3 > right)
        drawBottomBar(canvas);

        // 6. Active Modal Overlay (Settings / All Apps / App Picker)
        int overlay = iState[1];
        if (overlay != 0) {
            drawOverlay(canvas, overlay);
        }

        // 7. Volume OSD & Toast
        if (fState[6] > 0f) {
            drawVolumeOsd(canvas);
        }
        if (fState[5] > 0f && strSnap[13] != null && !strSnap[13].isEmpty()) {
            drawToast(canvas, strSnap[13], Math.min(1f, fState[5] * 2.5f));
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

    private static int weatherSubtitleColor(int cond) {
        switch (cond) {
            case 7: return 0xF0FFD84A; // Classic 2012 amber-gold storm alert
            case 9: return 0xF0FFB35C; // Classic warm amber heat
            case 5:
            case 6:
            case 8:
            case 10:
            case 11: return 0xEB7DD6FF; // Classic glossy Holo/Pioneer cyan-blue
            default: return 0xDEB4CCE0; // Classic metallic silver-blue
        }
    }

    private static int weatherSkyIndex(int cond) {
        switch (cond) {
            case 0: return 0; // Deep glossy daytime sky
            case 1: return 1; // Deep obsidian night LCD
            case 9: return 3; // Deep warm dark bronze
            case 8:
            case 10:
            case 11: return 4; // Deep icy steel-blue
            default: return 2; // Brushed dark gunmetal cloud/rain/storm
        }
    }

    private static float computeLightningFlash(float t) {
        float cycle = t % 4.8f;
        if (cycle < 0.08f) {
            return cycle / 0.08f;
        } else if (cycle < 0.15f) {
            return (0.15f - cycle) / 0.07f * 0.55f;
        } else if (cycle < 0.22f) {
            return 0f;
        } else if (cycle < 0.29f) {
            return (cycle - 0.22f) / 0.07f;
        } else if (cycle < 0.52f) {
            float decay = (0.52f - cycle) / 0.23f;
            return decay * decay;
        }
        return 0f;
    }

    private void drawStatusCards(Canvas canvas) {
        float upperH = rects[91];
        float rad = upperH * 0.038f;

        // Card 1: Live Dynamic Weather Hero Widget (adapts atmosphere, particles & glyphs to real conditions)
        setRect(rTmp, 116);
        drawWeatherCard(canvas, rTmp, rad);
        scheduleWeatherTickIfNeeded();

        // Card 2: Bluetooth Status (full-width device name, duplicate square phone button removed)
        setRect(rTmp, 120);
        float c3h = rTmp.height();
        drawSmokedGlass(canvas, rTmp, rad, tileGlassGrad, 0x32FFFFFF);

        boolean btConnected = iState[11] == 1;
        float c3p = c3h * 0.20f;
        float bx = rTmp.left + c3p + c3h * 0.10f;
        float by = rTmp.top + c3h * 0.35f;
        drawBluetoothGlyph(canvas, bx, by, c3h * 0.20f, btConnected ? 0xFF00ACFD : 0xB82E96D8);
        drawBatteryAndSignal(canvas, bx + c3h * 0.34f, by, c3h * 0.16f, btConnected, iState[12], iState[50]);

        float btTextW = Math.max(40f, rTmp.width() - c3p * 2.0f);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(btConnected ? 0xFF0EDCF7 : 0xCC6CC8EA);
        textPaint.setTextSize(c3h * 0.30f);
        CharSequence ellBt = TextUtils.ellipsize(strSnap[5], textPaint, btTextW, TextUtils.TruncateAt.END);
        canvas.drawText(ellBt, 0, ellBt.length(), rTmp.left + c3p, rTmp.bottom - c3h * 0.17f, textPaint);

        // Card 3: Recent Call + Red Handset & Left-Arrow Missed-Call Glyph + Square Phone Button
        setRect(rTmp, 124);
        float c4h = rTmp.height();
        drawSmokedGlass(canvas, rTmp, rad, tileGlassGrad, 0x32FFFFFF);
        setRect(rTmp2, 128);
        drawSquarePhoneButton(canvas, rTmp2);

        float c4p = c3p;
        float callTextW = Math.max(40f, rTmp2.left - rTmp.left - c4p * 1.4f);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xF8FFFFFF);
        textPaint.setTextSize(c4h * 0.32f);
        CharSequence ellNum = TextUtils.ellipsize(strSnap[6], textPaint, callTextW, TextUtils.TruncateAt.END);
        canvas.drawText(ellNum, 0, ellNum.length(), rTmp.left + c4p, rTmp.top + c4h * 0.43f, textPaint);

        float subY = rTmp.top + c4h * 0.80f;
        float dateX = rTmp.left + c4p;
        if (iState[13] == 3 || iState[13] == 0) {
            float mr = c4h * 0.125f;
            drawMissedCallGlyph(canvas, dateX + mr * 1.15f, subY - mr * 0.65f, mr);
            dateX += mr * 3.1f;
        }
        textPaint.setColor(0xCCD2DAE4);
        textPaint.setTextSize(c4h * 0.25f);
        CharSequence ellDate = TextUtils.ellipsize(strSnap[7], textPaint, Math.max(30f, rTmp2.left - dateX - c4p * 0.6f), TextUtils.TruncateAt.END);
        canvas.drawText(ellDate, 0, ellDate.length(), dateX, subY, textPaint);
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

    private void drawWeatherCard(Canvas canvas, RectF card, float rad) {
        int cond = Math.max(0, Math.min(11, iState[9]));
        boolean isDay = iState[52] == 1;
        int windKmh = iState[53];
        int humidity = iState[54];
        int feelsDisp = iState[55];
        int wmo = iState[56];
        boolean hasData = iState[57] == 1;
        boolean useCelsius = iState[18] == 1;

        float t = (SystemClock.uptimeMillis() % 600000L) / 1000f;
        float flash = (cond == 7) ? computeLightningFlash(t) : 0f;

        float wH = card.height();
        float wp = card.width() * 0.062f;
        float sepY = card.bottom - wH * 0.245f;

        // 1. Classic 2010-2018 Pioneer AVIC / Kenwood DNX Deep Glossy Dark LCD Panel
        LinearGradient skyGrad = weatherSkyGrads[weatherSkyIndex(cond)];
        if (skyGrad == null) skyGrad = tileGlassGrad;
        fillPaint.setShader(skyGrad);
        canvas.drawRoundRect(card, rad, rad, fillPaint);
        fillPaint.setShader(null);

        // Signature 2010-2018 curved upper glass specular reflection sheen (clipped to rounded card)
        if (weatherGlassGlossGrad != null) {
            canvas.save();
            glossClipPath.reset();
            glossClipPath.addRoundRect(card, rad, rad, Path.Direction.CW);
            canvas.clipPath(glossClipPath);

            pathTmp.reset();
            pathTmp.moveTo(card.left, card.top);
            pathTmp.lineTo(card.right, card.top);
            pathTmp.lineTo(card.right, card.top + wH * 0.34f);
            pathTmp.quadTo(card.centerX(), card.top + wH * 0.50f, card.left, card.top + wH * 0.42f);
            pathTmp.close();
            fillPaint.setShader(weatherGlassGlossGrad);
            canvas.drawPath(pathTmp, fillPaint);
            fillPaint.setShader(null);

            // Subtle dark bottom bezel band beneath the etched groove
            fillPaint.setColor(0x38000000);
            canvas.drawRect(card.left, sepY, card.right, card.bottom, fillPaint);
            canvas.restore();
        }

        // Classic 2010-2018 recessed metallic bevel border (brighter top chrome lip + crisp outer border)
        strokePaint.setShader(null);
        strokePaint.setColor(0x3CFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
        canvas.drawRoundRect(card, rad, rad, strokePaint);
        strokePaint.setColor(0x4CFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.0f * sc));
        canvas.drawLine(card.left + rad * 0.9f, card.top + 1.2f, card.right - rad * 0.9f, card.top + 1.2f, strokePaint);

        // 2. Dimensional 2010-2018 Glossy 3D Skeuomorphic Weather Icon (left zone)
        float glyphR = Math.min(wH * 0.220f, card.width() * 0.145f);
        float glyphCx = card.left + wp + glyphR * 1.08f;
        float glyphCy = card.top + wH * 0.395f;
        drawWeatherGlyph(canvas, glyphCx, glyphCy, glyphR, cond, isDay, windKmh, t, flash);

        // 3. Embossed 2010-2018 Crisp Temperature & Condition Readout (with subtle 1.5px dark LCD drop shadow)
        float wx = glyphCx + glyphR * 1.44f;
        float shDy = Math.max(1.2f, 1.5f * sc);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setTypeface(tfRegular);
        textPaint.setTextSize(wH * 0.345f);
        float numY = card.top + wH * 0.465f;
        timeSb.setLength(0);
        timeSb.append(iState[8]);
        textPaint.setColor(0xB8000000);
        canvas.drawText(timeSb, 0, timeSb.length(), wx, numY + shDy, textPaint);
        textPaint.setColor(0xFFFFFFFF);
        canvas.drawText(timeSb, 0, timeSb.length(), wx, numY, textPaint);
        float numW = textPaint.measureText(timeSb, 0, timeSb.length());

        String tempUnit = useCelsius ? "°C" : "°F";
        textPaint.setTextSize(wH * 0.205f);
        float unitX = wx + numW + wH * 0.015f;
        textPaint.setColor(0xA8000000);
        canvas.drawText(tempUnit, unitX, numY + shDy, textPaint);
        textPaint.setColor(0xECE6EFF8);
        canvas.drawText(tempUnit, unitX, numY, textPaint);
        float tempRight = unitX + textPaint.measureText(tempUnit) + wH * 0.06f;

        // Quiet embossed live instrument telemetry flush top-right (RH / Wind / Feels)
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
        float metaRight = card.right - wp;
        float condMaxW = Math.max(40f, card.right - wx - wp);
        if (weatherMetaSb.length() > 0) {
            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setTextSize(wH * 0.102f);
            float metaW = textPaint.measureText(weatherMetaSb, 0, weatherMetaSb.length());
            float metaY;
            if (metaRight - metaW > tempRight) {
                metaY = card.top + wH * 0.225f;
            } else {
                metaY = card.top + wH * 0.645f;
                condMaxW = Math.max(40f, metaRight - metaW - wx - wH * 0.05f);
            }
            textPaint.setColor(0xA0000000);
            canvas.drawText(weatherMetaSb, 0, weatherMetaSb.length(), metaRight, metaY + shDy * 0.8f, textPaint);
            textPaint.setColor(0xCCB4C6D8);
            canvas.drawText(weatherMetaSb, 0, weatherMetaSb.length(), metaRight, metaY, textPaint);
        }

        String condLabel = weatherConditionLabel(cond, wmo, iState[8], useCelsius, windKmh);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setTextSize(wH * 0.125f);
        CharSequence ellCond = TextUtils.ellipsize(condLabel, textPaint, condMaxW, TextUtils.TruncateAt.END);
        textPaint.setColor(0xB0000000);
        canvas.drawText(ellCond, 0, ellCond.length(), wx, card.top + wH * 0.645f + shDy * 0.85f, textPaint);
        textPaint.setColor(weatherSubtitleColor(cond));
        canvas.drawText(ellCond, 0, ellCond.length(), wx, card.top + wH * 0.645f, textPaint);

        // 4. Classic 2010-2018 2px Etched Bevel Groove Divider (dark groove + bright lower highlight)
        strokePaint.setShader(null);
        strokePaint.setStrokeWidth(Math.max(1f, 1.0f * sc));
        strokePaint.setColor(0x90000000);
        canvas.drawLine(card.left + wp * 0.65f, sepY, card.right - wp * 0.65f, sepY, strokePaint);
        strokePaint.setColor(0x24FFFFFF);
        canvas.drawLine(card.left + wp * 0.65f, sepY + Math.max(1f, 1.1f * sc), card.right - wp * 0.65f, sepY + Math.max(1f, 1.1f * sc), strokePaint);

        String locStr = strSnap[4].isEmpty() ? "Your Location" : strSnap[4];
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setTextSize(wH * 0.130f);
        CharSequence ellLoc = TextUtils.ellipsize(locStr, textPaint, Math.max(40f, card.width() - wp * 2f), TextUtils.TruncateAt.END);
        textPaint.setColor(0xB0000000);
        canvas.drawText(ellLoc, 0, ellLoc.length(), card.left + wp, card.bottom - wH * 0.085f + shDy * 0.8f, textPaint);
        textPaint.setColor(0xECE2EAF4);
        canvas.drawText(ellLoc, 0, ellLoc.length(), card.left + wp, card.bottom - wH * 0.085f, textPaint);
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

    private void drawSculptedCloud(Canvas c, float cx, float cy, float r, LinearGradient fillGrad, int rimHighlight) {
        // Classic 2010-2018 3D puffy shaded cloud with dark drop shadow & top glass specular rim
        float shOff = Math.max(1.6f, r * 0.09f);
        pathTmp.reset();
        pathTmp.moveTo(cx - r * 0.74f, cy + r * 0.44f);
        pathTmp.cubicTo(cx - r * 1.16f, cy + r * 0.44f, cx - r * 1.16f, cy - r * 0.18f, cx - r * 0.60f, cy - r * 0.20f);
        pathTmp.cubicTo(cx - r * 0.46f, cy - r * 0.94f, cx + r * 0.38f, cy - r * 0.94f, cx + r * 0.52f, cy - r * 0.18f);
        pathTmp.cubicTo(cx + r * 1.10f, cy - r * 0.16f, cx + r * 1.12f, cy + r * 0.44f, cx + r * 0.68f, cy + r * 0.44f);
        pathTmp.close();

        // Soft dark 2012 drop shadow beneath cloud
        c.save();
        c.translate(0f, shOff);
        fillPaint.setShader(null);
        fillPaint.setColor(0x70000000);
        c.drawPath(pathTmp, fillPaint);
        c.restore();

        // 3D vertical shaded glossy body
        fillPaint.setShader(fillGrad);
        if (fillGrad == null) fillPaint.setColor(0xFFE6EEF6);
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);

        // Crisp subtle upper specular highlight & bottom shade contour
        if ((rimHighlight >>> 24) != 0) {
            strokePaint.setShader(null);
            strokePaint.setColor(rimHighlight);
            strokePaint.setStrokeWidth(Math.max(1.0f, r * 0.048f));
            c.drawPath(pathTmp, strokePaint);
        }
    }

    private void drawGlossyRaindrop(Canvas c, float cx, float cy, float r, int alpha) {
        // Authentic 2010-2018 3D glossy teardrop raindrop with white specular highlight dot
        float a = Math.max(0f, Math.min(1f, alpha / 255f));
        if (a <= 0.04f) return;
        c.save();
        c.rotate(14f, cx, cy);
        pathTmp.reset();
        pathTmp.moveTo(cx, cy - r * 1.15f);
        pathTmp.cubicTo(cx + r * 0.72f, cy - r * 0.12f, cx + r * 0.76f, cy + r * 0.85f, cx, cy + r * 0.90f);
        pathTmp.cubicTo(cx - r * 0.76f, cy + r * 0.85f, cx - r * 0.72f, cy - r * 0.12f, cx, cy - r * 1.15f);
        pathTmp.close();

        // Subtle drop shadow
        c.save();
        c.translate(0f, Math.max(1f, r * 0.18f));
        fillPaint.setShader(null);
        fillPaint.setColor((Math.round(a * 110f) << 24));
        c.drawPath(pathTmp, fillPaint);
        c.restore();

        // Glossy blue 3D gradient body
        fillPaint.setShader(rainDropGrad);
        fillPaint.setAlpha(alpha);
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);
        fillPaint.setAlpha(255);

        // Specular glass pinpoint dot inside drop
        fillPaint.setColor((Math.round(a * 215f) << 24) | 0xFFFFFF);
        c.drawCircle(cx - r * 0.18f, cy + r * 0.18f, Math.max(1.0f, r * 0.22f), fillPaint);
        c.restore();
    }

    private void drawGlossyThermometer(Canvas c, float cx, float cy, float h, int mercuryColor, float fillFrac) {
        // Iconic 2010-2018 glass thermometer mini-emblem (red mercury for Hot, icy blue for Cold)
        float stemW = Math.max(3.0f, h * 0.22f);
        float bulbR = Math.max(3.6f, h * 0.23f);
        float topY = cy - h * 0.50f;
        float bulbCy = cy + h * 0.30f;

        // Dark backing shadow
        fillPaint.setShader(null);
        fillPaint.setColor(0x90000000);
        c.drawRoundRect(cx - stemW * 0.58f, topY + 1f, cx + stemW * 0.58f, bulbCy + 1f, stemW * 0.5f, stemW * 0.5f, fillPaint);
        c.drawCircle(cx, bulbCy + 1f, bulbR * 1.08f, fillPaint);

        // Glass tube body
        fillPaint.setColor(0xFFE0ECF6);
        c.drawRoundRect(cx - stemW * 0.50f, topY, cx + stemW * 0.50f, bulbCy, stemW * 0.5f, stemW * 0.5f, fillPaint);
        c.drawCircle(cx, bulbCy, bulbR, fillPaint);

        // Inner dark bore
        fillPaint.setColor(0xFF1F2B38);
        c.drawRoundRect(cx - stemW * 0.28f, topY + stemW * 0.26f, cx + stemW * 0.28f, bulbCy, stemW * 0.28f, stemW * 0.28f, fillPaint);

        // Glowing mercury column + bulb
        float mercTop = bulbCy - (bulbCy - (topY + stemW * 0.34f)) * fillFrac;
        fillPaint.setColor(mercuryColor);
        c.drawRoundRect(cx - stemW * 0.26f, mercTop, cx + stemW * 0.26f, bulbCy, stemW * 0.26f, stemW * 0.26f, fillPaint);
        c.drawCircle(cx, bulbCy, bulbR * 0.72f, fillPaint);

        // Tiny glossy white specular glint on bulb
        fillPaint.setColor(0xD8FFFFFF);
        c.drawCircle(cx - bulbR * 0.24f, bulbCy - bulbR * 0.24f, Math.max(1.0f, bulbR * 0.24f), fillPaint);
    }

    private void drawCrescentMoon(Canvas c, float cx, float cy, float r) {
        // 3D silver-pearl shaded crescent moon with subtle dark drop shadow
        pathTmp.reset();
        pathTmp.moveTo(cx + r * 0.28f, cy - r * 0.86f);
        pathTmp.cubicTo(cx - r * 0.78f, cy - r * 0.78f, cx - r * 0.94f, cy + r * 0.44f, cx + r * 0.08f, cy + r * 0.84f);
        pathTmp.cubicTo(cx + r * 0.46f, cy + r * 0.96f, cx + r * 0.78f, cy + r * 0.66f, cx + r * 0.86f, cy + r * 0.34f);
        pathTmp.cubicTo(cx + r * 0.36f, cy + r * 0.54f, cx - r * 0.20f, cy + r * 0.12f, cx - r * 0.08f, cy - r * 0.40f);
        pathTmp.cubicTo(cx - r * 0.02f, cy - r * 0.62f, cx + r * 0.12f, cy - r * 0.78f, cx + r * 0.28f, cy - r * 0.86f);
        pathTmp.close();

        c.save();
        c.translate(0f, Math.max(1.5f, r * 0.08f));
        fillPaint.setShader(null);
        fillPaint.setColor(0x80000000);
        c.drawPath(pathTmp, fillPaint);
        c.restore();

        fillPaint.setShader(moonSphereGrad);
        if (moonSphereGrad == null) fillPaint.setColor(0xFFE6EFFA);
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);

        strokePaint.setShader(null);
        strokePaint.setColor(0x55FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.0f, r * 0.045f));
        c.drawPath(pathTmp, strokePaint);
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

    private void drawWindRibbon(Canvas c, float x0, float y0, float len, float curlR, Shader shader, int fallbackColor, float sw) {
        // 2010-2018 beveled chrome wind curve with dark drop shadow
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeWidth(sw);

        // Drop shadow offset
        float shOff = Math.max(1.4f, sw * 0.45f);
        strokePaint.setShader(null);
        strokePaint.setColor(0x88000000);
        c.drawLine(x0, y0 + shOff, x0 + len, y0 + shOff, strokePaint);
        if (Math.abs(curlR) > 1.2f) {
            float absR = Math.abs(curlR);
            float cy = (curlR > 0f) ? (y0 - absR) : (y0 + absR);
            rTmp3.set(x0 + len - absR, cy - absR + shOff, x0 + len + absR, cy + absR + shOff);
            c.drawArc(rTmp3, curlR > 0f ? 90f : 270f, curlR > 0f ? -240f : 240f, false, strokePaint);
        }

        // Brushed chrome foreground
        strokePaint.setShader(shader);
        if (shader == null) strokePaint.setColor(fallbackColor);
        c.drawLine(x0, y0, x0 + len, y0, strokePaint);
        if (Math.abs(curlR) > 1.2f) {
            float absR = Math.abs(curlR);
            float cy = (curlR > 0f) ? (y0 - absR) : (y0 + absR);
            rTmp3.set(x0 + len - absR, cy - absR, x0 + len + absR, cy + absR);
            c.drawArc(rTmp3, curlR > 0f ? 90f : 270f, curlR > 0f ? -240f : 240f, false, strokePaint);
        }
        strokePaint.setShader(null);
    }

    private void drawSolidLightningBolt(Canvas c, float cx, float topY, float h, boolean strikeFlash) {
        // 2010-2018 beveled metallic gold-white 3D lightning bolt with drop shadow
        float w = h * 0.58f;
        pathTmp.reset();
        pathTmp.moveTo(cx + w * 0.14f, topY);
        pathTmp.lineTo(cx - w * 0.36f, topY + h * 0.54f);
        pathTmp.lineTo(cx + w * 0.02f, topY + h * 0.54f);
        pathTmp.lineTo(cx - w * 0.18f, topY + h);
        pathTmp.lineTo(cx + w * 0.42f, topY + h * 0.40f);
        pathTmp.lineTo(cx + w * 0.04f, topY + h * 0.40f);
        pathTmp.close();

        c.save();
        c.translate(0f, Math.max(1.6f, h * 0.06f));
        fillPaint.setShader(null);
        fillPaint.setColor(0x98000000);
        c.drawPath(pathTmp, fillPaint);
        c.restore();

        if (strikeFlash) {
            fillPaint.setShader(null);
            fillPaint.setColor(0xFFFFFBE0);
        } else {
            fillPaint.setShader(boltGoldGrad);
            if (boltGoldGrad == null) fillPaint.setColor(0xFFFFD600);
        }
        c.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);

        strokePaint.setShader(null);
        strokePaint.setColor(strikeFlash ? 0xFFFFFFFF : 0x70FFF8D0);
        strokePaint.setStrokeWidth(Math.max(1.0f, h * 0.04f));
        c.drawPath(pathTmp, strokePaint);
    }

    private void drawGlossySunOrb(Canvas c, float cx, float cy, float r, RadialGradient sphereGrad, int rayColor, float rotRad) {
        // Shadow under orb
        fillPaint.setShader(null);
        fillPaint.setColor(0x70000000);
        c.drawCircle(cx, cy + Math.max(1.5f, r * 0.08f), r * 0.60f, fillPaint);

        // Beveled rotating golden sunbeams
        strokePaint.setShader(null);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeWidth(Math.max(2.0f, r * 0.145f));
        for (int k = 0; k < 8; k++) {
            double ang = rotRad + k * Math.PI / 4.0;
            float x1 = cx + (float) Math.cos(ang) * r * 0.77f;
            float y1 = cy + (float) Math.sin(ang) * r * 0.77f;
            float x2 = cx + (float) Math.cos(ang) * r * 1.05f;
            float y2 = cy + (float) Math.sin(ang) * r * 1.05f;
            strokePaint.setColor(0x66000000);
            c.drawLine(x1, y1 + 1.4f, x2, y2 + 1.4f, strokePaint);
            strokePaint.setColor(rayColor);
            c.drawLine(x1, y1, x2, y2, strokePaint);
        }

        // 3D Glossy Solar Orb
        fillPaint.setShader(sphereGrad);
        if (sphereGrad == null) fillPaint.setColor(rayColor);
        c.drawCircle(cx, cy, r * 0.59f, fillPaint);
        fillPaint.setShader(null);

        // Classic 2010-2018 curved glass top specular highlight on the sphere
        rTmp3.set(cx - r * 0.40f, cy - r * 0.46f, cx + r * 0.28f, cy - r * 0.02f);
        fillPaint.setColor(0x4CFFFFFF);
        c.drawOval(rTmp3, fillPaint);
    }

    private void drawWeatherGlyph(Canvas c, float cx, float cy, float r, int cond, boolean isDay, int windKmh, float t, float flash) {
        fillPaint.setShader(null);
        strokePaint.setShader(null);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        switch (cond) {
            case 0: { // Clear Day: classic 2010-2018 3D glossy golden solar orb + beveled rays
                drawGlossySunOrb(c, cx, cy, r, sunSphereGrad, 0xFFFFC400, t * 0.08f);
                break;
            }
            case 1: { // Clear Night: 3D silver-pearl shaded crescent moon + crisp glossy stars
                drawCrescentMoon(c, cx - r * 0.06f, cy, r * 0.80f);
                float tw1 = 0.55f + 0.45f * (float) Math.sin(t * 1.6f);
                float tw2 = 0.55f + 0.45f * (float) Math.sin(t * 2.0f + 2.0f);
                drawMiniStar(c, cx + r * 0.62f, cy - r * 0.48f, r * 0.24f, (Math.round(tw1 * 245) << 24) | 0xFFF8D6);
                drawMiniStar(c, cx + r * 0.34f, cy - r * 0.80f, r * 0.14f, (Math.round(tw2 * 215) << 24) | 0xD8EAFF);
                break;
            }
            case 2: { // Partly Cloudy: 3D sun (day) or silver crescent (night) behind glossy 3D shaded cloud
                float drift = (float) Math.sin(t * 0.70f) * r * 0.04f;
                c.save();
                c.translate(-r * 0.24f, -r * 0.24f);
                c.scale(0.68f, 0.68f, cx, cy);
                if (isDay) {
                    drawGlossySunOrb(c, cx, cy, r, sunSphereGrad, 0xFFFFC400, t * 0.07f);
                } else {
                    drawCrescentMoon(c, cx, cy, r * 0.76f);
                }
                c.restore();
                drawSculptedCloud(c, cx + r * 0.10f + drift, cy + r * 0.22f, r * 0.78f, cloudLightGrad, 0x54FFFFFF);
                break;
            }
            case 3: { // Overcast: two-layer 3D glossy shaded silver clouds
                float drift = (float) Math.sin(t * 0.65f) * r * 0.04f;
                drawSculptedCloud(c, cx - r * 0.18f - drift, cy - r * 0.14f, r * 0.68f, cloudBackGrad, 0x2CFFFFFF);
                drawSculptedCloud(c, cx + r * 0.14f + drift, cy + r * 0.18f, r * 0.80f, cloudLightGrad, 0x52FFFFFF);
                break;
            }
            case 4: { // Fog / Haze: 3D shaded cloud resting above beveled silver mist bars
                drawSculptedCloud(c, cx, cy - r * 0.22f, r * 0.76f, cloudLightGrad, 0x48FFFFFF);
                strokePaint.setStrokeWidth(Math.max(2.2f, r * 0.125f));
                for (int i = 0; i < 3; i++) {
                    float dx = (float) Math.sin(t * 0.85f + i * 1.4f) * r * 0.09f;
                    float my = cy + r * (0.40f + i * 0.26f);
                    float hw = r * (0.74f - i * 0.12f);
                    strokePaint.setColor(0x78000000);
                    c.drawLine(cx - hw + dx, my + 1.4f, cx + hw + dx, my + 1.4f, strokePaint);
                    strokePaint.setColor(i == 0 ? 0xE6D8E6F2 : (i == 1 ? 0xCCAEC2D6 : 0xA88EA4BA));
                    c.drawLine(cx - hw + dx, my, cx + hw + dx, my, strokePaint);
                }
                break;
            }
            case 5: // Drizzle
            case 6: { // Rain: 3D shaded cloud + glossy 3D blue teardrop raindrops
                boolean isRain = (cond == 6);
                drawSculptedCloud(c, cx, cy - r * 0.24f, r * 0.80f, isRain ? cloudDarkGrad : cloudBackGrad, 0x44FFFFFF);
                float slant = 0.18f + Math.min(0.38f, windKmh * 0.009f);
                int drops = isRain ? 3 : 2;
                float dropR = r * (isRain ? 0.175f : 0.135f);
                for (int i = 0; i < drops; i++) {
                    float p = (t * (isRain ? 1.45f : 1.05f) + i * (1f / drops)) % 1.0f;
                    float fade = (float) Math.sin(p * Math.PI);
                    int alpha = Math.round(50 + fade * 205);
                    float dx = cx + (i - (drops - 1) * 0.5f) * r * 0.56f - p * r * 0.22f * slant;
                    float dy = cy + r * (0.34f + p * 0.46f);
                    drawGlossyRaindrop(c, dx, dy, dropR, alpha);
                }
                break;
            }
            case 7: { // Thunderstorm: dark 3D storm cloud + beveled metallic gold lightning bolt + glossy raindrops
                boolean strike = flash > 0.18f;
                drawSculptedCloud(c, cx, cy - r * 0.24f, r * 0.82f, strike ? cloudBackGrad : cloudDarkGrad, strike ? 0x90FFF4B0 : 0x3CFFFFFF);
                drawSolidLightningBolt(c, cx, cy + r * 0.12f, r * 0.90f, strike);
                float rp = (t * 1.65f) % 1.0f;
                drawGlossyRaindrop(c, cx - r * 0.52f, cy + r * (0.36f + rp * 0.34f), r * 0.14f, Math.round(65 + (float) Math.sin(rp * Math.PI) * 180));
                float rp2 = (rp + 0.5f) % 1.0f;
                drawGlossyRaindrop(c, cx + r * 0.52f, cy + r * (0.36f + rp2 * 0.34f), r * 0.14f, Math.round(65 + (float) Math.sin(rp2 * Math.PI) * 180));
                break;
            }
            case 8: { // Snow: 3D glossy cloud + beveled icy snowflakes drifting softly
                drawSculptedCloud(c, cx, cy - r * 0.24f, r * 0.80f, cloudLightGrad, 0x58FFFFFF);
                for (int i = 0; i < 3; i++) {
                    float p = (t * 0.52f + i * 0.33f) % 1.0f;
                    float fade = (float) Math.sin(p * Math.PI);
                    float sx = cx + (i - 1) * r * 0.50f + (float) Math.sin(t * 1.5f + i) * r * 0.07f;
                    float sy = cy + r * (0.34f + p * 0.52f);
                    int a = Math.round(75 + fade * 180);
                    drawSnowflake(c, sx, sy + 1.2f, r * 0.19f, t * 0.7f + i, (Math.round(a * 0.45f) << 24), Math.max(1.4f, r * 0.08f));
                    drawSnowflake(c, sx, sy, r * 0.19f, t * 0.7f + i, (a << 24) | 0xE6F7FF, Math.max(1.4f, r * 0.08f));
                }
                break;
            }
            case 9: { // Hot / Extreme Heat: molten 3D solar sphere + iconic 2012 red-mercury glass thermometer!
                c.save();
                c.translate(-r * 0.14f, -r * 0.02f);
                c.scale(0.86f, 0.86f, cx, cy);
                drawGlossySunOrb(c, cx, cy, r, hotSunSphereGrad, 0xFFFF8F00, t * 0.12f);
                c.restore();
                drawGlossyThermometer(c, cx + r * 0.68f, cy + r * 0.10f, r * 1.18f, 0xFFFF2E2E, 0.90f);
                break;
            }
            case 10: { // Cold / Chilly: 3D beveled ice crystal + iconic 2012 blue-mercury glass thermometer!
                float rot = t * 0.10f;
                float fx = cx - r * 0.14f;
                float fr = r * 0.78f;
                // Drop shadow
                drawSnowflake(c, fx, cy + 1.8f, fr, rot, 0x78000000, Math.max(2.2f, r * 0.12f));
                // 3D iced crystal gradient spokes
                strokePaint.setShader(frostCrystalGrad);
                strokePaint.setStrokeWidth(Math.max(2.1f, r * 0.115f));
                for (int i = 0; i < 3; i++) {
                    double ang = rot + i * Math.PI / 3.0;
                    float dx = (float) Math.cos(ang) * fr;
                    float dy = (float) Math.sin(ang) * fr;
                    c.drawLine(fx - dx, cy - dy, fx + dx, cy + dy, strokePaint);
                }
                strokePaint.setShader(null);
                strokePaint.setColor(0xF0E6FAFF);
                strokePaint.setStrokeWidth(Math.max(1.4f, r * 0.08f));
                for (int i = 0; i < 6; i++) {
                    double ang = rot + i * Math.PI / 3.0;
                    float bx = fx + (float) Math.cos(ang) * fr * 0.56f;
                    float by = cy + (float) Math.sin(ang) * fr * 0.56f;
                    c.drawLine(bx, by, bx + (float) Math.cos(ang + 0.72) * fr * 0.28f, by + (float) Math.sin(ang + 0.72) * fr * 0.28f, strokePaint);
                    c.drawLine(bx, by, bx + (float) Math.cos(ang - 0.72) * fr * 0.28f, by + (float) Math.sin(ang - 0.72) * fr * 0.28f, strokePaint);
                }
                fillPaint.setColor(0xFFFFFFFF);
                c.drawCircle(fx, cy, r * 0.13f, fillPaint);

                drawGlossyThermometer(c, cx + r * 0.70f, cy + r * 0.10f, r * 1.18f, 0xFF19B5FF, 0.24f);
                break;
            }
            case 11: { // Strong Wind: brushed 2010-2018 chrome 3D beveled wind curls
                float sw = Math.max(2.2f, r * 0.135f);
                float s0 = (float) Math.sin(t * 2.0f) * r * 0.055f;
                float s1 = (float) Math.sin(t * 2.0f - 0.9f) * r * 0.065f;
                float s2 = (float) Math.sin(t * 2.0f - 1.8f) * r * 0.055f;
                drawWindRibbon(c, cx - r * 0.92f + s0, cy - r * 0.36f, r * 1.44f, r * 0.26f, windChromeGrad, 0xFFE0ECF6, sw);
                drawWindRibbon(c, cx - r * 0.84f + s1, cy + r * 0.04f, r * 1.62f, r * 0.28f, windChromeGrad, 0xFFFFFFFF, sw * 1.08f);
                drawWindRibbon(c, cx - r * 0.76f + s2, cy + r * 0.44f, r * 1.28f, -r * 0.24f, windChromeGrad, 0xFFC2D6EA, sw * 0.94f);
                break;
            }
            default:
                drawSculptedCloud(c, cx, cy, r * 0.80f, cloudLightGrad, 0x4CFFFFFF);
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
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float baseY = cy - (fm.ascent + fm.descent) * 0.5f;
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
                if (!drawPioneerDockVectorIcon(canvas, rTmp2, pkg, lbl, true)) {
                    Bitmap icon = bridge.getAppIcon(pkg);
                    if (icon != null && !icon.isRecycled()) {
                        canvas.drawBitmap(icon, null, rTmp2, bmpPaint);
                    } else {
                        drawFallbackAppIcon(canvas, rTmp2, lbl);
                    }
                }

                // Single-line or 2-line centered label matching Pioneer dock typography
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

        float iconSz = hdrH * 0.58f;
        rTmp2.set(rTmp.left + hdrH * 0.22f, rTmp.centerY() - iconSz * 0.5f,
                rTmp.left + hdrH * 0.22f + iconSz, rTmp.centerY() + iconSz * 0.5f);
        Bitmap dspIcon = bridge.getAppIcon(strSnap[8]);
        if (dspIcon != null && !dspIcon.isRecycled()) {
            canvas.drawBitmap(dspIcon, null, rTmp2, bmpPaint);
        } else {
            fillPaint.setColor(0x24FFFFFF);
            canvas.drawRoundRect(rTmp2, iconSz * 0.20f, iconSz * 0.20f, fillPaint);
            strokePaint.setColor(0xE8FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.8f, iconSz * 0.045f));
            for (int b = -1; b <= 1; b++) {
                float bx = rTmp2.centerX() + b * iconSz * 0.22f;
                canvas.drawLine(bx, rTmp2.top + iconSz * 0.24f, bx, rTmp2.bottom - iconSz * 0.24f, strokePaint);
            }
        }

        float tx = rTmp2.right + hdrH * 0.18f;
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0x98CFD6DE);
        textPaint.setTextSize(hdrH * 0.18f);
        canvas.drawText("13-Band Graphic EQ / DSP", tx, rTmp.top + hdrH * 0.38f, textPaint);

        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(hdrH * 0.26f);
        float maxW = Math.max(80f, rects[204] - tx - 16f * sc);
        CharSequence ellDsp = TextUtils.ellipsize(strSnap[9], textPaint, maxW, TextUtils.TruncateAt.END);
        canvas.drawText(ellDsp, 0, ellDsp.length(), tx, rTmp.top + hdrH * 0.74f, textPaint);

        setRect(rTmp2, 204);
        drawGlassButton(canvas, rTmp2, "Select App", false, false);

        setRect(rTmp2, 196);
        drawGlassButton(canvas, rTmp2, "Open DSP / EQ", true, true);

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
                drawGlassButton(canvas, rTmp2, EQ_PRESETS[i], activePreset == i, false);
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
        pathTmp.set(eqCurvePath);
        pathTmp.lineTo(lastBandCx, slBot);
        pathTmp.lineTo(firstBandCx, slBot);
        pathTmp.close();
        fillPaint.setShader(eqFillGrad);
        canvas.drawPath(pathTmp, fillPaint);
        fillPaint.setShader(null);

        strokePaint.setColor(0xE838B6FF);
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
            fillPaint.setColor(0x30FFFFFF);
            canvas.drawRect(cx - 1.2f * sc, slTop, cx + 1.2f * sc, slBot, fillPaint);

            fillPaint.setColor(0xFF38B6FF);
            canvas.drawRect(cx - 1.5f * sc, knobY, cx + 1.5f * sc, slBot, fillPaint);

            fillPaint.setColor(0xEA14181F);
            canvas.drawRoundRect(cx - capW, knobY - capH, cx + capW, knobY + capH, 3f * sc, 3f * sc, fillPaint);
            strokePaint.setColor(0xD8FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
            canvas.drawRoundRect(cx - capW, knobY - capH, cx + capW, knobY + capH, 3f * sc, 3f * sc, strokePaint);
            canvas.drawLine(cx - capW * 0.45f, knobY, cx + capW * 0.45f, knobY, strokePaint);

            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(val == 0 ? 0x90B8C4D0 : 0xD8E2EEF8);
            textPaint.setTextSize(dbFont);
            formatDbValue(Math.round(val * 0.12f), showDbUnit);
            canvas.drawText(timeSb, 0, timeSb.length(), cx, rTmp2.top + slotH * 0.062f, textPaint);

            textPaint.setColor(0xE0E4EAEF);
            textPaint.setTextSize(freqFont);
            canvas.drawText(EQ_BAND_LABELS[i], cx, rTmp2.bottom - slotH * 0.022f, textPaint);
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
    // PAGE 3: FULL-HEIGHT MAP / NAVIGATION & GPS SPEEDOMETER
    // -------------------------------------------------------------------------

    private void drawPage3MapApps(Canvas canvas) {
        setRect(rTmp, 264);
        float cardH = rTmp.height();
        drawSmokedGlass(canvas, rTmp, cardH * 0.036f, heroFullGlassGrad, 0x34FFFFFF);

        // Left: Expanded GPS Speedometer Gauge
        setRect(rTmp2, 268);
        float divX = rTmp2.right + cardH * 0.034f;
        strokePaint.setShader(null);
        strokePaint.setColor(0x26FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.2f * sc));
        canvas.drawLine(divX, rTmp.top + cardH * 0.06f, divX, rTmp.bottom - cardH * 0.06f, strokePaint);

        int speed = Math.round(fState[3]);
        int compassIdx = Math.round(((fState[4] % 360f) + 360f) % 360f / 45f) % 8;
        boolean hasFix = iState[14] == 1;

        float gR = Math.min(rTmp2.width(), rTmp2.height()) * 0.385f;
        float gCx = rTmp2.centerX();
        float gCy = rTmp2.centerY() + cardH * 0.01f;
        rTmp3.set(gCx - gR, gCy - gR, gCx + gR, gCy + gR);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setColor(0x28FFFFFF);
        strokePaint.setStrokeWidth(Math.max(2.6f, gR * 0.028f));
        canvas.drawArc(rTmp3, 140, 260, false, strokePaint);
        float sweep = Math.min(260f, (fState[3] / 180f) * 260f);
        if (sweep > 1f) {
            strokePaint.setColor(0xFF38B6FF);
            canvas.drawArc(rTmp3, 140, sweep, false, strokePaint);
        }

        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(tfRegular);
        textPaint.setColor(0xB8D2DCE6);
        textPaint.setTextSize(rTmp2.height() * 0.052f);
        canvas.drawText(hasFix ? ("GPS  •  " + COMPASS_DIRS[compassIdx]) : "GPS STANDBY",
                gCx, rTmp2.top + rTmp2.height() * 0.075f, textPaint);

        textPaint.setTypeface(tfLight);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(rTmp2.height() * 0.30f);
        canvas.drawText(String.valueOf(speed), gCx, gCy + textPaint.getTextSize() * 0.28f, textPaint);
        textPaint.setTypeface(tfRegular);

        textPaint.setColor(0xB8C8D2DC);
        textPaint.setTextSize(rTmp2.height() * 0.072f);
        canvas.drawText("km/h", gCx, gCy + gR * 0.56f, textPaint);

        textPaint.setColor(0x8CB0BAC4);
        textPaint.setTextSize(rTmp2.height() * 0.052f);
        canvas.drawText(strSnap[12], gCx, rTmp2.bottom - rTmp2.height() * 0.025f, textPaint);

        // Right: Navigation App Header (Auto moved to Settings) + Telemetry Strip + Launch/Change Controls
        float rx = rects[272];
        float rRight = rects[276] + rects[278];
        float iconSz = cardH * 0.20f;
        float headerTop = rTmp.top + cardH * 0.062f;
        rTmp2.set(rx, headerTop, rx + iconSz, headerTop + iconSz);
        Bitmap mapIcon = bridge.getAppIcon(strSnap[10]);
        if (mapIcon != null && !mapIcon.isRecycled()) {
            canvas.drawBitmap(mapIcon, null, rTmp2, bmpPaint);
        } else {
            fillPaint.setShader(null);
            fillPaint.setColor(0x24FFFFFF);
            canvas.drawRoundRect(rTmp2, iconSz * 0.20f, iconSz * 0.20f, fillPaint);
            strokePaint.setColor(0xE8FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.8f, iconSz * 0.045f));
            float ncx = rTmp2.centerX(), ncy = rTmp2.centerY(), nr = iconSz * 0.25f;
            pathTmp.reset();
            pathTmp.moveTo(ncx, ncy - nr);
            pathTmp.lineTo(ncx + nr * 0.72f, ncy + nr * 0.85f);
            pathTmp.lineTo(ncx, ncy + nr * 0.42f);
            pathTmp.lineTo(ncx - nr * 0.72f, ncy + nr * 0.85f);
            pathTmp.close();
            canvas.drawPath(pathTmp, strokePaint);
        }

        float lblX = rTmp2.right + cardH * 0.04f;
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0x98CFD6DE);
        textPaint.setTextSize(cardH * 0.042f);
        canvas.drawText("Navigation / Map", lblX, rTmp2.top + iconSz * 0.36f, textPaint);

        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(cardH * 0.068f);
        float maxW = Math.max(80f, rRight - lblX - 8f * sc);
        CharSequence ellMap = TextUtils.ellipsize(strSnap[11], textPaint, maxW, TextUtils.TruncateAt.END);
        canvas.drawText(ellMap, 0, ellMap.length(), lblX, rTmp2.top + iconSz * 0.78f, textPaint);

        // Middle Telemetry Strip utilizing the expanded height cleanly
        float stripTop = headerTop + iconSz + cardH * 0.075f;
        float stripBot = rects[273] - cardH * 0.075f;
        if (stripBot - stripTop > 56f * sc) {
            rTmp2.set(rx, stripTop, rRight, stripBot);
            float sh = rTmp2.height();
            fillPaint.setShader(null);
            fillPaint.setColor(0x14FFFFFF);
            canvas.drawRoundRect(rTmp2, sh * 0.14f, sh * 0.14f, fillPaint);
            strokePaint.setColor(0x24FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
            canvas.drawRoundRect(rTmp2, sh * 0.14f, sh * 0.14f, strokePaint);

            float midDiv = rTmp2.left + rTmp2.width() * 0.36f;
            canvas.drawLine(midDiv, rTmp2.top + sh * 0.18f, midDiv, rTmp2.bottom - sh * 0.18f, strokePaint);

            float pad = Math.min(sh * 0.18f, rTmp2.width() * 0.036f);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0x98C8D4E0);
            textPaint.setTextSize(Math.min(sh * 0.155f, rTmp2.width() * 0.032f));
            canvas.drawText("HEADING", rTmp2.left + pad, rTmp2.top + sh * 0.35f, textPaint);
            canvas.drawText("GPS POSITION", midDiv + pad, rTmp2.top + sh * 0.35f, textPaint);

            textPaint.setColor(0xFFFFFFFF);
            textPaint.setTextSize(Math.min(sh * 0.25f, rTmp2.width() * 0.052f));
            String headingStr = hasFix ? (COMPASS_DIRS[compassIdx] + "  " + Math.round(((fState[4] % 360f) + 360f) % 360f) + "°") : "Standby";
            canvas.drawText(headingStr, rTmp2.left + pad, rTmp2.bottom - sh * 0.23f, textPaint);

            textPaint.setColor(hasFix ? 0xFF38C4FF : 0xB8C8D4E0);
            textPaint.setTextSize(Math.min(sh * 0.195f, rTmp2.width() * 0.044f));
            CharSequence ellCoord = TextUtils.ellipsize(strSnap[12], textPaint, Math.max(60f, rTmp2.right - midDiv - pad * 2.0f), TextUtils.TruncateAt.END);
            canvas.drawText(ellCoord, 0, ellCoord.length(), midDiv + pad, rTmp2.bottom - sh * 0.24f, textPaint);
        }

        setRect(rTmp2, 272);
        drawGlassButton(canvas, rTmp2, "Launch Map", true, true);

        setRect(rTmp2, 276);
        drawGlassButton(canvas, rTmp2, "Change Map App", false, false);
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
    // Overlays: Settings, All Apps Drawer, App Picker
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
        if (overlayCode == 1) title = "Settings";
        else if (overlayCode == 2) title = "All Apps  (Long-press to pin to Grid)";
        else if (overlayCode == 3) title = "Select App - Home Slot " + (iState[2] + 1) + " / 7";
        else if (overlayCode == 4) title = "Select App - Page 3 Slot " + (iState[2] + 1) + " / 7";
        else if (overlayCode == 5) title = "Select Android DSP / Equalizer App";
        else title = "Select Navigation / Map App";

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

        if (overlayCode == 1) {
            float titleW = textPaint.measureText(title);
            float bx = rects[352] + titleW + 18f * sc;
            float bh = rTmp2.height() * 0.48f;
            float bw = bh * 3.85f;
            rTmp3.set(bx, rTmp2.centerY() - bh * 0.5f, bx + bw, rTmp2.centerY() + bh * 0.5f);
            fillPaint.setColor(0x2638B6FF);
            canvas.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, fillPaint);
            strokePaint.setColor(0x8838B6FF);
            strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
            canvas.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, strokePaint);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(0xFF72D2FF);
            textPaint.setTextSize(bh * 0.50f);
            canvasDrawCenteredText(canvas, "Driver-os v1.2", rTmp3.centerX(), rTmp3.centerY());
        }

        strokePaint.setColor(0x22FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.1f * sc));
        canvas.drawLine(rTmp.left + 18f * sc, rects[353] - 6f * sc, rTmp.right - 18f * sc, rects[353] - 6f * sc, strokePaint);

        setRect(rTmp, 352);
        canvas.save();
        canvas.clipRect(rTmp);
        canvas.translate(0f, -fState[1]);
        if (overlayCode == 1) drawSettingsContent(canvas, rTmp);
        else drawAppGridContent(canvas, rTmp);
        canvas.restore();
    }

    private void drawSettingsContent(Canvas canvas, RectF content) {
        int bgMode = iState[5];
        int solidColor = iState[6];
        float ch = Math.max(320f, content.height());
        float secFontSz = Math.max(12f * sc, ch * 0.027f);
        float secBaseOff = ch * 0.019f;
        float secDivOff = ch * 0.068f;

        for (int i = 0; i < settingsItemCount; i++) {
            int id = Math.round(settingsItems[i * 5]);
            rTmp2.set(
                    settingsItems[i * 5 + 1],
                    settingsItems[i * 5 + 2],
                    settingsItems[i * 5 + 1] + settingsItems[i * 5 + 3],
                    settingsItems[i * 5 + 2] + settingsItems[i * 5 + 4]);

            if (id == 100) {
                textPaint.setTypeface(tfBold);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xB89AB4CC);
                textPaint.setTextSize(secFontSz);
                canvas.drawText("APPEARANCE & WALLPAPER", content.left, rTmp2.top - secBaseOff, textPaint);
                textPaint.setTypeface(tfRegular);
                textPaint.setTextAlign(Paint.Align.RIGHT);
                textPaint.setColor(0x88B4C2D0);
                textPaint.setTextSize(secFontSz * 0.90f);
                canvas.drawText("Default: Pure Black", content.right, rTmp2.top - secBaseOff, textPaint);
            } else if (id == 200) {
                strokePaint.setShader(null);
                strokePaint.setColor(0x1CFFFFFF);
                strokePaint.setStrokeWidth(Math.max(1f, 1.0f * sc));
                canvas.drawLine(content.left, rTmp2.top - secDivOff, content.right, rTmp2.top - secDivOff, strokePaint);
                textPaint.setTypeface(tfBold);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xB89AB4CC);
                textPaint.setTextSize(secFontSz);
                canvas.drawText("AUTOMATION & APPS", content.left, rTmp2.top - secBaseOff, textPaint);
                textPaint.setTypeface(tfRegular);
            } else if (id == 300) {
                strokePaint.setShader(null);
                strokePaint.setColor(0x1CFFFFFF);
                strokePaint.setStrokeWidth(Math.max(1f, 1.0f * sc));
                canvas.drawLine(content.left, rTmp2.top - secDivOff, content.right, rTmp2.top - secDivOff, strokePaint);
                textPaint.setTypeface(tfBold);
                textPaint.setTextAlign(Paint.Align.LEFT);
                textPaint.setColor(0xB89AB4CC);
                textPaint.setTextSize(secFontSz);
                canvas.drawText("DISPLAY & SYSTEM", content.left, rTmp2.top - secBaseOff, textPaint);
                textPaint.setTypeface(tfRegular);
            }

            if (id >= 100 && id <= 106) {
                drawBgThemeTile(canvas, rTmp2, id, bgMode);
            } else if (id >= 120 && id < 126) {
                drawTintSwatchChip(canvas, rTmp2, id - 120, bgMode, solidColor);
            } else {
                drawSettingsActionButton(canvas, rTmp2, id);
            }
        }
    }

    private void drawBgThemeTile(Canvas c, RectF r, int id, int activeMode) {
        int mode, cTop, cBot, accent;
        String label;
        switch (id) {
            case 100: mode = 0; cTop = 0xFF000000; cBot = 0xFF080A0D; accent = 0xFF607080; label = "Pure Black"; break;
            case 101: mode = 1; cTop = 0xFF07162E; cBot = 0xFF103566; accent = 0xFF38B6FF; label = "Pioneer Glass"; break;
            case 102: mode = 2; cTop = 0xFF14171D; cBot = 0xFF232832; accent = 0xFF7A8899; label = "Carbon"; break;
            case 103: mode = 3; cTop = 0xFF210810; cBot = 0xFF4A1020; accent = 0xFFE53954; label = "Crimson"; break;
            case 104: mode = 4; cTop = 0xFF061E1B; cBot = 0xFF0D443C; accent = 0xFF1CC6AA; label = "Emerald"; break;
            default:  mode = 6; cTop = 0xFF131926; cBot = 0xFF222C3E; accent = 0xFF8CA4C4; label = "Gallery"; break;
        }
        boolean selected = (activeMode == mode);
        float rad = r.height() * 0.14f;

        // Smoked-glass outer tile frame
        fillPaint.setShader(null);
        fillPaint.setColor(selected ? 0x2638B6FF : 0x16FFFFFF);
        c.drawRoundRect(r, rad, rad, fillPaint);

        // Upper visual theme preview window inside tile
        float pad = r.height() * 0.085f;
        float prevBot = r.top + r.height() * 0.62f;
        rTmp3.set(r.left + pad, r.top + pad, r.right - pad, prevBot);
        float pRad = rad * 0.65f;
        fillPaint.setColor(cTop);
        c.drawRoundRect(rTmp3, pRad, pRad, fillPaint);

        // Diagonal accent beam or gallery mountain mark inside preview pane
        c.save();
        pathTmp.reset();
        pathTmp.addRoundRect(rTmp3, pRad, pRad, Path.Direction.CW);
        c.clipPath(pathTmp);
        if (id == 106) {
            // Subtle image mountain + sun preview for Gallery picker
            fillPaint.setColor(0x558CA4C4);
            pathTmp.reset();
            pathTmp.moveTo(rTmp3.left + rTmp3.width() * 0.14f, rTmp3.bottom);
            pathTmp.lineTo(rTmp3.left + rTmp3.width() * 0.42f, rTmp3.top + rTmp3.height() * 0.34f);
            pathTmp.lineTo(rTmp3.left + rTmp3.width() * 0.66f, rTmp3.bottom);
            pathTmp.close();
            c.drawPath(pathTmp, fillPaint);
            fillPaint.setColor(0x88B8D0EC);
            c.drawCircle(rTmp3.right - rTmp3.width() * 0.24f, rTmp3.top + rTmp3.height() * 0.34f, rTmp3.height() * 0.14f, fillPaint);
        } else if (id != 100) {
            fillPaint.setColor(cBot);
            pathTmp.reset();
            pathTmp.moveTo(rTmp3.left + rTmp3.width() * 0.38f, rTmp3.top);
            pathTmp.lineTo(rTmp3.right, rTmp3.top);
            pathTmp.lineTo(rTmp3.right, rTmp3.bottom);
            pathTmp.lineTo(rTmp3.left + rTmp3.width() * 0.08f, rTmp3.bottom);
            pathTmp.close();
            c.drawPath(pathTmp, fillPaint);
            fillPaint.setColor(accent);
            c.drawRect(rTmp3.left, rTmp3.bottom - Math.max(2.5f, r.height() * 0.038f), rTmp3.right, rTmp3.bottom, fillPaint);
        }
        c.restore();

        strokePaint.setShader(null);
        strokePaint.setColor(0x22FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.0f * sc));
        c.drawRoundRect(rTmp3, pRad, pRad, strokePaint);

        // Selected luminous cyan border + active indicator dot
        strokePaint.setColor(selected ? 0xFF38B6FF : 0x30FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.1f, (selected ? 2.2f : 1.1f) * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);
        if (selected) {
            float dotR = Math.max(3.5f, r.height() * 0.052f);
            fillPaint.setColor(0xFF38B6FF);
            c.drawCircle(rTmp3.right - dotR * 2.0f, rTmp3.top + dotR * 2.0f, dotR, fillPaint);
        }

        // Crisp label centered in lower footer band
        textPaint.setTypeface(selected ? tfBold : tfRegular);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setColor(selected ? 0xFFFFFFFF : 0xDCE6EEF6);
        float maxSz = Math.min(r.height() * 0.185f, r.width() * 0.135f);
        textPaint.setTextSize(maxSz);
        CharSequence ell = TextUtils.ellipsize(label, textPaint, Math.max(24f, r.width() - pad * 2f), TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ell.toString(), r.centerX(), (prevBot + r.bottom) * 0.5f);
        textPaint.setTypeface(tfRegular);
    }

    private void drawTintSwatchChip(Canvas c, RectF r, int swIdx, int bgMode, int solidColor) {
        int cVal = SOLID_SWATCHES[swIdx];
        boolean sel = (bgMode == 5 && solidColor == cVal) || (bgMode == 0 && swIdx == 0);
        float rad = r.height() * 0.24f;

        fillPaint.setShader(null);
        fillPaint.setColor(sel ? 0x2838B6FF : 0x16FFFFFF);
        c.drawRoundRect(r, rad, rad, fillPaint);

        strokePaint.setShader(null);
        strokePaint.setColor(sel ? 0xFF38B6FF : 0x2EFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.1f, (sel ? 2.0f : 1.1f) * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);

        // Crisp circular color swatch dot on left
        float dotR = r.height() * 0.27f;
        float dotCx = r.left + r.height() * 0.50f;
        float dotCy = r.centerY();
        fillPaint.setColor(cVal);
        c.drawCircle(dotCx, dotCy, dotR, fillPaint);
        strokePaint.setColor(sel ? 0xFFFFFFFF : 0x66FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.2f, 1.3f * sc));
        c.drawCircle(dotCx, dotCy, dotR, strokePaint);

        // High-contrast label right of color dot
        float txtLeft = dotCx + dotR + r.height() * 0.22f;
        float availW = Math.max(20f, r.right - txtLeft - r.height() * 0.20f);
        textPaint.setTypeface(sel ? tfBold : tfRegular);
        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(sel ? 0xFFFFFFFF : 0xDCE6EEF6);
        float maxSz = Math.min(r.height() * 0.34f, availW * 0.165f);
        textPaint.setTextSize(Math.max(11f * sc, maxSz));
        CharSequence ell = TextUtils.ellipsize(SOLID_SWATCH_LABELS[swIdx], textPaint, availW, TextUtils.TruncateAt.END);
        canvasDrawCenteredText(c, ell.toString(), txtLeft, dotCy);
        textPaint.setTypeface(tfRegular);
    }

    private void drawSettingsActionButton(Canvas c, RectF r, int id) {
        float rad = r.height() * 0.22f;
        float padX = r.height() * 0.32f;
        float txtSz = Math.min(r.height() * 0.32f, 22f * sc);

        // 1. Toggle Switch Rows (Auto-Open DSP & Auto-Open Map)
        if (id == 200 || id == 202) {
            boolean on = (id == 200) ? (iState[15] == 1) : (iState[16] == 1);
            String title = (id == 200) ? "Auto-Open DSP (Page 2)" : "Auto-Open Map (Page 3)";

            fillPaint.setShader(null);
            fillPaint.setColor(on ? 0x2238B6FF : 0x18FFFFFF);
            c.drawRoundRect(r, rad, rad, fillPaint);
            strokePaint.setShader(null);
            strokePaint.setColor(on ? 0x9938B6FF : 0x32FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
            c.drawRoundRect(r, rad, rad, strokePaint);

            // Real automotive pill switch on right
            float swH = r.height() * 0.50f;
            float swW = swH * 1.85f;
            float swRight = r.right - padX;
            float swLeft = swRight - swW;
            rTmp3.set(swLeft, r.centerY() - swH * 0.5f, swRight, r.centerY() + swH * 0.5f);
            fillPaint.setColor(on ? 0xFF38B6FF : 0x30FFFFFF);
            c.drawRoundRect(rTmp3, swH * 0.5f, swH * 0.5f, fillPaint);
            float thumbR = swH * 0.37f;
            float thumbCx = on ? (swRight - swH * 0.5f) : (swLeft + swH * 0.5f);
            fillPaint.setColor(on ? 0xFFFFFFFF : 0xCCD0D8E0);
            c.drawCircle(thumbCx, r.centerY(), thumbR, fillPaint);

            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFFFFFFF);
            textPaint.setTextSize(txtSz);
            float avail = Math.max(40f, swLeft - (r.left + padX) - padX * 0.6f);
            CharSequence ell = TextUtils.ellipsize(title, textPaint, avail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(c, ell.toString(), r.left + padX, r.centerY());
            return;
        }

        // 2. App Selector Rows (DSP App & Navigation App) with key-value + chevron
        if (id == 201 || id == 203) {
            String key = (id == 201) ? "DSP / EQ App" : "Navigation App";
            String val = (id == 201) ? strSnap[9] : strSnap[11];

            fillPaint.setShader(null);
            fillPaint.setColor(0x18FFFFFF);
            c.drawRoundRect(r, rad, rad, fillPaint);
            strokePaint.setShader(null);
            strokePaint.setColor(0x32FFFFFF);
            strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
            c.drawRoundRect(r, rad, rad, strokePaint);

            // Right chevron >
            float chH = r.height() * 0.16f;
            float chW = chH * 0.58f;
            float chCx = r.right - padX * 0.85f;
            strokePaint.setColor(0xA8DCE6F0);
            strokePaint.setStrokeWidth(Math.max(1.6f, 1.8f * sc));
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            pathTmp.reset();
            pathTmp.moveTo(chCx - chW, r.centerY() - chH);
            pathTmp.lineTo(chCx + chW * 0.4f, r.centerY());
            pathTmp.lineTo(chCx - chW, r.centerY() + chH);
            c.drawPath(pathTmp, strokePaint);

            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xB8C8D4E2);
            textPaint.setTextSize(txtSz * 0.92f);
            float keyW = textPaint.measureText(key);
            canvasDrawCenteredText(c, key, r.left + padX, r.centerY());

            float valRight = chCx - chW - padX * 0.65f;
            float valAvail = Math.max(40f, valRight - (r.left + padX + keyW + padX * 0.7f));
            textPaint.setTextAlign(Paint.Align.RIGHT);
            textPaint.setColor(0xFF72D2FF);
            textPaint.setTextSize(txtSz);
            CharSequence ellVal = TextUtils.ellipsize(val, textPaint, valAvail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(c, ellVal.toString(), valRight, r.centerY());
            return;
        }

        // 3. Display & System Grid Tiles (300..307) with status pill badges
        String label;
        String badge = null;
        boolean accent = false;
        boolean danger = false;
        switch (id) {
            case 300:
                label = "Edit Home Dock";
                timeSb.setLength(0);
                timeSb.append(iState[30]).append("/7");
                badge = timeSb.toString();
                break;
            case 301: label = "Refresh Weather"; break;
            case 302: label = "Clock"; accent = (iState[17] == 1); badge = accent ? "24H" : "12H"; break;
            case 303: label = "Temp"; accent = (iState[18] == 1); badge = accent ? "°C" : "°F"; break;
            case 304: label = "Set Default Home"; break;
            case 305: label = "Media Access"; break;
            case 306: label = "Android Settings"; break;
            case 307: label = "Reset Home Dock"; danger = true; break;
            default:  label = ""; break;
        }

        fillPaint.setShader(null);
        if (danger) {
            fillPaint.setColor(0x1EE53935);
        } else {
            fillPaint.setColor(accent ? 0x2038B6FF : 0x18FFFFFF);
        }
        c.drawRoundRect(r, rad, rad, fillPaint);

        strokePaint.setShader(null);
        strokePaint.setColor(danger ? 0x68EF5350 : (accent ? 0x8C38B6FF : 0x32FFFFFF));
        strokePaint.setStrokeWidth(Math.max(1.1f, 1.2f * sc));
        c.drawRoundRect(r, rad, rad, strokePaint);

        if (badge != null) {
            float bh = r.height() * 0.50f;
            textPaint.setTypeface(tfBold);
            textPaint.setTextSize(bh * 0.56f);
            float bw = Math.max(bh * 1.45f, textPaint.measureText(badge) + bh * 0.65f);
            float bRight = r.right - padX * 0.75f;
            float bLeft = bRight - bw;
            rTmp3.set(bLeft, r.centerY() - bh * 0.5f, bRight, r.centerY() + bh * 0.5f);
            fillPaint.setColor(accent ? 0x3838B6FF : 0x26FFFFFF);
            c.drawRoundRect(rTmp3, bh * 0.5f, bh * 0.5f, fillPaint);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(accent ? 0xFF72D2FF : 0xE8F0F6FC);
            canvasDrawCenteredText(c, badge, rTmp3.centerX(), rTmp3.centerY());

            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(0xFFFFFFFF);
            float avail = Math.max(30f, bLeft - (r.left + padX * 0.85f) - 8f * sc);
            float maxTileSz = Math.min(txtSz * 0.96f, avail * 0.175f);
            textPaint.setTextSize(Math.max(11.5f * sc, maxTileSz));
            CharSequence ell = TextUtils.ellipsize(label, textPaint, avail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(c, ell.toString(), r.left + padX * 0.85f, r.centerY());
        } else {
            textPaint.setTypeface(tfRegular);
            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setColor(danger ? 0xFFFFB4B2 : 0xFFFFFFFF);
            float avail = Math.max(30f, r.width() - padX * 1.4f);
            float maxTileSz = Math.min(txtSz * 0.96f, avail * 0.135f);
            textPaint.setTextSize(Math.max(11.5f * sc, maxTileSz));
            CharSequence ell = TextUtils.ellipsize(label, textPaint, avail, TextUtils.TruncateAt.END);
            canvasDrawCenteredText(c, ell.toString(), r.centerX(), r.centerY());
        }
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
    // Minimalist Volume OSD, Toast, and Neutral Smoked-Glass Buttons
    // -------------------------------------------------------------------------

    private void drawVolumeOsd(Canvas c) {
        float w = 260f * sc;
        float h = 48f * sc;
        float x = rects[2] + (getWidth() - rects[2] - w) * 0.5f;
        float y = 20f * sc;
        rTmp.set(x, y, x + w, y + h);
        fillPaint.setColor(0xDC0A0D12);
        c.drawRoundRect(rTmp, 12f * sc, 12f * sc, fillPaint);
        strokePaint.setColor(0x48FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1f, 1.2f * sc));
        c.drawRoundRect(rTmp, 12f * sc, 12f * sc, strokePaint);

        textPaint.setTextAlign(Paint.Align.LEFT);
        textPaint.setColor(0xFFFFFFFF);
        textPaint.setTextSize(16f * sc);
        canvasDrawCenteredText(c, "VOL " + iState[19], x + 18f * sc, rTmp.centerY());

        float bx = x + 92f * sc;
        float bw = w - 112f * sc;
        float barH = 2.0f * sc;
        fillPaint.setColor(0x36FFFFFF);
        c.drawRect(bx, rTmp.centerY() - barH, bx + bw, rTmp.centerY() + barH, fillPaint);
        fillPaint.setColor(0xFF38B6FF);
        c.drawRect(bx, rTmp.centerY() - barH, bx + bw * (iState[19] / 100f), rTmp.centerY() + barH, fillPaint);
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
