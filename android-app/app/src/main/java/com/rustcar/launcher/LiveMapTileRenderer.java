package com.rustcar.launcher;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.MotionEvent;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLException;

/**
 * Built-in Real Google Maps 60 FPS Automotive Engine for Android 7.1+ car head units (beta gmap 5).
 * - ZERO WebView / ZERO Play Services / ZERO API key required
 * - Real Google Maps HiDPI Retina tiles (`mt0..mt3.google.com/vt`, Thai+EN streets & POIs, Z11..Z19)
 * - 4 one-tap Google Maps layers:
 *     0: Google Night + Live Traffic (Hue-Preserving GPU Night Matrix -> vivid green/amber/red traffic!)
 *     1: Google Night Road (Clean dark navigation without traffic lines)
 *     2: Google Satellite Hybrid (Aerial imagery + Thai street names & POIs)
 *     3: Google Day + Live Traffic (Bright daytime Google Maps with live traffic)
 * - Auto RAM-aware resolution (`scale=2` 512px Retina on >1.2GB RAM; `scale=1` 256px on <=1.2GB Low-RAM)
 * - Persistent disk cache (`driveos_gmap_tiles_v5`) with 4-minute auto-refresh for Live Traffic
 * - True 1-finger pan + smooth fling inertia + 2-finger pinch-to-zoom + double-tap zoom
 * - Automatic fallback to Esri / OpenStreetMap if Google tile servers are unreachable
 */
public final class LiveMapTileRenderer {

    public interface TileUpdateListener {
        void onMapTileReady();
    }

    public static final int LAYER_GMAP_NIGHT_TRAFFIC = 0;
    public static final int LAYER_GMAP_NIGHT = 1;
    public static final int LAYER_GMAP_SATELLITE = 2;
    public static final int LAYER_GMAP_DAY_TRAFFIC = 3;
    public static final int LAYER_COUNT = 4;

    public static final float MIN_ZOOM = 11.0f;
    public static final float MAX_ZOOM = 19.0f;

    private static final String PREFS_NAME = "driveos_gmap_prefs";
    private static final String KEY_MAP_LAYER = "gmap_layer_v5";

    private static final int MAX_DISK_TILES = 240;
    private static final int MAX_TILE_BYTES = 512 * 1024;
    private static final long TRAFFIC_CACHE_TTL_MS = 4L * 60L * 1000L; // 4 min live traffic freshness
    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 6_000;
    private static final long FAIL_RETRY_COOLDOWN_MS = 12_000L;
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 11; DriveOS beta-gmap-7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    // -------------------------------------------------------------------------
    // Independent 60 FPS Interactive Camera (one for Mini Map, one for Page 3)
    // -------------------------------------------------------------------------

    public static final class MapCamera {
        private static final int TOUCH_IDLE = 0;
        private static final int TOUCH_DOWN_SINGLE = 1;
        private static final int TOUCH_PAN = 2;
        private static final int TOUCH_PINCH = 3;

        private final float defaultZoom;
        private final float anchorYFrac;
        private final float baseTilePx;
        private final float touchSlopPx;
        private final float doubleTapSlopSq;

        private boolean initialized = false;
        private double lat = 13.7563;
        private double lon = 100.5018;
        private float zoom;
        private float targetZoom;
        private boolean followGps = true;
        private boolean headingUp = false;
        private float displayBearingDeg = 0f;

        // Smooth fling & fly-to physics
        private float velX = 0f;
        private float velY = 0f;
        private boolean flyAnimating = false;
        private double flyTargetLat = 0.0;
        private double flyTargetLon = 0.0;
        private long lastTickMs = 0L;

        // Touch tracking (zero per-frame allocations)
        private int touchMode = TOUCH_IDLE;
        private float downX = 0f;
        private float downY = 0f;
        private float lastX = 0f;
        private float lastY = 0f;
        private long lastMoveMs = 0L;
        private float prevPinchSpan = 0f;
        private float prevPinchMidX = 0f;
        private float prevPinchMidY = 0f;
        private long lastTapUpMs = 0L;
        private float lastTapUpX = 0f;
        private float lastTapUpY = 0f;

        public MapCamera(float density, float defaultZoom, float anchorYFrac) {
            this.defaultZoom = clampZoom(defaultZoom);
            this.zoom = this.defaultZoom;
            this.targetZoom = this.defaultZoom;
            this.anchorYFrac = anchorYFrac;
            float tileScale = Math.max(0.85f, Math.min(1.50f, density * 0.85f));
            this.baseTilePx = 256f * tileScale;
            this.touchSlopPx = Math.max(7f * density, 7f);
            float dtSlop = Math.max(36f * density, 36f);
            this.doubleTapSlopSq = dtSlop * dtSlop;
        }

        public boolean isFollowingGps() {
            return followGps;
        }

        public boolean isHeadingUp() {
            return headingUp;
        }

        public float getZoom() {
            return zoom;
        }

        public int getZoomInt() {
            return Math.round(zoom);
        }

        public float getDisplayBearingDeg() {
            return headingUp ? displayBearingDeg : 0f;
        }

        public double getCenterLat() {
            return lat;
        }

        public double getCenterLon() {
            return lon;
        }

        public float getAnchorYFrac() {
            return anchorYFrac;
        }

        public boolean onGpsUpdate(double gpsLat, double gpsLon, float gpsBearingDeg, boolean hasFix) {
            if (!initialized) {
                lat = clampLat(gpsLat);
                lon = wrapLon(gpsLon);
                displayBearingDeg = normalizeDeg(gpsBearingDeg);
                initialized = true;
                return false;
            }
            if (!followGps || touchMode != TOUCH_IDLE) {
                return false;
            }
            double tLat = clampLat(gpsLat);
            double tLon = wrapLon(gpsLon);
            double dLat = Math.abs(tLat - lat);
            double dLon = Math.abs(tLon - lon);
            if (dLat > 0.08 || dLon > 0.08) {
                lat = tLat;
                lon = tLon;
                flyAnimating = false;
                return false;
            }
            boolean moved = (dLat > 0.000012 || dLon > 0.000012);
            if (moved) {
                flyTargetLat = tLat;
                flyTargetLon = tLon;
                flyAnimating = true;
                lastTickMs = SystemClock.uptimeMillis();
            }
            boolean turned = hasFix && headingUp
                    && Math.abs(shortestAngleDiff(displayBearingDeg, normalizeDeg(gpsBearingDeg))) > 0.8f;
            return moved || turned;
        }

        public void syncFromGps(double gpsLat, double gpsLon, float gpsBearingDeg, boolean hasFix) {
            if (!initialized) {
                lat = clampLat(gpsLat);
                lon = wrapLon(gpsLon);
                displayBearingDeg = normalizeDeg(gpsBearingDeg);
                initialized = true;
            }
        }

