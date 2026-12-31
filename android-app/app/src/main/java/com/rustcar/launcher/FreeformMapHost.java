package com.rustcar.launcher;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.View;
import android.widget.Toast;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;

/**
 * Built-in Zero-Root Freeform Window Map Host for Android 7.1-16 (best on Android 10-15).
 *
 * Launches the REAL Google Maps, iGO, Waze, Sygic, or other selected GPS app cropped directly
 * into the exact screen coordinates of Mini Map (Page 1 Mode 3) or Page 3 (3/3) using Android's
 * standard `ActivityOptions.setLaunchBounds(Rect)` + `WINDOWING_MODE_FREEFORM` (no Root, no ADB).
 *
 * Zero-loop & safety guarantees:
 * - Tracks host resume timestamps so dismissing/closing the GPS app NEVER triggers a relaunch loop.
 * - Exposes `applyFullscreenWindowing(ActivityOptions)` so tapping "[ ] Full screen" always snaps
 *   the GPS task cleanly back to full-screen (`WINDOWING_MODE_FULLSCREEN = 1`).
 * - Provides a one-time non-root setup helper linking directly to Android Developer Options
 *   ("Enable freeform windows") when the ROM has not enabled Freeform yet.
 */
public final class FreeformMapHost {

    private static final String PREFS_NAME = "driveos_freeform_prefs";
    private static final String KEY_PROMPT_ACK = "freeform_setup_ack_v1";

    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final int WINDOWING_MODE_FREEFORM = 5;
    private static final long AUTO_COOLDOWN_AFTER_RESUME_MS = 3800L;
    private static final long LAUNCH_DEBOUNCE_MS = 650L;

    private final int[] locBuf = new int[2];
    private long lastResumeElapsedMs = 0L;
    private long lastLaunchElapsedMs = 0L;
    private AlertDialog activeSetupDialog;

    public void onHostResumed() {
        lastResumeElapsedMs = SystemClock.uptimeMillis();
    }

    public boolean canAutoLaunchOnPage3Arrival(Context ctx) {
        if (!isFreeformLikelyEnabled(ctx)) return false;
        long now = SystemClock.uptimeMillis();
        return (now - lastResumeElapsedMs) > AUTO_COOLDOWN_AFTER_RESUME_MS
                && (now - lastLaunchElapsedMs) > 2500L;
    }

    public void dismissDialog() {
        AlertDialog d = activeSetupDialog;
        activeSetupDialog = null;
        if (d != null) {
            try { d.dismiss(); } catch (Throwable ignored) {}
        }
    }

    public static boolean isFreeformLikelyEnabled(Context ctx) {
        if (ctx == null || Build.VERSION.SDK_INT < 24) return false;
        try {
            PackageManager pm = ctx.getPackageManager();
            if (pm != null && pm.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)) {
                return true;
            }
        } catch (Throwable ignored) {}
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (cr != null) {
                if (Settings.Global.getInt(cr, "enable_freeform_support", 0) == 1) return true;
                if (Settings.Global.getInt(cr, "development_enable_freeform_windows_support", 0) == 1) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    public static boolean isSetupPromptAcknowledged(Context ctx) {
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return sp.getBoolean(KEY_PROMPT_ACK, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void markSetupPromptAcknowledged(Context ctx) {
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            sp.edit().putBoolean(KEY_PROMPT_ACK, true).apply();
        } catch (Throwable ignored) {}
    }

    public static void openDeveloperOptions(Activity activity) {
        if (activity == null) return;
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(i);
            return;
        } catch (Throwable ignored) {}
        try {
            Intent fallback = new Intent(Settings.ACTION_SETTINGS);
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(fallback);
        } catch (Throwable ignored) {}
    }

    public void showSetupHelperDialog(final Activity activity, final Runnable onTryNow) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        dismissDialog();
        try {
            AlertDialog.Builder b = new AlertDialog.Builder(
                    activity, android.R.style.Theme_DeviceDefault_Dialog_Alert);
            b.setTitle("โหมด Freeform (ฝังแอพในกรอบ · ไม่ต้อง Root)");
            b.setMessage(
                    "เพื่อให้ Google Maps / iGO เปิดลงในกรอบ Mini Map และหน้า 3 โดยไม่ต้อง Root:\n\n"
                            + "1. เข้า 'ตัวเลือกนักพัฒนา' (Developer Options)\n"
                            + "2. เปิดสวิตช์ 'เปิดใช้การรองรับหน้าต่างรูปแบบอิสระ' (Enable freeform windows)\n"
                            + "3. รีสตาร์ทจอ 1 ครั้ง (สำหรับบางรุ่น)\n\n"
                            + "หมายเหตุ: จอ Android จีนบางรุ่นเปิด Freeform มาจากโรงงานแล้ว สามารถกด 'ลองเปิดในกรอบเลย' เพื่อทดสอบได้ทันที");
            b.setCancelable(true);
            b.setPositiveButton("ลองเปิดในกรอบเลย", (dlg, which) -> {
                markSetupPromptAcknowledged(activity);
                dlg.dismiss();
                if (onTryNow != null) onTryNow.run();
            });
            b.setNeutralButton("เปิด Developer Options", (dlg, which) -> {
                dlg.dismiss();
                openDeveloperOptions(activity);
            });
            b.setNegativeButton("ปิด", (dlg, which) -> {
                markSetupPromptAcknowledged(activity);
                dlg.dismiss();
            });
            activeSetupDialog = b.create();
            activeSetupDialog.show();
        } catch (Throwable ignored) {
            if (onTryNow != null) onTryNow.run();
        }
    }

