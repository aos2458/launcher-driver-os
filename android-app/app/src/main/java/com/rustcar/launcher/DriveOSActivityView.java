package com.rustcar.launcher;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.view.InputEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * Built-in Custom ActivityView for DriveOS Launcher (beta 4, pure Java 8, minSdk 25 -> targetSdk 34).
 *
 * Self-contained 3-backend cascade that works across Android 8–15 car head units:
 *  1. OEM AOSP `android.app.ActivityView` (Android 9-11 OEM head units that unlocked ActivityView)
 *  2. Built-in Custom `VirtualDisplay` + `SurfaceView` + `ActivityOptions.setLaunchDisplayId`
 *     + direct `InputManager.injectInputEvent` (Android 8-15 unlocked OEM ROMs & `/system/priv-app`)
 *  3. Built-in Custom `VirtualDisplay` + persistent Root (`su`) shell bridge (`am start --display`
 *     + `input -d <id> tap/swipe`, Android 10-15 rooted head units / Magisk / engineering `su`)
 *
 * Safety & Zero-Bounce Guarantees:
 * - On Android 10+, always checks `ActivityManager.isActivityStartAllowedOnDisplay()` BEFORE calling
 *   direct `startActivity` so locked ROMs NEVER accidentally bounce Google Maps fullscreen on Display 0!
 * - On Android 8-9, only attempts direct launch when the VirtualDisplay was created with TRUSTED flags.
 * - Strict `[A-Za-z0-9_.$]+` validation on package/component names before any shell execution.
 * - Cleanly releases all VirtualDisplays, Surfaces, and background shell processes on stop/fallback/destroy.
 */
public final class DriveOSActivityView extends FrameLayout {

    public static final int BACKEND_NONE = 0;
    public static final int BACKEND_OEM_AOSP_AV = 1;
    public static final int BACKEND_CUSTOM_VD_DIRECT = 2;
    public static final int BACKEND_CUSTOM_VD_ROOT = 3;

    public interface StateCallback {
        void onReady(DriveOSActivityView view, int displayId, int backend, String backendBadge);
        void onActivityLaunched(DriveOSActivityView view, String packageName, int backend, String backendBadge);
        void onFailed(DriveOSActivityView view, String reasonMessage);
    }

    private static final int VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH = 1 << 6;
    private static final int VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    private static final int VIRTUAL_DISPLAY_FLAG_TRUSTED = 1 << 10;
    private static final int VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP = 1 << 11;
    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private static final int INJECT_INPUT_EVENT_MODE_ASYNC = 0;

    private static final long OEM_POLL_INTERVAL_MS = 120L;
    private static final int OEM_POLL_MAX_TRIES = 15; // ~1.8s -> cascade to Custom VirtualDisplay!
    private static final long ROOT_PROBE_TIMEOUT_MS = 1800L;
    private static final Pattern SAFE_COMPONENT_PART = Pattern.compile("^[A-Za-z0-9_.$]+$");

    private static final String[] SU_CANDIDATES = {
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/vendor/bin/su",
            "/data/adb/magisk/magisk",
            "su"
    };

    // Cached once found; cleared if user explicitly re-arms Built-in AV after granting Root
    private static volatile boolean rootProbed = false;
    private static volatile String cachedSuPath = null;

    public static synchronized void resetRootProbeCache() {
        rootProbed = false;
        cachedSuPath = null;
    }