        public void recenterOnGps(double gpsLat, double gpsLon, boolean resetZoom) {
            followGps = true;
            velX = 0f;
            velY = 0f;
            flyTargetLat = clampLat(gpsLat);
            flyTargetLon = wrapLon(gpsLon);
            flyAnimating = true;
            if (resetZoom) {
                targetZoom = defaultZoom;
            }
            lastTickMs = SystemClock.uptimeMillis();
        }

        /**
         * Smart compass button action:
         * - If user had panned away from GPS: smoothly flies back to GPS car position.
         * - If already locked on GPS: toggles North-Up <-> Heading-Up (returns true if Heading-Up).
         */
        public boolean onCompassOrRecenterTapped(double gpsLat, double gpsLon, float gpsBearingDeg) {
            if (!followGps) {
                recenterOnGps(gpsLat, gpsLon, false);
                return headingUp;
            }
            headingUp = !headingUp;
            if (headingUp) {
                displayBearingDeg = normalizeDeg(gpsBearingDeg);
            }
            lastTickMs = SystemClock.uptimeMillis();
            return headingUp;
        }

        public void stepZoom(float delta) {
            targetZoom = clampZoom(Math.round(targetZoom + delta));
            lastTickMs = SystemClock.uptimeMillis();
        }

        public void focusForNavigation(double gpsLat, double gpsLon, float navZoom) {
            followGps = true;
            velX = 0f;
            velY = 0f;
            flyTargetLat = clampLat(gpsLat);
            flyTargetLon = wrapLon(gpsLon);
            flyAnimating = true;
            targetZoom = clampZoom(navZoom);
            lastTickMs = SystemClock.uptimeMillis();
        }

        public void startActiveNavigation(double gpsLat, double gpsLon, float bearingDeg, float navZoom) {
            headingUp = true;
            displayBearingDeg = normalizeDeg(bearingDeg);
            focusForNavigation(gpsLat, gpsLon, navZoom);
        }

        /**
         * Converts any screen touch coordinate (sx, sy) inside mapBounds into exact geographic (lat, lon),
         * accurately accounting for fractional zoom and Heading-Up rotation (for Long-Press destination pin!).
         */
        public void screenToLatLon(float sx, float sy, RectF bounds, double[] outLatLon) {
            if (bounds == null || outLatLon == null || outLatLon.length < 2) return;
            float pivX = bounds.centerX();
            float pivY = bounds.top + bounds.height() * anchorYFrac;
            double ox = sx - pivX;
            double oy = sy - pivY;

            double rotDeg = headingUp ? displayBearingDeg : 0.0;
            double rad = Math.toRadians(rotDeg);
            double cos = Math.cos(rad);
            double sin = Math.sin(rad);
            double worldPx = baseTilePx * Math.pow(2.0, zoom);
            if (worldPx <= 1.0) {
                outLatLon[0] = lat;
                outLatLon[1] = lon;
                return;
            }
            double wx = (ox * cos - oy * sin) / worldPx;
            double wy = (ox * sin + oy * cos) / worldPx;
            double nx = lonToNormX(lon) + wx;
            double ny = Math.max(0.001, Math.min(0.999, latToNormY(lat) + wy));
            outLatLon[0] = clampLat(normYToLat(ny));
            outLatLon[1] = wrapLon(normXToLon(nx));
        }

        public void cancelTouch() {
            touchMode = TOUCH_IDLE;
        }

        /**
         * Handles 1-finger pan, fling inertia, 2-finger pinch-to-zoom, and double-tap zoom.
         * Returns:
         *   0 = consumed (dragging / pinching / double-tap zoom / animations active)
         *   1 = clean single tap (caller may handle as tap if desired)
         */
        public int onTouchEvent(MotionEvent ev, RectF mapBounds) {
            if (ev == null || mapBounds == null || mapBounds.width() < 24f || mapBounds.height() < 24f) {
                return 0;
            }
            int action = ev.getActionMasked();
            long now = SystemClock.uptimeMillis();

            switch (action) {
                case MotionEvent.ACTION_DOWN: {
                    touchMode = TOUCH_DOWN_SINGLE;
                    downX = lastX = ev.getX();
                    downY = lastY = ev.getY();
                    lastMoveMs = now;
                    velX = 0f;
                    velY = 0f;
                    flyAnimating = false;
                    return 0;
                }

                case MotionEvent.ACTION_POINTER_DOWN: {
                    if (ev.getPointerCount() >= 2) {
                        touchMode = TOUCH_PINCH;
                        followGps = false;
                        flyAnimating = false;
                        velX = 0f;
                        velY = 0f;
                        prevPinchSpan = computeSpan(ev);
                        prevPinchMidX = (ev.getX(0) + ev.getX(1)) * 0.5f;
                        prevPinchMidY = (ev.getY(0) + ev.getY(1)) * 0.5f;
                        targetZoom = zoom;
                    }
                    return 0;
                }

                case MotionEvent.ACTION_MOVE: {
                    if (touchMode == TOUCH_PINCH && ev.getPointerCount() >= 2) {
                        float span = computeSpan(ev);
                        float midX = (ev.getX(0) + ev.getX(1)) * 0.5f;
                        float midY = (ev.getY(0) + ev.getY(1)) * 0.5f;

                        // Pan by midpoint delta
                        float mdx = midX - prevPinchMidX;
                        float mdy = midY - prevPinchMidY;
                        if (Math.abs(mdx) > 0.01f || Math.abs(mdy) > 0.01f) {
                            panByScreenPixels(mdx, mdy);
                        }

                        // Continuous pinch zoom anchored around the exact midpoint between fingers!
                        if (prevPinchSpan > 16f && span > 16f) {
                            float ratio = span / prevPinchSpan;
                            if (ratio > 0.5f && ratio < 2.0f) {
                                float dz = (float) (Math.log(ratio) / Math.log(2.0));
                                float nextZoom = clampZoom(zoom + dz);
                                applyZoomAroundScreenPoint(nextZoom, midX, midY, mapBounds);
                                targetZoom = zoom;
                            }
                        }

                        prevPinchSpan = span;
                        prevPinchMidX = midX;
                        prevPinchMidY = midY;
                        return 0;
                    }

                    if (touchMode == TOUCH_DOWN_SINGLE || touchMode == TOUCH_PAN) {
                        float cx = ev.getX();
                        float cy = ev.getY();
                        if (touchMode == TOUCH_DOWN_SINGLE) {
                            float tdx = cx - downX;
                            float tdy = cy - downY;
                            if ((tdx * tdx + tdy * tdy) < touchSlopPx * touchSlopPx) {
                                return 0;
                            }
                            touchMode = TOUCH_PAN;
                            followGps = false;
                            flyAnimating = false;
                            lastX = downX;
                            lastY = downY;
                        }
                        float dx = cx - lastX;
                        float dy = cy - lastY;
                        long dtMs = Math.max(1L, now - lastMoveMs);
                        panByScreenPixels(dx, dy);
                        float instVx = dx / (dtMs * 0.001f);
                        float instVy = dy / (dtMs * 0.001f);
                        velX = velX * 0.45f + instVx * 0.55f;
                        velY = velY * 0.45f + instVy * 0.55f;
                        lastX = cx;
                        lastY = cy;
                        lastMoveMs = now;
                        return 0;
                    }
                    return 0;
                }

                case MotionEvent.ACTION_POINTER_UP: {
                    if (touchMode == TOUCH_PINCH) {
                        int remaining = (ev.getActionIndex() == 0) ? 1 : 0;
                        if (ev.getPointerCount() > 1 && remaining < ev.getPointerCount()) {
                            touchMode = TOUCH_PAN;
                            lastX = ev.getX(remaining);
                            lastY = ev.getY(remaining);
                            lastMoveMs = now;
                            velX = 0f;
                            velY = 0f;
                        } else {
                            touchMode = TOUCH_IDLE;
                        }
                    }
                    return 0;
                }

                case MotionEvent.ACTION_UP: {
                    int prev = touchMode;
                    touchMode = TOUCH_IDLE;
                    if (prev == TOUCH_PAN) {
                        // Cap extreme velocity spikes; kick off smooth 60 FPS fling inertia
                        float speed = (float) Math.hypot(velX, velY);
                        float maxSpeed = 3200f;
                        if (speed > maxSpeed) {
                            float s = maxSpeed / speed;
                            velX *= s;
                            velY *= s;
                        }
                        if (now - lastMoveMs > 90L || speed < 45f) {
                            velX = 0f;
                            velY = 0f;
                        }
                        lastTickMs = now;
                        return 0;
                    }
                    if (prev == TOUCH_DOWN_SINGLE) {
                        float ux = ev.getX();
                        float uy = ev.getY();
                        float ddx = ux - lastTapUpX;
                        float ddy = uy - lastTapUpY;
                        if ((now - lastTapUpMs) <= 290L && (ddx * ddx + ddy * ddy) <= doubleTapSlopSq) {
                            // Double-tap zoom +1.0 smoothly!
                            lastTapUpMs = 0L;
                            followGps = false;
                            float nextZ = clampZoom((float) Math.min(MAX_ZOOM, Math.floor(targetZoom + 1.001f)));
                            // Slightly nudge center toward tapped point before zooming in
                            float pivX = mapBounds.centerX();
                            float pivY = mapBounds.top + mapBounds.height() * anchorYFrac;
                            panByScreenPixels((pivX - ux) * 0.35f, (pivY - uy) * 0.35f);
                            targetZoom = nextZ;
                            lastTickMs = now;
                            return 0;
                        }
                        lastTapUpMs = now;
                        lastTapUpX = ux;
                        lastTapUpY = uy;
                        return 1; // Single tap!
                    }
                    return 0;
                }

                case MotionEvent.ACTION_CANCEL: {
                    touchMode = TOUCH_IDLE;
                    velX = 0f;
                    velY = 0f;
                    return 0;
                }

                default:
                    return 0;
            }
        }

