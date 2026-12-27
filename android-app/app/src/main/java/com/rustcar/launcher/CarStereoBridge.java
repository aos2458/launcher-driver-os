package com.rustcar.launcher;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Instrumentation;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;

import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

/**
 * Android Car Stereo Edition Hardware Bridge (FYT/SYU, Topway TS10/TS18, XYAuto/8227L,
 * AutoChips, Goodocom GOCSDK, Microntek/MTC/HCT, KSW/Snapdragon, and AOSP Automotive).
 *
 * Bridges three hardware gaps that stock Android phone APIs miss on car stereos:
 *   1. MCU + AudioManager volume up/down without double-stepping + live SWC/knob volume sync
 *   2. Car Sink Bluetooth profiles (HEADSET_CLIENT=16, A2DP_SINK=11, AVRCP_CONTROLLER=12)
 *   3. OEM Car Stereo Bluetooth Phone / BT Music / Call Log broadcasts, system settings & providers
 */
public final class CarStereoBridge {

    public enum Platform {
        FYT_SYU,
        TOPWAY_TS,
        XYAUTO,
        MICRONTEK,
        KSW,
        GENERIC_CAR
    }

    public interface Callback {
        void onCarVolumeChanged(int volumePct);
        void onCarBtTelemetryUpdated();
        void onCarOemMediaUpdated(
                String title,
                String artist,
                String album,
                String pkg,
                boolean playing,
                long positionMs,
                long durationMs);
        void onCarOemCallUpdated(String display, String dateStr, int callType);
    }

    // Hidden AOSP Car Head-Unit BluetoothProfile constants (standard across Android 7.1 -> 16)
    public static final int PROFILE_A2DP_SINK = 11;
    public static final int PROFILE_AVRCP_CONTROLLER = 12;
    public static final int PROFILE_HEADSET_CLIENT = 16;

    private static final String ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION";
    private static final String ACTION_HFP_CLIENT_CONN =
            "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED";
    private static final String ACTION_HFP_CLIENT_AG =
            "android.bluetooth.headsetclient.profile.action.AG_EVENT";
    private static final String ACTION_A2DP_SINK_CONN =
            "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED";
    private static final String ACTION_AVRCP_CTRL_TRACK =
            "android.bluetooth.avrcp-controller.profile.action.TRACK_EVENT";
    private static final String ACTION_AVRCP_CTRL_STATE =
            "android.bluetooth.avrcp-controller.profile.action.PLAYBACK_STATE_CHANGED";

    private static final String[] OEM_BT_AND_MEDIA_ACTIONS = {
            ACTION_VOLUME_CHANGED,
            ACTION_HFP_CLIENT_CONN,
            ACTION_HFP_CLIENT_AG,
            ACTION_A2DP_SINK_CONN,
            ACTION_AVRCP_CTRL_TRACK,
            ACTION_AVRCP_CTRL_STATE,
            // FYT / SYU (UIS7862 / UIS8581 / FYT 8227L)
            "com.syu.bt.state",
            "com.syu.bt.connect",
            "com.syu.bt.info",
            "com.syu.bt.phone",
            "com.syu.bt.music",
            "com.syu.music.info",
            "com.syu.ms.bt",
            "com.syu.ms.volume",
            "com.fyt.bt.state",
            // Topway / TS10 / TS18 / Forfan
            "com.ts.bt.state",
            "com.ts.bt.connect",
            "com.ts.bt.info",
            "com.ts.bt.music",
            "com.ts.MainUI.music",
            "com.ts.MainUI.volume",
            "com.tw.bt.state",
            "com.tw.music.info",
            "com.forfan.carassistant.bt",
            // XYAuto / 8227L / AutoChips / Goodocom GOCSDK / NWD
            "com.xyauto.bt.state",
            "com.xyauto.bt.connect",
            "com.xyauto.bt.music",
            "com.xyauto.music.info",
            "com.xyauto.volume",
            "com.atc.bt.state",
            "com.atc.bt.music",
            "com.autochips.bluetooth.hf.BluetoothHfUtility.action.callStateChange",
            "com.goodocom.gocsdk.btstate",
            "com.goodocom.gocsdk.musicinfo",
            "com.nwd.bt.state",
            "com.nwd.bt.music",
            // Microntek / MTC / HCT / KSW
            "com.microntek.bt.report",
            "com.microntek.btmusic.report",
            "com.microntek.music.report",
            "com.microntek.volume",
            "com.hct.bt.state",
            "com.hct.bt.connect",
            "com.hct.bt.music",
            "com.wits.ksw.bt.state",
            "com.car.bt.state",
            "com.car.bt.music"
    };

    private static final String[] OEM_CALLLOG_URIS = {
            "content://com.syu.bt/calllog",
            "content://com.syu.bt.provider/calllog",
            "content://com.xyauto.bt/calllog",
            "content://com.ts.bt/calllog",
            "content://com.microntek.bt/calllog",
            "content://com.goodocom.gocsdk/calllog"
    };

    private final Context appCtx;
    private final AudioManager audioManager;
    private final ExecutorService bgExec;
    private final Handler mainHandler;
    private final Callback callback;
    private final Platform platform;

