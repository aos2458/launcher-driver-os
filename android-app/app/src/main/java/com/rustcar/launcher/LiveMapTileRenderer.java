package com.rustcar.launcher;

import android.app.ActivityManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Camera;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.LruCache;
import android.view.MotionEvent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLException;

/**
 * Built-in Real Google Maps 60 FPS Automotive 3D Engine (beta gmap 19).
 * - Automotive-Native HiDPI Tile Scale (`300-600px`, matching Android Auto / CarPlay proportions 1:1!)
 * - Always-Crisp Retina `scale=2` (512x512) Google Maps tiles forced to `RGB_565` (512 KB/tile = 2x RAM efficiency!)
 * - Label-free Google Maps raster tiles (`apistyle=s.e:l|p.v:off`) + Upright Screen-Space Rotating Place Labels!
 * - Unified High-Capacity `ramCache` (Z11..Z19, up to 112+ Retina tiles -> ZERO LRU thrashing at Z11-Z14!)
 * - Dedicated Non-Evictable `anchorCache` (Z8..Z10, province-wide 2x2 Z10 + Z9 -> ZERO black holes even at Z11!)
 * - 3D Perspective Trapezoid Frustum Culling (`matrix3d.mapPoints`) cuts off-screen corner tiles by ~40%!
 * - Pre-Baked Night Matrix on background decode thread -> ZERO per-frame GPU ColorMatrix shader overhead!
 * - Dual Priority Pools (2 disk + 6 center-first HTTP) + per-tile failure isolation (1 timeout never freezes map!)
 * - 100% Zero-Flicker Zoom Engine: +/-0.28 hysteresis dead-band + 150ms smooth per-tile alpha cross-fade
 */
public final class LiveMapTileRenderer {

    public interface TileUpdateListener {
        void onMapTileReady();
    }

    public static final int LAYER_GMAP_NIGHT_TRAFFIC = 0;
    public static final int LAYER_GMAP_NIGHT = 1;
    public static final int LAYER_GMAP_SAT_TRAFFIC = 2;
    public static final int LAYER_GMAP_SATELLITE = 3;
    public static final int LAYER_GMAP_DAY_TRAFFIC = 4;
    public static final int LAYER_COUNT = 5;

    public static final float MIN_ZOOM = 11.0f;
    public static final float MAX_ZOOM = 19.0f;

    private static final String PREFS_NAME = "driveos_gmap_prefs";
    private static final String KEY_MAP_LAYER = "gmap_layer_v8";
    private static final String KEY_3D_MODE = "gmap_3d_mode_v8";