        /**
         * Advances fling inertia, smooth zoom easing, fly-to-GPS, and bearing smoothing.
         * Returns true while still animating (60 FPS); false when settled (0% CPU!).
         */
        public boolean tick(long nowMs, double gpsLat, double gpsLon, float gpsBearingDeg, boolean hasFix) {
            if (lastTickMs == 0L) {
                lastTickMs = nowMs;
            }
            float dt = Math.min(0.05f, Math.max(0.001f, (nowMs - lastTickMs) * 0.001f));
            lastTickMs = nowMs;
            boolean active = false;

            // 1. Fling inertia
            if (touchMode == TOUCH_IDLE && (Math.abs(velX) > 10f || Math.abs(velY) > 10f)) {
                panByScreenPixels(velX * dt, velY * dt);
                float decay = (float) Math.exp(-5.8 * dt);
                velX *= decay;
                velY *= decay;
                if (Math.hypot(velX, velY) < 12f) {
                    velX = 0f;
                    velY = 0f;
                } else {
                    active = true;
                }
            }

            // 2. Smooth fly-to GPS when Recenter tapped
            if (flyAnimating) {
                flyTargetLat = clampLat(gpsLat);
                flyTargetLon = wrapLon(gpsLon);
                double dLat = flyTargetLat - lat;
                double dLon = flyTargetLon - lon;
                double alpha = 1.0 - Math.exp(-11.0 * dt);
                lat = clampLat(lat + dLat * alpha);
                lon = wrapLon(lon + dLon * alpha);
                if (Math.abs(dLat) < 0.000015 && Math.abs(dLon) < 0.000015) {
                    lat = flyTargetLat;
                    lon = flyTargetLon;
                    flyAnimating = false;
                } else {
                    active = true;
                }
            }

            // 3. Smooth zoom interpolation (+ / - / double-tap / recenter)
            if (touchMode != TOUCH_PINCH && Math.abs(targetZoom - zoom) > 0.003f) {
                float alpha = (float) (1.0 - Math.exp(-14.0 * dt));
                zoom = clampZoom(zoom + (targetZoom - zoom) * alpha);
                if (Math.abs(targetZoom - zoom) <= 0.005f) {
                    zoom = targetZoom;
                } else {
                    active = true;
                }
            }

            // 4. Smooth Heading-Up <-> North-Up bearing rotation
            float goalBearing = (headingUp && hasFix) ? normalizeDeg(gpsBearingDeg) : 0f;
            float bDiff = shortestAngleDiff(displayBearingDeg, goalBearing);
            if (Math.abs(bDiff) > 0.25f) {
                float alpha = (float) (1.0 - Math.exp(-10.0 * dt));
                displayBearingDeg = normalizeDeg(displayBearingDeg + bDiff * alpha);
                if (Math.abs(shortestAngleDiff(displayBearingDeg, goalBearing)) > 0.35f) {
                    active = true;
                } else {
                    displayBearingDeg = goalBearing;
                }
            } else {
                displayBearingDeg = goalBearing;
            }

            return active;
        }

        private void panByScreenPixels(float dx, float dy) {
            double worldPx = baseTilePx * Math.pow(2.0, zoom);
            if (worldPx <= 1.0) return;

            double rotDeg = headingUp ? displayBearingDeg : 0.0;
            double rad = Math.toRadians(rotDeg);
            double cos = Math.cos(rad);
            double sin = Math.sin(rad);
            double dWorldX = (-dx * cos + dy * sin) / worldPx;
            double dWorldY = (-dx * sin - dy * cos) / worldPx;

            double nx = lonToNormX(lon) + dWorldX;
            double ny = latToNormY(lat) + dWorldY;
            ny = Math.max(0.001, Math.min(0.999, ny));

            lon = wrapLon(normXToLon(nx));
            lat = clampLat(normYToLat(ny));
        }

