package com.rustcar.launcher;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.util.Locale;

/**
 * Single-instance, lazy-initialized embedded Google Maps / Waze WebView host for BOTH
 * Page 1 Mode 3 (Mini Map) and Page 3 (100% Full-Frame Embedded Map).
 *
 * Key automotive engineering safeguards:
 * - Zero RAM cost until Mode 3 Mini Map or Page 3 is actually viewed
 * - Single shared WebView instance (never spawns 2 Chromium renderers on 1GB-2GB head units)
 * - Immediate WebView.onPause() + GONE visibility when swiped away, dimmed, paused, or covered by overlays
 * - Low-RAM failsafe (TRIM_MEMORY_RUNNING_CRITICAL) releases WebView cleanly and falls back to native tiles
 * - Hardware GPU ViewOutlineProvider rounded clipping + crisp Pioneer smoked-glass border
 * - Top-right floating "[ ] Full screen" glass pill always reachable above interactive map canvas
 */
public final class EmbeddedWebMapHost extends FrameLayout {

    public interface HostCallback {
        void onFullScreenRequested(boolean fromPage3, String mapPackage);
        void onSelectMapAppRequested();
        void onWebMapReadyStateChanged(boolean webMapVisibleAndReady);
    }

    private static final int SLOT_NONE = 0;
    private static final int SLOT_MINI = 1;
    private static final int SLOT_PAGE3 = 2;

    private static final long MINI_RECENTER_INTERVAL_MS = 45_000L;
    private static final double RECENTER_MIN_DELTA_DEG = 0.0022; // ~240 meters

    private final HostCallback callback;
    private final float density;
    private final FullScreenPillButton fullScreenBtn;
    private final MapAppPillButton mapAppBtn;
    private final BorderAndBadgeOverlay chromeOverlay;

    private MapWebView webView;
    private boolean webViewUnavailable = false;
    private boolean lowMemoryFallback = false;
    private boolean hostResumed = true;
    private boolean pageLoadedOnce = false;
    private boolean iframeReady = false;
    private boolean pageHasError = false;
    private boolean webViewPaused = true;
    private int loadGeneration = 0;

    private int activeSlot = SLOT_NONE;
    private int loadedSlot = SLOT_NONE;
    private String loadedMapPkg = "";
    private String activeMapPkg = "";
    private String activeMapLabel = "Google Maps";
    private double lastLoadedLat = Double.NaN;
    private double lastLoadedLon = Double.NaN;
    private boolean loadedWithRealFix = false;
    private long lastLoadElapsedMs = 0L;
    private long lastUserTouchMs = 0L;

    private int curW = 0;
    private int curH = 0;
    private float curCornerRad = 16f;
    private int fsBtnW = 0;
    private int fsBtnH = 0;
    private int fsBtnMarginR = 0;
    private int fsBtnMarginT = 0;

    // Bottom live status pill (shown cleanly inside Mini Map mode only)
    private String miniStatusText = "";
    private boolean miniNavActive = false;
    private boolean miniHasGpsFix = false;