    /**
     * Resets an ActivityOptions instance back to full-screen windowing mode so that tapping
     * "[ ] Full screen" always expands a GPS app that was previously opened in a Freeform frame.
     */
    public static void applyFullscreenWindowing(ActivityOptions opts) {
        if (opts == null || Build.VERSION.SDK_INT < 24) return;
        try {
            opts.setLaunchBounds(null);
        } catch (Throwable ignored) {}
        try {
            Method m = ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class);
            m.invoke(opts, WINDOWING_MODE_FULLSCREEN);
        } catch (Throwable ignored) {}
    }

    public boolean launchInFrame(
            Activity activity,
            View anchorView,
            RectF localBounds,
            String mapPkg,
            String mapLabel,
            NativeRouteManager.ActiveRoute activeRoute,
            boolean isAutoTrigger) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;
        if (anchorView == null || localBounds == null || localBounds.width() < 60f || localBounds.height() < 60f) {
            return false;
        }
        long now = SystemClock.uptimeMillis();
        if ((now - lastLaunchElapsedMs) < LAUNCH_DEBOUNCE_MS) {
            return false;
        }

        String targetPkg = resolveTargetMapPackage(activity, mapPkg);
        if (targetPkg.isEmpty()) {
            if (!isAutoTrigger) {
                try {
                    Toast.makeText(activity, "ไม่พบแอพแผนที่ — เลือกแอพ GPS ใน Settings -> Display", Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {}
            }
            return false;
        }

        Rect screenBounds = computeScreenBounds(activity, anchorView, localBounds);
        Intent launchIntent = buildFreeformMapIntent(activity, targetPkg, activeRoute);
        if (launchIntent == null) {
            if (!isAutoTrigger) {
                try {
                    Toast.makeText(activity, "เปิดแอพ " + safeLabel(mapLabel) + " ไม่ได้", Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {}
            }
            return false;
        }

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= 24) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
        }

        // Primary path: ActivityOptions.setLaunchBounds(screenBounds) + WINDOWING_MODE_FREEFORM (5)
        Bundle optsBundle = buildFreeformOptionsBundle(screenBounds, true);
        try {
            lastLaunchElapsedMs = now;
            if (optsBundle != null) {
                activity.startActivity(launchIntent, optsBundle);
            } else {
                activity.startActivity(launchIntent);
            }
            try { activity.overridePendingTransition(android.R.anim.fade_in, 0); } catch (Throwable ignored) {}
            return true;
        } catch (Throwable primaryErr) {
            // Fallback: public setLaunchBounds(screenBounds) only (no hidden setLaunchWindowingMode)
            Bundle safeBundle = buildFreeformOptionsBundle(screenBounds, false);
            try {
                lastLaunchElapsedMs = now;
                if (safeBundle != null) {
                    activity.startActivity(launchIntent, safeBundle);
                } else {
                    activity.startActivity(launchIntent);
                }
                return true;
            } catch (Throwable secondErr) {
                if (!isAutoTrigger) {
                    try {
                        Toast.makeText(activity,
                                "ROM บล็อก Freeform (" + secondErr.getClass().getSimpleName() + ") — ใช้แผนที่ Native 60 FPS",
                                Toast.LENGTH_LONG).show();
                    } catch (Throwable ignored) {}
                }
                return false;
            }
        }
    }

    private Rect computeScreenBounds(Activity activity, View anchorView, RectF localBounds) {
        anchorView.getLocationOnScreen(locBuf);
        DisplayMetrics dm = activity.getResources().getDisplayMetrics();
        int dispW = Math.max(800, dm.widthPixels);
        int dispH = Math.max(480, dm.heightPixels);
        int inset = Math.max(2, Math.round(2f * dm.density));

        int l = locBuf[0] + Math.round(localBounds.left) + inset;
        int t = locBuf[1] + Math.round(localBounds.top) + inset;
        int r = locBuf[0] + Math.round(localBounds.right) - inset;
        int b = locBuf[1] + Math.round(localBounds.bottom) - inset;

        // Enforce safe minimum Freeform window dimensions so Google Maps / iGO never crash on tiny frames
        int minW = Math.min(dispW - 24, Math.max(300, Math.round(260f * dm.density)));
        int minH = Math.min(dispH - 24, Math.max(200, Math.round(180f * dm.density)));
        if ((r - l) < minW) {
            int cx = (l + r) / 2;
            l = cx - minW / 2;
            r = l + minW;
        }
        if ((b - t) < minH) {
            int cy = (t + b) / 2;
            t = cy - minH / 2;
            b = t + minH;
        }

        if (l < 0) { r -= l; l = 0; }
        if (t < 0) { b -= t; t = 0; }
        if (r > dispW) { l = Math.max(0, l - (r - dispW)); r = dispW; }
        if (b > dispH) { t = Math.max(0, t - (b - dispH)); b = dispH; }
        return new Rect(l, t, Math.max(l + 64, r), Math.max(t + 64, b));
    }

    private static Bundle buildFreeformOptionsBundle(Rect screenBounds, boolean includeWindowingMode) {
        if (Build.VERSION.SDK_INT < 24) return null;
        try {
            ActivityOptions opts = ActivityOptions.makeBasic();
            opts.setLaunchBounds(screenBounds);
            if (includeWindowingMode) {
                try {
                    Method m = ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class);
                    m.invoke(opts, WINDOWING_MODE_FREEFORM);
                } catch (Throwable ignored) {}
            }
            return opts.toBundle();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String resolveTargetMapPackage(Context ctx, String mapPkg) {
        if (mapPkg != null && !mapPkg.trim().isEmpty()) {
            return mapPkg.trim();
        }
        try {
            ctx.getPackageManager().getPackageInfo("com.google.android.apps.maps", 0);
            return "com.google.android.apps.maps";
        } catch (Throwable ignored) {}
        return "";
    }

    private static Intent buildFreeformMapIntent(
            Context ctx, String pkg, NativeRouteManager.ActiveRoute activeRoute) {
        PackageManager pm = ctx.getPackageManager();
        if (activeRoute != null) {
            try {
                Intent navIntent = null;
                if ("com.google.android.apps.maps".equals(pkg)) {
                    navIntent = new Intent(Intent.ACTION_VIEW,
                            Uri.parse(String.format(Locale.US, "google.navigation:q=%.6f,%.6f",
                                    activeRoute.destLat, activeRoute.destLon)));
                    navIntent.setPackage(pkg);
                    if (pm.resolveActivity(navIntent, 0) == null) navIntent = null;
                } else if ("com.waze".equals(pkg)) {
                    navIntent = new Intent(Intent.ACTION_VIEW,
                            Uri.parse(String.format(Locale.US, "https://waze.com/ul?ll=%.6f,%.6f&navigate=yes",
                                    activeRoute.destLat, activeRoute.destLon)));
                    navIntent.setPackage(pkg);
                    if (pm.resolveActivity(navIntent, 0) == null) navIntent = null;
                }
                if (navIntent == null) {
                    String enc = (activeRoute.destName != null && !activeRoute.destName.isEmpty())
                            ? Uri.encode(activeRoute.destName) : "";
                    String geo = enc.isEmpty()
                            ? String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f",
                                    activeRoute.destLat, activeRoute.destLon, activeRoute.destLat, activeRoute.destLon)
                            : String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f(%s)",
                                    activeRoute.destLat, activeRoute.destLon, activeRoute.destLat, activeRoute.destLon, enc);
                    navIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(geo));
                    navIntent.setPackage(pkg);
                    if (pm.resolveActivity(navIntent, 0) == null) navIntent = null;
                }
                if (navIntent != null) return navIntent;
            } catch (Throwable ignored) {}
        }

        Intent i = null;
        try {
            i = pm.getLaunchIntentForPackage(pkg);
            if (i == null) {
                i = pm.getLeanbackLaunchIntentForPackage(pkg);
            }
            if (i == null) {
                LauncherApps la = (LauncherApps) ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE);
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
        return i;
    }

    private static String safeLabel(String mapLabel) {
        return (mapLabel != null && !mapLabel.trim().isEmpty()) ? mapLabel.trim() : "GPS App";
    }
}
