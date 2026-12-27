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
    private static volatile boolean sConnected = false;
    private static volatile CarNotificationListener sInstance;

    public static void setCallback(ListenerCallback cb) {
        sCallback = cb;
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
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        sConnected = false;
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
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        ListenerCallback cb = sCallback;
        if (cb != null) {
            cb.onMediaSessionsMaybeChanged();
        }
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

    /**
     * Inspects active notifications from the car stereo's OEM Bluetooth Phone app (e.g. com.syu.bt,
     * com.ts.bt, com.xyauto.bt) to surface connected phone status when stock Android BT APIs return empty.
     */
    public static OemBtNotifInfo findOemBluetoothNotification(String btPkg) {
        CarNotificationListener inst = sInstance;
        if (inst == null || !sConnected || btPkg == null || btPkg.isEmpty()) return null;
        try {
            StatusBarNotification[] list = inst.getActiveNotifications();
            if (list == null) return null;
            for (StatusBarNotification sbn : list) {
                if (sbn == null || !btPkg.equals(sbn.getPackageName())) continue;
                Notification n = sbn.getNotification();
                if (n == null || n.extras == null) continue;
                String title = charSeqToString(n.extras.getCharSequence(Notification.EXTRA_TITLE));
                String text = charSeqToString(n.extras.getCharSequence(Notification.EXTRA_TEXT));
                String combined = (title + " " + text).toLowerCase(java.util.Locale.US);
                if (combined.contains("disconnect") || combined.contains("not connect")
                        || combined.contains("no device") || combined.contains("no-device")
                        || combined.contains("nobody") || combined.contains("ไม่ได้เชื่อมต่อ")) {
                    return new OemBtNotifInfo(false, "", -1);
                }
                if (combined.contains("connect") || combined.contains("เชื่อมต่อ") || sbn.isOngoing()) {
                    String dev = !text.isEmpty() ? text : title;
                    if (dev.toLowerCase(java.util.Locale.US).startsWith("connected:")) {
                        dev = dev.substring("connected:".length()).trim();
                    } else if (dev.toLowerCase(java.util.Locale.US).startsWith("connected to ")) {
                        dev = dev.substring("connected to ".length()).trim();
                    }
                    if (CarStereoBridge.isPlaceholderBtName(dev)) {
                        return new OemBtNotifInfo(false, "", -1);
                    }
                    int batPct = extractBatteryPercent(title + " " + text);
                    return new OemBtNotifInfo(true, dev, batPct);
                }
            }
        } catch (Throwable ignored) {}
        return null;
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
