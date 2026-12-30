package com.rustcar.launcher;

import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Persistent Zero-Notification Background Bluetooth Audio Keep-Alive Service (Car Stereo Edition).
 *
 * Fixes silent regular Bluetooth A2DP playback on aftermarket Android head units such as
 * Alpha Coustic Finnix T7 2K (MediaTek), Topway TS10/TS18, FYT/SYU, XYAuto/AC8257, Goodocom,
 * Jancar, QF, and Microntek when DriveOS replaces the factory launcher — across:
 *   1. Cold Boot / Restart (BOOT_COMPLETED / QUICKBOOT_POWERON / ACTION_BOOT_IPO)
 *   2. Ignition ACC OFF -> ACC ON / Screen Sleep -> Wake
 *   3. Phone Bluetooth connect / reconnect while DriveOS is active
 *
 * Strategy (zero startForeground crashes on Android 14 / API 34, zero status-bar spam):
 *   - Layer 1: Holds live BIND_AUTO_CREATE bindings to exported OEM BT Audio / BT Services so
 *              Android / DuraSpeed / MTK task killers never terminate the head unit's A2DP sink.
 *   - Layer 2: Unmutes Android STREAM_MUSIC + sends verified hardware A2DP acquire commands
 *              (Jancar IMedia.open(7), Topway/MTK/FYT/XYAuto net.easyconn.a2dp.acquire, etc.).
 *   - Layer 3: Runs a single clean, animation-free background Activity warm-up pulse (launch OEM
 *              BT Audio -> 700ms init -> instant snap-back to DriveOS Home) once per Boot / ACC
 *              wake (NEVER on NWD so NWD LEXIA screen stays suppressed, and NEVER interrupts
 *              local Spotify/YouTube playback or active CarPlay/Android Auto!).
 */
public final class BtAudioKeepAliveService extends Service {

    public static final String ACTION_BOOT_WAKE = "com.rustcar.launcher.ACTION_BT_BG_BOOT_WAKE";
    public static final String ACTION_ACC_WAKE = "com.rustcar.launcher.ACTION_BT_BG_ACC_WAKE";
    public static final String ACTION_BT_PLAYBACK_POKE = "com.rustcar.launcher.ACTION_BT_BG_PLAYBACK_POKE";
    public static final String ACTION_REFRESH_BINDINGS = "com.rustcar.launcher.ACTION_BT_BG_REFRESH";

    private static final String ACTION_HFP_CLIENT_CONN =
            "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED";
    private static final String ACTION_A2DP_SINK_CONN =
            "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED";

    // Jancar ivi-services IMedia (raw Binder: open(Type.A2DP = 7))
    private static final String JANCAR_SERVICES_PKG = "com.jancar.services";
    private static final String ACTION_JANCAR_MEDIA = "com.jancar.services.action.media";
    private static final String DESC_JANCAR_IMEDIA = "com.jancar.services.media.IMedia";
    private static final String DESC_JANCAR_IMEDIA_CB = "com.jancar.services.media.IMediaControlCallback";
    private static final int TX_JANCAR_MEDIA_OPEN = IBinder.FIRST_CALL_TRANSACTION; // #1
    private static final int JANCAR_MEDIA_TYPE_A2DP = 7;

    // Known aftermarket Android Car Stereo OEM BT Audio & BT Service packages
    // (Alpha Finnix / MTK / Topway TS / FYT SYU / XYAuto AC8257 / Goodocom / Jancar / QF / Microntek / CarBT)
    private static final String[] KNOWN_OEM_BT_MUSIC_PKGS = {
            "com.xyauto.btmusic",
            "com.xyauto.bt",
            "com.ts.btmusic",
            "com.ts.bt",
            "com.ts.MainUI",
            "com.syu.btmusic",
            "com.syu.btav",
            "com.syu.bt",
            "com.goodocom.gocsdkfinal",
            "com.goodocom.gocsdk",
            "com.autochips.bluetooth",
            "com.atc.bt",
            "com.jancar.btmusic",
            "com.jancar.btphone",
            "com.jancar.btservice",
            "com.qf.btmusic",
            "com.qf.bt",
            "com.microntek.btmusic",
            "com.hct.btmusic",
            "com.hct.bt",
            "com.bt.btapp",
            "com.car.btmusic",
            "com.car.bt",
            "com.tw.btmusic",
            "com.tw.bt",
            "com.hzbhd.bt",
            "com.szchoiceway.bt",
            "com.winca.bt",
            "com.forfan.bt",
            "com.ecar.bt",
            "com.bixin.bt",
            "com.roadrover.bt",
            "com.zx.bt",
            "com.wt.bt",
            "com.fyt.bt"
    };

    private static final int MAX_HELD_SERVICE_BINDS = 4;
    private static final long WARMUP_RETURN_DELAY_MS = 700L;
    private static final long WARMUP_VERIFY_DELAY_MS = 1450L;
    private static final long WARMUP_MIN_COOLDOWN_MS = 28_000L;
    private static final long SERVICE_WATCHDOG_INTERVAL_MS = 45_000L;

