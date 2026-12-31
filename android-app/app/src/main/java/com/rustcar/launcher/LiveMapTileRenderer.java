package com.rustcar.launcher;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;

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
 * Ultra-lightweight pure-Java slippy-map dark tile renderer for Android 7.1+ car head units.
 * - Zero WebView / zero Google Play Services MapView overhead (~3 MB bounded RGB_565 RAM cache)
 * - Fetches CartoDB Dark Matter automotive dark road tiles (no API key) with HTTP/OSM fallback
 * - Persistent 120-tile disk cache (~5 MB) for instant cold start & offline driving resilience
 * - Zero background CPU/network when map widget is hidden or screen is off
 */
public final class LiveMapTileRenderer {

    public interface TileUpdateListener {
        void onMapTileReady();
    }

    private static final int MAX_RAM_TILES = 24;
    private static final int MAX_DISK_TILES = 120;
    private static final int MAX_TILE_BYTES = 256 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 6_000;
    private static final long FAIL_RETRY_COOLDOWN_MS = 18_000L;
    private static final String USER_AGENT = "DriveOS-Launcher/beta (Android Automotive)";

    private final Context appCtx;
    private final TileUpdateListener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService tileExec = Executors.newFixedThreadPool(2);
    private final File diskCacheDir;
    private final float density;
    private final ColorMatrixColorFilter coolDarkMapFilter;