    public EmbeddedWebMapHost(Context context, HostCallback callback) {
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

        chromeOverlay = new BorderAndBadgeOverlay(context);
        addView(chromeOverlay, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        fullScreenBtn = new FullScreenPillButton(context);
        fullScreenBtn.setOnClickListener(v -> {
            if (this.callback != null) {
                this.callback.onFullScreenRequested(activeSlot == SLOT_PAGE3, activeMapPkg);
            }
        });
        LayoutParams fsLp = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        addView(fullScreenBtn, fsLp);

        mapAppBtn = new MapAppPillButton(context);
        mapAppBtn.setVisibility(GONE);
        mapAppBtn.setOnClickListener(v -> {
            if (this.callback != null) {
                this.callback.onSelectMapAppRequested();
            }
        });
        LayoutParams appLp = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        addView(mapAppBtn, appLp);
    }

    public boolean isShowingLiveWebMap() {
        return getVisibility() == VISIBLE && webView != null && pageLoadedOnce && iframeReady
                && !pageHasError && !lowMemoryFallback;
    }

    /**
     * Synchronizes exact screen-space position, size, rounded corners, and map URL with LauncherView.
     * Uses pure GPU translation during swipes so frame rate stays locked at 60 FPS.
     */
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
            double lat,
            double lon,
            boolean hasGpsFix,
            String mapPkg,
            String mapLabel,
            boolean navActive,
            String navEtaText,
            int speedKmh) {

        int targetSlot = shouldShow ? (isPage3 ? SLOT_PAGE3 : SLOT_MINI) : SLOT_NONE;
        int w = Math.max(0, Math.round(right - left));
        int h = Math.max(0, Math.round(bottom - top));

        if (!shouldShow || w < 64 || h < 64 || !hostResumed || webViewUnavailable || lowMemoryFallback || !isNetworkConnected()) {
            hideImmediately();
            return;
        }

        activeSlot = targetSlot;
        activeMapPkg = (mapPkg != null) ? mapPkg.trim() : "";
        activeMapLabel = (mapLabel != null && !mapLabel.isEmpty()
                && !"Select Map / Navigation App".equals(mapLabel))
                ? mapLabel : "Google Maps";

        miniNavActive = navActive;
        miniHasGpsFix = hasGpsFix;
        if (!isPage3) {
            if (navActive && navEtaText != null && !navEtaText.isEmpty()) {
                miniStatusText = navEtaText;
            } else if (hasGpsFix) {
                miniStatusText = Math.max(0, speedKmh) + " km/h · GPS";
            } else {
                miniStatusText = "GPS Standby";
            }
        } else {
            miniStatusText = "";
        }

        if (Math.abs(curCornerRad - cornerRad) > 0.5f) {
            curCornerRad = Math.max(0f, cornerRad);
            invalidateOutline();
        }

        // Only mutate LayoutParams when card dimensions actually change (Mini Map <-> Page 3 or screen resize)
        if (w != curW || h != curH) {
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

        // GPU hardware transform tracks swipe offset smoothly with zero layout thrash
        setTranslationX(left);
        setTranslationY(top);

        // Keep top-right Full screen pill matched 1:1 with Rust layout rects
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

        // On Page 3, show a compact bottom-left GPS App pill ("iGO ▾" / "Google Maps ▾") for 1-tap switching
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
            if (mapAppBtn.getVisibility() != (iframeReady ? VISIBLE : GONE)) {
                mapAppBtn.setVisibility(iframeReady ? VISIBLE : GONE);
            }
            mapAppBtn.setLabel(activeMapLabel);
        } else if (mapAppBtn.getVisibility() != GONE) {
            mapAppBtn.setVisibility(GONE);
        }

        ensureWebViewCreated();
        if (webView == null) {
            hideImmediately();
            return;
        }

        if (getVisibility() != VISIBLE) {
            setVisibility(VISIBLE);
        }
        resumeWebViewIfNeeded();
        maybeLoadOrRefreshMapUrl(targetSlot, lat, lon, hasGpsFix);
        chromeOverlay.invalidate();
    }

    public void hideImmediately() {
        activeSlot = SLOT_NONE;
        if (getVisibility() != GONE) {
            setVisibility(GONE);
            if (callback != null) {
                callback.onWebMapReadyStateChanged(false);
            }
        }
        pauseWebViewIfNeeded();
    }

    public void onHostResume() {
        hostResumed = true;
        // Allow retrying after a previous transient offline error
        if (pageHasError && isNetworkConnected()) {
            pageHasError = false;
            loadedSlot = SLOT_NONE;
        }
    }

    public void onHostPause() {
        hostResumed = false;
        hideImmediately();
    }

    public void onHostStop(boolean isLowRamDevice) {
        hostResumed = false;
        hideImmediately();
        if (isLowRamDevice) {
            destroyWebViewInternal(false);
        }
    }

    public void onTrimMemoryCritical() {
        lowMemoryFallback = true;
        hideImmediately();
        destroyWebViewInternal(true);
    }

