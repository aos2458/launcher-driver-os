package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

/**
 * Viewport & Overlay Host for DriveOS's Built-in Custom ActivityView (`DriveOSActivityView`, beta 4).
 *
 * Positions `DriveOSActivityView` cleanly inside Mini Map (Page 1 Mode 3) or Page 3 (3/3),
 * strictly hides during page swipes / overlays / zoom / screen blackout so the internal SurfaceView
 * never bleeds above Settings or App Drawer, and renders crisp Pioneer glass floating pills on top:
 *  - Top-right "[ ] Full screen"
 *  - Top-left subtle backend badge ("AV · OEM" / "AV · Direct" / "AV · Root")
 *  - Bottom-left GPS App Switcher on Page 3 ("[📍 Google Maps v]" / "[📍 iGO v]")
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

    private final HostCallback callback;
    private final float density;
    private final FullScreenPillButton fullScreenBtn;
    private final MapAppPillButton mapAppBtn;
    private final BackendBadgeView backendBadgeView;
    private final BorderOverlay borderOverlay;

    private DriveOSActivityView driveOsAv;
    private boolean engineEnabled = false;
    private boolean hostResumed = true;
    private boolean lowMemoryDisabled = false;
    private boolean failedInSession = false;
    private String lastFailureReason = "";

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

        backendBadgeView = new BackendBadgeView(context);
        backendBadgeView.setVisibility(GONE);
        addView(backendBadgeView, new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START));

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
                && getVisibility() == VISIBLE && driveOsAv != null
                && driveOsAv.isShowingEmbeddedApp();
    }

    public String getLastFailureReason() {
        return lastFailureReason;
    }

    public void setEngineEnabled(boolean enabled) {
        if (this.engineEnabled == enabled) return;
        this.engineEnabled = enabled;
        if (enabled) {
            // Re-arm cleanly whenever user explicitly enables Built-in ActivityView
            failedInSession = false;
            lowMemoryDisabled = false;
            lastFailureReason = "";
            DriveOSActivityView.resetRootProbeCache();
        } else {
            hideImmediately();
            releaseDriveOsAvInternal();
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

            FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) backendBadgeView.getLayoutParams();
            blp.width = Math.max(Math.round(68f * density), Math.round(fh * 2.5f));
            blp.height = Math.max(Math.round(22f * density), Math.round(fh * 0.72f));
            blp.leftMargin = fmr;
            blp.topMargin = fmt + Math.max(0, (fh - blp.height) / 2);
            backendBadgeView.setLayoutParams(blp);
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

        ensureDriveOsAvCreated();
        if (driveOsAv == null || failedInSession) {
            return;
        }

        if (getVisibility() != VISIBLE) {
            setVisibility(VISIBLE);
            driveOsAv.onHostVisible();
        }
        driveOsAv.setTargetApp(activeMapPkg, activeMapLabel);

        if (sizeChanged || posChanged) {
            post(() -> {
                if (driveOsAv != null) {
                    driveOsAv.onLocationChangedSafe();
                }
            });
        }
        borderOverlay.invalidate();
    }

    public void hideImmediately() {
        activeSlot = SLOT_NONE;
        if (driveOsAv != null) {
            driveOsAv.onHostHidden();
        }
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
            releaseDriveOsAvInternal();
        }
    }

    public void onTrimMemoryCritical() {
        lowMemoryDisabled = true;
        hideImmediately();
        releaseDriveOsAvInternal();
    }

    public void onHostDestroy() {
        hostResumed = false;
        hideImmediately();
        releaseDriveOsAvInternal();
    }

    private void ensureDriveOsAvCreated() {
        if (driveOsAv != null || failedInSession || lowMemoryDisabled) return;

        DriveOSActivityView av = new DriveOSActivityView(getContext(), new DriveOSActivityView.StateCallback() {
            @Override
            public void onReady(DriveOSActivityView view, int displayId, int backend, String backendBadge) {
                if (view != driveOsAv) return;
                if (backendBadge != null && !backendBadge.isEmpty()) {
                    backendBadgeView.setLabel(backendBadge);
                    backendBadgeView.setVisibility(VISIBLE);
                }
            }

            @Override
            public void onActivityLaunched(
                    DriveOSActivityView view, String packageName, int backend, String backendBadge) {
                if (view != driveOsAv) return;
                if (backendBadge != null && !backendBadge.isEmpty()) {
                    backendBadgeView.setLabel(backendBadge);
                    backendBadgeView.setVisibility(VISIBLE);
                }
                if (callback != null) {
                    callback.onActivityViewStateChanged(true);
                }
            }

            @Override
            public void onFailed(DriveOSActivityView view, String reasonMessage) {
                if (view != driveOsAv) return;
                failedInSession = true;
                lastFailureReason = (reasonMessage != null) ? reasonMessage : "Built-in ActivityView unavailable";
                backendBadgeView.setVisibility(GONE);
                hideImmediately();
                releaseDriveOsAvInternal();
                if (callback != null) {
                    callback.onActivityViewFallback(lastFailureReason);
                }
            }
        });

        driveOsAv = av;
        // Insert at index 0 cleanly BEHIND borderOverlay, backendBadgeView, fullScreenBtn, and mapAppBtn
        addView(av, 0, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        av.initializeEngine();
    }

    private void releaseDriveOsAvInternal() {
        backendBadgeView.setVisibility(GONE);
        DriveOSActivityView av = driveOsAv;
        driveOsAv = null;
        if (av != null) {
            try { av.release(); } catch (Throwable ignored) {}
            try { removeView(av); } catch (Throwable ignored) {}
        }
    }

    // -------------------------------------------------------------------------
    // Floating Top-Left Subtle Backend Indicator ("AV · OEM" / "AV · Direct" / "AV · Root")
    // -------------------------------------------------------------------------

    private final class BackendBadgeView extends View {
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint txtP = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint.FontMetrics fm = new Paint.FontMetrics();
        private final RectF box = new RectF();
        private String label = "AV · OEM";

        BackendBadgeView(Context ctx) {
            super(ctx);
            setClickable(false);
            setFocusable(false);
            strokeP.setStyle(Paint.Style.STROKE);
            txtP.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            txtP.setTextAlign(Paint.Align.CENTER);
        }

        void setLabel(String next) {
            String clean = (next != null) ? next.trim() : "";
            if (!clean.equals(label)) {
                label = clean;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 4 || h <= 4 || label.isEmpty()) return;
            float pad = Math.max(1f, 1f * density);
            box.set(pad, pad, w - pad, h - pad);
            float rad = box.height() * 0.5f;

            fillP.setColor(0xC80B192B);
            c.drawRoundRect(box, rad, rad, fillP);
            strokeP.setColor(0x904EE2FF);
            strokeP.setStrokeWidth(Math.max(1f, 1.1f * density));
            c.drawRoundRect(box, rad, rad, strokeP);

            float fSz = Math.max(8.5f, Math.min(box.height() * 0.46f, 12.5f * density));
            txtP.setTextSize(fSz);
            txtP.setColor(0xFFB8F0FF);
            txtP.getFontMetrics(fm);
            float baseY = box.centerY() - (fm.ascent + fm.descent) * 0.5f;
            c.drawText(label, box.centerX(), baseY, txtP);
        }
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
