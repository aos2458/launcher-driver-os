package com.rustcar.launcher;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.BassBoost;
import android.media.audiofx.Equalizer;
import android.media.audiofx.Virtualizer;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.CallLog;
import android.provider.Settings;
import android.util.LruCache;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Android 7.1 (API 25) – Android 16 (API 36) Hardware & OS Bridge.
 * Zero external libraries; uses a single background executor and strict LRU bitmap caching
 * to keep RAM usage minimal on older 1GB RAM car head units.
 */
public final class SystemBridge {

    public static final class AppEntry {
        public final String packageName;
        public final String label;
        public final boolean isSystem;

        public AppEntry(String packageName, String label, boolean isSystem) {
            this.packageName = packageName;
            this.label = label;
            this.isSystem = isSystem;
        }
    }

    public interface UpdateListener {
        void onSystemStateUpdated();
        void onAlbumArtUpdated(Bitmap art);
        void onAppsLoaded();
    }

    private final Context appCtx;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService bgExec = Executors.newSingleThreadExecutor();
    private final ExecutorService iconExec = Executors.newFixedThreadPool(2);
    private final UpdateListener listener;

    private final AudioManager audioManager;
    private volatile List<AppEntry> installedApps = new ArrayList<>();
    private final HashMap<String, AppEntry> appMap = new HashMap<>();