        private void applyZoomAroundScreenPoint(float newZoom, float screenX, float screenY, RectF bounds) {
            float oldZoom = zoom;
            if (Math.abs(newZoom - oldZoom) < 0.0001f) return;

            float pivX = bounds.centerX();
            float pivY = bounds.top + bounds.height() * anchorYFrac;
            float ox = screenX - pivX;
            float oy = screenY - pivY;

            // Keep the exact geographic coordinate under (screenX, screenY) pinned during pinch!
            double rotDeg = headingUp ? displayBearingDeg : 0.0;
            double rad = Math.toRadians(rotDeg);
            double cos = Math.cos(rad);
            double sin = Math.sin(rad);
            double oldWorldPx = baseTilePx * Math.pow(2.0, oldZoom);
            double newWorldPx = baseTilePx * Math.pow(2.0, newZoom);

            double wx = (ox * cos - oy * sin);
            double wy = (ox * sin + oy * cos);

            double scaleDiff = (1.0 / oldWorldPx) - (1.0 / newWorldPx);
            double nx = lonToNormX(lon) + wx * scaleDiff;
            double ny = Math.max(0.001, Math.min(0.999, latToNormY(lat) + wy * scaleDiff));

            lon = wrapLon(normXToLon(nx));
            lat = clampLat(normYToLat(ny));
            zoom = newZoom;
        }

        private static float computeSpan(MotionEvent ev) {
            float dx = ev.getX(0) - ev.getX(1);
            float dy = ev.getY(0) - ev.getY(1);
            return (float) Math.hypot(dx, dy);
        }
    }

    // -------------------------------------------------------------------------
    // Renderer State & Pre-Allocated Tools
    // -------------------------------------------------------------------------

    private final Context appCtx;
    private final TileUpdateListener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService tileExec = Executors.newFixedThreadPool(4);
    private final File diskCacheDir;
    private final float density;
    private final float baseTilePx;
    private final int tileScaleParam; // 2 = 512px Retina HiDPI, 1 = 256px Low-RAM
    private final ColorMatrixColorFilter googleNightFilter;

    private final MapCamera miniCamera;
    private final MapCamera page3Camera;

    private final LruCache<String, Bitmap> ramCache;
    private final Set<String> inFlight = Collections.synchronizedSet(new HashSet<String>());
    private volatile int mapLayer = LAYER_GMAP_NIGHT_TRAFFIC;
    private volatile boolean destroyed = false;
    private volatile boolean paused = false;
    private volatile long lastNetworkFailMs = 0L;
    private volatile boolean tileNotifyPosted = false;
    private volatile int diskTrimCounter = 0;

    // Pre-allocated drawing tools (zero per-frame allocations)
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint routeGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint routeCasingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint routeCorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint routeDonePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final Path chevronPath = new Path();
    private final Path routeAheadPath = new Path();
    private final Path routeDonePath = new Path();
    private final Path destPinPath = new Path();
    private final Rect tileSrc = new Rect();
    private final RectF tileDst = new RectF();
    private LinearGradient topScrimGrad;
    private LinearGradient botScrimGrad;
    private float cachedScrimTop = -1f;
    private float cachedScrimBot = -1f;

    private final Runnable notifyMainRunnable = new Runnable() {
        @Override
        public void run() {
            tileNotifyPosted = false;
            if (!destroyed && !paused && listener != null) {
                listener.onMapTileReady();
            }
        }
    };