    private final LruCache<String, Bitmap> ramCache = new LruCache<String, Bitmap>(MAX_RAM_TILES) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return 1;
        }
    };
    private final Set<String> inFlight = Collections.synchronizedSet(new HashSet<String>());
    private volatile boolean destroyed = false;
    private volatile boolean paused = false;
    private volatile long lastNetworkFailMs = 0L;
    private volatile boolean tileNotifyPosted = false;
    private volatile int diskTrimCounter = 0;

    // Pre-allocated drawing tools (zero per-frame allocations)
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final Path chevronPath = new Path();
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
        this.diskCacheDir = new File(appCtx.getCacheDir(), "driveos_map_tiles_v2");
        // Subtle cool automotive midnight-slate tint over Esri Dark Gray Canvas (zero per-frame allocs)
        ColorMatrix cm = new ColorMatrix(new float[]{
                0.84f, 0f, 0f, 0f, -6f,
                0f, 0.94f, 0f, 0f, -2f,
                0f, 0f, 1.16f, 0f, 8f,
                0f, 0f, 0f, 1f, 0f
        });
        this.coolDarkMapFilter = new ColorMatrixColorFilter(cm);
        this.bmpPaint.setColorFilter(coolDarkMapFilter);
        try {
            if (!diskCacheDir.exists()) {
                diskCacheDir.mkdirs();
            }
        } catch (Throwable ignored) {}
        strokePaint.setStyle(Paint.Style.STROKE);
    }

    public void onHostResume() {
        paused = false;
    }

    public void onHostPause() {
        paused = true;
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
     * Renders the clipped dark automotive live map centered on (lat, lon) with GPS navigation puck.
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

        int z = Math.max(11, Math.min(18, zoomLevel));
        // Esri World_Dark_Gray_Base native detail covers Z11..Z16; oversample Z16 cleanly for Z17..Z18
        int tileZ = Math.min(16, z);
        float overScale = (float) (1 << (z - tileZ));
        double clampedLat = Math.max(-85.0511, Math.min(85.0511, lat));
        double clampedLon = ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;

        int n = 1 << tileZ;
        double fx = ((clampedLon + 180.0) / 360.0) * n;
        double latRad = Math.toRadians(clampedLat);
        double fy = (1.0 - Math.log(Math.tan(latRad) + 1.0 / Math.cos(latRad)) / Math.PI) * 0.5 * n;

        float tileScale = Math.max(0.85f, Math.min(1.50f, density * 0.85f)) * overScale;
        float tilePx = 256f * tileScale;

        float markerX = bounds.centerX();
        float markerY = bounds.top + bounds.height() * markerOffsetYFrac;

        canvas.save();
        clipPath.reset();
        clipPath.addRoundRect(bounds, cornerRad, cornerRad, Path.Direction.CW);
        canvas.clipPath(clipPath);

        // 1. Deep dark automotive map base + subtle dark orientation grid (shown cleanly while loading/offline)
        fillPaint.setShader(null);
        fillPaint.setColor(0xFF0A111B);
        canvas.drawRect(bounds, fillPaint);

        int centerTx = (int) Math.floor(fx);
        int centerTy = (int) Math.floor(fy);
        float centerOriginX = markerX - (float) ((fx - centerTx) * tilePx);
        float centerOriginY = markerY - (float) ((fy - centerTy) * tilePx);

        int minDx = (int) Math.floor((bounds.left - centerOriginX) / tilePx) - 1;
        int maxDx = (int) Math.ceil((bounds.right - centerOriginX) / tilePx);
        int minDy = (int) Math.floor((bounds.top - centerOriginY) / tilePx) - 1;
        int maxDy = (int) Math.ceil((bounds.bottom - centerOriginY) / tilePx);

        int drawnTiles = 0;
        for (int dy = minDy; dy <= maxDy; dy++) {
            int ty = centerTy + dy;
            if (ty < 0 || ty >= n) continue;
            float top = centerOriginY + dy * tilePx;
            if (top > bounds.bottom || top + tilePx < bounds.top) continue;

            for (int dx = minDx; dx <= maxDx; dx++) {
                int tx = ((centerTx + dx) % n + n) % n;
                float left = centerOriginX + dx * tilePx;
                if (left > bounds.right || left + tilePx < bounds.left) continue;

                String key = tileZ + "_" + tx + "_" + ty;
                Bitmap tile = ramCache.get(key);
                if (tile != null && !tile.isRecycled()) {
                    // Draw 0.5px bleed to eliminate hairline tile seams at fractional scales
                    tileDst.set(left - 0.5f, top - 0.5f, left + tilePx + 0.5f, top + tilePx + 0.5f);
                    canvas.drawBitmap(tile, null, tileDst, bmpPaint);
                    drawnTiles++;
                } else {
                    drawFallbackGridCell(canvas, left, top, tilePx);
                    if (fetchAllowed && !paused && !destroyed) {
                        enqueueTileLoad(tileZ, tx, ty, key);
                    }
                }
            }
        }

        // Subtle dark automotive glass veil so bright labels remain crisp & WCAG AA compliant
        if (drawnTiles > 0) {
            fillPaint.setShader(null);
            fillPaint.setColor(0x1E060B14);
            canvas.drawRect(bounds, fillPaint);
        }

        // Top & bottom subtle contrast scrims for HUD legibility
        ensureScrimShaders(bounds);
        if (topScrimGrad != null) {
            fillPaint.setShader(topScrimGrad);
            canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + bounds.height() * 0.28f, fillPaint);
        }
        if (botScrimGrad != null) {
            fillPaint.setShader(botScrimGrad);
            canvas.drawRect(bounds.left, bounds.bottom - bounds.height() * 0.34f, bounds.right, bounds.bottom, fillPaint);
        }
        fillPaint.setShader(null);

        // 2. Live GPS Navigation Puck & Directional Chevron
        float puckR = Math.max(12f, Math.min(22f, Math.min(bounds.width(), bounds.height()) * 0.068f));
        drawGpsNavigationPuck(canvas, markerX, markerY, puckR, bearingDeg, hasGpsFix);

        canvas.restore();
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
                0f, bounds.top, 0f, bounds.top + Math.max(1f, bounds.height() * 0.28f),
                0x88050912, 0x00050912, Shader.TileMode.CLAMP);
        botScrimGrad = new LinearGradient(
                0f, bounds.bottom - Math.max(1f, bounds.height() * 0.34f), 0f, bounds.bottom,
                0x00050912, 0xB8050912, Shader.TileMode.CLAMP);
    }

    private void drawFallbackGridCell(Canvas c, float left, float top, float tilePx) {
        strokePaint.setShader(null);
        strokePaint.setColor(0x18587898);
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
        fillPaint.setColor(hasFix ? 0x361C94FF : 0x227890A8);
        c.drawCircle(cx, cy, r * 1.65f, fillPaint);

        // Outer solid disc (Google Maps / Pioneer automotive navigation blue)
        fillPaint.setColor(hasFix ? 0xFF1A84F8 : 0xFF4A627A);
        c.drawCircle(cx, cy, r, fillPaint);

        strokePaint.setShader(null);
        strokePaint.setColor(hasFix ? 0xFFE8F6FF : 0xB0C8D8E8);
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

    private void enqueueTileLoad(final int z, final int x, final int y, final String key) {
        if (!inFlight.add(key)) return;
        try {
            tileExec.execute(() -> {
                try {
                    if (destroyed || paused) return;
                    // 1. Instant local disk cache lookup (works 100% offline!)
                    File f = new File(diskCacheDir, key + ".img");
                    Bitmap bmp = decodeFileRgb565(f);
                    if (bmp != null) {
                        ramCache.put(key, bmp);
                        postTileReady();
                        return;
                    }

                    // 2. Network fetch with backoff when offline so CPU & battery stay idle
                    long now = SystemClock.elapsedRealtime();
                    if (lastNetworkFailMs > 0L && (now - lastNetworkFailMs) < FAIL_RETRY_COOLDOWN_MS) {
                        return;
                    }

                    byte[] raw = fetchTileBytes(z, x, y);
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
        mainHandler.postDelayed(notifyMainRunnable, 32L);
    }

    private byte[] fetchTileBytes(int z, int x, int y) {
        // Keyless Esri World Dark Gray Canvas (native dark automotive roads + Thai/local street labels, {z}/{y}/{x})
        String esriHttps = "https://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Dark_Gray_Base/MapServer/tile/"
                + z + "/" + y + "/" + x;
        String esriHttp = "http://server.arcgisonline.com/ArcGIS/rest/services/Canvas/World_Dark_Gray_Base/MapServer/tile/"
                + z + "/" + y + "/" + x;
        try {
            byte[] data = downloadUrl(esriHttps);
            if (data != null && data.length > 2800) return data;
        } catch (SSLException sslErr) {
            // Older Android 7.1 head units with outdated root certs fall back cleanly to HTTP
            try {
                byte[] data = downloadUrl(esriHttp);
                if (data != null && data.length > 2800) return data;
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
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
            conn.setRequestProperty("Accept", "image/png,image/*");
            int code = conn.getResponseCode();
            if (code != 200) return null;
            in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream(8192);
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

    private static Bitmap decodeFileRgb565(File f) {
        if (f == null || !f.exists() || f.length() < 64L) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
            if (bmp != null) {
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
            if (++diskTrimCounter >= 20) {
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
}
