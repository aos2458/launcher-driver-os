package com.rustcar.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.hardware.display.VirtualDisplay;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Pure Java 8 Reflection Host for AOSP `android.app.ActivityView` (beta 3 — Experimental).
 *
 * Allows Android 9-11 car head units whose OEM ROM unlocked `ActivityView` (e.g. FYT UIS7862,
 * Topway TS10/TS18, Jancar RK3326, XYAuto, or rooted/priv-app head units) to embed the REAL
 * Google Maps, iGO, Waze, Sygic, or other GPS APK directly inside Mini Map (Page 1 Mode 3)
 * and Page 3 (3/3)!
 *
 * Zero-crash & Auto-Fallback Guarantees:
 * - On Android < 9, Android 12+ AOSP (where ActivityView was removed), or locked ROMs that
 *   throw SecurityException / fail VirtualDisplay init: releases cleanly and notifies the host
 *   with an exact human-readable reason while seamlessly revealing DriveOS's Native 60 FPS Map!
 * - Strictly hides when overlays, Recent Apps, Screen Blackout, or page swipes are active so
 *   the internal SurfaceView never bleeds above Settings / App Drawer.
 * - Calls `ActivityView.onLocationChanged()` whenever bounds move so touches align 1:1.
 * - Floating Pioneer glass "[ ] Full screen" + bottom-left "[GPS App v]" pills stay crisp on top.
 */
public final class ActivityViewMapHost extends FrameLayout {

    public interface HostCallback {
        void onFullScreenRequested(boolean fromPage3, String mapPackage);
        void onSelectMapAppRequested();
        void onActivityViewStateChanged(boolean activeNow);
        void onActivityViewFallback(String reasonMessage);
    }

    private static final int SLOT_NONE = 0;
    private static final int SLOT_MINI = 1;
    private static final int SLOT_PAGE3 = 2;

    private static final long READY_POLL_INTERVAL_MS = 120L;
    private static final int READY_POLL_MAX_TRIES = 22; // ~2.6s timeout -> clean auto-fallback

    private final HostCallback callback;
    private final float density;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final FullScreenPillButton fullScreenBtn;
    private final MapAppPillButton mapAppBtn;
    private final BorderOverlay borderOverlay;

    private boolean engineEnabled = false;
    private boolean hostResumed = true;
    private boolean lowMemoryDisabled = false;
    private boolean failedInSession = false;
    private String lastFailureReason = "";

    private ViewGroup activityView;
    private Method mStartActivityIntent;
    private Method mGetVirtualDisplayId;
    private Method mOnLocationChanged;
    private Method mRelease;
    private Field fVirtualDisplay;
    private Field fTaskEmbedder;

    private boolean virtualDisplayReady = false;
    private boolean activityLaunched = false;
    private String launchedPackage = "";
    private int readyPollCount = 0;

    private int activeSlot = SLOT_NONE;
    private String activeMapPkg = "";
    private String activeMapLabel = "Google Maps";
    private int curW = 0;
    private int curH = 0;
    private float curCornerRad = 16f;
    private int fsBtnW = 0;
    private int fsBtnH = 0;
    private int fsBtnMarginR = 0;
    private int fsBtnMarginT = 0;