    public LiveMapTileRenderer(Context context, TileUpdateListener listener) {
        this.appCtx = context.getApplicationContext();
        this.listener = listener;
        this.density = Math.max(1f, appCtx.getResources().getDisplayMetrics().density);
        float tileScale = Math.max(0.85f, Math.min(1.50f, density * 0.85f));
        this.baseTilePx = 256f * tileScale;

        // Auto-select Retina 512px Google Maps tiles on >1.2GB RAM vs lightweight 256px on <=1.2GB Low-RAM
        boolean lowRam = detectLowRam(appCtx);
        this.tileScaleParam = lowRam ? 1 : 2;
        int maxRamTiles = lowRam ? 40 : 36;
        this.ramCache = new LruCache<String, Bitmap>(maxRamTiles) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return 1;
            }
        };

        // v5 cache stores real Google Maps tiles (Night+Traffic, Night, Satellite Hybrid, Day+Traffic)
        this.diskCacheDir = new File(appCtx.getCacheDir(), "driveos_gmap_tiles_v5");

        // Exact Hue-Preserving Invert (Invert + 180deg BT.601 Hue Rotation + Google Maps Night Slate lift):
        // White land -> #1C2532 dark slate, black Thai text -> crisp white, water -> deep ocean blue,
        // parks -> deep forest green, AND Google Live Traffic stays 100% TRUE GREEN / AMBER / RED!
        ColorMatrix cm = new ColorMatrix(new float[]{
                 0.3457f, -1.0096f, -0.1961f, 0f, 241.3f,
                -0.5143f, -0.1496f, -0.1961f, 0f, 250.3f,
                -0.5143f, -1.0096f,  0.6639f, 0f, 263.3f,
                 0f,       0f,       0f,      1f,   0f
        });
        this.googleNightFilter = new ColorMatrixColorFilter(cm);

        // Restore persisted Google Maps layer preference
        try {
            SharedPreferences sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            int saved = sp.getInt(KEY_MAP_LAYER, LAYER_GMAP_NIGHT_TRAFFIC);
            this.mapLayer = (saved >= 0 && saved < LAYER_COUNT) ? saved : LAYER_GMAP_NIGHT_TRAFFIC;
        } catch (Throwable ignored) {
            this.mapLayer = LAYER_GMAP_NIGHT_TRAFFIC;
        }
        applyLayerPaintFilter();

        this.miniCamera = new MapCamera(density, 15.0f, 0.56f);
        this.page3Camera = new MapCamera(density, 16.0f, 0.54f);

        try {
            if (!diskCacheDir.exists()) {
                diskCacheDir.mkdirs();
            }
        } catch (Throwable ignored) {}
        strokePaint.setStyle(Paint.Style.STROKE);
        initRoutePaints();
    }

    private static boolean detectLowRam(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;
            if (am.isLowRamDevice()) return true;
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.totalMem > 0L && mi.totalMem <= (1250L * 1024L * 1024L);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public int getMapLayer() {
        return mapLayer;
    }

    public boolean isTrafficLayerActive() {
        return mapLayer == LAYER_GMAP_NIGHT_TRAFFIC || mapLayer == LAYER_GMAP_DAY_TRAFFIC;
    }

    public boolean isDarkMapLayer() {
        return mapLayer == LAYER_GMAP_NIGHT_TRAFFIC || mapLayer == LAYER_GMAP_NIGHT;
    }

    public String getMapLayerShortLabel() {
        switch (mapLayer) {
            case LAYER_GMAP_NIGHT_TRAFFIC: return "Night · Traffic";
            case LAYER_GMAP_NIGHT:         return "Night Road";
            case LAYER_GMAP_SATELLITE:     return "Satellite";
            case LAYER_GMAP_DAY_TRAFFIC:   return "Day · Traffic";
            default:                       return "Google Maps";
        }
    }

    public String cycleMapLayer() {
        mapLayer = (mapLayer + 1) % LAYER_COUNT;
        applyLayerPaintFilter();
        lastNetworkFailMs = 0L;
        try {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putInt(KEY_MAP_LAYER, mapLayer)
                    .apply();
        } catch (Throwable ignored) {}
        return getMapLayerShortLabel();
    }

    private void applyLayerPaintFilter() {
        if (mapLayer == LAYER_GMAP_NIGHT_TRAFFIC || mapLayer == LAYER_GMAP_NIGHT) {
            bmpPaint.setColorFilter(googleNightFilter);
        } else {
            bmpPaint.setColorFilter(null);
        }
    }

    /** Night+Traffic (0) and Day+Traffic (3) share identical tile bytes (bucket 0) -> 0ms instant switch! */
    private static int layerToBucket(int layer) {
        if (layer == LAYER_GMAP_NIGHT) return 1;
        if (layer == LAYER_GMAP_SATELLITE) return 2;
        return 0; // m,traffic
    }

    private void initRoutePaints() {
        routeGlowPaint.setStyle(Paint.Style.STROKE);
        routeGlowPaint.setStrokeCap(Paint.Cap.ROUND);
        routeGlowPaint.setStrokeJoin(Paint.Join.ROUND);
        routeGlowPaint.setColor(0x4238B6FF);

        routeCasingPaint.setStyle(Paint.Style.STROKE);
        routeCasingPaint.setStrokeCap(Paint.Cap.ROUND);
        routeCasingPaint.setStrokeJoin(Paint.Join.ROUND);
        routeCasingPaint.setColor(0xEE0B3A7A);

        routeCorePaint.setStyle(Paint.Style.STROKE);
        routeCorePaint.setStrokeCap(Paint.Cap.ROUND);
        routeCorePaint.setStrokeJoin(Paint.Join.ROUND);
        routeCorePaint.setColor(0xFF2B9BFF);

        routeDonePaint.setStyle(Paint.Style.STROKE);
        routeDonePaint.setStrokeCap(Paint.Cap.ROUND);
        routeDonePaint.setStrokeJoin(Paint.Join.ROUND);
        routeDonePaint.setColor(0x70345B84);
    }

    public MapCamera getMiniCamera() {
        return miniCamera;
    }

    public MapCamera getPage3Camera() {
        return page3Camera;
    }

    public void onHostResume() {
        paused = false;
        lastNetworkFailMs = 0L;
    }

    public void onHostPause() {
        paused = true;
        miniCamera.cancelTouch();
        page3Camera.cancelTouch();
    }

    public void onTrimMemory() {
        ramCache.evictAll();
    }

    public void release() {
        destroyed = true;
        paused = true;
        mainHandler.removeCallbacks(notifyMainRunnable);
        ramCache.evictAll();
        try {
            tileExec.shutdownNow();
        } catch (Throwable ignored) {}
    }

    /**
     * Renders the clipped 60 FPS Native Interactive Dark Map using the specified camera,
     * with smooth fractional zoom, parent-tile instant zoom fallback, Heading-Up rotation,
     * and world-accurate live GPS car puck.
     */
    public void drawInteractiveMap(
            Canvas canvas,
            RectF bounds,
            float cornerRad,
            MapCamera camera,
            double gpsLat,
            double gpsLon,
            float gpsBearingDeg,
            boolean hasGpsFix,
            boolean fetchAllowed) {
        drawInteractiveMap(canvas, bounds, cornerRad, camera, gpsLat, gpsLon, gpsBearingDeg, hasGpsFix, fetchAllowed, null);
    }

    public void drawInteractiveMap(
            Canvas canvas,
            RectF bounds,
            float cornerRad,
            MapCamera camera,
            double gpsLat,
            double gpsLon,
            float gpsBearingDeg,
            boolean hasGpsFix,
            boolean fetchAllowed,
            NativeRouteManager.ActiveRoute activeRoute) {
        if (bounds == null || bounds.width() < 24f || bounds.height() < 24f || camera == null) return;

        camera.syncFromGps(gpsLat, gpsLon, gpsBearingDeg, hasGpsFix);
        drawMapInternal(
                canvas,
                bounds,
                cornerRad,
                camera.getCenterLat(),
                camera.getCenterLon(),
                camera.getZoom(),
                camera.getDisplayBearingDeg(),
                camera.getAnchorYFrac(),
                gpsLat,
                gpsLon,
                gpsBearingDeg,
                hasGpsFix,
                fetchAllowed,
                activeRoute);
    }

    /**
     * Convenience overload for static snapshot / zoom-in-out transitions.
     */
    public void drawLiveMap(
            Canvas canvas,
            RectF bounds,
            float cornerRad,
            double lat,
            double lon,
            float bearingDeg,
            int zoomLevel,
            boolean hasGpsFix,
            boolean fetchAllowed,
            float markerOffsetYFrac) {
        if (bounds == null || bounds.width() < 24f || bounds.height() < 24f) return;
        drawMapInternal(
                canvas,
                bounds,
                cornerRad,
                lat,
                lon,
                clampZoom(zoomLevel),
                0f,
                markerOffsetYFrac,
                lat,
                lon,
                bearingDeg,
                hasGpsFix,
                fetchAllowed,
                null);
    }

    private void drawMapInternal(
            Canvas canvas,
            RectF bounds,
            float cornerRad,
            double camLat,
            double camLon,
            float zoomF,
            float mapRotateDeg,
            float pivotYFrac,
            double gpsLat,
            double gpsLon,
            float gpsBearingDeg,
            boolean hasGpsFix,
            boolean fetchAllowed,
            NativeRouteManager.ActiveRoute activeRoute) {

        float clampedZ = clampZoom(zoomF);
        int baseZ = Math.max(11, Math.min(19, (int) Math.floor(clampedZ)));
        float fracScale = (float) Math.pow(2.0, clampedZ - baseZ);
        float tilePx = baseTilePx * fracScale;
        int curLayer = this.mapLayer;
        int bucket = layerToBucket(curLayer);

        int n = 1 << baseZ;
        double fx = lonToNormX(wrapLon(camLon)) * n;
        double fy = latToNormY(clampLat(camLat)) * n;

        float pivotX = bounds.centerX();
        float pivotY = bounds.top + bounds.height() * pivotYFrac;

        canvas.save();
        clipPath.reset();
        clipPath.addRoundRect(bounds, cornerRad, cornerRad, Path.Direction.CW);
        canvas.clipPath(clipPath);

        // 1. Layer-matched backdrop (Google Night slate, deep satellite navy, or soft daytime Google slate)
        fillPaint.setShader(null);
        fillPaint.setColor(curLayer == LAYER_GMAP_DAY_TRAFFIC ? 0xFFE6ECF3 : 0xFF141D29);
        canvas.drawRect(bounds, fillPaint);

        // Rotate world layer around pivot when Heading-Up is enabled
        boolean rotated = Math.abs(mapRotateDeg) > 0.25f;
        canvas.save();
        if (rotated) {
            canvas.rotate(-mapRotateDeg, pivotX, pivotY);
        }

        int centerTx = (int) Math.floor(fx);
        int centerTy = (int) Math.floor(fy);
        float centerOriginX = pivotX - (float) ((fx - centerTx) * tilePx);
        float centerOriginY = pivotY - (float) ((fy - centerTy) * tilePx);

        // Expand tile coverage radius cleanly when rotated so corners NEVER show empty triangles!
        float covLeft;
        float covRight;
        float covTop;
        float covBottom;
        if (rotated) {
            float halfDiag = (float) (Math.hypot(bounds.width(), bounds.height()) * 0.58);
            covLeft = pivotX - halfDiag;
            covRight = pivotX + halfDiag;
            covTop = pivotY - halfDiag;
            covBottom = pivotY + halfDiag;
        } else {
            covLeft = bounds.left;
            covRight = bounds.right;
            covTop = bounds.top;
            covBottom = bounds.bottom;
        }

        int minDx = (int) Math.floor((covLeft - centerOriginX) / tilePx) - 1;
        int maxDx = (int) Math.ceil((covRight - centerOriginX) / tilePx);
        int minDy = (int) Math.floor((covTop - centerOriginY) / tilePx) - 1;
        int maxDy = (int) Math.ceil((covBottom - centerOriginY) / tilePx);

        int drawnTiles = 0;
        for (int dy = minDy; dy <= maxDy; dy++) {
            int ty = centerTy + dy;
            if (ty < 0 || ty >= n) continue;
            float top = centerOriginY + dy * tilePx;
            if (top > covBottom || top + tilePx < covTop) continue;

            for (int dx = minDx; dx <= maxDx; dx++) {
                int tx = ((centerTx + dx) % n + n) % n;
                float left = centerOriginX + dx * tilePx;
                if (left > covRight || left + tilePx < covLeft) continue;

                tileDst.set(left - 0.5f, top - 0.5f, left + tilePx + 0.5f, top + tilePx + 0.5f);
                String key = "G" + bucket + "_" + baseZ + "_" + tx + "_" + ty;
                Bitmap tile = ramCache.get(key);
                if (tile != null && !tile.isRecycled()) {
                    canvas.drawBitmap(tile, null, tileDst, bmpPaint);
                    drawnTiles++;
                } else {
                    // Instant parent-tile fallback while zooming/panning -> zero blank flashes!
                    if (!drawParentFallbackTile(canvas, bucket, baseZ, tx, ty, tileDst)) {
                        drawFallbackGridCell(canvas, left, top, tilePx);
                    } else {
                        drawnTiles++;
                    }
                    if (fetchAllowed && !paused && !destroyed) {
                        enqueueTileLoad(bucket, baseZ, tx, ty, key);
                    }
                }
            }
        }

        // 2. Glowing Google-Maps-Style Blue Route Polyline + Crimson Destination Pin (if destination set!)
        if (activeRoute != null && activeRoute.polyLats != null && activeRoute.polyLats.length >= 2) {
            drawActiveRouteOverlay(canvas, bounds, activeRoute, n, fx, fy, pivotX, pivotY, tilePx, mapRotateDeg);
        }

        // 3. Live GPS Navigation Puck rendered ON TOP of route at car's TRUE geographic world coordinate!
        double gpsFx = lonToNormX(wrapLon(gpsLon)) * n;
        double gpsFy = latToNormY(clampLat(gpsLat)) * n;
        float puckX = pivotX + (float) ((gpsFx - fx) * tilePx);
        float puckY = pivotY + (float) ((gpsFy - fy) * tilePx);
        float margin = Math.max(bounds.width(), bounds.height());
        if (puckX >= bounds.left - margin && puckX <= bounds.right + margin
                && puckY >= bounds.top - margin && puckY <= bounds.bottom + margin) {
            float puckR = Math.max(12f, Math.min(22f, Math.min(bounds.width(), bounds.height()) * 0.068f));
            drawGpsNavigationPuck(canvas, puckX, puckY, puckR, gpsBearingDeg, hasGpsFix);
        }

        canvas.restore(); // End map rotation transform

        // Subtle dark automotive glass veil (skipped on Day/Satellite so colors stay crisp) + HUD contrast scrims
        if (drawnTiles > 0 && (curLayer == LAYER_GMAP_NIGHT_TRAFFIC || curLayer == LAYER_GMAP_NIGHT)) {
            fillPaint.setShader(null);
            fillPaint.setColor(0x10050912);
            canvas.drawRect(bounds, fillPaint);
        }
        ensureScrimShaders(bounds);
        if (topScrimGrad != null) {
            fillPaint.setShader(topScrimGrad);
            canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + bounds.height() * 0.25f, fillPaint);
        }
        if (botScrimGrad != null) {
            fillPaint.setShader(botScrimGrad);
            canvas.drawRect(bounds.left, bounds.bottom - bounds.height() * 0.30f, bounds.right, bounds.bottom, fillPaint);
        }
        fillPaint.setShader(null);

        canvas.restore();
    }

    private void drawActiveRouteOverlay(
            Canvas c,
            RectF bounds,
            NativeRouteManager.ActiveRoute route,
            int n,
            double fx,
            double fy,
            float pivotX,
            float pivotY,
            float tilePx,
            float mapRotateDeg) {
        double[] lats = route.polyLats;
        double[] lons = route.polyLons;
        int len = lats.length;
        int splitIdx = Math.max(0, Math.min(len - 1, route.closestPolyIndex));

        float minSide = Math.min(bounds.width(), bounds.height());
        float coreW = Math.max(3.6f * density, Math.min(7.2f * density, minSide * 0.017f));
        routeGlowPaint.setStrokeWidth(coreW * 2.25f);
        routeCasingPaint.setStrokeWidth(coreW * 1.48f);
        routeCorePaint.setStrokeWidth(coreW);
        routeDonePaint.setStrokeWidth(coreW * 0.90f);

        // Already-driven segment behind the car (dimmed blue)
        if (splitIdx > 0) {
            routeDonePath.reset();
            boolean first = true;
            float prevPx = 0f, prevPy = 0f;
            for (int i = 0; i <= splitIdx; i++) {
                float px = pivotX + (float) ((lonToNormX(wrapLon(lons[i])) * n - fx) * tilePx);
                float py = pivotY + (float) ((latToNormY(clampLat(lats[i])) * n - fy) * tilePx);
                if (first) {
                    routeDonePath.moveTo(px, py);
                    prevPx = px; prevPy = py; first = false;
                } else if (i == splitIdx || Math.abs(px - prevPx) >= 1.5f || Math.abs(py - prevPy) >= 1.5f) {
                    routeDonePath.lineTo(px, py);
                    prevPx = px; prevPy = py;
                }
            }
            c.drawPath(routeDonePath, routeDonePaint);
        }

        // Active route ahead (glowing Google Maps electric blue with dark navy casing)
        routeAheadPath.reset();
        boolean first = true;
        float prevPx = 0f, prevPy = 0f;
        for (int i = splitIdx; i < len; i++) {
            float px = pivotX + (float) ((lonToNormX(wrapLon(lons[i])) * n - fx) * tilePx);
            float py = pivotY + (float) ((latToNormY(clampLat(lats[i])) * n - fy) * tilePx);
            if (first) {
                routeAheadPath.moveTo(px, py);
                prevPx = px; prevPy = py; first = false;
            } else if (i == len - 1 || Math.abs(px - prevPx) >= 1.5f || Math.abs(py - prevPy) >= 1.5f) {
                routeAheadPath.lineTo(px, py);
                prevPx = px; prevPy = py;
            }
        }
        c.drawPath(routeAheadPath, routeGlowPaint);
        c.drawPath(routeAheadPath, routeCasingPaint);
        c.drawPath(routeAheadPath, routeCorePaint);

        // Classic Google Maps Crimson Destination Teardrop Pin (always upright even in Heading-Up mode!)
        float destX = pivotX + (float) ((lonToNormX(wrapLon(route.destLon)) * n - fx) * tilePx);
        float destY = pivotY + (float) ((latToNormY(clampLat(route.destLat)) * n - fy) * tilePx);
        float pinR = Math.max(8f * density, Math.min(13f * density, minSide * 0.042f));
        c.save();
        c.translate(destX, destY);
        if (Math.abs(mapRotateDeg) > 0.25f) {
            c.rotate(mapRotateDeg); // Counter-rotate so destination pin stands upright!
        }
        // Subtle ground shadow ring
        fillPaint.setShader(null);
        fillPaint.setColor(0x55000000);
        c.drawOval(-pinR * 0.65f, -pinR * 0.24f, pinR * 0.65f, pinR * 0.24f, fillPaint);

        float headCy = -pinR * 1.58f;
        destPinPath.reset();
        destPinPath.moveTo(0f, 0f);
        destPinPath.lineTo(-pinR * 0.88f, headCy + pinR * 0.36f);
        destPinPath.lineTo(pinR * 0.88f, headCy + pinR * 0.36f);
        destPinPath.close();
        fillPaint.setColor(0xFFEA4335);
        c.drawPath(destPinPath, fillPaint);
        c.drawCircle(0f, headCy, pinR, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0xFFFFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.5f, pinR * 0.14f));
        c.drawCircle(0f, headCy, pinR, strokePaint);
        fillPaint.setColor(0xFFFFFFFF);
        c.drawCircle(0f, headCy, pinR * 0.38f, fillPaint);
        c.restore();
    }

    private boolean drawParentFallbackTile(Canvas canvas, int bucket, int z, int tx, int ty, RectF dst) {
        for (int shift = 1; shift <= 3; shift++) {
            int pz = z - shift;
            if (pz < 11) break;
            int ptx = tx >> shift;
            int pty = ty >> shift;
            Bitmap parent = ramCache.get("G" + bucket + "_" + pz + "_" + ptx + "_" + pty);
            if (parent != null && !parent.isRecycled()) {
                int div = 1 << shift;
                int subX = tx & (div - 1);
                int subY = ty & (div - 1);
                int pw = parent.getWidth();
                int ph = parent.getHeight();
                int sx = (subX * pw) / div;
                int sy = (subY * ph) / div;
                int sw = Math.max(1, pw / div);
                int sh = Math.max(1, ph / div);
                tileSrc.set(sx, sy, Math.min(pw, sx + sw), Math.min(ph, sy + sh));
                canvas.drawBitmap(parent, tileSrc, dst, bmpPaint);
                return true;
            }
        }
        return false;
    }

    private void ensureScrimShaders(RectF bounds) {
        if (topScrimGrad != null
                && Math.abs(bounds.top - cachedScrimTop) < 1f
                && Math.abs(bounds.bottom - cachedScrimBot) < 1f) {
            return;
        }
        cachedScrimTop = bounds.top;
        cachedScrimBot = bounds.bottom;
        topScrimGrad = new LinearGradient(
                0f, bounds.top, 0f, bounds.top + Math.max(1f, bounds.height() * 0.25f),
                0x76050912, 0x00050912, Shader.TileMode.CLAMP);
        botScrimGrad = new LinearGradient(
                0f, bounds.bottom - Math.max(1f, bounds.height() * 0.30f), 0f, bounds.bottom,
                0x00050912, 0xA6050912, Shader.TileMode.CLAMP);
    }

    private void drawFallbackGridCell(Canvas c, float left, float top, float tilePx) {
        strokePaint.setShader(null);
        strokePaint.setColor(0x16587898);
        strokePaint.setStrokeWidth(Math.max(1f, density * 0.7f));
        float step = tilePx * 0.25f;
        for (int i = 0; i < 4; i++) {
            float x = left + i * step;
            float y = top + i * step;
            c.drawLine(x, top, x, top + tilePx, strokePaint);
            c.drawLine(left, y, left + tilePx, y, strokePaint);
        }
    }

    private void drawGpsNavigationPuck(
            Canvas c, float cx, float cy, float r, float bearingDeg, boolean hasFix) {
        // Soft automotive GPS lock halo
        fillPaint.setShader(null);
        fillPaint.setColor(hasFix ? 0x3C1C94FF : 0x247890A8);
        c.drawCircle(cx, cy, r * 1.68f, fillPaint);

        // Outer solid disc (Pioneer / CarPlay navigation blue)
        fillPaint.setColor(hasFix ? 0xFF1A84F8 : 0xFF4A627A);
        c.drawCircle(cx, cy, r, fillPaint);

        strokePaint.setShader(null);
        strokePaint.setColor(hasFix ? 0xFFEAF7FF : 0xB8C8D8E8);
        strokePaint.setStrokeWidth(Math.max(1.8f, r * 0.14f));
        c.drawCircle(cx, cy, r, strokePaint);

        // Crisp white directional navigation arrow rotated to real GPS bearing
        c.save();
        c.translate(cx, cy);
        if (hasFix) {
            c.rotate(bearingDeg);
        }
        float aw = r * 0.50f;
        float ah = r * 0.58f;
        chevronPath.reset();
        chevronPath.moveTo(0f, -ah);
        chevronPath.lineTo(aw, ah * 0.78f);
        chevronPath.lineTo(0f, ah * 0.34f);
        chevronPath.lineTo(-aw, ah * 0.78f);
        chevronPath.close();
        fillPaint.setColor(0xFFFFFFFF);
        c.drawPath(chevronPath, fillPaint);
        c.restore();
    }

    private void enqueueTileLoad(final int bucket, final int z, final int x, final int y, final String key) {
        if (!inFlight.add(key)) return;
        try {
            tileExec.execute(() -> {
                try {
                    if (destroyed || paused) return;
                    // 1. Instant local disk cache lookup (works 100% offline; traffic tiles refresh after 4 min)
                    File f = new File(diskCacheDir, key + ".img");
                    boolean diskFresh = true;
                    if (bucket == 0 && f.exists()) {
                        long ageMs = System.currentTimeMillis() - f.lastModified();
                        if (ageMs > TRAFFIC_CACHE_TTL_MS) {
                            diskFresh = false;
                        }
                    }
                    Bitmap cachedBmp = decodeFileRgb565(f, diskFresh);
                    if (cachedBmp != null) {
                        ramCache.put(key, cachedBmp);
                        postTileReady();
                        if (diskFresh) {
                            return;
                        }
                    }

                    // 2. Network fetch with backoff when offline so CPU & battery stay idle
                    long now = SystemClock.elapsedRealtime();
                    if (lastNetworkFailMs > 0L && (now - lastNetworkFailMs) < FAIL_RETRY_COOLDOWN_MS) {
                        return;
                    }

                    byte[] raw = fetchGoogleOrFallbackTileBytes(bucket, z, x, y);
                    if (raw != null && raw.length > 64) {
                        lastNetworkFailMs = 0L;
                        Bitmap decoded = decodeBytesRgb565(raw);
                        if (decoded != null) {
                            ramCache.put(key, decoded);
                            writeDiskCacheSafe(f, raw);
                            postTileReady();
                        }
                    } else {
                        lastNetworkFailMs = SystemClock.elapsedRealtime();
                    }
                } catch (Throwable ignored) {
                    lastNetworkFailMs = SystemClock.elapsedRealtime();
                } finally {
                    inFlight.remove(key);
                }
            });
        } catch (Throwable ignored) {
            inFlight.remove(key);
        }
    }

    private void postTileReady() {
        if (destroyed || paused || tileNotifyPosted) return;
        tileNotifyPosted = true;
        mainHandler.postDelayed(notifyMainRunnable, 24L);
    }

    private byte[] fetchGoogleOrFallbackTileBytes(int bucket, int z, int x, int y) {
        // Primary: Real Google Maps HiDPI tiles (`mt0..mt3.google.com/vt`) with Thai/EN POIs & Live Traffic!
        int shard = (x + y) & 3;
        String lyrs = (bucket == 2) ? "y" : (bucket == 1 ? "m" : "m,traffic");
        String query = "/vt/lyrs=" + lyrs + "&hl=th&gl=TH&scale=" + tileScaleParam
                + "&x=" + x + "&y=" + y + "&z=" + z;
        String gmapHttps = "https://mt" + shard + ".google.com" + query;
        String gmapHttp = "http://mt" + shard + ".google.com" + query;
        try {
            byte[] data = downloadUrl(gmapHttps);
            if (data != null && data.length > 400) return data;
        } catch (SSLException sslErr) {
            // Older Android 7.1 head units with outdated root certs fall back cleanly to HTTP
            try {
                byte[] data = downloadUrl(gmapHttp);
                if (data != null && data.length > 400) return data;
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}

        // Secondary fallback: Esri World_Street_Map / World_Imagery if Google is unreachable
        if (z <= 18) {
            String esriSvc = (bucket == 2) ? "World_Imagery" : "World_Street_Map";
            String esriHttps = "https://server.arcgisonline.com/ArcGIS/rest/services/"
                    + esriSvc + "/MapServer/tile/" + z + "/" + y + "/" + x;
            try {
                byte[] data = downloadUrl(esriHttps);
                if (data != null && data.length > 600) return data;
            } catch (Throwable ignored) {}
        }

        // Tertiary fallback: OpenStreetMap standard tiles
        if (z <= 18) {
            try {
                String osmUrl = "https://tile.openstreetmap.org/" + z + "/" + x + "/" + y + ".png";
                byte[] data = downloadUrl(osmUrl);
                if (data != null && data.length > 600) return data;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private byte[] downloadUrl(String urlStr) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "image/jpeg,image/png,image/*");
            int code = conn.getResponseCode();
            if (code != 200) return null;
            in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream(16384);
            byte[] buf = new byte[4096];
            int total = 0;
            int read;
            while ((read = in.read(buf)) != -1) {
                total += read;
                if (total > MAX_TILE_BYTES) return null;
                bos.write(buf, 0, read);
            }
            return bos.toByteArray();
        } finally {
            if (in != null) {
                try { in.close(); } catch (Throwable ignored) {}
            }
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    private static Bitmap decodeBytesRgb565(byte[] data) {
        if (data == null || data.length == 0) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap decodeFileRgb565(File f, boolean touchTimestamp) {
        if (f == null || !f.exists() || f.length() < 64L) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
            if (bmp != null && touchTimestamp) {
                try { f.setLastModified(System.currentTimeMillis()); } catch (Throwable ignored) {}
            }
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void writeDiskCacheSafe(File dst, byte[] data) {
        if (dst == null || data == null) return;
        File tmp = new File(diskCacheDir, dst.getName() + ".tmp");
        FileOutputStream fos = null;
        try {
            if (!diskCacheDir.exists()) diskCacheDir.mkdirs();
            fos = new FileOutputStream(tmp);
            fos.write(data);
            fos.flush();
            fos.close();
            fos = null;
            if (!tmp.renameTo(dst)) {
                tmp.delete();
            }
            if (++diskTrimCounter >= 25) {
                diskTrimCounter = 0;
                trimDiskCache();
            }
        } catch (Throwable ignored) {
            try { tmp.delete(); } catch (Throwable ignored2) {}
        } finally {
            if (fos != null) {
                try { fos.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private void trimDiskCache() {
        try {
            File[] files = diskCacheDir.listFiles();
            if (files == null || files.length <= MAX_DISK_TILES) return;
            Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            int toDelete = files.length - MAX_DISK_TILES;
            for (int i = 0; i < toDelete; i++) {
                try { files[i].delete(); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    // Web Mercator & Angle Utilities
    // -------------------------------------------------------------------------

    private static float clampZoom(float z) {
        return Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, z));
    }

    private static double clampLat(double lat) {
        return Math.max(-85.0511, Math.min(85.0511, lat));
    }

    private static double wrapLon(double lon) {
        return ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
    }

    private static double lonToNormX(double lon) {
        return (lon + 180.0) / 360.0;
    }

    private static double normXToLon(double nx) {
        return nx * 360.0 - 180.0;
    }

    private static double latToNormY(double lat) {
        double rad = Math.toRadians(lat);
        return (1.0 - Math.log(Math.tan(rad) + 1.0 / Math.cos(rad)) / Math.PI) * 0.5;
    }

    private static double normYToLat(double ny) {
        double n = Math.PI - 2.0 * Math.PI * ny;
        return Math.toDegrees(Math.atan(0.5 * (Math.exp(n) - Math.exp(-n))));
    }

    private static float normalizeDeg(float deg) {
        float d = deg % 360f;
        return d < 0f ? d + 360f : d;
    }

    private static float shortestAngleDiff(float from, float to) {
        float diff = ((to - from + 540f) % 360f) - 180f;
        return diff;
    }
}