    public final class LocalBinder extends Binder {
        public BtAudioKeepAliveService getService() {
            return BtAudioKeepAliveService.this;
        }
    }

    private final IBinder localBinder = new LocalBinder();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService bgExec = Executors.newSingleThreadExecutor();
    private final CopyOnWriteArrayList<BoundOemService> heldBindings = new CopyOnWriteArrayList<>();

    private volatile IBinder jancarMediaBinder;
    private volatile boolean jancarMediaBound = false;
    private volatile boolean receiverRegistered = false;
    private volatile boolean destroyed = false;

    // Shared volatile state visible to SystemBridge & CarStereoBridge diagnostics
    private static volatile BtAudioKeepAliveService sInstance;
    private static volatile boolean sLauncherInForeground = false;
    private static volatile boolean sLocalNonBtAudioPlaying = false;
    private static volatile boolean sPhoneLinkForeground = false;
    private static volatile long sWarmupPulseUntilMs = 0L;
    private static volatile boolean sWarmedThisWake = false;
    private static volatile long sLastWarmupElapsedMs = 0L;
    private static volatile String sResolvedBtAudioPkg = "";
    private static volatile String sLastWarmupResult = "idle";

    private static final class BoundOemService {
        final ComponentName component;
        final ServiceConnection conn;
        volatile boolean connected;

        BoundOemService(ComponentName component, ServiceConnection conn) {
            this.component = component;
            this.conn = conn;
        }
    }