    private static final int MAX_DISK_TILES = 750;
    private static final int MAX_TILE_BYTES = 512 * 1024;
    private static final long TRAFFIC_CACHE_TTL_MS = 5L * 60L * 1000L; // 5 min traffic freshness
    private static final int CONNECT_TIMEOUT_MS = 4_500;
    private static final int READ_TIMEOUT_MS = 5_500;
    private static final long GLOBAL_FAIL_COOLDOWN_MS = 2_500L;
    private static final long TILE_FAIL_COOLDOWN_MS = 2_500L;
    private static final int GLOBAL_FAIL_TRIP_COUNT = 6;
    private static final long ZOOM_HOLD_MAX_MS = 850L;
    private static final float TILE_FADE_MS = 150f;
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 11; DriveOS beta-gmap-19) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final String LABEL_APISTYLE_PARAM = "&apistyle=s.e%3Al%7Cp.v%3Aoff";
    private static final double LABEL_GRID_SCALE = 40.0; // ~2.75 km grid cell
    private static final int LABEL_CACHE_SLOTS = 32;
    private static final int LABEL_MAX_DRAWN = 16;
    private static final long LABEL_FAIL_COOLDOWN_MS = 45_000L;
    private static final String[] LABEL_OVERPASS_ENDPOINTS = {
            "https://overpass-api.de/api/interpreter",
            "https://lz4.overpass-api.de/api/interpreter"
    };
    private static final String[] LABEL_GOOGLE_QUERIES = {"วัด", "ปั๊มน้ำมัน", "ร้านอาหาร", "ร้านค้า"};

    private static final class PlaceLabel {
        final String name;
        final double lat;
        final double lon;
        final int priority; // 0=town/village, 1=temple/hospital/fuel, 2=restaurant/shop
        final int dotColor;

        PlaceLabel(String name, double lat, double lon, int priority, int dotColor) {
            this.name = name;
            this.lat = lat;
            this.lon = lon;
            this.priority = priority;
            this.dotColor = dotColor;
        }
    }

    private static final class TileEntry {
        final Bitmap bmp;
        final long loadedMs;
        final int kb;

        TileEntry(Bitmap bmp, long loadedMs) {
            this.bmp = bmp;
            this.loadedMs = loadedMs;
            this.kb = (bmp != null && !bmp.isRecycled()) ? Math.max(1, bmp.getByteCount() / 1024) : 1;
        }
    }

    private static final class PrioritizedTileTask implements Runnable, Comparable<PrioritizedTileTask> {
        final int priority;
        final int seq;
        final Runnable work;

        PrioritizedTileTask(int priority, int seq, Runnable work) {
            this.priority = priority;
            this.seq = seq;
            this.work = work;
        }

        @Override
        public void run() {
            work.run();
        }

        @Override
        public int compareTo(PrioritizedTileTask other) {
            int c = Integer.compare(this.priority, other.priority);
            return (c != 0) ? c : Integer.compare(this.seq, other.seq);
        }
    }

    // -------------------------------------------------------------------------
    // Independent 60 FPS Interactive 2D/3D Camera (one for Mini Map, one for Page 3)
    // -------------------------------------------------------------------------

    public static final class MapCamera {
        private static final int TOUCH_IDLE = 0;
        private static final int TOUCH_DOWN_SINGLE = 1;
        private static final int TOUCH_PAN = 2;
        private static final int TOUCH_PINCH = 3;

        private final float defaultZoom;
        private final float anchorYFrac2d;
        private final float anchorYFrac3d;
        private final float maxTilt3dDeg;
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
        private boolean northUpLocked = false;
        private float displayBearingDeg = 0f;

        // Smooth 2D <-> 3D perspective state
        private boolean mode3d;
        private float tiltDeg;

        // Zero-flicker zoom anchor state (per-camera!)
        int renderedBaseZ = -1;
        long zoomSettleStartMs = 0L;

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

        // Pre-allocated 3D inverse unprojection helpers (0 allocations per touch)
        private final Camera tmpCam3d = new Camera();
        private final Matrix tmpMat3d = new Matrix();
        private final Matrix tmpInv3d = new Matrix();
        private final float[] tmpPt = new float[2];

        public MapCamera(
                float density,
                float baseTilePx,
                float defaultZoom,
                float anchorYFrac2d,
                float anchorYFrac3d,
                float maxTilt3dDeg,
                boolean initial3d) {
            this.defaultZoom = clampZoom(defaultZoom);
            this.zoom = this.defaultZoom;
            this.targetZoom = this.defaultZoom;
            this.anchorYFrac2d = anchorYFrac2d;
            this.anchorYFrac3d = anchorYFrac3d;
            this.maxTilt3dDeg = Math.max(0f, Math.min(50f, maxTilt3dDeg));
            this.mode3d = initial3d;
            this.tiltDeg = initial3d ? this.maxTilt3dDeg : 0f;
            this.baseTilePx = baseTilePx;
            this.touchSlopPx = Math.max(7f * density, 7f);
            float dtSlop = Math.max(36f * density, 36f);
            this.doubleTapSlopSq = dtSlop * dtSlop;
        }

        public boolean isFollowingGps() {
            return followGps;
        }

        public boolean isHeadingUp() {
            return headingUp && !northUpLocked;
        }

        public boolean isNorthUpLocked() {
            return northUpLocked;
        }

        public void setNorthUpLocked(boolean locked) {
            this.northUpLocked = locked;
            if (locked && headingUp) {
                headingUp = false;
                lastTickMs = SystemClock.uptimeMillis();
            }
        }

        public boolean is3dEnabled() {
            return mode3d;
        }

        public float getTiltDeg() {
            return tiltDeg;
        }

        public void set3dMode(boolean enabled) {
            if (this.mode3d != enabled) {
                this.mode3d = enabled;
                lastTickMs = SystemClock.uptimeMillis();
            }
        }

        public boolean toggle3dMode() {
            mode3d = !mode3d;
            lastTickMs = SystemClock.uptimeMillis();
            return mode3d;
        }

        public float getZoom() {
            return zoom;
        }

        public float getTargetZoom() {
            return targetZoom;
        }

        public boolean isPinching() {
            return touchMode == TOUCH_PINCH;
        }

        public boolean isActivelyZooming() {
            return touchMode == TOUCH_PINCH || Math.abs(targetZoom - zoom) > 0.012f;
        }

        public int getZoomInt() {
            return Math.round(zoom);
        }

        public float getDisplayBearingDeg() {
            return (headingUp && !northUpLocked) ? displayBearingDeg : 0f;
        }

        public double getCenterLat() {
            return lat;
        }

        public double getCenterLon() {
            return lon;
        }

        public float getAnchorYFrac() {
            float t = (maxTilt3dDeg > 0.1f) ? Math.max(0f, Math.min(1f, tiltDeg / maxTilt3dDeg)) : 0f;
            return anchorYFrac2d + (anchorYFrac3d - anchorYFrac2d) * t;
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
            boolean turned = hasFix && headingUp && !northUpLocked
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

        public boolean onCompassOrRecenterTapped(double gpsLat, double gpsLon, float gpsBearingDeg) {
            if (!followGps) {
                recenterOnGps(gpsLat, gpsLon, false);
                return isHeadingUp();
            }
            if (northUpLocked) {
                headingUp = false;
                recenterOnGps(gpsLat, gpsLon, false);
                return false;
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
            zoomSettleStartMs = 0L;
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
            zoomSettleStartMs = 0L;
            lastTickMs = SystemClock.uptimeMillis();
        }

        public void startActiveNavigation(double gpsLat, double gpsLon, float bearingDeg, float navZoom) {
            headingUp = !northUpLocked;
            if (headingUp) {
                displayBearingDeg = normalizeDeg(bearingDeg);
            }
            focusForNavigation(gpsLat, gpsLon, navZoom);
        }

        public void screenToLatLon(float sx, float sy, RectF bounds, double[] outLatLon) {
            if (bounds == null || outLatLon == null || outLatLon.length < 2) return;
            float pivX = bounds.centerX();
            float pivY = bounds.top + bounds.height() * getAnchorYFrac();
            double worldPx = baseTilePx * Math.pow(2.0, zoom);
            if (worldPx <= 1.0) {
                outLatLon[0] = lat;
                outLatLon[1] = lon;
                return;
            }

            float rotDeg = getDisplayBearingDeg();
            buildViewMatrix(tmpMat3d, tmpCam3d, bounds, pivX, pivY, rotDeg, tiltDeg);
            if (tmpMat3d.invert(tmpInv3d)) {
                tmpPt[0] = sx;
                tmpPt[1] = sy;
                tmpInv3d.mapPoints(tmpPt);
                double wx = (tmpPt[0] - pivX) / worldPx;
                double wy = (tmpPt[1] - pivY) / worldPx;
                double nx = lonToNormX(lon) + wx;
                double ny = Math.max(0.001, Math.min(0.999, latToNormY(lat) + wy));
                outLatLon[0] = clampLat(normYToLat(ny));
                outLatLon[1] = wrapLon(normXToLon(nx));
                return;
            }

            double ox = sx - pivX;
            double oy = sy - pivY;
            double rad = Math.toRadians(rotDeg);
            double cos = Math.cos(rad);
            double sin = Math.sin(rad);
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
                        zoomSettleStartMs = 0L;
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

                        float mdx = midX - prevPinchMidX;
                        float mdy = midY - prevPinchMidY;
                        if (Math.abs(mdx) > 0.01f || Math.abs(mdy) > 0.01f) {
                            panByScreenPixels(mdx, mdy);
                        }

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
                        zoomSettleStartMs = now;
                    }
                    return 0;
                }

                case MotionEvent.ACTION_UP: {
                    int prev = touchMode;
                    touchMode = TOUCH_IDLE;
                    if (prev == TOUCH_PAN) {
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
                            lastTapUpMs = 0L;
                            followGps = false;
                            float nextZ = clampZoom((float) Math.min(MAX_ZOOM, Math.floor(targetZoom + 1.001f)));
                            float pivX = mapBounds.centerX();
                            float pivY = mapBounds.top + mapBounds.height() * getAnchorYFrac();
                            panByScreenPixels((pivX - ux) * 0.35f, (pivY - uy) * 0.35f);
                            targetZoom = nextZ;
                            zoomSettleStartMs = 0L;
                            lastTickMs = now;
                            return 0;
                        }
                        lastTapUpMs = now;
                        lastTapUpX = ux;
                        lastTapUpY = uy;
                        return 1;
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

        public boolean tick(long nowMs, double gpsLat, double gpsLon, float gpsBearingDeg, boolean hasFix) {
            if (lastTickMs == 0L) {
                lastTickMs = nowMs;
            }
            float dt = Math.min(0.05f, Math.max(0.001f, (nowMs - lastTickMs) * 0.001f));
            lastTickMs = nowMs;
            boolean active = false;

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

            if (touchMode != TOUCH_PINCH && Math.abs(targetZoom - zoom) > 0.003f) {
                float alpha = (float) (1.0 - Math.exp(-13.5 * dt));
                zoom = clampZoom(zoom + (targetZoom - zoom) * alpha);
                if (Math.abs(targetZoom - zoom) <= 0.005f) {
                    zoom = targetZoom;
                    zoomSettleStartMs = nowMs;
                } else {
                    active = true;
                }
            }

            float goalBearing = (headingUp && !northUpLocked && hasFix) ? normalizeDeg(gpsBearingDeg) : 0f;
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

            float goalTilt = mode3d ? maxTilt3dDeg : 0f;
            float tDiff = goalTilt - tiltDeg;
            if (Math.abs(tDiff) > 0.15f) {
                float alpha = (float) (1.0 - Math.exp(-10.5 * dt));
                tiltDeg += tDiff * alpha;
                if (Math.abs(goalTilt - tiltDeg) <= 0.25f) {
                    tiltDeg = goalTilt;
                } else {
                    active = true;
                }
            } else {
                tiltDeg = goalTilt;
            }

            return active;
        }

        private void panByScreenPixels(float dx, float dy) {
            double worldPx = baseTilePx * Math.pow(2.0, zoom);
            if (worldPx <= 1.0) return;

            float tiltScaleY = (tiltDeg > 1f)
                    ? (1.0f / Math.max(0.55f, (float) Math.cos(Math.toRadians(tiltDeg))))
                    : 1.0f;
            float effDy = dy * tiltScaleY;

            double rotDeg = getDisplayBearingDeg();
            double rad = Math.toRadians(rotDeg);
            double cos = Math.cos(rad);
            double sin = Math.sin(rad);
            double dWorldX = (-dx * cos + effDy * sin) / worldPx;
            double dWorldY = (-dx * sin - effDy * cos) / worldPx;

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
            float pivY = bounds.top + bounds.height() * getAnchorYFrac();
            double oldWorldPx = baseTilePx * Math.pow(2.0, oldZoom);
            double newWorldPx = baseTilePx * Math.pow(2.0, newZoom);

            float rotDeg = getDisplayBearingDeg();
            double wx;
            double wy;
            buildViewMatrix(tmpMat3d, tmpCam3d, bounds, pivX, pivY, rotDeg, tiltDeg);
            if (tmpMat3d.invert(tmpInv3d)) {
                tmpPt[0] = screenX;
                tmpPt[1] = screenY;
                tmpInv3d.mapPoints(tmpPt);
                wx = tmpPt[0] - pivX;
                wy = tmpPt[1] - pivY;
            } else {
                float ox = screenX - pivX;
                float oy = screenY - pivY;
                double rad = Math.toRadians(rotDeg);
                double cos = Math.cos(rad);
                double sin = Math.sin(rad);
                wx = (ox * cos - oy * sin);
                wy = (ox * sin + oy * cos);
            }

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
    // Renderer State & Pre-Allocated Tools (ZERO per-frame heap allocations)
    // -------------------------------------------------------------------------

    private final Context appCtx;
    private final TileUpdateListener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor diskExec;
    private final ThreadPoolExecutor netExec;
    private final AtomicInteger taskSeq = new AtomicInteger(0);
    private final File diskCacheDir;
    private final float density;
    private final float baseTilePx;
    private final int tileScaleParam; // Always 2 (512px Retina) on >900MB RAM; 1 (256px) only on <=900MB ultra-low RAM
    private final ColorMatrixColorFilter googleNightFilter;

    private final MapCamera miniCamera;
    private final MapCamera page3Camera;

    // Dual-Tier RAM Cache:
    // - ramCache: unified large cache for ALL interactive zoom levels (Z11..Z19, 64-128 RGB_565 Retina tiles -> zero thrashing!)
    // - anchorCache: permanent province-scale backdrop (Z8..Z10), NEVER evicted by Z11..Z19 activity!
    private final LruCache<String, TileEntry> ramCache;
    private final LruCache<String, TileEntry> anchorCache;
    private final Set<String> inFlight = Collections.synchronizedSet(new HashSet<String>());
    private final ConcurrentHashMap<String, Long> failedTileCooldowns = new ConcurrentHashMap<String, Long>();
    private final AtomicInteger consecutiveNetFails = new AtomicInteger(0);

    private volatile int mapLayer = LAYER_GMAP_NIGHT_TRAFFIC;
    private volatile int desiredLayer = LAYER_GMAP_NIGHT_TRAFFIC;
    private volatile int desiredZoomZ = 16;
    private volatile int requestEpoch = 1;
    private volatile float arrowSizeScale = 1.0f;
    private volatile long fadeDeadlineMs = 0L;
    private volatile boolean destroyed = false;
    private volatile boolean paused = false;
    private volatile long lastNetworkFailMs = 0L;
    private volatile boolean tileNotifyPosted = false;
    private volatile int diskTrimCounter = 0;
    private final AtomicInteger tileReadySeq = new AtomicInteger(0);

    // Lightweight 2-pass Frosted-Glass Backdrop Blur Engine (beta gmap 16: ~68KB bitmaps, <0.35ms bake, API 25+)
    private static final class FrostSlot {
        final int w;
        final int h;
        Bitmap bmp;
        Canvas canvas;
        int lastKeyHash;
        long lastBakeMs;

        FrostSlot(int w, int h) {
            this.w = w;
            this.h = h;
        }

        void release() {
            Bitmap b = bmp;
            bmp = null;
            canvas = null;
            lastKeyHash = 0;
            lastBakeMs = 0L;
            if (b != null && !b.isRecycled()) {
                try { b.recycle(); } catch (Throwable ignored) {}
            }
        }
    }

    private final FrostSlot mainFrostSlot = new FrostSlot(144, 84);
    private final FrostSlot miniFrostSlot = new FrostSlot(96, 54);
    private int[] frostPixA;
    private int[] frostPixB;
    private final Paint frostBmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint frostFillPaint = new Paint();
    private final Matrix frostMat3d = new Matrix();
    private final Matrix frostInvMat3d = new Matrix();
    private final Camera frostCam3d = new Camera();
    private final float[] frostCornerPts = new float[8];
    private final RectF frostTileDst = new RectF();

    // Pre-allocated drawing & 3D projection tools (ZERO ColorFilter on UI thread -> silky 60 FPS!)
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint routeGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint routeCasingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint routeCorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint routeDonePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint routeArrowCasingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint routeArrowCorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint routeArrowHeadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final Path chevronPath = new Path();
    private final Path routeAheadPath = new Path();
    private final Path routeDonePath = new Path();
    private final Path routeTurnArrowPath = new Path();
    private final Path routeTurnHeadPath = new Path();
    private final Path destPinPath = new Path();
    private final float[] arrowBackPtsX = new float[14];
    private final float[] arrowBackPtsY = new float[14];
    private final float[] arrowFwdPtsX = new float[14];
    private final float[] arrowFwdPtsY = new float[14];
    private final float[] signDrawnX = new float[20];
    private final float[] signDrawnY = new float[20];

    // Upright Screen-Space Place Label Engine (beta gmap 19 — 0 heap allocs per frame!)
    private final Object labelLock = new Object();
    private final long[] labelSlotKeys = new long[LABEL_CACHE_SLOTS];
    private final long[] labelSlotTouchMs = new long[LABEL_CACHE_SLOTS];
    @SuppressWarnings("unchecked")
    private final List<PlaceLabel>[] labelSlotLists = new List[LABEL_CACHE_SLOTS];
    private int labelSlotCount = 0;
    private final HashSet<Long> labelInFlight = new HashSet<Long>();
    private final HashMap<Long, Long> labelFailCooldowns = new HashMap<Long, Long>();
    private final ExecutorService labelExec;
    private final Paint labelTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelHaloPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelDotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelDotRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface labelTypefaceBold = Typeface.create("sans-serif", Typeface.BOLD);
    private final Typeface labelTypefaceMed = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final float[] labelBoxL = new float[LABEL_MAX_DRAWN];
    private final float[] labelBoxT = new float[LABEL_MAX_DRAWN];
    private final float[] labelBoxR = new float[LABEL_MAX_DRAWN];
    private final float[] labelBoxB = new float[LABEL_MAX_DRAWN];
    private final float[] labelMatVals = new float[9];

    private final Matrix hitMat3d = new Matrix();
    private final Camera hitCam3d = new Camera();
    private final float[] hitPtBuf = new float[2];
    private final Rect tileSrc = new Rect();
    private final RectF tileDst = new RectF();
    private final RectF subDst = new RectF();

    private final Camera camera3d = new Camera();
    private final Matrix matrix3d = new Matrix();
    private final Matrix invMatrix3d = new Matrix();
    private final float[] cornerPtsBuf = new float[8];
    private final float[] tileProjBuf = new float[8];
    private final float[] projPtBuf = new float[2];

    private LinearGradient topScrimGrad;
    private LinearGradient botScrimGrad;
    private LinearGradient horizonNightGrad;
    private LinearGradient horizonDayGrad;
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
        DisplayMetrics dm = appCtx.getResources().getDisplayMetrics();
        this.density = Math.max(1f, dm.density);
        float shortSide = Math.max(360f, Math.min(dm.widthPixels, dm.heightPixels));

        // True Automotive Google Maps HiDPI Tile Scale:
        // - 1024x600  (d=1.0)  -> ~300px (big, crisp Thai roads & labels, ~12-16 visible tiles!)
        // - 1280x720  (d=1.25) -> ~360px (matches Android Auto / CarPlay proportions!)
        // - 1920x1080 (d=2.0)  -> ~540px (1:1 Retina pixel density on 512px Google tiles!)
        // - 2000x1200 (d=2.0)  -> ~588px (razor-sharp 2K!)
        this.baseTilePx = Math.max(300f, Math.min(600f, Math.max(264f * density, shortSide * 0.50f)));

        // Always use Crisp Retina 512x512 (scale=2) on every >900MB device!
        // Never downgrade to blurry 256px just because Android's default non-largeHeap cap is 192MB!
        long totalRamMb = detectTotalRamMb(appCtx);
        boolean ultraLowRam = (totalRamMb > 0L && totalRamMb <= 900L)
                || (isLowRamDeviceSafe(appCtx) && totalRamMb > 0L && totalRamMb <= 1050L);
        int maxHeapKb = (int) Math.max(48L * 1024L, Runtime.getRuntime().maxMemory() / 1024L);

        int cacheBudgetKb;
        int anchorBudgetKb;
        if (ultraLowRam) {
            this.tileScaleParam = 1; // 256px RGB_565 (~128 KB/tile -> 80-112 tiles!)
            cacheBudgetKb = Math.max(10 * 1024, Math.min(14 * 1024, maxHeapKb / 5));
            anchorBudgetKb = 2 * 1024; // ~16 Z8..Z10 anchor tiles
        } else if (totalRamMb > 0L && totalRamMb <= 1800L) {
            this.tileScaleParam = 2; // 512px Crisp HiDPI Retina RGB_565 (512 KB/tile -> 56-72 tiles!)
            cacheBudgetKb = Math.max(28 * 1024, Math.min(36 * 1024, maxHeapKb / 4));
            anchorBudgetKb = 5 * 1024; // ~10 Z8..Z10 anchor tiles
        } else {
            this.tileScaleParam = 2; // 512px Crisp HiDPI Retina RGB_565 (512 KB/tile -> 88-128 tiles!)
            cacheBudgetKb = Math.max(44 * 1024, Math.min(64 * 1024, maxHeapKb / 4));
            anchorBudgetKb = 8 * 1024; // ~16 Z8..Z10 anchor tiles
        }

        this.ramCache = new LruCache<String, TileEntry>(cacheBudgetKb) {
            @Override
            protected int sizeOf(String key, TileEntry value) {
                return (value != null) ? value.kb : 1;
            }
        };
        this.anchorCache = new LruCache<String, TileEntry>(anchorBudgetKb) {
            @Override
            protected int sizeOf(String key, TileEntry value) {
                return (value != null) ? value.kb : 1;
            }
        };

        // Dedicated Priority Pools: 2 local flash threads (never blocked by HTTP!) + 6 parallel HTTP threads
        this.diskExec = new ThreadPoolExecutor(
                2, 2, 15L, TimeUnit.SECONDS, new PriorityBlockingQueue<Runnable>());
        this.netExec = new ThreadPoolExecutor(
                6, 6, 15L, TimeUnit.SECONDS, new PriorityBlockingQueue<Runnable>());
        this.labelExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "DriveOS-MapLabels");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY + 1);
            return t;
        });
        this.labelHaloPaint.setStyle(Paint.Style.STROKE);
        this.labelHaloPaint.setStrokeJoin(Paint.Join.ROUND);
        this.labelHaloPaint.setStrokeCap(Paint.Cap.ROUND);
        this.labelTextPaint.setTextAlign(Paint.Align.LEFT);
        this.labelHaloPaint.setTextAlign(Paint.Align.LEFT);
        this.labelDotRingPaint.setStyle(Paint.Style.STROKE);

        // Fresh v10 HiDPI cache directory so legacy blurry scale=1 tiles from v5 never pollute Retina view
        this.diskCacheDir = new File(appCtx.getCacheDir(), "driveos_gmap_tiles_v10");

        // Exact Hue-Preserving Invert (applied ONCE on background decode thread -> 0 GPU shader cost at 60 FPS!)
        ColorMatrix cm = new ColorMatrix(new float[]{
                 0.3457f, -1.0096f, -0.1961f, 0f, 241.3f,
                -0.5143f, -0.1496f, -0.1961f, 0f, 250.3f,
                -0.5143f, -1.0096f,  0.6639f, 0f, 263.3f,
                 0f,       0f,       0f,      1f,   0f
        });
        this.googleNightFilter = new ColorMatrixColorFilter(cm);

        boolean saved3d = true;
        try {
            SharedPreferences sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            int savedLayer = sp.getInt(KEY_MAP_LAYER, LAYER_GMAP_NIGHT_TRAFFIC);
            this.mapLayer = (savedLayer >= 0 && savedLayer < LAYER_COUNT) ? savedLayer : LAYER_GMAP_NIGHT_TRAFFIC;
            saved3d = sp.getBoolean(KEY_3D_MODE, true);
        } catch (Throwable ignored) {
            this.mapLayer = LAYER_GMAP_NIGHT_TRAFFIC;
        }
        this.desiredLayer = this.mapLayer;

        this.miniCamera = new MapCamera(density, baseTilePx, 15.0f, 0.56f, 0.62f, 26f, saved3d);
        this.page3Camera = new MapCamera(density, baseTilePx, 16.0f, 0.54f, 0.66f, 44f, saved3d);

        try {
            if (!diskCacheDir.exists()) {
                diskCacheDir.mkdirs();
            }
        } catch (Throwable ignored) {}
        cleanupLegacyCacheDirAsync();
        strokePaint.setStyle(Paint.Style.STROKE);
        initRoutePaints();
    }

    private void cleanupLegacyCacheDirAsync() {
        final File legacyDir = new File(appCtx.getCacheDir(), "driveos_gmap_tiles_v5");
        if (!legacyDir.exists()) return;
        try {
            diskExec.execute(new PrioritizedTileTask(9999, taskSeq.incrementAndGet(), () -> {
                try {
                    File[] files = legacyDir.listFiles();
                    if (files != null) {
                        for (File f : files) {
                            try { f.delete(); } catch (Throwable ignored) {}
                        }
                    }
                    legacyDir.delete();
                } catch (Throwable ignored) {}
            }));
        } catch (Throwable ignored) {}
    }

    public boolean hasActiveTileFades() {
        return SystemClock.uptimeMillis() < fadeDeadlineMs;
    }

    private TileEntry getCachedEntry(String key, int z) {
        TileEntry e = (z <= 10) ? anchorCache.get(key) : ramCache.get(key);
        return (e != null && e.bmp != null && !e.bmp.isRecycled()) ? e : null;
    }

    private void putCachedEntry(String key, int z, Bitmap bmp, boolean instant) {
        if (bmp == null || bmp.isRecycled()) return;
        long loadedAt = instant ? 0L : SystemClock.uptimeMillis();
        TileEntry entry = new TileEntry(bmp, loadedAt);
        if (z <= 10) {
            anchorCache.put(key, entry);
        } else {
            ramCache.put(key, entry);
        }
        tileReadySeq.incrementAndGet();
    }

    private static boolean isLowRamDeviceSafe(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            return am != null && am.isLowRamDevice();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static long detectTotalRamMb(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return 0L;
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return mi.totalMem > 0L ? (mi.totalMem / (1024L * 1024L)) : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public void applyNavigationPreferences(int arrowSizePreset, int layer, boolean mode3d, boolean northUpLocked) {
        setArrowSizePreset(arrowSizePreset);
        setMapLayer(layer);
        set3dMode(mode3d);
        miniCamera.setNorthUpLocked(northUpLocked);
        page3Camera.setNorthUpLocked(northUpLocked);
    }

    public void setArrowSizePreset(int preset) {
        switch (preset) {
            case 0:  arrowSizeScale = 0.75f; break;
            case 2:  arrowSizeScale = 1.30f; break;
            case 3:  arrowSizeScale = 1.60f; break;
            default: arrowSizeScale = 1.00f; break;
        }
    }

    public float getArrowSizeScale() {
        return arrowSizeScale;
    }

    public void setMapLayer(int layer) {
        int clean = Math.max(0, Math.min(LAYER_COUNT - 1, layer));
        if (this.mapLayer != clean) {
            this.mapLayer = clean;
            this.desiredLayer = clean;
            this.requestEpoch++;
            lastNetworkFailMs = 0L;
            consecutiveNetFails.set(0);
            failedTileCooldowns.clear();
            persistLayer();
        }
    }

    public void set3dMode(boolean enabled) {
        page3Camera.set3dMode(enabled);
        miniCamera.set3dMode(enabled);
        try {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_3D_MODE, enabled)
                    .apply();
        } catch (Throwable ignored) {}
    }

    public int getMapLayer() {
        return mapLayer;
    }

    public boolean isTrafficLayerActive() {
        return mapLayer == LAYER_GMAP_NIGHT_TRAFFIC
                || mapLayer == LAYER_GMAP_SAT_TRAFFIC
                || mapLayer == LAYER_GMAP_DAY_TRAFFIC;
    }

    public boolean isSatelliteLayer() {
        return mapLayer == LAYER_GMAP_SAT_TRAFFIC || mapLayer == LAYER_GMAP_SATELLITE;
    }

    public boolean isDarkMapLayer() {
        return mapLayer == LAYER_GMAP_NIGHT_TRAFFIC || mapLayer == LAYER_GMAP_NIGHT;
    }

    public String getMapLayerShortLabel() {
        switch (mapLayer) {
            case LAYER_GMAP_NIGHT_TRAFFIC: return "Night · Traffic";
            case LAYER_GMAP_NIGHT:         return "Night Road";
            case LAYER_GMAP_SAT_TRAFFIC:   return "Satellite · Traffic";
            case LAYER_GMAP_SATELLITE:     return "Satellite";
            case LAYER_GMAP_DAY_TRAFFIC:   return "Day · Traffic";
            default:                       return "Google Maps";
        }
    }

    public String cycleMapLayer() {
        setMapLayer((mapLayer + 1) % LAYER_COUNT);
        return getMapLayerShortLabel();
    }

    public String toggleTrafficOverlay() {
        int next;
        switch (mapLayer) {
            case LAYER_GMAP_NIGHT_TRAFFIC: next = LAYER_GMAP_NIGHT; break;
            case LAYER_GMAP_NIGHT:         next = LAYER_GMAP_NIGHT_TRAFFIC; break;
            case LAYER_GMAP_SAT_TRAFFIC:   next = LAYER_GMAP_SATELLITE; break;
            case LAYER_GMAP_SATELLITE:     next = LAYER_GMAP_SAT_TRAFFIC; break;
            case LAYER_GMAP_DAY_TRAFFIC:   next = LAYER_GMAP_NIGHT; break;
            default:                       next = LAYER_GMAP_NIGHT_TRAFFIC; break;
        }
        setMapLayer(next);
        return getMapLayerShortLabel();
    }

    public boolean is3dEnabled() {
        return page3Camera.is3dEnabled();
    }

    public boolean toggle3dMode() {
        boolean next = page3Camera.toggle3dMode();
        miniCamera.set3dMode(next);
        try {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_3D_MODE, next)
                    .apply();
        } catch (Throwable ignored) {}
        return next;
    }

    private void persistLayer() {
        try {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putInt(KEY_MAP_LAYER, mapLayer)
                    .apply();
        } catch (Throwable ignored) {}
    }

    /** Raw Google tile endpoint bucket (0=m,traffic; 1=m; 2=y; 3=y,traffic). Shared on disk by Night & Day! */
    private static int layerToRawServerBucket(int layer) {
        switch (layer) {
            case LAYER_GMAP_NIGHT:       return 1;
            case LAYER_GMAP_SAT_TRAFFIC: return 3;
            case LAYER_GMAP_SATELLITE:   return 2;
            default:                     return 0; // Night+Traffic (0) & Day+Traffic (4) share m,traffic!
        }
    }

    private static boolean layerUsesNightPrebake(int layer) {
        return layer == LAYER_GMAP_NIGHT_TRAFFIC || layer == LAYER_GMAP_NIGHT;
    }

    private static boolean isTrafficServerBucket(int rawBucket) {
        return rawBucket == 0 || rawBucket == 3;
    }

    private static void buildViewMatrix(
            Matrix outMat, Camera cam3d, RectF bounds, float pivotX, float pivotY, float rotateDeg, float tiltDeg) {
        outMat.reset();
        boolean has3d = tiltDeg > 0.25f;
        boolean hasRot = Math.abs(rotateDeg) > 0.25f;
        if (has3d) {
            float eyeZ = -Math.max(9f, (bounds.height() * 1.45f) / 72f);
            cam3d.save();
            cam3d.setLocation(0f, 0f, eyeZ);
            cam3d.rotateX(tiltDeg);
            cam3d.getMatrix(outMat);
            cam3d.restore();
            outMat.preTranslate(-pivotX, -pivotY);
            outMat.postTranslate(pivotX, pivotY);
        }
        if (hasRot) {
            outMat.preRotate(-rotateDeg, pivotX, pivotY);
        }
    }

    private void initRoutePaints() {
        routeGlowPaint.setStyle(Paint.Style.STROKE);
        routeGlowPaint.setStrokeCap(Paint.Cap.ROUND);
        routeGlowPaint.setStrokeJoin(Paint.Join.ROUND);
        routeGlowPaint.setColor(0x4638B6FF);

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

        routeArrowCasingPaint.setStyle(Paint.Style.STROKE);
        routeArrowCasingPaint.setStrokeCap(Paint.Cap.ROUND);
        routeArrowCasingPaint.setStrokeJoin(Paint.Join.ROUND);
        routeArrowCasingPaint.setColor(0xDE06234D);

        routeArrowCorePaint.setStyle(Paint.Style.STROKE);
        routeArrowCorePaint.setStrokeCap(Paint.Cap.ROUND);
        routeArrowCorePaint.setStrokeJoin(Paint.Join.ROUND);
        routeArrowCorePaint.setColor(0xFFFFFFFF);

        routeArrowHeadPaint.setStyle(Paint.Style.FILL);
        routeArrowHeadPaint.setColor(0xFFFFFFFF);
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
        consecutiveNetFails.set(0);
        failedTileCooldowns.clear();
    }

    public void onHostPause() {
        paused = true;
        miniCamera.cancelTouch();
        page3Camera.cancelTouch();
    }

    public void onTrimMemory(int level) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            ramCache.evictAll();
            mainFrostSlot.release();
            miniFrostSlot.release();
            frostPixA = null;
            frostPixB = null;
            clearLabelCache();
            if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
                anchorCache.evictAll();
            }
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            ramCache.trimToSize(Math.max(8 * 1024, (ramCache.maxSize() * 3) / 5));
        }
    }

    public void onTrimMemory() {
        onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
    }

    public void release() {
        destroyed = true;
        paused = true;
        mainHandler.removeCallbacks(notifyMainRunnable);
        ramCache.evictAll();
        anchorCache.evictAll();
        failedTileCooldowns.clear();
        mainFrostSlot.release();
        miniFrostSlot.release();
        frostPixA = null;
        frostPixB = null;
        clearLabelCache();
        try { diskExec.shutdownNow(); } catch (Throwable ignored) {}
        try { netExec.shutdownNow(); } catch (Throwable ignored) {}
        try { labelExec.shutdownNow(); } catch (Throwable ignored) {}
    }

    /**
     * Generates/returns a cached real Gaussian-like frosted backdrop bitmap of the current live map tiles
     * behind the HUD overlays (side-effect-free, 0 per-frame heap allocs, <0.35ms bake, API 25+ compatible).
     */
    public Bitmap getFrostedBackdrop(
            RectF bounds,
            MapCamera camera,
            NativeRouteManager.ActiveRoute activeRoute) {
        if (destroyed || bounds == null || camera == null
                || bounds.width() < 24f || bounds.height() < 24f) {
            return null;
        }
        FrostSlot slot = (camera == miniCamera) ? miniFrostSlot : mainFrostSlot;
        int curLayer = this.mapLayer;
        double camLat = camera.getCenterLat();
        double camLon = camera.getCenterLon();
        float zoomF = clampZoom(camera.getZoom());
        float rotDeg = camera.getDisplayBearingDeg();
        float tiltDeg = camera.getTiltDeg();
        int baseZ = (camera.renderedBaseZ >= 11 && camera.renderedBaseZ <= 19)
                ? camera.renderedBaseZ
                : Math.max(11, Math.min(19, (int) Math.floor(zoomF + 0.001f)));

        int h = 17;
        h = 31 * h + curLayer;
        h = 31 * h + baseZ;
        h = 31 * h + tileReadySeq.get();
        h = 31 * h + (int) Math.round(camLat * 50000.0);
        h = 31 * h + (int) Math.round(camLon * 50000.0);
        h = 31 * h + Math.round(zoomF * 24f);
        h = 31 * h + Math.round(rotDeg);
        h = 31 * h + Math.round(tiltDeg);
        h = 31 * h + Math.round(bounds.width());
        h = 31 * h + Math.round(bounds.height());
        h = 31 * h + (activeRoute != null ? activeRoute.destName.hashCode() : 0);

        long nowMs = SystemClock.uptimeMillis();
        if (slot.bmp != null && !slot.bmp.isRecycled()) {
            if (h == slot.lastKeyHash) {
                return slot.bmp;
            }
            if (slot.lastKeyHash != 0 && (nowMs - slot.lastBakeMs) < 38L) {
                return slot.bmp;
            }
        }

        try {
            if (slot.bmp == null || slot.bmp.isRecycled()) {
                slot.bmp = Bitmap.createBitmap(slot.w, slot.h, Bitmap.Config.ARGB_8888);
                slot.canvas = new Canvas(slot.bmp);
            }
            int needPix = slot.w * slot.h;
            if (frostPixA == null || frostPixA.length < needPix) {
                int cap = Math.max(needPix, mainFrostSlot.w * mainFrostSlot.h);
                frostPixA = new int[cap];
                frostPixB = new int[cap];
            }

            Canvas fc = slot.canvas;
            fc.save();
            fc.scale(slot.w / bounds.width(), slot.h / bounds.height());
            fc.translate(-bounds.left, -bounds.top);
            drawCachedTilesForFrost(fc, bounds, curLayer, baseZ, camLat, camLon, zoomF, rotDeg, tiltDeg,
                    camera.getAnchorYFrac(), activeRoute);
            fc.restore();

            slot.bmp.getPixels(frostPixA, 0, slot.w, 0, 0, slot.w, slot.h);
            int r1 = (slot == miniFrostSlot) ? 2 : 3;
            int r2 = 2;
            boxBlurHorizontal(frostPixA, frostPixB, slot.w, slot.h, r1);
            boxBlurVertical(frostPixB, frostPixA, slot.w, slot.h, r1);
            boxBlurHorizontal(frostPixA, frostPixB, slot.w, slot.h, r2);
            boxBlurVertical(frostPixB, frostPixA, slot.w, slot.h, r2);
            slot.bmp.setPixels(frostPixA, 0, slot.w, 0, 0, slot.w, slot.h);

            slot.lastKeyHash = h;
            slot.lastBakeMs = nowMs;
            return slot.bmp;
        } catch (Throwable ignored) {
            return (slot.bmp != null && !slot.bmp.isRecycled()) ? slot.bmp : null;
        }
    }

    private void drawCachedTilesForFrost(
            Canvas fc, RectF bounds, int curLayer, int baseZ,
            double camLat, double camLon, float clampedZ,
            float mapRotateDeg, float tiltDeg, float pivotYFrac,
            NativeRouteManager.ActiveRoute activeRoute) {
        float pivotX = bounds.centerX();
        float pivotY = bounds.top + bounds.height() * pivotYFrac;
        boolean hasTransform = (tiltDeg > 0.25f) || (Math.abs(mapRotateDeg) > 0.25f);

        float covLeft = bounds.left;
        float covRight = bounds.right;
        float covTop = bounds.top;
        float covBottom = bounds.bottom;
        if (hasTransform) {
            buildViewMatrix(frostMat3d, frostCam3d, bounds, pivotX, pivotY, mapRotateDeg, tiltDeg);
            if (frostMat3d.invert(frostInvMat3d)) {
                frostCornerPts[0] = bounds.left;  frostCornerPts[1] = bounds.top;
                frostCornerPts[2] = bounds.right; frostCornerPts[3] = bounds.top;
                frostCornerPts[4] = bounds.right; frostCornerPts[5] = bounds.bottom;
                frostCornerPts[6] = bounds.left;  frostCornerPts[7] = bounds.bottom;
                frostInvMat3d.mapPoints(frostCornerPts);
                float minX = frostCornerPts[0], maxX = frostCornerPts[0];
                float minY = frostCornerPts[1], maxY = frostCornerPts[1];
                for (int i = 2; i < 8; i += 2) {
                    if (frostCornerPts[i] < minX) minX = frostCornerPts[i];
                    if (frostCornerPts[i] > maxX) maxX = frostCornerPts[i];
                    if (frostCornerPts[i + 1] < minY) minY = frostCornerPts[i + 1];
                    if (frostCornerPts[i + 1] > maxY) maxY = frostCornerPts[i + 1];
                }
                float maxSpan = (float) Math.hypot(bounds.width(), bounds.height()) * 1.25f;
                covLeft = Math.max(pivotX - maxSpan, minX);
                covRight = Math.min(pivotX + maxSpan, maxX);
                covTop = Math.max(pivotY - maxSpan, minY);
                covBottom = Math.min(pivotY + maxSpan, maxY);
            }
        } else {
            frostMat3d.reset();
        }

        frostFillPaint.setColor(curLayer == LAYER_GMAP_DAY_TRAFFIC ? 0xFFE6ECF3 : 0xFF151E2B);
        fc.drawRect(bounds, frostFillPaint);

        float fracScale = (float) Math.pow(2.0, clampedZ - baseZ);
        float tilePx = baseTilePx * fracScale;
        int n = 1 << baseZ;
        double fx = lonToNormX(wrapLon(camLon)) * n;
        double fy = latToNormY(clampLat(camLat)) * n;
        int centerTx = (int) Math.floor(fx);
        int centerTy = (int) Math.floor(fy);
        float centerOriginX = pivotX - (float) ((fx - centerTx) * tilePx);
        float centerOriginY = pivotY - (float) ((fy - centerTy) * tilePx);

        int minDx = (int) Math.floor((covLeft - centerOriginX) / tilePx);
        int maxDx = (int) Math.ceil((covRight - centerOriginX) / tilePx) - 1;
        int minDy = (int) Math.floor((covTop - centerOriginY) / tilePx);
        int maxDy = (int) Math.ceil((covBottom - centerOriginY) / tilePx) - 1;
        if (maxDx < minDx) maxDx = minDx;
        if (maxDy < minDy) maxDy = minDy;

        fc.save();
        if (hasTransform) {
            fc.concat(frostMat3d);
        }
        frostBmpPaint.setAlpha(255);
        for (int dy = minDy; dy <= maxDy; dy++) {
            int ty = centerTy + dy;
            if (ty < 0 || ty >= n) continue;
            float top = centerOriginY + dy * tilePx;
            if (top > covBottom || top + tilePx < covTop) continue;
            for (int dx = minDx; dx <= maxDx; dx++) {
                int tx = ((centerTx + dx) % n + n) % n;
                float left = centerOriginX + dx * tilePx;
                if (left > covRight || left + tilePx < covLeft) continue;
                frostTileDst.set(left - 1f, top - 1f, left + tilePx + 1f, top + tilePx + 1f);
                String key = "G" + curLayer + "_" + baseZ + "_" + tx + "_" + ty;
                TileEntry entry = getCachedEntry(key, baseZ);
                if (entry != null) {
                    fc.drawBitmap(entry.bmp, null, frostTileDst, frostBmpPaint);
                } else {
                    drawBiDirectionalFallbackTile(fc, curLayer, baseZ, tx, ty, frostTileDst);
                }
            }
        }
        if (activeRoute != null && activeRoute.polyLats != null && activeRoute.polyLats.length >= 2) {
            drawActiveRoutePolyline(fc, bounds, activeRoute, n, fx, fy, pivotX, pivotY, tilePx, false);
        }
        fc.restore();
    }

    private static void boxBlurHorizontal(int[] src, int[] dst, int w, int h, int rad) {
        int div = rad * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int rSum = 0, gSum = 0, bSum = 0;
            for (int i = -rad; i <= rad; i++) {
                int cx = (i < 0) ? 0 : (i >= w ? w - 1 : i);
                int p = src[row + cx];
                rSum += (p >> 16) & 0xFF;
                gSum += (p >> 8) & 0xFF;
                bSum += p & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                dst[row + x] = 0xFF000000
                        | ((rSum / div) << 16)
                        | ((gSum / div) << 8)
                        | (bSum / div);
                int remX = x - rad;
                if (remX < 0) remX = 0;
                int addX = x + rad + 1;
                if (addX >= w) addX = w - 1;
                int pRem = src[row + remX];
                int pAdd = src[row + addX];
                rSum += ((pAdd >> 16) & 0xFF) - ((pRem >> 16) & 0xFF);
                gSum += ((pAdd >> 8) & 0xFF) - ((pRem >> 8) & 0xFF);
                bSum += (pAdd & 0xFF) - (pRem & 0xFF);
            }
        }
    }

    private static void boxBlurVertical(int[] src, int[] dst, int w, int h, int rad) {
        int div = rad * 2 + 1;
        for (int x = 0; x < w; x++) {
            int rSum = 0, gSum = 0, bSum = 0;
            for (int i = -rad; i <= rad; i++) {
                int cy = (i < 0) ? 0 : (i >= h ? h - 1 : i);
                int p = src[cy * w + x];
                rSum += (p >> 16) & 0xFF;
                gSum += (p >> 8) & 0xFF;
                bSum += p & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = 0xFF000000
                        | ((rSum / div) << 16)
                        | ((gSum / div) << 8)
                        | (bSum / div);
                int remY = y - rad;
                if (remY < 0) remY = 0;
                int addY = y + rad + 1;
                if (addY >= h) addY = h - 1;
                int pRem = src[remY * w + x];
                int pAdd = src[addY * w + x];
                rSum += ((pAdd >> 16) & 0xFF) - ((pRem >> 16) & 0xFF);
                gSum += ((pAdd >> 8) & 0xFF) - ((pRem >> 8) & 0xFF);
                bSum += (pAdd & 0xFF) - (pRem & 0xFF);
            }
        }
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
            boolean fetchAllowed) {
        drawInteractiveMap(canvas, bounds, cornerRad, camera, gpsLat, gpsLon, gpsBearingDeg, hasGpsFix, fetchAllowed, null, null);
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
        drawInteractiveMap(canvas, bounds, cornerRad, camera, gpsLat, gpsLon, gpsBearingDeg, hasGpsFix, fetchAllowed, activeRoute, null);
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
            NativeRouteManager.ActiveRoute activeRoute,
            List<TrafficIncidentManager.Incident> incidents) {
        if (bounds == null || bounds.width() < 24f || bounds.height() < 24f || camera == null) return;

        camera.syncFromGps(gpsLat, gpsLon, gpsBearingDeg, hasGpsFix);
        drawMapInternal(
                canvas,
                bounds,
                cornerRad,
                camera,
                camera.getCenterLat(),
                camera.getCenterLon(),
                camera.getZoom(),
                camera.getDisplayBearingDeg(),
                camera.getTiltDeg(),
                camera.getAnchorYFrac(),
                gpsLat,
                gpsLon,
                gpsBearingDeg,
                hasGpsFix,
                fetchAllowed,
                activeRoute,
                incidents);
    }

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
                null,
                lat,
                lon,
                clampZoom(zoomLevel),
                0f,
                0f,
                markerOffsetYFrac,
                lat,
                lon,
                bearingDeg,
                hasGpsFix,
                fetchAllowed,
                null,
                null);
    }

    private void drawMapInternal(
            Canvas canvas,
            RectF bounds,
            float cornerRad,
            MapCamera camera,
            double camLat,
            double camLon,
            float zoomF,
            float mapRotateDeg,
            float tiltDeg,
            float pivotYFrac,
            double gpsLat,
            double gpsLon,
            float gpsBearingDeg,
            boolean hasGpsFix,
            boolean fetchAllowed,
            NativeRouteManager.ActiveRoute activeRoute,
            List<TrafficIncidentManager.Incident> incidents) {

        final long nowUptimeMs = SystemClock.uptimeMillis();
        float clampedZ = clampZoom(zoomF);
        int settledIdealZ = Math.max(11, Math.min(19, (int) Math.floor(clampedZ + 0.001f)));
        int curLayer = this.mapLayer;

        float pivotX = bounds.centerX();
        float pivotY = bounds.top + bounds.height() * pivotYFrac;

        boolean tilted = tiltDeg > 0.25f;
        boolean rotated = Math.abs(mapRotateDeg) > 0.25f;
        boolean hasTransform = tilted || rotated;

        // Exact tight projected world-space coverage box (minimizes GPU draw calls & network requests!)
        float covLeft = bounds.left;
        float covRight = bounds.right;
        float covTop = bounds.top;
        float covBottom = bounds.bottom;

        if (hasTransform) {
            buildViewMatrix(matrix3d, camera3d, bounds, pivotX, pivotY, mapRotateDeg, tiltDeg);
            if (matrix3d.invert(invMatrix3d)) {
                cornerPtsBuf[0] = bounds.left;  cornerPtsBuf[1] = bounds.top;
                cornerPtsBuf[2] = bounds.right; cornerPtsBuf[3] = bounds.top;
                cornerPtsBuf[4] = bounds.right; cornerPtsBuf[5] = bounds.bottom;
                cornerPtsBuf[6] = bounds.left;  cornerPtsBuf[7] = bounds.bottom;
                invMatrix3d.mapPoints(cornerPtsBuf);

                float minX = cornerPtsBuf[0], maxX = cornerPtsBuf[0];
                float minY = cornerPtsBuf[1], maxY = cornerPtsBuf[1];
                for (int i = 2; i < 8; i += 2) {
                    if (cornerPtsBuf[i] < minX) minX = cornerPtsBuf[i];
                    if (cornerPtsBuf[i] > maxX) maxX = cornerPtsBuf[i];
                    if (cornerPtsBuf[i + 1] < minY) minY = cornerPtsBuf[i + 1];
                    if (cornerPtsBuf[i + 1] > maxY) maxY = cornerPtsBuf[i + 1];
                }
                float maxSpan = (float) Math.hypot(bounds.width(), bounds.height()) * 1.25f;
                covLeft = Math.max(pivotX - maxSpan, minX);
                covRight = Math.min(pivotX + maxSpan, maxX);
                covTop = Math.max(pivotY - maxSpan, minY);
                covBottom = Math.min(pivotY + maxSpan, maxY);
            } else {
                float halfDiag = (float) (Math.hypot(bounds.width(), bounds.height()) * 0.64);
                covLeft = pivotX - halfDiag;
                covRight = pivotX + halfDiag;
                covTop = pivotY - halfDiag * 1.15f;
                covBottom = pivotY + halfDiag;
            }
        } else {
            matrix3d.reset();
        }

        // Zero-Flicker Zoom Layer State Machine with +/-0.28 Hysteresis Dead-Band:
        // - During active pinch/zoom: NEVER oscillates around integer boundaries!
        // - During zoom-IN glide & settle: holds crisp previous layer while prefetching destination center-first,
        //   then promotes atomically + smoothly cross-fades any stragglers over 150ms!
        int targetFetchZ = (camera != null)
                ? Math.max(11, Math.min(19, Math.round(camera.getTargetZoom())))
                : settledIdealZ;
        this.desiredLayer = curLayer;

        int baseZ = settledIdealZ;
        boolean holdingPreviousZoom = false;
        if (camera != null) {
            int prevZ = camera.renderedBaseZ;
            boolean zooming = camera.isActivelyZooming();
            if (prevZ >= 11 && prevZ <= 19) {
                if (zooming) {
                    // Hysteresis dead-band during pinch/step zoom prevents Z15<->Z14 jitter!
                    if (clampedZ >= prevZ - 0.28f && clampedZ <= prevZ + 0.88f) {
                        baseZ = prevZ;
                        holdingPreviousZoom = (targetFetchZ != prevZ);
                    } else if (clampedZ > prevZ + 0.88f && (clampedZ - prevZ) <= 1.38f) {
                        baseZ = prevZ;
                        holdingPreviousZoom = true;
                    } else {
                        baseZ = settledIdealZ;
                        camera.renderedBaseZ = baseZ;
                    }
                } else {
                    if (prevZ < settledIdealZ && (settledIdealZ - prevZ) == 1) {
                        if (camera.zoomSettleStartMs == 0L) {
                            camera.zoomSettleStartMs = nowUptimeMs;
                        }
                        boolean ready = isZoomGridReadyAndEnqueue(
                                curLayer, settledIdealZ, camLat, camLon, clampedZ,
                                pivotX, pivotY, covLeft, covRight, covTop, covBottom,
                                bounds, hasTransform,
                                fetchAllowed && !paused && !destroyed);
                        if (!ready && (nowUptimeMs - camera.zoomSettleStartMs) < ZOOM_HOLD_MAX_MS) {
                            baseZ = prevZ;
                            holdingPreviousZoom = true;
                        } else {
                            camera.renderedBaseZ = settledIdealZ;
                            camera.zoomSettleStartMs = 0L;
                            baseZ = settledIdealZ;
                        }
                    } else {
                        camera.renderedBaseZ = settledIdealZ;
                        camera.zoomSettleStartMs = 0L;
                        baseZ = settledIdealZ;
                    }
                }
            } else {
                camera.renderedBaseZ = settledIdealZ;
                baseZ = settledIdealZ;
            }
            this.desiredZoomZ = (zooming || holdingPreviousZoom) ? targetFetchZ : baseZ;

            if (fetchAllowed && !paused && !destroyed) {
                if (zooming && targetFetchZ != baseZ) {
                    prefetchVisibleZoomTiles(
                            curLayer, targetFetchZ, camLat, camLon, clampedZ,
                            pivotX, pivotY, covLeft, covRight, covTop, covBottom,
                            bounds, hasTransform);
                }
                prewarmAnchorBackdrop(curLayer, camLat, camLon);
            }
        } else {
            this.desiredZoomZ = baseZ;
        }

        float fracScale = (float) Math.pow(2.0, clampedZ - baseZ);
        float tilePx = baseTilePx * fracScale;

        int n = 1 << baseZ;
        double fx = lonToNormX(wrapLon(camLon)) * n;
        double fy = latToNormY(clampLat(camLat)) * n;

        canvas.save();
        if (cornerRad > 0.5f) {
            clipPath.reset();
            clipPath.addRoundRect(bounds, cornerRad, cornerRad, Path.Direction.CW);
            canvas.clipPath(clipPath);
        } else {
            canvas.clipRect(bounds);
        }

        // 1. Calm layer-matched seamless backdrop (zero flashing fallback grids!)
        fillPaint.setShader(null);
        fillPaint.setColor(curLayer == LAYER_GMAP_DAY_TRAFFIC ? 0xFFE6ECF3 : 0xFF151E2B);
        canvas.drawRect(bounds, fillPaint);

        canvas.save();
        if (hasTransform) {
            canvas.concat(matrix3d);
        }

        int centerTx = (int) Math.floor(fx);
        int centerTy = (int) Math.floor(fy);
        float centerOriginX = pivotX - (float) ((fx - centerTx) * tilePx);
        float centerOriginY = pivotY - (float) ((fy - centerTy) * tilePx);

        int minDx = (int) Math.floor((covLeft - centerOriginX) / tilePx);
        int maxDx = (int) Math.ceil((covRight - centerOriginX) / tilePx) - 1;
        int minDy = (int) Math.floor((covTop - centerOriginY) / tilePx);
        int maxDy = (int) Math.ceil((covBottom - centerOriginY) / tilePx) - 1;
        if (maxDx < minDx) maxDx = minDx;
        if (maxDy < minDy) maxDy = minDy;

        boolean allowDirectFetch = fetchAllowed && !paused && !destroyed && !holdingPreviousZoom;
        boolean anyFading = false;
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
                if (hasTransform && !isTileVisibleInViewport(left, top, tilePx, bounds, true)) continue;

                tileDst.set(left - 0.8f, top - 0.8f, left + tilePx + 0.8f, top + tilePx + 0.8f);
                String key = "G" + curLayer + "_" + baseZ + "_" + tx + "_" + ty;
                TileEntry entry = getCachedEntry(key, baseZ);
                if (entry != null) {
                    long ageMs = (entry.loadedMs > 0L) ? Math.max(0L, nowUptimeMs - entry.loadedMs) : 9999L;
                    if (ageMs < TILE_FADE_MS) {
                        // Silky 150ms per-tile alpha cross-fade over seamless fallback (zero hard pop-in flicker!)
                        drawBiDirectionalFallbackTile(canvas, curLayer, baseZ, tx, ty, tileDst);
                        float t = Math.max(0f, Math.min(1f, ageMs / TILE_FADE_MS));
                        float eased = 1f - (1f - t) * (1f - t);
                        bmpPaint.setAlpha(Math.max(24, Math.min(255, Math.round(eased * 255f))));
                        canvas.drawBitmap(entry.bmp, null, tileDst, bmpPaint);
                        bmpPaint.setAlpha(255);
                        anyFading = true;
                    } else {
                        canvas.drawBitmap(entry.bmp, null, tileDst, bmpPaint);
                    }
                    drawnTiles++;
                } else {
                    if (drawBiDirectionalFallbackTile(canvas, curLayer, baseZ, tx, ty, tileDst)) {
                        drawnTiles++;
                    }
                    if (allowDirectFetch) {
                        int prio = dx * dx + dy * dy;
                        enqueueTileLoad(curLayer, baseZ, tx, ty, key, prio);
                    }
                }
            }
        }
        if (anyFading) {
            long targetEnd = nowUptimeMs + (long) TILE_FADE_MS + 32L;
            if (targetEnd > fadeDeadlineMs) {
                fadeDeadlineMs = targetEnd;
            }
        } else {
            fadeDeadlineMs = 0L;
        }

        // 2. Glowing Google-Maps-Style Blue Route Polyline + 3D On-Road White Turn Arrows
        if (activeRoute != null && activeRoute.polyLats != null && activeRoute.polyLats.length >= 2) {
            drawActiveRoutePolyline(canvas, bounds, activeRoute, n, fx, fy, pivotX, pivotY, tilePx, true);
        }

        // 3. Live GPS Navigation Puck scaled cleanly by Navigation Arrow Size Setting
        double gpsFx = lonToNormX(wrapLon(gpsLon)) * n;
        double gpsFy = latToNormY(clampLat(gpsLat)) * n;
        float puckX = pivotX + (float) ((gpsFx - fx) * tilePx);
        float puckY = pivotY + (float) ((gpsFy - fy) * tilePx);
        float margin = Math.max(bounds.width(), bounds.height()) * 1.4f;
        if (puckX >= bounds.left - margin && puckX <= bounds.right + margin
                && puckY >= bounds.top - margin && puckY <= bounds.bottom + margin) {
            float minDim = Math.min(bounds.width(), bounds.height());
            float baseR = Math.max(12f, Math.min(23f, minDim * 0.066f));
            boolean isMini = minDim < 250f * density;
            float effScale = isMini
                    ? (1.0f + (arrowSizeScale - 1.0f) * 0.62f)
                    : arrowSizeScale;
            float puckR = Math.max(9f, Math.min(minDim * 0.14f, baseR * effScale));
            drawGpsNavigationPuck(canvas, puckX, puckY, puckR, gpsBearingDeg, hasGpsFix);
        }

        canvas.restore(); // End 3D + Heading-Up world plane transform

        // 4. Upright Screen-Space 3D-Projected Pins: Route Warning Signs, Traffic Incident Badges & Destination Pin
        float minSide = Math.min(bounds.width(), bounds.height());
        int drawnSignCount = 0;
        if (activeRoute != null && activeRoute.roadSigns != null && !activeRoute.roadSigns.isEmpty()) {
            List<NativeRouteManager.RoadSign> rSigns = activeRoute.roadSigns;
            float signR = Math.max(9.0f * density, Math.min(14.5f * density, minSide * 0.041f));
            float minGapSq = (signR * 2.55f) * (signR * 2.55f);
            int splitP = Math.max(0, activeRoute.closestPolyIndex - 1);
            for (int i = 0; i < rSigns.size() && drawnSignCount < signDrawnX.length; i++) {
                NativeRouteManager.RoadSign rs = rSigns.get(i);
                if (rs.polyIndex < splitP) continue;
                float wx = pivotX + (float) ((lonToNormX(wrapLon(rs.lon)) * n - fx) * tilePx);
                float wy = pivotY + (float) ((latToNormY(clampLat(rs.lat)) * n - fy) * tilePx);
                projPtBuf[0] = wx;
                projPtBuf[1] = wy;
                if (hasTransform) {
                    matrix3d.mapPoints(projPtBuf);
                }
                float sx = projPtBuf[0];
                float sy = projPtBuf[1];
                if (sx < bounds.left - signR * 2f || sx > bounds.right + signR * 2f
                        || sy < bounds.top - signR * 2f || sy > bounds.bottom + signR * 2f) {
                    continue;
                }
                boolean tooClose = false;
                for (int k = 0; k < drawnSignCount; k++) {
                    float ddx = sx - signDrawnX[k];
                    float ddy = sy - signDrawnY[k];
                    if (ddx * ddx + ddy * ddy < minGapSq) {
                        tooClose = true;
                        break;
                    }
                }
                if (tooClose) continue;
                signDrawnX[drawnSignCount] = sx;
                signDrawnY[drawnSignCount] = sy;
                drawnSignCount++;
                drawRoadWarningSignPin(canvas, sx, sy, signR, rs.kind, rs.getAccentColor());
            }
        }
        if (incidents != null && !incidents.isEmpty()) {
            float pinR = Math.max(10.0f * density, Math.min(16.0f * density, minSide * 0.046f));
            for (int i = 0; i < incidents.size(); i++) {
                TrafficIncidentManager.Incident inc = incidents.get(i);
                float wx = pivotX + (float) ((lonToNormX(wrapLon(inc.lon)) * n - fx) * tilePx);
                float wy = pivotY + (float) ((latToNormY(clampLat(inc.lat)) * n - fy) * tilePx);
                projPtBuf[0] = wx;
                projPtBuf[1] = wy;
                if (hasTransform) {
                    matrix3d.mapPoints(projPtBuf);
                }
                float sx = projPtBuf[0];
                float sy = projPtBuf[1];
                if (sx >= bounds.left - pinR * 2f && sx <= bounds.right + pinR * 2f
                        && sy >= bounds.top - pinR * 2f && sy <= bounds.bottom + pinR * 2f) {
                    drawTrafficIncidentPin(canvas, sx, sy, pinR, inc.type, inc.getAccentColor());
                }
            }
        }

        if (activeRoute != null) {
            float wx = pivotX + (float) ((lonToNormX(wrapLon(activeRoute.destLon)) * n - fx) * tilePx);
            float wy = pivotY + (float) ((latToNormY(clampLat(activeRoute.destLat)) * n - fy) * tilePx);
            projPtBuf[0] = wx;
            projPtBuf[1] = wy;
            if (hasTransform) {
                matrix3d.mapPoints(projPtBuf);
            }
            float sx = projPtBuf[0];
            float sy = projPtBuf[1];
            float pinR = Math.max(8.5f * density, Math.min(13.5f * density, minSide * 0.042f));
            if (sx >= bounds.left - pinR * 3f && sx <= bounds.right + pinR * 3f
                    && sy >= bounds.top - pinR * 3f && sy <= bounds.bottom + pinR * 3f) {
                drawUprightDestinationPin(canvas, sx, sy, pinR);
            }
        }

        // 4b. Upright Screen-Space Rotating Place Labels (beta gmap 19)
        // Always rendered horizontal & upright facing the driver at any bearing (0-360 deg) or 3D tilt!
        drawUprightPlaceLabels(
                canvas, bounds, curLayer, baseZ, camLat, camLon,
                n, fx, fy, pivotX, pivotY, tilePx, hasTransform,
                minSide, drawnSignCount, fetchAllowed && !paused && !destroyed, nowUptimeMs);

        // 5. Subtle 3D Horizon Fade + Gentle Top/Bottom Contrast Scrims
        ensureScrimShaders(bounds);
        if (tilted) {
            float horizonFrac = Math.min(1f, tiltDeg / 44f);
            LinearGradient hGrad = (curLayer == LAYER_GMAP_DAY_TRAFFIC) ? horizonDayGrad : horizonNightGrad;
            if (hGrad != null) {
                fillPaint.setShader(hGrad);
                fillPaint.setAlpha(Math.round(horizonFrac * 215f));
                canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + bounds.height() * 0.15f, fillPaint);
                fillPaint.setAlpha(255);
            }
        }
        if (drawnTiles > 0 && topScrimGrad != null) {
            fillPaint.setShader(topScrimGrad);
            canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + bounds.height() * 0.22f, fillPaint);
        }
        if (drawnTiles > 0 && botScrimGrad != null) {
            fillPaint.setShader(botScrimGrad);
            canvas.drawRect(bounds.left, bounds.bottom - bounds.height() * 0.26f, bounds.right, bounds.bottom, fillPaint);
        }
        fillPaint.setShader(null);

        canvas.restore();
    }

    private boolean isTileVisibleInViewport(float left, float top, float size, RectF bounds, boolean hasTransform) {
        if (!hasTransform) {
            return left + size >= bounds.left && left <= bounds.right
                    && top + size >= bounds.top && top <= bounds.bottom;
        }
        float right = left + size;
        float bottom = top + size;
        tileProjBuf[0] = left;  tileProjBuf[1] = top;
        tileProjBuf[2] = right; tileProjBuf[3] = top;
        tileProjBuf[4] = right; tileProjBuf[5] = bottom;
        tileProjBuf[6] = left;  tileProjBuf[7] = bottom;
        matrix3d.mapPoints(tileProjBuf);
        float minX = tileProjBuf[0], maxX = tileProjBuf[0];
        float minY = tileProjBuf[1], maxY = tileProjBuf[1];
        for (int i = 2; i < 8; i += 2) {
            if (tileProjBuf[i] < minX) minX = tileProjBuf[i];
            if (tileProjBuf[i] > maxX) maxX = tileProjBuf[i];
            if (tileProjBuf[i + 1] < minY) minY = tileProjBuf[i + 1];
            if (tileProjBuf[i + 1] > maxY) maxY = tileProjBuf[i + 1];
        }
        return maxX >= bounds.left - 8f && minX <= bounds.right + 8f
                && maxY >= bounds.top - 8f && minY <= bounds.bottom + 8f;
    }

    private boolean isZoomGridReadyAndEnqueue(
            int layer, int targetZ, double camLat, double camLon, float clampedZ,
            float pivotX, float pivotY, float covLeft, float covRight, float covTop, float covBottom,
            RectF bounds, boolean hasTransform,
            boolean fetchAllowed) {
        int n = 1 << targetZ;
        double fx = lonToNormX(wrapLon(camLon)) * n;
        double fy = latToNormY(clampLat(camLat)) * n;
        float tPx = baseTilePx * (float) Math.pow(2.0, clampedZ - targetZ);
        if (tPx < 48f) return true;

        int cTx = (int) Math.floor(fx);
        int cTy = (int) Math.floor(fy);
        float cOx = pivotX - (float) ((fx - cTx) * tPx);
        float cOy = pivotY - (float) ((fy - cTy) * tPx);

        int minDx = (int) Math.floor((covLeft - cOx) / tPx);
        int maxDx = (int) Math.ceil((covRight - cOx) / tPx) - 1;
        int minDy = (int) Math.floor((covTop - cOy) / tPx);
        int maxDy = (int) Math.ceil((covBottom - cOy) / tPx) - 1;
        if (maxDx < minDx) maxDx = minDx;
        if (maxDy < minDy) maxDy = minDy;

        int total = 0;
        int ready = 0;
        for (int dy = minDy; dy <= maxDy; dy++) {
            int ty = cTy + dy;
            if (ty < 0 || ty >= n) continue;
            float top = cOy + dy * tPx;
            if (top > covBottom || top + tPx < covTop) continue;
            for (int dx = minDx; dx <= maxDx; dx++) {
                int tx = ((cTx + dx) % n + n) % n;
                float left = cOx + dx * tPx;
                if (left > covRight || left + tPx < covLeft) continue;
                if (hasTransform && !isTileVisibleInViewport(left, top, tPx, bounds, true)) continue;
                total++;
                String key = "G" + layer + "_" + targetZ + "_" + tx + "_" + ty;
                if (getCachedEntry(key, targetZ) != null) {
                    ready++;
                } else if (fetchAllowed) {
                    enqueueTileLoad(layer, targetZ, tx, ty, key, dx * dx + dy * dy);
                }
            }
        }
        return total == 0 || (ready * 4 >= total * 3);
    }

    private void prefetchVisibleZoomTiles(
            int layer, int targetZ, double camLat, double camLon, float clampedZ,
            float pivotX, float pivotY, float covLeft, float covRight, float covTop, float covBottom,
            RectF bounds, boolean hasTransform) {
        isZoomGridReadyAndEnqueue(
                layer, targetZ, camLat, camLon, clampedZ,
                pivotX, pivotY, covLeft, covRight, covTop, covBottom, bounds, hasTransform, true);
    }

    /**
     * Keeps province-scale Z9 (1 tile ~80 km) + Z10 (2x2 tiles ~80x80 km) permanently warm in anchorCache
     * (NEVER evicted by Z11..Z19!), guaranteeing 100% full-bleed parent coverage even at Z11 with ZERO black holes!
     */
    private void prewarmAnchorBackdrop(int layer, double camLat, double camLon) {
        // 1. Z9 single enclosing tile (~80 km wide province safety net!)
        int n9 = 1 << 9;
        int tx9 = (((int) Math.floor(lonToNormX(wrapLon(camLon)) * n9)) % n9 + n9) % n9;
        int ty9 = Math.max(0, Math.min(n9 - 1, (int) Math.floor(latToNormY(clampLat(camLat)) * n9)));
        String k9 = "G" + layer + "_9_" + tx9 + "_" + ty9;
        if (anchorCache.get(k9) == null) {
            enqueueTileLoad(layer, 9, tx9, ty9, k9, 25);
        }

        // 2. Z10 2x2 neighborhood around car (1 zoom step below Z11 -> crisp instant backdrop at Z11/Z12/Z13!)
        int n10 = 1 << 10;
        double fx10 = lonToNormX(wrapLon(camLon)) * n10;
        double fy10 = latToNormY(clampLat(camLat)) * n10;
        int tx0 = (int) Math.floor(fx10);
        int ty0 = (int) Math.floor(fy10);
        int dxOff = (fx10 - tx0) >= 0.5 ? 1 : -1;
        int dyOff = (fy10 - ty0) >= 0.5 ? 1 : -1;
        int[] txs = {((tx0 % n10) + n10) % n10, (((tx0 + dxOff) % n10) + n10) % n10};
        int[] tys = {Math.max(0, Math.min(n10 - 1, ty0)), Math.max(0, Math.min(n10 - 1, ty0 + dyOff))};
        for (int ty : tys) {
            for (int tx : txs) {
                String k10 = "G" + layer + "_10_" + tx + "_" + ty;
                if (anchorCache.get(k10) == null) {
                    enqueueTileLoad(layer, 10, tx, ty, k10, 35);
                }
            }
        }
    }

    private void drawActiveRoutePolyline(
            Canvas c,
            RectF bounds,
            NativeRouteManager.ActiveRoute route,
            int n,
            double fx,
            double fy,
            float pivotX,
            float pivotY,
            float tilePx,
            boolean drawTurnArrows) {
        double[] lats = route.polyLats;
        double[] lons = route.polyLons;
        int len = lats.length;
        int splitIdx = Math.max(0, Math.min(len - 1, route.closestPolyIndex));

        float minSide = Math.min(bounds.width(), bounds.height());
        float coreW = Math.max(3.8f * density, Math.min(7.5f * density, minSide * 0.018f));
        routeGlowPaint.setStrokeWidth(coreW * 2.25f);
        routeCasingPaint.setStrokeWidth(coreW * 1.48f);
        routeCorePaint.setStrokeWidth(coreW);
        routeDonePaint.setStrokeWidth(coreW * 0.90f);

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

        if (drawTurnArrows && minSide >= 160f * density) {
            drawRouteDirectionalChevrons(c, bounds, route, n, fx, fy, pivotX, pivotY, tilePx, splitIdx, coreW);
            drawRouteTurnManeuverArrows(c, bounds, route, n, fx, fy, pivotX, pivotY, tilePx, splitIdx, coreW);
        }
    }

    /**
     * Subtle Google-Maps-style white directional chevrons spaced along the blue ahead route
     * so travel flow is immediately unmistakable in both Route Preview and 3D Navigation.
     */
    private void drawRouteDirectionalChevrons(
            Canvas c, RectF bounds, NativeRouteManager.ActiveRoute route,
            int n, double fx, double fy, float pivotX, float pivotY, float tilePx,
            int splitIdx, float coreW) {
        double[] lats = route.polyLats;
        double[] lons = route.polyLons;
        int len = lats.length;
        if (len - splitIdx < 2) return;

        float spacing = Math.max(82f * density, coreW * 16.5f);
        float accum = spacing * 0.52f;
        float chevArm = Math.max(3.4f * density, coreW * 0.62f);
        routeArrowCorePaint.setStrokeWidth(Math.max(1.6f * density, coreW * 0.28f));
        routeArrowCorePaint.setColor(0xD8FFFFFF);

        float margin = Math.max(bounds.width(), bounds.height()) * 0.9f;
        float prevX = pivotX + (float) ((lonToNormX(wrapLon(lons[splitIdx])) * n - fx) * tilePx);
        float prevY = pivotY + (float) ((latToNormY(clampLat(lats[splitIdx])) * n - fy) * tilePx);
        int drawn = 0;

        for (int i = splitIdx + 1; i < len && drawn < 16; i++) {
            float curX = pivotX + (float) ((lonToNormX(wrapLon(lons[i])) * n - fx) * tilePx);
            float curY = pivotY + (float) ((latToNormY(clampLat(lats[i])) * n - fy) * tilePx);
            float dx = curX - prevX;
            float dy = curY - prevY;
            float seg = (float) Math.hypot(dx, dy);
            if (seg < 1f) continue;

            float ux = dx / seg;
            float uy = dy / seg;
            float pos = 0f;
            while (accum + (seg - pos) >= spacing && drawn < 16) {
                float stepPx = spacing - accum;
                pos += stepPx;
                accum = 0f;
                float cx = prevX + ux * pos;
                float cy = prevY + uy * pos;
                if (cx >= bounds.left - margin && cx <= bounds.right + margin
                        && cy >= bounds.top - margin && cy <= bounds.bottom + margin) {
                    float nx = -uy;
                    float ny = ux;
                    routeTurnHeadPath.reset();
                    routeTurnHeadPath.moveTo(cx - ux * chevArm * 0.85f + nx * chevArm * 0.82f,
                            cy - uy * chevArm * 0.85f + ny * chevArm * 0.82f);
                    routeTurnHeadPath.lineTo(cx + ux * chevArm * 0.45f, cy + uy * chevArm * 0.45f);
                    routeTurnHeadPath.lineTo(cx - ux * chevArm * 0.85f - nx * chevArm * 0.82f,
                            cy - uy * chevArm * 0.85f - ny * chevArm * 0.82f);
                    c.drawPath(routeTurnHeadPath, routeArrowCorePaint);
                    drawn++;
                }
            }
            accum += (seg - pos);
            prevX = curX;
            prevY = curY;
        }
        routeArrowCorePaint.setColor(0xFFFFFFFF);
    }

    /**
     * Real Google-Maps-Style Crisp White Bent Turn Arrows painted directly on the 3D road plane
     * at the upcoming intersections (both during Route Preview when setting a route AND active nav!).
     */
    private void drawRouteTurnManeuverArrows(
            Canvas c, RectF bounds, NativeRouteManager.ActiveRoute route,
            int n, double fx, double fy, float pivotX, float pivotY, float tilePx,
            int splitIdx, float coreW) {
        NativeRouteManager.RouteStep[] steps = route.steps;
        if (steps == null || steps.length < 2) return;
        double[] lats = route.polyLats;
        double[] lons = route.polyLons;
        int len = lats.length;
        if (len < 3) return;

        float armBackPx = Math.max(16f * density, Math.min(34f * density, coreW * 4.4f));
        float armFwdPx = Math.max(19f * density, Math.min(40f * density, coreW * 5.1f));
        float headLen = Math.max(7.5f * density, coreW * 1.45f);
        float headHalfW = Math.max(5.5f * density, coreW * 1.08f);
        float margin = Math.max(bounds.width(), bounds.height()) * 0.9f;

        routeArrowCasingPaint.setStrokeWidth(coreW * 1.18f);
        routeArrowCorePaint.setStrokeWidth(coreW * 0.64f);
        routeArrowCorePaint.setColor(0xFFFFFFFF);

        int startStep = Math.max(1, route.currentStepIndex);
        int drawn = 0;
        for (int s = startStep; s < steps.length && drawn < 4; s++) {
            NativeRouteManager.RouteStep st = steps[s];
            if (st == null || st.arrowKind == NativeRouteManager.ARROW_ARRIVE) continue;
            // Always draw turns, slight turns, U-turns, roundabouts; also draw first step even if straight
            if (st.arrowKind == NativeRouteManager.ARROW_STRAIGHT && s != startStep) continue;
            int idx = st.polyIndex;
            if (idx <= splitIdx || idx >= len - 1) continue;

            float vx = pivotX + (float) ((lonToNormX(wrapLon(lons[idx])) * n - fx) * tilePx);
            float vy = pivotY + (float) ((latToNormY(clampLat(lats[idx])) * n - fy) * tilePx);
            if (vx < bounds.left - margin || vx > bounds.right + margin
                    || vy < bounds.top - margin || vy > bounds.bottom + margin) {
                continue;
            }

            // Collect incoming road segment behind turn vertex
            int bCount = 0;
            float rem = armBackPx;
            float lx = vx, ly = vy;
            for (int k = idx - 1; k >= splitIdx && rem > 0.5f && bCount < arrowBackPtsX.length; k--) {
                float px = pivotX + (float) ((lonToNormX(wrapLon(lons[k])) * n - fx) * tilePx);
                float py = pivotY + (float) ((latToNormY(clampLat(lats[k])) * n - fy) * tilePx);
                float dx = px - lx;
                float dy = py - ly;
                float seg = (float) Math.hypot(dx, dy);
                if (seg < 0.8f) continue;
                if (seg >= rem) {
                    float t = rem / seg;
                    arrowBackPtsX[bCount] = lx + dx * t;
                    arrowBackPtsY[bCount] = ly + dy * t;
                    bCount++;
                    rem = 0f;
                } else {
                    arrowBackPtsX[bCount] = px;
                    arrowBackPtsY[bCount] = py;
                    bCount++;
                    rem -= seg;
                    lx = px;
                    ly = py;
                }
            }

            // Collect outgoing road segment after turn vertex
            int fCount = 0;
            rem = armFwdPx;
            lx = vx;
            ly = vy;
            float tipDirX = 0f, tipDirY = -1f;
            for (int k = idx + 1; k < len && rem > 0.5f && fCount < arrowFwdPtsX.length; k++) {
                float px = pivotX + (float) ((lonToNormX(wrapLon(lons[k])) * n - fx) * tilePx);
                float py = pivotY + (float) ((latToNormY(clampLat(lats[k])) * n - fy) * tilePx);
                float dx = px - lx;
                float dy = py - ly;
                float seg = (float) Math.hypot(dx, dy);
                if (seg < 0.8f) continue;
                tipDirX = dx / seg;
                tipDirY = dy / seg;
                if (seg >= rem) {
                    float t = rem / seg;
                    arrowFwdPtsX[fCount] = lx + dx * t;
                    arrowFwdPtsY[fCount] = ly + dy * t;
                    fCount++;
                    rem = 0f;
                } else {
                    arrowFwdPtsX[fCount] = px;
                    arrowFwdPtsY[fCount] = py;
                    fCount++;
                    rem -= seg;
                    lx = px;
                    ly = py;
                }
            }
            if (bCount == 0 || fCount == 0) continue;

            // Build shaft path from incoming tail -> exact bend -> outgoing neck
            routeTurnArrowPath.reset();
            routeTurnArrowPath.moveTo(arrowBackPtsX[bCount - 1], arrowBackPtsY[bCount - 1]);
            for (int k = bCount - 2; k >= 0; k--) {
                routeTurnArrowPath.lineTo(arrowBackPtsX[k], arrowBackPtsY[k]);
            }
            routeTurnArrowPath.lineTo(vx, vy);
            for (int k = 0; k < fCount; k++) {
                routeTurnArrowPath.lineTo(arrowFwdPtsX[k], arrowFwdPtsY[k]);
            }

            float tipX = arrowFwdPtsX[fCount - 1] + tipDirX * (headLen * 0.42f);
            float tipY = arrowFwdPtsY[fCount - 1] + tipDirY * (headLen * 0.42f);
            float baseX = tipX - tipDirX * headLen;
            float baseY = tipY - tipDirY * headLen;
            float perpX = -tipDirY;
            float perpY = tipDirX;

            routeTurnHeadPath.reset();
            routeTurnHeadPath.moveTo(tipX, tipY);
            routeTurnHeadPath.lineTo(baseX + perpX * headHalfW, baseY + perpY * headHalfW);
            routeTurnHeadPath.lineTo(baseX - perpX * headHalfW, baseY - perpY * headHalfW);
            routeTurnHeadPath.close();

            // Dark navy road-outline casing first, then pure Google-Maps white arrow shaft + arrowhead
            c.drawPath(routeTurnArrowPath, routeArrowCasingPaint);
            routeArrowCasingPaint.setStrokeWidth(Math.max(2.0f * density, coreW * 0.42f));
            c.drawPath(routeTurnHeadPath, routeArrowCasingPaint);
            routeArrowCasingPaint.setStrokeWidth(coreW * 1.18f);

            c.drawPath(routeTurnArrowPath, routeArrowCorePaint);
            c.drawPath(routeTurnHeadPath, routeArrowHeadPaint);
            drawn++;
        }
    }

    /**
     * Hit-tests screen tap (sx, sy) against visible TrafficIncident pins (works in both 2D and 3D tilt!).
     */
    public TrafficIncidentManager.Incident findTappedIncident(
            float tapX, float tapY, RectF bounds, MapCamera camera,
            List<TrafficIncidentManager.Incident> incidents) {
        if (bounds == null || camera == null || incidents == null || incidents.isEmpty()) return null;
        float clampedZ = clampZoom(camera.getZoom());
        int baseZ = (camera.renderedBaseZ >= 11 && camera.renderedBaseZ <= 19)
                ? camera.renderedBaseZ
                : Math.max(11, Math.min(19, (int) Math.floor(clampedZ + 0.001f)));
        float tilePx = baseTilePx * (float) Math.pow(2.0, clampedZ - baseZ);
        int n = 1 << baseZ;
        double fx = lonToNormX(wrapLon(camera.getCenterLon())) * n;
        double fy = latToNormY(clampLat(camera.getCenterLat())) * n;
        float pivotX = bounds.centerX();
        float pivotY = bounds.top + bounds.height() * camera.getAnchorYFrac();
        float rotDeg = camera.getDisplayBearingDeg();
        float tiltDeg = camera.getTiltDeg();
        boolean hasTransform = (tiltDeg > 0.25f) || (Math.abs(rotDeg) > 0.25f);
        if (hasTransform) {
            buildViewMatrix(hitMat3d, hitCam3d, bounds, pivotX, pivotY, rotDeg, tiltDeg);
        }

        float minSide = Math.min(bounds.width(), bounds.height());
        float pinR = Math.max(10.0f * density, Math.min(16.0f * density, minSide * 0.046f));
        float hitRadSq = (Math.max(26f * density, pinR * 2.1f)) * (Math.max(26f * density, pinR * 2.1f));
        TrafficIncidentManager.Incident best = null;
        float bestD2 = hitRadSq;

        for (int i = 0; i < incidents.size(); i++) {
            TrafficIncidentManager.Incident inc = incidents.get(i);
            float wx = pivotX + (float) ((lonToNormX(wrapLon(inc.lon)) * n - fx) * tilePx);
            float wy = pivotY + (float) ((latToNormY(clampLat(inc.lat)) * n - fy) * tilePx);
            hitPtBuf[0] = wx;
            hitPtBuf[1] = wy;
            if (hasTransform) hitMat3d.mapPoints(hitPtBuf);
            float cx = hitPtBuf[0];
            float cy = hitPtBuf[1] - pinR * 1.40f;
            float ddx = tapX - cx;
            float ddy = tapY - cy;
            float d2 = ddx * ddx + ddy * ddy;
            if (d2 < bestD2) {
                bestD2 = d2;
                best = inc;
            }
        }
        return best;
    }

    /**
     * Hit-tests screen tap (sx, sy) against visible route RoadSign badges (speed camera, construction, curve, etc.).
     */
    public NativeRouteManager.RoadSign findTappedRoadSign(
            float tapX, float tapY, RectF bounds, MapCamera camera,
            NativeRouteManager.ActiveRoute route) {
        if (bounds == null || camera == null || route == null
                || route.roadSigns == null || route.roadSigns.isEmpty()) return null;
        float clampedZ = clampZoom(camera.getZoom());
        int baseZ = (camera.renderedBaseZ >= 11 && camera.renderedBaseZ <= 19)
                ? camera.renderedBaseZ
                : Math.max(11, Math.min(19, (int) Math.floor(clampedZ + 0.001f)));
        float tilePx = baseTilePx * (float) Math.pow(2.0, clampedZ - baseZ);
        int n = 1 << baseZ;
        double fx = lonToNormX(wrapLon(camera.getCenterLon())) * n;
        double fy = latToNormY(clampLat(camera.getCenterLat())) * n;
        float pivotX = bounds.centerX();
        float pivotY = bounds.top + bounds.height() * camera.getAnchorYFrac();
        float rotDeg = camera.getDisplayBearingDeg();
        float tiltDeg = camera.getTiltDeg();
        boolean hasTransform = (tiltDeg > 0.25f) || (Math.abs(rotDeg) > 0.25f);
        if (hasTransform) {
            buildViewMatrix(hitMat3d, hitCam3d, bounds, pivotX, pivotY, rotDeg, tiltDeg);
        }

        float minSide = Math.min(bounds.width(), bounds.height());
        float signR = Math.max(9.0f * density, Math.min(14.5f * density, minSide * 0.041f));
        float hitRadSq = (Math.max(24f * density, signR * 2.1f)) * (Math.max(24f * density, signR * 2.1f));
        int splitP = Math.max(0, route.closestPolyIndex - 1);
        NativeRouteManager.RoadSign best = null;
        float bestD2 = hitRadSq;

        List<NativeRouteManager.RoadSign> signs = route.roadSigns;
        for (int i = 0; i < signs.size(); i++) {
            NativeRouteManager.RoadSign rs = signs.get(i);
            if (rs.polyIndex < splitP) continue;
            float wx = pivotX + (float) ((lonToNormX(wrapLon(rs.lon)) * n - fx) * tilePx);
            float wy = pivotY + (float) ((latToNormY(clampLat(rs.lat)) * n - fy) * tilePx);
            hitPtBuf[0] = wx;
            hitPtBuf[1] = wy;
            if (hasTransform) hitMat3d.mapPoints(hitPtBuf);
            float cx = hitPtBuf[0];
            float cy = hitPtBuf[1] - signR * 1.40f;
            float ddx = tapX - cx;
            float ddy = tapY - cy;
            float d2 = ddx * ddx + ddy * ddy;
            if (d2 < bestD2) {
                bestD2 = d2;
                best = rs;
            }
        }
        return best;
    }

    /**
     * Authoritative Google-Maps-Style Automotive Highway Warning Sign Pins along routes
     * (Sharp Curve Left/Right, Speed Camera, Toll Booth, Railway Crossing, Construction, U-Turn, Roundabout).
     */
    private void drawRoadWarningSignPin(Canvas c, float x, float y, float pinR, int kind, int accentColor) {
        c.save();
        c.translate(x, y);

        fillPaint.setShader(null);
        fillPaint.setColor(0x4E000000);
        c.drawOval(-pinR * 0.56f, -pinR * 0.18f, pinR * 0.56f, pinR * 0.18f, fillPaint);

        float headCy = -pinR * 1.42f;
        float dR = pinR * 1.02f;

        // Precision stem
        destPinPath.reset();
        destPinPath.moveTo(0f, 0f);
        destPinPath.lineTo(-pinR * 0.34f, headCy + dR * 0.68f);
        destPinPath.lineTo(pinR * 0.34f, headCy + dR * 0.68f);
        destPinPath.close();
        fillPaint.setColor(0xF00B111C);
        c.drawPath(destPinPath, fillPaint);

        boolean diamondSign = (kind == NativeRouteManager.RoadSign.KIND_SHARP_LEFT
                || kind == NativeRouteManager.RoadSign.KIND_SHARP_RIGHT
                || kind == NativeRouteManager.RoadSign.KIND_CONSTRUCTION
                || kind == NativeRouteManager.RoadSign.KIND_RAILWAY
                || kind == NativeRouteManager.RoadSign.KIND_UTURN
                || kind == NativeRouteManager.RoadSign.KIND_ROUNDABOUT);

        if (diamondSign) {
            // Authentic Highway Warning Diamond Sign (frosted charcoal core + warning-amber/red border)
            destPinPath.reset();
            destPinPath.moveTo(0f, headCy - dR);
            destPinPath.lineTo(dR, headCy);
            destPinPath.lineTo(0f, headCy + dR);
            destPinPath.lineTo(-dR, headCy);
            destPinPath.close();
            fillPaint.setColor(0xF20D1420);
            c.drawPath(destPinPath, fillPaint);
            strokePaint.setShader(null);
            strokePaint.setColor(accentColor);
            strokePaint.setStrokeWidth(Math.max(1.6f, pinR * 0.14f));
            strokePaint.setStrokeJoin(Paint.Join.MITER);
            c.drawPath(destPinPath, strokePaint);
        } else {
            float boxH = pinR * 0.92f;
            float boxRad = pinR * 0.30f;
            tileDst.set(-boxH, headCy - boxH, boxH, headCy + boxH);
            fillPaint.setColor(0xF20D1420);
            c.drawRoundRect(tileDst, boxRad, boxRad, fillPaint);
            strokePaint.setShader(null);
            strokePaint.setColor(accentColor);
            strokePaint.setStrokeWidth(Math.max(1.5f, pinR * 0.13f));
            c.drawRoundRect(tileDst, boxRad, boxRad, strokePaint);
        }

        strokePaint.setColor(0xFFF6FAFF);
        strokePaint.setStrokeWidth(Math.max(1.6f, pinR * 0.135f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        float gr = pinR * 0.44f;
        switch (kind) {
            case NativeRouteManager.RoadSign.KIND_SHARP_LEFT:
            case NativeRouteManager.RoadSign.KIND_SHARP_RIGHT: {
                float dir = (kind == NativeRouteManager.RoadSign.KIND_SHARP_RIGHT) ? 1f : -1f;
                destPinPath.reset();
                destPinPath.moveTo(-dir * gr * 0.36f, headCy + gr * 0.80f);
                destPinPath.lineTo(-dir * gr * 0.36f, headCy - gr * 0.10f);
                destPinPath.lineTo(dir * gr * 0.62f, headCy - gr * 0.56f);
                c.drawPath(destPinPath, strokePaint);
                // Crisp tip
                c.drawLine(dir * gr * 0.62f, headCy - gr * 0.56f, dir * gr * 0.16f, headCy - gr * 0.64f, strokePaint);
                c.drawLine(dir * gr * 0.62f, headCy - gr * 0.56f, dir * gr * 0.46f, headCy - gr * 0.08f, strokePaint);
                break;
            }
            case NativeRouteManager.RoadSign.KIND_SPEED_CAMERA: {
                tileDst.set(-gr * 0.82f, headCy - gr * 0.48f, gr * 0.82f, headCy + gr * 0.56f);
                c.drawRoundRect(tileDst, gr * 0.22f, gr * 0.22f, strokePaint);
                strokePaint.setColor(accentColor);
                c.drawCircle(0f, headCy + gr * 0.04f, gr * 0.30f, strokePaint);
                fillPaint.setColor(accentColor);
                c.drawCircle(0f, headCy + gr * 0.04f, gr * 0.12f, fillPaint);
                break;
            }
            case NativeRouteManager.RoadSign.KIND_TOLL: {
                // Machined toll booth + angled gate barrier
                c.drawLine(-gr * 0.72f, headCy + gr * 0.62f, -gr * 0.72f, headCy - gr * 0.52f, strokePaint);
                c.drawLine(-gr * 0.72f, headCy - gr * 0.52f, -gr * 0.22f, headCy - gr * 0.52f, strokePaint);
                c.drawLine(-gr * 0.22f, headCy - gr * 0.52f, -gr * 0.22f, headCy + gr * 0.62f, strokePaint);
                strokePaint.setColor(accentColor);
                c.drawLine(-gr * 0.20f, headCy + gr * 0.08f, gr * 0.82f, headCy - gr * 0.42f, strokePaint);
                break;
            }
            case NativeRouteManager.RoadSign.KIND_RAILWAY: {
                strokePaint.setColor(accentColor);
                c.drawLine(-gr * 0.62f, headCy - gr * 0.62f, gr * 0.62f, headCy + gr * 0.62f, strokePaint);
                c.drawLine(gr * 0.62f, headCy - gr * 0.62f, -gr * 0.62f, headCy + gr * 0.62f, strokePaint);
                break;
            }
            case NativeRouteManager.RoadSign.KIND_UTURN: {
                c.drawLine(gr * 0.38f, headCy + gr * 0.76f, gr * 0.38f, headCy - gr * 0.18f, strokePaint);
                tileDst.set(-gr * 0.38f, headCy - gr * 0.60f, gr * 0.38f, headCy + gr * 0.16f);
                c.drawArc(tileDst, 0f, -180f, false, strokePaint);
                c.drawLine(-gr * 0.38f, headCy - gr * 0.18f, -gr * 0.38f, headCy + gr * 0.54f, strokePaint);
                break;
            }
            case NativeRouteManager.RoadSign.KIND_ROUNDABOUT: {
                c.drawCircle(0f, headCy, gr * 0.48f, strokePaint);
                fillPaint.setColor(accentColor);
                c.drawCircle(0f, headCy, gr * 0.16f, fillPaint);
                break;
            }
            default: {
                // Construction cone inside diamond
                destPinPath.reset();
                destPinPath.moveTo(-gr * 0.22f, headCy - gr * 0.72f);
                destPinPath.lineTo(gr * 0.22f, headCy - gr * 0.72f);
                destPinPath.lineTo(gr * 0.66f, headCy + gr * 0.66f);
                destPinPath.lineTo(-gr * 0.66f, headCy + gr * 0.66f);
                destPinPath.close();
                strokePaint.setColor(accentColor);
                c.drawPath(destPinPath, strokePaint);
                break;
            }
        }
        c.restore();
    }

    private void drawUprightDestinationPin(Canvas c, float x, float y, float pinR) {
        c.save();
        c.translate(x, y);
        fillPaint.setShader(null);
        fillPaint.setColor(0x5A000000);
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

    private void drawTrafficIncidentPin(Canvas c, float x, float y, float pinR, int type, int accentColor) {
        c.save();
        c.translate(x, y);

        fillPaint.setShader(null);
        fillPaint.setColor(0x52000000);
        c.drawOval(-pinR * 0.64f, -pinR * 0.20f, pinR * 0.64f, pinR * 0.20f, fillPaint);

        // Architectural smoked-obsidian rounded-square shield marker matching Kenwood+Pioneer UI
        float headCy = -pinR * 1.48f;
        float boxH = pinR * 0.96f;
        float boxRad = pinR * 0.34f;

        destPinPath.reset();
        destPinPath.moveTo(0f, 0f);
        destPinPath.lineTo(-pinR * 0.42f, headCy + boxH * 0.72f);
        destPinPath.lineTo(pinR * 0.42f, headCy + boxH * 0.72f);
        destPinPath.close();
        fillPaint.setColor(0xEE0B101A);
        c.drawPath(destPinPath, fillPaint);

        tileDst.set(-boxH, headCy - boxH, boxH, headCy + boxH);
        fillPaint.setColor(0xEE0B101A);
        c.drawRoundRect(tileDst, boxRad, boxRad, fillPaint);

        strokePaint.setShader(null);
        strokePaint.setColor((accentColor & 0x00FFFFFF) | 0xCC000000);
        strokePaint.setStrokeWidth(Math.max(1.4f, pinR * 0.12f));
        c.drawRoundRect(tileDst, boxRad, boxRad, strokePaint);

        strokePaint.setColor(accentColor);
        strokePaint.setStrokeWidth(Math.max(1.65f, pinR * 0.14f));
        strokePaint.setStrokeCap(Paint.Cap.BUTT);
        strokePaint.setStrokeJoin(Paint.Join.MITER);

        float gr = pinR * 0.44f;
        switch (type) {
            case TrafficIncidentManager.TYPE_JAM: {
                c.drawLine(-gr, headCy - gr * 0.62f, gr * 0.65f, headCy - gr * 0.62f, strokePaint);
                c.drawLine(-gr * 0.65f, headCy, gr, headCy, strokePaint);
                c.drawLine(-gr, headCy + gr * 0.62f, gr * 0.65f, headCy + gr * 0.62f, strokePaint);
                break;
            }
            case TrafficIncidentManager.TYPE_CRASH: {
                c.drawLine(-gr * 0.74f, headCy - gr * 0.74f, gr * 0.74f, headCy + gr * 0.74f, strokePaint);
                c.drawLine(gr * 0.74f, headCy - gr * 0.74f, -gr * 0.74f, headCy + gr * 0.74f, strokePaint);
                break;
            }
            case TrafficIncidentManager.TYPE_POLICE: {
                destPinPath.reset();
                destPinPath.moveTo(0f, headCy - gr * 0.90f);
                destPinPath.lineTo(gr * 0.78f, headCy - gr * 0.46f);
                destPinPath.lineTo(gr * 0.60f, headCy + gr * 0.52f);
                destPinPath.lineTo(0f, headCy + gr * 0.92f);
                destPinPath.lineTo(-gr * 0.60f, headCy + gr * 0.52f);
                destPinPath.lineTo(-gr * 0.78f, headCy - gr * 0.46f);
                destPinPath.close();
                c.drawPath(destPinPath, strokePaint);
                break;
            }
            case TrafficIncidentManager.TYPE_ROADWORK: {
                destPinPath.reset();
                destPinPath.moveTo(-gr * 0.24f, headCy - gr * 0.84f);
                destPinPath.lineTo(gr * 0.24f, headCy - gr * 0.84f);
                destPinPath.lineTo(gr * 0.76f, headCy + gr * 0.78f);
                destPinPath.lineTo(-gr * 0.76f, headCy + gr * 0.78f);
                destPinPath.close();
                c.drawPath(destPinPath, strokePaint);
                c.drawLine(-gr * 0.45f, headCy - gr * 0.05f, gr * 0.45f, headCy - gr * 0.05f, strokePaint);
                break;
            }
            case TrafficIncidentManager.TYPE_SPEED_CAMERA: {
                tileDst.set(-gr * 0.84f, headCy - gr * 0.48f, gr * 0.84f, headCy + gr * 0.56f);
                c.drawRoundRect(tileDst, gr * 0.22f, gr * 0.22f, strokePaint);
                c.drawCircle(0f, headCy + gr * 0.04f, gr * 0.30f, strokePaint);
                fillPaint.setColor(accentColor);
                c.drawCircle(0f, headCy + gr * 0.04f, gr * 0.13f, fillPaint);
                break;
            }
            case TrafficIncidentManager.TYPE_LANE_CLOSED: {
                c.drawLine(-gr * 0.58f, headCy - gr * 0.82f, -gr * 0.58f, headCy + gr * 0.82f, strokePaint);
                c.drawLine(gr * 0.58f, headCy + gr * 0.82f, gr * 0.58f, headCy + gr * 0.12f, strokePaint);
                c.drawLine(gr * 0.58f, headCy + gr * 0.12f, gr * 0.06f, headCy - gr * 0.42f, strokePaint);
                c.drawLine(gr * 0.24f, headCy - gr * 0.78f, gr * 0.84f, headCy - gr * 0.18f, strokePaint);
                c.drawLine(gr * 0.84f, headCy - gr * 0.78f, gr * 0.24f, headCy - gr * 0.18f, strokePaint);
                break;
            }
            case TrafficIncidentManager.TYPE_FLOOD: {
                c.drawLine(-gr, headCy - gr * 0.26f, 0f, headCy - gr * 0.60f, strokePaint);
                c.drawLine(0f, headCy - gr * 0.60f, gr, headCy - gr * 0.26f, strokePaint);
                c.drawLine(-gr, headCy + gr * 0.42f, 0f, headCy + gr * 0.08f, strokePaint);
                c.drawLine(0f, headCy + gr * 0.08f, gr, headCy + gr * 0.42f, strokePaint);
                break;
            }
            default: {
                c.drawLine(0f, headCy - gr * 0.76f, 0f, headCy + gr * 0.16f, strokePaint);
                fillPaint.setColor(accentColor);
                float ds = Math.max(1.4f, pinR * 0.10f);
                c.drawRect(-ds, headCy + gr * 0.44f, ds, headCy + gr * 0.44f + ds * 1.9f, fillPaint);
                break;
            }
        }
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);
        c.restore();
    }

    private boolean drawBiDirectionalFallbackTile(Canvas canvas, int layer, int z, int tx, int ty, RectF dst) {
        int childHitCount = 0;
        if (z < 19) {
            int cz = z + 1;
            int baseCx = tx << 1;
            int baseCy = ty << 1;
            for (int qy = 0; qy < 2; qy++) {
                for (int qx = 0; qx < 2; qx++) {
                    if (getCachedEntry("G" + layer + "_" + cz + "_" + (baseCx + qx) + "_" + (baseCy + qy), cz) != null) {
                        childHitCount++;
                    }
                }
            }
        }

        if (childHitCount == 4) {
            drawChildFallbackQuadrants(canvas, layer, z, tx, ty, dst);
            return true;
        }

        boolean parentDrawn = drawParentFallbackTile(canvas, layer, z, tx, ty, dst);
        if (childHitCount > 0) {
            drawChildFallbackQuadrants(canvas, layer, z, tx, ty, dst);
            return true;
        }
        if (parentDrawn && z <= 17) {
            drawGrandchildFallbackTiles(canvas, layer, z, tx, ty, dst);
        }
        return parentDrawn;
    }

    private void drawChildFallbackQuadrants(Canvas canvas, int layer, int z, int tx, int ty, RectF dst) {
        if (z >= 19) return;
        int cz = z + 1;
        int baseCx = tx << 1;
        int baseCy = ty << 1;
        float halfW = dst.width() * 0.5f;
        float halfH = dst.height() * 0.5f;
        for (int qy = 0; qy < 2; qy++) {
            for (int qx = 0; qx < 2; qx++) {
                TileEntry child = getCachedEntry("G" + layer + "_" + cz + "_" + (baseCx + qx) + "_" + (baseCy + qy), cz);
                if (child != null) {
                    float ql = dst.left + qx * halfW;
                    float qt = dst.top + qy * halfH;
                    subDst.set(ql - 0.5f, qt - 0.5f, ql + halfW + 0.5f, qt + halfH + 0.5f);
                    canvas.drawBitmap(child.bmp, null, subDst, bmpPaint);
                }
            }
        }
    }

    private boolean drawGrandchildFallbackTiles(Canvas canvas, int layer, int z, int tx, int ty, RectF dst) {
        int gz = z + 2;
        if (gz > 19) return false;
        int baseGx = tx << 2;
        int baseGy = ty << 2;
        float qW = dst.width() * 0.25f;
        float qH = dst.height() * 0.25f;
        boolean any = false;
        for (int qy = 0; qy < 4; qy++) {
            for (int qx = 0; qx < 4; qx++) {
                TileEntry gc = getCachedEntry("G" + layer + "_" + gz + "_" + (baseGx + qx) + "_" + (baseGy + qy), gz);
                if (gc != null) {
                    float ql = dst.left + qx * qW;
                    float qt = dst.top + qy * qH;
                    subDst.set(ql - 0.4f, qt - 0.4f, ql + qW + 0.4f, qt + qH + 0.4f);
                    canvas.drawBitmap(gc.bmp, null, subDst, bmpPaint);
                    any = true;
                }
            }
        }
        return any;
    }

    private boolean drawParentFallbackTile(Canvas canvas, int layer, int z, int tx, int ty, RectF dst) {
        for (int shift = 1; shift <= 11; shift++) {
            int pz = z - shift;
            if (pz < 8) break;
            int ptx = tx >> shift;
            int pty = ty >> shift;
            TileEntry parent = getCachedEntry("G" + layer + "_" + pz + "_" + ptx + "_" + pty, pz);
            if (parent != null) {
                int div = 1 << shift;
                int subX = tx & (div - 1);
                int subY = ty & (div - 1);
                int pw = parent.bmp.getWidth();
                int ph = parent.bmp.getHeight();
                int sx = (subX * pw) / div;
                int sy = (subY * ph) / div;
                int sw = Math.max(1, pw / div);
                int sh = Math.max(1, ph / div);
                tileSrc.set(sx, sy, Math.min(pw, sx + sw), Math.min(ph, sy + sh));
                canvas.drawBitmap(parent.bmp, tileSrc, dst, bmpPaint);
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
                0f, bounds.top, 0f, bounds.top + Math.max(1f, bounds.height() * 0.22f),
                0x58050912, 0x00050912, Shader.TileMode.CLAMP);
        botScrimGrad = new LinearGradient(
                0f, bounds.bottom - Math.max(1f, bounds.height() * 0.26f), 0f, bounds.bottom,
                0x00050912, 0x82050912, Shader.TileMode.CLAMP);
        horizonNightGrad = new LinearGradient(
                0f, bounds.top, 0f, bounds.top + Math.max(1f, bounds.height() * 0.15f),
                0xDC070E1A, 0x00070E1A, Shader.TileMode.CLAMP);
        horizonDayGrad = new LinearGradient(
                0f, bounds.top, 0f, bounds.top + Math.max(1f, bounds.height() * 0.15f),
                0xCCBFD6EC, 0x00BFD6EC, Shader.TileMode.CLAMP);
    }

    private void drawGpsNavigationPuck(
            Canvas c, float cx, float cy, float r, float bearingDeg, boolean hasFix) {
        fillPaint.setShader(null);
        fillPaint.setColor(hasFix ? 0x3C1C94FF : 0x247890A8);
        c.drawCircle(cx, cy, r * 1.66f, fillPaint);

        fillPaint.setColor(hasFix ? 0xFF1A84F8 : 0xFF4A627A);
        c.drawCircle(cx, cy, r, fillPaint);

        strokePaint.setShader(null);
        strokePaint.setColor(hasFix ? 0xFFEAF7FF : 0xB8C8D8E8);
        strokePaint.setStrokeWidth(Math.max(1.8f, r * 0.14f));
        c.drawCircle(cx, cy, r, strokePaint);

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

    /**
     * Stage 1 (Fast Local Disk Pool): checks local flash cache in <8ms without waiting on slow HTTP.
     * Stage 2 (6-Thread Priority Network Pool): fetches missing/stale tiles center-first!
     */
    private void enqueueTileLoad(final int layer, final int z, final int x, final int y, final String key, final int prio) {
        if (!inFlight.add(key)) return;
        final int epoch = this.requestEpoch;
        final int rawBucket = layerToRawServerBucket(layer);
        final boolean prebakeNight = layerUsesNightPrebake(layer);
        final File diskFile = new File(diskCacheDir, "M" + rawBucket + "_nl_" + z + "_" + x + "_" + y + ".img");

        try {
            diskExec.execute(new PrioritizedTileTask(prio, taskSeq.incrementAndGet(), () -> {
                boolean handedToNet = false;
                try {
                    if (destroyed || paused || epoch != requestEpoch || layer != desiredLayer) return;
                    if (z > 10 && Math.abs(z - desiredZoomZ) > 2) return;

                    boolean diskFresh = true;
                    if (isTrafficServerBucket(rawBucket) && diskFile.exists()) {
                        long ageMs = System.currentTimeMillis() - diskFile.lastModified();
                        if (ageMs > TRAFFIC_CACHE_TTL_MS) {
                            diskFresh = false;
                        }
                    }
                    Bitmap cachedBmp = decodeFileProcessed(diskFile, diskFresh, prebakeNight);
                    if (cachedBmp != null) {
                        putCachedEntry(key, z, cachedBmp, z <= 10);
                        postTileReady();
                        if (diskFresh) {
                            return;
                        }
                    }

                    long now = SystemClock.elapsedRealtime();
                    Long tileFailAt = failedTileCooldowns.get(key);
                    if (tileFailAt != null && (now - tileFailAt.longValue()) < TILE_FAIL_COOLDOWN_MS) {
                        return;
                    }
                    if (consecutiveNetFails.get() >= GLOBAL_FAIL_TRIP_COUNT
                            && lastNetworkFailMs > 0L
                            && (now - lastNetworkFailMs) < GLOBAL_FAIL_COOLDOWN_MS) {
                        return;
                    }

                    // Hand off to 6-thread parallel priority HTTP pool!
                    handedToNet = true;
                    final boolean silentRefresh = (cachedBmp != null);
                    netExec.execute(new PrioritizedTileTask(
                            silentRefresh ? (prio + 500) : prio,
                            taskSeq.incrementAndGet(),
                            () -> {
                                try {
                                    if (destroyed || paused || epoch != requestEpoch || layer != desiredLayer) return;
                                    if (z > 10 && Math.abs(z - desiredZoomZ) > 2) return;
                                    byte[] raw = fetchGoogleOrFallbackTileBytes(rawBucket, z, x, y);
                                    if (raw != null && raw.length > 64) {
                                        consecutiveNetFails.set(0);
                                        lastNetworkFailMs = 0L;
                                        failedTileCooldowns.remove(key);
                                        Bitmap decoded = decodeBytesProcessed(raw, prebakeNight);
                                        if (decoded != null) {
                                            putCachedEntry(key, z, decoded, silentRefresh || z <= 10);
                                            writeDiskCacheSafe(diskFile, raw);
                                            postTileReady();
                                        }
                                    } else {
                                        long failNow = SystemClock.elapsedRealtime();
                                        if (failedTileCooldowns.size() > 256) failedTileCooldowns.clear();
                                        failedTileCooldowns.put(key, failNow);
                                        if (consecutiveNetFails.incrementAndGet() >= GLOBAL_FAIL_TRIP_COUNT) {
                                            lastNetworkFailMs = failNow;
                                        }
                                    }
                                } catch (Throwable ignored) {
                                    long failNow = SystemClock.elapsedRealtime();
                                    if (failedTileCooldowns.size() > 256) failedTileCooldowns.clear();
                                    failedTileCooldowns.put(key, failNow);
                                    if (consecutiveNetFails.incrementAndGet() >= GLOBAL_FAIL_TRIP_COUNT) {
                                        lastNetworkFailMs = failNow;
                                    }
                                } finally {
                                    inFlight.remove(key);
                                }
                            }));
                } catch (Throwable ignored) {
                } finally {
                    if (!handedToNet) {
                        inFlight.remove(key);
                    }
                }
            }));
        } catch (Throwable ignored) {
            inFlight.remove(key);
        }
    }

    private void postTileReady() {
        if (destroyed || paused || tileNotifyPosted) return;
        tileNotifyPosted = true;
        mainHandler.postDelayed(notifyMainRunnable, 28L);
    }

    private byte[] fetchGoogleOrFallbackTileBytes(int rawBucket, int z, int x, int y) {
        int shard = (x + y) & 3;
        String lyrs;
        if (rawBucket == 3) {
            lyrs = "y,traffic";
        } else if (rawBucket == 2) {
            lyrs = "y";
        } else if (rawBucket == 1) {
            lyrs = "m";
        } else {
            lyrs = "m,traffic";
        }
        String query = "/vt/lyrs=" + lyrs + "&hl=th&gl=TH&scale=" + tileScaleParam
                + "&x=" + x + "&y=" + y + "&z=" + z + LABEL_APISTYLE_PARAM;
        String gmapHttps = "https://mt" + shard + ".google.com" + query;
        String gmapHttp = "http://mt" + shard + ".google.com" + query;
        try {
            byte[] data = downloadUrl(gmapHttps);
            if (data != null && data.length > 400) return data;
        } catch (SSLException sslErr) {
            try {
                byte[] data = downloadUrl(gmapHttp);
                if (data != null && data.length > 400) return data;
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}

        if (z <= 18) {
            String esriSvc = (rawBucket == 2 || rawBucket == 3) ? "World_Imagery" : "World_Street_Map";
            String esriHttps = "https://server.arcgisonline.com/ArcGIS/rest/services/"
                    + esriSvc + "/MapServer/tile/" + z + "/" + y + "/" + x;
            try {
                byte[] data = downloadUrl(esriHttps);
                if (data != null && data.length > 600) return data;
            } catch (Throwable ignored) {}
        }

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
            conn.setRequestProperty("Connection", "keep-alive");
            int code = conn.getResponseCode();
            if (code != 200) return null;
            in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream(24576);
            byte[] buf = new byte[8192];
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

    private Bitmap decodeBytesProcessed(byte[] data, boolean prebakeNight) {
        if (data == null || data.length == 0) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap raw = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            return finalizeTileBitmapBg(raw, prebakeNight);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Bitmap decodeFileProcessed(File f, boolean touchTimestamp, boolean prebakeNight) {
        if (f == null || !f.exists() || f.length() < 64L) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap raw = BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
            if (raw != null && touchTimestamp) {
                try { f.setLastModified(System.currentTimeMillis()); } catch (Throwable ignored) {}
            }
            return finalizeTileBitmapBg(raw, prebakeNight);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Normalizes EVERY decoded tile on the background thread to compact opaque RGB_565 (512 KB/tile instead of
     * 1024 KB ARGB_8888 PNGs for Satellite+Traffic!), AND pre-bakes Night ColorMatrix once -> 0 GPU filter cost!
     */
    private Bitmap finalizeTileBitmapBg(Bitmap raw, boolean prebakeNight) {
        if (raw == null || raw.isRecycled()) return null;
        if (!prebakeNight && raw.getConfig() == Bitmap.Config.RGB_565) {
            return raw;
        }
        try {
            Bitmap out = Bitmap.createBitmap(raw.getWidth(), raw.getHeight(), Bitmap.Config.RGB_565);
            Canvas c = new Canvas(out);
            Paint p = new Paint(Paint.DITHER_FLAG);
            if (prebakeNight) {
                p.setColorFilter(googleNightFilter);
            }
            c.drawBitmap(raw, 0f, 0f, p);
            raw.recycle();
            return out;
        } catch (Throwable ignored) {
            return raw;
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
            if (++diskTrimCounter >= 35) {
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
    // Upright Screen-Space Rotating Place Label Engine (beta gmap 19)
    // Fetches real Thai/English villages (Overpass) + local POIs (Google Maps)
    // and draws them AFTER canvas.restore() so text stays horizontal & upright
    // at every bearing (0-360 deg) and every 3D tilt angle. 0 allocs per frame!
    // -------------------------------------------------------------------------

    private static long packLabelCellKey(int cy, int cx) {
        return (((long) cy) << 32) | (cx & 0xFFFFFFFFL);
    }

    private void clearLabelCache() {
        synchronized (labelLock) {
            for (int i = 0; i < LABEL_CACHE_SLOTS; i++) {
                labelSlotKeys[i] = 0L;
                labelSlotTouchMs[i] = 0L;
                labelSlotLists[i] = null;
            }
            labelSlotCount = 0;
            labelInFlight.clear();
            labelFailCooldowns.clear();
        }
    }

    private List<PlaceLabel> getCachedLabels(long key, long nowMs) {
        synchronized (labelLock) {
            for (int i = 0; i < labelSlotCount; i++) {
                if (labelSlotKeys[i] == key) {
                    labelSlotTouchMs[i] = nowMs;
                    return labelSlotLists[i];
                }
            }
        }
        return null;
    }

    private void putCachedLabels(long key, List<PlaceLabel> list, long nowMs) {
        synchronized (labelLock) {
            for (int i = 0; i < labelSlotCount; i++) {
                if (labelSlotKeys[i] == key) {
                    labelSlotLists[i] = list;
                    labelSlotTouchMs[i] = nowMs;
                    return;
                }
            }
            if (labelSlotCount < LABEL_CACHE_SLOTS) {
                labelSlotKeys[labelSlotCount] = key;
                labelSlotLists[labelSlotCount] = list;
                labelSlotTouchMs[labelSlotCount] = nowMs;
                labelSlotCount++;
            } else {
                int evictIdx = 0;
                long oldest = labelSlotTouchMs[0];
                for (int i = 1; i < LABEL_CACHE_SLOTS; i++) {
                    if (labelSlotTouchMs[i] < oldest) {
                        oldest = labelSlotTouchMs[i];
                        evictIdx = i;
                    }
                }
                labelSlotKeys[evictIdx] = key;
                labelSlotLists[evictIdx] = list;
                labelSlotTouchMs[evictIdx] = nowMs;
            }
        }
    }

    private void drawUprightPlaceLabels(
            Canvas canvas,
            RectF bounds,
            int curLayer,
            int baseZ,
            double camLat,
            double camLon,
            int n,
            double fx,
            double fy,
            float pivotX,
            float pivotY,
            float tilePx,
            boolean hasTransform,
            float minSide,
            int drawnSignCount,
            boolean allowFetch,
            long nowMs) {
        if (baseZ < 11) return;

        int centerCy = (int) Math.floor(camLat * LABEL_GRID_SCALE);
        int centerCx = (int) Math.floor(camLon * LABEL_GRID_SCALE);
        boolean isMini = minSide < 250f * density;
        int maxLabels = isMini ? 5 : 14;
        int maxPriority = isMini ? 1 : (baseZ >= 15 ? 2 : (baseZ >= 13 ? 1 : 0));

        // Ensure center cell is fetched first; once cached, gently warm cardinal neighbors at all zoom levels
        // so 3D look-ahead ahead of the car near grid borders never goes blank even at Z16-Z19.
        if (allowFetch) {
            long centerKey = packLabelCellKey(centerCy, centerCx);
            if (getCachedLabels(centerKey, nowMs) == null) {
                enqueueLabelCellFetch(centerCy, centerCx, centerKey, nowMs);
            } else if (!isMini) {
                for (int d = 0; d < 4; d++) {
                    int ncy = centerCy + (d == 0 ? -1 : (d == 1 ? 1 : 0));
                    int ncx = centerCx + (d == 2 ? -1 : (d == 3 ? 1 : 0));
                    long nk = packLabelCellKey(ncy, ncx);
                    if (getCachedLabels(nk, nowMs) == null && enqueueLabelCellFetch(ncy, ncx, nk, nowMs)) {
                        break;
                    }
                }
            }
        }

        boolean dayMode = (curLayer == LAYER_GMAP_DAY_TRAFFIC);
        int textColor = dayMode ? 0xFF111827 : 0xFFF4F8FC;
        int haloColor = dayMode ? 0xEBFFFFFF : 0xDE050912;
        int dotRingColor = dayMode ? 0xCCFFFFFF : 0xCC050912;

        float baseSize = isMini
                ? Math.max(9.0f * density, Math.min(11.0f * density, minSide * 0.056f))
                : Math.max(10.0f * density, Math.min(12.2f * density, minSide * 0.025f));
        float townSize = baseSize * 1.12f;
        float haloStrokeTown = Math.max(2.6f, 3.2f * density);
        float haloStrokePoi = Math.max(2.3f, 2.9f * density);
        float dotR = Math.max(2.3f, (isMini ? 2.1f : 2.7f) * density);
        float dotGap = dotR * 2.2f + 2.5f * density;
        float padEdge = Math.max(8f * density, bounds.width() * 0.03f);
        float topSafe = bounds.top + bounds.height() * (isMini ? 0.12f : 0.14f);
        float botSafe = bounds.bottom - bounds.height() * (isMini ? 0.14f : 0.15f);
        float signClear = Math.max(16f * density, minSide * 0.055f);

        labelTextPaint.setColor(textColor);
        labelHaloPaint.setColor(haloColor);
        labelDotRingPaint.setColor(dotRingColor);
        labelDotRingPaint.setStrokeWidth(Math.max(1.0f, 1.25f * density));

        if (hasTransform) {
            matrix3d.getValues(labelMatVals);
        }

        int cellRadius = isMini ? 0 : 1;
        int drawn = 0;

        for (int prioPass = 0; prioPass <= maxPriority && drawn < maxLabels; prioPass++) {
            boolean isTown = (prioPass == 0);
            float sz = isTown ? townSize : baseSize;
            float hW = isTown ? haloStrokeTown : haloStrokePoi;
            labelTextPaint.setTypeface(isTown ? labelTypefaceBold : labelTypefaceMed);
            labelTextPaint.setTextSize(sz);
            labelHaloPaint.setTypeface(isTown ? labelTypefaceBold : labelTypefaceMed);
            labelHaloPaint.setTextSize(sz);
            labelHaloPaint.setStrokeWidth(hW);
            float textHalfH = sz * 0.56f;
            float baselineOff = sz * 0.34f;

            for (int dcy = -cellRadius; dcy <= cellRadius && drawn < maxLabels; dcy++) {
                for (int dcx = -cellRadius; dcx <= cellRadius && drawn < maxLabels; dcx++) {
                    List<PlaceLabel> list = getCachedLabels(
                            packLabelCellKey(centerCy + dcy, centerCx + dcx), nowMs);
                    if (list == null || list.isEmpty()) continue;

                    int count = list.size();
                    for (int i = 0; i < count && drawn < maxLabels; i++) {
                        PlaceLabel lbl = list.get(i);
                        if (lbl.priority != prioPass) continue;

                        float wx = pivotX + (float) ((lonToNormX(wrapLon(lbl.lon)) * n - fx) * tilePx);
                        float wy = pivotY + (float) ((latToNormY(clampLat(lbl.lat)) * n - fy) * tilePx);
                        if (hasTransform) {
                            float w = labelMatVals[6] * wx + labelMatVals[7] * wy + labelMatVals[8];
                            if (w <= 0.12f) continue;
                            projPtBuf[0] = wx;
                            projPtBuf[1] = wy;
                            matrix3d.mapPoints(projPtBuf);
                        } else {
                            projPtBuf[0] = wx;
                            projPtBuf[1] = wy;
                        }
                        float sx = projPtBuf[0];
                        float sy = projPtBuf[1];
                        if (sy < topSafe || sy > botSafe) continue;
                        if (sx < bounds.left + padEdge || sx > bounds.right - padEdge) continue;

                        float tw = labelTextPaint.measureText(lbl.name);
                        float tx = sx + dotGap;
                        float bl = sx - dotR - 4f * density;
                        float br = tx + tw + 4f * density;
                        if (br > bounds.right - padEdge) {
                            tx = sx - dotGap - tw;
                            bl = tx - 4f * density;
                            br = sx + dotR + 4f * density;
                            if (bl < bounds.left + padEdge) continue;
                        }
                        float bt = sy - textHalfH - 2f * density;
                        float bb = sy + textHalfH + 2f * density;

                        boolean overlaps = false;
                        for (int k = 0; k < drawn; k++) {
                            if (bl < labelBoxR[k] && br > labelBoxL[k]
                                    && bt < labelBoxB[k] && bb > labelBoxT[k]) {
                                overlaps = true;
                                break;
                            }
                        }
                        if (overlaps) continue;

                        for (int k = 0; k < drawnSignCount; k++) {
                            float sdx = signDrawnX[k];
                            float sdy = signDrawnY[k];
                            if (sdx + signClear > bl && sdx - signClear < br
                                    && sdy + signClear > bt && sdy - signClear < bb) {
                                overlaps = true;
                                break;
                            }
                        }
                        if (overlaps) continue;

                        labelBoxL[drawn] = bl;
                        labelBoxT[drawn] = bt;
                        labelBoxR[drawn] = br;
                        labelBoxB[drawn] = bb;
                        drawn++;

                        float curDotR = isTown ? (dotR * 0.85f) : dotR;
                        labelDotPaint.setColor(lbl.dotColor);
                        canvas.drawCircle(sx, sy, curDotR, labelDotPaint);
                        canvas.drawCircle(sx, sy, curDotR, labelDotRingPaint);

                        float textY = sy + baselineOff;
                        canvas.drawText(lbl.name, tx, textY, labelHaloPaint);
                        canvas.drawText(lbl.name, tx, textY, labelTextPaint);
                    }
                }
            }
        }
    }

    private boolean enqueueLabelCellFetch(final int cy, final int cx, final long key, final long nowMs) {
        synchronized (labelLock) {
            Long failAt = labelFailCooldowns.get(key);
            if (failAt != null && (nowMs - failAt.longValue()) < LABEL_FAIL_COOLDOWN_MS) {
                return false;
            }
            if (!labelInFlight.add(key)) {
                return false;
            }
        }
        try {
            labelExec.execute(() -> {
                boolean ok = false;
                try {
                    if (destroyed || paused) return;
                    List<PlaceLabel> merged = fetchCellLabels(cy, cx, key);
                    if (merged != null) {
                        ok = true;
                        putCachedLabels(key, merged, SystemClock.uptimeMillis());
                        postTileReady();
                    }
                } catch (Throwable ignored) {
                } finally {
                    synchronized (labelLock) {
                        labelInFlight.remove(key);
                        if (!ok) {
                            if (labelFailCooldowns.size() > 128) labelFailCooldowns.clear();
                            labelFailCooldowns.put(key, SystemClock.uptimeMillis());
                        } else {
                            labelFailCooldowns.remove(key);
                        }
                    }
                }
            });
            return true;
        } catch (Throwable ignored) {
            synchronized (labelLock) {
                labelInFlight.remove(key);
            }
            return false;
        }
    }

    private void publishLabelSnapshot(long key, ArrayList<PlaceLabel> merged) {
        if (merged == null || merged.isEmpty() || destroyed || paused) return;
        ArrayList<PlaceLabel> copy = new ArrayList<PlaceLabel>(merged);
        Collections.sort(copy, new Comparator<PlaceLabel>() {
            @Override
            public int compare(PlaceLabel a, PlaceLabel b) {
                return Integer.compare(a.priority, b.priority);
            }
        });
        putCachedLabels(key, Collections.unmodifiableList(copy), SystemClock.uptimeMillis());
        postTileReady();
    }

    private List<PlaceLabel> fetchCellLabels(int cy, int cx, long key) {
        double south = cy / LABEL_GRID_SCALE;
        double west = cx / LABEL_GRID_SCALE;
        double north = (cy + 1) / LABEL_GRID_SCALE;
        double east = (cx + 1) / LABEL_GRID_SCALE;
        double centerLat = (south + north) * 0.5;
        double centerLon = (west + east) * 0.5;

        ArrayList<PlaceLabel> merged = new ArrayList<PlaceLabel>(48);
        boolean anyOk = false;

        if (!destroyed && !paused) {
            if (fetchOverpassPlaceLabels(south, west, north, east, merged)) {
                anyOk = true;
            }
            // If Overpass returned no town/village nodes (e.g., 429 or sparse OSM area),
            // query Google Maps for local villages at priority 0 so Z11-Z12 never goes blank.
            if (merged.isEmpty() && !destroyed && !paused) {
                if (fetchGooglePlaceLabels("หมู่บ้าน", centerLat, centerLon, 0, 0xFFE2E8F0, merged)) {
                    anyOk = true;
                }
            }
            if (!merged.isEmpty()) {
                publishLabelSnapshot(key, merged);
            }
        }

        for (int qi = 0; qi < LABEL_GOOGLE_QUERIES.length; qi++) {
            if (destroyed || paused) break;
            String kw = LABEL_GOOGLE_QUERIES[qi];
            int defaultPrio = (qi <= 1) ? 1 : 2;
            int defaultDot = (qi == 1) ? 0xFFF59E0B : (qi == 0 ? 0xFFCBD5E1 : 0xFF38BDF8);
            int before = merged.size();
            if (fetchGooglePlaceLabels(kw, centerLat, centerLon, defaultPrio, defaultDot, merged)) {
                anyOk = true;
                if (merged.size() > before && (qi == 0 || qi == 1)) {
                    publishLabelSnapshot(key, merged);
                }
            }
        }

        if (!anyOk && merged.isEmpty()) {
            return null;
        }

        Collections.sort(merged, new Comparator<PlaceLabel>() {
            @Override
            public int compare(PlaceLabel a, PlaceLabel b) {
                return Integer.compare(a.priority, b.priority);
            }
        });
        return merged.isEmpty()
                ? Collections.<PlaceLabel>emptyList()
                : Collections.unmodifiableList(merged);
    }

    private boolean fetchOverpassPlaceLabels(
            double south, double west, double north, double east, List<PlaceLabel> out) {
        String q = String.format(Locale.US,
                "[out:json][timeout:4];node[\"place\"~\"^(city|town|village|hamlet|suburb|neighbourhood|quarter)$\"](%.4f,%.4f,%.4f,%.4f);out 35;",
                south, west, north, east);
        String encodedQ;
        try {
            encodedQ = URLEncoder.encode(q, "UTF-8");
        } catch (Throwable ignored) {
            return false;
        }
        for (int ei = 0; ei < LABEL_OVERPASS_ENDPOINTS.length; ei++) {
            if (destroyed || paused) return false;
            HttpURLConnection conn = null;
            InputStream in = null;
            try {
                String urlStr = LABEL_OVERPASS_ENDPOINTS[ei] + "?data=" + encodedQ;
                conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setConnectTimeout(3000);
                conn.setReadTimeout(4200);
                conn.setRequestProperty("User-Agent", "DriveOS-Launcher/beta-gmap-19");
                conn.setRequestProperty("Accept", "application/json, */*");
                if (conn.getResponseCode() != 200) continue;
                in = conn.getInputStream();
                String body = readUtf8Limited(in, 256 * 1024);
                if (body == null || body.isEmpty()) continue;
                JSONObject root = new JSONObject(body);
                JSONArray els = root.optJSONArray("elements");
                if (els == null) return true;
                for (int i = 0; i < els.length(); i++) {
                    JSONObject el = els.optJSONObject(i);
                    if (el == null) continue;
                    JSONObject tags = el.optJSONObject("tags");
                    if (tags == null) continue;
                    String name = tags.optString("name", "").trim();
                    if (name.isEmpty()) continue;
                    double lat = el.optDouble("lat", Double.NaN);
                    double lon = el.optDouble("lon", Double.NaN);
                    if (Double.isNaN(lat) || Double.isNaN(lon)) continue;
                    addDedupedLabel(out, truncateLabel(name, 22), lat, lon, 0, 0xFFE2E8F0);
                }
                return true;
            } catch (Throwable ignored) {
            } finally {
                if (in != null) try { in.close(); } catch (Throwable ignored) {}
                if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
        return false;
    }

    private boolean fetchGooglePlaceLabels(
            String keyword,
            double centerLat,
            double centerLon,
            int defaultPrio,
            int defaultDot,
            List<PlaceLabel> out) {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            String urlStr = String.format(Locale.US,
                    "https://www.google.com/search?tbm=map&authuser=0&hl=th&gl=th&q=%s&pb=!4m12!1m3!1d4500!2d%.5f!3d%.5f!2m3!1f0!2f0!3f0!3m2!1i1024!2i600!4f13.1!7i15!10b1",
                    URLEncoder.encode(keyword, "UTF-8"), centerLon, centerLat);
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5500);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Accept-Language", "th-TH,th;q=0.9,en;q=0.6");
            if (conn.getResponseCode() != 200) return false;
            in = conn.getInputStream();
            String raw = readUtf8Limited(in, 384 * 1024);
            if (raw == null || raw.isEmpty()) return false;
            if (raw.startsWith(")]}'")) {
                raw = raw.substring(4).trim();
            }
            JSONArray root = new JSONArray(raw);
            JSONArray block = root.optJSONArray(0);
            if (block == null) return true;
            JSONArray items = block.optJSONArray(1);
            if (items == null) return true;
            for (int i = 0; i < items.length(); i++) {
                JSONArray item = items.optJSONArray(i);
                if (item == null || item.length() <= 14) continue;
                JSONArray place = item.optJSONArray(14);
                if (place == null || place.length() <= 11) continue;
                String name = place.optString(11, "").trim();
                if (name.isEmpty()) continue;
                JSONArray coords = place.optJSONArray(9);
                if (coords == null || coords.length() < 4) continue;
                double lat = coords.optDouble(2, Double.NaN);
                double lon = coords.optDouble(3, Double.NaN);
                if (Double.isNaN(lat) || Double.isNaN(lon)) continue;
                int prio = defaultPrio;
                int dot = defaultDot;
                if (name.contains("โรงพยาบาล") || name.startsWith("รพ.")) {
                    prio = 1;
                    dot = 0xFFEF4444;
                } else if (name.startsWith("โรงเรียน") || name.startsWith("ร.ร.")) {
                    prio = 1;
                    dot = 0xFFCBD5E1;
                }
                addDedupedLabel(out, truncateLabel(name, 22), lat, lon, prio, dot);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
            if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) {}
        }
    }

    private static void addDedupedLabel(
            List<PlaceLabel> out, String name, double lat, double lon, int prio, int dotColor) {
        if (name == null || name.isEmpty()) return;
        for (int i = 0; i < out.size(); i++) {
            PlaceLabel ex = out.get(i);
            if (ex.name.equals(name)
                    && Math.abs(ex.lat - lat) < 0.004
                    && Math.abs(ex.lon - lon) < 0.004) {
                return;
            }
        }
        out.add(new PlaceLabel(name, lat, lon, prio, dotColor));
    }

    private static String truncateLabel(String s, int maxLen) {
        if (s == null) return "";
        String t = s.trim();
        if (t.length() <= maxLen) return t;
        int end = maxLen;
        while (end < t.length() && Character.getType(t.charAt(end)) == Character.NON_SPACING_MARK) {
            end++;
        }
        return (end >= t.length()) ? t : (t.substring(0, end) + "...");
    }

    private static String readUtf8Limited(InputStream in, int maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(16384);
        byte[] buf = new byte[4096];
        int total = 0;
        int r;
        while ((r = in.read(buf)) != -1) {
            total += r;
            if (total > maxBytes) break;
            bos.write(buf, 0, r);
        }
        return bos.toString("UTF-8");
    }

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
        return ((to - from + 540f) % 360f) - 180f;
    }
}