    public void onHostDestroy() {
        hostResumed = false;
        destroyWebViewInternal(true);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void ensureWebViewCreated() {
        if (webView != null || webViewUnavailable || lowMemoryFallback) return;
        try {
            MapWebView wv = new MapWebView(getContext());
            wv.setBackgroundColor(0xFF0A111B);
            wv.setOverScrollMode(OVER_SCROLL_NEVER);
            wv.setHorizontalScrollBarEnabled(false);
            wv.setVerticalScrollBarEnabled(false);
            wv.setAlpha(0f); // Smooth fade-in only after page loads (0 white flash!)

            WebSettings s = wv.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setDatabaseEnabled(true);
            s.setGeolocationEnabled(true);
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            s.setUseWideViewPort(true);
            s.setLoadWithOverviewMode(true);
            s.setBuiltInZoomControls(false);
            s.setDisplayZoomControls(false);
            s.setSupportMultipleWindows(false);
            s.setAllowFileAccess(false);
            s.setAllowContentAccess(false);
            s.setMediaPlaybackRequiresUserGesture(true);
            wv.addJavascriptInterface(new MapFrameJsBridge(), "DriveOsMap");

            wv.setWebChromeClient(new WebChromeClient() {
                @Override
                public void onGeolocationPermissionsShowPrompt(
                        String origin, GeolocationPermissions.Callback cb) {
                    if (cb == null) return;
                    if (isTrustedMapOrigin(origin)) {
                        cb.invoke(origin, true, false);
                    } else {
                        cb.invoke(origin, false, false);
                    }
                }

                @Override
                public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, android.os.Message resultMsg) {
                    // Never allow target="_blank" links ("View larger map" / "Directions") to escape Page 3
                    return false;
                }
            });

            wv.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    Uri u = (request != null) ? request.getUrl() : null;
                    return handleNavigationUri(u);
                }

                @SuppressWarnings("deprecation")
                @Override
                public boolean shouldOverrideUrlLoading(WebView view, String url) {
                    return handleNavigationUri(url != null ? Uri.parse(url) : null);
                }

                @Override
                public void onPageFinished(WebView view, String url) {
                    super.onPageFinished(view, url);
                    if (view != webView || pageHasError) return;
                    pageLoadedOnce = true;
                    // Wait for MapFrameJsBridge.onIframeReady(gen) after the inner map <iframe> loads
                    // so the WebView stays transparent (showing dark native tiles) until real map tiles paint!
                }

                @Override
                public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                    if (request == null) return;
                    Uri u = request.getUrl();
                    String s = (u != null) ? u.toString().toLowerCase(Locale.US) : "";
                    if (request.isForMainFrame()
                            || s.contains("/maps/embed")
                            || s.contains("output=embed")
                            || s.contains("embed.waze.com")) {
                        onMainFrameLoadFailed();
                    }
                }