    private final StateCallback callback;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService bgExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "DriveOS-ActivityView-BG");
        t.setDaemon(true);
        return t;
    });
    private final int touchSlopPx;
    private final int screenDpi;

    private volatile boolean released = false;
    private int activeBackend = BACKEND_NONE;
    private String pendingPackage = "";
    private String pendingLabel = "Google Maps";
    private String launchedPackage = "";
    private boolean activityLaunched = false;

    // --- Backend 1: OEM AOSP `android.app.ActivityView` ---
    private ViewGroup oemActivityView;
    private Method mOemStartActivity;
    private Method mOemGetVirtualDisplayId;
    private Method mOemOnLocationChanged;
    private Method mOemRelease;
    private Field fOemVirtualDisplay;
    private Field fOemTaskEmbedder;
    private boolean oemTried = false;
    private boolean oemReady = false;
    private int oemPollCount = 0;

    // --- Backend 2 & 3: Built-in Custom `VirtualDisplay` + `SurfaceView` ---
    private SurfaceView customSurfaceView;
    private VirtualDisplay customVirtualDisplay;
    private int customDisplayId = -1;
    private int customVdWidth = 0;
    private int customVdHeight = 0;
    private boolean customVdTrusted = false;
    private boolean customLaunchPending = false;
    private boolean directTouchSupported = true;

    // Reflected InputManager / InputEvent.setDisplayId for Backend 2 direct touch
    private Object inputManagerInstance;
    private Method mInjectInputEvent;
    private Method mSetInputDisplayId;
    private boolean inputReflectInitialized = false;

    // Persistent root shell for Backend 3 (`am start --display` + `input -d`)
    private Process rootShellProc;
    private BufferedWriter rootShellWriter;

    // Touch gesture tracking for Backend 3 fallback (`input -d <id> tap/swipe`)
    private float touchDownX = 0f;
    private float touchDownY = 0f;
    private long touchDownMs = 0L;
    private boolean trackingTouch = false;

    private final Runnable oemReadyPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (released || oemActivityView == null || activeBackend != BACKEND_OEM_AOSP_AV) {
                return;
            }
            int dispId = queryOemVirtualDisplayId();
            if (dispId > 0) {
                oemReady = true;
                notifyOemLocationChangedSafe();
                if (callback != null) {
                    callback.onReady(DriveOSActivityView.this, dispId, BACKEND_OEM_AOSP_AV, "AV · OEM");
                }
                launchPendingOnOemActivityView();
                return;
            }
            oemPollCount++;
            if (oemPollCount >= OEM_POLL_MAX_TRIES) {
                // OEM ActivityView timed out -> seamlessly cascade to our Built-in Custom VirtualDisplay!
                cascadeFromOemToCustomVd("OEM ActivityView timeout");
                return;
            }
            mainHandler.postDelayed(this, OEM_POLL_INTERVAL_MS);
        }
    };

    public DriveOSActivityView(Context context, StateCallback callback) {
        super(context);
        this.callback = callback;
        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        this.screenDpi = Math.max(120, dm.densityDpi);
        this.touchSlopPx = Math.max(8, ViewConfiguration.get(context).getScaledTouchSlop());
        setBackgroundColor(Color.TRANSPARENT);
    }

    public void initializeEngine() {
        if (released) return;
        if (activeBackend != BACKEND_NONE) return;

        // Stage 1: On Android 9-11, prefer OEM `android.app.ActivityView` if ROM provides it
        if (!oemTried && Build.VERSION.SDK_INT >= 28 && Build.VERSION.SDK_INT <= 30) {
            oemTried = true;
            if (tryStartOemActivityView()) {
                return;
            }
        }

        // Stage 2 & 3: Built-in Custom VirtualDisplay + SurfaceView Engine (Android 8-16!)
        startCustomVirtualDisplayEngine();
    }

    public void setTargetApp(String packageName, String label) {
        String cleanPkg = (packageName != null) ? packageName.trim() : "";
        String cleanLbl = (label != null && !label.trim().isEmpty()) ? label.trim() : "Google Maps";
        if (cleanPkg.isEmpty()) {
            cleanPkg = resolveDefaultMapPackage();
        }
        boolean changed = !cleanPkg.equals(pendingPackage);
        pendingPackage = cleanPkg;
        pendingLabel = cleanLbl;
        if (changed) {
            activityLaunched = false;
            launchedPackage = "";
        }
        if (released || cleanPkg.isEmpty()) return;

        if (activeBackend == BACKEND_OEM_AOSP_AV && oemReady) {
            launchPendingOnOemActivityView();
        } else if ((activeBackend == BACKEND_CUSTOM_VD_DIRECT || activeBackend == BACKEND_CUSTOM_VD_ROOT)
                && customDisplayId > 0) {
            launchPendingOnCustomVirtualDisplay();
        }
    }

    public boolean isShowingEmbeddedApp() {
        return !released && activeBackend != BACKEND_NONE && activityLaunched;
    }

    public int getActiveBackend() {
        return activeBackend;
    }

    public String getActiveBackendBadge() {
        switch (activeBackend) {
            case BACKEND_OEM_AOSP_AV:
                return "AV · OEM";
            case BACKEND_CUSTOM_VD_DIRECT:
                return "AV · Direct";
            case BACKEND_CUSTOM_VD_ROOT:
                return "AV · Root";
            default:
                return "";
        }
    }

    public int getVirtualDisplayId() {
        if (activeBackend == BACKEND_OEM_AOSP_AV) {
            return queryOemVirtualDisplayId();
        }
        return customDisplayId;
    }

    public void onLocationChangedSafe() {
        if (released) return;
        if (activeBackend == BACKEND_OEM_AOSP_AV) {
            notifyOemLocationChangedSafe();
        }
    }

    public void onHostHidden() {
        mainHandler.removeCallbacks(oemReadyPollRunnable);
        trackingTouch = false;
    }

    public void onHostVisible() {
        if (released) return;
        if (activeBackend == BACKEND_OEM_AOSP_AV && oemActivityView != null && !oemReady) {
            oemPollCount = 0;
            mainHandler.removeCallbacks(oemReadyPollRunnable);
            mainHandler.postDelayed(oemReadyPollRunnable, 90L);
        } else if (activeBackend == BACKEND_OEM_AOSP_AV && oemReady) {
            notifyOemLocationChangedSafe();
            launchPendingOnOemActivityView();
        } else if ((activeBackend == BACKEND_CUSTOM_VD_DIRECT || activeBackend == BACKEND_CUSTOM_VD_ROOT)
                && customDisplayId > 0 && !activityLaunched) {
            launchPendingOnCustomVirtualDisplay();
        }
    }

    public void release() {
        if (released) return;
        released = true;
        mainHandler.removeCallbacks(oemReadyPollRunnable);
        releaseOemActivityViewOnly();
        releaseCustomVirtualDisplayOnly();
        closeRootShellAsync();
        try {
            bgExec.shutdownNow();
        } catch (Throwable ignored) {}
        activeBackend = BACKEND_NONE;
        activityLaunched = false;
        launchedPackage = "";
    }

    // =========================================================================
    // STAGE 1: OEM AOSP `android.app.ActivityView` (Android 9-11)
    // =========================================================================

    private boolean tryStartOemActivityView() {
        try {
            Class<?> avClass = Class.forName("android.app.ActivityView");
            Object instance = instantiateOemActivityView(avClass, getContext());
            if (!(instance instanceof ViewGroup)) {
                return false;
            }
            ViewGroup av = (ViewGroup) instance;
            mOemStartActivity = avClass.getMethod("startActivity", Intent.class);
            mOemGetVirtualDisplayId = findOptionalMethod(avClass, "getVirtualDisplayId");
            mOemOnLocationChanged = findOptionalMethod(avClass, "onLocationChanged");
            mOemRelease = findOptionalMethod(avClass, "release");
            fOemVirtualDisplay = findOptionalField(avClass, "mVirtualDisplay");
            fOemTaskEmbedder = findOptionalField(avClass, "mTaskEmbedder");

            configureChildSurfaceViews(av);
            oemActivityView = av;
            oemReady = false;
            oemPollCount = 0;
            activeBackend = BACKEND_OEM_AOSP_AV;

            addView(av, new LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mainHandler.removeCallbacks(oemReadyPollRunnable);
            mainHandler.postDelayed(oemReadyPollRunnable, 90L);
            return true;
        } catch (Throwable ignored) {
            releaseOemActivityViewOnly();
            return false;
        }
    }

    private static Object instantiateOemActivityView(Class<?> avClass, Context ctx) throws Exception {
        try {
            Constructor<?> c1 = avClass.getConstructor(Context.class);
            return c1.newInstance(ctx);
        } catch (NoSuchMethodException ignored) {}
        try {
            Constructor<?> c3 = avClass.getConstructor(Context.class, AttributeSet.class, int.class);
            return c3.newInstance(ctx, null, 0);
        } catch (NoSuchMethodException ignored) {}
        Constructor<?> c4 = avClass.getConstructor(Context.class, AttributeSet.class, int.class, boolean.class);
        return c4.newInstance(ctx, null, 0, false);
    }

    private int queryOemVirtualDisplayId() {
        if (oemActivityView == null) return -1;
        if (mOemGetVirtualDisplayId != null) {
            try {
                Object res = mOemGetVirtualDisplayId.invoke(oemActivityView);
                if (res instanceof Integer) return (Integer) res;
            } catch (Throwable ignored) {}
        }
        if (fOemVirtualDisplay != null) {
            try {
                Object vd = fOemVirtualDisplay.get(oemActivityView);
                if (vd instanceof VirtualDisplay && ((VirtualDisplay) vd).getDisplay() != null) {
                    return ((VirtualDisplay) vd).getDisplay().getDisplayId();
                }
            } catch (Throwable ignored) {}
        }
        if (fOemTaskEmbedder != null) {
            try {
                Object te = fOemTaskEmbedder.get(oemActivityView);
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

    private void notifyOemLocationChangedSafe() {
        if (oemActivityView == null || mOemOnLocationChanged == null) return;
        try {
            mOemOnLocationChanged.invoke(oemActivityView);
        } catch (Throwable ignored) {}
    }

    private void launchPendingOnOemActivityView() {
        if (released || oemActivityView == null || mOemStartActivity == null || !oemReady) return;
        if (pendingPackage == null || pendingPackage.isEmpty()) return;
        if (activityLaunched && pendingPackage.equals(launchedPackage)) return;
        Intent launch = buildEmbeddedLaunchIntent(pendingPackage);
        if (launch == null) return;
        try {
            mOemStartActivity.invoke(oemActivityView, launch);
            activityLaunched = true;
            launchedPackage = pendingPackage;
            notifyOemLocationChangedSafe();
            if (callback != null) {
                callback.onActivityLaunched(this, pendingPackage, BACKEND_OEM_AOSP_AV, "AV · OEM");
            }
        } catch (Throwable t) {
            Throwable root = unwrapInvocation(t);
            cascadeFromOemToCustomVd(root.getClass().getSimpleName());
        }
    }

    private void cascadeFromOemToCustomVd(String oemErr) {
        releaseOemActivityViewOnly();
        activeBackend = BACKEND_NONE;
        activityLaunched = false;
        launchedPackage = "";
        if (!released) {
            startCustomVirtualDisplayEngine();
        }
    }

    private void releaseOemActivityViewOnly() {
        mainHandler.removeCallbacks(oemReadyPollRunnable);
        ViewGroup av = oemActivityView;
        oemActivityView = null;
        oemReady = false;
        if (av != null) {
            try {
                if (mOemRelease != null) mOemRelease.invoke(av);
            } catch (Throwable ignored) {}
            try {
                removeView(av);
            } catch (Throwable ignored) {}
        }
    }

    // =========================================================================
    // STAGE 2 & 3: BUILT-IN CUSTOM `VirtualDisplay` + `SurfaceView` ENGINE
    // =========================================================================

    private void startCustomVirtualDisplayEngine() {
        if (released) return;
        if (Build.VERSION.SDK_INT < 26) {
            failEngine("Built-in ActivityView ต้องใช้ Android 8.0+ (เครื่องนี้ Android "
                    + Build.VERSION.RELEASE + ") — ใช้แผนที่ Native 60 FPS");
            return;
        }
        if (customSurfaceView != null) return;

        activeBackend = BACKEND_CUSTOM_VD_DIRECT;
        SurfaceView sv = new SurfaceView(getContext());
        sv.setZOrderOnTop(false);
        sv.setZOrderMediaOverlay(false);
        sv.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                if (released) return;
                int w = Math.max(256, sv.getWidth());
                int h = Math.max(180, sv.getHeight());
                attachOrCreateCustomVirtualDisplay(holder.getSurface(), w, h);
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                if (released || width < 64 || height < 64) return;
                attachOrCreateCustomVirtualDisplay(holder.getSurface(), width, height);
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                if (customVirtualDisplay != null) {
                    try {
                        customVirtualDisplay.setSurface(null);
                    } catch (Throwable ignored) {}
                }
            }
        });
        sv.setOnTouchListener((v, ev) -> handleCustomVdTouchEvent(ev));
        customSurfaceView = sv;
        addView(sv, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void attachOrCreateCustomVirtualDisplay(Surface surface, int w, int h) {
        if (released || surface == null || !surface.isValid()) return;
        int safeW = Math.max(200, w);
        int safeH = Math.max(160, h);
        // Slightly compact logical DPI inside Mini Map so maps show readable controls
        int targetDpi = (safeW < 560) ? Math.max(120, Math.round(screenDpi * 0.78f)) : screenDpi;

        if (customVirtualDisplay != null) {
            try {
                if (safeW != customVdWidth || safeH != customVdHeight) {
                    customVdWidth = safeW;
                    customVdHeight = safeH;
                    customVirtualDisplay.resize(safeW, safeH, targetDpi);
                }
                customVirtualDisplay.setSurface(surface);
                if (!activityLaunched && pendingPackage != null && !pendingPackage.isEmpty()) {
                    launchPendingOnCustomVirtualDisplay();
                }
                return;
            } catch (Throwable ignored) {
                releaseVirtualDisplayHandleOnly();
            }
        }

        DisplayManager dm = (DisplayManager) getContext().getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null) {
            failEngine("ไม่พบ DisplayManager สำหรับสร้าง VirtualDisplay — ใช้แผนที่ Native 60 FPS");
            return;
        }

        // Permission-aware flag cascade: highest capability first, guaranteed safe downgrade
        final int[] flagCascade = {
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                        | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                        | VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL
                        | VIRTUAL_DISPLAY_FLAG_TRUSTED
                        | VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH
                        | VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                        | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                        | VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL
                        | VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                        | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
                        | VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
                        | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        };

        VirtualDisplay created = null;
        boolean trusted = false;
        Throwable lastErr = null;
        for (int i = 0; i < flagCascade.length; i++) {
            try {
                created = dm.createVirtualDisplay(
                        "DriveOS-ActivityView",
                        safeW,
                        safeH,
                        targetDpi,
                        surface,
                        flagCascade[i]);
                if (created != null && created.getDisplay() != null) {
                    trusted = (i == 0);
                    break;
                }
            } catch (Throwable t) {
                lastErr = t;
            }
        }

        if (created == null || created.getDisplay() == null) {
            String errName = (lastErr != null) ? lastErr.getClass().getSimpleName() : "NullDisplay";
            failEngine("Built-in ActivityView สร้าง VirtualDisplay ไม่สำเร็จ (" + errName
                    + ") — กลับใช้แผนที่ Native 60 FPS");
            return;
        }

        customVirtualDisplay = created;
        customDisplayId = created.getDisplay().getDisplayId();
        customVdWidth = safeW;
        customVdHeight = safeH;
        customVdTrusted = trusted;

        if (callback != null) {
            callback.onReady(this, customDisplayId, activeBackend, getActiveBackendBadge());
        }
        launchPendingOnCustomVirtualDisplay();
    }

    private void launchPendingOnCustomVirtualDisplay() {
        if (released || customDisplayId <= 0 || customLaunchPending) return;
        final String pkg = (pendingPackage != null && !pendingPackage.isEmpty())
                ? pendingPackage : resolveDefaultMapPackage();
        if (pkg.isEmpty()) return;
        if (activityLaunched && pkg.equals(launchedPackage)) return;

        final Intent launch = buildEmbeddedLaunchIntent(pkg);
        if (launch == null) {
            failEngine("ไม่พบแอพนำทาง " + pendingLabel + " ในเครื่อง — ใช้แผนที่ Native 60 FPS");
            return;
        }

        // Path 2A: Direct Android `ActivityOptions.setLaunchDisplayId` (ZERO accidental fullscreen bounce!)
        if (canLaunchDirectlyOnCustomDisplay(customDisplayId, launch)) {
            if (tryLaunchDirectOnVirtualDisplay(customDisplayId, launch)) {
                activeBackend = BACKEND_CUSTOM_VD_DIRECT;
                activityLaunched = true;
                launchedPackage = pkg;
                if (callback != null) {
                    callback.onActivityLaunched(this, pkg, BACKEND_CUSTOM_VD_DIRECT, "AV · Direct");
                }
                return;
            }
        }

        // Path 2B: Built-in Root (`su`) Bridge (`am start --display <id>` + persistent `input -d`)
        final int targetDispId = customDisplayId;
        final ComponentName comp = resolveLaunchComponent(pkg, launch);
        customLaunchPending = true;
        bgExec.execute(() -> {
            if (released) return;
            String suPath = ensureRootBinaryProbed();
            if (suPath == null) {
                mainHandler.post(() -> {
                    customLaunchPending = false;
                    if (!released) {
                        failEngine("Built-in ActivityView สร้าง VirtualDisplay #" + targetDispId
                                + " แล้ว แต่ Android " + Build.VERSION.RELEASE
                                + " ล็อกสิทธิ์ฝังแอพอื่น (ต้องเปิดสิทธิ์ ROM / priv-app / Root) — ใช้แผนที่ Native 60 FPS");
                    }
                });
                return;
            }

            boolean ok = launchViaRootShell(suPath, targetDispId, pkg, comp);
            mainHandler.post(() -> {
                customLaunchPending = false;
                if (released) return;
                if (ok) {
                    activeBackend = BACKEND_CUSTOM_VD_ROOT;
                    activityLaunched = true;
                    launchedPackage = pkg;
                    if (callback != null) {
                        callback.onActivityLaunched(
                                DriveOSActivityView.this, pkg, BACKEND_CUSTOM_VD_ROOT, "AV · Root");
                    }
                } else {
                    failEngine("Built-in ActivityView (Root) เปิด " + pendingLabel
                            + " ลง VirtualDisplay #" + targetDispId + " ไม่สำเร็จ — ใช้แผนที่ Native 60 FPS");
                }
            });
        });
    }

    private boolean canLaunchDirectlyOnCustomDisplay(int displayId, Intent launchIntent) {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ActivityManager am = (ActivityManager) getContext().getSystemService(Context.ACTIVITY_SERVICE);
                if (am != null) {
                    return am.isActivityStartAllowedOnDisplay(getContext(), displayId, launchIntent);
                }
            } catch (Throwable ignored) {}
            return false;
        }
        // On Android 8.0-9.0 (API 26-28), only attempt direct launch when the VirtualDisplay is TRUSTED
        return customVdTrusted;
    }

    private boolean tryLaunchDirectOnVirtualDisplay(int displayId, Intent launchIntent) {
        if (Build.VERSION.SDK_INT < 26) return false;
        try {
            ActivityOptions opts = ActivityOptions.makeBasic();
            opts.setLaunchDisplayId(displayId);
            try {
                Method setWm = ActivityOptions.class.getMethod("setLaunchWindowingMode", int.class);
                setWm.invoke(opts, WINDOWING_MODE_FULLSCREEN);
            } catch (Throwable ignored) {}
            getContext().startActivity(launchIntent, opts.toBundle());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // =========================================================================
    // CUSTOM VIRTUALDISPLAY TOUCH DISPATCHER (Direct InputManager -> Root input -d)
    // =========================================================================

    private boolean handleCustomVdTouchEvent(MotionEvent ev) {
        if (released || customDisplayId <= 0 || !activityLaunched) {
            return false;
        }

        // 1. Try 0ms-latency direct `InputManager.injectInputEvent` (full multi-touch on priv-app / unlocked ROM)
        if (directTouchSupported) {
            if (tryInjectDirectTouch(ev, customDisplayId)) {
                return true;
            }
            directTouchSupported = false;
        }

        // 2. Fallback: Persistent Root `input -d <displayId> tap/swipe` (Android 10+ rooted head units)
        if (activeBackend == BACKEND_CUSTOM_VD_ROOT && Build.VERSION.SDK_INT >= 29) {
            return handleRootTouchGesture(ev, customDisplayId);
        }
        return false;
    }

    private boolean tryInjectDirectTouch(MotionEvent src, int displayId) {
        ensureInputReflectionInit();
        if (inputManagerInstance == null || mInjectInputEvent == null || mSetInputDisplayId == null) {
            return false;
        }
        MotionEvent copy = null;
        try {
            copy = MotionEvent.obtain(src);
            int vw = Math.max(1, getWidth());
            int vh = Math.max(1, getHeight());
            float sx = (customVdWidth > 0 && vw > 0) ? ((float) customVdWidth / vw) : 1f;
            float sy = (customVdHeight > 0 && vh > 0) ? ((float) customVdHeight / vh) : 1f;
            if (Math.abs(sx - 1f) > 0.01f || Math.abs(sy - 1f) > 0.01f) {
                copy.setLocation(src.getX() * sx, src.getY() * sy);
            }
            mSetInputDisplayId.invoke(copy, displayId);
            Object ok = mInjectInputEvent.invoke(inputManagerInstance, copy, INJECT_INPUT_EVENT_MODE_ASYNC);
            return !(ok instanceof Boolean) || (Boolean) ok;
        } catch (Throwable ignored) {
            return false;
        } finally {
            if (copy != null) {
                try { copy.recycle(); } catch (Throwable ignored) {}
            }
        }
    }

    private void ensureInputReflectionInit() {
        if (inputReflectInitialized) return;
        inputReflectInitialized = true;
        try {
            Class<?> imCls = Class.forName("android.hardware.input.InputManager");
            Method getInst = imCls.getMethod("getInstance");
            inputManagerInstance = getInst.invoke(null);
            mInjectInputEvent = imCls.getMethod("injectInputEvent", InputEvent.class, int.class);
            mSetInputDisplayId = InputEvent.class.getMethod("setDisplayId", int.class);
        } catch (Throwable ignored) {
            inputManagerInstance = null;
            mInjectInputEvent = null;
            mSetInputDisplayId = null;
        }
    }

    private boolean handleRootTouchGesture(MotionEvent ev, final int displayId) {
        int vw = Math.max(1, getWidth());
        int vh = Math.max(1, getHeight());
        float sx = (customVdWidth > 0) ? ((float) customVdWidth / vw) : 1f;
        float sy = (customVdHeight > 0) ? ((float) customVdHeight / vh) : 1f;
        float px = Math.max(0f, Math.min(Math.max(1, customVdWidth - 1), ev.getX() * sx));
        float py = Math.max(0f, Math.min(Math.max(1, customVdHeight - 1), ev.getY() * sy));

        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchDownX = px;
                touchDownY = py;
                touchDownMs = SystemClock.uptimeMillis();
                trackingTouch = true;
                return true;
            case MotionEvent.ACTION_MOVE:
                return trackingTouch;
            case MotionEvent.ACTION_UP:
                if (!trackingTouch) return false;
                trackingTouch = false;
                final int x1 = Math.round(touchDownX);
                final int y1 = Math.round(touchDownY);
                final int x2 = Math.round(px);
                final int y2 = Math.round(py);
                final int durMs = (int) Math.max(60L, Math.min(900L, SystemClock.uptimeMillis() - touchDownMs));
                final float dist = (float) Math.hypot(x2 - x1, y2 - y1);
                final String cmd;
                if (dist < touchSlopPx) {
                    cmd = String.format(Locale.US, "input -d %d tap %d %d", displayId, x2, y2);
                } else {
                    cmd = String.format(Locale.US, "input -d %d swipe %d %d %d %d %d",
                            displayId, x1, y1, x2, y2, durMs);
                }
                bgExec.execute(() -> writeRootShellCommand(cmd));
                return true;
            case MotionEvent.ACTION_CANCEL:
                trackingTouch = false;
                return true;
            default:
                return trackingTouch;
        }
    }

    // =========================================================================
    // PERSISTENT ROOT SHELL BRIDGE (Strictly validated component names)
    // =========================================================================

    private static synchronized String ensureRootBinaryProbed() {
        if (rootProbed) return cachedSuPath;
        rootProbed = true;
        for (String candidate : SU_CANDIDATES) {
            if (!"su".equals(candidate) && !new File(candidate).exists()) {
                continue;
            }
            Process p = null;
            try {
                p = new ProcessBuilder(candidate, "-c", "id").redirectErrorStream(true).start();
                long deadline = SystemClock.uptimeMillis() + ROOT_PROBE_TIMEOUT_MS;
                boolean finished = false;
                while (SystemClock.uptimeMillis() < deadline) {
                    try {
                        p.exitValue();
                        finished = true;
                        break;
                    } catch (IllegalThreadStateException notYet) {
                        try { Thread.sleep(25L); } catch (InterruptedException ie) { break; }
                    }
                }
                if (finished && p.exitValue() == 0) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
                    String line = br.readLine();
                    if (line != null && line.contains("uid=0")) {
                        cachedSuPath = candidate;
                        return cachedSuPath;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (p != null) {
                    try { p.destroy(); } catch (Throwable ignored) {}
                }
            }
        }
        cachedSuPath = null;
        return null;
    }

    private boolean launchViaRootShell(String suPath, int displayId, String pkg, ComponentName comp) {
        if (pkg == null || !SAFE_COMPONENT_PART.matcher(pkg).matches()) {
            return false;
        }
        String targetSpec = pkg;
        boolean hasExplicitComp = false;
        if (comp != null) {
            String cp = comp.getPackageName();
            String cc = comp.getClassName();
            if (cp != null && cc != null
                    && SAFE_COMPONENT_PART.matcher(cp).matches()
                    && SAFE_COMPONENT_PART.matcher(cc).matches()) {
                targetSpec = cp + "/" + cc;
                hasExplicitComp = true;
            }
        }

        if (!ensurePersistentRootShell(suPath)) {
            return false;
        }

        String cmd;
        if (hasExplicitComp) {
            if (Build.VERSION.SDK_INT >= 29) {
                cmd = String.format(Locale.US,
                        "am start --display %d --windowingMode 1 -a android.intent.action.MAIN "
                                + "-c android.intent.category.LAUNCHER -n %s >/dev/null 2>&1",
                        displayId, targetSpec);
            } else {
                cmd = String.format(Locale.US,
                        "am start --display %d -a android.intent.action.MAIN "
                                + "-c android.intent.category.LAUNCHER -n %s >/dev/null 2>&1",
                        displayId, targetSpec);
            }
        } else {
            cmd = String.format(Locale.US,
                    "monkey -p %s -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1", pkg);
        }
        return writeRootShellCommand(cmd);
    }

    private synchronized boolean ensurePersistentRootShell(String suPath) {
        if (rootShellProc != null && rootShellWriter != null) {
            try {
                rootShellProc.exitValue();
                // Process exited unexpectedly -> recreate
                closeRootShellLocked();
            } catch (IllegalThreadStateException stillRunning) {
                return true;
            }
        }
        try {
            rootShellProc = new ProcessBuilder(suPath).redirectErrorStream(true).start();
            rootShellWriter = new BufferedWriter(new OutputStreamWriter(rootShellProc.getOutputStream()));
            return true;
        } catch (Throwable ignored) {
            closeRootShellLocked();
            return false;
        }
    }

    private synchronized boolean writeRootShellCommand(String cmd) {
        if (rootShellWriter == null || cmd == null || cmd.isEmpty()) return false;
        try {
            rootShellWriter.write(cmd);
            rootShellWriter.newLine();
            rootShellWriter.flush();
            return true;
        } catch (Throwable ignored) {
            closeRootShellLocked();
            return false;
        }
    }

    private void closeRootShellAsync() {
        final Process p;
        final BufferedWriter w;
        synchronized (this) {
            p = rootShellProc;
            w = rootShellWriter;
            rootShellProc = null;
            rootShellWriter = null;
        }
        if (p == null && w == null) return;
        new Thread(() -> {
            if (w != null) {
                try {
                    w.write("exit\n");
                    w.flush();
                    w.close();
                } catch (Throwable ignored) {}
            }
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {}
            }
        }, "DriveOS-AV-SuClose").start();
    }

    private synchronized void closeRootShellLocked() {
        if (rootShellWriter != null) {
            try { rootShellWriter.close(); } catch (Throwable ignored) {}
            rootShellWriter = null;
        }
        if (rootShellProc != null) {
            try { rootShellProc.destroy(); } catch (Throwable ignored) {}
            rootShellProc = null;
        }
    }

    // =========================================================================
    // CLEANUP & HELPERS
    // =========================================================================

    private void failEngine(String reason) {
        releaseOemActivityViewOnly();
        releaseCustomVirtualDisplayOnly();
        closeRootShellAsync();
        activeBackend = BACKEND_NONE;
        activityLaunched = false;
        launchedPackage = "";
        if (callback != null && !released) {
            callback.onFailed(this, reason);
        }
    }

    private void releaseCustomVirtualDisplayOnly() {
        releaseVirtualDisplayHandleOnly();
        SurfaceView sv = customSurfaceView;
        customSurfaceView = null;
        if (sv != null) {
            try { removeView(sv); } catch (Throwable ignored) {}
        }
    }

    private void releaseVirtualDisplayHandleOnly() {
        VirtualDisplay vd = customVirtualDisplay;
        customVirtualDisplay = null;
        customDisplayId = -1;
        customVdWidth = 0;
        customVdHeight = 0;
        customVdTrusted = false;
        if (vd != null) {
            try { vd.release(); } catch (Throwable ignored) {}
        }
    }

    private String resolveDefaultMapPackage() {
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
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
        }
        return i;
    }

    private ComponentName resolveLaunchComponent(String pkg, Intent launchIntent) {
        if (launchIntent != null && launchIntent.getComponent() != null) {
            return launchIntent.getComponent();
        }
        try {
            ResolveInfo ri = getContext().getPackageManager().resolveActivity(launchIntent, 0);
            if (ri != null && ri.activityInfo != null) {
                ActivityInfo ai = ri.activityInfo;
                return new ComponentName(ai.packageName, ai.name);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static void configureChildSurfaceViews(ViewGroup vg) {
        try {
            for (int i = 0; i < vg.getChildCount(); i++) {
                View ch = vg.getChildAt(i);
                if (ch instanceof SurfaceView) {
                    SurfaceView sv = (SurfaceView) ch;
                    sv.setZOrderOnTop(false);
                    sv.setZOrderMediaOverlay(false);
                }
            }
        } catch (Throwable ignored) {}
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
}