    private final Binder jancarMediaCallback = new Binder() {
        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws android.os.RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                if (reply != null) reply.writeString(DESC_JANCAR_IMEDIA_CB);
                return true;
            }
            if (reply != null && (flags & IBinder.FLAG_ONEWAY) == 0) {
                reply.writeNoException();
            }
            return true;
        }
    };

    private final ServiceConnection jancarMediaConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            jancarMediaBinder = service;
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            jancarMediaBinder = null;
            jancarMediaBound = false;
        }
    };

    private final Runnable serviceWatchdogRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed || !EditionConfig.IS_CAR_STEREO) return;
            if (!isKeepBtAudioBgEnabled(BtAudioKeepAliveService.this) || !isScreenInteractive()) {
                return;
            }
            bgExec.execute(() -> ensureOemServicesBound());
            mainHandler.removeCallbacks(this);
            mainHandler.postDelayed(this, SERVICE_WATCHDOG_INTERVAL_MS);
        }
    };

    private final Runnable delayedWakeWarmupRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed || !EditionConfig.IS_CAR_STEREO) return;
            if (!isKeepBtAudioBgEnabled(BtAudioKeepAliveService.this)) return;
            ensureBackgroundBtAudioReady(true, false);
        }
    };

    private final BroadcastReceiver lifecycleReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (destroyed || intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            String low = act.toLowerCase(Locale.US);

            if (CarBootWakeReceiver.ACTION_JANCAR_ACC.equals(act)) {
                boolean accOn = intent.getBooleanExtra("acc", true);
                if (accOn) {
                    handleAccOrScreenWake(true);
                } else {
                    handleAccOrScreenSleep();
                }
                return;
            }
            if (CarBootWakeReceiver.ACTION_NWD_MCU_STATE.equals(act)) {
                int st = CarBootWakeReceiver.readNwdMcuState(intent);
                if (st == 0 || st == 3) {
                    handleAccOrScreenSleep();
                } else if (st == 1) {
                    handleAccOrScreenWake(true);
                }
                return;
            }

            if (Intent.ACTION_SCREEN_OFF.equals(act)
                    || Intent.ACTION_SHUTDOWN.equals(act)
                    || low.contains("acc_off")
                    || low.contains("acc.off")
                    || low.endsWith(".accoff")
                    || low.contains("power_off")
                    || low.contains("poweroff")
                    || low.contains("os_sleep")) {
                handleAccOrScreenSleep();
                return;
            }

            if (Intent.ACTION_SCREEN_ON.equals(act)
                    || Intent.ACTION_USER_PRESENT.equals(act)
                    || CarBootWakeReceiver.ACTION_JANCAR_WAKE.equals(act)
                    || low.contains("acc_on")
                    || low.contains("acc.on")
                    || low.endsWith(".accon")
                    || low.contains("poweron")
                    || low.contains("wakeup")) {
                handleAccOrScreenWake(true);
                return;
            }

            if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(act)
                    || ACTION_A2DP_SINK_CONN.equals(act)
                    || ACTION_HFP_CLIENT_CONN.equals(act)) {
                int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_CONNECTED);
                if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(act) || state == BluetoothProfile.STATE_CONNECTED) {
                    if (isKeepBtAudioBgEnabled(BtAudioKeepAliveService.this) && isScreenInteractive()) {
                        ensureBackgroundBtAudioReady(true, true);
                    }
                }
                return;
            }

            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(act)) {
                int btState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
                if (btState == BluetoothAdapter.STATE_ON && isKeepBtAudioBgEnabled(BtAudioKeepAliveService.this)) {
                    ensureBackgroundBtAudioReady(true, false);
                }
            }
        }
    };

    // -------------------------------------------------------------------------
    // Static Entry Points (Safe across Android 7.1 -> Android 16 / API 34+)
    // -------------------------------------------------------------------------

    public static boolean isKeepBtAudioBgEnabled(Context ctx) {
        if (!EditionConfig.IS_CAR_STEREO || ctx == null) return false;
        try {
            return ctx.getSharedPreferences(CarBootWakeReceiver.PREFS, MODE_PRIVATE)
                    .getBoolean(CarBootWakeReceiver.KEY_KEEP_BT_AUDIO_BG, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static void setKeepBtAudioBgEnabled(Context ctx, boolean enabled) {
        if (!EditionConfig.IS_CAR_STEREO || ctx == null) return;
        try {
            ctx.getApplicationContext()
                    .getSharedPreferences(CarBootWakeReceiver.PREFS, MODE_PRIVATE)
                    .edit()
                    .putBoolean(CarBootWakeReceiver.KEY_KEEP_BT_AUDIO_BG, enabled)
                    .apply();
        } catch (Throwable ignored) {}
        BtAudioKeepAliveService inst = sInstance;
        if (inst != null) {
            if (enabled) {
                sWarmedThisWake = false;
                inst.ensureBackgroundBtAudioReady(true, false);
                inst.scheduleWatchdog();
            } else {
                inst.stopWatchdog();
                inst.unbindAllOemServices();
                sLastWarmupResult = "disabled";
            }
        }
    }

    public static void saveDiscoveredBtPackages(Context ctx, String btPhonePkg, String btMusicPkg, String dockBtAudioPkg) {
        if (!EditionConfig.IS_CAR_STEREO || ctx == null) return;
        String cleanMusic = pickCleanExternalPkg(ctx, btMusicPkg, dockBtAudioPkg);
        String cleanPhone = pickCleanExternalPkg(ctx, btPhonePkg, "");
        try {
            SharedPreferences prefs = ctx.getApplicationContext()
                    .getSharedPreferences(CarBootWakeReceiver.PREFS, MODE_PRIVATE);
            SharedPreferences.Editor ed = prefs.edit();
            if (!cleanMusic.isEmpty()) ed.putString(CarBootWakeReceiver.KEY_CACHED_BT_MUSIC_PKG, cleanMusic);
            if (!cleanPhone.isEmpty()) ed.putString(CarBootWakeReceiver.KEY_CACHED_BT_PHONE_PKG, cleanPhone);
            ed.apply();
        } catch (Throwable ignored) {}
        BtAudioKeepAliveService inst = sInstance;
        if (inst != null && isKeepBtAudioBgEnabled(ctx)) {
            inst.bgExec.execute(inst::ensureOemServicesBound);
            if (!sWarmedThisWake && sLauncherInForeground) {
                inst.mainHandler.removeCallbacks(inst.delayedWakeWarmupRunnable);
                inst.mainHandler.postDelayed(inst.delayedWakeWarmupRunnable, 900L);
            }
        }
    }

    public static void updateLauncherState(boolean launcherInFg, boolean localNonBtPlaying, boolean phoneLinkFg) {
        sLauncherInForeground = launcherInFg;
        sLocalNonBtAudioPlaying = localNonBtPlaying;
        sPhoneLinkForeground = phoneLinkFg;
    }

    public static boolean isWarmupPulseInProgress() {
        return SystemClock.elapsedRealtime() < sWarmupPulseUntilMs;
    }

    public static void onExternalAccOrScreenOff() {
        BtAudioKeepAliveService inst = sInstance;
        if (inst != null) {
            inst.handleAccOrScreenSleep();
        } else {
            sWarmedThisWake = false;
        }
    }

    public static void onExternalAccOrScreenOn(Context ctx) {
        if (!EditionConfig.IS_CAR_STEREO || !isKeepBtAudioBgEnabled(ctx)) return;
        BtAudioKeepAliveService inst = sInstance;
        if (inst != null) {
            inst.handleAccOrScreenWake(true);
        } else {
            pokeFromBootOrAcc(ctx, false);
        }
    }

    public static void pokeFromBootOrAcc(Context ctx, boolean isColdBoot) {
        if (!EditionConfig.IS_CAR_STEREO || ctx == null || !isKeepBtAudioBgEnabled(ctx)) return;
        sWarmedThisWake = false;
        BtAudioKeepAliveService inst = sInstance;
        if (inst != null) {
            inst.handleAccOrScreenWake(true);
            return;
        }
        try {
            Intent svc = new Intent(ctx.getApplicationContext(), BtAudioKeepAliveService.class);
            svc.setAction(isColdBoot ? ACTION_BOOT_WAKE : ACTION_ACC_WAKE);
            ctx.getApplicationContext().startService(svc);
        } catch (Throwable ignored) {
            // Android 12+ background start restriction if triggered outside exempt broadcast:
            // MainActivity binds BtAudioKeepAliveService immediately when resumed via EXTRA_BT_BG_WARMUP.
        }
    }

    public static void pokeForBtPlayback(Context ctx) {
        if (!EditionConfig.IS_CAR_STEREO || ctx == null || !isKeepBtAudioBgEnabled(ctx)) return;
        BtAudioKeepAliveService inst = sInstance;
        if (inst != null) {
            inst.ensureBackgroundBtAudioReady(true, true);
        } else {
            try {
                Intent svc = new Intent(ctx.getApplicationContext(), BtAudioKeepAliveService.class);
                svc.setAction(ACTION_BT_PLAYBACK_POKE);
                ctx.getApplicationContext().startService(svc);
            } catch (Throwable ignored) {}
        }
    }

    public static String getDiagSummary(Context ctx) {
        boolean en = isKeepBtAudioBgEnabled(ctx);
        BtAudioKeepAliveService inst = sInstance;
        int boundCount = 0;
        if (inst != null) {
            for (BoundOemService b : inst.heldBindings) {
                if (b.connected) boundCount++;
            }
        }
        String pkg = sResolvedBtAudioPkg.isEmpty() ? "auto" : sResolvedBtAudioPkg;
        return "BGAUDIO: " + (en ? "ON" : "OFF")
                + " pkg=" + pkg
                + " svc=" + boundCount
                + " warm=" + (sWarmedThisWake ? 1 : 0)
                + " (" + sLastWarmupResult + ")";
    }

    // -------------------------------------------------------------------------
    // Service Lifecycle
    // -------------------------------------------------------------------------

    @Override
    public void onCreate() {
        super.onCreate();
        if (!EditionConfig.IS_CAR_STEREO) {
            stopSelf();
            return;
        }
        destroyed = false;
        sInstance = this;
        registerLifecycleReceiver();
        if (isKeepBtAudioBgEnabled(this)) {
            bgExec.execute(this::ensureOemServicesBound);
            scheduleWatchdog();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        if (EditionConfig.IS_CAR_STEREO && isKeepBtAudioBgEnabled(this)) {
            bgExec.execute(this::ensureOemServicesBound);
            scheduleWatchdog();
            if (!sWarmedThisWake && isScreenInteractive()) {
                mainHandler.removeCallbacks(delayedWakeWarmupRunnable);
                mainHandler.postDelayed(delayedWakeWarmupRunnable, 1300L);
            }
        }
        return localBinder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!EditionConfig.IS_CAR_STEREO) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!isKeepBtAudioBgEnabled(this)) {
            return START_NOT_STICKY;
        }
        String act = (intent != null && intent.getAction() != null) ? intent.getAction() : "";
        if (ACTION_BOOT_WAKE.equals(act) || ACTION_ACC_WAKE.equals(act)) {
            sWarmedThisWake = false;
            handleAccOrScreenWake(true);
        } else if (ACTION_BT_PLAYBACK_POKE.equals(act)) {
            ensureBackgroundBtAudioReady(true, true);
        } else {
            bgExec.execute(this::ensureOemServicesBound);
            scheduleWatchdog();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        if (sInstance == this) {
            sInstance = null;
        }
        mainHandler.removeCallbacksAndMessages(null);
        unregisterLifecycleReceiver();
        unbindAllOemServices();
        unbindJancarMediaService();
        bgExec.shutdownNow();
        super.onDestroy();
    }

    // -------------------------------------------------------------------------
    // Core 3-Layer Background BT Audio Engine
    // -------------------------------------------------------------------------

    private void handleAccOrScreenSleep() {
        sWarmedThisWake = false;
        mainHandler.removeCallbacks(delayedWakeWarmupRunnable);
        stopWatchdog();
    }

    private void handleAccOrScreenWake(boolean scheduleWarmup) {
        if (destroyed || !isKeepBtAudioBgEnabled(this)) return;
        bgExec.execute(() -> {
            ensureOemServicesBound();
            claimHardwareA2dpAudioChannel(false);
        });
        scheduleWatchdog();
        if (scheduleWarmup && isScreenInteractive()) {
            mainHandler.removeCallbacks(delayedWakeWarmupRunnable);
            // Allow head unit Bluetooth stack & MCU ~1.6s to settle after Cold Boot / ACC ON
            mainHandler.postDelayed(delayedWakeWarmupRunnable, 1600L);
        }
    }

    public void ensureBackgroundBtAudioReady(final boolean allowActivityWarmup, final boolean userOrBtTrigger) {
        if (destroyed || !EditionConfig.IS_CAR_STEREO || !isKeepBtAudioBgEnabled(this)) return;
        bgExec.execute(() -> {
            // Layer 1: Start & hold BIND_AUTO_CREATE on exported OEM BT Audio / BT Services
            ensureOemServicesBound();

            // Layer 2: Unmute Android music stream & send non-intrusive hardware A2DP acquire commands
            if (!sLocalNonBtAudioPlaying && !sPhoneLinkForeground) {
                claimHardwareA2dpAudioChannel(userOrBtTrigger);
            }

            // Layer 3: One-shot animation-free background Activity warm-up pulse for head units
            // (such as Alpha Finnix T7 2K / MediaTek / XYAuto / Topway / FYT / QF) whose BT Audio
            // APK only opens its A2DP audio pipeline once its Activity has been created in background!
            if (allowActivityWarmup) {
                mainHandler.post(() -> maybeRunBackgroundActivityWarmup(userOrBtTrigger));
            }
        });
    }

    private void maybeRunBackgroundActivityWarmup(boolean btJustConnectedOrPlayed) {
        if (destroyed || !isKeepBtAudioBgEnabled(this) || !isScreenInteractive()) return;

        // NEVER run Activity warm-up on NWD (NWD uses BTFeature Binder + would flash LEXIA blue screen!)
        if (isNwdDevice()) {
            sWarmedThisWake = true;
            sLastWarmupResult = "nwd-binder-only";
            return;
        }
        // NEVER interrupt user when listening to local streaming apps (Spotify/YT Music) or CarPlay/Android Auto!
        if (sLocalNonBtAudioPlaying || sPhoneLinkForeground) {
            sLastWarmupResult = "skipped-local-audio";
            return;
        }
        // Only perform Activity warm-up while DriveOS is on screen (or during initial boot/ACC wake when
        // DriveOS is the default Home launcher) — NEVER yank the user out of Google Maps / YouTube!
        if (!sLauncherInForeground && !CarBootWakeReceiver.isDefaultHomeLauncher(this)) {
            sLastWarmupResult = "skipped-not-home";
            return;
        }

        long now = SystemClock.elapsedRealtime();
        if (sWarmedThisWake) {
            if (!btJustConnectedOrPlayed || (now - sLastWarmupElapsedMs) < WARMUP_MIN_COOLDOWN_MS) {
                return;
            }
            // If audio is already flowing cleanly through speakers, no need to pulse again!
            try {
                AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                if (am != null && am.isMusicActive()) {
                    sLastWarmupResult = "audio-already-active";
                    return;
                }
            } catch (Throwable ignored) {}
        }

        Intent btIntent = resolveBestBtAudioActivityIntent();
        if (btIntent == null) {
            sLastWarmupResult = "no-bt-app";
            return;
        }

        sWarmedThisWake = true;
        sLastWarmupElapsedMs = now;
        sWarmupPulseUntilMs = now + WARMUP_VERIFY_DELAY_MS + 400L;

        try {
            btIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION
                    | Intent.FLAG_ACTIVITY_NO_USER_ACTION);
            startActivity(btIntent);
            sLastWarmupResult = "warmed-bg";
        } catch (Throwable e) {
            sWarmupPulseUntilMs = 0L;
            sLastWarmupResult = "launch-blocked";
            return;
        }

        // Bring DriveOS Home immediately back to foreground with NO animation so the OEM BT Audio
        // Activity stays initialized & alive in Android's background task stack!
        mainHandler.postDelayed(() -> returnCleanlyToDriveOsHome(), WARMUP_RETURN_DELAY_MS);
        mainHandler.postDelayed(() -> {
            if (!sLauncherInForeground && isScreenInteractive() && !sPhoneLinkForeground) {
                returnCleanlyToDriveOsHome();
            }
        }, WARMUP_VERIFY_DELAY_MS);
    }

    private void returnCleanlyToDriveOsHome() {
        if (destroyed) return;
        try {
            Intent home = new Intent(this, MainActivity.class);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            startActivity(home);
        } catch (Throwable ignored) {
            CarBootWakeReceiver.bringDriveOsHome(this, false);
        }
    }

    private void ensureOemServicesBound() {
        if (destroyed || !isKeepBtAudioBgEnabled(this)) return;

        // Bind Jancar IMedia service if present (allows invisible Type.A2DP=7 audio source open!)
        if (isPkgInstalled(JANCAR_SERVICES_PKG) && !jancarMediaBound
                && (jancarMediaBinder == null || !jancarMediaBinder.isBinderAlive())) {
            try {
                Intent jm = new Intent(ACTION_JANCAR_MEDIA).setPackage(JANCAR_SERVICES_PKG);
                jancarMediaBound = bindService(jm, jancarMediaConn, BIND_AUTO_CREATE);
            } catch (Throwable ignored) {
                jancarMediaBound = false;
            }
        }

        if (heldBindings.size() >= MAX_HELD_SERVICE_BINDS) {
            return;
        }

        List<String> targetPkgs = collectCandidateBtPackages();
        PackageManager pm = getPackageManager();
        if (pm == null) return;

        for (String pkg : targetPkgs) {
            if (heldBindings.size() >= MAX_HELD_SERVICE_BINDS) break;
            if (pkg == null || pkg.isEmpty() || pkg.equals(getPackageName()) || "com.android.bluetooth".equals(pkg)) {
                continue;
            }
            try {
                PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_SERVICES);
                if (pi == null || pi.services == null) continue;
                for (ServiceInfo si : pi.services) {
                    if (heldBindings.size() >= MAX_HELD_SERVICE_BINDS) break;
                    if (si == null || !si.enabled || !si.exported || si.name == null) continue;
                    if (!looksLikeBtAudioKeepAliveService(si.name)) continue;
                    ComponentName cn = new ComponentName(si.packageName, si.name);
                    if (isComponentAlreadyHeld(cn)) continue;
                    bindSingleOemService(cn);
                }
            } catch (Throwable ignored) {}
        }
    }

    private boolean looksLikeBtAudioKeepAliveService(String className) {
        String low = className.toLowerCase(Locale.US);
        // Never bind unrelated OS/Google/sync/job/accessibility services
        if (low.contains("job") || low.contains("firebase") || low.contains("workmanager")
                || low.contains("sync") || low.contains("backup") || low.contains("accessibility")
                || low.contains("notification") || low.contains("dream") || low.contains("wallpaper")
                || low.contains("dump") || low.contains("test")) {
            return false;
        }
        return low.contains("bt")
                || low.contains("blue")
                || low.contains("a2dp")
                || low.contains("avrcp")
                || low.contains("music")
                || low.contains("audio")
                || low.contains("media")
                || low.contains("goc")
                || low.contains("main")
                || low.contains("core")
                || low.contains("mcu");
    }

    private boolean isComponentAlreadyHeld(ComponentName cn) {
        for (BoundOemService b : heldBindings) {
            if (b.component.equals(cn)) return true;
        }
        return false;
    }

    private void bindSingleOemService(final ComponentName cn) {
        final Intent intent = new Intent();
        intent.setComponent(cn);
        try {
            startService(intent);
        } catch (Throwable ignored) {}

        final BoundOemService[] holder = new BoundOemService[1];
        ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                if (holder[0] != null) holder[0].connected = true;
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                if (holder[0] != null) {
                    holder[0].connected = false;
                    heldBindings.remove(holder[0]);
                }
                if (!destroyed && isKeepBtAudioBgEnabled(BtAudioKeepAliveService.this) && isScreenInteractive()) {
                    mainHandler.postDelayed(() -> bgExec.execute(BtAudioKeepAliveService.this::ensureOemServicesBound), 4000L);
                }
            }
        };
        holder[0] = new BoundOemService(cn, conn);
        try {
            boolean ok = bindService(intent, conn, BIND_AUTO_CREATE | BIND_IMPORTANT);
            if (ok) {
                heldBindings.add(holder[0]);
            }
        } catch (Throwable ignored) {
            try {
                boolean ok2 = bindService(intent, conn, BIND_AUTO_CREATE);
                if (ok2) {
                    heldBindings.add(holder[0]);
                }
            } catch (Throwable ignored2) {}
        }
    }

    private void unbindAllOemServices() {
        for (BoundOemService b : heldBindings) {
            try {
                unbindService(b.conn);
            } catch (Throwable ignored) {}
        }
        heldBindings.clear();
    }

    private void unbindJancarMediaService() {
        jancarMediaBinder = null;
        if (jancarMediaBound) {
            try {
                unbindService(jancarMediaConn);
            } catch (Throwable ignored) {}
            jancarMediaBound = false;
        }
    }

    private void claimHardwareA2dpAudioChannel(boolean forceSourceClaim) {
        // 1. Ensure Android STREAM_MUSIC is not stuck software-muted after boot / ACC wake
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null && am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
            }
        } catch (Throwable ignored) {}

        // 2. Jancar ivi-services IMedia.open(Type.A2DP = 7) — claims hardware DSP A2DP input cleanly!
        IBinder jm = jancarMediaBinder;
        if (jm != null && jm.isBinderAlive() && forceSourceClaim) {
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInterfaceToken(DESC_JANCAR_IMEDIA);
                data.writeInt(JANCAR_MEDIA_TYPE_A2DP);
                data.writeStrongBinder(jancarMediaCallback);
                data.writeString(getPackageName());
                if (jm.transact(TX_JANCAR_MEDIA_OPEN, data, reply, 0)) {
                    reply.readException();
                }
            } catch (Throwable ignored) {
            } finally {
                data.recycle();
                reply.recycle();
            }
        }

        // 3. Verified non-intrusive OEM A2DP acquire broadcasts (Topway TsMainUI, MTK/XYAuto/FYT/EasyConn)
        if (!isNwdDevice()) {
            try {
                sendBroadcast(new Intent("net.easyconn.a2dp.acquire"));
                if (forceSourceClaim) {
                    if (isPkgInstalled("com.syu.bt") || isPkgInstalled("com.syu.ms")) {
                        sendBroadcast(new Intent("com.syu.bt.music.unmute"));
                    }
                    if (isPkgInstalled("com.xyauto.bt") || isPkgInstalled("com.xyauto.btmusic")) {
                        sendBroadcast(new Intent("com.xyauto.bt.a2dp.open"));
                    }
                }
            } catch (Throwable ignored) {}
        }
    }

    private Intent resolveBestBtAudioActivityIntent() {
        PackageManager pm = getPackageManager();
        if (pm == null) return null;

        // Priority 1: Topway TS explicit BT Music Activity inside com.ts.MainUI
        if (isPkgInstalled("com.ts.MainUI")) {
            try {
                Intent tsBt = new Intent();
                tsBt.setComponent(new ComponentName("com.ts.MainUI", "com.ts.bt.BtMusicActivity"));
                ResolveInfo ri = pm.resolveActivity(tsBt, 0);
                if (ri != null && ri.activityInfo != null && ri.activityInfo.exported) {
                    sResolvedBtAudioPkg = "com.ts.MainUI/BtMusic";
                    return tsBt;
                }
            } catch (Throwable ignored) {}
        }

        // Priority 2: Cached BT Music package from Rust auto-detector / Home Dock BT Audio slot
        SharedPreferences prefs = getSharedPreferences(CarBootWakeReceiver.PREFS, MODE_PRIVATE);
        String cachedMusic = prefs.getString(CarBootWakeReceiver.KEY_CACHED_BT_MUSIC_PKG, "");
        Intent i1 = buildSafeLaunchIntent(pm, cachedMusic);
        if (i1 != null) {
            sResolvedBtAudioPkg = cachedMusic;
            return i1;
        }

        // Priority 3: Scan installed launcher activities for dedicated BT Music / BT Audio APKs
        try {
            Intent query = new Intent(Intent.ACTION_MAIN, null);
            query.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(query, PackageManager.MATCH_ALL);
            if (list != null) {
                ResolveInfo best = null;
                int bestScore = 0;
                for (ResolveInfo ri : list) {
                    if (ri == null || ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.equals(getPackageName()) || "com.nwd.bt.music".equals(pkg)) continue;
                    String lowP = pkg.toLowerCase(Locale.US);
                    String lbl = "";
                    try {
                        CharSequence cs = ri.loadLabel(pm);
                        if (cs != null) lbl = cs.toString().trim().toLowerCase(Locale.US);
                    } catch (Throwable ignored) {}
                    int score = scoreBtAudioCandidate(lowP, lbl);
                    if (score > bestScore) {
                        bestScore = score;
                        best = ri;
                    }
                }
                if (best != null && bestScore >= 70) {
                    Intent actIntent = new Intent(Intent.ACTION_MAIN);
                    actIntent.addCategory(Intent.CATEGORY_LAUNCHER);
                    actIntent.setComponent(new ComponentName(best.activityInfo.packageName, best.activityInfo.name));
                    sResolvedBtAudioPkg = best.activityInfo.packageName;
                    return actIntent;
                }
            }
        } catch (Throwable ignored) {}

        // Priority 4: Known OEM BT packages (including unified BT Phone + BT Audio apps on MTK/XYAuto/FYT/QF)
        for (String pkg : KNOWN_OEM_BT_MUSIC_PKGS) {
            if ("com.jancar.btservice".equals(pkg)) continue;
            Intent in = buildSafeLaunchIntent(pm, pkg);
            if (in != null) {
                sResolvedBtAudioPkg = pkg;
                return in;
            }
        }

        // Priority 5: Cached BT Phone package (many head units combine BT Phone & BT Audio in one APK!)
        String cachedPhone = prefs.getString(CarBootWakeReceiver.KEY_CACHED_BT_PHONE_PKG, "");
        Intent iPhone = buildSafeLaunchIntent(pm, cachedPhone);
        if (iPhone != null) {
            sResolvedBtAudioPkg = cachedPhone;
            return iPhone;
        }
        return null;
    }

    private static int scoreBtAudioCandidate(String lowP, String lbl) {
        if (lowP.contains("settings") || lowP.contains("zlink") || lowP.contains("tlink")
                || lowP.contains("carlink") || lowP.contains("spotify") || lowP.contains("youtube")) {
            return 0;
        }
        int score = 0;
        if (lowP.contains("btmusic") || lowP.contains("bt.music") || lowP.contains("bt_music")
                || lowP.contains("bluetoothmusic") || lowP.contains("btaudio") || lowP.contains("bt_audio")
                || lowP.contains("btav") || lowP.contains("a2dp")) {
            score += 140;
        } else if (lowP.endsWith(".bt") || lowP.contains(".bt.") || lowP.contains("gocsdk") || lowP.contains("btapp")) {
            score += 85;
        }
        if (lbl.equals("bt music") || lbl.equals("bluetooth audio") || lbl.equals("bluetooth music")
                || lbl.equals("bt audio") || lbl.equals("เพลงบลูทูธ") || lbl.equals("เสียงบลูทูธ")) {
            score += 130;
        } else if (lbl.contains("bt music") || lbl.contains("bluetooth music")
                || lbl.contains("bluetooth audio") || lbl.contains("bt audio") || lbl.contains("บลูทูธ")) {
            score += 90;
        }
        return score;
    }

    private List<String> collectCandidateBtPackages() {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        SharedPreferences prefs = getSharedPreferences(CarBootWakeReceiver.PREFS, MODE_PRIVATE);
        String cMusic = prefs.getString(CarBootWakeReceiver.KEY_CACHED_BT_MUSIC_PKG, "");
        String cPhone = prefs.getString(CarBootWakeReceiver.KEY_CACHED_BT_PHONE_PKG, "");
        if (cMusic != null && !cMusic.isEmpty()) set.add(cMusic);
        if (cPhone != null && !cPhone.isEmpty()) set.add(cPhone);
        for (String p : KNOWN_OEM_BT_MUSIC_PKGS) {
            if (isPkgInstalled(p)) set.add(p);
        }
        return new ArrayList<>(set);
    }

    private Intent buildSafeLaunchIntent(PackageManager pm, String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.startsWith("internal://")
                || pkg.equals(getPackageName()) || "com.nwd.bt.music".equals(pkg)) {
            return null;
        }
        try {
            Intent i = pm.getLaunchIntentForPackage(pkg);
            if (i == null) i = pm.getLeanbackLaunchIntentForPackage(pkg);
            return i;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String pickCleanExternalPkg(Context ctx, String primary, String fallback) {
        String self = ctx.getPackageName();
        if (primary != null && !primary.isEmpty() && !primary.startsWith("internal://") && !primary.equals(self)) {
            return primary;
        }
        if (fallback != null && !fallback.isEmpty() && !fallback.startsWith("internal://") && !fallback.equals(self)) {
            return fallback;
        }
        return "";
    }

    private boolean isNwdDevice() {
        return isPkgInstalled("com.nwd.setting.service")
                || isPkgInstalled("com.nwd.bt.music")
                || isPkgInstalled("com.nwd.android.phone")
                || isPkgInstalled("com.bt.bc03");
    }

    private boolean isPkgInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isScreenInteractive() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            return pm == null || pm.isInteractive();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private void scheduleWatchdog() {
        mainHandler.removeCallbacks(serviceWatchdogRunnable);
        if (!destroyed && isKeepBtAudioBgEnabled(this) && isScreenInteractive()) {
            mainHandler.postDelayed(serviceWatchdogRunnable, SERVICE_WATCHDOG_INTERVAL_MS);
        }
    }

    private void stopWatchdog() {
        mainHandler.removeCallbacks(serviceWatchdogRunnable);
    }

    private void registerLifecycleReceiver() {
        if (receiverRegistered) return;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_USER_PRESENT);
            f.addAction(Intent.ACTION_SHUTDOWN);
            f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
            f.addAction(ACTION_A2DP_SINK_CONN);
            f.addAction(ACTION_HFP_CLIENT_CONN);
            f.addAction(CarBootWakeReceiver.ACTION_JANCAR_ACC);
            f.addAction(CarBootWakeReceiver.ACTION_JANCAR_WAKE);
            f.addAction(CarBootWakeReceiver.ACTION_NWD_MCU_STATE);
            f.addAction("android.intent.action.ACC_OFF");
            f.addAction("android.intent.action.ACC_ON");
            f.addAction("android.intent.action.QUICKBOOT_POWEROFF");
            f.addAction("android.intent.action.QUICKBOOT_POWERON");
            f.addAction("com.fyt.boot.ACCON");
            f.addAction("com.fyt.boot.ACCOFF");
            f.addAction("com.syu.ms.acc_on");
            f.addAction("com.syu.ms.acc_off");
            f.addAction("com.ts.MainUI.ACC_ON");
            f.addAction("com.ts.MainUI.ACC_OFF");
            f.addAction("com.tw.acc.on");
            f.addAction("com.tw.acc.off");
            f.addAction("com.xyauto.acc.on");
            f.addAction("com.xyauto.acc.off");
            f.addAction("com.autochips.acc.on");
            f.addAction("com.autochips.acc.off");
            f.addAction("com.qf.action.ACC_ON");
            f.addAction("com.qf.action.ACC_OFF");
            f.addAction("com.hct.acc.on");
            f.addAction("com.hct.acc.off");
            f.addAction("com.car.acc.on");
            f.addAction("com.car.acc.off");
            f.addAction("com.android.ecar.recv.action.ACC_ON");
            f.addAction("com.android.ecar.recv.action.ACC_OFF");
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(lifecycleReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(lifecycleReceiver, f);
            }
            receiverRegistered = true;
        } catch (Throwable ignored) {}
    }

    private void unregisterLifecycleReceiver() {
        if (!receiverRegistered) return;
        try {
            unregisterReceiver(lifecycleReceiver);
        } catch (Throwable ignored) {}
        receiverRegistered = false;
    }
}