                @SuppressWarnings("deprecation")
                @Override
                public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                    String s = (failingUrl != null) ? failingUrl.toLowerCase(Locale.US) : "";
                    if (s.isEmpty() || s.contains("driveos.local") || s.contains("/maps/embed")
                            || s.contains("output=embed") || s.contains("embed.waze.com")) {
                        onMainFrameLoadFailed();
                    }
                }
            });

            webView = wv;
            webViewPaused = false;
            // Insert WebView at index 0 cleanly BEHIND chromeOverlay and fullScreenBtn!
            addView(wv, 0, new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } catch (Throwable ignored) {
            webViewUnavailable = true;
            webView = null;
        }
    }

    private void onMainFrameLoadFailed() {
        pageHasError = true;
        pageLoadedOnce = false;
        iframeReady = false;
        if (webView != null) {
            webView.animate().cancel();
            webView.setAlpha(0f);
        }
        hideImmediately();
    }

    public final class MapFrameJsBridge {
        @JavascriptInterface
        public void onIframeReady(final int gen) {
            post(() -> {
                if (webView == null || pageHasError || gen != loadGeneration) return;
                pageLoadedOnce = true;
                iframeReady = true;
                if (getVisibility() == VISIBLE) {
                    webView.animate().cancel();
                    webView.animate().alpha(1f).setDuration(240L).start();
                    mapAppBtn.setVisibility(activeSlot == SLOT_PAGE3 ? VISIBLE : GONE);
                    chromeOverlay.invalidate();
                    if (callback != null) {
                        callback.onWebMapReadyStateChanged(true);
                    }
                }
            });
        }
    }

    private boolean handleNavigationUri(Uri uri) {
        if (uri == null) return true;
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.US) : "";
        // CRITICAL: Never auto-launch external Google Maps / Waze / Play Store from WebView redirects!
        // Only an explicit user tap on the floating "[ ] Full screen" button may launch the external GPS app.
        if ("intent".equals(scheme) || "geo".equals(scheme) || "google.navigation".equals(scheme)
                || "waze".equals(scheme) || "market".equals(scheme) || "tel".equals(scheme)
                || "mailto".equals(scheme) || "sms".equals(scheme)) {
            return true;
        }
        if ("https".equals(scheme) || "http".equals(scheme)) {
            String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.US) : "";
            String path = uri.getPath() != null ? uri.getPath().toLowerCase(Locale.US) : "";
            String full = uri.toString().toLowerCase(Locale.US);
            // Block Play Store, short-link app redirects, and sign-in/external nags from hijacking Page 3 / Mini Map
            if (host.contains("play.google.com")
                    || host.equals("maps.app.goo.gl")
                    || host.equals("goo.gl")
                    || host.contains("accounts.google.com")
                    || host.contains("consent.google.com")) {
                return true;
            }
            // Allow ONLY our local wrapper origin + Google Maps iframe embed endpoints + Waze iframe embed
            if ("driveos.local".equals(host)) {
                return false;
            }
            if (host.equals("embed.waze.com")) {
                return false;
            }
            if (isTrustedMapHost(host)) {
                if (path.startsWith("/maps/embed") || full.contains("output=embed")) {
                    return false;
                }
                // Block non-embed www.google.com/maps links ("View larger map" / "Directions" / app nags)
                return true;
            }
            return true;
        }
        return true;
    }

    private void maybeLoadOrRefreshMapUrl(int targetSlot, double lat, double lon, boolean hasGpsFix) {
        if (webView == null) return;
        long now = SystemClock.elapsedRealtime();
        boolean isWazeNow = isWazePackage(activeMapPkg);
        boolean wasWaze = isWazePackage(loadedMapPkg);

        boolean slotChanged = (targetSlot != loadedSlot);
        boolean providerChanged = (isWazeNow != wasWaze);
        boolean firstRealFixUpgrade = hasGpsFix && !loadedWithRealFix && (now - lastUserTouchMs) > 4_000L;
        boolean miniMovedFar = (targetSlot == SLOT_MINI)
                && hasGpsFix
                && !Double.isNaN(lastLoadedLat)
                && (now - lastLoadElapsedMs) >= MINI_RECENTER_INTERVAL_MS
                && (now - lastUserTouchMs) >= 12_000L
                && (Math.abs(lat - lastLoadedLat) >= RECENTER_MIN_DELTA_DEG
                || Math.abs(lon - lastLoadedLon) >= RECENTER_MIN_DELTA_DEG);

        if (!slotChanged && !providerChanged && !firstRealFixUpgrade && !miniMovedFar && !pageHasError) {
            return;
        }

        pageHasError = false;
        loadedSlot = targetSlot;
        loadedMapPkg = activeMapPkg;
        lastLoadedLat = lat;
        lastLoadedLon = lon;
        loadedWithRealFix = hasGpsFix;
        lastLoadElapsedMs = now;
        final int gen = ++loadGeneration;

        String embedUrl = buildEmbedIframeUrl(targetSlot, lat, lon, isWazeNow);
        String wrapperHtml = buildIframeWrapperHtml(embedUrl, targetSlot == SLOT_MINI, gen);
        if (slotChanged || providerChanged || !iframeReady) {
            iframeReady = false;
            webView.animate().cancel();
            webView.setAlpha(0f); // Reveal dark native tile map underneath during iframe load (0 white flash!)
            if (callback != null) {
                callback.onWebMapReadyStateChanged(false);
            }
        }
        try {
            webView.loadDataWithBaseURL("https://driveos.local/", wrapperHtml, "text/html", "UTF-8", null);
        } catch (Throwable ignored) {
            onMainFrameLoadFailed();
        }
    }

    private String buildEmbedIframeUrl(int slot, double lat, double lon, boolean useWaze) {
        String lang = Locale.getDefault().getLanguage();
        if (lang == null || lang.isEmpty()) lang = "th";
        int zoom = (slot == SLOT_MINI) ? 15 : 16;
        if (useWaze) {
            return String.format(Locale.US,
                    "https://embed.waze.com/iframe?zoom=%d&lat=%.5f&lon=%.5f&pin=1",
                    zoom, lat, lon);
        }
        // Keyless Google Maps iframe embed WITHOUT q=:
        // - Must be hosted inside an <iframe> (Google init_embed.js checks window.parent !== window)
        // - Omitting q= eliminates the bulky top-left place info card so roads & street names fill 100% of frame
        // - Zero Android intent:// redirects into the external Google Maps APK
        return String.format(Locale.US,
                "https://maps.google.com/maps?ll=%.5f,%.5f&z=%d&t=m&hl=%s&output=embed",
                lat, lon, zoom, lang);
    }

    private static String buildIframeWrapperHtml(String iframeUrl, boolean isMini, int gen) {
        // NOTE: Never apply filter:invert() to html/body (that inverts #0a111b dark bg into bright light-gray!).
        // Apply automotive night-mode inversion EXCLUSIVELY to the <iframe> element, and use Android 7.1-safe
        // top/left/width/height CSS (avoiding Chrome 87+ "inset:0").
        String safeUrl = iframeUrl.replace("&", "&amp;").replace("\"", "&quot;");
        String extraBottom = isMini ? "height:calc(100% + 26px);" : "height:100%;";
        return "<!DOCTYPE html><html><head>"
                + "<meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no\">"
                + "<style>"
                + "html,body{margin:0;padding:0;width:100%;height:100%;overflow:hidden;background:#0a111b;}"
                + "iframe{position:fixed;top:0;left:0;width:100%;" + extraBottom + "border:0;display:block;"
                + "background:#e5e3df;"
                + "-webkit-filter:invert(92%) hue-rotate(180deg) brightness(93%) contrast(95%);"
                + "filter:invert(92%) hue-rotate(180deg) brightness(93%) contrast(95%);}"
                + "</style></head><body>"
                + "<iframe id=\"m\" src=\"" + safeUrl + "\" allow=\"geolocation\" "
                + "referrerpolicy=\"no-referrer-when-downgrade\" "
                + "onload=\"setTimeout(function(){if(window.DriveOsMap&&DriveOsMap.onIframeReady){"
                + "DriveOsMap.onIframeReady(" + gen + ");}},550);\"></iframe>"
                + "</body></html>";
    }

    private void resumeWebViewIfNeeded() {
        if (webView != null && webViewPaused) {
            try {
                webView.onResume();
                webView.resumeTimers();
            } catch (Throwable ignored) {}
            webViewPaused = false;
        }
    }

    private void pauseWebViewIfNeeded() {
        if (webView != null) {
            webView.resetTouchState();
        }
        if (webView != null && !webViewPaused) {
            try {
                webView.onPause();
                webView.pauseTimers();
            } catch (Throwable ignored) {}
            webViewPaused = true;
        }
    }

    private void destroyWebViewInternal(boolean permanent) {
        MapWebView wv = webView;
        webView = null;
        pageLoadedOnce = false;
        iframeReady = false;
        pageHasError = false;
        loadedSlot = SLOT_NONE;
        webViewPaused = true;
        loadGeneration++;
        if (wv != null) {
            wv.resetTouchState();
            try {
                wv.removeJavascriptInterface("DriveOsMap");
            } catch (Throwable ignored) {}
            try {
                removeView(wv);
                wv.stopLoading();
                wv.loadUrl("about:blank");
                wv.onPause();
                wv.removeAllViews();
                wv.destroy();
            } catch (Throwable ignored) {}
        }
        if (permanent && callback != null) {
            callback.onWebMapReadyStateChanged(false);
        }
    }

    private static boolean isWazePackage(String pkg) {
        return pkg != null && pkg.toLowerCase(Locale.US).contains("waze");
    }

    private static boolean isTrustedMapHost(String host) {
        if (host == null || host.isEmpty()) return false;
        return host.equals("google.com") || host.endsWith(".google.com")
                || host.equals("google.co.th") || host.endsWith(".google.co.th")
                || host.equals("waze.com") || host.endsWith(".waze.com")
                || host.endsWith(".gstatic.com");
    }

    private static boolean isTrustedMapOrigin(String origin) {
        if (origin == null || origin.isEmpty()) return false;
        try {
            Uri u = Uri.parse(origin);
            String scheme = u.getScheme() != null ? u.getScheme().toLowerCase(Locale.US) : "";
            String host = u.getHost() != null ? u.getHost().toLowerCase(Locale.US) : "";
            if (!"https".equals(scheme)) return false;
            return isTrustedMapHost(host);
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private boolean isNetworkConnected() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable ignored) {
            return true;
        }
    }

    // -------------------------------------------------------------------------
    // Automotive Single-Finger Pan WebView (translates 1-finger drag into rigid
    // parallel 2-pointer pan so Google Maps / Waze embeds pan smoothly with 1 finger
    // while keeping taps, double-tap zoom, and real 2-finger pinch-zoom 100% native!)
    // -------------------------------------------------------------------------

    private final class MapWebView extends WebView {
        private static final int STATE_IDLE = 0;
        private static final int STATE_PENDING = 1;
        private static final int STATE_SYNTH_PAN = 2;
        private static final int STATE_PASSTHROUGH = 3;

        private final float panSlopSq;
        private final MotionEvent.PointerProperties[] props1 = new MotionEvent.PointerProperties[1];
        private final MotionEvent.PointerProperties[] props2 = new MotionEvent.PointerProperties[2];
        private final MotionEvent.PointerCoords[] coords1 = new MotionEvent.PointerCoords[1];
        private final MotionEvent.PointerCoords[] coords2 = new MotionEvent.PointerCoords[2];

        private int gestureState = STATE_IDLE;
        private long synthDownTime = 0L;
        private long lastSynthTime = 0L;
        private float downX = 0f;
        private float downY = 0f;
        private float synthSepX = 0f;
        private MotionEvent pendingDownEvent = null;

        MapWebView(Context ctx) {
            super(ctx);
            float scaledSlop = ViewConfiguration.get(ctx).getScaledTouchSlop();
            float slop = Math.max(5.5f * density, scaledSlop * 0.65f);
            this.panSlopSq = slop * slop;

            MotionEvent.PointerProperties p0 = new MotionEvent.PointerProperties();
            p0.id = 0;
            p0.toolType = MotionEvent.TOOL_TYPE_FINGER;
            MotionEvent.PointerProperties p1 = new MotionEvent.PointerProperties();
            p1.id = 1;
            p1.toolType = MotionEvent.TOOL_TYPE_FINGER;
            props1[0] = p0;
            props2[0] = p0;
            props2[1] = p1;

            coords1[0] = new MotionEvent.PointerCoords();
            coords2[0] = new MotionEvent.PointerCoords();
            coords2[1] = new MotionEvent.PointerCoords();
        }

        void resetTouchState() {
            if (pendingDownEvent != null) {
                pendingDownEvent.recycle();
                pendingDownEvent = null;
            }
            if (gestureState == STATE_SYNTH_PAN) {
                dispatchSynthCancel(SystemClock.uptimeMillis());
            }
            gestureState = STATE_IDLE;
        }

        @Override
        @SuppressLint("ClickableViewAccessibility")
        public boolean onTouchEvent(MotionEvent event) {
            if (event == null || !iframeReady) return false;
            lastUserTouchMs = SystemClock.elapsedRealtime();

            final int action = event.getActionMasked();
            switch (action) {
                case MotionEvent.ACTION_DOWN: {
                    if (pendingDownEvent != null) {
                        pendingDownEvent.recycle();
                        pendingDownEvent = null;
                    }
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    if (event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) {
                        gestureState = STATE_PASSTHROUGH;
                        return super.onTouchEvent(event);
                    }
                    gestureState = STATE_PENDING;
                    synthDownTime = event.getDownTime();
                    lastSynthTime = synthDownTime;
                    downX = event.getX();
                    downY = event.getY();
                    pendingDownEvent = MotionEvent.obtain(event);
                    return true;
                }

                case MotionEvent.ACTION_POINTER_DOWN: {
                    if (gestureState == STATE_PENDING) {
                        if (pendingDownEvent != null) {
                            super.onTouchEvent(pendingDownEvent);
                            pendingDownEvent.recycle();
                            pendingDownEvent = null;
                        }
                        gestureState = STATE_PASSTHROUGH;
                        return super.onTouchEvent(event);
                    }
                    if (gestureState == STATE_SYNTH_PAN) {
                        dispatchSynthCancel(event.getEventTime());
                        gestureState = STATE_IDLE;
                        return true;
                    }
                    return gestureState == STATE_PASSTHROUGH && super.onTouchEvent(event);
                }

                case MotionEvent.ACTION_MOVE: {
                    if (gestureState == STATE_PENDING) {
                        float cx = event.getX();
                        float cy = event.getY();
                        float dx = cx - downX;
                        float dy = cy - downY;
                        if ((dx * dx + dy * dy) >= panSlopSq) {
                            if (pendingDownEvent != null) {
                                pendingDownEvent.recycle();
                                pendingDownEvent = null;
                            }
                            float vw = Math.max(64f, getWidth());
                            float sep = Math.min(36f * density, Math.max(24f * density, vw * 0.14f));
                            synthSepX = (downX + sep <= vw - 6f) ? sep : -sep;
                            gestureState = STATE_SYNTH_PAN;

                            long t0 = synthDownTime;
                            long t1 = Math.max(t0 + 1L, event.getEventTime() - 1L);
                            long t2 = Math.max(t1 + 1L, event.getEventTime());
                            lastSynthTime = t0;
                            dispatch1(MotionEvent.ACTION_DOWN, t0, downX, downY);
                            dispatch2(
                                    MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                                    t1, downX, downY, downX + synthSepX, downY);
                            dispatch2(MotionEvent.ACTION_MOVE, t2, cx, cy, cx + synthSepX, cy);
                        }
                        return true;
                    }
                    if (gestureState == STATE_SYNTH_PAN) {
                        float cx = event.getX();
                        float cy = event.getY();
                        long t = Math.max(lastSynthTime + 1L, event.getEventTime());
                        dispatch2(MotionEvent.ACTION_MOVE, t, cx, cy, cx + synthSepX, cy);
                        return true;
                    }
                    if (gestureState == STATE_PASSTHROUGH) {
                        return super.onTouchEvent(event);
                    }
                    return true;
                }

                case MotionEvent.ACTION_POINTER_UP: {
                    if (gestureState == STATE_PASSTHROUGH) {
                        return super.onTouchEvent(event);
                    }
                    return true;
                }

                case MotionEvent.ACTION_UP: {
                    if (gestureState == STATE_PENDING) {
                        if (pendingDownEvent != null) {
                            super.onTouchEvent(pendingDownEvent);
                            pendingDownEvent.recycle();
                            pendingDownEvent = null;
                        }
                        gestureState = STATE_IDLE;
                        return super.onTouchEvent(event);
                    }
                    if (gestureState == STATE_SYNTH_PAN) {
                        float cx = event.getX();
                        float cy = event.getY();
                        long tUp1 = Math.max(lastSynthTime + 1L, event.getEventTime());
                        long tUp0 = tUp1 + 1L;
                        dispatch2(
                                MotionEvent.ACTION_POINTER_UP | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                                tUp1, cx, cy, cx + synthSepX, cy);
                        dispatch1(MotionEvent.ACTION_UP, tUp0, cx, cy);
                        gestureState = STATE_IDLE;
                        return true;
                    }
                    if (gestureState == STATE_PASSTHROUGH) {
                        gestureState = STATE_IDLE;
                        return super.onTouchEvent(event);
                    }
                    gestureState = STATE_IDLE;
                    return true;
                }

                case MotionEvent.ACTION_CANCEL: {
                    if (pendingDownEvent != null) {
                        pendingDownEvent.recycle();
                        pendingDownEvent = null;
                    }
                    if (gestureState == STATE_SYNTH_PAN) {
                        dispatchSynthCancel(event.getEventTime());
                        gestureState = STATE_IDLE;
                        return true;
                    }
                    if (gestureState == STATE_PASSTHROUGH) {
                        gestureState = STATE_IDLE;
                        return super.onTouchEvent(event);
                    }
                    gestureState = STATE_IDLE;
                    return true;
                }

                default:
                    return super.onTouchEvent(event);
            }
        }

        private void dispatch1(int action, long eventTime, float x0, float y0) {
            long t = Math.max(lastSynthTime, eventTime);
            lastSynthTime = t;
            coords1[0].clear();
            coords1[0].x = x0;
            coords1[0].y = y0;
            coords1[0].pressure = 1.0f;
            coords1[0].size = 0.1f;
            MotionEvent ev = MotionEvent.obtain(
                    synthDownTime, t, action, 1, props1, coords1,
                    0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
            try {
                super.onTouchEvent(ev);
            } finally {
                ev.recycle();
            }
        }

        private void dispatch2(int action, long eventTime, float x0, float y0, float x1, float y1) {
            long t = Math.max(lastSynthTime, eventTime);
            lastSynthTime = t;
            coords2[0].clear();
            coords2[0].x = x0;
            coords2[0].y = y0;
            coords2[0].pressure = 1.0f;
            coords2[0].size = 0.1f;
            coords2[1].clear();
            coords2[1].x = x1;
            coords2[1].y = y1;
            coords2[1].pressure = 1.0f;
            coords2[1].size = 0.1f;
            MotionEvent ev = MotionEvent.obtain(
                    synthDownTime, t, action, 2, props2, coords2,
                    0, 0, 1.0f, 1.0f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
            try {
                super.onTouchEvent(ev);
            } finally {
                ev.recycle();
            }
        }

        private void dispatchSynthCancel(long eventTime) {
            long t = Math.max(lastSynthTime + 1L, eventTime);
            dispatch2(MotionEvent.ACTION_CANCEL, t, downX, downY, downX + synthSepX, downY);
        }
    }

    // -------------------------------------------------------------------------
    // Floating Top-Right "[ ] Full screen" Pioneer Glass Pill Button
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
    // Floating Bottom-Left GPS App Switcher Pill on Page 3 (e.g. "iGO ▾" / "Google Maps ▾")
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

            // Left crisp cyan GPS pin icon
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

            // Right small downward caret indicating tappable GPS app switcher
            float caretSz = box.height() * 0.14f;
            float caretCx = box.right - box.height() * 0.42f;
            float caretCy = box.centerY();
            strokeP.setColor(0xCC9AD8FF);
            strokeP.setStrokeWidth(Math.max(1.5f, box.height() * 0.055f));
            c.drawLine(caretCx - caretSz, caretCy - caretSz * 0.45f, caretCx, caretCy + caretSz * 0.55f, strokeP);
            c.drawLine(caretCx, caretCy + caretSz * 0.55f, caretCx + caretSz, caretCy - caretSz * 0.45f, strokeP);

            // Selected GPS app name (e.g. "iGO", "Sygic", "Waze", "Google Maps")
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

    // -------------------------------------------------------------------------
    // Crisp Smoked-Glass Outer Rim + Compact Mini-Map Bottom Status Pill
    // -------------------------------------------------------------------------

    private final class BorderAndBadgeOverlay extends View {
        private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokeP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint txtP = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private final Paint.FontMetrics fm = new Paint.FontMetrics();
        private final RectF box = new RectF();
        private final RectF pill = new RectF();

        BorderAndBadgeOverlay(Context ctx) {
            super(ctx);
            setClickable(false);
            setFocusable(false);
            strokeP.setStyle(Paint.Style.STROKE);
            txtP.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 4 || h <= 4) return;

            // Crisp translucent glass frame matching Media & Weather cards
            float sw = Math.max(1.2f, 1.3f * density);
            box.set(sw * 0.5f, sw * 0.5f, w - sw * 0.5f, h - sw * 0.5f);
            strokeP.setColor(0x4AFFFFFF);
            strokeP.setStrokeWidth(sw);
            c.drawRoundRect(box, curCornerRad, curCornerRad, strokeP);

            // In Mode 3 Mini Map, float compact live GPS / ETA pill at bottom-right ONLY once live WebView is visible
            // (while WebView is transparent/loading, LauncherView draws the native dark map + matching pills underneath)
            if (activeSlot == SLOT_MINI && iframeReady && miniStatusText != null && !miniStatusText.isEmpty()) {
                float bPad = Math.max(8f, w * 0.032f);
                float pH = Math.max(22f, h * 0.165f);
                float pBot = h - Math.max(6f, h * 0.042f);
                float pTop = pBot - pH;
                float fontSz = Math.max(10f, Math.min(pH * 0.50f, 14f * density));
                txtP.setTextSize(fontSz);
                float maxPW = w * 0.68f;
                float dotR = Math.max(3f, pH * 0.16f);
                float txtAvail = Math.max(30f, maxPW - dotR * 2f - pH * 0.95f);
                CharSequence ell = TextUtils.ellipsize(miniStatusText, txtP, txtAvail, TextUtils.TruncateAt.END);
                float pW = Math.min(maxPW, txtP.measureText(ell, 0, ell.length()) + dotR * 2f + pH * 0.95f);

                pill.set(w - bPad - pW, pTop, w - bPad, pBot);
                fillP.setColor(0xDE0A111D);
                c.drawRoundRect(pill, pH * 0.5f, pH * 0.5f, fillP);
                strokeP.setColor(miniNavActive ? 0x8834D399 : 0x48FFFFFF);
                strokeP.setStrokeWidth(Math.max(1f, 1.05f * density));
                c.drawRoundRect(pill, pH * 0.5f, pH * 0.5f, strokeP);

                float dCx = pill.left + pH * 0.44f;
                fillP.setColor(miniNavActive ? 0xFF34D399 : (miniHasGpsFix ? 0xFF38B6FF : 0xFF94A3B8));
                c.drawCircle(dCx, pill.centerY(), dotR, fillP);

                txtP.setTextAlign(Paint.Align.LEFT);
                txtP.setColor(miniNavActive ? 0xFF6EE7B7 : 0xFFEAF2FA);
                txtP.getFontMetrics(fm);
                float baseY = pill.centerY() - (fm.ascent + fm.descent) * 0.5f;
                c.drawText(ell, 0, ell.length(), dCx + dotR + Math.max(5f, pH * 0.20f), baseY, txtP);

                // Subtle bottom-left selected map label
                float brandAvail = (pill.left - bPad * 1.6f);
                if (brandAvail > 36f) {
                    txtP.setColor(0xDDEAF2FA);
                    txtP.setTextSize(Math.max(10f, Math.min(pH * 0.48f, 13f * density)));
                    CharSequence ellBrand = TextUtils.ellipsize(activeMapLabel, txtP, brandAvail, TextUtils.TruncateAt.END);
                    txtP.getFontMetrics(fm);
                    float by = pill.centerY() - (fm.ascent + fm.descent) * 0.5f;
                    // Subtle dark backing pill for WCAG AA readability over any map road
                    float bw = txtP.measureText(ellBrand, 0, ellBrand.length()) + 12f * density;
                    pill.set(bPad - 2f, pTop + pH * 0.10f, bPad - 2f + bw, pBot - pH * 0.10f);
                    fillP.setColor(0xAE080E18);
                    c.drawRoundRect(pill, pill.height() * 0.5f, pill.height() * 0.5f, fillP);
                    c.drawText(ellBrand, 0, ellBrand.length(), bPad + 4f * density, by, txtP);
                }
            }
        }
    }
}
