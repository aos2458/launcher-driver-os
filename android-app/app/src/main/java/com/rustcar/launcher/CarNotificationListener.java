package com.rustcar.launcher;

import android.app.Notification;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.media.session.MediaSession;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * Lightweight NotificationListenerService that powers universal MediaSession discovery
 * plus active media-notification metadata & album-art fallback across ALL Android apps
 * (Spotify, YouTube, YouTube Music, Apple Music, JOOX, Chrome, VLC, Poweramp, BT AVRCP, OEM players).
 */
public class CarNotificationListener extends NotificationListenerService {

    public interface ListenerCallback {
        void onMediaSessionsMaybeChanged();
    }

    public interface CallNotifCallback {
        void onCallNotificationStateChanged(boolean callNotifActive);
    }

    public static final class MediaNotificationInfo {
        public final String packageName;
        public final String title;
        public final String artist;
        public final String album;
        public final MediaSession.Token sessionToken;
        public final Bitmap artwork;

        public MediaNotificationInfo(
                String packageName,
                String title,
                String artist,
                String album,
                MediaSession.Token sessionToken,
                Bitmap artwork) {
            this.packageName = packageName;
            this.title = title;
            this.artist = artist;
            this.album = album;
            this.sessionToken = sessionToken;
            this.artwork = artwork;
        }
    }

    public static final class OemBtNotifInfo {
        public final boolean connected;
        public final String deviceName;
        public final int batteryPct;

        public OemBtNotifInfo(boolean connected, String deviceName, int batteryPct) {
            this.connected = connected;
            this.deviceName = deviceName;
            this.batteryPct = batteryPct;
        }
    }

    private static volatile ListenerCallback sCallback;
    private static volatile CallNotifCallback sCallCallback;
    private static volatile boolean sConnected = false;
    private static volatile boolean sLastCallNotifActive = false;
    private static volatile CarNotificationListener sInstance;

    public static void setCallback(ListenerCallback cb) {
        sCallback = cb;
    }

    public static void setCallCallback(CallNotifCallback cb) {
        sCallCallback = cb;
    }