    // Live Car Sink profile proxies (HEADSET_CLIENT=16, A2DP_SINK=11)
    private volatile BluetoothProfile hfpClientProxy;
    private volatile BluetoothProfile a2dpSinkProxy;

    // Live cached OEM Car Stereo Bluetooth state (populated from broadcasts, props, settings, or notifications)
    private volatile boolean oemBtKnown = false;
    private volatile boolean oemBtConnected = false;
    private volatile String oemBtDeviceName = "";
    private volatile int oemBtBatteryPct = -1;
    private volatile int oemBtSignalBars = -1;
    private volatile String activeBtPhonePkg = "";
    private volatile String activeBtMusicPkg = "";

    // Cached OEM BT music fields
    private volatile String oemMediaTitle = "";
    private volatile String oemMediaArtist = "";
    private volatile String oemMediaAlbum = "";
    private volatile boolean oemMediaPlaying = false;
    private volatile long oemMediaDurationMs = 0L;
    private volatile long oemMediaPositionMs = 0L;

    private volatile boolean receiversRegistered = false;
    private volatile boolean volumeObserverRegistered = false;
    private volatile int lastObservedMusicVol = -1;

    private final BluetoothProfile.ServiceListener sinkProfileListener =
            new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile == PROFILE_HEADSET_CLIENT) {
                        hfpClientProxy = proxy;
                        callback.onCarBtTelemetryUpdated();
                    } else if (profile == PROFILE_A2DP_SINK) {
                        a2dpSinkProxy = proxy;
                        callback.onCarBtTelemetryUpdated();
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    if (profile == PROFILE_HEADSET_CLIENT) {
                        hfpClientProxy = null;
                    } else if (profile == PROFILE_A2DP_SINK) {
                        a2dpSinkProxy = null;
                    }
                }
            };

    private final ContentObserver systemVolumeObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override
        public void onChange(boolean selfChange) {
            if (audioManager == null) return;
            try {
                int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                int max = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                if (cur != lastObservedMusicVol) {
                    lastObservedMusicVol = cur;
                    int pct = Math.round((cur * 100f) / max);
                    callback.onCarVolumeChanged(pct);
                }
            } catch (Throwable ignored) {}
        }
    };

    private final BroadcastReceiver carStereoReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            String low = act.toLowerCase(Locale.US);

            if (ACTION_VOLUME_CHANGED.equals(act) || low.contains("volume")) {
                if (audioManager != null) {
                    try {
                        int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                        int max = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                        lastObservedMusicVol = cur;
                        callback.onCarVolumeChanged(Math.round((cur * 100f) / max));
                    } catch (Throwable ignored) {}
                }
                return;
            }

            if (ACTION_HFP_CLIENT_CONN.equals(act) || ACTION_A2DP_SINK_CONN.equals(act)) {
                int st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (st == BluetoothProfile.STATE_CONNECTED) {
                    oemBtKnown = true;
                    oemBtConnected = true;
                    if (dev != null) {
                        String n = safeDevName(dev);
                        if (!n.isEmpty()) oemBtDeviceName = n;
                    }
                } else if (st == BluetoothProfile.STATE_DISCONNECTED) {
                    oemBtConnected = false;
                    oemBtBatteryPct = -1;
                    oemBtSignalBars = -1;
                }
                callback.onCarBtTelemetryUpdated();
                return;
            }

            if (ACTION_HFP_CLIENT_AG.equals(act)) {
                int bat = intent.getIntExtra("android.bluetooth.headsetclient.extra.BATTERY_LEVEL", -1);
                if (bat >= 0 && bat <= 5) {
                    oemBtBatteryPct = Math.min(100, bat * 20);
                } else if (bat > 5 && bat <= 100) {
                    oemBtBatteryPct = bat;
                }
                int sig = intent.getIntExtra("android.bluetooth.headsetclient.extra.NETWORK_SIGNAL_STRENGTH", -1);
                if (sig >= 0 && sig <= 5) {
                    oemBtSignalBars = mapFiveScaleToFourBars(sig);
                }
                oemBtKnown = true;
                oemBtConnected = true;
                callback.onCarBtTelemetryUpdated();
                return;
            }

            // Parse generic OEM Car Stereo BT Phone / BT Music / Call intents
            Bundle ex = intent.getExtras();
            if (ex == null) return;

            boolean isMusicIntent = low.contains("music") || low.contains("avrcp") || low.contains("track");
            boolean isBtIntent = low.contains(".bt") || low.contains("bluetooth") || low.contains("gocsdk");

            if (isMusicIntent) {
                parseOemMusicExtras(ex);
            }
            if (isBtIntent) {
                parseOemBtExtras(ex);
                parseOemCallExtras(ex);
            }
        }
    };

    public CarStereoBridge(
            Context context,
            AudioManager audioManager,
            ExecutorService bgExec,
            Handler mainHandler,
            Callback callback) {
        this.appCtx = context.getApplicationContext();
        this.audioManager = audioManager;
        this.bgExec = bgExec;
        this.mainHandler = mainHandler;
        this.callback = callback;
        this.platform = detectPlatform(this.appCtx);
    }

    public Platform getPlatform() {
        return platform;
    }

    public void setKnownBtPackages(String btPhonePkg, String btMusicPkg) {
        if (btPhonePkg != null && !btPhonePkg.isEmpty()) {
            this.activeBtPhonePkg = btPhonePkg;
        }
        if (btMusicPkg != null && !btMusicPkg.isEmpty()) {
            this.activeBtMusicPkg = btMusicPkg;
        }
    }

    public String getActiveBtPhonePackage() {
        return activeBtPhonePkg;
    }

    public String getActiveBtMusicPackage() {
        return !activeBtMusicPkg.isEmpty() ? activeBtMusicPkg : activeBtPhonePkg;
    }

    public void start() {
        if (audioManager != null) {
            try {
                lastObservedMusicVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            } catch (Throwable ignored) {}
        }
        registerReceivers();
        initCarSinkProfiles();
    }

    public void destroy() {
        unregisterReceivers();
        closeCarSinkProfiles();
    }

    // -------------------------------------------------------------------------
    // 1. Multi-Layer Car Stereo Volume Engine (AudioManager + MCU Fallback, Zero Double-Step)
    // -------------------------------------------------------------------------

    public int adjustVolume(boolean up) {
        int dir = up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER;
        int beforeMusic = -1;
        int maxMusic = 15;
        int afterMusic = -1;

        if (audioManager != null) {
            try {
                maxMusic = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                beforeMusic = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);

                // Step 1: Official suggested-stream volume with FLAG_SHOW_UI so Topway/FYT/AOSP
                // AudioService + MCU volume overlays intercept and update hardware volume cleanly.
                audioManager.adjustSuggestedStreamVolume(
                        dir,
                        AudioManager.USE_DEFAULT_STREAM_TYPE,
                        AudioManager.FLAG_SHOW_UI);
                afterMusic = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);

                // Step 2: If suggested stream didn't adjust STREAM_MUSIC, try STREAM_MUSIC directly.
                int desired = Math.max(0, Math.min(maxMusic, beforeMusic + (up ? 1 : -1)));
                if (afterMusic == beforeMusic) {
                    audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI);
                    afterMusic = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                }
                if (afterMusic == beforeMusic && desired != beforeMusic) {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, desired, AudioManager.FLAG_SHOW_UI);
                    afterMusic = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                }
            } catch (Throwable ignored) {}
        }

        boolean androidStreamMoved = (beforeMusic >= 0 && afterMusic >= 0 && afterMusic != beforeMusic);
        boolean atBoundary = (beforeMusic >= 0 && ((up && beforeMusic >= maxMusic) || (!up && beforeMusic <= 0)));

        // Step 3: On MCU-master Chinese head units where Android STREAM_MUSIC is locked/ignored
        // (including units fixed at max 15/15 while MCU amp is separate), dispatch hardware key + OEM MCU broadcast.
        if (!androidStreamMoved && (!atBoundary || platform != Platform.GENERIC_CAR)) {
            dispatchCarStereoMcuVolumeAsync(up);
        }

        if (afterMusic >= 0) {
            lastObservedMusicVol = afterMusic;
            return Math.round((afterMusic * 100f) / Math.max(1, maxMusic));
        }
        return -1;
    }

    private void dispatchCarStereoMcuVolumeAsync(final boolean up) {
        final int keyCode = up ? KeyEvent.KEYCODE_VOLUME_UP : KeyEvent.KEYCODE_VOLUME_DOWN;
        bgExec.execute(() -> {
            boolean keyInjected = false;
            try {
                Instrumentation inst = new Instrumentation();
                inst.sendKeyDownUpSync(keyCode);
                keyInjected = true;
            } catch (Throwable ignored) {}

            if (!keyInjected) {
                try {
                    Process p = Runtime.getRuntime().exec(new String[]{"input", "keyevent", String.valueOf(keyCode)});
                    p.waitFor();
                } catch (Throwable ignored) {}
            }

            // Send ONLY the detected head-unit platform's MCU volume broadcast (never spam other vendors)
            try {
                switch (platform) {
                    case MICRONTEK: {
                        Intent i = new Intent("com.microntek.irkeyDown");
                        i.putExtra("keyCode", up ? 273 : 281);
                        appCtx.sendBroadcast(i);
                        break;
                    }
                    case XYAUTO: {
                        appCtx.sendBroadcast(new Intent(up
                                ? "com.xyauto.broadcast.VOLUME_UP"
                                : "com.xyauto.broadcast.VOLUME_DOWN"));
                        break;
                    }
                    case FYT_SYU: {
                        appCtx.sendBroadcast(new Intent(up
                                ? "com.syu.ms.action.VOLUME_UP"
                                : "com.syu.ms.action.VOLUME_DOWN"));
                        break;
                    }
                    case TOPWAY_TS: {
                        appCtx.sendBroadcast(new Intent(up
                                ? "com.ts.MainUI.VOLUME_UP"
                                : "com.ts.MainUI.VOLUME_DOWN"));
                        break;
                    }
                    case KSW: {
                        appCtx.sendBroadcast(new Intent(up
                                ? "com.wits.ksw.VOLUME_UP"
                                : "com.wits.ksw.VOLUME_DOWN"));
                        break;
                    }
                    default: {
                        appCtx.sendBroadcast(new Intent(up
                                ? "android.intent.action.VOLUME_UP"
                                : "android.intent.action.VOLUME_DOWN"));
                        break;
                    }
                }
            } catch (Throwable ignored) {}

            // Re-sync actual AudioManager level after MCU processes key
            if (audioManager != null) {
                mainHandler.postDelayed(() -> {
                    try {
                        int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                        int max = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                        lastObservedMusicVol = cur;
                        callback.onCarVolumeChanged(Math.round((cur * 100f) / max));
                    } catch (Throwable ignored) {}
                }, 120L);
            }
        });
    }

    // -------------------------------------------------------------------------
    // 2. Car Stereo Bluetooth Sink Profiles (HEADSET_CLIENT=16, A2DP_SINK=11) + OEM State
    // -------------------------------------------------------------------------

    @SuppressLint("MissingPermission")
    public void initCarSinkProfiles() {
        if (!hasBluetoothPermission()) return;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) return;
            if (hfpClientProxy == null) {
                adapter.getProfileProxy(appCtx, sinkProfileListener, PROFILE_HEADSET_CLIENT);
            }
            if (a2dpSinkProxy == null) {
                adapter.getProfileProxy(appCtx, sinkProfileListener, PROFILE_A2DP_SINK);
            }
        } catch (Throwable ignored) {}
    }

    private void closeCarSinkProfiles() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null) {
                if (hfpClientProxy != null) {
                    adapter.closeProfileProxy(PROFILE_HEADSET_CLIENT, hfpClientProxy);
                    hfpClientProxy = null;
                }
                if (a2dpSinkProxy != null) {
                    adapter.closeProfileProxy(PROFILE_A2DP_SINK, a2dpSinkProxy);
                    a2dpSinkProxy = null;
                }
            }
        } catch (Throwable ignored) {}
    }

    public static final class BtSnapshot {
        public boolean connected;
        public String deviceName = "";
        public int batteryPct = -1;
        public int signalBars = -1;
        public BluetoothDevice device;
    }

    /**
     * Queries Car Head Unit Sink Profiles (HEADSET_CLIENT=16 & A2DP_SINK=11) + live OEM BT state
     * (broadcasts, Settings.System/Global, SystemProperties, and OEM BT app notifications).
     */
    @SuppressLint("MissingPermission")
    public BtSnapshot queryCarStereoBluetooth() {
        BtSnapshot out = new BtSnapshot();

        // 1. Official Android Car HEADSET_CLIENT (16) -> gives connected phone + real HFP battery & cellular signal!
        if (hasBluetoothPermission() && hfpClientProxy != null) {
            try {
                List<BluetoothDevice> devs = hfpClientProxy.getConnectedDevices();
                if (devs != null && !devs.isEmpty()) {
                    BluetoothDevice d = devs.get(0);
                    out.device = d;
                    out.connected = true;
                    out.deviceName = safeDevName(d);
                    readHfpClientAgEvents(hfpClientProxy, d, out);
                }
            } catch (Throwable ignored) {}
        }

        // 2. Official Android Car A2DP_SINK (11) -> connected phone streaming Bluetooth audio!
        if (!out.connected && hasBluetoothPermission() && a2dpSinkProxy != null) {
            try {
                List<BluetoothDevice> devs = a2dpSinkProxy.getConnectedDevices();
                if (devs != null && !devs.isEmpty()) {
                    BluetoothDevice d = devs.get(0);
                    out.device = d;
                    out.connected = true;
                    out.deviceName = safeDevName(d);
                }
            } catch (Throwable ignored) {}
        }

        // 3. Merge live OEM Car Stereo Bluetooth broadcast cache (FYT, Topway, XYAuto, MTC, Goodocom)
        if (oemBtKnown && oemBtConnected) {
            out.connected = true;
            if (out.deviceName.isEmpty() && !oemBtDeviceName.isEmpty()) {
                out.deviceName = oemBtDeviceName;
            }
            if (out.batteryPct < 0 && oemBtBatteryPct >= 0) {
                out.batteryPct = oemBtBatteryPct;
            }
            if (out.signalBars < 0 && oemBtSignalBars >= 0) {
                out.signalBars = oemBtSignalBars;
            }
        }

        // 4. Probe read-only OEM SystemProperties & Settings.System/Global (works immediately on boot!)
        probeOemSettingsAndProps(out);

        // 5. Fallback: inspect ongoing notification posted by the car stereo's OEM Bluetooth Phone app
        if (!out.connected && !activeBtPhonePkg.isEmpty()) {
            CarNotificationListener.OemBtNotifInfo info =
                    CarNotificationListener.findOemBluetoothNotification(activeBtPhonePkg);
            if (info != null && info.connected) {
                out.connected = true;
                if (!info.deviceName.isEmpty()) {
                    out.deviceName = info.deviceName;
                }
            }
        }

        return out;
    }

    private void readHfpClientAgEvents(BluetoothProfile proxy, BluetoothDevice dev, BtSnapshot out) {
        try {
            Method m = proxy.getClass().getMethod("getCurrentAgEvents", BluetoothDevice.class);
            Object res = m.invoke(proxy, dev);
            if (res instanceof Bundle) {
                Bundle b = (Bundle) res;
                int bat = b.getInt("android.bluetooth.headsetclient.extra.BATTERY_LEVEL", -1);
                if (bat >= 0 && bat <= 5) {
                    out.batteryPct = Math.min(100, bat * 20);
                } else if (bat > 5 && bat <= 100) {
                    out.batteryPct = bat;
                }
                int sig = b.getInt("android.bluetooth.headsetclient.extra.NETWORK_SIGNAL_STRENGTH", -1);
                if (sig >= 0 && sig <= 5) {
                    out.signalBars = mapFiveScaleToFourBars(sig);
                }
            }
        } catch (Throwable ignored) {}
    }

    private void probeOemSettingsAndProps(BtSnapshot out) {
        // Check common Chinese Android Car Stereo Settings.System / Settings.Global keys
        String[] connKeys = {"bt_connect_state", "bt_state", "syu_bt_connect", "ts_bt_connect", "xy_bt_connect"};
        String[] nameKeys = {"bt_device_name", "bt_phone_name", "bt_connect_name", "syu_bt_name", "ts_bt_name"};
        String[] batKeys = {"bt_battery", "bt_battery_level", "phone_battery"};
        String[] sigKeys = {"bt_signal", "bt_signal_level", "phone_signal"};

        for (String k : connKeys) {
            int v = readIntSetting(k, -1);
            if (v == 1 || v == 2) {
                out.connected = true;
                break;
            }
        }
        if (out.deviceName.isEmpty()) {
            for (String k : nameKeys) {
                String s = readStringSetting(k);
                if (!s.isEmpty() && !"null".equalsIgnoreCase(s) && !"none".equalsIgnoreCase(s)) {
                    out.deviceName = s;
                    out.connected = true;
                    break;
                }
            }
        }
        if (out.connected && out.batteryPct < 0) {
            for (String k : batKeys) {
                int v = readIntSetting(k, -1);
                if (v >= 0 && v <= 5) {
                    out.batteryPct = Math.min(100, v * 20);
                    break;
                } else if (v > 5 && v <= 100) {
                    out.batteryPct = v;
                    break;
                }
            }
        }
        if (out.connected && out.signalBars < 0) {
            for (String k : sigKeys) {
                int v = readIntSetting(k, -1);
                if (v >= 0 && v <= 5) {
                    out.signalBars = mapFiveScaleToFourBars(v);
                    break;
                }
            }
        }

        // Read-only SystemProperties check (FYT / SYU / Topway / XYAuto)
        if (!out.connected) {
            String pConn = getSystemProperty("sys.bt.connect");
            if (pConn.isEmpty()) pConn = getSystemProperty("persist.syu.bt.connect");
            if ("1".equals(pConn) || "true".equalsIgnoreCase(pConn)) {
                out.connected = true;
            }
        }
        if (out.deviceName.isEmpty()) {
            String pName = getSystemProperty("sys.bt.name");
            if (pName.isEmpty()) pName = getSystemProperty("persist.syu.bt.name");
            if (pName.isEmpty()) pName = getSystemProperty("sys.fyt.bt.name");
            if (!pName.isEmpty() && !"null".equalsIgnoreCase(pName)) {
                out.deviceName = pName;
                out.connected = true;
            }
        }
    }

    /**
     * Probes OEM Car Stereo Bluetooth Phone call-log ContentProviders when standard CallLog is empty.
     */
    public boolean queryOemLastCallFallback() {
        for (String uriStr : OEM_CALLLOG_URIS) {
            Cursor c = null;
            try {
                c = appCtx.getContentResolver().query(Uri.parse(uriStr), null, null, null, null);
                if (c != null && c.moveToFirst()) {
                    String num = firstNonEmptyColumn(c, "number", "phone", "phone_number", "call_number", "tel");
                    String name = firstNonEmptyColumn(c, "name", "cached_name", "contact_name", "caller_name");
                    String display = !name.isEmpty() ? name : num;
                    if (!display.isEmpty()) {
                        String dateStr = firstNonEmptyColumn(c, "date_str", "time_str", "call_time");
                        if (dateStr.isEmpty()) {
                            long ms = readLongColumn(c, "date", "time", "timestamp");
                            dateStr = new SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
                                    .format(new Date(ms > 0L ? ms : System.currentTimeMillis()));
                        }
                        int type = (int) readLongColumn(c, "type", "call_type", "state");
                        if (type < 1 || type > 3) type = 1;
                        callback.onCarOemCallUpdated(display, dateStr, type);
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.close();
            }
        }
        return false;
    }

    /**
     * Forwards Play/Pause/Prev/Next commands to the head unit's OEM BT Music service when no
     * standard Android MediaSession owns playback.
     */
    public void sendOemMediaControl(int action) {
        try {
            int keyCode = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            if (action == NativeBridge.ACTION_MEDIA_PREV) keyCode = KeyEvent.KEYCODE_MEDIA_PREVIOUS;
            else if (action == NativeBridge.ACTION_MEDIA_NEXT) keyCode = KeyEvent.KEYCODE_MEDIA_NEXT;

            switch (platform) {
                case MICRONTEK: {
                    int mtcCode = (action == NativeBridge.ACTION_MEDIA_PREV) ? 298
                            : (action == NativeBridge.ACTION_MEDIA_NEXT ? 299 : 301);
                    Intent i = new Intent("com.microntek.irkeyDown");
                    i.putExtra("keyCode", mtcCode);
                    appCtx.sendBroadcast(i);
                    break;
                }
                case FYT_SYU: {
                    String act = (action == NativeBridge.ACTION_MEDIA_PREV) ? "com.syu.bt.music.prev"
                            : (action == NativeBridge.ACTION_MEDIA_NEXT ? "com.syu.bt.music.next" : "com.syu.bt.music.pp");
                    appCtx.sendBroadcast(new Intent(act));
                    break;
                }
                case TOPWAY_TS: {
                    String act = (action == NativeBridge.ACTION_MEDIA_PREV) ? "com.ts.bt.music.prev"
                            : (action == NativeBridge.ACTION_MEDIA_NEXT ? "com.ts.bt.music.next" : "com.ts.bt.music.playpause");
                    appCtx.sendBroadcast(new Intent(act));
                    break;
                }
                case XYAUTO: {
                    String act = (action == NativeBridge.ACTION_MEDIA_PREV) ? "com.xyauto.bt.music.prev"
                            : (action == NativeBridge.ACTION_MEDIA_NEXT ? "com.xyauto.bt.music.next" : "com.xyauto.bt.music.playpause");
                    appCtx.sendBroadcast(new Intent(act));
                    break;
                }
                default:
                    break;
            }

            // Standard AVRCP / media button broadcast fallback targeted to active BT Music app
            String btMusic = getActiveBtMusicPackage();
            if (!btMusic.isEmpty()) {
                long now = SystemClock.uptimeMillis();
                Intent down = new Intent(Intent.ACTION_MEDIA_BUTTON);
                down.setPackage(btMusic);
                down.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
                appCtx.sendBroadcast(down);

                Intent up = new Intent(Intent.ACTION_MEDIA_BUTTON);
                up.setPackage(btMusic);
                up.putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));
                appCtx.sendBroadcast(up);
            }
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    // Internal Broadcast Parsing & Platform Detection Helpers
    // -------------------------------------------------------------------------

    private void parseOemBtExtras(Bundle ex) {
        boolean changed = false;
        String name = firstStringExtra(ex, "device_name", "bt_name", "dev_name", "phone_name", "remote_name", "name");
        if (!name.isEmpty() && !"null".equalsIgnoreCase(name)) {
            oemBtDeviceName = name;
            changed = true;
        }

        if (ex.containsKey("connected") || ex.containsKey("bt_connected") || ex.containsKey("is_connected")) {
            boolean c = ex.getBoolean("connected",
                    ex.getBoolean("bt_connected", ex.getBoolean("is_connected", oemBtConnected)));
            oemBtKnown = true;
            oemBtConnected = c;
            if (!c) {
                oemBtBatteryPct = -1;
                oemBtSignalBars = -1;
            }
            changed = true;
        } else {
            int st = firstIntExtra(ex, -1, "connect_state", "bt_state", "state", "status");
            if (st >= 0) {
                oemBtKnown = true;
                // On most OEM BT stacks: 0 = disconnected, 1/2/3/4/5 = connected/talking/ringing
                oemBtConnected = (st >= 1);
                if (!oemBtConnected) {
                    oemBtBatteryPct = -1;
                    oemBtSignalBars = -1;
                }
                changed = true;
            }
        }

        int bat = firstIntExtra(ex, -1, "battery", "battery_level", "bat", "bt_battery", "phone_battery");
        if (bat >= 0 && bat <= 5) {
            oemBtBatteryPct = Math.min(100, bat * 20);
            oemBtKnown = true;
            oemBtConnected = true;
            changed = true;
        } else if (bat > 5 && bat <= 100) {
            oemBtBatteryPct = bat;
            oemBtKnown = true;
            oemBtConnected = true;
            changed = true;
        }

        int sig = firstIntExtra(ex, Integer.MIN_VALUE, "signal", "signal_level", "sig_level", "bt_signal", "phone_signal", "rssi");
        if (sig >= 0 && sig <= 5) {
            oemBtSignalBars = mapFiveScaleToFourBars(sig);
            oemBtKnown = true;
            oemBtConnected = true;
            changed = true;
        } else if (sig < 0 && sig > -120) {
            oemBtSignalBars = (sig >= -60) ? 4 : (sig >= -72 ? 3 : (sig >= -84 ? 2 : (sig >= -96 ? 1 : 0)));
            oemBtKnown = true;
            oemBtConnected = true;
            changed = true;
        }

        if (changed) {
            callback.onCarBtTelemetryUpdated();
        }
    }

    private void parseOemMusicExtras(Bundle ex) {
        String title = firstStringExtra(ex, "title", "track", "song", "music_title", "bt_title", "name");
        String artist = firstStringExtra(ex, "artist", "singer", "music_artist", "bt_artist");
        String album = firstStringExtra(ex, "album", "music_album", "bt_album");

        boolean hasPlayField = ex.containsKey("playing") || ex.containsKey("is_playing")
                || ex.containsKey("play_state") || ex.containsKey("state");
        boolean playing = oemMediaPlaying;
        if (ex.containsKey("playing")) {
            playing = ex.getBoolean("playing", playing);
        } else if (ex.containsKey("is_playing")) {
            playing = ex.getBoolean("is_playing", playing);
        } else {
            int ps = firstIntExtra(ex, -1, "play_state", "state");
            if (ps >= 0) playing = (ps == 1 || ps == 3);
        }

        long dur = firstLongExtra(ex, -1L, "duration", "total_time", "total");
        long pos = firstLongExtra(ex, -1L, "position", "cur_time", "current");

        // Also unpack AOSP Car AVRCP-Controller MediaMetadata & PlaybackState parcelables
        try {
            Object metaObj = ex.get("android.bluetooth.avrcp-controller.profile.extra.METADATA");
            if (!(metaObj instanceof MediaMetadata)) {
                metaObj = ex.get("metadata");
            }
            if (metaObj instanceof MediaMetadata) {
                MediaMetadata mm = (MediaMetadata) metaObj;
                String mt = mm.getString(MediaMetadata.METADATA_KEY_TITLE);
                if (mt != null && !mt.trim().isEmpty()) title = mt.trim();
                String ma = mm.getString(MediaMetadata.METADATA_KEY_ARTIST);
                if (ma != null && !ma.trim().isEmpty()) artist = ma.trim();
                String mal = mm.getString(MediaMetadata.METADATA_KEY_ALBUM);
                if (mal != null && !mal.trim().isEmpty()) album = mal.trim();
                long md = mm.getLong(MediaMetadata.METADATA_KEY_DURATION);
                if (md > 0L) dur = md;
            }
            Object pbObj = ex.get("android.bluetooth.avrcp-controller.profile.extra.PLAYBACK");
            if (!(pbObj instanceof PlaybackState)) {
                pbObj = ex.get("playback_state");
            }
            if (pbObj instanceof PlaybackState) {
                PlaybackState pb = (PlaybackState) pbObj;
                hasPlayField = true;
                int st = pb.getState();
                playing = (st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING);
                if (pb.getPosition() >= 0L) pos = pb.getPosition();
            }
        } catch (Throwable ignored) {}

        if (title.isEmpty() && artist.isEmpty() && !hasPlayField && dur < 0L) {
            return;
        }
        if (!title.isEmpty()) oemMediaTitle = title;
        if (!artist.isEmpty()) oemMediaArtist = artist;
        if (!album.isEmpty()) oemMediaAlbum = album;
        oemMediaPlaying = playing;
        if (dur > 0L) oemMediaDurationMs = (dur < 10000L) ? dur * 1000L : dur;
        if (pos >= 0L) oemMediaPositionMs = (oemMediaDurationMs > 0L && pos < 10000L && pos * 1000L <= oemMediaDurationMs) ? pos * 1000L : pos;

        callback.onCarOemMediaUpdated(
                oemMediaTitle,
                oemMediaArtist,
                oemMediaAlbum.isEmpty() ? "Bluetooth Audio" : oemMediaAlbum,
                getActiveBtMusicPackage(),
                oemMediaPlaying,
                oemMediaPositionMs,
                oemMediaDurationMs);
    }

    private void parseOemCallExtras(Bundle ex) {
        String num = firstStringExtra(ex, "number", "phone_number", "call_number", "tel");
        String cname = firstStringExtra(ex, "caller_name", "call_name", "contact_name");
        String display = !cname.isEmpty() ? cname : num;
        if (display.isEmpty()) return;
        int type = firstIntExtra(ex, 1, "call_type", "direction");
        if (type < 1 || type > 3) type = 1;
        String dateStr = new SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(new Date());
        callback.onCarOemCallUpdated(display, dateStr, type);
    }

    private void registerReceivers() {
        if (!receiversRegistered) {
            try {
                IntentFilter f = new IntentFilter();
                for (String act : OEM_BT_AND_MEDIA_ACTIONS) {
                    f.addAction(act);
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    appCtx.registerReceiver(carStereoReceiver, f, Context.RECEIVER_EXPORTED);
                } else {
                    appCtx.registerReceiver(carStereoReceiver, f);
                }
                receiversRegistered = true;
            } catch (Throwable ignored) {}
        }
        if (!volumeObserverRegistered) {
            try {
                appCtx.getContentResolver().registerContentObserver(
                        Settings.System.CONTENT_URI, true, systemVolumeObserver);
                volumeObserverRegistered = true;
            } catch (Throwable ignored) {}
        }
    }

    private void unregisterReceivers() {
        if (receiversRegistered) {
            try {
                appCtx.unregisterReceiver(carStereoReceiver);
            } catch (Throwable ignored) {}
            receiversRegistered = false;
        }
        if (volumeObserverRegistered) {
            try {
                appCtx.getContentResolver().unregisterContentObserver(systemVolumeObserver);
            } catch (Throwable ignored) {}
            volumeObserverRegistered = false;
        }
    }

    private boolean hasBluetoothPermission() {
        return Build.VERSION.SDK_INT < 31
                || appCtx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressLint("MissingPermission")
    private String safeDevName(BluetoothDevice d) {
        if (d == null) return "";
        try {
            String n = d.getName();
            if (n != null && !n.trim().isEmpty()) return n.trim();
            String a = d.getAddress();
            return a == null ? "" : a;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private int readIntSetting(String key, int fallback) {
        try {
            int v = Settings.System.getInt(appCtx.getContentResolver(), key, Integer.MIN_VALUE);
            if (v != Integer.MIN_VALUE) return v;
        } catch (Throwable ignored) {}
        try {
            int v = Settings.Global.getInt(appCtx.getContentResolver(), key, Integer.MIN_VALUE);
            if (v != Integer.MIN_VALUE) return v;
        } catch (Throwable ignored) {}
        return fallback;
    }

    private String readStringSetting(String key) {
        try {
            String s = Settings.System.getString(appCtx.getContentResolver(), key);
            if (s != null && !s.trim().isEmpty()) return s.trim();
        } catch (Throwable ignored) {}
        try {
            String s = Settings.Global.getString(appCtx.getContentResolver(), key);
            if (s != null && !s.trim().isEmpty()) return s.trim();
        } catch (Throwable ignored) {}
        return "";
    }

    private static String getSystemProperty(String key) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            Object val = get.invoke(null, key, "");
            return val != null ? val.toString().trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static Platform detectPlatform(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        if (isPkgInstalled(pm, "com.syu.ms") || isPkgInstalled(pm, "com.syu.bt") || isPkgInstalled(pm, "com.fyt.bt")) {
            return Platform.FYT_SYU;
        }
        if (isPkgInstalled(pm, "com.ts.MainUI") || isPkgInstalled(pm, "com.ts.bt") || isPkgInstalled(pm, "com.tw.bt")) {
            return Platform.TOPWAY_TS;
        }
        if (isPkgInstalled(pm, "com.xyauto.bt") || isPkgInstalled(pm, "com.atc.bt")
                || isPkgInstalled(pm, "com.autochips.bluetooth") || isPkgInstalled(pm, "com.goodocom.gocsdk")) {
            return Platform.XYAUTO;
        }
        if (isPkgInstalled(pm, "com.microntek.bluetooth") || isPkgInstalled(pm, "com.microntek.bt")
                || isPkgInstalled(pm, "com.hct.bt")) {
            return Platform.MICRONTEK;
        }
        if (isPkgInstalled(pm, "com.wits.ksw") || isPkgInstalled(pm, "com.wits.pms")) {
            return Platform.KSW;
        }
        return Platform.GENERIC_CAR;
    }

    private static boolean isPkgInstalled(PackageManager pm, String pkg) {
        try {
            pm.getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int mapFiveScaleToFourBars(int level0to5) {
        if (level0to5 <= 0) return 0;
        if (level0to5 == 1) return 1;
        if (level0to5 == 2) return 2;
        if (level0to5 == 3) return 3;
        return 4;
    }

    private static String firstStringExtra(Bundle b, String... keys) {
        for (String k : keys) {
            if (!b.containsKey(k)) continue;
            Object o = b.get(k);
            if (o != null) {
                String s = o.toString().trim();
                if (!s.isEmpty()) return s;
            }
        }
        return "";
    }

    private static int firstIntExtra(Bundle b, int fallback, String... keys) {
        for (String k : keys) {
            if (!b.containsKey(k)) continue;
            Object o = b.get(k);
            if (o instanceof Number) return ((Number) o).intValue();
            if (o != null) {
                try {
                    return Integer.parseInt(o.toString().trim());
                } catch (Throwable ignored) {}
            }
        }
        return fallback;
    }

    private static long firstLongExtra(Bundle b, long fallback, String... keys) {
        for (String k : keys) {
            if (!b.containsKey(k)) continue;
            Object o = b.get(k);
            if (o instanceof Number) return ((Number) o).longValue();
            if (o != null) {
                try {
                    return Long.parseLong(o.toString().trim());
                } catch (Throwable ignored) {}
            }
        }
        return fallback;
    }

    private static String firstNonEmptyColumn(Cursor c, String... cols) {
        for (String name : cols) {
            int idx = c.getColumnIndex(name);
            if (idx >= 0) {
                String v = c.getString(idx);
                if (v != null && !v.trim().isEmpty()) return v.trim();
            }
        }
        return "";
    }

    private static long readLongColumn(Cursor c, String... cols) {
        for (String name : cols) {
            int idx = c.getColumnIndex(name);
            if (idx >= 0) {
                try {
                    return c.getLong(idx);
                } catch (Throwable ignored) {}
            }
        }
        return 0L;
    }
}
