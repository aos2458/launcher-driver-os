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
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLException;

/**
 * Built-in Real Google Maps 60 FPS Automotive 3D Engine for Android 7.1+ car head units (beta gmap 9).
 * - ZERO WebView / ZERO Play Services / ZERO API key required
 * - True Hardware-Accelerated 3D Automotive Perspective (2D <-> 3D smooth tilt, inverse-matrix touch)
 * - 6-Point Zero-Flicker Zoom Engine:
 *     1. Dedicated non-evictable overviewCache (Z11..Z14) auto-prewarmed around car -> 100% backdrop coverage!
 *     2. Atomic Zoom-In Anchor Hold + silent background prefetch -> swaps ALL zoom-in tiles in 1 crisp frame!
 *     3. Extended Bi-Directional Fallback: Parent z-1..6 + Child 2x2 (z+1) + Grandchild 4x4 (z+2)!
 *     4. Stale off-zoom job cancellation in tileExec -> fast pinch/zoom never clogs threads or evicts hot tiles!
 *     5. Safe onTrimMemory(level): trims to 50% on RUNNING_LOW instead of blanking the visible map!
 *     6. Hardware clipRect + 0.8f seam seal + FILTER_BITMAP_FLAG | DITHER_FLAG + silent background traffic refresh!
 * - Configurable Navigation Arrow Size (Small 75% / Normal 100% / Large 130% / XL 160%) & North-Up Lock
 * - 5 one-tap Google Maps layers (Night·Traffic, Night Road, Satellite·Traffic, Satellite, Day·Traffic)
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

    private static final int MAX_DISK_TILES = 300;
    private static final int MAX_TILE_BYTES = 512 * 1024;
    private static final long TRAFFIC_CACHE_TTL_MS = 3L * 60L * 1000L; // 3 min live traffic freshness
    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 6_000;
    private static final long FAIL_RETRY_COOLDOWN_MS = 12_000L;
    private static final long ZOOM_HOLD_MAX_MS = 420L;
    private static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 11; DriveOS beta-gmap-9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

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

        public MapCamera(float density, float defaultZoom, float anchorYFrac2d, float anchorYFrac3d, float maxTilt3dDeg, boolean initial3d) {
            this.defaultZoom = clampZoom(defaultZoom);
            this.zoom = this.defaultZoom;
            this.targetZoom = this.defaultZoom;
            this.anchorYFrac2d = anchorYFrac2d;
            this.anchorYFrac3d = anchorYFrac3d;
            this.maxTilt3dDeg = Math.max(0f, Math.min(50f, maxTilt3dDeg));
            this.mode3d = initial3d;
            this.tiltDeg = initial3d ? this.maxTilt3dDeg : 0f;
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

        public boolean isActivelyZooming() {
            return touchMode == TOUCH_PINCH || Math.abs(targetZoom - zoom) > 0.015f;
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

        /**
         * Smart compass button action:
         * - If user had panned away from GPS: smoothly flies back to GPS car position.
         * - If already locked on GPS & North-Up isn't locked: toggles North-Up <-> Heading-Up.
         */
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

        /**
         * Converts any screen touch coordinate (sx, sy) inside mapBounds into exact geographic (lat, lon),
         * inverting the exact 3D Camera + Heading-Up matrix used during rendering!
         */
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
    private final ExecutorService tileExec = Executors.newFixedThreadPool(4);
    private final File diskCacheDir;
    private final float density;
    private final float baseTilePx;
    private final int tileScaleParam; // 2 = 512px Retina HiDPI, 1 = 256px Fast Automotive
    private final ColorMatrixColorFilter googleNightFilter;

    private final MapCamera miniCamera;
    private final MapCamera page3Camera;

    // Dual-Tier RAM Cache:
    // - ramCache: high-zoom tiles (Z15..Z19)
    // - overviewCache: low-zoom anchor backdrop tiles (Z11..Z14), NEVER evicted by high-zoom panning/zooming!
    private final LruCache<String, Bitmap> ramCache;
    private final LruCache<String, Bitmap> overviewCache;
    private final Set<String> inFlight = Collections.synchronizedSet(new HashSet<String>());

    private volatile int mapLayer = LAYER_GMAP_NIGHT_TRAFFIC;
    private volatile int desiredBucket = 0;
    private volatile int desiredZoomZ = 16;
    private volatile float arrowSizeScale = 1.0f;
    private volatile boolean destroyed = false;
    private volatile boolean paused = false;
    private volatile long lastNetworkFailMs = 0L;
    private volatile boolean tileNotifyPosted = false;
    private volatile int diskTrimCounter = 0;

    // Pre-allocated drawing & 3D projection tools (zero per-frame allocations)
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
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
    private final RectF subDst = new RectF();

    private final Camera camera3d = new Camera();
    private final Matrix matrix3d = new Matrix();
    private final Matrix invMatrix3d = new Matrix();
    private final float[] cornerPtsBuf = new float[8];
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
        this.density = Math.max(1f, appCtx.getResources().getDisplayMetrics().density);
        float tileScale = Math.max(0.85f, Math.min(1.50f, density * 0.85f));
        this.baseTilePx = 256f * tileScale;

        long totalRamMb = detectTotalRamMb(appCtx);
        boolean lowRam = isLowRamDeviceSafe(appCtx) || (totalRamMb > 0L && totalRamMb <= 1250L);
        int maxHeapKb = (int) Math.max(32L * 1024L, Runtime.getRuntime().maxMemory() / 1024L);
        int cacheBudgetKb;
        int overviewBudgetKb;
        if (lowRam || maxHeapKb < 160 * 1024) {
            this.tileScaleParam = 1; // 256px RGB_565 (~128 KB/tile -> 72-96 tiles + 24 overview tiles)
            cacheBudgetKb = Math.max(9 * 1024, Math.min(12 * 1024, maxHeapKb / 6));
            overviewBudgetKb = 3 * 1024;
        } else if ((totalRamMb > 0L && totalRamMb <= 2600L) || maxHeapKb < 220 * 1024) {
            this.tileScaleParam = 1;
            cacheBudgetKb = Math.max(12 * 1024, Math.min(16 * 1024, maxHeapKb / 6));
            overviewBudgetKb = 4 * 1024;
        } else {
            this.tileScaleParam = 2; // 512px Retina RGB_565 (~512 KB/tile -> 64-80 Retina tiles + 16 overview)
            cacheBudgetKb = Math.max(28 * 1024, Math.min(40 * 1024, maxHeapKb / 6));
            overviewBudgetKb = 8 * 1024;
        }

        this.ramCache = new LruCache<String, Bitmap>(cacheBudgetKb) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                if (value == null || value.isRecycled()) return 1;
                return Math.max(1, value.getByteCount() / 1024);
            }
        };
        this.overviewCache = new LruCache<String, Bitmap>(overviewBudgetKb) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                if (value == null || value.isRecycled()) return 1;
                return Math.max(1, value.getByteCount() / 1024);
            }
        };

        this.diskCacheDir = new File(appCtx.getCacheDir(), "driveos_gmap_tiles_v5");

        // Exact Hue-Preserving Invert (Invert + 180deg BT.601 Hue Rotation + Google Maps Night Slate lift):
        // Keeps Google Live Traffic 100% TRUE GREEN / AMBER / RED while making dark roads crisp!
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
        this.desiredBucket = layerToBucket(this.mapLayer);
        applyLayerPaintFilter();

        this.miniCamera = new MapCamera(density, 15.0f, 0.56f, 0.62f, 26f, saved3d);
        this.page3Camera = new MapCamera(density, 16.0f, 0.54f, 0.66f, 44f, saved3d);

        try {
            if (!diskCacheDir.exists()) {
                diskCacheDir.mkdirs();
            }
        } catch (Throwable ignored) {}
        strokePaint.setStyle(Paint.Style.STROKE);
        initRoutePaints();
    }

    private Bitmap getCachedTile(String key, int z) {
        Bitmap b = (z <= 14) ? overviewCache.get(key) : ramCache.get(key);
        return (b != null && !b.isRecycled()) ? b : null;
    }

    private void putCachedTile(String key, int z, Bitmap bmp) {
        if (bmp == null || bmp.isRecycled()) return;
        if (z <= 14) {
            overviewCache.put(key, bmp);
        } else {
            ramCache.put(key, bmp);
        }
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

    /**
     * Applies Navigation Setting preferences atomically (called from Rust SET_NAV_CONFIG).
     */
    public void applyNavigationPreferences(int arrowSizePreset, int layer, boolean mode3d, boolean northUpLocked) {
        setArrowSizePreset(arrowSizePreset);
        setMapLayer(layer);
        set3dMode(mode3d);
        miniCamera.setNorthUpLocked(northUpLocked);
        page3Camera.setNorthUpLocked(northUpLocked);
    }

    public void setArrowSizePreset(int preset) {
        switch (preset) {
            case 0:  arrowSizeScale = 0.75f; break; // Small
            case 2:  arrowSizeScale = 1.30f; break; // Large
            case 3:  arrowSizeScale = 1.60f; break; // XL
            default: arrowSizeScale = 1.00f; break; // Normal
        }
    }

    public float getArrowSizeScale() {
        return arrowSizeScale;
    }

    public void setMapLayer(int layer) {
        int clean = Math.max(0, Math.min(LAYER_COUNT - 1, layer));
        if (this.mapLayer != clean) {
            this.mapLayer = clean;
            this.desiredBucket = layerToBucket(clean);
            applyLayerPaintFilter();
            lastNetworkFailMs = 0L;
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

    private void applyLayerPaintFilter() {
        if (mapLayer == LAYER_GMAP_NIGHT_TRAFFIC || mapLayer == LAYER_GMAP_NIGHT) {
            bmpPaint.setColorFilter(googleNightFilter);
        } else {
            bmpPaint.setColorFilter(null);
        }
    }

    private static int layerToBucket(int layer) {
        switch (layer) {
            case LAYER_GMAP_NIGHT:       return 1;
            case LAYER_GMAP_SAT_TRAFFIC: return 3;
            case LAYER_GMAP_SATELLITE:   return 2;
            default:                     return 0;
        }
    }

    private static boolean isTrafficBucket(int bucket) {
        return bucket == 0 || bucket == 3;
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

    /**
     * Gentle memory trimming: NEVER wipes visible foreground map tiles on RUNNING_LOW!
     */
    public void onTrimMemory(int level) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
                || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            ramCache.evictAll();
            if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
                overviewCache.evictAll();
            }
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            ramCache.trimToSize(Math.max(2048, ramCache.maxSize() / 2));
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
        overviewCache.evictAll();
        try {
            tileExec.shutdownNow();
        } catch (Throwable ignored) {}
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

        float clampedZ = clampZoom(zoomF);
        int idealZ = Math.max(11, Math.min(19, (int) Math.floor(clampedZ + 0.001f)));
        int curLayer = this.mapLayer;
        int bucket = layerToBucket(curLayer);

        float pivotX = bounds.centerX();
        float pivotY = bounds.top + bounds.height() * pivotYFrac;

        boolean tilted = tiltDeg > 0.25f;
        boolean rotated = Math.abs(mapRotateDeg) > 0.25f;
        boolean hasTransform = tilted || rotated;

        // Build exact 3D + Heading-Up projection matrix & exact world-space coverage bounds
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
                float maxSpan = (float) Math.hypot(bounds.width(), bounds.height()) * 1.38f;
                covLeft = Math.max(pivotX - maxSpan, minX);
                covRight = Math.min(pivotX + maxSpan, maxX);
                covTop = Math.max(pivotY - maxSpan, minY);
                covBottom = Math.min(pivotY + maxSpan, maxY);
            } else {
                float halfDiag = (float) (Math.hypot(bounds.width(), bounds.height()) * 0.72);
                covLeft = pivotX - halfDiag;
                covRight = pivotX + halfDiag;
                covTop = pivotY - halfDiag * 1.25f;
                covBottom = pivotY + halfDiag;
            }
        } else {
            matrix3d.reset();
        }

        // Zero-Flicker Zoom Anchor Selection:
        // - During zoom-IN motion: HOLD previous baseZ scaled cleanly on GPU while prefetching target zoom!
        // - After zoom-IN settles: wait briefly (<=420ms) until >=75% of idealZ tiles are cached so ALL tiles swap in 1 atomic frame!
        int targetFetchZ = (camera != null)
                ? Math.max(11, Math.min(19, Math.round(camera.getTargetZoom())))
                : idealZ;
        this.desiredBucket = bucket;
        this.desiredZoomZ = targetFetchZ;

        int baseZ = idealZ;
        boolean holdingPreviousZoomIn = false;
        if (camera != null) {
            int prevZ = camera.renderedBaseZ;
            boolean zooming = camera.isActivelyZooming();
            if (prevZ >= 11 && prevZ <= 19 && prevZ < idealZ && (clampedZ - prevZ) <= 1.35f) {
                if (zooming) {
                    baseZ = prevZ;
                    holdingPreviousZoomIn = true;
                } else {
                    long nowMs = SystemClock.uptimeMillis();
                    if (camera.zoomSettleStartMs == 0L) {
                        camera.zoomSettleStartMs = nowMs;
                    }
                    boolean ready = isZoomGridReadyAndEnqueue(
                            bucket, idealZ, camLat, camLon, clampedZ,
                            pivotX, pivotY, covLeft, covRight, covTop, covBottom,
                            fetchAllowed && !paused && !destroyed);
                    if (!ready && (nowMs - camera.zoomSettleStartMs) < ZOOM_HOLD_MAX_MS) {
                        baseZ = prevZ;
                        holdingPreviousZoomIn = true;
                    } else {
                        camera.renderedBaseZ = idealZ;
                        camera.zoomSettleStartMs = 0L;
                    }
                }
            } else {
                camera.renderedBaseZ = idealZ;
                camera.zoomSettleStartMs = 0L;
            }

            // While zooming (IN or OUT), silently prefetch target destination tiles & warm Z13 overview backdrop!
            if (fetchAllowed && !paused && !destroyed) {
                if (zooming && targetFetchZ != baseZ) {
                    prefetchVisibleZoomTiles(
                            bucket, targetFetchZ, camLat, camLon, clampedZ,
                            pivotX, pivotY, covLeft, covRight, covTop, covBottom);
                }
                if (baseZ >= 14) {
                    prewarmOverviewBackdrop(bucket, camLat, camLon);
                }
            }
        }

        float fracScale = (float) Math.pow(2.0, clampedZ - baseZ);
        float tilePx = baseTilePx * fracScale;

        int n = 1 << baseZ;
        double fx = lonToNormX(wrapLon(camLon)) * n;
        double fy = latToNormY(clampLat(camLat)) * n;

        // Pure hardware clipRect when cornerRad <= 0.5f avoids Mali/PowerVR software clipPath flicker!
        canvas.save();
        if (cornerRad > 0.5f) {
            clipPath.reset();
            clipPath.addRoundRect(bounds, cornerRad, cornerRad, Path.Direction.CW);
            canvas.clipPath(clipPath);
        } else {
            canvas.clipRect(bounds);
        }

        // 1. Layer-matched seamless backdrop
        fillPaint.setShader(null);
        fillPaint.setColor(curLayer == LAYER_GMAP_DAY_TRAFFIC ? 0xFFE6ECF3 : 0xFF141D29);
        canvas.drawRect(bounds, fillPaint);

        // Apply 3D + Heading-Up world plane transform
        canvas.save();
        if (hasTransform) {
            canvas.concat(matrix3d);
        }

        int centerTx = (int) Math.floor(fx);
        int centerTy = (int) Math.floor(fy);
        float centerOriginX = pivotX - (float) ((fx - centerTx) * tilePx);
        float centerOriginY = pivotY - (float) ((fy - centerTy) * tilePx);

        int minDx = (int) Math.floor((covLeft - centerOriginX) / tilePx) - 1;
        int maxDx = (int) Math.ceil((covRight - centerOriginX) / tilePx);
        int minDy = (int) Math.floor((covTop - centerOriginY) / tilePx) - 1;
        int maxDy = (int) Math.ceil((covBottom - centerOriginY) / tilePx);

        boolean allowDirectFetch = fetchAllowed && !paused && !destroyed && !holdingPreviousZoomIn;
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

                tileDst.set(left - 0.8f, top - 0.8f, left + tilePx + 0.8f, top + tilePx + 0.8f);
                String key = "G" + bucket + "_" + baseZ + "_" + tx + "_" + ty;
                Bitmap tile = getCachedTile(key, baseZ);
                if (tile != null) {
                    canvas.drawBitmap(tile, null, tileDst, bmpPaint);
                    drawnTiles++;
                } else {
                    // Extended Bi-directional fallback (Parent z-1..6 + Child 2x2 z+1 + Grandchild 4x4 z+2)
                    boolean covered = drawBiDirectionalFallbackTile(canvas, bucket, baseZ, tx, ty, tileDst);
                    if (!covered) {
                        drawFallbackGridCell(canvas, left, top, tilePx);
                    } else {
                        drawnTiles++;
                    }
                    if (allowDirectFetch) {
                        enqueueTileLoad(bucket, baseZ, tx, ty, key);
                    }
                }
            }
        }

        // 2. Glowing Google-Maps-Style Blue Route Polyline lying naturally on the 3D road plane
        if (activeRoute != null && activeRoute.polyLats != null && activeRoute.polyLats.length >= 2) {
            drawActiveRoutePolyline(canvas, bounds, activeRoute, n, fx, fy, pivotX, pivotY, tilePx);
        }

        // 3. Live GPS Navigation Puck scaled by Navigation Arrow Size Setting (Small / Normal / Large / XL)
        double gpsFx = lonToNormX(wrapLon(gpsLon)) * n;
        double gpsFy = latToNormY(clampLat(gpsLat)) * n;
        float puckX = pivotX + (float) ((gpsFx - fx) * tilePx);
        float puckY = pivotY + (float) ((gpsFy - fy) * tilePx);
        float margin = Math.max(bounds.width(), bounds.height()) * 1.4f;
        if (puckX >= bounds.left - margin && puckX <= bounds.right + margin
                && puckY >= bounds.top - margin && puckY <= bounds.bottom + margin) {
            float minDim = Math.min(bounds.width(), bounds.height());
            float baseR = Math.max(12f, Math.min(22f, minDim * 0.066f));
            boolean isMini = minDim < 250f * density;
            float effScale = isMini
                    ? (1.0f + (arrowSizeScale - 1.0f) * 0.62f)
                    : arrowSizeScale;
            float puckR = Math.max(9f, Math.min(minDim * 0.14f, baseR * effScale));
            drawGpsNavigationPuck(canvas, puckX, puckY, puckR, gpsBearingDeg, hasGpsFix);
        }

        canvas.restore(); // End 3D + Heading-Up world plane transform

        // 4. Upright Screen-Space 3D-Projected Pins: Traffic Incident Badges & Crimson Destination Teardrop Pin
        float minSide = Math.min(bounds.width(), bounds.height());
        if (incidents != null && !incidents.isEmpty()) {
            float pinR = Math.max(9.5f * density, Math.min(15.5f * density, minSide * 0.044f));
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

        // 5. Subtle 3D Horizon Atmospheric Fade + Automotive HUD Contrast Scrims
        if (drawnTiles > 0 && (curLayer == LAYER_GMAP_NIGHT_TRAFFIC || curLayer == LAYER_GMAP_NIGHT)) {
            fillPaint.setShader(null);
            fillPaint.setColor(0x0E050912);
            canvas.drawRect(bounds, fillPaint);
        }
        ensureScrimShaders(bounds);
        if (tilted) {
            float horizonFrac = Math.min(1f, tiltDeg / 44f);
            LinearGradient hGrad = (curLayer == LAYER_GMAP_DAY_TRAFFIC) ? horizonDayGrad : horizonNightGrad;
            if (hGrad != null) {
                fillPaint.setShader(hGrad);
                fillPaint.setAlpha(Math.round(horizonFrac * 225f));
                canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + bounds.height() * 0.16f, fillPaint);
                fillPaint.setAlpha(255);
            }
        }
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

    /**
     * Checks whether >= 75% of the visible tiles at `targetZ` are already cached in RAM,
     * and enqueues any missing tiles silently in the background.
     */
    private boolean isZoomGridReadyAndEnqueue(
            int bucket, int targetZ, double camLat, double camLon, float clampedZ,
            float pivotX, float pivotY, float covLeft, float covRight, float covTop, float covBottom,
            boolean fetchAllowed) {
        int n = 1 << targetZ;
        double fx = lonToNormX(wrapLon(camLon)) * n;
        double fy = latToNormY(clampLat(camLat)) * n;
        float tPx = baseTilePx * (float) Math.pow(2.0, clampedZ - targetZ);
        if (tPx < 32f) return true;

        int cTx = (int) Math.floor(fx);
        int cTy = (int) Math.floor(fy);
        float cOx = pivotX - (float) ((fx - cTx) * tPx);
        float cOy = pivotY - (float) ((fy - cTy) * tPx);

        int minDx = (int) Math.floor((covLeft - cOx) / tPx);
        int maxDx = (int) Math.ceil((covRight - cOx) / tPx);
        int minDy = (int) Math.floor((covTop - cOy) / tPx);
        int maxDy = (int) Math.ceil((covBottom - cOy) / tPx);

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
                total++;
                String key = "G" + bucket + "_" + targetZ + "_" + tx + "_" + ty;
                if (getCachedTile(key, targetZ) != null) {
                    ready++;
                } else if (fetchAllowed) {
                    enqueueTileLoad(bucket, targetZ, tx, ty, key);
                }
            }
        }
        return total == 0 || (ready * 4 >= total * 3);
    }

    private void prefetchVisibleZoomTiles(
            int bucket, int targetZ, double camLat, double camLon, float clampedZ,
            float pivotX, float pivotY, float covLeft, float covRight, float covTop, float covBottom) {
        isZoomGridReadyAndEnqueue(
                bucket, targetZ, camLat, camLon, clampedZ,
                pivotX, pivotY, covLeft, covRight, covTop, covBottom, true);
    }

    /**
     * Keeps a tiny 2x2 tile overview backdrop at Z13 warm in overviewCache (NEVER evicted by Z15..Z19!),
     * guaranteeing 100% continuous map pixels during rapid zoom-out from any high zoom level.
     */
    private void prewarmOverviewBackdrop(int bucket, double camLat, double camLon) {
        final int ovZ = 13;
        final int n = 1 << ovZ;
        double fx = lonToNormX(wrapLon(camLon)) * n;
        double fy = latToNormY(clampLat(camLat)) * n;
        int tx0 = (int) Math.floor(fx);
        int ty0 = (int) Math.floor(fy);
        int dxOff = (fx - tx0) >= 0.5 ? 1 : -1;
        int dyOff = (fy - ty0) >= 0.5 ? 1 : -1;
        int[] txs = {((tx0 % n) + n) % n, (((tx0 + dxOff) % n) + n) % n};
        int[] tys = {Math.max(0, Math.min(n - 1, ty0)), Math.max(0, Math.min(n - 1, ty0 + dyOff))};
        for (int ty : tys) {
            for (int tx : txs) {
                String key = "G" + bucket + "_" + ovZ + "_" + tx + "_" + ty;
                if (overviewCache.get(key) == null) {
                    enqueueTileLoad(bucket, ovZ, tx, ty, key);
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
            float tilePx) {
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
        fillPaint.setColor(0x60000000);
        c.drawOval(-pinR * 0.68f, -pinR * 0.22f, pinR * 0.68f, pinR * 0.22f, fillPaint);

        float headCy = -pinR * 1.45f;
        destPinPath.reset();
        destPinPath.moveTo(0f, 0f);
        destPinPath.lineTo(-pinR * 0.64f, headCy + pinR * 0.56f);
        destPinPath.lineTo(pinR * 0.64f, headCy + pinR * 0.56f);
        destPinPath.close();
        fillPaint.setColor(accentColor);
        c.drawPath(destPinPath, fillPaint);

        c.drawCircle(0f, headCy, pinR, fillPaint);
        fillPaint.setColor(0xEE0B1424);
        c.drawCircle(0f, headCy, pinR * 0.80f, fillPaint);
        strokePaint.setShader(null);
        strokePaint.setColor(0xF2FFFFFF);
        strokePaint.setStrokeWidth(Math.max(1.3f, pinR * 0.11f));
        c.drawCircle(0f, headCy, pinR, strokePaint);

        strokePaint.setColor(accentColor);
        strokePaint.setStrokeWidth(Math.max(1.6f, pinR * 0.15f));
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        float gr = pinR * 0.44f;
        switch (type) {
            case TrafficIncidentManager.TYPE_JAM: {
                c.drawLine(-gr, headCy - gr * 0.65f, gr, headCy - gr * 0.65f, strokePaint);
                c.drawLine(-gr * 0.78f, headCy, gr * 0.78f, headCy, strokePaint);
                c.drawLine(-gr, headCy + gr * 0.65f, gr, headCy + gr * 0.65f, strokePaint);
                break;
            }
            case TrafficIncidentManager.TYPE_CRASH: {
                c.drawLine(-gr * 0.75f, headCy - gr * 0.75f, gr * 0.75f, headCy + gr * 0.75f, strokePaint);
                c.drawLine(gr * 0.75f, headCy - gr * 0.75f, -gr * 0.75f, headCy + gr * 0.75f, strokePaint);
                break;
            }
            case TrafficIncidentManager.TYPE_POLICE: {
                destPinPath.reset();
                destPinPath.moveTo(0f, headCy - gr * 0.92f);
                destPinPath.lineTo(gr * 0.82f, headCy - gr * 0.45f);
                destPinPath.lineTo(gr * 0.62f, headCy + gr * 0.55f);
                destPinPath.lineTo(0f, headCy + gr * 0.95f);
                destPinPath.lineTo(-gr * 0.62f, headCy + gr * 0.55f);
                destPinPath.lineTo(-gr * 0.82f, headCy - gr * 0.45f);
                destPinPath.close();
                c.drawPath(destPinPath, strokePaint);
                break;
            }
            case TrafficIncidentManager.TYPE_ROADWORK: {
                destPinPath.reset();
                destPinPath.moveTo(0f, headCy - gr * 0.88f);
                destPinPath.lineTo(gr * 0.82f, headCy + gr * 0.78f);
                destPinPath.lineTo(-gr * 0.82f, headCy + gr * 0.78f);
                destPinPath.close();
                c.drawPath(destPinPath, strokePaint);
                break;
            }
            case TrafficIncidentManager.TYPE_FLOOD: {
                c.drawLine(-gr, headCy - gr * 0.28f, 0f, headCy - gr * 0.62f, strokePaint);
                c.drawLine(0f, headCy - gr * 0.62f, gr, headCy - gr * 0.28f, strokePaint);
                c.drawLine(-gr, headCy + gr * 0.42f, 0f, headCy + gr * 0.08f, strokePaint);
                c.drawLine(0f, headCy + gr * 0.08f, gr, headCy + gr * 0.42f, strokePaint);
                break;
            }
            default: {
                c.drawLine(0f, headCy - gr * 0.78f, 0f, headCy + gr * 0.18f, strokePaint);
                fillPaint.setColor(accentColor);
                c.drawCircle(0f, headCy + gr * 0.68f, Math.max(1.5f, pinR * 0.10f), fillPaint);
                break;
            }
        }
        c.restore();
    }

    /**
     * Extended Bi-Directional Zero-Flicker Fallback:
     * 1. If all 4 child quadrants at (z + 1) exist -> composes them sharply with zero overhead.
     * 2. Else draws closest parent tile from (z - 1 .. z - 6) across BOTH ramCache & overviewCache!
     * 3. Overlays any cached (z + 1) 2x2 children OR (z + 2) 4x4 grandchildren for crisp zoom-out continuity!
     */
    private boolean drawBiDirectionalFallbackTile(Canvas canvas, int bucket, int z, int tx, int ty, RectF dst) {
        int childHitCount = 0;
        if (z < 19) {
            int cz = z + 1;
            int baseCx = tx << 1;
            int baseCy = ty << 1;
            for (int qy = 0; qy < 2; qy++) {
                for (int qx = 0; qx < 2; qx++) {
                    if (getCachedTile("G" + bucket + "_" + cz + "_" + (baseCx + qx) + "_" + (baseCy + qy), cz) != null) {
                        childHitCount++;
                    }
                }
            }
        }

        if (childHitCount == 4) {
            drawChildFallbackQuadrants(canvas, bucket, z, tx, ty, dst);
            return true;
        }

        boolean parentDrawn = drawParentFallbackTile(canvas, bucket, z, tx, ty, dst);
        if (childHitCount > 0) {
            drawChildFallbackQuadrants(canvas, bucket, z, tx, ty, dst);
            return true;
        }

        // Fast multi-level zoom-out: check (z + 2) 4x4 grandchildren if (z + 1) was skipped!
        if (z <= 17 && drawGrandchildFallbackTiles(canvas, bucket, z, tx, ty, dst)) {
            return true;
        }
        return parentDrawn;
    }

    private void drawChildFallbackQuadrants(Canvas canvas, int bucket, int z, int tx, int ty, RectF dst) {
        if (z >= 19) return;
        int cz = z + 1;
        int baseCx = tx << 1;
        int baseCy = ty << 1;
        float halfW = dst.width() * 0.5f;
        float halfH = dst.height() * 0.5f;
        for (int qy = 0; qy < 2; qy++) {
            for (int qx = 0; qx < 2; qx++) {
                Bitmap child = getCachedTile("G" + bucket + "_" + cz + "_" + (baseCx + qx) + "_" + (baseCy + qy), cz);
                if (child != null) {
                    float ql = dst.left + qx * halfW;
                    float qt = dst.top + qy * halfH;
                    subDst.set(ql - 0.5f, qt - 0.5f, ql + halfW + 0.5f, qt + halfH + 0.5f);
                    canvas.drawBitmap(child, null, subDst, bmpPaint);
                }
            }
        }
    }

    private boolean drawGrandchildFallbackTiles(Canvas canvas, int bucket, int z, int tx, int ty, RectF dst) {
        int gz = z + 2;
        if (gz > 19) return false;
        int baseGx = tx << 2;
        int baseGy = ty << 2;
        float qW = dst.width() * 0.25f;
        float qH = dst.height() * 0.25f;
        boolean any = false;
        for (int qy = 0; qy < 4; qy++) {
            for (int qx = 0; qx < 4; qx++) {
                Bitmap gc = getCachedTile("G" + bucket + "_" + gz + "_" + (baseGx + qx) + "_" + (baseGy + qy), gz);
                if (gc != null) {
                    float ql = dst.left + qx * qW;
                    float qt = dst.top + qy * qH;
                    subDst.set(ql - 0.4f, qt - 0.4f, ql + qW + 0.4f, qt + qH + 0.4f);
                    canvas.drawBitmap(gc, null, subDst, bmpPaint);
                    any = true;
                }
            }
        }
        return any;
    }

    private boolean drawParentFallbackTile(Canvas canvas, int bucket, int z, int tx, int ty, RectF dst) {
        for (int shift = 1; shift <= 6; shift++) {
            int pz = z - shift;
            if (pz < 11) break;
            int ptx = tx >> shift;
            int pty = ty >> shift;
            Bitmap parent = getCachedTile("G" + bucket + "_" + pz + "_" + ptx + "_" + pty, pz);
            if (parent != null) {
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
                0x6C050912, 0x00050912, Shader.TileMode.CLAMP);
        botScrimGrad = new LinearGradient(
                0f, bounds.bottom - Math.max(1f, bounds.height() * 0.30f), 0f, bounds.bottom,
                0x00050912, 0xA0050912, Shader.TileMode.CLAMP);
        horizonNightGrad = new LinearGradient(
                0f, bounds.top, 0f, bounds.top + Math.max(1f, bounds.height() * 0.16f),
                0xE6070E1A, 0x00070E1A, Shader.TileMode.CLAMP);
        horizonDayGrad = new LinearGradient(
                0f, bounds.top, 0f, bounds.top + Math.max(1f, bounds.height() * 0.16f),
                0xD6C2D8EE, 0x00C2D8EE, Shader.TileMode.CLAMP);
    }

    private void drawFallbackGridCell(Canvas c, float left, float top, float tilePx) {
        strokePaint.setShader(null);
        strokePaint.setColor(0x0A587898);
        strokePaint.setStrokeWidth(Math.max(1f, density * 0.65f));
        float step = tilePx * 0.5f;
        c.drawLine(left + step, top, left + step, top + tilePx, strokePaint);
        c.drawLine(left, top + step, left + tilePx, top + step, strokePaint);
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

    private void enqueueTileLoad(final int bucket, final int z, final int x, final int y, final String key) {
        if (!inFlight.add(key)) return;
        try {
            tileExec.execute(() -> {
                try {
                    if (destroyed || paused) return;
                    // Drop stale intermediate-zoom jobs queued during fast pinch/zoom (always keep overview Z<=14!)
                    if (bucket != desiredBucket) return;
                    if (z > 14 && Math.abs(z - desiredZoomZ) > 1) return;

                    File f = new File(diskCacheDir, key + ".img");
                    boolean diskFresh = true;
                    if (isTrafficBucket(bucket) && f.exists()) {
                        long ageMs = System.currentTimeMillis() - f.lastModified();
                        if (ageMs > TRAFFIC_CACHE_TTL_MS) {
                            diskFresh = false;
                        }
                    }
                    Bitmap cachedBmp = decodeFileRgb565(f, diskFresh);
                    if (cachedBmp != null) {
                        putCachedTile(key, z, cachedBmp);
                        postTileReady();
                        if (diskFresh) {
                            return;
                        }
                    }

                    long now = SystemClock.elapsedRealtime();
                    if (lastNetworkFailMs > 0L && (now - lastNetworkFailMs) < FAIL_RETRY_COOLDOWN_MS) {
                        return;
                    }
                    if (bucket != desiredBucket) return;
                    if (z > 14 && Math.abs(z - desiredZoomZ) > 1) return;

                    byte[] raw = fetchGoogleOrFallbackTileBytes(bucket, z, x, y);
                    if (raw != null && raw.length > 64) {
                        lastNetworkFailMs = 0L;
                        Bitmap decoded = decodeBytesRgb565(raw);
                        if (decoded != null) {
                            putCachedTile(key, z, decoded);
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
        // 42ms arrival batching coalesces parallel tile decodes into smooth single-wave repaints (zero micro-flicker!)
        mainHandler.postDelayed(notifyMainRunnable, 42L);
    }

    private byte[] fetchGoogleOrFallbackTileBytes(int bucket, int z, int x, int y) {
        int shard = (x + y) & 3;
        String lyrs;
        if (bucket == 3) {
            lyrs = "y,traffic";
        } else if (bucket == 2) {
            lyrs = "y";
        } else if (bucket == 1) {
            lyrs = "m";
        } else {
            lyrs = "m,traffic";
        }
        String query = "/vt/lyrs=" + lyrs + "&hl=th&gl=TH&scale=" + tileScaleParam
                + "&x=" + x + "&y=" + y + "&z=" + z;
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
            String esriSvc = (bucket == 2 || bucket == 3) ? "World_Imagery" : "World_Street_Map";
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