    public static boolean isConnected() {
        return sConnected;
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        sConnected = true;
        sInstance = this;
        ListenerCallback cb = sCallback;
        if (cb != null) {
            cb.onMediaSessionsMaybeChanged();
        }
        checkActiveCallNotificationState();
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        sConnected = false;
        sLastCallNotifActive = false;
        if (sInstance == this) {
            sInstance = null;
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        ListenerCallback cb = sCallback;
        if (cb != null) {
            cb.onMediaSessionsMaybeChanged();
        }
        checkActiveCallNotificationState();
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        ListenerCallback cb = sCallback;
        if (cb != null) {
            cb.onMediaSessionsMaybeChanged();
        }
        checkActiveCallNotificationState();
    }

    private void checkActiveCallNotificationState() {
        CallNotifCallback callCb = sCallCallback;
        if (callCb == null || !sConnected) return;
        boolean hasCall = false;
        try {
            StatusBarNotification[] list = getActiveNotifications();
            if (list != null) {
                for (StatusBarNotification sbn : list) {
                    if (sbn == null) continue;
                    Notification n = sbn.getNotification();
                    if (n == null) continue;
                    if (Notification.CATEGORY_CALL.equals(n.category)) {
                        hasCall = true;
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {}
        if (hasCall != sLastCallNotifActive) {
            sLastCallNotifActive = hasCall;
            callCb.onCallNotificationStateChanged(hasCall);
        }
    }

    /**
     * Returns active notification package names (ongoing/media first) so Recent Apps can also
     * surface live background navigation, phone, and streaming apps without UsageStats permission.
     */
    public static java.util.List<String> getActiveNotificationPackages() {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        CarNotificationListener inst = sInstance;
        if (inst == null || !sConnected) return out;
        try {
            StatusBarNotification[] list = inst.getActiveNotifications();
            if (list == null) return out;
            java.util.LinkedHashSet<String> ongoing = new java.util.LinkedHashSet<>();
            java.util.LinkedHashSet<String> normal = new java.util.LinkedHashSet<>();
            for (StatusBarNotification sbn : list) {
                if (sbn == null) continue;
                String pkg = sbn.getPackageName();
                if (pkg == null || pkg.isEmpty() || "android".equals(pkg) || "com.android.systemui".equals(pkg)) {
                    continue;
                }
                if (sbn.isOngoing()) {
                    ongoing.add(pkg);
                } else {
                    normal.add(pkg);
                }
            }
            out.addAll(ongoing);
            for (String pkg : normal) {
                if (!ongoing.contains(pkg)) out.add(pkg);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    /**
     * Extracts album artwork from an active notification posted by targetPkg.
     * Used as fallback when MediaMetadata omits raw Bitmap/URI artwork (common in Chrome, YouTube, JOOX, etc.).
     */
    public static Bitmap findNotificationArtwork(Context ctx, String targetPkg) {
        CarNotificationListener inst = sInstance;
        if (inst == null || !sConnected || targetPkg == null || targetPkg.isEmpty()) {
            return null;
        }
        try {
            StatusBarNotification[] list = inst.getActiveNotifications();
            if (list == null) return null;
            Bitmap fallback = null;
            for (StatusBarNotification sbn : list) {
                if (sbn == null || !targetPkg.equals(sbn.getPackageName())) continue;
                Notification n = sbn.getNotification();
                if (n == null) continue;
                Bitmap art = extractArtworkFromNotification(ctx, n);
                if (art == null) continue;
                if (isMediaNotification(n)) {
                    return art;
                }
                if (fallback == null) {
                    fallback = art;
                }
            }
            return fallback;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Scans active notifications for a media player notification (MediaStyle / CATEGORY_TRANSPORT / EXTRA_MEDIA_SESSION).
     */
    @SuppressWarnings("deprecation")
    public static MediaNotificationInfo findActiveMediaNotification(Context ctx) {
        CarNotificationListener inst = sInstance;
        if (inst == null || !sConnected) return null;
        try {
            StatusBarNotification[] list = inst.getActiveNotifications();
            if (list == null) return null;
            MediaNotificationInfo best = null;
            int bestScore = 0;
            for (StatusBarNotification sbn : list) {
                if (sbn == null) continue;
                Notification n = sbn.getNotification();
                if (n == null || !isMediaNotification(n)) continue;
                Bundle ex = n.extras;
                if (ex == null) continue;

                String title = charSeqToString(ex.getCharSequence(Notification.EXTRA_TITLE));
                String artist = charSeqToString(ex.getCharSequence(Notification.EXTRA_TEXT));
                String album = charSeqToString(ex.getCharSequence(Notification.EXTRA_SUB_TEXT));
                MediaSession.Token token = null;
                try {
                    token = ex.getParcelable(Notification.EXTRA_MEDIA_SESSION);
                } catch (Throwable ignored) {}

                int score = 10;
                if (token != null) score += 50;
                if (sbn.isOngoing()) score += 30;
                if (!title.isEmpty()) score += 20;
                if (Notification.CATEGORY_TRANSPORT.equals(n.category)) score += 15;

                if (score > bestScore && (!title.isEmpty() || token != null)) {
                    Bitmap art = extractArtworkFromNotification(ctx, n);
                    bestScore = score;
                    best = new MediaNotificationInfo(
                            sbn.getPackageName(),
                            title,
                            artist,
                            album,
                            token,
                            art);
                }
            }
            return best;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean isMediaNotification(Notification n) {
        if (n == null) return false;
        if (Notification.CATEGORY_TRANSPORT.equals(n.category)) return true;
        Bundle ex = n.extras;
        if (ex == null) return false;
        if (ex.containsKey(Notification.EXTRA_MEDIA_SESSION)) return true;
        String tpl = ex.getString(Notification.EXTRA_TEMPLATE);
        return tpl != null && tpl.contains("MediaStyle");
    }

    @SuppressWarnings("deprecation")
    private static Bitmap extractArtworkFromNotification(Context ctx, Notification n) {
        if (n == null) return null;
        Bundle ex = n.extras;
        if (ex != null) {
            try {
                Object pic = ex.get(Notification.EXTRA_PICTURE);
                if (pic instanceof Bitmap && !((Bitmap) pic).isRecycled()) {
                    return (Bitmap) pic;
                }
            } catch (Throwable ignored) {}
            try {
                Object big = ex.get(Notification.EXTRA_LARGE_ICON_BIG);
                if (big instanceof Bitmap && !((Bitmap) big).isRecycled()) {
                    return (Bitmap) big;
                } else if (big instanceof Icon && ctx != null) {
                    Bitmap b = iconToBitmap(ctx, (Icon) big);
                    if (b != null) return b;
                }
            } catch (Throwable ignored) {}
            try {
                Object lg = ex.get(Notification.EXTRA_LARGE_ICON);
                if (lg instanceof Bitmap && !((Bitmap) lg).isRecycled()) {
                    return (Bitmap) lg;
                } else if (lg instanceof Icon && ctx != null) {
                    Bitmap b = iconToBitmap(ctx, (Icon) lg);
                    if (b != null) return b;
                }
            } catch (Throwable ignored) {}
        }
        try {
            Icon icon = n.getLargeIcon();
            if (icon != null && ctx != null) {
                return iconToBitmap(ctx, icon);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static final String[] KNOWN_OEM_BT_PACKAGES = {
            "com.bt.bc03",
            "com.nwd.android.phone",
            "com.nwd.bt.music",
            "com.nwd.bt",
            "com.syu.bt",
            "com.fyt.bt",
            "com.ts.bt",
            "com.tw.bt",
            "com.xyauto.bt",
            "com.atc.bt",
            "com.autochips.bluetooth",
            "com.goodocom.gocsdk",
            "com.goodocom.gocsdkfinal",
            "com.microntek.bluetooth",
            "com.microntek.bt",
            "com.hct.bt",
            "com.qf.bt",
            "com.car.bt",
            "com.hzbhd.bt",
            "com.szchoiceway.bt",
            "com.forfan.bt",
            "com.jancar.btphone",
            "com.wits.ksw.bt"
    };

    /**
     * Inspects active notifications from the car stereo's OEM Bluetooth Phone / Service app
     * (e.g. com.bt.bc03, com.nwd.android.phone, com.syu.bt, com.ts.bt, com.xyauto.bt, GOCSDK)
     * to surface the real connected phone name when stock Android BT APIs return empty.
     */
    public static OemBtNotifInfo findOemBluetoothNotification(String btPkg) {
        return findOemBluetoothNotification(btPkg, "");
    }

    public static OemBtNotifInfo findOemBluetoothNotification(String btPhonePkg, String btMusicPkg) {
        CarNotificationListener inst = sInstance;
        if (inst == null || !sConnected) return null;
        try {
            StatusBarNotification[] list = inst.getActiveNotifications();
            if (list == null) return null;
            OemBtNotifInfo fallbackConnected = null;
            for (StatusBarNotification sbn : list) {
                if (sbn == null) continue;
                String pkg = sbn.getPackageName();
                if (!matchesOemBtPackage(pkg, btPhonePkg, btMusicPkg)) continue;
                Notification n = sbn.getNotification();
                if (n == null || n.extras == null) continue;
                String title = charSeqToString(n.extras.getCharSequence(Notification.EXTRA_TITLE));
                String text = charSeqToString(n.extras.getCharSequence(Notification.EXTRA_TEXT));
                String sub = charSeqToString(n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
                String combined = (title + " " + text + " " + sub).toLowerCase(java.util.Locale.US);
                if (combined.contains("disconnect") || combined.contains("not connect")
                        || combined.contains("no device") || combined.contains("no-device")
                        || combined.contains("nobody") || combined.contains("ไม่ได้เชื่อมต่อ")) {
                    continue;
                }
                if (combined.contains("connect") || combined.contains("เชื่อมต่อ")
                        || combined.contains("hfp") || combined.contains("a2dp")
                        || sbn.isOngoing()) {
                    String dev = extractCleanBtNotifName(text);
                    if (dev.isEmpty()) dev = extractCleanBtNotifName(title);
                    if (dev.isEmpty()) dev = extractCleanBtNotifName(sub);
                    int batPct = extractBatteryPercent(title + " " + text + " " + sub);
                    if (!dev.isEmpty()) {
                        return new OemBtNotifInfo(true, dev, batPct);
                    }
                    if (fallbackConnected == null && (combined.contains("connect") || combined.contains("เชื่อมต่อ"))) {
                        fallbackConnected = new OemBtNotifInfo(true, "", batPct);
                    }
                }
            }
            return fallbackConnected;
        } catch (Throwable ignored) {}
        return null;
    }

    public static String dumpOemBtNotificationsSummary() {
        CarNotificationListener inst = sInstance;
        if (inst == null || !sConnected) return "MediaAccess=OFF";
        StringBuilder sb = new StringBuilder("MediaAccess=ON");
        try {
            StatusBarNotification[] list = inst.getActiveNotifications();
            if (list == null || list.length == 0) return "MediaAccess=ON (0 notifs)";
            int shown = 0;
            for (StatusBarNotification sbn : list) {
                if (sbn == null) continue;
                String pkg = sbn.getPackageName();
                if (pkg == null) continue;
                String lp = pkg.toLowerCase(java.util.Locale.US);
                if (!(lp.contains("bt") || lp.contains("blue") || lp.contains("phone")
                        || lp.contains("goc") || lp.contains("nwd"))) continue;
                Notification n = sbn.getNotification();
                String t = (n != null && n.extras != null)
                        ? charSeqToString(n.extras.getCharSequence(Notification.EXTRA_TITLE)) : "";
                String x = (n != null && n.extras != null)
                        ? charSeqToString(n.extras.getCharSequence(Notification.EXTRA_TEXT)) : "";
                sb.append(" | ").append(pkg).append(":[").append(t).append('/').append(x).append(']');
                if (++shown >= 3) break;
            }
            if (shown == 0) sb.append(" (no BT notif)");
        } catch (Throwable e) {
            sb.append(" ERR:").append(e.getClass().getSimpleName());
        }
        return sb.toString();
    }

    private static boolean matchesOemBtPackage(String pkg, String primary, String secondary) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (pkg.equals(primary) || pkg.equals(secondary)) return true;
        for (String known : KNOWN_OEM_BT_PACKAGES) {
            if (known.equals(pkg)) return true;
        }
        String lp = pkg.toLowerCase(java.util.Locale.US);
        return (lp.endsWith(".bt") || lp.contains(".bt.") || lp.contains("bthf")
                || lp.contains("bluetooth") || lp.contains("gocsdk"))
                && !lp.contains("settings") && !lp.contains("rustcar");
    }

    private static String extractCleanBtNotifName(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        String low = s.toLowerCase(java.util.Locale.US);
        String[] prefixes = {
                "connected to:", "connected to ", "connected:", "connected - ", "connected ",
                "bluetooth connected:", "bluetooth connected ", "bluetooth:",
                "เชื่อมต่อกับ:", "เชื่อมต่อกับ ", "เชื่อมต่อ:", "เชื่อมต่อ ",
                "hfp:", "a2dp:", "device:", "phone:"
        };
        for (String p : prefixes) {
            if (low.startsWith(p)) {
                s = s.substring(p.length()).trim();
                low = s.toLowerCase(java.util.Locale.US);
                break;
            }
        }
        // Strip trailing battery suffix like "HONOR 600 Lite (85%)" or "HONOR 600 Lite - 85%"
        int paren = s.lastIndexOf('(');
        if (paren > 1 && s.endsWith("%)")) {
            s = s.substring(0, paren).trim();
            low = s.toLowerCase(java.util.Locale.US);
        }
        if (s.isEmpty() || CarStereoBridge.isPlaceholderBtName(s)) return "";
        if ("connected".equals(low) || "bluetooth".equals(low) || "bluetooth connected".equals(low)
                || "bt connected".equals(low) || "bt phone".equals(low) || "bt music".equals(low)
                || "bluetooth phone".equals(low) || "bluetooth audio".equals(low)
                || "bluetooth music".equals(low) || "audio".equals(low) || "phone".equals(low)
                || "เชื่อมต่อแล้ว".equals(low) || "กำลังเชื่อมต่อ".equals(low) || "บลูทูธ".equals(low)) {
            return "";
        }
        return s;
    }

    private static int extractBatteryPercent(String text) {
        if (text == null || text.isEmpty()) return -1;
        int pctIdx = text.indexOf('%');
        while (pctIdx > 0) {
            int start = pctIdx - 1;
            while (start >= 0 && text.charAt(start) >= '0' && text.charAt(start) <= '9') {
                start--;
            }
            if (start + 1 < pctIdx) {
                try {
                    int val = Integer.parseInt(text.substring(start + 1, pctIdx));
                    if (val >= 0 && val <= 100) return val;
                } catch (Throwable ignored) {}
            }
            pctIdx = text.indexOf('%', pctIdx + 1);
        }
        return -1;
    }

    private static Bitmap iconToBitmap(Context ctx, Icon icon) {
        try {
            Drawable d = icon.loadDrawable(ctx);
            if (d == null) return null;
            if (d instanceof BitmapDrawable) {
                Bitmap b = ((BitmapDrawable) d).getBitmap();
                if (b != null && !b.isRecycled()) return b;
            }
            int w = Math.max(1, Math.min(d.getIntrinsicWidth() > 0 ? d.getIntrinsicWidth() : 256, 384));
            int h = Math.max(1, Math.min(d.getIntrinsicHeight() > 0 ? d.getIntrinsicHeight() : 256, 384));
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            d.setBounds(0, 0, w, h);
            d.draw(c);
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String charSeqToString(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim();
    }
}