    private final Runnable readyPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!engineEnabled || !hostResumed || activityView == null || getVisibility() != VISIBLE) {
                return;
            }
            int dispId = queryVirtualDisplayId();
            if (dispId > 0) {
                virtualDisplayReady = true;
                notifyLocationChangedSafe();
                launchTargetMapIntoActivityViewIfNeeded();
                return;
            }
            readyPollCount++;
            if (readyPollCount >= READY_POLL_MAX_TRIES) {
                triggerFallback("ROM ไม่เปิดสิทธิ์ ActivityView — กลับใช้ Native 60 FPS (ลองเปลี่ยนเป็น Map: Freeform แบบไม่ Root ได้)");
                return;
            }
            mainHandler.postDelayed(this, READY_POLL_INTERVAL_MS);
        }
    };

    public ActivityViewMapHost(Context context, HostCallback callback) {
        super(context);
        this.callback = callback;
        this.density = Math.max(1f, context.getResources().getDisplayMetrics().density);

        setBackgroundColor(Color.TRANSPARENT);
        setVisibility(GONE);
        setClipToOutline(true);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                int vw = view.getWidth();
                int vh = view.getHeight();
                if (vw > 0 && vh > 0) {
                    outline.setRoundRect(0, 0, vw, vh, curCornerRad);
                }
            }
        });

        borderOverlay = new BorderOverlay(context);
        addView(borderOverlay, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        fullScreenBtn = new FullScreenPillButton(context);
        fullScreenBtn.setOnClickListener(v -> {
            if (this.callback != null) {
                this.callback.onFullScreenRequested(activeSlot == SLOT_PAGE3, activeMapPkg);
            }
        });
        addView(fullScreenBtn, new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END));

        mapAppBtn = new MapAppPillButton(context);
        mapAppBtn.setVisibility(GONE);
        mapAppBtn.setOnClickListener(v -> {
            if (this.callback != null) {
                this.callback.onSelectMapAppRequested();
            }
        });
        addView(mapAppBtn, new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START));
    }

    public boolean isShowingEmbeddedApp() {
        return engineEnabled && !failedInSession && !lowMemoryDisabled
                && getVisibility() == VISIBLE && activityView != null
                && virtualDisplayReady && activityLaunched;
    }

    public String getLastFailureReason() {
        return lastFailureReason;
    }

    public void setEngineEnabled(boolean enabled) {
        if (this.engineEnabled == enabled) return;
        this.engineEnabled = enabled;
        if (enabled) {
            // Re-arm probe cleanly whenever user explicitly toggles ActivityView ON
            failedInSession = false;
            lowMemoryDisabled = false;
            lastFailureReason = "";
            String probeErr = probeActivityViewClass();
            if (probeErr != null) {
                triggerFallback(probeErr);
            }
        } else {
            hideImmediately();
            releaseActivityViewInternal();
        }
    }

    public void syncViewport(
            boolean shouldShow,
            boolean isPage3,
            float left,
            float top,
            float right,
            float bottom,
            float cornerRad,
            float fullScreenBtnW,
            float fullScreenBtnH,
            float fullScreenMarginR,
            float fullScreenMarginT,
            String mapPkg,
            String mapLabel) {

        int targetSlot = shouldShow ? (isPage3 ? SLOT_PAGE3 : SLOT_MINI) : SLOT_NONE;
        int w = Math.max(0, Math.round(right - left));
        int h = Math.max(0, Math.round(bottom - top));

        if (!engineEnabled || !shouldShow || w < 80 || h < 80
                || !hostResumed || failedInSession || lowMemoryDisabled) {
            hideImmediately();
            return;
        }

        activeSlot = targetSlot;
        activeMapPkg = (mapPkg != null) ? mapPkg.trim() : "";
        activeMapLabel = (mapLabel != null && !mapLabel.isEmpty()
                && !"Select Map / Navigation App".equals(mapLabel))
                ? mapLabel : "Google Maps";

        if (Math.abs(curCornerRad - cornerRad) > 0.5f) {
            curCornerRad = Math.max(0f, cornerRad);
            invalidateOutline();
        }

        boolean sizeChanged = (w != curW || h != curH);
        if (sizeChanged) {
            curW = w;
            curH = h;
            ViewGroup.LayoutParams rawLp = getLayoutParams();
            if (rawLp instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams flp = (FrameLayout.LayoutParams) rawLp;
                flp.width = w;
                flp.height = h;
                flp.gravity = Gravity.TOP | Gravity.START;
                setLayoutParams(flp);
            }
        }

        boolean posChanged = Math.abs(getTranslationX() - left) > 0.5f
                || Math.abs(getTranslationY() - top) > 0.5f;
        if (posChanged) {
            setTranslationX(left);
            setTranslationY(top);
        }

        int fw = Math.max(Math.round(88f * density), Math.round(fullScreenBtnW));
        int fh = Math.max(Math.round(30f * density), Math.round(fullScreenBtnH));
        int fmr = Math.max(Math.round(6f * density), Math.round(fullScreenMarginR));
        int fmt = Math.max(Math.round(6f * density), Math.round(fullScreenMarginT));
        if (fw != fsBtnW || fh != fsBtnH || fmr != fsBtnMarginR || fmt != fsBtnMarginT) {
            fsBtnW = fw;
            fsBtnH = fh;
            fsBtnMarginR = fmr;
            fsBtnMarginT = fmt;
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) fullScreenBtn.getLayoutParams();
            lp.width = fw;
            lp.height = fh;
            lp.rightMargin = fmr;
            lp.topMargin = fmt;
            fullScreenBtn.setLayoutParams(lp);
        }

        if (isPage3) {
            int pillH = Math.max(Math.round(32f * density), Math.round(fh * 0.88f));
            int pillW = Math.max(Math.round(112f * density), Math.min(Math.round(w * 0.28f), Math.round(pillH * 5.2f)));
            int pMargin = Math.max(Math.round(10f * density), Math.round(fmr));
            FrameLayout.LayoutParams alp = (FrameLayout.LayoutParams) mapAppBtn.getLayoutParams();
            if (alp.width != pillW || alp.height != pillH
                    || alp.leftMargin != pMargin || alp.bottomMargin != pMargin) {
                alp.width = pillW;
                alp.height = pillH;
                alp.leftMargin = pMargin;
                alp.bottomMargin = pMargin;
                mapAppBtn.setLayoutParams(alp);
            }
            if (mapAppBtn.getVisibility() != VISIBLE) {
                mapAppBtn.setVisibility(VISIBLE);
            }
            mapAppBtn.setLabel(activeMapLabel);
        } else if (mapAppBtn.getVisibility() != GONE) {
            mapAppBtn.setVisibility(GONE);
        }

        if (!ensureActivityViewCreated()) {
            return;
        }

        if (getVisibility() != VISIBLE) {
            setVisibility(VISIBLE);
            readyPollCount = 0;
            mainHandler.removeCallbacks(readyPollRunnable);
            mainHandler.postDelayed(readyPollRunnable, 90L);
        }

        if (sizeChanged || posChanged) {
            post(this::notifyLocationChangedSafe);
        }

        if (virtualDisplayReady) {
            launchTargetMapIntoActivityViewIfNeeded();
        }
        borderOverlay.invalidate();
    }

    public void hideImmediately() {
        activeSlot = SLOT_NONE;
        mainHandler.removeCallbacks(readyPollRunnable);
        if (getVisibility() != GONE) {
            setVisibility(GONE);
            if (callback != null) {
                callback.onActivityViewStateChanged(false);
            }
        }
    }

    public void onHostResume() {
        hostResumed = true;
    }

    public void onHostPause() {
        hostResumed = false;
        hideImmediately();
    }

    public void onHostStop(boolean isLowRamDevice) {
        hostResumed = false;
        hideImmediately();
        if (isLowRamDevice) {
            releaseActivityViewInternal();
        }
    }

    public void onTrimMemoryCritical() {
        lowMemoryDisabled = true;
        hideImmediately();
        releaseActivityViewInternal();
    }

    public void onHostDestroy() {
        hostResumed = false;
        hideImmediately();
        releaseActivityViewInternal();
    }

    // -------------------------------------------------------------------------
    // AOSP `android.app.ActivityView` Reflection Engine
    // -------------------------------------------------------------------------

    public static String probeActivityViewClass() {
        if (Build.VERSION.SDK_INT < 28) {
            return "ActivityView ต้องใช้ Android 9+ (เครื่องนี้ Android " + Build.VERSION.RELEASE
                    + ") — ใช้แผนที่ Native 60 FPS";
        }
        try {
            Class<?> avClass = Class.forName("android.app.ActivityView");
            avClass.getMethod("startActivity", Intent.class);
            return null;
        } catch (ClassNotFoundException e) {
            return "Android " + Build.VERSION.RELEASE
                    + " ไม่มี ActivityView — กลับใช้ Native 60 FPS (ลองเปลี่ยนเป็น Map: Freeform แบบไม่ Root ได้)";
        } catch (Throwable t) {
            return "ROM ล็อกสิทธิ์ ActivityView (" + t.getClass().getSimpleName()
                    + ") — กลับใช้ Native 60 FPS (ลอง Map: Freeform ได้)";
        }
    }

    private boolean ensureActivityViewCreated() {
        if (activityView != null) return true;
        if (failedInSession || lowMemoryDisabled) return false;

        try {
            Class<?> avClass = Class.forName("android.app.ActivityView");
            Object instance = instantiateActivityView(avClass, getContext());
            if (!(instance instanceof ViewGroup)) {
                triggerFallback("ActivityView ไม่ใช่ ViewGroup — ใช้แผนที่ Native 60 FPS");
                return false;
            }
            ViewGroup av = (ViewGroup) instance;
            mStartActivityIntent = avClass.getMethod("startActivity", Intent.class);
            mGetVirtualDisplayId = findOptionalMethod(avClass, "getVirtualDisplayId");
            mOnLocationChanged = findOptionalMethod(avClass, "onLocationChanged");
            mRelease = findOptionalMethod(avClass, "release");
            fVirtualDisplay = findOptionalField(avClass, "mVirtualDisplay");
            fTaskEmbedder = findOptionalField(avClass, "mTaskEmbedder");

            // Keep internal SurfaceView behind our floating glass pills
            configureInternalSurfaceView(av);

            activityView = av;
            virtualDisplayReady = false;
            activityLaunched = false;
            launchedPackage = "";

            // Insert at index 0 cleanly BEHIND borderOverlay, fullScreenBtn, and mapAppBtn!
            addView(av, 0, new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return true;
        } catch (Throwable t) {
            Throwable root = unwrapInvocation(t);
            triggerFallback("ROM บล็อก ActivityView (" + root.getClass().getSimpleName()
                    + ") — กลับใช้แผนที่ Native 60 FPS");
            return false;
        }
    }

    private static Object instantiateActivityView(Class<?> avClass, Context ctx) throws Exception {
        // 1. Standard OEM skin constructor across Android 9-11 (defaults singleTaskInstance=false)
        try {
            Constructor<?> c1 = avClass.getConstructor(Context.class);
            return c1.newInstance(ctx);
        } catch (NoSuchMethodException ignored) {}

        // 2. Android 9-11: ActivityView(Context, AttributeSet, int)
        try {
            Constructor<?> c3 = avClass.getConstructor(Context.class, AttributeSet.class, int.class);
            return c3.newInstance(ctx, null, 0);
        } catch (NoSuchMethodException ignored) {}

        // 3. Android 10-11: ActivityView(Context, AttributeSet, int, boolean singleTaskInstance)
        Constructor<?> c4 = avClass.getConstructor(Context.class, AttributeSet.class, int.class, boolean.class);
        return c4.newInstance(ctx, null, 0, false);
    }

    private static void configureInternalSurfaceView(ViewGroup av) {
        try {
            for (int i = 0; i < av.getChildCount(); i++) {
                View ch = av.getChildAt(i);
                if (ch instanceof SurfaceView) {
                    SurfaceView sv = (SurfaceView) ch;
                    sv.setZOrderOnTop(false);
                    sv.setZOrderMediaOverlay(false);
                }
            }
        } catch (Throwable ignored) {}
    }

    private int queryVirtualDisplayId() {
        if (activityView == null) return -1;
        // 1. Android 10-11 direct getter
        if (mGetVirtualDisplayId != null) {
            try {
                Object res = mGetVirtualDisplayId.invoke(activityView);
                if (res instanceof Integer) {
                    return (Integer) res;
                }
            } catch (Throwable ignored) {}
        }
        // 2. Android 9 mVirtualDisplay field fallback
        if (fVirtualDisplay != null) {
            try {
                Object vd = fVirtualDisplay.get(activityView);
                if (vd instanceof VirtualDisplay && ((VirtualDisplay) vd).getDisplay() != null) {
                    return ((VirtualDisplay) vd).getDisplay().getDisplayId();
                }
            } catch (Throwable ignored) {}
        }
        // 3. Android 11 mTaskEmbedder fallback
        if (fTaskEmbedder != null) {
            try {
                Object te = fTaskEmbedder.get(activityView);
                if (te != null) {
                    Method getId = findOptionalMethod(te.getClass(), "getId");
                    if (getId != null) {
                        Object res = getId.invoke(te);
                        if (res instanceof Integer) return (Integer) res;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return -1;
    }

    private void notifyLocationChangedSafe() {
        if (activityView == null || mOnLocationChanged == null || getVisibility() != VISIBLE) return;
        try {
            mOnLocationChanged.invoke(activityView);
        } catch (Throwable ignored) {}
    }

    private void launchTargetMapIntoActivityViewIfNeeded() {
        if (activityView == null || mStartActivityIntent == null || !virtualDisplayReady || failedInSession) {
            return;
        }
        String pkg = resolveTargetMapPackage();
        if (pkg.isEmpty()) {
            return;
        }
        if (activityLaunched && pkg.equals(launchedPackage)) {
            return;
        }
        Intent launch = buildEmbeddedLaunchIntent(pkg);
        if (launch == null) {
            return;
        }
        try {
            mStartActivityIntent.invoke(activityView, launch);
            activityLaunched = true;
            launchedPackage = pkg;
            notifyLocationChangedSafe();
            if (callback != null) {
                callback.onActivityViewStateChanged(true);
            }
        } catch (Throwable t) {
            Throwable root = unwrapInvocation(t);
            triggerFallback("ROM ไม่อนุญาตฝัง " + activeMapLabel + " (" + root.getClass().getSimpleName()
                    + ") — กลับใช้แผนที่ Native 60 FPS");
        }
    }

    private String resolveTargetMapPackage() {
        if (activeMapPkg != null && !activeMapPkg.isEmpty()) {
            return activeMapPkg;
        }
        // Default to Google Maps if installed
        try {
            getContext().getPackageManager().getPackageInfo("com.google.android.apps.maps", 0);
            return "com.google.android.apps.maps";
        } catch (Throwable ignored) {}
        return "";
    }

    private Intent buildEmbeddedLaunchIntent(String pkg) {
        PackageManager pm = getContext().getPackageManager();
        Intent i = null;
        try {
            i = pm.getLaunchIntentForPackage(pkg);
            if (i == null) {
                i = pm.getLeanbackLaunchIntentForPackage(pkg);
            }
            if (i == null) {
                LauncherApps la = (LauncherApps) getContext().getSystemService(Context.LAUNCHER_APPS_SERVICE);
                if (la != null) {
                    List<LauncherActivityInfo> list = la.getActivityList(pkg, Process.myUserHandle());
                    if (list != null && !list.isEmpty()) {
                        ComponentName cn = list.get(0).getComponentName();
                        i = new Intent(Intent.ACTION_MAIN);
                        i.addCategory(Intent.CATEGORY_LAUNCHER);
                        i.setComponent(cn);
                    }
                }
            }
        } catch (Throwable ignored) {}
        if (i != null) {
            // ActivityView requires NEW_TASK | MULTIPLE_TASK (or singleTaskInstance handles reuse cleanly)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        }
        return i;
    }

    private void triggerFallback(String reason) {
        failedInSession = true;
        lastFailureReason = (reason != null) ? reason : "ActivityView unavailable";
        hideImmediately();
        releaseActivityViewInternal();
        if (callback != null) {
            callback.onActivityViewFallback(lastFailureReason);
        }
    }

    private void releaseActivityViewInternal() {
        mainHandler.removeCallbacks(readyPollRunnable);
        ViewGroup av = activityView;
        activityView = null;
        virtualDisplayReady = false;
        activityLaunched = false;
        launchedPackage = "";
        if (av != null) {
            try {
                if (mRelease != null) {
                    mRelease.invoke(av);
                }
            } catch (Throwable ignored) {}
            try {
                removeView(av);
            } catch (Throwable ignored) {}
        }
    }

    private static Method findOptionalMethod(Class<?> cls, String name) {
        try {
            Method m = cls.getMethod(name);
            m.setAccessible(true);
            return m;
        } catch (Throwable ignored) {
            try {
                Method m = cls.getDeclaredMethod(name);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored2) {
                return null;
            }
        }
    }

    private static Field findOptionalField(Class<?> cls, String name) {
        try {
            Field f = cls.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Throwable unwrapInvocation(Throwable t) {
        if (t instanceof InvocationTargetException && ((InvocationTargetException) t).getTargetException() != null) {
            return ((InvocationTargetException) t).getTargetException();
        }
        return t;
    }

    // -------------------------------------------------------------------------
    // Floating Top-Right "[ ] Full screen" Pioneer Glass Pill
    // -------------------------------------------------------------------------

    private final class FullScreenPillButton extends View {
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint txtP = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint.FontMetrics fm = new Paint.FontMetrics();
        private final RectF box = new RectF();
        private boolean pressedState = false;

        FullScreenPillButton(Context ctx) {
            super(ctx);
            setClickable(true);
            setFocusable(true);
            strokeP.setStyle(Paint.Style.STROKE);
            strokeP.setStrokeCap(Paint.Cap.ROUND);
            strokeP.setStrokeJoin(Paint.Join.ROUND);
            txtP.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            txtP.setTextAlign(Paint.Align.LEFT);
            setContentDescription("Full screen map");
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    pressedState = true;
                    invalidate();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    pressedState = false;
                    invalidate();
                    break;
                default:
                    break;
            }
            return super.onTouchEvent(event);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 4 || h <= 4) return;
            float pad = Math.max(1.2f, 1.2f * density);
            box.set(pad, pad, w - pad, h - pad);
            float rad = box.height() * 0.5f;

            fillP.setColor(pressedState ? 0xEA122A48 : 0xDC0C1726);
            c.drawRoundRect(box, rad, rad, fillP);
            strokeP.setColor(pressedState ? 0xFF82D8FF : 0xDC52C4FF);
            strokeP.setStrokeWidth(Math.max(1.2f, 1.35f * density));
            c.drawRoundRect(box, rad, rad, strokeP);

            final String lbl = "Full screen";
            float iconSz = box.height() * 0.44f;
            float gap = Math.max(5f, box.height() * 0.18f);
            float maxW = Math.max(24f, box.width() - box.height() * 0.55f);
            float fSz = Math.max(10f, Math.min(box.height() * 0.42f, 16f * density));
            txtP.setTextSize(fSz);
            float lblW = txtP.measureText(lbl);
            while (fSz > 9f && (iconSz + gap + lblW) > maxW) {
                fSz -= 0.4f;
                txtP.setTextSize(fSz);
                lblW = txtP.measureText(lbl);
            }
            float startX = box.centerX() - (iconSz + gap + lblW) * 0.5f;
            float icx = startX + iconSz * 0.5f;
            float icy = box.centerY();
            float hh = iconSz * 0.46f;
            float arm = iconSz * 0.30f;

            strokeP.setColor(0xFFEAF6FF);
            strokeP.setStrokeWidth(Math.max(1.6f, iconSz * 0.13f));
            c.drawLine(icx - hh, icy - hh + arm, icx - hh, icy - hh, strokeP);
            c.drawLine(icx - hh, icy - hh, icx - hh + arm, icy - hh, strokeP);
            c.drawLine(icx + hh - arm, icy - hh, icx + hh, icy - hh, strokeP);
            c.drawLine(icx + hh, icy - hh, icx + hh, icy - hh + arm, strokeP);
            c.drawLine(icx - hh, icy + hh - arm, icx - hh, icy + hh, strokeP);
            c.drawLine(icx - hh, icy + hh, icx - hh + arm, icy + hh, strokeP);
            c.drawLine(icx + hh - arm, icy + hh, icx + hh, icy + hh, strokeP);
            c.drawLine(icx + hh, icy + hh, icx + hh, icy + hh - arm, strokeP);

            txtP.setColor(0xFFFFFFFF);
            txtP.getFontMetrics(fm);
            float baseY = icy - (fm.ascent + fm.descent) * 0.5f;
            c.drawText(lbl, startX + iconSz + gap, baseY, txtP);
        }
    }

    // -------------------------------------------------------------------------
    // Floating Bottom-Left GPS App Switcher Pill on Page 3 ("Google Maps v" / "iGO v")
    // -------------------------------------------------------------------------

    private final class MapAppPillButton extends View {
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint txtP = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint.FontMetrics fm = new Paint.FontMetrics();
        private final RectF box = new RectF();
        private final Path pinPath = new Path();
        private String label = "Google Maps";
        private boolean pressedState = false;

        MapAppPillButton(Context ctx) {
            super(ctx);
            setClickable(true);
            setFocusable(true);
            strokeP.setStyle(Paint.Style.STROKE);
            strokeP.setStrokeCap(Paint.Cap.ROUND);
            strokeP.setStrokeJoin(Paint.Join.ROUND);
            txtP.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            txtP.setTextAlign(Paint.Align.LEFT);
            setContentDescription("Switch GPS app");
        }

        void setLabel(String next) {
            String clean = (next != null && !next.trim().isEmpty()) ? next.trim() : "Google Maps";
            if (!clean.equals(label)) {
                label = clean;
                invalidate();
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    pressedState = true;
                    invalidate();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    pressedState = false;
                    invalidate();
                    break;
                default:
                    break;
            }
            return super.onTouchEvent(event);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 4 || h <= 4) return;
            float pad = Math.max(1.2f, 1.2f * density);
            box.set(pad, pad, w - pad, h - pad);
            float rad = box.height() * 0.5f;

            fillP.setColor(pressedState ? 0xEA122A48 : 0xDC0C1726);
            c.drawRoundRect(box, rad, rad, fillP);
            strokeP.setColor(pressedState ? 0xFF82D8FF : 0x7A68C8FF);
            strokeP.setStrokeWidth(Math.max(1.1f, 1.2f * density));
            c.drawRoundRect(box, rad, rad, strokeP);

            float pinR = box.height() * 0.19f;
            float pcx = box.left + box.height() * 0.48f;
            float pcy = box.centerY() - pinR * 0.22f;
            fillP.setColor(0xFF42C2FF);
            c.drawCircle(pcx, pcy, pinR, fillP);
            pinPath.reset();
            pinPath.moveTo(pcx - pinR * 0.85f, pcy + pinR * 0.35f);
            pinPath.lineTo(pcx, box.centerY() + pinR * 1.38f);
            pinPath.lineTo(pcx + pinR * 0.85f, pcy + pinR * 0.35f);
            pinPath.close();
            c.drawPath(pinPath, fillP);
            fillP.setColor(0xFF0C1726);
            c.drawCircle(pcx, pcy, pinR * 0.42f, fillP);

            float caretSz = box.height() * 0.14f;
            float caretCx = box.right - box.height() * 0.42f;
            float caretCy = box.centerY();
            strokeP.setColor(0xCC9AD8FF);
            strokeP.setStrokeWidth(Math.max(1.5f, box.height() * 0.055f));
            c.drawLine(caretCx - caretSz, caretCy - caretSz * 0.45f, caretCx, caretCy + caretSz * 0.55f, strokeP);
            c.drawLine(caretCx, caretCy + caretSz * 0.55f, caretCx + caretSz, caretCy - caretSz * 0.45f, strokeP);

            float txtLeft = pcx + pinR + Math.max(6f, box.height() * 0.20f);
            float txtAvail = Math.max(24f, (caretCx - caretSz - Math.max(6f, box.height() * 0.18f)) - txtLeft);
            float fSz = Math.max(10f, Math.min(box.height() * 0.40f, 15f * density));
            txtP.setTextSize(fSz);
            txtP.setColor(0xFFF0F7FF);
            CharSequence ell = TextUtils.ellipsize(label, txtP, txtAvail, TextUtils.TruncateAt.END);
            txtP.getFontMetrics(fm);
            float baseY = box.centerY() - (fm.ascent + fm.descent) * 0.5f;
            c.drawText(ell, 0, ell.length(), txtLeft, baseY, txtP);
        }
    }

    private final class BorderOverlay extends View {
        private final Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();

        BorderOverlay(Context ctx) {
            super(ctx);
            setClickable(false);
            setFocusable(false);
            strokeP.setStyle(Paint.Style.STROKE);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 4 || h <= 4) return;
            float sw = Math.max(1.2f, 1.3f * density);
            box.set(sw * 0.5f, sw * 0.5f, w - sw * 0.5f, h - sw * 0.5f);
            strokeP.setColor(0x5248C4FF);
            strokeP.setStrokeWidth(sw);
            c.drawRoundRect(box, curCornerRad, curCornerRad, strokeP);
        }
    }
}