    // Strictly bounded LRU icon cache (~1.8 MB max RAM even with 100+ apps installed!)
    private final LruCache<String, Bitmap> iconCache = new LruCache<String, Bitmap>(48) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return 1;
        }
    };
    private final Set<String> iconLoading = Collections.synchronizedSet(new HashSet<String>());

    // AudioEffect real-time EQ (Page 2 built-in controls)
    private Equalizer equalizer;
    private BassBoost bassBoost;
    private Virtualizer virtualizer;

    // Active MediaSession controller
    private MediaController activeMediaController;
    private final MediaController.Callback mediaCallback = new MediaController.Callback() {
        @Override
        public void onMetadataChanged(MediaMetadata metadata) {
            pushMediaState(activeMediaController);
        }

        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            pushMediaState(activeMediaController);
        }
    };

    // GPS & Weather
    private LocationManager locationManager;
    private double lastLat = 13.7563; // Default Bangkok fallback if GPS unavailable
    private double lastLon = 100.5018;
    private boolean hasGpsCoords = false;
    private long lastWeatherFetchMs = 0L;
    private final LocationListener locationListener = new LocationListener() {
        @Override
        public void onLocationChanged(Location loc) {
            if (loc == null) return;
            lastLat = loc.getLatitude();
            lastLon = loc.getLongitude();
            hasGpsCoords = true;
            float speedKmh = loc.hasSpeed() ? (loc.getSpeed() * 3.6f) : 0f;
            if (speedKmh < 1.2f) speedKmh = 0f; // Filter GPS drift when parked
            float bearing = loc.hasBearing() ? loc.getBearing() : 0f;
            String coords = String.format(Locale.US, "%.4f, %.4f", lastLat, lastLon);
            NativeBridge.nativeUpdateGps(speedKmh, bearing, true, coords);
            listener.onSystemStateUpdated();
            if (System.currentTimeMillis() - lastWeatherFetchMs > 30 * 60 * 1000L) {
                refreshWeatherAsync(false);
            }
        }

        @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
        @Override public void onProviderEnabled(String provider) {}
        @Override public void onProviderDisabled(String provider) {}
    };

    public SystemBridge(Context context, UpdateListener listener) {
        this.appCtx = context.getApplicationContext();
        this.listener = listener;
        this.audioManager = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
        this.locationManager = (LocationManager) appCtx.getSystemService(Context.LOCATION_SERVICE);

        CarNotificationListener.setCallback(() -> mainHandler.post(this::refreshMediaController));
    }

    public List<AppEntry> getInstalledApps() {
        return installedApps;
    }

    public void start() {
        loadInstalledAppsAsync();
        initAudioEffects();
        refreshMediaController();
        refreshBluetoothAsync();
        refreshLastCallAsync();
        startLocationUpdates();
        refreshWeatherAsync(false);
        syncVolumeToRust(false);
    }

    public void resume() {
        refreshMediaController();
        refreshBluetoothAsync();
        refreshLastCallAsync();
    }

    public void destroy() {
        try {
            if (locationManager != null) {
                locationManager.removeUpdates(locationListener);
            }
        } catch (Throwable ignored) {}
        detachMediaController();
        releaseAudioEffects();
        bgExec.shutdownNow();
        iconExec.shutdownNow();
    }

    // -------------------------------------------------------------------------
    // App Discovery & Bounded LRU Icon Cache
    // -------------------------------------------------------------------------

    public void loadInstalledAppsAsync() {
        bgExec.execute(() -> {
            PackageManager pm = appCtx.getPackageManager();
            String selfPkg = appCtx.getPackageName();
            HashMap<String, AppEntry> found = new HashMap<>();

            // 1. Standard launchable apps
            Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
            mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(mainIntent, 0);
            if (list != null) {
                for (ResolveInfo ri : list) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.equals(selfPkg)) continue;
                    CharSequence lblCs = ri.loadLabel(pm);
                    String lbl = lblCs != null ? lblCs.toString().trim() : pkg;
                    boolean isSys = (ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    if (!found.containsKey(pkg)) {
                        found.put(pkg, new AppEntry(pkg, lbl, isSys));
                    }
                }
            }

            // 2. Also discover hidden OEM DSP / Equalizer Control Panels!
            try {
                Intent eqIntent = new Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL);
                List<ResolveInfo> eqList = pm.queryIntentActivities(eqIntent, 0);
                if (eqList != null) {
                    for (ResolveInfo ri : eqList) {
                        if (ri.activityInfo == null) continue;
                        String pkg = ri.activityInfo.packageName;
                        if (pkg == null || pkg.equals(selfPkg) || found.containsKey(pkg)) continue;
                        CharSequence lblCs = ri.loadLabel(pm);
                        String lbl = lblCs != null ? lblCs.toString().trim() : "System EQ";
                        found.put(pkg, new AppEntry(pkg, lbl, true));
                    }
                }
            } catch (Throwable ignored) {}

            List<AppEntry> sorted = new ArrayList<>(found.values());
            Collections.sort(sorted, new Comparator<AppEntry>() {
                @Override
                public int compare(AppEntry a, AppEntry b) {
                    return a.label.compareToIgnoreCase(b.label);
                }
            });

            StringBuilder sb = new StringBuilder(sorted.size() * 40);
            for (AppEntry e : sorted) {
                sb.append(e.packageName.replace('\t', ' ').replace('\n', ' '))
                  .append('\t')
                  .append(e.label.replace('\t', ' ').replace('\n', ' '))
                  .append('\t')
                  .append(e.isSystem ? '1' : '0')
                  .append('\n');
            }

            synchronized (appMap) {
                appMap.clear();
                for (AppEntry e : sorted) appMap.put(e.packageName, e);
            }
            installedApps = sorted;
            NativeBridge.nativeSetInstalledApps(sb.toString());

            mainHandler.post(listener::onAppsLoaded);
        });
    }

    /**
     * Non-blocking icon getter: returns cached downsampled Bitmap immediately if present,
     * or schedules background decode and triggers a redraw once ready.
     */
    public void prewarmIcons(String[] pkgs) {
        if (pkgs == null) return;
        for (String pkg : pkgs) {
            if (pkg != null && !pkg.isEmpty() && !NativeBridge.INTERNAL_SETTINGS_PKG.equals(pkg)) {
                getAppIcon(pkg);
            }
        }
    }

    public Bitmap getAppIcon(final String pkg) {
        if (pkg == null || pkg.isEmpty() || NativeBridge.INTERNAL_SETTINGS_PKG.equals(pkg)) {
            return null;
        }
        Bitmap cached = iconCache.get(pkg);
        if (cached != null) return cached;

        if (iconLoading.add(pkg)) {
            iconExec.execute(() -> {
                try {
                    PackageManager pm = appCtx.getPackageManager();
                    Drawable d = null;
                    try {
                        Intent li = pm.getLaunchIntentForPackage(pkg);
                        if (li != null && li.getComponent() != null) {
                            d = pm.getActivityIcon(li.getComponent());
                        }
                    } catch (Throwable ignored) {}
                    if (d == null) {
                        d = pm.getApplicationIcon(pkg);
                    }
                    Bitmap bmp = drawableToSmallBitmap(d, 192);
                    if (bmp != null) {
                        iconCache.put(pkg, bmp);
                        mainHandler.post(listener::onSystemStateUpdated);
                    }
                } catch (Throwable ignored) {
                } finally {
                    iconLoading.remove(pkg);
                }
            });
        }
        return null;
    }

    private static Bitmap drawableToSmallBitmap(Drawable d, int sizePx) {
        if (d == null) return null;
        if (d instanceof BitmapDrawable) {
            Bitmap src = ((BitmapDrawable) d).getBitmap();
            if (src != null && !src.isRecycled()) {
                if (src.getWidth() <= sizePx && src.getHeight() <= sizePx) {
                    return src;
                }
                return Bitmap.createScaledBitmap(src, sizePx, sizePx, true);
            }
        }
        Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        d.setBounds(0, 0, sizePx, sizePx);
        d.draw(c);
        return bmp;
    }

    // -------------------------------------------------------------------------
    // App / DSP / Map / Phone / Voice Launching
    // -------------------------------------------------------------------------

    public boolean launchPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            PackageManager pm = appCtx.getPackageManager();
            Intent i = pm.getLaunchIntentForPackage(pkg);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                appCtx.startActivity(i);
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * Launches the Android Head Unit's native DSP / Equalizer app!
     * Tries: (1) Configured/auto-detected package launcher intent,
     *        (2) Configured package via DISPLAY_AUDIO_EFFECT_CONTROL_PANEL,
     *        (3) Generic Android DISPLAY_AUDIO_EFFECT_CONTROL_PANEL,
     *        (4) Android Sound Settings fallback.
     */
    public boolean launchDspApp(String dspPkg) {
        if (dspPkg != null && !dspPkg.isEmpty()) {
            if (launchPackage(dspPkg)) {
                return true;
            }
            try {
                Intent eq = new Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL);
                eq.setPackage(dspPkg);
                eq.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, appCtx.getPackageName());
                eq.putExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0);
                eq.putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC);
                eq.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                appCtx.startActivity(eq);
                return true;
            } catch (Throwable ignored) {}
        }

        // Generic Android DSP/EQ Control Panel intent (opens MusicFX / SoundAlive / Dolby / OEM EQ)
        try {
            Intent eq = new Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL);
            eq.putExtra(AudioEffect.EXTRA_PACKAGE_NAME, appCtx.getPackageName());
            eq.putExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0);
            eq.putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC);
            eq.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(eq);
            return true;
        } catch (Throwable ignored) {}

        return false;
    }

    public boolean launchMapApp(String mapPkg) {
        if (mapPkg != null && !mapPkg.isEmpty() && launchPackage(mapPkg)) {
            return true;
        }
        try {
            Intent geo = new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q="));
            geo.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(geo);
            return true;
        } catch (Throwable ignored) {}
        return false;
    }

    public void launchVoice(String voicePkg) {
        try {
            Intent i = new Intent(Intent.ACTION_VOICE_COMMAND);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
            return;
        } catch (Throwable ignored) {}
        try {
            Intent i = new Intent(Intent.ACTION_ASSIST);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
            return;
        } catch (Throwable ignored) {}
        if (voicePkg != null && !voicePkg.isEmpty()) {
            launchPackage(voicePkg);
        }
    }

    public void launchPhone(String phonePkg) {
        if (phonePkg != null && !phonePkg.isEmpty() && launchPackage(phonePkg)) {
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_DIAL);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {}
    }

    public void openBluetoothSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {}
    }

    public void openHomeSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_HOME_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {
            openSystemSettings();
        }
    }

    public void openNotificationAccessSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {
            openSystemSettings();
        }
    }

    public void openSystemSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    // Volume & Hardware Equalizer (Page 2)
    // -------------------------------------------------------------------------

    public void adjustVolume(boolean up) {
        if (audioManager == null) return;
        try {
            audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                    0);
            syncVolumeToRust(true);
        } catch (Throwable ignored) {}
    }

    private void syncVolumeToRust(boolean notify) {
        if (audioManager == null) return;
        try {
            int cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            int max = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
            int pct = Math.round((cur * 100f) / max);
            if (notify) {
                NativeBridge.nativeUpdateVolume(pct);
                listener.onSystemStateUpdated();
            }
        } catch (Throwable ignored) {}
    }

    private void initAudioEffects() {
        try {
            equalizer = new Equalizer(0, 0);
            equalizer.setEnabled(true);
        } catch (Throwable ignored) {
            equalizer = null;
        }
        try {
            bassBoost = new BassBoost(0, 0);
            bassBoost.setEnabled(true);
        } catch (Throwable ignored) {
            bassBoost = null;
        }
        try {
            virtualizer = new Virtualizer(0, 0);
            virtualizer.setEnabled(true);
        } catch (Throwable ignored) {
            virtualizer = null;
        }
    }

    public void applyEqParams(String csv) {
        if (csv == null || csv.isEmpty()) return;
        String[] parts = csv.split(",");
        if (parts.length < 7) return;
        try {
            if (equalizer != null) {
                short bands = equalizer.getNumberOfBands();
                short[] range = equalizer.getBandLevelRange();
                short minLvl = range[0];
                short maxLvl = range[1];
                int n = Math.min(bands, 5);
                for (short i = 0; i < n; i++) {
                    int val = Integer.parseInt(parts[i].trim()); // -100..100
                    float norm = (val + 100f) / 200f;
                    short target = (short) (minLvl + Math.round(norm * (maxLvl - minLvl)));
                    equalizer.setBandLevel(i, target);
                }
            }
            if (bassBoost != null && bassBoost.getStrengthSupported()) {
                int bass = Integer.parseInt(parts[5].trim()); // 0..100
                bassBoost.setStrength((short) Math.max(0, Math.min(1000, bass * 10)));
            }
            if (virtualizer != null && virtualizer.getStrengthSupported()) {
                int virt = Integer.parseInt(parts[6].trim()); // 0..100
                virtualizer.setStrength((short) Math.max(0, Math.min(1000, virt * 10)));
            }
        } catch (Throwable ignored) {}
    }

    private void releaseAudioEffects() {
        try { if (equalizer != null) equalizer.release(); } catch (Throwable ignored) {}
        try { if (bassBoost != null) bassBoost.release(); } catch (Throwable ignored) {}
        try { if (virtualizer != null) virtualizer.release(); } catch (Throwable ignored) {}
        equalizer = null;
        bassBoost = null;
        virtualizer = null;
    }

    // -------------------------------------------------------------------------
    // Media Now Playing & Transport Controls
    // -------------------------------------------------------------------------

    public void refreshMediaController() {
        try {
            MediaSessionManager msm = (MediaSessionManager) appCtx.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) return;
            ComponentName cn = new ComponentName(appCtx, CarNotificationListener.class);
            List<MediaController> list = msm.getActiveSessions(cn);
            MediaController chosen = null;
            if (list != null && !list.isEmpty()) {
                chosen = list.get(0);
                for (MediaController mc : list) {
                    PlaybackState ps = mc.getPlaybackState();
                    if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) {
                        chosen = mc;
                        break;
                    }
                }
            }
            if (chosen != activeMediaController) {
                detachMediaController();
                activeMediaController = chosen;
                if (activeMediaController != null) {
                    activeMediaController.registerCallback(mediaCallback, mainHandler);
                }
            }
            pushMediaState(activeMediaController);
        } catch (SecurityException ignored) {
            // Notification access not yet granted — transport controls still work via AudioManager!
        } catch (Throwable ignored) {}
    }

    private void detachMediaController() {
        if (activeMediaController != null) {
            try {
                activeMediaController.unregisterCallback(mediaCallback);
            } catch (Throwable ignored) {}
            activeMediaController = null;
        }
    }

    private void pushMediaState(MediaController mc) {
        if (mc == null) {
            boolean musicActive = audioManager != null && audioManager.isMusicActive();
            NativeBridge.nativeUpdateMedia(
                    musicActive ? "Audio Playing" : "No Media Playing",
                    musicActive ? "Enable Media Access in Settings for track info" : "Tap to open music player",
                    "",
                    "",
                    musicActive,
                    0f);
            listener.onSystemStateUpdated();
            return;
        }
        MediaMetadata meta = mc.getMetadata();
        PlaybackState ps = mc.getPlaybackState();
        String title = "";
        String artist = "";
        String album = "";
        long duration = 0;
        Bitmap art = null;

        if (meta != null) {
            title = safeStr(meta.getString(MediaMetadata.METADATA_KEY_TITLE));
            artist = safeStr(meta.getString(MediaMetadata.METADATA_KEY_ARTIST));
            album = safeStr(meta.getString(MediaMetadata.METADATA_KEY_ALBUM));
            duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION);
            Bitmap rawArt = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (rawArt == null) rawArt = meta.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (rawArt != null && !rawArt.isRecycled()) {
                art = (rawArt.getWidth() > 256 || rawArt.getHeight() > 256)
                        ? Bitmap.createScaledBitmap(rawArt, 256, 256, true)
                        : rawArt;
            }
        }
        boolean playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
        float progress = 0f;
        if (ps != null && duration > 0) {
            progress = Math.max(0f, Math.min(1f, (float) ps.getPosition() / (float) duration));
        }

        NativeBridge.nativeUpdateMedia(title, artist, album, safeStr(mc.getPackageName()), playing, progress);
        listener.onAlbumArtUpdated(art);
        listener.onSystemStateUpdated();
    }

    public void mediaControl(int action) {
        if (activeMediaController != null) {
            try {
                MediaController.TransportControls tc = activeMediaController.getTransportControls();
                if (action == NativeBridge.ACTION_MEDIA_PREV) {
                    tc.skipToPrevious();
                    return;
                } else if (action == NativeBridge.ACTION_MEDIA_NEXT) {
                    tc.skipToNext();
                    return;
                } else if (action == NativeBridge.ACTION_MEDIA_PLAY_PAUSE) {
                    PlaybackState ps = activeMediaController.getPlaybackState();
                    if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING) {
                        tc.pause();
                    } else {
                        tc.play();
                    }
                    return;
                }
            } catch (Throwable ignored) {}
        }

        // Universal Android 7.1+ fallback via AudioManager media key dispatch
        if (audioManager == null) return;
        int keyCode = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
        if (action == NativeBridge.ACTION_MEDIA_PREV) keyCode = KeyEvent.KEYCODE_MEDIA_PREVIOUS;
        else if (action == NativeBridge.ACTION_MEDIA_NEXT) keyCode = KeyEvent.KEYCODE_MEDIA_NEXT;

        long now = SystemClock.uptimeMillis();
        audioManager.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0));
        audioManager.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0));

        // Re-check music active state shortly after toggle
        mainHandler.postDelayed(() -> pushMediaState(activeMediaController), 250);
    }

    public void openMediaApp(String pkg) {
        if (pkg != null && !pkg.isEmpty() && launchPackage(pkg)) return;
        try {
            Intent i = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            appCtx.startActivity(i);
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    // Bluetooth & Recent Call (Android 7.1 – 16 safe)
    // -------------------------------------------------------------------------

    @SuppressLint("MissingPermission")
    public void refreshBluetoothAsync() {
        bgExec.execute(() -> {
            try {
                if (Build.VERSION.SDK_INT >= 31
                        && appCtx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                        != PackageManager.PERMISSION_GRANTED) {
                    NativeBridge.nativeUpdateBluetooth(true, false, "Tap for Bluetooth", -1);
                    mainHandler.post(listener::onSystemStateUpdated);
                    return;
                }
                BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                if (adapter == null) {
                    NativeBridge.nativeUpdateBluetooth(false, false, "No Bluetooth", -1);
                    mainHandler.post(listener::onSystemStateUpdated);
                    return;
                }
                boolean enabled = adapter.isEnabled();
                boolean connected = false;
                String devName = "";
                if (enabled) {
                    int hs = adapter.getProfileConnectionState(BluetoothProfile.HEADSET);
                    int a2dp = adapter.getProfileConnectionState(BluetoothProfile.A2DP);
                    connected = (hs == BluetoothProfile.STATE_CONNECTED || a2dp == BluetoothProfile.STATE_CONNECTED);
                    Set<BluetoothDevice> bonded = adapter.getBondedDevices();
                    if (bonded != null) {
                        for (BluetoothDevice d : bonded) {
                            if (isDeviceConnected(d)) {
                                connected = true;
                                devName = safeStr(d.getName());
                                break;
                            }
                        }
                        if (connected && devName.isEmpty() && !bonded.isEmpty()) {
                            devName = safeStr(bonded.iterator().next().getName());
                        }
                    }
                }
                NativeBridge.nativeUpdateBluetooth(enabled, connected, devName, -1);
                mainHandler.post(listener::onSystemStateUpdated);
            } catch (Throwable ignored) {}
        });
    }

    private static boolean isDeviceConnected(BluetoothDevice device) {
        try {
            Method m = device.getClass().getMethod("isConnected");
            Object res = m.invoke(device);
            return res instanceof Boolean && (Boolean) res;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SuppressLint("MissingPermission")
    public void refreshLastCallAsync() {
        bgExec.execute(() -> {
            if (appCtx.checkSelfPermission(Manifest.permission.READ_CALL_LOG)
                    != PackageManager.PERMISSION_GRANTED) {
                return;
            }
            Cursor c = null;
            try {
                c = appCtx.getContentResolver().query(
                        CallLog.Calls.CONTENT_URI,
                        new String[]{CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.DATE, CallLog.Calls.TYPE},
                        null, null, CallLog.Calls.DATE + " DESC");
                if (c != null && c.moveToFirst()) {
                    String num = safeStr(c.getString(0));
                    String name = safeStr(c.getString(1));
                    long dateMs = c.getLong(2);
                    int type = c.getInt(3);
                    String display = !name.isEmpty() ? name : num;
                    String dateStr = new SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(new Date(dateMs));
                    NativeBridge.nativeUpdateLastCall(display, dateStr, type);
                    mainHandler.post(listener::onSystemStateUpdated);
                }
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.close();
            }
        });
    }

    // -------------------------------------------------------------------------
    // GPS & Lightweight Weather (Open-Meteo, zero API key, 30-min cache)
    // -------------------------------------------------------------------------

    @SuppressLint("MissingPermission")
    public void startLocationUpdates() {
        if (locationManager == null) return;
        boolean fine = appCtx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean coarse = appCtx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (!fine && !coarse) return;

        try {
            if (fine && locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1200L, 2f, locationListener, Looper.getMainLooper());
                Location last = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER);
                if (last != null) locationListener.onLocationChanged(last);
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 30000L, 200f, locationListener, Looper.getMainLooper());
                if (!hasGpsCoords) {
                    Location last = locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
                    if (last != null) locationListener.onLocationChanged(last);
                }
            }
        } catch (Throwable ignored) {}
    }

    public void refreshWeatherAsync(final boolean force) {
        long now = System.currentTimeMillis();
        if (!force && lastWeatherFetchMs > 0 && (now - lastWeatherFetchMs) < 15 * 60 * 1000L) {
            return;
        }
        lastWeatherFetchMs = now;
        bgExec.execute(() -> {
            HttpURLConnection conn = null;
            try {
                String urlStr = String.format(
                        Locale.US,
                        "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code&timezone=auto",
                        lastLat, lastLon);
                conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(5000);
                conn.setRequestMethod("GET");
                if (conn.getResponseCode() == 200) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();
                    String json = sb.toString();

                    int currentIdx = json.indexOf("\"current\"");
                    String sub = currentIdx >= 0 ? json.substring(currentIdx) : json;
                    double temp = extractJsonNumber(sub, "\"temperature_2m\":", 28.0);
                    int wmo = (int) Math.round(extractJsonNumber(sub, "\"weather_code\":", 0.0));
                    int cond = mapWmoCode(wmo);

                    String city = resolveCityName(lastLat, lastLon);
                    NativeBridge.nativeUpdateWeather((int) Math.round(temp), cond, city, true);
                    mainHandler.post(listener::onSystemStateUpdated);
                }
            } catch (Throwable ignored) {
                // Offline head unit: fail silently with zero crash
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private String resolveCityName(double lat, double lon) {
        try {
            if (Geocoder.isPresent()) {
                Geocoder gc = new Geocoder(appCtx, Locale.getDefault());
                List<Address> list = gc.getFromLocation(lat, lon, 1);
                if (list != null && !list.isEmpty()) {
                    Address a = list.get(0);
                    if (a.getLocality() != null && !a.getLocality().isEmpty()) return a.getLocality();
                    if (a.getSubAdminArea() != null && !a.getSubAdminArea().isEmpty()) return a.getSubAdminArea();
                    if (a.getAdminArea() != null && !a.getAdminArea().isEmpty()) return a.getAdminArea();
                }
            }
        } catch (Throwable ignored) {}
        return hasGpsCoords ? "Your Location" : "Local Weather";
    }

    private static double extractJsonNumber(String json, String key, double fallback) {
        int i = json.indexOf(key);
        if (i < 0) return fallback;
        int start = i + key.length();
        while (start < json.length() && (json.charAt(start) == ' ')) start++;
        int end = start;
        while (end < json.length()) {
            char ch = json.charAt(end);
            if ((ch >= '0' && ch <= '9') || ch == '.' || ch == '-') end++;
            else break;
        }
        try {
            return Double.parseDouble(json.substring(start, end));
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static int mapWmoCode(int wmo) {
        if (wmo == 0) return 0; // Clear
        if (wmo <= 2) return 1; // Partly Cloudy
        if (wmo <= 48) return 2; // Cloudy/Fog
        if (wmo <= 82) return 3; // Rain
        return 4; // Storm
    }

    // -------------------------------------------------------------------------
    // Safe Memory-Bounded Wallpaper Import (never OOMs 1GB Android 7.1!)
    // -------------------------------------------------------------------------

    public String importWallpaperUri(Uri uri, int targetW, int targetH) {
        int tw = Math.max(640, Math.min(targetW, 1920));
        int th = Math.max(360, Math.min(targetH, 1080));
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream is = appCtx.getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                BitmapFactory.decodeStream(is, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

            int sample = 1;
            while ((bounds.outWidth / (sample * 2)) >= tw && (bounds.outHeight / (sample * 2)) >= th) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap decoded;
            try (InputStream is = appCtx.getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                decoded = BitmapFactory.decodeStream(is, null, opts);
            }
            if (decoded == null) return null;

            // Center-crop to exact target screen aspect ratio
            Bitmap out = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            float scale = Math.max((float) tw / decoded.getWidth(), (float) th / decoded.getHeight());
            float sw = decoded.getWidth() * scale;
            float sh = decoded.getHeight() * scale;
            android.graphics.RectF dst = new android.graphics.RectF((tw - sw) * 0.5f, (th - sh) * 0.5f, (tw + sw) * 0.5f, (th + sh) * 0.5f);
            c.drawBitmap(decoded, null, dst, null);
            decoded.recycle();

            // Apply Rust vignette scrim so dashboard text remains crisp!
            NativeBridge.nativeRenderBackground(out, 6);

            File outFile = new File(appCtx.getFilesDir(), "custom_bg.jpg");
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                out.compress(Bitmap.CompressFormat.JPEG, 88, fos);
            }
            out.recycle();
            return outFile.getAbsolutePath();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String safeStr(String s) {
        return s == null ? "" : s;
    }
}
