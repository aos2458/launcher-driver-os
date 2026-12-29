package com.rustcar.launcher;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.util.Locale;

/**
 * Hardware RAM profile auto-detector and Live Wallpaper preference store.
 *
 * Targets Android 7.1+ (API 25+) car head units including ultra-low-RAM 512MB–1GB devices:
 * - Low RAM Profile (<= 1200 MB RAM or ActivityManager.isLowRamDevice()):
 *     30 FPS default, 0.25x GL resolution scale, RGB_565 (5-6-5-0), 640x360 @ 24-30fps ~900kbps H.264 Baseline,
 *     aggressive GL/MediaPlayer teardown in onStop().
 * - Standard Profile (> 1200 MB RAM):
 *     60 FPS default, 0.50x GL resolution scale, RGB_888 (8-8-8-0), 1280x720 @ 30-60fps ~2.5Mbps H.264.
 */
public final class WallpaperProfileManager {

    public static final int SOURCE_SHADER = 0;
    public static final int SOURCE_VIDEO = 1;

    private static final long LOW_RAM_THRESHOLD_MB = 1200L;
    private static final String PREFS_NAME = "driveos_live_wallpaper_prefs";
    private static final String KEY_ENABLED = "live_wp_enabled";
    private static final String KEY_SOURCE = "live_wp_source";
    private static final String KEY_FPS = "live_wp_fps";

    public static final class Profile {
        public final long totalRamMb;
        public final boolean isLowRam;
        public final int defaultFps;
        public final float glResolutionScale;
        public final boolean useRgb565;
        public final int videoWidth;
        public final int videoHeight;
        public final int videoFps;
        public final int videoBitrate;
        public final boolean destroyOnStop;
        public final String shortLabel;

        Profile(long totalRamMb,
                boolean isLowRam,
                int defaultFps,
                float glResolutionScale,
                boolean useRgb565,
                int videoWidth,
                int videoHeight,
                int videoFps,
                int videoBitrate,
                boolean destroyOnStop,
                String shortLabel) {
            this.totalRamMb = totalRamMb;
            this.isLowRam = isLowRam;
            this.defaultFps = defaultFps;
            this.glResolutionScale = glResolutionScale;
            this.useRgb565 = useRgb565;
            this.videoWidth = videoWidth;
            this.videoHeight = videoHeight;
            this.videoFps = videoFps;
            this.videoBitrate = videoBitrate;
            this.destroyOnStop = destroyOnStop;
            this.shortLabel = shortLabel;
        }
    }

    private WallpaperProfileManager() {}

    public static Profile detect(Context context) {
        long totalRamMb = 1024L;
        boolean lowRamFlag = false;
        try {
            ActivityManager am = (ActivityManager) context.getApplicationContext()
                    .getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                if (mi.totalMem > 0L) {
                    totalRamMb = mi.totalMem / (1024L * 1024L);
                }
                lowRamFlag = am.isLowRamDevice();
            }
        } catch (Throwable ignored) {}

        boolean isLowRam = lowRamFlag || totalRamMb <= LOW_RAM_THRESHOLD_MB;
        String ramText = formatRam(totalRamMb);
        if (isLowRam) {
            return new Profile(
                    totalRamMb,
                    true,
                    30,
                    0.25f,
                    true,
                    640,
                    360,
                    24,
                    900_000,
                    true,
                    "Low-RAM · 360p (" + ramText + ")"
            );
        }
        return new Profile(
                totalRamMb,
                false,
                60,
                0.50f,
                false,
                1280,
                720,
                30,
                2_500_000,
                false,
                "Standard · 720p (" + ramText + ")"
        );
    }

    private static String formatRam(long mb) {
        if (mb < 1024L) {
            return mb + "MB";
        }
        double gb = mb / 1024.0;
        if (gb < 1.95) {
            return String.format(Locale.US, "%.1fGB", gb);
        }
        return Math.round(gb) + "GB";
    }

    public static File getOptimizedVideoFile(Context context) {
        return new File(context.getApplicationContext().getFilesDir(), "live_wp_video.mp4");
    }

    public static File getThumbnailFile(Context context) {
        return new File(context.getApplicationContext().getFilesDir(), "live_wp_thumb.jpg");
    }

    public static boolean hasOptimizedVideo(Context context) {
        File f = getOptimizedVideoFile(context);
        return f.isFile() && f.length() > 4096L;
    }

    public static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static void saveState(Context context, boolean enabled, int source, int fps) {
        try {
            prefs(context).edit()
                    .putBoolean(KEY_ENABLED, enabled)
                    .putInt(KEY_SOURCE, source == SOURCE_VIDEO ? SOURCE_VIDEO : SOURCE_SHADER)
                    .putInt(KEY_FPS, fps <= 30 ? 30 : 60)
                    .apply();
        } catch (Throwable ignored) {}
    }

    public static boolean loadEnabled(Context context) {
        return prefs(context).getBoolean(KEY_ENABLED, false);
    }

    public static int loadSource(Context context) {
        return prefs(context).getInt(KEY_SOURCE, SOURCE_SHADER);
    }

    public static int loadFps(Context context, Profile profile) {
        int def = (profile != null) ? profile.defaultFps : 30;
        int saved = prefs(context).getInt(KEY_FPS, def);
        return (saved == 30 || saved == 60) ? saved : def;
    }
}
